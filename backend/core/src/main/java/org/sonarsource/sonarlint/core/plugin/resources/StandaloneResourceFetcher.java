/*
 * SonarLint Core - Implementation
 * Copyright (C) SonarSource Sàrl
 * mailto:info AT sonarsource DOT com
 *
 * This program is free software; you can redistribute it and/or
 * modify it under the terms of the GNU Lesser General Public
 * License as published by the Free Software Foundation; either
 * version 3 of the License, or (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the GNU
 * Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with this program; if not, write to the Free Software Foundation,
 * Inc., 51 Franklin Street, Fifth Floor, Boston, MA  02110-1301, USA.
 */
package org.sonarsource.sonarlint.core.plugin.resources;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import org.apache.commons.io.FileUtils;
import org.sonar.api.scanner.ResourceFetcher;
import org.sonar.api.utils.ZipUtils;
import org.sonarsource.sonarlint.core.UserPaths;
import org.sonarsource.sonarlint.core.http.HttpClient;
import org.sonarsource.sonarlint.core.http.HttpClientProvider;
import org.sonarsource.sonarlint.core.plugin.source.binaries.BinariesArtifact;
import org.sonarsource.sonarlint.core.serverconnection.storage.TarGzUtils;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Downloads a standalone static resource from the {@code resources/} directory of the exploded ZIP
 * that contains the catalog JAR under {@code plugin/}.
 * Each call downloads the file again. Files are stored under the work directory, one directory per plugin version,
 * because an extraction is never replaced once it has been published.
 */
public class StandaloneResourceFetcher implements ResourceFetcher {

  private static final String STANDALONE_RESOURCES = "standalone-resources";
  private static final String PLUGIN_DIRECTORY = "plugin";
  private static final String RESOURCES_DIRECTORY = "resources";

  private final Path workDir;
  private final Downloader downloader;
  private final Catalog catalog;

  @Autowired
  public StandaloneResourceFetcher(UserPaths userPaths, HttpClientProvider httpClientProvider) {
    this(userPaths.getWorkDir(), (url, target) -> download(httpClientProvider, url, target), StandaloneResourceFetcher::findCatalogEntry);
  }

  StandaloneResourceFetcher(Path workDir, HttpClientProvider httpClientProvider) {
    this(workDir, (url, target) -> download(httpClientProvider, url, target), StandaloneResourceFetcher::findCatalogEntry);
  }

  StandaloneResourceFetcher(Path workDir, Downloader downloader, Catalog catalog) {
    this.workDir = workDir;
    this.downloader = downloader;
    this.catalog = catalog;
  }

  @Override
  public Path fetch(String pluginKey, String resourcePath) {
    var entry = requireEntry(pluginKey, resourcePath);
    var versionDirectory = versionDirectory(pluginKey, entry.version());
    var stored = downloadTo(resourceFile(versionDirectory, resourcePath), resourceUrl(entry.downloadUrl(), resourcePath));
    deleteOtherVersions(versionDirectory);
    return stored;
  }

  @Override
  public Path fetchAndExtract(String pluginKey, String resourcePath) {
    if (!isZip(resourcePath) && !isTarGz(resourcePath)) {
      throw new IllegalArgumentException(
        "Cannot extract '" + resourcePath + "' for plugin '" + pluginKey + "' because only zip and tar.gz resources are supported");
    }
    var archive = fetch(pluginKey, resourcePath);
    var destination = archive.resolveSibling(archive.getFileName() + ".extracted");
    var extracting = destination.resolveSibling(".extracting-" + UUID.randomUUID());
    try {
      Files.createDirectories(extracting);
      extract(resourcePath, archive, extracting);
      ConnectedResourceFetcher.publishExtraction(extracting, destination);
      return destination;
    } catch (IOException e) {
      throw new UncheckedIOException("Cannot extract '" + resourcePath + "' for plugin '" + pluginKey + "'", e);
    } finally {
      FileUtils.deleteQuietly(extracting.toFile());
    }
  }

  /**
   * A ZIP plugin is exploded on binaries as {@code <aid>-<version>/plugin/<aid>-<version>.jar} next to
   * {@code <aid>-<version>/resources/...}, so the resources live in the sibling of the JAR's directory.
   */
  static String resourceUrl(String jarDownloadUrl, String resourcePath) {
    var resources = URI.create(jarDownloadUrl).resolve("../" + RESOURCES_DIRECTORY + "/");
    return resources.resolve(encodeResourcePath(resourcePath)).toString();
  }

  private CatalogEntry requireEntry(String pluginKey, String resourcePath) {
    validateResourcePath(resourcePath);
    var entry = catalog.find(pluginKey)
      .orElseThrow(() -> new IllegalStateException("Plugin '" + pluginKey + "' is not available from binaries.sonarsource.com"));
    if (!isExplodedZipJar(entry.downloadUrl())) {
      throw new IllegalStateException("Plugin '" + pluginKey + "' is not published as an exploded ZIP on binaries.sonarsource.com");
    }
    return entry;
  }

  private static boolean isExplodedZipJar(String downloadUrl) {
    var segments = downloadUrl.split("/");
    return segments.length >= 2 && PLUGIN_DIRECTORY.equals(segments[segments.length - 2]);
  }

  private static Optional<CatalogEntry> findCatalogEntry(String pluginKey) {
    return BinariesArtifact.findByKey(pluginKey)
      .map(artifact -> new CatalogEntry(artifact.version(), artifact.downloadUrl()));
  }

  private static void extract(String resourcePath, Path archive, Path destination) throws IOException {
    if (isZip(resourcePath)) {
      ZipUtils.unzip(archive.toFile(), destination.toFile());
    } else {
      TarGzUtils.extractTarGz(archive, destination);
    }
  }

  private static boolean isZip(String resourcePath) {
    return resourcePath.toLowerCase(Locale.ROOT).endsWith(".zip");
  }

  private static boolean isTarGz(String resourcePath) {
    return resourcePath.toLowerCase(Locale.ROOT).endsWith(".tar.gz");
  }

  /**
   * Creates the temporary file only after the response succeeds, then streams the body into it.
   */
  static Path download(HttpClientProvider httpClientProvider, String url, Path target) {
    var httpClient = httpClientProvider.getHttpClientWithoutAuth();
    try (var response = httpClient.get(url)) {
      if (!response.isSuccessful()) {
        throw new IllegalStateException("Failed to download static resource: HTTP " + response.code());
      }
      return writeBody(url, target, response);
    }
  }

  private static Path writeBody(String url, Path target, HttpClient.Response response) {
    try {
      Files.createDirectories(target.getParent());
      var temporary = Files.createTempFile(target.getParent(), ".download-", ".tmp");
      try {
        try (var body = response.bodyAsStream()) {
          Files.copy(body, temporary, StandardCopyOption.REPLACE_EXISTING);
        }
        return temporary;
      } catch (IOException e) {
        FileUtils.deleteQuietly(temporary.toFile());
        throw new UncheckedIOException("Failed to download static resource from " + url, e);
      }
    } catch (IOException e) {
      throw new UncheckedIOException("Failed to download static resource from " + url, e);
    }
  }

  private Path downloadTo(Path target, String url) {
    Path temporary = null;
    try {
      temporary = downloader.download(url, target);
      moveAtomically(temporary, target);
      temporary = null;
      return target;
    } catch (IOException e) {
      throw new UncheckedIOException("Cannot store static resource '" + target.getFileName() + "'", e);
    } finally {
      if (temporary != null) {
        FileUtils.deleteQuietly(temporary.toFile());
      }
    }
  }

  private Path versionDirectory(String pluginKey, String version) {
    return workDir.resolve(STANDALONE_RESOURCES).resolve(pluginKey).resolve(version).normalize();
  }

  private static Path resourceFile(Path versionDirectory, String resourcePath) {
    var file = versionDirectory.resolve(resourcePath).normalize();
    if (!file.startsWith(versionDirectory)) {
      throw new IllegalArgumentException("Invalid static resource path: " + resourcePath);
    }
    return file;
  }

  /**
   * A plugin upgrade leaves the previous version's downloads and extractions behind. Remove those sibling directories
   * once the current version is stored. A failed cleanup must not fail the download.
   */
  private static void deleteOtherVersions(Path versionDirectory) {
    var pluginDirectory = versionDirectory.getParent();
    if (pluginDirectory == null) {
      return;
    }
    var currentVersion = versionDirectory.getFileName();
    try (var children = Files.list(pluginDirectory)) {
      for (var child : children.filter(path -> !currentVersion.equals(path.getFileName())).toList()) {
        FileUtils.deleteQuietly(child.toFile());
      }
    } catch (IOException | UncheckedIOException ignored) {
      // The next fetch tries again.
    }
  }

  private static void moveAtomically(Path source, Path target) throws IOException {
    try {
      Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    } catch (AtomicMoveNotSupportedException e) {
      Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
    }
  }

  private static String encodeResourcePath(String resourcePath) {
    return Arrays.stream(resourcePath.split("/", -1))
      .map(segment -> URLEncoder.encode(segment, StandardCharsets.UTF_8).replace("+", "%20"))
      .collect(Collectors.joining("/"));
  }

  private static void validateResourcePath(String resourcePath) {
    if (resourcePath.startsWith("/") || resourcePath.contains("\\") || resourcePath.contains(":")) {
      throw new IllegalArgumentException("Invalid static resource path: " + resourcePath);
    }
    for (var segment : resourcePath.split("/", -1)) {
      if (segment.isBlank() || ".".equals(segment) || "..".equals(segment)) {
        throw new IllegalArgumentException("Invalid static resource path: " + resourcePath);
      }
    }
  }

  @FunctionalInterface
  interface Catalog {
    Optional<CatalogEntry> find(String pluginKey);
  }

  record CatalogEntry(String version, String downloadUrl) {
  }

  @FunctionalInterface
  interface Downloader {
    Path download(String url, Path target) throws IOException;
  }

}

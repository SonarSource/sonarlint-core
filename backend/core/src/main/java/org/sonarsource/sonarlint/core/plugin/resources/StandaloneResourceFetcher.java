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

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.zip.ZipFile;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream;
import org.apache.commons.io.FileUtils;
import org.sonar.api.scanner.ResourceFetcher;
import org.sonar.api.utils.ZipUtils;
import org.sonarsource.sonarlint.core.http.HttpClientProvider;
import org.sonarsource.sonarlint.core.plugin.source.binaries.BinariesArtifact;
import org.sonarsource.sonarlint.core.serverconnection.storage.StaticResourceStorage;
import org.sonarsource.sonarlint.core.serverconnection.storage.TarGzUtils;

/**
 * Returns a standalone static resource from
 * {@code {storageRoot}/ondemand-plugins/{key}/{version}/resources/{resourcePath}}.
 * The file is downloaded from the {@code resources/} directory of the exploded ZIP
 * that contains the catalog JAR under {@code plugin/}.
 */
public class StandaloneResourceFetcher implements ResourceFetcher {

  static final String ON_DEMAND_PLUGINS = "ondemand-plugins";
  private static final String PLUGIN_DIRECTORY = "plugin";
  private static final String RESOURCES = "resources";
  private static final String EXTRACTED_SUFFIX = ".extracted";
  private static final String EXTRACTING_PREFIX = ".extracting-";

  private final Path storageRoot;
  private final Downloader downloader;
  private final Catalog catalog;

  public StandaloneResourceFetcher(Path storageRoot, HttpClientProvider httpClientProvider) {
    this(storageRoot, url -> download(httpClientProvider, url), StandaloneResourceFetcher::findCatalogEntry);
  }

  StandaloneResourceFetcher(Path storageRoot, Downloader downloader) {
    this(storageRoot, downloader, StandaloneResourceFetcher::findCatalogEntry);
  }

  StandaloneResourceFetcher(Path storageRoot, Downloader downloader, Catalog catalog) {
    this.storageRoot = storageRoot;
    this.downloader = downloader;
    this.catalog = catalog;
  }

  @Override
  public Path fetch(String pluginKey, String resourcePath) {
    var entry = requireEntry(pluginKey, resourcePath);
    var target = resourceFile(pluginKey, entry.version(), resourcePath);
    if (Files.isRegularFile(target)) {
      return target;
    }
    return downloadTo(target, resourceUrl(entry.urlPattern(), entry.version(), resourcePath));
  }

  @Override
  public Path fetchAndExtract(String pluginKey, String resourcePath) {
    if (!isZip(resourcePath) && !isTarGz(resourcePath)) {
      throw new IllegalArgumentException(
        "Cannot extract '" + resourcePath + "' for plugin '" + pluginKey + "' because only zip and tar.gz resources are supported");
    }
    var entry = requireEntry(pluginKey, resourcePath);
    var destination = extractionDirectory(resourceFile(pluginKey, entry.version(), resourcePath));
    ConnectedResourceFetcher.deleteStaleExtractingDirectories(destination);
    var complete = destination.resolve(StaticResourceStorage.EXTRACTION_COMPLETE);
    if (Files.isRegularFile(complete)) {
      return destination;
    }
    var archive = fetch(pluginKey, resourcePath);
    var extracting = destination.resolveSibling(EXTRACTING_PREFIX + UUID.randomUUID());
    try {
      Files.createDirectories(extracting);
      extractOrDiscard(resourcePath, archive, extracting);
      Files.writeString(extracting.resolve(StaticResourceStorage.EXTRACTION_COMPLETE), "");
      publishExtraction(extracting, destination);
      if (!ConnectedResourceFetcher.extractionRemainsComplete(complete)) {
        throw new IOException("Extracted resource '" + resourcePath + "' for plugin '" + pluginKey + "' is incomplete");
      }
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
  static String resourceUrl(String urlPattern, String version, String resourcePath) {
    var jarUrl = URI.create(String.format(urlPattern, version, version));
    return jarUrl.resolve("../" + RESOURCES + "/").resolve(resourcePath).toString();
  }

  Path downloadTo(Path target, String url) {
    Path temporary = null;
    try {
      Files.createDirectories(target.getParent());
      temporary = Files.createTempFile(target.getParent(), ".download-", ".tmp");
      Files.write(temporary, downloader.download(url));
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

  private CatalogEntry requireEntry(String pluginKey, String resourcePath) {
    validateResourcePath(resourcePath);
    var entry = catalog.find(pluginKey)
      .orElseThrow(() -> new IllegalStateException("Plugin '" + pluginKey + "' is not available from binaries.sonarsource.com"));
    if (!isExplodedZipJar(entry.urlPattern())) {
      throw new IllegalStateException("Plugin '" + pluginKey + "' is not published as an exploded ZIP on binaries.sonarsource.com");
    }
    return entry;
  }

  private static boolean isExplodedZipJar(String urlPattern) {
    var segments = urlPattern.split("/");
    return segments.length >= 2 && PLUGIN_DIRECTORY.equals(segments[segments.length - 2]);
  }

  private Path resourceFile(String pluginKey, String version, String resourcePath) {
    var resources = storageRoot.resolve(ON_DEMAND_PLUGINS).resolve(pluginKey).resolve(version).resolve(RESOURCES).normalize();
    var file = resources.resolve(resourcePath).normalize();
    if (!file.startsWith(resources)) {
      throw new IllegalArgumentException("Invalid static resource path: " + resourcePath);
    }
    return file;
  }

  private static Optional<CatalogEntry> findCatalogEntry(String pluginKey) {
    return BinariesArtifact.findByKey(pluginKey)
      .map(artifact -> new CatalogEntry(artifact.version(), artifact.urlPattern()));
  }

  private static Path extractionDirectory(Path archive) {
    return archive.resolveSibling(archive.getFileName() + EXTRACTED_SUFFIX);
  }

  /**
   * Moves {@code extracting} into {@code destination} unless that directory is already complete, in which case the
   * complete directory is kept and {@code extracting} is deleted. An incomplete destination is replaced. Races with
   * another process publishing at the same time are handled by the {@link ConnectedResourceFetcher} helpers this
   * delegates to, which are tested there.
   */
  static void publishExtraction(Path extracting, Path destination) throws IOException {
    var complete = destination.resolve(StaticResourceStorage.EXTRACTION_COMPLETE);
    if (Files.isRegularFile(complete) || ConnectedResourceFetcher.keepNewlyCompletedExtraction(destination)) {
      FileUtils.deleteQuietly(extracting.toFile());
      return;
    }
    ConnectedResourceFetcher.publishExtraction(extracting, destination);
  }

  private static void moveAtomically(Path source, Path target) throws IOException {
    try {
      Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    } catch (AtomicMoveNotSupportedException e) {
      Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
    }
  }

  /**
   * Standalone downloads have no checksum, so an archive that cannot be unpacked may be a bad download such as a proxy
   * error page. Such an archive is deleted so the next call downloads it again. An archive that reads cleanly is kept,
   * because the failure came from writing the extraction, for example a full disk.
   */
  private static void extractOrDiscard(String resourcePath, Path archive, Path destination) throws IOException {
    try {
      extract(resourcePath, archive, destination);
    } catch (IOException | RuntimeException e) {
      if (!isReadable(resourcePath, archive)) {
        FileUtils.deleteQuietly(archive.toFile());
      }
      throw e;
    }
  }

  static boolean isReadable(String resourcePath, Path archive) {
    try {
      if (isZip(resourcePath)) {
        readZip(archive);
      } else {
        readTarGz(archive);
      }
      return true;
    } catch (IOException | RuntimeException e) {
      return false;
    }
  }

  private static void readZip(Path archive) throws IOException {
    try (var zip = new ZipFile(archive.toFile())) {
      var entries = zip.entries();
      while (entries.hasMoreElements()) {
        try (var entry = zip.getInputStream(entries.nextElement())) {
          entry.transferTo(OutputStream.nullOutputStream());
        }
      }
    }
  }

  private static void readTarGz(Path archive) throws IOException {
    try (var tar = new TarArchiveInputStream(new GzipCompressorInputStream(new BufferedInputStream(Files.newInputStream(archive))))) {
      while (tar.getNextEntry() != null) {
        tar.transferTo(OutputStream.nullOutputStream());
      }
    }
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

  static byte[] download(HttpClientProvider httpClientProvider, String url) {
    var httpClient = httpClientProvider.getHttpClientWithoutAuth();
    try (var response = httpClient.get(url)) {
      if (!response.isSuccessful()) {
        throw new IllegalStateException("Failed to download static resource: HTTP " + response.code());
      }
      try (var body = response.bodyAsStream()) {
        return body.readAllBytes();
      }
    } catch (IOException e) {
      throw new UncheckedIOException("Failed to download static resource from " + url, e);
    }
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

  record CatalogEntry(String version, String urlPattern) {
  }

  @FunctionalInterface
  interface Downloader {
    byte[] download(String url);
  }

}

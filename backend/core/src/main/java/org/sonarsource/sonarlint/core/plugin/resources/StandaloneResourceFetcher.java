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
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import javax.annotation.Nullable;
import org.apache.commons.io.FileUtils;
import org.sonar.api.scanner.ResourceFetcher;
import org.sonarsource.sonarlint.core.UserPaths;
import org.sonarsource.sonarlint.core.http.HttpClient;
import org.sonarsource.sonarlint.core.http.HttpClientProvider;
import org.sonarsource.sonarlint.core.plugin.source.binaries.BinariesArtifact;
import org.sonarsource.sonarlint.core.plugin.source.binaries.BinariesArtifactSource;
import org.sonarsource.sonarlint.core.serverapi.plugins.StaticResource;
import org.sonarsource.sonarlint.core.serverconnection.storage.StaticResourceStorage;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Returns a standalone static resource, checked against the SHA-256 and size bundled in {@link ResourcesManifest}, from
 * {@code {storageRoot}/ondemand-plugins/{key}/{version}/resources/{resourcePath}}, downloading it on first use from the
 * {@code resources/} directory of the exploded ZIP that contains the catalog JAR under {@code plugin/}.
 * Resources sit in the plugin's version directory, so they follow its cleanup: a newer plugin download deletes the
 * other versions once they are 60 days old (see {@link BinariesArtifactSource#cacheDirectory}). Until then, an older
 * version keeps its resources for the IDEs that still use it.
 */
public class StandaloneResourceFetcher implements ResourceFetcher {

  private static final String PLUGIN_DIRECTORY = "plugin";
  private static final String RESOURCES = "resources";
  private static final String EXTRACTED_SUFFIX = ".extracted";

  private final Path storageRoot;
  private final Downloader downloader;
  private final Catalog catalog;

  @Autowired
  public StandaloneResourceFetcher(UserPaths userPaths, HttpClientProvider httpClientProvider) {
    this(userPaths.getStorageRoot(), (url, target) -> download(httpClientProvider, url, target), StandaloneResourceFetcher::findCatalogEntry);
  }

  StandaloneResourceFetcher(Path storageRoot, Downloader downloader, Catalog catalog) {
    this.storageRoot = storageRoot;
    this.downloader = downloader;
    this.catalog = catalog;
  }

  @Override
  public Path fetch(String pluginKey, String resourcePath) {
    var entry = requireEntry(pluginKey, resourcePath);
    var expected = requireListedResource(entry, pluginKey, resourcePath);
    var target = resourceFile(pluginKey, entry.version(), resourcePath);
    if (ResourceIntegrity.matches(target, expected)) {
      return target;
    }
    Path temporary = null;
    try {
      temporary = downloader.download(resourceUrl(entry.downloadUrl(), resourcePath), target);
      verifyDownload(temporary, expected, pluginKey);
      moveAtomically(temporary, target);
      temporary = null;
      return target;
    } catch (IOException e) {
      throw new UncheckedIOException("Cannot store static resource '" + target.getFileName() + "'", e);
    } finally {
      deleteQuietly(temporary);
    }
  }

  /**
   * A fresh download is verified against the bundled hash, extracted from its temporary file, and only then moved into the
   * cache. An archive that was cached without matching that hash is downloaded again. When extraction fails, an archive that
   * cannot be read is deleted so the next call downloads it again. A readable archive is kept, because the failure came from
   * writing the extraction, for example a full disk.
   * <p>
   * The completion marker of an extraction holds the hash of the verified archive it was made from. An extraction is reused only
   * when that hash is the bundled one, so an extraction made without this check is extracted again.
   */
  @Override
  public Path fetchAndExtract(String pluginKey, String resourcePath) {
    var format = ResourceArchive.of(pluginKey, resourcePath);
    var entry = requireEntry(pluginKey, resourcePath);
    var expected = requireListedResource(entry, pluginKey, resourcePath);
    var archive = resourceFile(pluginKey, entry.version(), resourcePath);
    var destination = archive.resolveSibling(archive.getFileName() + EXTRACTED_SUFFIX);
    ConnectedResourceFetcher.deleteStaleExtractingDirectories(destination);
    var complete = destination.resolve(StaticResourceStorage.EXTRACTION_COMPLETE);
    if (isCompleteFor(complete, expected)) {
      return destination;
    }
    if (Files.isRegularFile(complete)) {
      // complete, but not from an archive verified against this hash (e.g. extracted before the hashes were bundled): extract again
      FileUtils.deleteQuietly(destination.toFile());
    }
    var extracting = destination.resolveSibling(ConnectedResourceFetcher.EXTRACTING_PREFIX + UUID.randomUUID());
    Path downloaded = null;
    try {
      Files.createDirectories(extracting);
      if (!ResourceIntegrity.matches(archive, expected)) {
        downloaded = downloader.download(resourceUrl(entry.downloadUrl(), resourcePath), archive);
        verifyDownload(downloaded, expected, pluginKey);
      }
      extractKeepingReadableArchive(format, downloaded == null ? archive : downloaded, archive, extracting);
      if (downloaded != null) {
        moveAtomically(downloaded, archive);
        downloaded = null;
      }
      Files.writeString(extracting.resolve(StaticResourceStorage.EXTRACTION_COMPLETE), expected.hash());
      publishExtraction(extracting, destination);
      if (!ConnectedResourceFetcher.extractionRemainsComplete(complete)) {
        throw new IOException("Extracted resource '" + resourcePath + "' for plugin '" + pluginKey + "' is incomplete");
      }
      return destination;
    } catch (IOException e) {
      throw new UncheckedIOException("Cannot extract '" + resourcePath + "' for plugin '" + pluginKey + "'", e);
    } finally {
      deleteQuietly(downloaded);
      FileUtils.deleteQuietly(extracting.toFile());
    }
  }

  /**
   * A ZIP plugin is exploded on binaries as {@code <aid>-<version>/plugin/<aid>-<version>.jar} next to
   * {@code <aid>-<version>/resources/...}, so the resources live in the sibling of the JAR's directory.
   */
  static String resourceUrl(String jarDownloadUrl, String resourcePath) {
    var resources = URI.create(jarDownloadUrl).resolve("../" + RESOURCES + "/");
    return resources.resolve(encodeResourcePath(resourcePath)).toString();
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

  /**
   * Extracts {@code source}, which is either the cached {@code archive} or a fresh download. On failure, an unreadable
   * source is deleted, and a readable fresh download is cached so the next call does not download it again.
   */
  private static void extractKeepingReadableArchive(ResourceArchive format, Path source, Path archive, Path destination) throws IOException {
    try {
      format.extract(source, destination);
    } catch (IOException | RuntimeException e) {
      if (!format.isReadable(source)) {
        FileUtils.deleteQuietly(source.toFile());
      } else if (!source.equals(archive)) {
        cacheQuietly(source, archive, e);
      }
      throw e;
    }
  }

  private static void cacheQuietly(Path download, Path archive, Exception extractionFailure) {
    try {
      moveAtomically(download, archive);
    } catch (IOException moveFailure) {
      extractionFailure.addSuppressed(moveFailure);
    }
  }

  /**
   * Only the files listed in the bundled manifest can be fetched, so this fails before any request for any other path.
   */
  private static StaticResource requireListedResource(CatalogEntry entry, String pluginKey, String resourcePath) {
    var manifest = entry.manifest();
    if (manifest == null) {
      throw new IllegalStateException("Plugin '" + pluginKey + "' has no bundled hashes for its resources");
    }
    return manifest.resource(resourcePath)
      .orElseThrow(() -> new IllegalStateException("Plugin '" + pluginKey + "' has no static resource '" + resourcePath + "'"));
  }

  private static boolean isCompleteFor(Path complete, StaticResource expected) {
    try {
      return Files.isRegularFile(complete) && Files.readString(complete).strip().equalsIgnoreCase(expected.hash());
    } catch (IOException e) {
      return false;
    }
  }

  private static void verifyDownload(Path download, StaticResource expected, String pluginKey) {
    ResourceIntegrity.verify(download, expected, "Static resource '" + expected.path() + "' for plugin '" + pluginKey + "'");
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
    if (BinariesArtifact.areDownloadsDisabled()) {
      return Optional.empty();
    }
    return BinariesArtifact.findByKey(pluginKey)
      .map(artifact -> new CatalogEntry(artifact.version(), artifact.downloadUrl(), ResourcesManifest.load(artifact.artifactKey()).orElse(null)));
  }

  private Path resourceFile(String pluginKey, String version, String resourcePath) {
    var resources = BinariesArtifactSource.versionDirectory(storageRoot, pluginKey, version).resolve(RESOURCES).normalize();
    var file = resources.resolve(resourcePath).normalize();
    if (!file.startsWith(resources)) {
      throw new IllegalArgumentException("Invalid static resource path: " + resourcePath);
    }
    return file;
  }

  /**
   * Creates the temporary file next to {@code target} only after the response succeeds, then streams the body into it.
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
    Path temporary;
    try {
      Files.createDirectories(target.getParent());
      temporary = StaticResourceStorage.createDownloadTemporary(target.getParent());
    } catch (IOException e) {
      throw new UncheckedIOException("Failed to download static resource from " + url, e);
    }
    try (var body = response.bodyAsStream()) {
      Files.copy(body, temporary, StandardCopyOption.REPLACE_EXISTING);
      return temporary;
    } catch (IOException e) {
      FileUtils.deleteQuietly(temporary.toFile());
      throw new UncheckedIOException("Failed to download static resource from " + url, e);
    }
  }

  private static void moveAtomically(Path source, Path target) throws IOException {
    try {
      Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    } catch (AtomicMoveNotSupportedException e) {
      Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
    }
  }

  private static void deleteQuietly(@Nullable Path path) {
    if (path != null) {
      FileUtils.deleteQuietly(path.toFile());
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

  /**
   * @param manifest the bundled hashes of the plugin files, null when none are bundled
   */
  record CatalogEntry(String version, String downloadUrl, @Nullable ResourcesManifest manifest) {
  }

  /**
   * Downloads {@code url} into a new temporary file next to {@code target} and returns that file.
   */
  @FunctionalInterface
  interface Downloader {
    Path download(String url, Path target) throws IOException;
  }

}

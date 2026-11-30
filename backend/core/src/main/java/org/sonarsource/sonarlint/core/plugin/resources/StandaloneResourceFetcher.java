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
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Optional;
import org.apache.commons.io.FileUtils;
import org.sonar.api.scanner.ResourceFetcher;
import org.sonar.api.utils.ZipUtils;
import org.sonarsource.sonarlint.core.http.HttpClientProvider;
import org.sonarsource.sonarlint.core.plugin.source.binaries.BinariesArtifact;
import org.sonarsource.sonarlint.core.serverconnection.storage.TarGzUtils;

/**
 * Downloads a standalone static resource from the directory that contains the catalog JAR.
 * Each call downloads the file again.
 */
public class StandaloneResourceFetcher implements ResourceFetcher {

  private final Downloader downloader;
  private final Catalog catalog;

  public StandaloneResourceFetcher(HttpClientProvider httpClientProvider) {
    this(url -> download(httpClientProvider, url), StandaloneResourceFetcher::findCatalogEntry);
  }

  StandaloneResourceFetcher(Downloader downloader) {
    this(downloader, StandaloneResourceFetcher::findCatalogEntry);
  }

  StandaloneResourceFetcher(Downloader downloader, Catalog catalog) {
    this.downloader = downloader;
    this.catalog = catalog;
  }

  @Override
  public Path fetch(String pluginKey, String resourcePath) {
    var entry = requireEntry(pluginKey, resourcePath);
    var bytes = downloader.download(resourceUrl(entry.urlPattern(), entry.version(), resourcePath));
    return writeTemporaryFile(resourcePath, bytes);
  }

  @Override
  public Path fetchAndExtract(String pluginKey, String resourcePath) {
    if (!isZip(resourcePath) && !isTarGz(resourcePath)) {
      throw new IllegalArgumentException(
        "Cannot extract '" + resourcePath + "' for plugin '" + pluginKey + "' because only zip and tar.gz resources are supported");
    }
    var archive = fetch(pluginKey, resourcePath);
    Path destination = null;
    try {
      destination = Files.createTempDirectory("sonarlint-resource-");
      extract(resourcePath, archive, destination);
      var extracted = destination;
      destination = null;
      return extracted;
    } catch (IOException e) {
      throw new UncheckedIOException("Cannot extract '" + resourcePath + "' for plugin '" + pluginKey + "'", e);
    } finally {
      if (destination != null) {
        FileUtils.deleteQuietly(destination.toFile());
      }
      FileUtils.deleteQuietly(archive.toFile());
    }
  }

  static String resourceUrl(String urlPattern, String version, String resourcePath) {
    var jarUrl = String.format(urlPattern, version, version);
    return URI.create(jarUrl).resolve(resourcePath).toString();
  }

  private CatalogEntry requireEntry(String pluginKey, String resourcePath) {
    validateResourcePath(resourcePath);
    return catalog.find(pluginKey)
      .orElseThrow(() -> new IllegalStateException("Plugin '" + pluginKey + "' is not available from binaries.sonarsource.com"));
  }

  private static Optional<CatalogEntry> findCatalogEntry(String pluginKey) {
    return BinariesArtifact.findByKey(pluginKey)
      .map(artifact -> new CatalogEntry(artifact.version(), artifact.urlPattern()));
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

  private static Path writeTemporaryFile(String resourcePath, byte[] bytes) {
    Path file = null;
    try {
      file = Files.createTempFile("sonarlint-resource-", "-" + Path.of(resourcePath).getFileName());
      Files.write(file, bytes);
      var written = file;
      file = null;
      return written;
    } catch (IOException e) {
      throw new UncheckedIOException("Cannot store static resource '" + resourcePath + "'", e);
    } finally {
      if (file != null) {
        FileUtils.deleteQuietly(file.toFile());
      }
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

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
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.zip.ZipFile;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream;
import org.sonar.api.utils.ZipUtils;
import org.sonarsource.sonarlint.core.serverconnection.storage.TarGzUtils;

/**
 * Archive handling shared by the connected and standalone resource fetchers: only zip, tar.gz and tgz resources can be
 * extracted, and both are unpacked the same way.
 */
final class ResourceArchives {

  private ResourceArchives() {
  }

  /**
   * Fails when {@code resourcePath} is neither a zip, a tar.gz nor a tgz archive.
   */
  static void requireExtractable(String pluginKey, String resourcePath) {
    if (!isZip(resourcePath) && !isTarGz(resourcePath)) {
      throw new IllegalArgumentException(
        "Cannot extract '" + resourcePath + "' for plugin '" + pluginKey + "' because only zip, tar.gz and tgz resources are supported");
    }
  }

  /**
   * Unpacks {@code archive} into {@code destination}, picking the format from the extension of {@code resourcePath}.
   */
  static void extract(String resourcePath, Path archive, Path destination) throws IOException {
    if (isZip(resourcePath)) {
      ZipUtils.unzip(archive.toFile(), destination.toFile());
    } else {
      TarGzUtils.extractTarGz(archive, destination);
    }
  }

  /**
   * Reads {@code archive} end to end without writing anything. When extraction fails, this tells a bad download, such as
   * a proxy error page, from a local write failure such as a full disk.
   */
  static boolean isReadable(String resourcePath, Path archive) {
    try {
      if (isZip(resourcePath)) {
        readZip(archive);
        return true;
      }
      return readTarGz(archive);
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

  /**
   * Reads every entry without writing anything. Like {@link TarGzUtils#extractTarGz}, it fails on an entry whose data
   * cannot be read. It does not check entry paths, so an archive with entries outside the target directory still counts
   * as readable: downloading it again would not help.
   */
  private static boolean readTarGz(Path archive) throws IOException {
    try (var tar = new TarArchiveInputStream(new GzipCompressorInputStream(new BufferedInputStream(Files.newInputStream(archive))))) {
      for (var entry = tar.getNextEntry(); entry != null; entry = tar.getNextEntry()) {
        if (!tar.canReadEntryData(entry)) {
          return false;
        }
        tar.transferTo(OutputStream.nullOutputStream());
      }
      return true;
    }
  }

  private static boolean isZip(String resourcePath) {
    return resourcePath.toLowerCase(Locale.ROOT).endsWith(".zip");
  }

  private static boolean isTarGz(String resourcePath) {
    var lowerCasePath = resourcePath.toLowerCase(Locale.ROOT);
    return lowerCasePath.endsWith(".tar.gz") || lowerCasePath.endsWith(".tgz");
  }

}

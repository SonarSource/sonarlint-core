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
import java.nio.file.Path;
import java.util.Locale;
import org.sonar.api.utils.ZipUtils;
import org.sonarsource.sonarlint.core.serverconnection.storage.TarGzUtils;

/**
 * Archive handling shared by the connected and standalone resource fetchers: only zip and tar.gz resources can be
 * extracted, and both are unpacked the same way.
 */
final class ResourceArchives {

  private ResourceArchives() {
  }

  /**
   * Fails when {@code resourcePath} is neither a zip nor a tar.gz archive.
   */
  static void requireExtractable(String pluginKey, String resourcePath) {
    if (!isZip(resourcePath) && !isTarGz(resourcePath)) {
      throw new IllegalArgumentException(
        "Cannot extract '" + resourcePath + "' for plugin '" + pluginKey + "' because only zip and tar.gz resources are supported");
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

  private static boolean isZip(String resourcePath) {
    return resourcePath.toLowerCase(Locale.ROOT).endsWith(".zip");
  }

  private static boolean isTarGz(String resourcePath) {
    return resourcePath.toLowerCase(Locale.ROOT).endsWith(".tar.gz");
  }

}

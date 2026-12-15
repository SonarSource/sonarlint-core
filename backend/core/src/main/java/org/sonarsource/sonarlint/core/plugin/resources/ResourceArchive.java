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
import java.util.Arrays;
import java.util.Locale;
import org.sonar.api.utils.ZipUtils;
import org.sonarsource.sonarlint.core.serverconnection.storage.TarGzUtils;

/**
 * The archive formats the connected and standalone resource fetchers can extract. The format is picked once, from the
 * extension of the resource path, and then used to extract the archive.
 */
enum ResourceArchive {
  ZIP(".zip") {
    @Override
    void extract(Path archive, Path destination) throws IOException {
      ZipUtils.unzip(archive.toFile(), destination.toFile());
    }
  },
  TAR_GZ(".tar.gz", ".tgz") {
    @Override
    void extract(Path archive, Path destination) throws IOException {
      TarGzUtils.extractTarGz(archive, destination);
    }
  };

  private final String[] extensions;

  ResourceArchive(String... extensions) {
    this.extensions = extensions;
  }

  /**
   * Picks the format from the extension of {@code resourcePath}, ignoring case.
   *
   * @throws IllegalArgumentException when {@code resourcePath} is neither a zip nor a tar.gz (or tgz) archive
   */
  static ResourceArchive of(String pluginKey, String resourcePath) {
    var lowerCasePath = resourcePath.toLowerCase(Locale.ROOT);
    return Arrays.stream(values())
      .filter(format -> Arrays.stream(format.extensions).anyMatch(lowerCasePath::endsWith))
      .findFirst()
      .orElseThrow(() -> new IllegalArgumentException(
        "Cannot extract '" + resourcePath + "' for plugin '" + pluginKey + "' because only zip, tar.gz and tgz resources are supported"));
  }

  /**
   * Unpacks {@code archive} into {@code destination}.
   */
  abstract void extract(Path archive, Path destination) throws IOException;
}

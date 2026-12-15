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
import java.nio.file.Files;
import java.nio.file.Path;
import org.apache.commons.codec.digest.DigestUtils;
import org.sonarsource.sonarlint.core.commons.log.SonarLintLogger;
import org.sonarsource.sonarlint.core.serverapi.plugins.StaticResource;

/**
 * Checks a downloaded file against the SHA-256 and the size of the {@link StaticResource} it should be.
 */
public final class ResourceIntegrity {

  private static final SonarLintLogger LOG = SonarLintLogger.get();

  private ResourceIntegrity() {
    // utility class
  }

  /**
   * A file that cannot be read does not match, so that the caller downloads it again.
   */
  public static boolean matches(Path file, StaticResource expected) {
    try {
      return Files.isRegularFile(file) && Files.size(file) == expected.size() && sha256(file).equalsIgnoreCase(expected.hash());
    } catch (IOException e) {
      LOG.debug("Cannot read {} to check its integrity: {}", file, e.getMessage());
      return false;
    }
  }

  /**
   * @throws IllegalStateException when the file is not the expected one
   */
  public static void verify(Path file, StaticResource expected, String description) {
    try {
      var size = Files.size(file);
      if (size != expected.size()) {
        throw new IllegalStateException(description + " has size " + size + ", expected " + expected.size());
      }
      var hash = sha256(file);
      if (!hash.equalsIgnoreCase(expected.hash())) {
        throw new IllegalStateException(description + " has SHA-256 " + hash + ", expected " + expected.hash());
      }
    } catch (IOException e) {
      throw new UncheckedIOException("Cannot read " + description, e);
    }
  }

  private static String sha256(Path file) throws IOException {
    try (var stream = Files.newInputStream(file)) {
      return DigestUtils.sha256Hex(stream);
    }
  }
}

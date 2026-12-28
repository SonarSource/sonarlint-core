/*
 * SonarLint Core - Server Connection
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
package org.sonarsource.sonarlint.core.serverconnection;

import org.sonarsource.sonarlint.core.commons.Version;

public class VersionUtils {

  private static final Version CURRENT_LTS_SHORT = Version.create("26.5");
  private static final Version CURRENT_LTS = Version.create("20" + CURRENT_LTS_SHORT);
  public static final Version MINIMAL_SUPPORTED_VERSION_SHORT = Version.create("25.1");
  public static final Version MINIMAL_SUPPORTED_VERSION = Version.create("2025.1");

  private VersionUtils() {
    // utility class
  }

  public static boolean satisfiesMinimalSupportedVersion(Version currentVersion) {
    return satisfiesMinimalSupportedVersion(currentVersion, MINIMAL_SUPPORTED_VERSION_SHORT, MINIMAL_SUPPORTED_VERSION);
  }

  static boolean satisfiesMinimalSupportedVersion(Version currentVersion, Version minimalShort, Version minimalFull) {
    if (usesFullYearNumbering(currentVersion)) {
      return currentVersion.compareToIgnoreQualifier(minimalFull) >= 0;
    }
    return currentVersion.compareToIgnoreQualifier(minimalShort) >= 0;
  }

  private static boolean usesFullYearNumbering(Version version) {
    return version.getMajor() >= 2000;
  }

  /**
   * Returns whether the given server version is in the grace period between the minimal supported version and the current LTS.
   * Versions below the minimal supported version or at/above the current LTS are excluded.
   */
  public static boolean isVersionSupportedDuringGracePeriod(Version currentVersion) {
    return (currentVersion.compareToIgnoreQualifier(MINIMAL_SUPPORTED_VERSION_SHORT) >= 0 && currentVersion.compareTo(CURRENT_LTS_SHORT) < 0)
      || (currentVersion.compareToIgnoreQualifier(MINIMAL_SUPPORTED_VERSION) >= 0 && currentVersion.compareTo(CURRENT_LTS) < 0);
  }

  public static Version getCurrentLts() {
    return CURRENT_LTS;
  }

  public static Version getCurrentCommunityBuildLts() {
    return CURRENT_LTS_SHORT;
  }
}

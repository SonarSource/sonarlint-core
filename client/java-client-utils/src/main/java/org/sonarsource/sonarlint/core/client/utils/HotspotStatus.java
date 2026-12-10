/*
 * SonarLint Core - Java Client Utils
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
package org.sonarsource.sonarlint.core.client.utils;

/**
 * @deprecated since 12.6, for removal when SonarQube Server 2028.1 ships.
 * Security hotspots have migrated to issues on SonarQube Cloud, SonarQube Server 2026.5+, and SonarQube Community Build 26.8+.
 * Use {@link IssueResolutionStatus} instead.
 */
@Deprecated(since = "12.6")
public enum HotspotStatus {
  // order is important here, it will be applied in the UI
  TO_REVIEW("To Review", "This Security Hotspot needs to be reviewed to assess whether the code poses a risk."),
  ACKNOWLEDGED("Acknowledged", "The code has been reviewed and does pose a risk. A fix is required."),
  FIXED("Fixed", "The code has been modified to follow recommended secure coding practices."),
  SAFE("Safe", "The code has been reviewed and does not pose a risk. It does not need to be modified.");

  private final String title;
  private final String description;

  HotspotStatus(String title, String description) {
    this.title = title;
    this.description = description;
  }

  public String getTitle() {
    return title;
  }

  public String getDescription() {
    return description;
  }

  public static HotspotStatus fromDto(org.sonarsource.sonarlint.core.rpc.protocol.backend.hotspot.HotspotStatus rpcEnum) {
    switch (rpcEnum) {
      case TO_REVIEW:
        return TO_REVIEW;
      case ACKNOWLEDGED:
        return ACKNOWLEDGED;
      case FIXED:
        return FIXED;
      case SAFE:
        return SAFE;
      default:
        throw new IllegalArgumentException("Unknown status: " + rpcEnum);
    }
  }
}

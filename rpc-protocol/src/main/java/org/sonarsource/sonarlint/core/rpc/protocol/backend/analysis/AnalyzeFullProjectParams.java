/*
 * SonarLint Core - RPC Protocol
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
package org.sonarsource.sonarlint.core.rpc.protocol.backend.analysis;

public class AnalyzeFullProjectParams {

  private final String configScopeId;
  private final boolean hotspotsOnly;

  public AnalyzeFullProjectParams(String configScopeId) {
    this.configScopeId = configScopeId;
    this.hotspotsOnly = false;
  }

  /**
   * @deprecated since 12.6, for removal when SonarQube Server 2028.1 ships.
   * Security hotspots have migrated to issues on SonarQube Cloud, SonarQube Server 2026.5+, and SonarQube Community Build 26.8+.
   * Use {@link #AnalyzeFullProjectParams(String)} instead.
   */
  @Deprecated(since = "12.6")
  public AnalyzeFullProjectParams(String configScopeId, boolean hotspotsOnly) {
    this.configScopeId = configScopeId;
    this.hotspotsOnly = hotspotsOnly;
  }

  public String getConfigScopeId() {
    return configScopeId;
  }

  /**
   * @deprecated since 12.6, for removal when SonarQube Server 2028.1 ships.
   * Security hotspots have migrated to issues on SonarQube Cloud, SonarQube Server 2026.5+, and SonarQube Community Build 26.8+.
   * Use {@link #AnalyzeFullProjectParams(String)} instead.
   */
  @Deprecated(since = "12.6")
  public boolean isHotspotsOnly() {
    return hotspotsOnly;
  }
}

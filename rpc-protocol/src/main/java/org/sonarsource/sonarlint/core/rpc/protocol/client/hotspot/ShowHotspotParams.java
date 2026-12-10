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
package org.sonarsource.sonarlint.core.rpc.protocol.client.hotspot;

/**
 * @deprecated since 12.6, for removal when SonarQube Server 2028.1 ships.
 * Security hotspots have migrated to issues on SonarQube Cloud, SonarQube Server 2026.5+, and SonarQube Community Build 26.8+.
 * Use {@link org.sonarsource.sonarlint.core.rpc.protocol.client.issue.ShowIssueParams} instead.
 */
@Deprecated(since = "12.6")
public class ShowHotspotParams {
  private final String configurationScopeId;
  private final HotspotDetailsDto hotspotDetails;

  public ShowHotspotParams(String configurationScopeId, HotspotDetailsDto hotspotDetails) {
    this.configurationScopeId = configurationScopeId;
    this.hotspotDetails = hotspotDetails;
  }

  public String getConfigurationScopeId() {
    return configurationScopeId;
  }

  public HotspotDetailsDto getHotspotDetails() {
    return hotspotDetails;
  }
}

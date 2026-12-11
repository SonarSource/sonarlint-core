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
package org.sonarsource.sonarlint.core.rpc.protocol.client.event;

import java.nio.file.Path;

/**
 * @deprecated since 12.6, for removal when SonarQube Server 2028.1 ships.
 * Parameter of {@link org.sonarsource.sonarlint.core.rpc.protocol.SonarLintRpcClient#didReceiveServerHotspotEvent(DidReceiveServerHotspotEvent)}
 * (unused since 10.3; events are handled by the backend and security hotspots have migrated to issues on
 * SonarQube Cloud, SonarQube Server 2026.5+, and SonarQube Community Build 26.8+).
 */
@Deprecated(since = "12.6")
public class DidReceiveServerHotspotEvent {

  private final String connectionId;
  private final String sonarProjectKey;
  private final Path ideFilePath;

  public DidReceiveServerHotspotEvent(String connectionId, String sonarProjectKey, Path serverFilePath) {
    this.connectionId = connectionId;
    this.sonarProjectKey = sonarProjectKey;
    this.ideFilePath = serverFilePath;
  }

  public String getConnectionId() {
    return connectionId;
  }

  public String getSonarProjectKey() {
    return sonarProjectKey;
  }

  public Path getIdeFilePath() {
    return ideFilePath;
  }
}

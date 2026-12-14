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
package org.sonarsource.sonarlint.core.rpc.protocol.backend.hotspot;

import java.util.concurrent.CompletableFuture;
import org.eclipse.lsp4j.jsonrpc.services.JsonNotification;
import org.eclipse.lsp4j.jsonrpc.services.JsonRequest;
import org.eclipse.lsp4j.jsonrpc.services.JsonSegment;

/**
 * @deprecated since 12.6, for removal when SonarQube Server 2028.1 ships.
 * Security hotspots have migrated to issues on SonarQube Cloud, SonarQube Server 2026.5+, and SonarQube Community Build 26.8+.
 * Use {@link org.sonarsource.sonarlint.core.rpc.protocol.backend.issue.IssueRpcService} instead.
 */
@Deprecated(since = "12.6")
@JsonSegment("hotspot")
public interface HotspotRpcService {

  /**
   * @deprecated since 12.6, for removal when SonarQube Server 2028.1 ships.
   * Security hotspots have migrated to issues on SonarQube Cloud, SonarQube Server 2026.5+, and SonarQube Community Build 26.8+.
   * There is no direct issue equivalent; see {@link org.sonarsource.sonarlint.core.rpc.protocol.backend.issue.IssueRpcService}.
   */
  @Deprecated(since = "12.6")
  @JsonNotification
  void openHotspotInBrowser(OpenHotspotInBrowserParams params);

  /**
   * <p>Request if the local detection of hotspots is supported. It is the case when the configuration scope provided as a parameter is bound.</p>
   * <p>
   * If the configuration scope has no effective binding, local detection is not supported. The corresponding reason will be returned in the response.
   * </p>
   * <p>
   * This method will fail if:
   * <ul>
   *   <li>the provided configuration scope is unknown</li>
   *   <li>the configuration scope is bound to an unknown connection</li>
   * </ul>
   * In those cases, a failed future will be returned.
   * </p>
   *
   * @deprecated since 12.6, for removal when SonarQube Server 2028.1 ships.
   * Security hotspots have migrated to issues on SonarQube Cloud, SonarQube Server 2026.5+, and SonarQube Community Build 26.8+.
   * There is no direct issue equivalent; local issue detection does not require a separate hotspot check and security hotspots are reported as regular issues via
   * {@link org.sonarsource.sonarlint.core.rpc.protocol.SonarLintRpcClient#raiseIssues(org.sonarsource.sonarlint.core.rpc.protocol.client.issue.RaiseIssuesParams)}.
   */
  @Deprecated(since = "12.6")
  @JsonRequest
  CompletableFuture<CheckLocalDetectionSupportedResponse> checkLocalDetectionSupported(CheckLocalDetectionSupportedParams params);

  /**
   * Checks if the user has permission to change the hotspot review status.
   * Also returns the list of allowed statuses.The list differs between SonarQube and SonarCloud, so different values will be returned based on the connectionId:
   * <ul>
   *   <li>For SonarCloud, the allowed statuses are {@link HotspotStatus#TO_REVIEW}, {@link HotspotStatus#SAFE} and {@link HotspotStatus#FIXED}</li>
   *   <li>For SonarQube, on top of the previous ones, the {@link HotspotStatus#ACKNOWLEDGED} status is also allowed</li>
   * </ul>
   * <p>
   * This method will fail if:
   * <ul>
   *   <li>there is a communication problem with the server: network outage, server is down, unauthorized</li>
   *   <li>the connectionId provided as a parameter is unknown</li>
   * </ul>
   * In those cases, a failed future will be returned.
   * </p>
   *
   * @deprecated since 12.6, for removal when SonarQube Server 2028.1 ships.
   * Security hotspots have migrated to issues on SonarQube Cloud, SonarQube Server 2026.5+, and SonarQube Community Build 26.8+.
   * Use {@link org.sonarsource.sonarlint.core.rpc.protocol.backend.issue.IssueRpcService#checkStatusChangePermitted(org.sonarsource.sonarlint.core.rpc.protocol.backend.issue.CheckStatusChangePermittedParams)} instead.
   */
  @Deprecated(since = "12.6")
  @JsonRequest
  CompletableFuture<CheckStatusChangePermittedResponse> checkStatusChangePermitted(CheckStatusChangePermittedParams params);

  /**
   * <p>This method achieves several things:
   * <ul>
   *   <li>Changes the hotspot status on the SonarQube/SonarCloud bound to the provided configuration scope</li>
   *   <li>Updates the hotspot status in the local storage</li>
   *   <li>Increments the 'hotspot.status_changed_count' counter for telemetry</li>
   * </ul>
   * </p>
   * <p>
   * This method will fail if:
   * <ul>
   *   <li>there is a communication problem with the server: network outage, server is down, unauthorized</li>
   * </ul>
   * In those cases, a failed future will be returned.
   * </p>
   * <p>
   * This method will silently deal with the following conditions:
   * <ul>
   *   <li>the provided configuration scope ID is unknown</li>
   *   <li>the connection bound to the configuration scope is unknown</li>
   *   <li>the hotspotKey is not found in the local storage</li>
   * </ul>
   * In those cases, a completed future will be returned.
   * </p>
   *
   * @deprecated since 12.6, for removal when SonarQube Server 2028.1 ships.
   * Security hotspots have migrated to issues on SonarQube Cloud, SonarQube Server 2026.5+, and SonarQube Community Build 26.8+.
   * Use {@link org.sonarsource.sonarlint.core.rpc.protocol.backend.issue.IssueRpcService#changeStatus(org.sonarsource.sonarlint.core.rpc.protocol.backend.issue.ChangeIssueStatusParams)} instead.
   */
  @Deprecated(since = "12.6")
  @JsonRequest
  CompletableFuture<Void> changeStatus(ChangeHotspotStatusParams params);
}

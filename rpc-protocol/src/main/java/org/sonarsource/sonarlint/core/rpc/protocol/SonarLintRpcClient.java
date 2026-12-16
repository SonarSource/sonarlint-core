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
package org.sonarsource.sonarlint.core.rpc.protocol;

import java.util.concurrent.CompletableFuture;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseErrorCode;
import org.eclipse.lsp4j.jsonrpc.services.JsonNotification;
import org.eclipse.lsp4j.jsonrpc.services.JsonRequest;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.connection.ConnectionRpcService;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.connection.config.DidChangeCredentialsParams;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.ClientConstantInfoDto;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.InitializeParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.OpenUrlInBrowserParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.analysis.DidChangeAnalysisReadinessParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.analysis.DidDetectSecretParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.analysis.GetFileExclusionsParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.analysis.GetFileExclusionsResponse;
import org.sonarsource.sonarlint.core.rpc.protocol.client.analysis.GetInferredAnalysisPropertiesParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.analysis.GetInferredAnalysisPropertiesResponse;
import org.sonarsource.sonarlint.core.rpc.protocol.client.binding.AssistBindingParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.binding.AssistBindingResponse;
import org.sonarsource.sonarlint.core.rpc.protocol.client.binding.NoBindingSuggestionFoundParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.binding.SuggestBindingParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.branch.DidChangeMatchedSonarProjectBranchParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.branch.MatchProjectBranchParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.branch.MatchProjectBranchResponse;
import org.sonarsource.sonarlint.core.rpc.protocol.client.branch.MatchSonarProjectBranchParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.branch.MatchSonarProjectBranchResponse;
import org.sonarsource.sonarlint.core.rpc.protocol.client.connection.AssistCreatingConnectionParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.connection.AssistCreatingConnectionResponse;
import org.sonarsource.sonarlint.core.rpc.protocol.client.connection.GetCredentialsParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.connection.GetCredentialsResponse;
import org.sonarsource.sonarlint.core.rpc.protocol.client.connection.SuggestConnectionParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.embeddedserver.EmbeddedServerStartedParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.event.DidReceiveServerHotspotEvent;
import org.sonarsource.sonarlint.core.rpc.protocol.client.fix.ShowFixSuggestionParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.fs.GetBaseDirParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.fs.GetBaseDirResponse;
import org.sonarsource.sonarlint.core.rpc.protocol.client.fs.ListFilesParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.fs.ListFilesResponse;
import org.sonarsource.sonarlint.core.rpc.protocol.client.hotspot.DidChangeHotspotsAvailabilityParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.hotspot.RaiseHotspotsParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.hotspot.ShowHotspotsMigrationMessageParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.hotspot.ShowHotspotParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.http.CheckServerTrustedParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.http.CheckServerTrustedResponse;
import org.sonarsource.sonarlint.core.rpc.protocol.client.http.GetProxyPasswordAuthenticationParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.http.GetProxyPasswordAuthenticationResponse;
import org.sonarsource.sonarlint.core.rpc.protocol.client.http.SelectProxiesParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.http.SelectProxiesResponse;
import org.sonarsource.sonarlint.core.rpc.protocol.client.info.GetClientLiveInfoResponse;
import org.sonarsource.sonarlint.core.rpc.protocol.client.issue.RaiseIssuesParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.issue.ShowIssueParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.log.LogParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.message.ShowMessageParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.message.ShowMessageRequestParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.message.ShowMessageRequestResponse;
import org.sonarsource.sonarlint.core.rpc.protocol.client.message.ShowSoonUnsupportedMessageParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.plugin.DidChangePluginStatusesParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.plugin.DidSkipLoadingPluginParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.progress.ReportProgressParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.progress.StartProgressParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.language.SuggestEnablingLanguagesParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.promotion.PromoteExtraEnabledLanguagesInConnectedModeParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.sca.DidChangeDependencyRisksParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.smartnotification.ShowSmartNotificationParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.sync.DidSynchronizeConfigurationScopeParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.sync.InvalidTokenParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.taint.vulnerability.DidChangeTaintVulnerabilitiesParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.telemetry.TelemetryClientLiveAttributesResponse;

/**
 * This interface defines the RPC requests or notifications the backend can call on the client.
 */
public interface SonarLintRpcClient {

  /**
   * Suggest a list of binding suggestions for each eligible configuration scope,
   * based on registered connections, config scope, binding clues, and git remote URL.
   * Scopes without any available suggestions are automatically excluded from the results.
   */
  @JsonNotification
  void suggestBinding(SuggestBindingParams params);

  /**
   * Suggest to create a connection and a binding to the client
   */
  @JsonNotification
  void suggestConnection(SuggestConnectionParams params);

  @JsonNotification
  void openUrlInBrowser(OpenUrlInBrowserParams params);

  /**
   * Display a message to the user, usually in a small notification.
   * The message is informative and does not imply applying an action.
   */
  @JsonNotification
  void showMessage(ShowMessageParams params);

  /**
   * Display a message to the user, usually in a small notification.
   * This message has options that the user can pick from. Once user clicked on option, its String key is returned.
   * If the user explicitly dismisses/closes the notification without clicking option, then the selectedKey in the ShowMessageRequestResponse
   * will be null AND closedByUser will be true.
   * IMPORTANT: As users might not react to the notification at all, the returned future might block for an indefinite amount of time.
   * So the caller should not block waiting for the result, but provide a callback instead.
   */
  @JsonRequest
  default CompletableFuture<ShowMessageRequestResponse> showMessageRequest(ShowMessageRequestParams params) {
    return CompletableFuture.completedFuture(new ShowMessageRequestResponse(null, false));
  }

  @JsonNotification
  void log(LogParams params);

  /**
   * Display a one-time message to the user as a small notification.
   * The message is informative and a link to the documentation should be available.
   * The one-time mechanism should be handled on the client side (via a "Don't show again" button for example).
   * There is an in-memory cache for the pair of connection ID + version that were already seen on the core side, but it is cleared after each restart.
   */
  @JsonNotification
  void showSoonUnsupportedMessage(ShowSoonUnsupportedMessageParams params);

  @JsonNotification
  void showSmartNotification(ShowSmartNotificationParams params);

  /**
   * Ask the client to provide its dynamic info that can change during the runtime. This is used as a complement to
   * static information provided during {@link SonarLintRpcServer#initialize(InitializeParams)}
   * in {@link ClientConstantInfoDto}.
   */
  @JsonRequest
  CompletableFuture<GetClientLiveInfoResponse> getClientLiveInfo();

  /**
   * @deprecated since 12.6, for removal when SonarQube Server 2028.1 ships.
   * Security hotspots have migrated to issues on SonarQube Cloud, SonarQube Server 2026.5+, and SonarQube Community Build 26.8+.
   * Use {@link #showIssue(ShowIssueParams)} instead.
   */
  @Deprecated(since = "12.6")
  @JsonNotification
  void showHotspot(ShowHotspotParams params);

  /**
   * Sends a notification to the client to show a specific issue (specified by {@link ShowIssueParams}) in the IDE
   */
  @JsonNotification
  void showIssue(ShowIssueParams params);

  /**
   * Sends a notification to the client to show a fix suggestion (specific by {@link ShowFixSuggestionParams}) for a specific issue in the IDE
   */
  @JsonNotification
  default void showFixSuggestion(ShowFixSuggestionParams params) {

  }

  /**
   * Can be triggered by the backend when trying to handle a feature that needs a connection, e.g. open hotspot.
   *
   * @return the response to this connection creation assist request, that contains the new connection. The client can cancel the request if the user stops the creation process.
   * When cancelling the request from the client side, the error code should be {@link org.eclipse.lsp4j.jsonrpc.messages.ResponseErrorCode#ServerCancelled}
   */
  @JsonRequest
  CompletableFuture<AssistCreatingConnectionResponse> assistCreatingConnection(AssistCreatingConnectionParams params);

  /**
   * Can be triggered by the backend when trying to handle a feature that needs a bound project, e.g. open hotspot.
   *
   * @return the response to this binding assist request, that contains the bound project. The client can cancel the request if the user stops the binding process.
   * When cancelling the request from the client side, the error code should be {@link org.eclipse.lsp4j.jsonrpc.messages.ResponseErrorCode#ServerCancelled}
   */
  @JsonRequest
  CompletableFuture<AssistBindingResponse> assistBinding(AssistBindingParams params);

  /**
   * Requests the client to start showing progress to users.
   * If there is an error while creating the corresponding UI, clients can fail the returned future.
   * Tasks requesting the start of the progress should wait for the client to answer before continuing.
   */
  @JsonRequest
  CompletableFuture<Void> startProgress(StartProgressParams params);

  /**
   * Reports progress to the client.
   */
  @JsonNotification
  void reportProgress(ReportProgressParams params);

  @JsonNotification
  void didSynchronizeConfigurationScopes(DidSynchronizeConfigurationScopeParams params);

  /**
   * @throws org.eclipse.lsp4j.jsonrpc.ResponseErrorException with {@link org.sonarsource.sonarlint.core.rpc.protocol.SonarLintRpcErrorCode#CONNECTION_NOT_FOUND} if the connection doesn't exist on the client side
   */
  @JsonRequest
  CompletableFuture<GetCredentialsResponse> getCredentials(GetCredentialsParams params);

  @JsonRequest
  CompletableFuture<TelemetryClientLiveAttributesResponse> getTelemetryLiveAttributes();

  @JsonRequest
  CompletableFuture<SelectProxiesResponse> selectProxies(SelectProxiesParams params);

  /**
   * @throws org.eclipse.lsp4j.jsonrpc.ResponseErrorException with {@link ResponseErrorCode#InvalidParams} if the targetHostUrl is not a valid URL
   */
  @JsonRequest
  CompletableFuture<GetProxyPasswordAuthenticationResponse> getProxyPasswordAuthentication(GetProxyPasswordAuthenticationParams params);

  @JsonRequest
  CompletableFuture<CheckServerTrustedResponse> checkServerTrusted(CheckServerTrustedParams params);

  /**
   * @deprecated since 10.3, for removal when SonarQube Server 2028.1 ships.
   * Should have no-op implementation until method is removed, since events are handled by the backend and
   * security hotspots have migrated to issues on SonarQube Cloud, SonarQube Server 2026.5+, and SonarQube Community Build 26.8+.
   */
  @Deprecated(since = "10.3")
  @JsonNotification
  void didReceiveServerHotspotEvent(DidReceiveServerHotspotEvent params);

  @JsonRequest
  CompletableFuture<MatchSonarProjectBranchResponse> matchSonarProjectBranch(MatchSonarProjectBranchParams params);

  /**
   * @deprecated Should not be implemented as it is not used anymore
   */
  @Deprecated(since = "10.23", forRemoval = true)
  @JsonRequest
  default CompletableFuture<MatchProjectBranchResponse> matchProjectBranch(MatchProjectBranchParams params) {
    return CompletableFuture.completedFuture(new MatchProjectBranchResponse(true));
  }

  @JsonNotification
  void didChangeMatchedSonarProjectBranch(DidChangeMatchedSonarProjectBranchParams params);

  /**
   * Returns the base dir for the given configuration scope.
   * Can be null if the configuration scope does not correspond to a file system
   */
  @JsonRequest
  CompletableFuture<GetBaseDirResponse> getBaseDir(GetBaseDirParams params);

  /**
   * Must return all file paths for the given configuration scope.
   */
  @JsonRequest
  CompletableFuture<ListFilesResponse> listFiles(ListFilesParams params);

  /**
   * Called whenever there is a change in the list of taint vulnerabilities of a configuration scope. The change can be caused by:
   * <ul>
   *   <li>a synchronization</li>
   *   <li>a server event</li>
   *   <li>a taint vulnerability has been resolved by the client</li>
   *   <li>a vulnerability was on new code and is not anymore</li>
   * </ul>
   */
  @JsonNotification
  void didChangeTaintVulnerabilities(DidChangeTaintVulnerabilitiesParams params);

  /**
   * Called whenever there is a change in the list of dependency risks of a configuration scope. The change can be caused by:
   * <ul>
   *   <li>a synchronization</li>
   * </ul>
   */
  @JsonNotification
  void didChangeDependencyRisks(DidChangeDependencyRisksParams params);

  @JsonNotification
  void noBindingSuggestionFound(NoBindingSuggestionFoundParams params);

  /**
   * Called when the backend is ready for analyzes to be triggered. The client is supposed to start analyzes only after receiving this notification.
   * The backend can also notify clients if analyzes become un-ready to be triggered. It can be the case when changing the binding and conditions are not met yet (e.g. no storage)
   */
  @JsonNotification
  void didChangeAnalysisReadiness(DidChangeAnalysisReadinessParams params);

  /**
   * Called when it is determined whether Security Hotspots are still possible for a configuration scope, and each time that changes.
   * The first notification for a scope is sent once the backend can tell (for a bound scope, after the analyzers of its connection are loaded),
   * so clients should treat hotspots as available until they are told otherwise.
   * It is {@code false} for a scope that is not bound, when none of the analyzers loaded for the connection contributes a Security Hotspot rule,
   * and when the server does not expose the hotspot API. The IDE can use it to hide the Security Hotspots UI.
   */
  @JsonNotification
  default void didChangeHotspotsAvailability(DidChangeHotspotsAvailabilityParams params) {
  }

  /**
   * Called once per connection when a SonarQube Server or Community Build connection no longer has Security Hotspots to show
   * (see {@link #didChangeHotspotsAvailability(DidChangeHotspotsAvailabilityParams)}) but its server still holds hotspots
   * for the bound project, reviewed ones included: an administrator has to migrate them to issues.
   * The client is expected to show the text with a link to the docs, and to remember "do not show again" for the ID: the core
   * only keeps an in-memory record of what it already sent, which is cleared after each restart.
   * The ID is made of the connection ID only, so a connection ID reused for another server stays dismissed.
   * The configuration scope is only a place to show the message: it is the first unavailable scope bound to the connection that
   * the backend finds, not the only one concerned, so the "do not show again" choice should not be stored per scope.
   */
  @JsonNotification
  default void showHotspotsMigrationMessage(ShowHotspotsMigrationMessageParams params) {
  }

  /**
   * Called when clients should update the issues list in the UI. This can happen in several situations:
   * <ul>
   *   <li>when an analysis ends</li>
   *   <li>in the middle of an analysis, when issues are raised (issue streaming)</li>
   *   <li>when an issue changes on the server, e.g. when it is resolved</li>
   * </ul>
   * The parameters contain a Map of issues by file URI. On SonarQube Cloud, SonarQube Server 2026.5+, and SonarQube Community Build 26.8+,
   * former security hotspots are reported as regular issues here; on older servers, legacy Security Hotspots are reported via {@link #raiseHotspots(RaiseHotspotsParams)}.
   * If a file does not have any issues, its URI is mapped to an empty list.
   * Files that were excluded prior to an analysis will not appear in the map.
   * The Map contains all known issues so far. It is up to the client to apply some filtering in the UI if needed, e.g. to display issues on open files only.
   * This method might be called in the context of issue streaming, so it might be called frequently.
   */
  @JsonNotification
  default void raiseIssues(RaiseIssuesParams params) {
  }

  /**
   * Called when clients should update the hotspots list in the UI. This can happen in several situations:
   * <ul>
   *   <li>when an analysis ends</li>
   *   <li>in the middle of an analysis, when hotspots are raised (issue streaming)</li>
   *   <li>when a hotspot changes on the server, e.g. when it is resolved</li>
   * </ul>
   * The parameters contain a Map of Security Hotspots by file URI.
   * If a file does not have any hotspots, its URI is mapped to an empty list.
   * Files that were excluded prior to an analysis will not appear in the map.
   * The Map contains all known Security Hotspots so far. It is up to the client to apply some filtering in the UI if needed, e.g. to display Security Hotspots on open files only.
   * This method might be called in the context of issue streaming, so it might be called frequently.
   *
   * @deprecated since 12.6, for removal when SonarQube Server 2028.1 ships.
   * Security hotspots have migrated to issues on SonarQube Cloud, SonarQube Server 2026.5+, and SonarQube Community Build 26.8+.
   * Use {@link #raiseIssues(RaiseIssuesParams)} instead.
   */
  @Deprecated(since = "12.6")
  @JsonNotification
  default void raiseHotspots(RaiseHotspotsParams params) {
  }

  /**
   * Called at the end of an analysis when a language was supposed to be analyzed but the corresponding plugin could not be loaded.
   * The skip reason is provided in the parameters.
   * Clients are expected to display a visual notification to users, ideally suggesting them fixes.
   * This method is called only once per session per skipped plugin.
   * Clients can decide to persist that they already notified the user, and can skip showing the notification for next sessions.
   */
  @JsonNotification
  default void didSkipLoadingPlugin(DidSkipLoadingPluginParams params) {
  }

  /**
   * Called during an analysis when a secret is detected in user code.
   * Clients are expected to display a visual notification to users.
   * This method might be called after each analysis.
   * Clients can decide to persist that they already notified the user, and can skip showing the notification.
   */
  @JsonNotification
  default void didDetectSecret(DidDetectSecretParams params) {
  }

  /**
   * Called after an analysis in standalone mode when languages supported only in connected mode were detected.
   * Clients are expected to display a visual notification to users.
   * A promotion might be sent after each analysis, even for languages that were already promoted.
   * Clients can decide to persist that they already notified the user, and can skip showing the notification.
   */
  @JsonNotification
  default void promoteExtraEnabledLanguagesInConnectedMode(PromoteExtraEnabledLanguagesInConnectedModeParams params) {
  }

  /**
   * Called when files of a supported language are present and the user has not enabled that language.
   * Sent at most once per language while a scope stays open. Clients should offer to enable the languages and remember dismissals.
   */
  @JsonNotification
  default void suggestEnablingLanguages(SuggestEnablingLanguagesParams params) {
  }

  /**
   *  Called before every analysis to update the backend with analysis properties inferred by the client.
   *  Example of such properties: sonar.java.* configurations
   *  @param params configuration scope ID
   *  @return inferred analysis properties
   */
  @JsonRequest
  CompletableFuture<GetInferredAnalysisPropertiesResponse> getInferredAnalysisProperties(GetInferredAnalysisPropertiesParams params);

  /**
   * Returns the file exclusion patterns in glob format.
   * Can be empty set if there is no exclusion
   */
  @JsonRequest
  CompletableFuture<GetFileExclusionsResponse> getFileExclusions(GetFileExclusionsParams params);

  /**
   * This notification is called when an invalid token is used for a given connection. It can happen in two cases:
   * <ul>
   *   <li>An HTTP request is made and the response status code is 401</li>
   *   <li>The client does not return valid credentials from getCredentials (e.g. unexpected null fields)</li>
   * </ul>
   * In both cases, the notification will be called once. No further HTTP requests attempts will be made for this connection,
   * until credentials are changed via {@link ConnectionRpcService#didChangeCredentials(DidChangeCredentialsParams)}
   */
  @JsonNotification
  default void invalidToken(InvalidTokenParams params) {
  }

  @JsonNotification
  default void embeddedServerStarted(EmbeddedServerStartedParams params) {
  }

  /**
   * Called whenever the status of one or more analyzer plugins changes.
   * This can happen when plugins are loaded, unloaded, synced from a connection, or when a connection is removed.
   * The parameters contain the full updated list of plugin statuses (one entry per known language).
   * Clients should use this to refresh the "Supported Languages" panel.
   */
  @JsonNotification
  default void didChangePluginStatuses(DidChangePluginStatusesParams params) {
  }

}

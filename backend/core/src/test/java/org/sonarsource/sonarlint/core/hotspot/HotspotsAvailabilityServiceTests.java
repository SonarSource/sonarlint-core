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
package org.sonarsource.sonarlint.core.hotspot;

import com.google.common.util.concurrent.MoreExecutors;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.mockito.ArgumentCaptor;
import org.sonarsource.sonarlint.core.commons.log.SonarLintLogTester;
import org.sonarsource.sonarlint.core.event.BindingConfigChangedEvent;
import org.sonarsource.sonarlint.core.event.ConfigurationScopeRemovedEvent;
import org.sonarsource.sonarlint.core.event.ConfigurationScopesAddedWithBindingEvent;
import org.sonarsource.sonarlint.core.event.ConnectionConfigurationRemovedEvent;
import org.sonarsource.sonarlint.core.event.ConnectionConfigurationUpdatedEvent;
import org.sonarsource.sonarlint.core.event.ConnectionCredentialsChangedEvent;
import org.sonarsource.sonarlint.core.event.HotspotsAvailabilityChangedEvent;
import org.sonarsource.sonarlint.core.plugin.DownloadBatch;
import org.sonarsource.sonarlint.core.plugin.PluginStatusesChangedEvent;
import org.sonarsource.sonarlint.core.plugin.PluginsConfiguration;
import org.sonarsource.sonarlint.core.plugin.PluginsReloadedEvent;
import org.sonarsource.sonarlint.core.plugin.PluginsRepository;
import org.sonarsource.sonarlint.core.repository.config.BindingConfiguration;
import org.sonarsource.sonarlint.core.repository.config.ConfigurationRepository;
import org.sonarsource.sonarlint.core.repository.config.ConfigurationScope;
import org.sonarsource.sonarlint.core.repository.config.ConfigurationScopeWithBinding;
import org.sonarsource.sonarlint.core.repository.connection.ConnectionConfigurationRepository;
import org.sonarsource.sonarlint.core.repository.connection.SonarQubeConnectionConfiguration;
import org.sonarsource.sonarlint.core.repository.rules.RulesRepository;
import org.sonarsource.sonarlint.core.rpc.protocol.SonarLintRpcClient;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.BackendCapability;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.InitializeParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.hotspot.DidChangeHotspotsAvailabilityParams;
import org.sonarsource.sonarlint.core.serverconnection.SonarServerSettingsChangedEvent;
import org.sonarsource.sonarlint.core.sync.ConnectionSynchronizationFinishedEvent;
import org.sonarsource.sonarlint.core.sync.HotspotApiAvailabilityObservedEvent;
import org.springframework.context.ApplicationEventPublisher;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.BackendCapability.FULL_SYNCHRONIZATION;
import static org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.BackendCapability.SECURITY_HOTSPOTS;

class HotspotsAvailabilityServiceTests {

  @RegisterExtension
  private static final SonarLintLogTester logTester = new SonarLintLogTester();

  private static final String CONNECTION_ID = "conn1";
  private static final String PROJECT_KEY = "proj1";
  private static final String SCOPE_ID = "scope1";

  private RulesRepository rulesRepository;
  private PluginsRepository pluginsRepository;
  private ConfigurationRepository configurationRepository;
  private ConnectionConfigurationRepository connectionConfigurationRepository;
  private SonarLintRpcClient client;
  private ApplicationEventPublisher eventPublisher;

  @BeforeEach
  void setUp() {
    rulesRepository = mock(RulesRepository.class);
    pluginsRepository = new PluginsRepository();
    configurationRepository = new ConfigurationRepository();
    connectionConfigurationRepository = new ConnectionConfigurationRepository();
    client = mock(SonarLintRpcClient.class);
    eventPublisher = mock(ApplicationEventPublisher.class);
  }

  private HotspotsAvailabilityService createService(BackendCapability... capabilities) {
    var initParams = mock(InitializeParams.class);
    when(initParams.getBackendCapabilities()).thenReturn(Set.of(capabilities));
    return new HotspotsAvailabilityService(rulesRepository, pluginsRepository, configurationRepository, connectionConfigurationRepository, client, eventPublisher,
      initParams, MoreExecutors.newDirectExecutorService());
  }

  private void registerConnection(String connectionId) {
    connectionConfigurationRepository.addOrReplace(new SonarQubeConnectionConfiguration(connectionId, "http://localhost:9000", false));
  }

  private void registerLoadedPlugins(String connectionId, DownloadBatch downloads) {
    pluginsRepository.setPlugins(connectionId, new PluginsConfiguration(null, null, Map.of(), downloads));
  }

  private DownloadBatch idleDownloads() {
    var batch = mock(DownloadBatch.class);
    when(batch.hasPendingDownloads()).thenReturn(false);
    when(batch.completion()).thenReturn(CompletableFuture.completedFuture(null));
    when(batch.hasAnySucceededDownload()).thenReturn(false);
    when(batch.hasFailedArtifact()).thenReturn(false);
    return batch;
  }

  @Test
  void standalone_scope_always_emits_false_without_querying_rules() {
    var underTest = createService(FULL_SYNCHRONIZATION, SECURITY_HOTSPOTS);
    var scope = new ConfigurationScope(SCOPE_ID, null, true, "name");
    var binding = BindingConfiguration.noBinding();
    configurationRepository.addOrReplace(scope, binding);

    underTest.onConfigurationScopesAdded(new ConfigurationScopesAddedWithBindingEvent(Set.of(new ConfigurationScopeWithBinding(scope, binding))));

    verifyNotification(SCOPE_ID, false);
    verifyNoInteractions(rulesRepository);
  }

  @Test
  void disabled_security_hotspots_capability_always_emits_false_without_querying_rules() {
    var underTest = createService(FULL_SYNCHRONIZATION);
    registerConnection(CONNECTION_ID);
    var scope = new ConfigurationScope(SCOPE_ID, null, true, "name");
    var binding = new BindingConfiguration(CONNECTION_ID, PROJECT_KEY, false);
    configurationRepository.addOrReplace(scope, binding);

    underTest.onConfigurationScopesAdded(new ConfigurationScopesAddedWithBindingEvent(Set.of(new ConfigurationScopeWithBinding(scope, binding))));

    verifyNotification(SCOPE_ID, false);
    verifyNoInteractions(rulesRepository);
  }

  @Test
  void bound_scope_emits_true_when_hotspot_rules_present_and_false_when_absent() {
    var underTest = createService(FULL_SYNCHRONIZATION, SECURITY_HOTSPOTS);
    registerConnection(CONNECTION_ID);
    registerLoadedPlugins(CONNECTION_ID, idleDownloads());
    when(rulesRepository.hasSecurityHotspotRules(CONNECTION_ID)).thenReturn(true);

    var scope = new ConfigurationScope(SCOPE_ID, null, true, "name");
    var binding = new BindingConfiguration(CONNECTION_ID, PROJECT_KEY, false);
    configurationRepository.addOrReplace(scope, binding);

    // Before sync finishes under FULL_SYNCHRONIZATION, nothing emitted yet
    underTest.onConfigurationScopesAdded(new ConfigurationScopesAddedWithBindingEvent(Set.of(new ConfigurationScopeWithBinding(scope, binding))));
    verifyNoInteractions(client, eventPublisher);

    underTest.onConnectionSynchronizationFinished(new ConnectionSynchronizationFinishedEvent(CONNECTION_ID));
    verifyNotification(SCOPE_ID, true);

    reset(client, eventPublisher);
    when(rulesRepository.hasSecurityHotspotRules(CONNECTION_ID)).thenReturn(false);
    underTest.onPluginsReloaded(new PluginsReloadedEvent(CONNECTION_ID));
    verifyNotification(SCOPE_ID, false);
  }

  @Test
  void missing_hotspot_api_overrides_rules_and_recovers_on_subsequent_available_observation() {
    var underTest = createService(FULL_SYNCHRONIZATION, SECURITY_HOTSPOTS);
    registerConnection(CONNECTION_ID);
    registerLoadedPlugins(CONNECTION_ID, idleDownloads());
    when(rulesRepository.hasSecurityHotspotRules(CONNECTION_ID)).thenReturn(true);

    var scope = new ConfigurationScope(SCOPE_ID, null, true, "name");
    var binding = new BindingConfiguration(CONNECTION_ID, PROJECT_KEY, false);
    configurationRepository.addOrReplace(scope, binding);

    underTest.onConnectionSynchronizationFinished(new ConnectionSynchronizationFinishedEvent(CONNECTION_ID));
    verifyNotification(SCOPE_ID, true);

    reset(client, eventPublisher);
    underTest.onHotspotApiAvailabilityObserved(new HotspotApiAvailabilityObservedEvent(CONNECTION_ID, false));
    verifyNotification(SCOPE_ID, false);

    // Duplicate false observation does not re-emit
    reset(client, eventPublisher);
    underTest.onHotspotApiAvailabilityObserved(new HotspotApiAvailabilityObservedEvent(CONNECTION_ID, false));
    verifyNoInteractions(client, eventPublisher);

    // Recovery back to true
    underTest.onHotspotApiAvailabilityObserved(new HotspotApiAvailabilityObservedEvent(CONNECTION_ID, true));
    verifyNotification(SCOPE_ID, true);
  }

  @Test
  void deduplicates_unchanged_recompute_and_same_connection_project_rebind() {
    var underTest = createService(FULL_SYNCHRONIZATION, SECURITY_HOTSPOTS);
    registerConnection(CONNECTION_ID);
    registerLoadedPlugins(CONNECTION_ID, idleDownloads());
    when(rulesRepository.hasSecurityHotspotRules(CONNECTION_ID)).thenReturn(true);

    var scope = new ConfigurationScope(SCOPE_ID, null, true, "name");
    var oldBinding = new BindingConfiguration(CONNECTION_ID, PROJECT_KEY, false);
    configurationRepository.addOrReplace(scope, oldBinding);
    underTest.onConnectionSynchronizationFinished(new ConnectionSynchronizationFinishedEvent(CONNECTION_ID));
    verifyNotification(SCOPE_ID, true);

    reset(client, eventPublisher);
    // Unchanged recompute via plugin reload
    underTest.onPluginsReloaded(new PluginsReloadedEvent(CONNECTION_ID));
    verifyNoInteractions(client, eventPublisher);

    // Rebinding to a different project on the same connection still evaluates to true -> deduplicated
    var newBinding = new BindingConfiguration(CONNECTION_ID, "proj2", false);
    configurationRepository.updateBinding(SCOPE_ID, newBinding);
    underTest.onBindingConfigChanged(new BindingConfigChangedEvent(SCOPE_ID, oldBinding, newBinding));
    verifyNoInteractions(client, eventPublisher);
  }

  @Test
  void propagates_binding_change_to_multi_level_inherited_descendants() {
    var underTest = createService(FULL_SYNCHRONIZATION, SECURITY_HOTSPOTS);
    registerConnection(CONNECTION_ID);
    registerLoadedPlugins(CONNECTION_ID, idleDownloads());
    when(rulesRepository.hasSecurityHotspotRules(CONNECTION_ID)).thenReturn(true);

    var parent = new ConfigurationScope("parent", null, true, "parent");
    var child = new ConfigurationScope("child", "parent", true, "child");
    var grandchild = new ConfigurationScope("grandchild", "child", true, "grandchild");
    var parentBinding = new BindingConfiguration(CONNECTION_ID, PROJECT_KEY, false);
    configurationRepository.addOrReplace(parent, parentBinding);
    configurationRepository.addOrReplace(child, BindingConfiguration.noBinding());
    configurationRepository.addOrReplace(grandchild, BindingConfiguration.noBinding());

    underTest.onConnectionSynchronizationFinished(new ConnectionSynchronizationFinishedEvent(CONNECTION_ID));
    verify(eventPublisher).publishEvent(new HotspotsAvailabilityChangedEvent("parent", true));
    verify(eventPublisher).publishEvent(new HotspotsAvailabilityChangedEvent("child", true));
    verify(eventPublisher).publishEvent(new HotspotsAvailabilityChangedEvent("grandchild", true));

    // Unbind parent -> parent, child, and grandchild must all flip to false
    reset(client, eventPublisher);
    configurationRepository.updateBinding("parent", BindingConfiguration.noBinding());
    underTest.onBindingConfigChanged(new BindingConfigChangedEvent("parent", parentBinding, BindingConfiguration.noBinding()));

    verify(eventPublisher).publishEvent(new HotspotsAvailabilityChangedEvent("parent", false));
    verify(eventPublisher).publishEvent(new HotspotsAvailabilityChangedEvent("child", false));
    verify(eventPublisher).publishEvent(new HotspotsAvailabilityChangedEvent("grandchild", false));
  }

  @Test
  void binding_change_traversal_terminates_safely_on_cyclic_parent_graph() {
    var cyclicParent = new ConfigurationScope("cycA", "cycB", true, "cycA");
    var cyclicChild = new ConfigurationScope("cycB", "cycA", true, "cycB");
    var mockConfigRepo = mock(ConfigurationRepository.class);
    when(mockConfigRepo.getChildrenWithInheritedBinding("cycA")).thenReturn(List.of("cycB"));
    when(mockConfigRepo.getChildrenWithInheritedBinding("cycB")).thenReturn(List.of("cycA"));
    when(mockConfigRepo.getConfigurationScope("cycA")).thenReturn(cyclicParent);
    when(mockConfigRepo.getConfigurationScope("cycB")).thenReturn(cyclicChild);
    when(mockConfigRepo.getEffectiveBinding("cycA")).thenReturn(Optional.empty());
    when(mockConfigRepo.getEffectiveBinding("cycB")).thenReturn(Optional.empty());
    var initParams = mock(InitializeParams.class);
    when(initParams.getBackendCapabilities()).thenReturn(Set.of(FULL_SYNCHRONIZATION, SECURITY_HOTSPOTS));
    var cyclicService = new HotspotsAvailabilityService(rulesRepository, pluginsRepository, mockConfigRepo, connectionConfigurationRepository, client, eventPublisher,
      initParams, MoreExecutors.newDirectExecutorService());

    cyclicService.onBindingConfigChanged(new BindingConfigChangedEvent("cycA", BindingConfiguration.noBinding(), BindingConfiguration.noBinding()));

    verify(eventPublisher).publishEvent(new HotspotsAvailabilityChangedEvent("cycA", false));
    verify(eventPublisher).publishEvent(new HotspotsAvailabilityChangedEvent("cycB", false));
  }

  @Test
  void defers_while_downloads_pending_or_succeeded_and_wakes_up_on_async_failure_when_hotspot_rules_loaded() {
    var underTest = createService(FULL_SYNCHRONIZATION, SECURITY_HOTSPOTS);
    registerConnection(CONNECTION_ID);
    when(rulesRepository.hasSecurityHotspotRules(CONNECTION_ID)).thenReturn(true);

    var scope = new ConfigurationScope(SCOPE_ID, null, true, "name");
    var binding = new BindingConfiguration(CONNECTION_ID, PROJECT_KEY, false);
    configurationRepository.addOrReplace(scope, binding);

    // 1. In-flight download -> defers and attaches completion listener
    var completion = new CompletableFuture<Void>();
    var inFlight = mock(DownloadBatch.class);
    when(inFlight.hasPendingDownloads()).thenReturn(true);
    when(inFlight.completion()).thenReturn(completion);
    when(inFlight.hasAnySucceededDownload()).thenReturn(false);
    when(inFlight.hasFailedArtifact()).thenReturn(true);
    registerLoadedPlugins(CONNECTION_ID, inFlight);

    underTest.onConnectionSynchronizationFinished(new ConnectionSynchronizationFinishedEvent(CONNECTION_ID));
    verifyNoInteractions(client, eventPublisher, rulesRepository);

    // 2. Async completion with all failed -> wakes up automatically (without synthetic PluginStatusesChangedEvent)
    //    and emits true because already-loaded plugins contain hotspot rules
    completion.complete(null);
    verifyNotification(SCOPE_ID, true);

    // 3. Completed with at least one succeeded download (reload pending) -> stays deferred
    reset(client, eventPublisher, rulesRepository);
    var succeeded = mock(DownloadBatch.class);
    when(succeeded.hasPendingDownloads()).thenReturn(true);
    when(succeeded.completion()).thenReturn(CompletableFuture.completedFuture(null));
    when(succeeded.hasAnySucceededDownload()).thenReturn(true);
    registerLoadedPlugins(CONNECTION_ID, succeeded);

    underTest.onPluginStatusesChanged(new PluginStatusesChangedEvent(CONNECTION_ID, List.of()));
    verifyNoInteractions(client, eventPublisher, rulesRepository);
  }

  @Test
  void fails_safe_without_emitting_false_on_partial_or_total_download_failure_when_no_hotspot_rules_loaded() {
    var underTest = createService(FULL_SYNCHRONIZATION, SECURITY_HOTSPOTS);
    registerConnection(CONNECTION_ID);
    when(rulesRepository.hasSecurityHotspotRules(CONNECTION_ID)).thenReturn(false);

    var scope = new ConfigurationScope(SCOPE_ID, null, true, "name");
    var binding = new BindingConfiguration(CONNECTION_ID, PROJECT_KEY, false);
    configurationRepository.addOrReplace(scope, binding);

    var completion = new CompletableFuture<Void>();
    var failedBatch = mock(DownloadBatch.class);
    when(failedBatch.hasPendingDownloads()).thenReturn(true);
    when(failedBatch.completion()).thenReturn(completion);
    when(failedBatch.hasAnySucceededDownload()).thenReturn(false);
    when(failedBatch.hasFailedArtifact()).thenReturn(true);
    registerLoadedPlugins(CONNECTION_ID, failedBatch);

    underTest.onConnectionSynchronizationFinished(new ConnectionSynchronizationFinishedEvent(CONNECTION_ID));
    // All downloads fail asynchronously -> completion fires, rules check returns false,
    // but hasFailedArtifact() is true so false must NOT be emitted
    completion.complete(null);
    verifyNoInteractions(client, eventPublisher);

    // Explicit 404/410 from server hotspot API still emits false even when downloads failed
    underTest.onHotspotApiAvailabilityObserved(new HotspotApiAvailabilityObservedEvent(CONNECTION_ID, false));
    verifyNotification(SCOPE_ID, false);

    // Once API recovers and a clean reload without failed artifacts completes, false is legitimately emitted
    reset(client, eventPublisher);
    underTest.onHotspotApiAvailabilityObserved(new HotspotApiAvailabilityObservedEvent(CONNECTION_ID, true));
    verifyNoInteractions(client, eventPublisher);
    registerLoadedPlugins(CONNECTION_ID, idleDownloads());
    underTest.onPluginsReloaded(new PluginsReloadedEvent(CONNECTION_ID));
    // Deduplicated against already-notified false; verify changing to true works after clean reload
    when(rulesRepository.hasSecurityHotspotRules(CONNECTION_ID)).thenReturn(true);
    underTest.onPluginsReloaded(new PluginsReloadedEvent(CONNECTION_ID));
    verifyNotification(SCOPE_ID, true);
  }

  @Test
  void plugin_statuses_changed_with_unloaded_plugins_does_not_query_rules_or_loop() {
    var underTest = createService(SECURITY_HOTSPOTS);
    registerConnection(CONNECTION_ID);
    var scope = new ConfigurationScope(SCOPE_ID, null, true, "name");
    var binding = new BindingConfiguration(CONNECTION_ID, PROJECT_KEY, false);
    configurationRepository.addOrReplace(scope, binding);

    // PluginsRepository has null (e.g. after discardFailedStart unloaded plugins on startFailure)
    underTest.onPluginStatusesChanged(new PluginStatusesChangedEvent(CONNECTION_ID, List.of()));

    verifyNoInteractions(rulesRepository, client, eventPublisher);
  }

  @Test
  void download_completion_callback_skips_recompute_when_plugins_unloaded_or_batch_replaced() {
    var underTest = createService(FULL_SYNCHRONIZATION, SECURITY_HOTSPOTS);
    registerConnection(CONNECTION_ID);
    var scope = new ConfigurationScope(SCOPE_ID, null, true, "name");
    var binding = new BindingConfiguration(CONNECTION_ID, PROJECT_KEY, false);
    configurationRepository.addOrReplace(scope, binding);

    // Case 1: plugins unloaded (e.g. discardFailedStart) before completion fires -> must not query RulesRepository
    var completion1 = new CompletableFuture<Void>();
    var batch1 = mock(DownloadBatch.class);
    when(batch1.hasPendingDownloads()).thenReturn(true);
    when(batch1.completion()).thenReturn(completion1);
    when(batch1.hasAnySucceededDownload()).thenReturn(false);
    registerLoadedPlugins(CONNECTION_ID, batch1);

    underTest.onConnectionSynchronizationFinished(new ConnectionSynchronizationFinishedEvent(CONNECTION_ID));
    pluginsRepository.setPlugins(CONNECTION_ID, null);
    completion1.complete(null);
    verifyNoInteractions(rulesRepository, client, eventPublisher);

    // Case 2: batch replaced by a newer DownloadBatch before old completion fires -> must not query RulesRepository
    var completion2 = new CompletableFuture<Void>();
    var batch2 = mock(DownloadBatch.class);
    when(batch2.hasPendingDownloads()).thenReturn(true);
    when(batch2.completion()).thenReturn(completion2);
    when(batch2.hasAnySucceededDownload()).thenReturn(false);
    registerLoadedPlugins(CONNECTION_ID, batch2);

    underTest.onPluginStatusesChanged(new PluginStatusesChangedEvent(CONNECTION_ID, List.of()));
    registerLoadedPlugins(CONNECTION_ID, idleDownloads());
    completion2.complete(null);
    verifyNoInteractions(rulesRepository, client, eventPublisher);
  }

  @Test
  void plugins_reloaded_after_unload_without_scheduler_triggers_evaluation() {
    var underTest = createService(SECURITY_HOTSPOTS);
    registerConnection(CONNECTION_ID);
    when(rulesRepository.hasSecurityHotspotRules(CONNECTION_ID)).thenAnswer(invocation -> {
      registerLoadedPlugins(CONNECTION_ID, idleDownloads());
      return true;
    });
    var scope = new ConfigurationScope(SCOPE_ID, null, true, "name");
    var binding = new BindingConfiguration(CONNECTION_ID, PROJECT_KEY, false);
    configurationRepository.addOrReplace(scope, binding);

    // pluginsRepository is null after AnalysisSchedulerCache.reloadPlugins unloaded in scheduler == null branch
    underTest.onPluginsReloaded(new PluginsReloadedEvent(CONNECTION_ID));

    verifyNotification(SCOPE_ID, true);
  }

  @Test
  void scope_removal_clears_last_notified_and_reevaluates_surviving_inherited_children() {
    var underTest = createService(FULL_SYNCHRONIZATION, SECURITY_HOTSPOTS);
    registerConnection(CONNECTION_ID);
    registerLoadedPlugins(CONNECTION_ID, idleDownloads());
    when(rulesRepository.hasSecurityHotspotRules(CONNECTION_ID)).thenReturn(true);

    var parent = new ConfigurationScope("parent", null, true, "parent");
    var child = new ConfigurationScope("child", "parent", true, "child");
    var grandchild = new ConfigurationScope("grandchild", "child", true, "grandchild");
    var parentBinding = new BindingConfiguration(CONNECTION_ID, PROJECT_KEY, false);
    configurationRepository.addOrReplace(parent, parentBinding);
    configurationRepository.addOrReplace(child, BindingConfiguration.noBinding());
    configurationRepository.addOrReplace(grandchild, BindingConfiguration.noBinding());

    underTest.onConnectionSynchronizationFinished(new ConnectionSynchronizationFinishedEvent(CONNECTION_ID));
    verify(eventPublisher).publishEvent(new HotspotsAvailabilityChangedEvent("parent", true));
    verify(eventPublisher).publishEvent(new HotspotsAvailabilityChangedEvent("child", true));
    verify(eventPublisher).publishEvent(new HotspotsAvailabilityChangedEvent("grandchild", true));

    // Remove parent scope -> no notification for parent, surviving children flip to false
    reset(client, eventPublisher);
    configurationRepository.remove("parent");
    underTest.onConfigurationScopeRemoved(new ConfigurationScopeRemovedEvent(parent, parentBinding));

    verify(eventPublisher).publishEvent(new HotspotsAvailabilityChangedEvent("child", false));
    verify(eventPublisher).publishEvent(new HotspotsAvailabilityChangedEvent("grandchild", false));
    verify(client, times(2)).didChangeHotspotsAvailability(argThat(p -> !"parent".equals(p.getConfigurationScopeId())));

    // Re-adding parent scope notifies again because cached state was cleared
    reset(client, eventPublisher);
    configurationRepository.addOrReplace(parent, BindingConfiguration.noBinding());
    underTest.onConfigurationScopesAdded(new ConfigurationScopesAddedWithBindingEvent(Set.of(new ConfigurationScopeWithBinding(parent, BindingConfiguration.noBinding()))));
    verifyNotification("parent", false);
  }

  @Test
  void connection_lifecycle_events_clear_cached_state_and_ignore_removed_connection_events() {
    var underTest = createService(FULL_SYNCHRONIZATION, SECURITY_HOTSPOTS);
    registerConnection(CONNECTION_ID);
    registerLoadedPlugins(CONNECTION_ID, idleDownloads());
    when(rulesRepository.hasSecurityHotspotRules(CONNECTION_ID)).thenReturn(true);

    var scope = new ConfigurationScope(SCOPE_ID, null, true, "name");
    var binding = new BindingConfiguration(CONNECTION_ID, PROJECT_KEY, false);
    configurationRepository.addOrReplace(scope, binding);

    underTest.onConnectionSynchronizationFinished(new ConnectionSynchronizationFinishedEvent(CONNECTION_ID));
    underTest.onHotspotApiAvailabilityObserved(new HotspotApiAvailabilityObservedEvent(CONNECTION_ID, false));
    reset(client, eventPublisher);

    // Updating connection clears hotspot API unavailability (while keeping syncedConnections intact)
    underTest.onConnectionUpdated(new ConnectionConfigurationUpdatedEvent(CONNECTION_ID));
    underTest.onPluginsReloaded(new PluginsReloadedEvent(CONNECTION_ID));
    verifyNotification(SCOPE_ID, true);

    // Credentials changed also clears hotspot API unavailability
    underTest.onHotspotApiAvailabilityObserved(new HotspotApiAvailabilityObservedEvent(CONNECTION_ID, false));
    reset(client, eventPublisher);
    underTest.onConnectionCredentialsChanged(new ConnectionCredentialsChangedEvent(CONNECTION_ID));
    underTest.onPluginsReloaded(new PluginsReloadedEvent(CONNECTION_ID));
    verifyNotification(SCOPE_ID, true);

    // Connection removed clears state; late events for removed connection must not re-insert stale state
    reset(client, eventPublisher);
    connectionConfigurationRepository.remove(CONNECTION_ID);
    underTest.onConnectionRemoved(new ConnectionConfigurationRemovedEvent(CONNECTION_ID));
    underTest.onConnectionSynchronizationFinished(new ConnectionSynchronizationFinishedEvent(CONNECTION_ID));
    underTest.onHotspotApiAvailabilityObserved(new HotspotApiAvailabilityObservedEvent(CONNECTION_ID, false));

    // Re-registering same connection ID must NOT inherit stale syncedConnections or hotspotApiAvailable=false
    registerConnection(CONNECTION_ID);
    underTest.onPluginsReloaded(new PluginsReloadedEvent(CONNECTION_ID));
    verifyNoInteractions(client, eventPublisher);
  }

  @Test
  void unknown_connection_immediately_yields_false_without_querying_rules() {
    var underTest = createService(FULL_SYNCHRONIZATION, SECURITY_HOTSPOTS);
    var scope = new ConfigurationScope(SCOPE_ID, null, true, "name");
    var binding = new BindingConfiguration("unknown-conn", PROJECT_KEY, false);
    configurationRepository.addOrReplace(scope, binding);

    underTest.onConfigurationScopesAdded(new ConfigurationScopesAddedWithBindingEvent(Set.of(new ConfigurationScopeWithBinding(scope, binding))));

    verifyNotification(SCOPE_ID, false);
    verifyNoInteractions(rulesRepository);
  }

  @Test
  void without_full_synchronization_defers_when_plugins_not_loaded_and_notifies_on_plugin_load() {
    var underTest = createService(SECURITY_HOTSPOTS);
    registerConnection(CONNECTION_ID);
    when(rulesRepository.hasSecurityHotspotRules(CONNECTION_ID)).thenReturn(true);

    var scope = new ConfigurationScope(SCOPE_ID, null, true, "name");
    var binding = new BindingConfiguration(CONNECTION_ID, PROJECT_KEY, false);
    configurationRepository.addOrReplace(scope, binding);

    // Plugins not loaded yet -> preserve lazy loading, do not query RulesRepository
    underTest.onConfigurationScopesAdded(new ConfigurationScopesAddedWithBindingEvent(Set.of(new ConfigurationScopeWithBinding(scope, binding))));
    verifyNoInteractions(client, eventPublisher, rulesRepository);

    // Once plugins load, PluginStatusesChangedEvent triggers evaluation
    registerLoadedPlugins(CONNECTION_ID, idleDownloads());
    underTest.onPluginStatusesChanged(new PluginStatusesChangedEvent(CONNECTION_ID, List.of()));
    verifyNotification(SCOPE_ID, true);

    // Embedded plugin status changes (connectionId == null) are ignored
    reset(client, eventPublisher);
    underTest.onPluginStatusesChanged(new PluginStatusesChangedEvent(null, List.of()));
    verifyNoInteractions(client, eventPublisher);
  }

  @Test
  void server_settings_changed_evicts_rules_and_recomputes_when_plugins_loaded() {
    var underTest = createService(FULL_SYNCHRONIZATION, SECURITY_HOTSPOTS);
    registerConnection(CONNECTION_ID);
    registerLoadedPlugins(CONNECTION_ID, idleDownloads());
    when(rulesRepository.hasSecurityHotspotRules(CONNECTION_ID)).thenReturn(false);

    var scope = new ConfigurationScope(SCOPE_ID, null, true, "name");
    var binding = new BindingConfiguration(CONNECTION_ID, PROJECT_KEY, false);
    configurationRepository.addOrReplace(scope, binding);

    underTest.onConnectionSynchronizationFinished(new ConnectionSynchronizationFinishedEvent(CONNECTION_ID));
    verifyNotification(SCOPE_ID, false);

    reset(client, eventPublisher);
    when(rulesRepository.hasSecurityHotspotRules(CONNECTION_ID)).thenReturn(true);
    underTest.onServerSettingsChanged(new SonarServerSettingsChangedEvent(CONNECTION_ID, Set.of(SCOPE_ID), Map.of("key", "value")));

    verify(rulesRepository).evictFor(CONNECTION_ID);
    verifyNotification(SCOPE_ID, true);
  }

  @Test
  void submit_catches_task_exceptions_and_ignores_events_after_shutdown() {
    var underTest = createService(FULL_SYNCHRONIZATION, SECURITY_HOTSPOTS);
    registerConnection(CONNECTION_ID);
    registerLoadedPlugins(CONNECTION_ID, idleDownloads());
    var scope = new ConfigurationScope(SCOPE_ID, null, true, "name");
    var binding = new BindingConfiguration(CONNECTION_ID, PROJECT_KEY, false);
    configurationRepository.addOrReplace(scope, binding);

    when(rulesRepository.hasSecurityHotspotRules(CONNECTION_ID))
      .thenThrow(new IllegalStateException("boom"))
      .thenReturn(true);

    // Exception inside task is caught and logged; service remains functional for next event
    assertThatCode(() -> underTest.onConnectionSynchronizationFinished(new ConnectionSynchronizationFinishedEvent(CONNECTION_ID)))
      .doesNotThrowAnyException();
    verifyNoInteractions(client, eventPublisher);

    underTest.onPluginsReloaded(new PluginsReloadedEvent(CONNECTION_ID));
    verifyNotification(SCOPE_ID, true);

    // After shutdown, events are safely ignored without throwing RejectedExecutionException
    reset(client, eventPublisher);
    underTest.shutdown();
    assertThatCode(() -> underTest.onPluginsReloaded(new PluginsReloadedEvent(CONNECTION_ID)))
      .doesNotThrowAnyException();
    verifyNoInteractions(client, eventPublisher);
  }

  private void verifyNotification(String expectedScopeId, boolean expectedAvailable) {
    verify(eventPublisher, times(1)).publishEvent(new HotspotsAvailabilityChangedEvent(expectedScopeId, expectedAvailable));
    var captor = ArgumentCaptor.forClass(DidChangeHotspotsAvailabilityParams.class);
    verify(client, times(1)).didChangeHotspotsAvailability(captor.capture());
    assertThat(captor.getValue().getConfigurationScopeId()).isEqualTo(expectedScopeId);
    assertThat(captor.getValue().isAvailable()).isEqualTo(expectedAvailable);
  }

}

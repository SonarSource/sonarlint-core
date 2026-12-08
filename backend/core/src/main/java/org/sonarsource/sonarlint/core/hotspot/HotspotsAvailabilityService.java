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
import jakarta.annotation.PreDestroy;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import org.sonarsource.sonarlint.core.commons.Binding;
import org.sonarsource.sonarlint.core.commons.log.SonarLintLogger;
import org.sonarsource.sonarlint.core.commons.util.FailSafeExecutors;
import org.sonarsource.sonarlint.core.event.BindingConfigChangedEvent;
import org.sonarsource.sonarlint.core.event.ConfigurationScopeRemovedEvent;
import org.sonarsource.sonarlint.core.event.ConfigurationScopesAddedWithBindingEvent;
import org.sonarsource.sonarlint.core.event.ConnectionConfigurationRemovedEvent;
import org.sonarsource.sonarlint.core.event.ConnectionConfigurationUpdatedEvent;
import org.sonarsource.sonarlint.core.event.ConnectionCredentialsChangedEvent;
import org.sonarsource.sonarlint.core.event.HotspotsAvailabilityChangedEvent;
import org.sonarsource.sonarlint.core.plugin.DownloadBatch;
import org.sonarsource.sonarlint.core.plugin.PluginStatusesChangedEvent;
import org.sonarsource.sonarlint.core.plugin.PluginsReloadedEvent;
import org.sonarsource.sonarlint.core.plugin.PluginsRepository;
import org.sonarsource.sonarlint.core.repository.config.ConfigurationRepository;
import org.sonarsource.sonarlint.core.repository.connection.ConnectionConfigurationRepository;
import org.sonarsource.sonarlint.core.repository.rules.RulesRepository;
import org.sonarsource.sonarlint.core.rpc.protocol.SonarLintRpcClient;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.InitializeParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.hotspot.DidChangeHotspotsAvailabilityParams;
import org.sonarsource.sonarlint.core.serverconnection.SonarServerSettingsChangedEvent;
import org.sonarsource.sonarlint.core.sync.ConnectionSynchronizationFinishedEvent;
import org.sonarsource.sonarlint.core.sync.HotspotApiAvailabilityObservedEvent;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;

import static org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.BackendCapability.FULL_SYNCHRONIZATION;
import static org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.BackendCapability.SECURITY_HOTSPOTS;

public class HotspotsAvailabilityService {

  private static final SonarLintLogger LOG = SonarLintLogger.get();

  private final RulesRepository rulesRepository;
  private final PluginsRepository pluginsRepository;
  private final ConfigurationRepository configurationRepository;
  private final ConnectionConfigurationRepository connectionConfigurationRepository;
  private final SonarLintRpcClient client;
  private final ApplicationEventPublisher eventPublisher;
  private final boolean hotspotCapabilityEnabled;
  private final boolean fullSynchronizationEnabled;
  private final ExecutorService executorService;

  // Accessed exclusively from the single-threaded executor
  private final Map<String, Boolean> hotspotApiAvailableByConnectionId = new HashMap<>();
  private final Set<String> syncedConnections = new HashSet<>();
  private final Map<String, Boolean> lastNotifiedByConfigScopeId = new HashMap<>();
  private final Map<String, DownloadBatch> attachedDownloadBatchByConnectionId = new HashMap<>();

  @Autowired
  public HotspotsAvailabilityService(RulesRepository rulesRepository, PluginsRepository pluginsRepository, ConfigurationRepository configurationRepository,
    ConnectionConfigurationRepository connectionConfigurationRepository, SonarLintRpcClient client, ApplicationEventPublisher eventPublisher,
    InitializeParams initializeParams) {
    this(rulesRepository, pluginsRepository, configurationRepository, connectionConfigurationRepository, client, eventPublisher, initializeParams,
      FailSafeExecutors.newSingleThreadExecutor("sonarlint-hotspots-availability"));
  }

  HotspotsAvailabilityService(RulesRepository rulesRepository, PluginsRepository pluginsRepository, ConfigurationRepository configurationRepository,
    ConnectionConfigurationRepository connectionConfigurationRepository, SonarLintRpcClient client, ApplicationEventPublisher eventPublisher,
    InitializeParams initializeParams, ExecutorService executorService) {
    this.rulesRepository = rulesRepository;
    this.pluginsRepository = pluginsRepository;
    this.configurationRepository = configurationRepository;
    this.connectionConfigurationRepository = connectionConfigurationRepository;
    this.client = client;
    this.eventPublisher = eventPublisher;
    this.hotspotCapabilityEnabled = initializeParams.getBackendCapabilities().contains(SECURITY_HOTSPOTS);
    this.fullSynchronizationEnabled = initializeParams.getBackendCapabilities().contains(FULL_SYNCHRONIZATION);
    this.executorService = executorService;
  }

  @EventListener
  public void onConfigurationScopesAdded(ConfigurationScopesAddedWithBindingEvent event) {
    submit(() -> {
      for (var scopeId : event.getConfigScopeIds()) {
        if (configurationRepository.getConfigurationScope(scopeId) == null) {
          continue;
        }
        evaluateScopeOnAddOrBindingChange(scopeId);
      }
    });
  }

  @EventListener
  public void onBindingConfigChanged(BindingConfigChangedEvent event) {
    submit(() -> {
      for (var scopeId : collectScopeAndInheritedDescendants(event.configScopeId())) {
        if (configurationRepository.getConfigurationScope(scopeId) == null) {
          continue;
        }
        evaluateScopeOnAddOrBindingChange(scopeId);
      }
    });
  }

  @EventListener
  public void onConnectionSynchronizationFinished(ConnectionSynchronizationFinishedEvent event) {
    submit(() -> {
      var connectionId = event.connectionId();
      if (connectionConfigurationRepository.getConnectionById(connectionId) == null) {
        return;
      }
      syncedConnections.add(connectionId);
      recomputeIfReady(connectionId);
    });
  }

  @EventListener
  public void onPluginStatusesChanged(PluginStatusesChangedEvent event) {
    var connectionId = event.connectionId();
    if (connectionId == null) {
      return;
    }
    submit(() -> {
      if (pluginsRepository.getPlugins(connectionId) == null) {
        return;
      }
      recomputeIfReady(connectionId);
    });
  }

  @EventListener
  public void onPluginsReloaded(PluginsReloadedEvent event) {
    submit(() -> recomputeIfReady(event.connectionId()));
  }

  @EventListener
  public void onHotspotApiAvailabilityObserved(HotspotApiAvailabilityObservedEvent event) {
    submit(() -> {
      var connectionId = event.connectionId();
      if (connectionConfigurationRepository.getConnectionById(connectionId) == null) {
        return;
      }
      var previous = hotspotApiAvailableByConnectionId.put(connectionId, event.available());
      if (Objects.equals(previous, event.available())) {
        return;
      }
      if (event.available() && !fullSynchronizationEnabled && pluginsRepository.getPlugins(connectionId) == null) {
        return;
      }
      recomputeIfReady(connectionId);
    });
  }

  @EventListener
  public void onServerSettingsChanged(SonarServerSettingsChangedEvent event) {
    var connectionId = event.connectionId();
    rulesRepository.evictFor(connectionId);
    submit(() -> {
      if (pluginsRepository.getPlugins(connectionId) == null) {
        return;
      }
      recomputeIfReady(connectionId);
    });
  }

  @EventListener
  public void onConfigurationScopeRemoved(ConfigurationScopeRemovedEvent event) {
    submit(() -> {
      var removedScopeId = event.getRemovedConfigurationScopeId();
      lastNotifiedByConfigScopeId.remove(removedScopeId);
      for (var descendantId : collectScopeAndInheritedDescendants(removedScopeId)) {
        if (!removedScopeId.equals(descendantId) && configurationRepository.getConfigurationScope(descendantId) != null) {
          evaluateScopeOnAddOrBindingChange(descendantId);
        }
      }
    });
  }

  @EventListener
  public void onConnectionRemoved(ConnectionConfigurationRemovedEvent event) {
    submit(() -> {
      var connectionId = event.removedConnectionId();
      hotspotApiAvailableByConnectionId.remove(connectionId);
      syncedConnections.remove(connectionId);
      attachedDownloadBatchByConnectionId.remove(connectionId);
    });
  }

  @EventListener
  public void onConnectionUpdated(ConnectionConfigurationUpdatedEvent event) {
    submit(() -> hotspotApiAvailableByConnectionId.remove(event.updatedConnectionId()));
  }

  @EventListener
  public void onConnectionCredentialsChanged(ConnectionCredentialsChangedEvent event) {
    submit(() -> hotspotApiAvailableByConnectionId.remove(event.getConnectionId()));
  }

  private void evaluateScopeOnAddOrBindingChange(String scopeId) {
    var bindingOpt = configurationRepository.getEffectiveBinding(scopeId);
    if (bindingOpt.isEmpty() || !hotspotCapabilityEnabled) {
      notifyIfChanged(scopeId, false);
      return;
    }
    var connectionId = bindingOpt.get().connectionId();
    if (connectionConfigurationRepository.getConnectionById(connectionId) == null) {
      notifyIfChanged(scopeId, false);
      return;
    }
    if (isWaitingForInitialSync(connectionId)) {
      return;
    }
    if (!fullSynchronizationEnabled && pluginsRepository.getPlugins(connectionId) == null) {
      return;
    }
    var availableOpt = evaluateConnectionAvailability(connectionId);
    if (availableOpt.isEmpty()) {
      return;
    }
    if (configurationRepository.getConfigurationScope(scopeId) != null
      && configurationRepository.getEffectiveBinding(scopeId).map(Binding::connectionId).filter(connectionId::equals).isPresent()) {
      notifyIfChanged(scopeId, availableOpt.get());
    }
  }

  private void recomputeIfReady(String connectionId) {
    if (connectionConfigurationRepository.getConnectionById(connectionId) == null) {
      return;
    }
    if (isWaitingForInitialSync(connectionId)) {
      return;
    }
    recomputeAndNotifyBoundScopes(connectionId);
  }

  private boolean isWaitingForInitialSync(String connectionId) {
    return fullSynchronizationEnabled && !syncedConnections.contains(connectionId);
  }

  /**
   * Evaluates hotspot availability for the given connection.
   * Returns {@link Optional#empty()} when availability cannot yet be safely determined (for example while plugin downloads are in flight,
   * awaiting reload, or when failed downloads leave an incomplete plugin set with no confirmed hotspot rules).
   */
  private Optional<Boolean> evaluateConnectionAvailability(String connectionId) {
    if (!hotspotCapabilityEnabled) {
      return Optional.of(false);
    }
    if (connectionConfigurationRepository.getConnectionById(connectionId) == null) {
      return Optional.of(false);
    }
    if (Boolean.FALSE.equals(hotspotApiAvailableByConnectionId.get(connectionId))) {
      return Optional.of(false);
    }
    var pluginsConfig = pluginsRepository.getPlugins(connectionId);
    if (pluginsConfig != null && isWaitingForDownloadsToReload(connectionId, pluginsConfig.downloads())) {
      return Optional.empty();
    }
    var hasHotspotRules = rulesRepository.hasSecurityHotspotRules(connectionId);
    if (hasHotspotRules) {
      return Optional.of(true);
    }
    var updatedPluginsConfig = pluginsRepository.getPlugins(connectionId);
    if (updatedPluginsConfig != null) {
      var downloads = updatedPluginsConfig.downloads();
      if (isWaitingForDownloadsToReload(connectionId, downloads) || hasIncompleteDownloads(downloads)) {
        return Optional.empty();
      }
    }
    return Optional.of(false);
  }

  private boolean isWaitingForDownloadsToReload(String connectionId, DownloadBatch downloads) {
    if (!downloads.hasPendingDownloads()) {
      return false;
    }
    if (!downloads.completion().isDone()) {
      attachDownloadCompletionListener(connectionId, downloads);
      return true;
    }
    return downloads.hasAnySucceededDownload();
  }

  private static boolean hasIncompleteDownloads(DownloadBatch downloads) {
    return downloads.hasFailedArtifact() || (downloads.hasPendingDownloads() && !downloads.hasAnySucceededDownload());
  }

  private void attachDownloadCompletionListener(String connectionId, DownloadBatch downloads) {
    if (attachedDownloadBatchByConnectionId.get(connectionId) == downloads) {
      return;
    }
    attachedDownloadBatchByConnectionId.put(connectionId, downloads);
    downloads.completion().thenRun(() -> submit(() -> {
      if (attachedDownloadBatchByConnectionId.get(connectionId) == downloads) {
        attachedDownloadBatchByConnectionId.remove(connectionId);
      }
      var currentPlugins = pluginsRepository.getPlugins(connectionId);
      if (!downloads.hasAnySucceededDownload() && currentPlugins != null && currentPlugins.downloads() == downloads) {
        recomputeIfReady(connectionId);
      }
    }));
  }

  private void notifyIfChanged(String configScopeId, boolean available) {
    var previous = lastNotifiedByConfigScopeId.put(configScopeId, available);
    if (previous == null || previous != available) {
      eventPublisher.publishEvent(new HotspotsAvailabilityChangedEvent(configScopeId, available));
      client.didChangeHotspotsAvailability(new DidChangeHotspotsAvailabilityParams(configScopeId, available));
    }
  }

  private void recomputeAndNotifyBoundScopes(String connectionId) {
    if (configurationRepository.getBoundScopesToConnection(connectionId).isEmpty()) {
      return;
    }
    var availableOpt = evaluateConnectionAvailability(connectionId);
    if (availableOpt.isEmpty()) {
      return;
    }
    var available = availableOpt.get();
    for (var boundScope : configurationRepository.getBoundScopesToConnection(connectionId)) {
      var scopeId = boundScope.getConfigScopeId();
      if (configurationRepository.getConfigurationScope(scopeId) != null) {
        notifyIfChanged(scopeId, available);
      }
    }
  }

  private Set<String> collectScopeAndInheritedDescendants(String rootScopeId) {
    var result = new LinkedHashSet<String>();
    var queue = new ArrayDeque<String>();
    result.add(rootScopeId);
    queue.add(rootScopeId);
    while (!queue.isEmpty()) {
      var current = queue.poll();
      for (var childId : configurationRepository.getChildrenWithInheritedBinding(current)) {
        if (result.add(childId)) {
          queue.add(childId);
        }
      }
    }
    return result;
  }

  private void submit(Runnable task) {
    if (executorService.isShutdown()) {
      return;
    }
    try {
      executorService.execute(() -> {
        try {
          task.run();
        } catch (Exception e) {
          LOG.error("Error while updating hotspot availability", e);
        }
      });
    } catch (RejectedExecutionException e) {
      LOG.debug("Ignoring hotspot availability update because executor is shut down", e);
    }
  }

  @PreDestroy
  public void shutdown() {
    if (!MoreExecutors.shutdownAndAwaitTermination(executorService, 5, TimeUnit.SECONDS)) {
      LOG.warn("Unable to stop hotspots availability executor service in a timely manner");
    }
  }

}

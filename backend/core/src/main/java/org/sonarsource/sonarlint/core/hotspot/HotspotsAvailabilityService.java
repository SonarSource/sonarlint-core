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
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import org.sonarsource.sonarlint.core.commons.BoundScope;
import org.sonarsource.sonarlint.core.commons.log.SonarLintLogger;
import org.sonarsource.sonarlint.core.commons.progress.ExecutorServiceShutdownWatchable;
import org.sonarsource.sonarlint.core.commons.util.FailSafeExecutors;
import org.sonarsource.sonarlint.core.event.BindingConfigChangedEvent;
import org.sonarsource.sonarlint.core.event.ConfigurationScopeRemovedEvent;
import org.sonarsource.sonarlint.core.event.ConfigurationScopesAddedWithBindingEvent;
import org.sonarsource.sonarlint.core.event.ConnectionConfigurationRemovedEvent;
import org.sonarsource.sonarlint.core.event.HotspotsAvailabilityChangedEvent;
import org.sonarsource.sonarlint.core.plugin.PluginStatusesChangedEvent;
import org.sonarsource.sonarlint.core.plugin.PluginsRepository;
import org.sonarsource.sonarlint.core.repository.config.ConfigurationRepository;
import org.sonarsource.sonarlint.core.repository.rules.RulesRepository;
import org.sonarsource.sonarlint.core.rpc.protocol.SonarLintRpcClient;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.InitializeParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.hotspot.DidChangeHotspotsAvailabilityParams;
import org.sonarsource.sonarlint.core.sync.PluginsSynchronizedEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;

import static org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.BackendCapability.SECURITY_HOTSPOTS;

/**
 * Tells the client, per configuration scope, whether Security Hotspots are still possible: not for an unbound scope, not when the analyzers
 * loaded for the connection contribute no Security Hotspot rule, and not when the server does not expose the hotspot API.
 * The value is computed off the event threads, because plugin loading publishes the events that trigger it.
 */
public class HotspotsAvailabilityService {

  private static final SonarLintLogger LOG = SonarLintLogger.get();

  private final PluginsRepository pluginsRepository;
  private final RulesRepository rulesRepository;
  private final ConfigurationRepository configurationRepository;
  private final SonarLintRpcClient client;
  private final ApplicationEventPublisher eventPublisher;
  private final boolean hotspotCapabilityEnabled;
  private final ExecutorServiceShutdownWatchable<?> executorService = new ExecutorServiceShutdownWatchable<>(
    FailSafeExecutors.newSingleThreadExecutor("Hotspots Availability"));
  private final Set<String> connectionsWithoutHotspotApi = ConcurrentHashMap.newKeySet();
  private final Map<String, Boolean> lastPublishedByScopeId = new ConcurrentHashMap<>();

  public HotspotsAvailabilityService(PluginsRepository pluginsRepository, RulesRepository rulesRepository, ConfigurationRepository configurationRepository,
    SonarLintRpcClient client, ApplicationEventPublisher eventPublisher, InitializeParams params) {
    this.pluginsRepository = pluginsRepository;
    this.rulesRepository = rulesRepository;
    this.configurationRepository = configurationRepository;
    this.client = client;
    this.eventPublisher = eventPublisher;
    this.hotspotCapabilityEnabled = params.getBackendCapabilities().contains(SECURITY_HOTSPOTS);
  }

  @EventListener
  public void onConfigurationScopesAdded(ConfigurationScopesAddedWithBindingEvent event) {
    event.getConfigScopeIds().forEach(scopeId -> executorService.execute(() -> evaluateScope(scopeId)));
  }

  @EventListener
  public void onBindingConfigChanged(BindingConfigChangedEvent event) {
    var scopeId = event.configScopeId();
    executorService.execute(() -> {
      evaluateScopeAndDescendants(scopeId);
    });
  }

  private void evaluateScopeAndDescendants(String scopeId) {
    evaluateScope(scopeId);
    // only the children that inherit the binding follow it, at any depth
    configurationRepository.getChildrenWithInheritedBinding(scopeId).forEach(this::evaluateScopeAndDescendants);
  }

  /**
   * Published each time the plugins of a connection are loaded, also after they are reloaded because a download ended.
   */
  @EventListener
  public void onPluginStatusesChanged(PluginStatusesChangedEvent event) {
    var connectionId = event.connectionId();
    if (connectionId != null) {
      executorService.execute(() -> evaluateConnection(connectionId));
    }
  }

  /**
   * Published when the downloads of a connection ended. The analysis service runs first (see its listener order): without a scheduler it unloads the plugins,
   * and this evaluation loads them again. With a scheduler the reload is asynchronous and publishes the statuses when done, which evaluates it again.
   */
  @EventListener
  public void onPluginsSynchronized(PluginsSynchronizedEvent event) {
    var connectionId = event.connectionId();
    if (connectionId != null) {
      executorService.execute(() -> evaluateConnection(connectionId));
    }
  }

  @EventListener
  public void onConfigurationScopeRemoved(ConfigurationScopeRemovedEvent event) {
    // on the executor, so that it cannot interleave with an evaluation of that scope that is already running
    executorService.execute(() -> lastPublishedByScopeId.remove(event.getRemovedConfigurationScopeId()));
  }

  @EventListener
  public void onConnectionRemoved(ConnectionConfigurationRemovedEvent event) {
    connectionsWithoutHotspotApi.remove(event.removedConnectionId());
  }

  /**
   * To be called when the server answered that the hotspot API does not exist.
   */
  public void onHotspotApiMissing(String connectionId) {
    if (connectionsWithoutHotspotApi.add(connectionId)) {
      executorService.execute(() -> evaluateConnection(connectionId));
    }
  }

  /**
   * To be called when the server answered a hotspot request.
   */
  public void onHotspotApiFound(String connectionId) {
    if (connectionsWithoutHotspotApi.remove(connectionId)) {
      executorService.execute(() -> evaluateConnection(connectionId));
    }
  }

  private void evaluateScope(String scopeId) {
    if (configurationRepository.getConfigurationScope(scopeId) == null) {
      return;
    }
    var binding = configurationRepository.getEffectiveBinding(scopeId);
    if (binding.isEmpty()) {
      publishIfChanged(scopeId, false);
    } else {
      availability(binding.get().connectionId()).ifPresent(available -> publishIfChanged(scopeId, available));
    }
  }

  private void evaluateConnection(String connectionId) {
    availability(connectionId).ifPresent(available -> configurationRepository.getBoundScopesToConnection(connectionId).stream()
      .map(BoundScope::getConfigScopeId)
      .forEach(scopeId -> publishIfChanged(scopeId, available)));
  }

  /**
   * @return empty when it cannot be told yet: the loaded plugins were loaded before some downloads and none of them has a hotspot rule.
   * The reload that follows the downloads evaluates it again.
   */
  private Optional<Boolean> availability(String connectionId) {
    if (!hotspotCapabilityEnabled || connectionsWithoutHotspotApi.contains(connectionId)) {
      return Optional.of(false);
    }
    try {
      // loads the plugins of the connection when they are not yet
      if (rulesRepository.hasSecurityHotspotRules(connectionId)) {
        return Optional.of(true);
      }
    } catch (RuntimeException e) {
      // the plugins can be unloaded while their rules are read; the reload publishes the statuses again, which evaluates again
      LOG.debug("Could not read the rules of connection '" + connectionId + "', hotspots availability stays unknown", e);
      return Optional.empty();
    }
    var plugins = pluginsRepository.getPlugins(connectionId);
    return plugins != null && !plugins.downloads().hasDownloads() ? Optional.of(false) : Optional.empty();
  }

  private void publishIfChanged(String scopeId, boolean available) {
    var previous = lastPublishedByScopeId.put(scopeId, available);
    if (previous == null || previous != available) {
      LOG.debug("Hotspots availability of scope '{}' is now {}", scopeId, available);
      eventPublisher.publishEvent(new HotspotsAvailabilityChangedEvent(scopeId, available));
      client.didChangeHotspotsAvailability(new DidChangeHotspotsAvailabilityParams(scopeId, available));
    }
  }

  @PreDestroy
  public void shutdown() {
    if (!MoreExecutors.shutdownAndAwaitTermination(executorService, 1, TimeUnit.SECONDS)) {
      LOG.warn("Unable to stop hotspots availability executor service in a timely manner");
    }
  }

}

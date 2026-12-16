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
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import javax.annotation.Nullable;
import org.sonarsource.sonarlint.core.commons.Binding;
import org.sonarsource.sonarlint.core.commons.BoundScope;
import org.sonarsource.sonarlint.core.commons.log.SonarLintLogger;
import org.sonarsource.sonarlint.core.commons.util.FailSafeExecutors;
import org.sonarsource.sonarlint.core.event.BindingConfigChangedEvent;
import org.sonarsource.sonarlint.core.event.ConfigurationScopeRemovedEvent;
import org.sonarsource.sonarlint.core.event.ConfigurationScopesAddedWithBindingEvent;
import org.sonarsource.sonarlint.core.event.ConnectionConfigurationRemovedEvent;
import org.sonarsource.sonarlint.core.event.ConnectionConfigurationUpdatedEvent;
import org.sonarsource.sonarlint.core.event.HotspotsAvailabilityChangedEvent;
import org.sonarsource.sonarlint.core.event.HotspotsAvailabilityStatus;
import org.sonarsource.sonarlint.core.plugin.PluginsReloadedEvent;
import org.sonarsource.sonarlint.core.repository.config.ConfigurationRepository;
import org.sonarsource.sonarlint.core.repository.rules.RulesRepository;
import org.sonarsource.sonarlint.core.rpc.protocol.SonarLintRpcClient;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.InitializeParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.hotspot.DidChangeHotspotsAvailabilityParams;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;

import static org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.BackendCapability.SECURITY_HOTSPOTS;

/**
 * Tells the client, per configuration scope, whether Security Hotspots are still possible: not for an unbound
 * scope, not when the analyzers loaded for the connection contribute no Security Hotspot rule, and not when the
 * server does not expose the hotspot API.
 * Everything runs on a single thread, off the event threads: plugin loading publishes the events that trigger an
 * evaluation, and an evaluation can load plugins.
 */
public class HotspotsAvailabilityService {

  private static final SonarLintLogger LOG = SonarLintLogger.get();

  private final RulesRepository rulesRepository;
  private final ConfigurationRepository configurationRepository;
  private final SonarLintRpcClient client;
  private final ApplicationEventPublisher eventPublisher;
  private final boolean hotspotCapabilityEnabled;
  private final ExecutorService executorService = FailSafeExecutors.newSingleThreadExecutor("Hotspots Availability");
  private final Set<String> connectionsWithoutHotspotApi = new HashSet<>();
  private final Map<String, Published> lastPublishedByScopeId = new HashMap<>();

  public HotspotsAvailabilityService(RulesRepository rulesRepository, ConfigurationRepository configurationRepository,
    SonarLintRpcClient client, ApplicationEventPublisher eventPublisher, InitializeParams params) {
    this.rulesRepository = rulesRepository;
    this.configurationRepository = configurationRepository;
    this.client = client;
    this.eventPublisher = eventPublisher;
    this.hotspotCapabilityEnabled = params.getBackendCapabilities().contains(SECURITY_HOTSPOTS);
  }

  @EventListener
  public void onConfigurationScopesAdded(ConfigurationScopesAddedWithBindingEvent event) {
    var scopeIds = event.getConfigScopeIds();
    executorService.execute(() -> evaluateScopes(scopeIds));
  }

  @EventListener
  public void onBindingConfigChanged(BindingConfigChangedEvent event) {
    var scopeId = event.configScopeId();
    executorService.execute(() -> {
      var scopeIds = new ArrayList<String>();
      collectScopeAndDescendants(scopeId, scopeIds);
      evaluateScopes(scopeIds);
    });
  }

  private void collectScopeAndDescendants(String scopeId, List<String> scopeIds) {
    scopeIds.add(scopeId);
    // only the children that inherit the binding follow it, at any depth
    configurationRepository.getChildrenWithInheritedBinding(scopeId)
      .forEach(childId -> collectScopeAndDescendants(childId, scopeIds));
  }

  /**
   * Published once the plugins of a connection were reloaded after their downloads ended, or unloaded when there is no
   * analysis scheduler: the evaluation then loads them again.
   */
  @EventListener
  public void onPluginsReloaded(PluginsReloadedEvent event) {
    var connectionId = event.connectionId();
    if (connectionId != null) {
      executorService.execute(() -> evaluateConnection(connectionId));
    }
  }

  @EventListener
  public void onConfigurationScopeRemoved(ConfigurationScopeRemovedEvent event) {
    executorService.execute(() -> lastPublishedByScopeId.remove(event.getRemovedConfigurationScopeId()));
  }

  @EventListener
  public void onConnectionRemoved(ConnectionConfigurationRemovedEvent event) {
    executorService.execute(() -> connectionsWithoutHotspotApi.remove(event.removedConnectionId()));
  }

  /**
   * The connection can now point to another server, whose hotspot API is not known yet.
   */
  @EventListener
  public void onConnectionUpdated(ConnectionConfigurationUpdatedEvent event) {
    clearHotspotApiMissing(event.updatedConnectionId());
  }

  /**
   * To be called when the server answered that the hotspot API does not exist.
   */
  public void onHotspotApiMissing(String connectionId) {
    executorService.execute(() -> {
      if (connectionsWithoutHotspotApi.add(connectionId)) {
        evaluateConnection(connectionId);
      }
    });
  }

  /**
   * To be called when the server answered a hotspot request.
   */
  public void onHotspotApiFound(String connectionId) {
    clearHotspotApiMissing(connectionId);
  }

  private void clearHotspotApiMissing(String connectionId) {
    executorService.execute(() -> {
      if (connectionsWithoutHotspotApi.remove(connectionId)) {
        evaluateConnection(connectionId);
      }
    });
  }

  /**
   * The availability of each connection is evaluated once, as it can load its plugins.
   */
  private void evaluateScopes(Collection<String> scopeIds) {
    var availabilityByConnectionId = new HashMap<String, Optional<HotspotsAvailabilityStatus>>();
    for (var scopeId : scopeIds) {
      if (configurationRepository.getConfigurationScope(scopeId) == null) {
        continue;
      }
      var binding = configurationRepository.getEffectiveBinding(scopeId);
      if (binding.isEmpty()) {
        publishIfChanged(scopeId, null, HotspotsAvailabilityStatus.UNBOUND);
      } else {
        var connectionId = binding.get().connectionId();
        availabilityByConnectionId.computeIfAbsent(connectionId, this::availability)
          .ifPresent(status -> publishIfChanged(scopeId, connectionId, status));
      }
    }
  }

  private void evaluateConnection(String connectionId) {
    var scopeIds = configurationRepository.getBoundScopesToConnection(connectionId).stream()
      .map(BoundScope::getConfigScopeId)
      .toList();
    if (scopeIds.isEmpty()) {
      // the availability loads the plugins of the connection
      return;
    }
    availability(connectionId)
      .ifPresent(status -> scopeIds.forEach(scopeId -> publishIfChanged(scopeId, connectionId, status)));
  }

  /**
   * @return empty when it cannot be told yet: the rules were read before some downloads and none of them is a hotspot
   * rule. The reload that follows the downloads evaluates it again.
   */
  private Optional<HotspotsAvailabilityStatus> availability(String connectionId) {
    if (!hotspotCapabilityEnabled) {
      return Optional.of(HotspotsAvailabilityStatus.CAPABILITY_DISABLED);
    }
    if (connectionsWithoutHotspotApi.contains(connectionId)) {
      return Optional.of(HotspotsAvailabilityStatus.HOTSPOT_API_MISSING);
    }
    try {
      // loads the plugins of the connection when they are not yet
      return rulesRepository.hasSecurityHotspotRules(connectionId)
        .map(hasRules -> hasRules ? HotspotsAvailabilityStatus.AVAILABLE : HotspotsAvailabilityStatus.NO_HOTSPOT_RULES);
    } catch (RuntimeException e) {
      // loading the plugins (downloads that fail to start, a failing listener) or extracting their rules can fail:
      // an unknown value keeps the hotspots UI
      LOG.debug("Could not read the rules of connection '" + connectionId + "', hotspots availability stays unknown",
        e);
      return Optional.empty();
    }
  }

  /**
   * @param connectionId the connection the scope resolved to when the evaluation started, null when it was not bound
   */
  private void publishIfChanged(String scopeId, @Nullable String connectionId, HotspotsAvailabilityStatus status) {
    // the scope can be removed or rebound while it is evaluated: the event that follows evaluates it again, if needed
    var currentConnectionId = configurationRepository.getEffectiveBinding(scopeId)
      .map(Binding::connectionId)
      .orElse(null);
    var published = new Published(connectionId, status);
    var previous = lastPublishedByScopeId.get(scopeId);
    if (configurationRepository.getConfigurationScope(scopeId) == null
      || !Objects.equals(connectionId, currentConnectionId)
      || published.equals(previous)) {
      return;
    }
    LOG.debug("Hotspots availability of scope '{}' is now {}", scopeId, status);
    if (previous == null || previous.status().isAvailable() != status.isAvailable()) {
      client.didChangeHotspotsAvailability(new DidChangeHotspotsAvailabilityParams(scopeId, status.isAvailable()));
    }
    lastPublishedByScopeId.put(scopeId, published);
    try {
      eventPublisher.publishEvent(new HotspotsAvailabilityChangedEvent(scopeId, connectionId, status));
    } catch (RuntimeException e) {
      // the client was told already, and the other scopes must still be
      LOG.error("A listener failed on the hotspots availability change of scope '" + scopeId + "'", e);
    }
  }

  private record Published(@Nullable String connectionId, HotspotsAvailabilityStatus status) {
  }

  @PreDestroy
  public void shutdown() {
    if (!MoreExecutors.shutdownAndAwaitTermination(executorService, 1, TimeUnit.SECONDS)) {
      LOG.warn("Unable to stop hotspots availability executor service in a timely manner");
    }
  }

}

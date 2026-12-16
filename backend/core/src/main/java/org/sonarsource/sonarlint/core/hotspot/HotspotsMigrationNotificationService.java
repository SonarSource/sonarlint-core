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
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import org.sonarsource.sonarlint.core.commons.Binding;
import org.sonarsource.sonarlint.core.commons.BoundScope;
import org.sonarsource.sonarlint.core.commons.log.SonarLintLogger;
import org.sonarsource.sonarlint.core.commons.util.FailSafeExecutors;
import org.sonarsource.sonarlint.core.event.ConfigurationScopeRemovedEvent;
import org.sonarsource.sonarlint.core.event.ConnectionConfigurationRemovedEvent;
import org.sonarsource.sonarlint.core.event.ConnectionConfigurationUpdatedEvent;
import org.sonarsource.sonarlint.core.event.HotspotsAvailabilityChangedEvent;
import org.sonarsource.sonarlint.core.event.HotspotsAvailabilityStatus;
import org.sonarsource.sonarlint.core.event.HotspotsSynchronizedEvent;
import org.sonarsource.sonarlint.core.repository.config.ConfigurationRepository;
import org.sonarsource.sonarlint.core.rpc.protocol.SonarLintRpcClient;
import org.sonarsource.sonarlint.core.rpc.protocol.client.hotspot.ShowHotspotsMigrationMessageParams;
import org.springframework.context.event.EventListener;

/**
 * Asks the client to tell the user, once per connection, that the server still holds hotspots to migrate, when hotspots
 * are not available anymore for a bound scope.
 * It only trusts what happened since the backend started: a hotspot synchronization of a branch of the project that succeeded, which
 * also means that the hotspot API exists and that the client handles hotspots, and a scope whose connection has analyzers without any
 * hotspot rule. An unbound scope, a missing hotspot API or a disabled capability are not that.
 * The stored hotspots are not read before that, as they can be older than the server state.
 * Only the incremental synchronization of SonarQube Server publishes the event, so SonarQube Cloud, whose organizations are
 * migrated by Sonar, never gets the message.
 * Everything runs on a single thread, so the order of the two events does not matter. The binding of a scope is resolved when
 * the message is decided, and the scope only counts for the connection it was evaluated for, so a rebound scope waits for its new status.
 */
public class HotspotsMigrationNotificationService {

  static final String DOCS_URL = "https://docs.sonarsource.com/sonarqube-server/2026.5/server-update-and-maintenance/update/post-update-steps#migrate-hotspots";
  static final String MESSAGE = "Security Hotspots are deprecated. Existing hotspots on the server of connection '%s' still need to be migrated to issues. "
    + "Ask your administrator to run the migration.";
  private static final String NOTIFICATION_ID = "sonarlint.hotspots.migration.%s.id";
  private static final SonarLintLogger LOG = SonarLintLogger.get();

  private final SonarLintRpcClient client;
  private final ConfigurationRepository configurationRepository;
  private final ExecutorService executorService = FailSafeExecutors.newSingleThreadExecutor("Hotspots Migration Notification");
  private final Map<String, String> connectionIdByScopeIdWithoutHotspotRules = new HashMap<>();
  private final Map<Binding, Set<String>> synchronizedBranchesWithHotspotsByBinding = new HashMap<>();
  private final Set<String> notifiedConnectionIds = new HashSet<>();

  public HotspotsMigrationNotificationService(SonarLintRpcClient client, ConfigurationRepository configurationRepository) {
    this.client = client;
    this.configurationRepository = configurationRepository;
  }

  @EventListener
  public void onHotspotsAvailabilityChanged(HotspotsAvailabilityChangedEvent event) {
    var scopeId = event.configScopeId();
    var connectionId = event.connectionId();
    executorService.execute(() -> {
      if (event.status() == HotspotsAvailabilityStatus.HOTSPOT_API_MISSING && connectionId != null) {
        forgetSynchronizedBranches(connectionId);
      }
      if (event.status() != HotspotsAvailabilityStatus.NO_HOTSPOT_RULES || connectionId == null) {
        connectionIdByScopeIdWithoutHotspotRules.remove(scopeId);
        return;
      }
      connectionIdByScopeIdWithoutHotspotRules.put(scopeId, connectionId);
      configurationRepository.getEffectiveBinding(scopeId)
        .filter(binding -> binding.connectionId().equals(connectionId))
        .filter(synchronizedBranchesWithHotspotsByBinding::containsKey)
        .ifPresent(binding -> notifyOnce(connectionId, scopeId));
    });
  }

  @EventListener
  public void onHotspotsSynchronized(HotspotsSynchronizedEvent event) {
    executorService.execute(() -> {
      var binding = new Binding(event.connectionId(), event.sonarProjectKey());
      if (!event.hasHotspots()) {
        synchronizedBranchesWithHotspotsByBinding.computeIfPresent(binding, (b, branches) -> {
          branches.remove(event.sonarBranch());
          return branches.isEmpty() ? null : branches;
        });
        return;
      }
      synchronizedBranchesWithHotspotsByBinding.computeIfAbsent(binding, k -> new HashSet<>()).add(event.sonarBranch());
      configurationRepository.getBoundScopesToConnectionAndSonarProject(event.connectionId(), event.sonarProjectKey()).stream()
        .map(BoundScope::getConfigScopeId)
        .filter(scopeId -> event.connectionId().equals(connectionIdByScopeIdWithoutHotspotRules.get(scopeId)))
        .findFirst()
        .ifPresent(scopeId -> notifyOnce(event.connectionId(), scopeId));
    });
  }

  @EventListener
  public void onConfigurationScopeRemoved(ConfigurationScopeRemovedEvent event) {
    executorService.execute(() -> connectionIdByScopeIdWithoutHotspotRules.remove(event.getRemovedConfigurationScopeId()));
  }

  @EventListener
  public void onConnectionRemoved(ConnectionConfigurationRemovedEvent event) {
    executorService.execute(() -> forgetConnection(event.removedConnectionId()));
  }

  /**
   * The connection can now point to another server, whose hotspots are not known yet.
   */
  @EventListener
  public void onConnectionUpdated(ConnectionConfigurationUpdatedEvent event) {
    executorService.execute(() -> forgetConnection(event.updatedConnectionId()));
  }

  private void forgetConnection(String connectionId) {
    notifiedConnectionIds.remove(connectionId);
    forgetSynchronizedBranches(connectionId);
  }

  private void forgetSynchronizedBranches(String connectionId) {
    synchronizedBranchesWithHotspotsByBinding.keySet().removeIf(binding -> binding.connectionId().equals(connectionId));
  }

  private void notifyOnce(String connectionId, String scopeId) {
    if (!notifiedConnectionIds.add(connectionId)) {
      return;
    }
    LOG.debug("Connection '{}' still has hotspots to migrate", connectionId);
    client.showHotspotsMigrationMessage(new ShowHotspotsMigrationMessageParams(String.format(NOTIFICATION_ID, connectionId), scopeId,
      String.format(MESSAGE, connectionId), DOCS_URL));
  }

  @PreDestroy
  public void shutdown() {
    if (!MoreExecutors.shutdownAndAwaitTermination(executorService, 1, TimeUnit.SECONDS)) {
      LOG.warn("Unable to stop hotspots migration notification executor service in a timely manner");
    }
  }

}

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
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import org.sonarsource.sonarlint.core.branch.SonarProjectBranchTrackingService;
import org.sonarsource.sonarlint.core.commons.BoundScope;
import org.sonarsource.sonarlint.core.commons.ConnectionKind;
import org.sonarsource.sonarlint.core.commons.log.SonarLintLogger;
import org.sonarsource.sonarlint.core.commons.util.FailSafeExecutors;
import org.sonarsource.sonarlint.core.event.ConnectionConfigurationRemovedEvent;
import org.sonarsource.sonarlint.core.event.HotspotsAvailabilityChangedEvent;
import org.sonarsource.sonarlint.core.repository.config.ConfigurationRepository;
import org.sonarsource.sonarlint.core.repository.connection.ConnectionConfigurationRepository;
import org.sonarsource.sonarlint.core.rpc.protocol.SonarLintRpcClient;
import org.sonarsource.sonarlint.core.rpc.protocol.client.hotspot.ShowHotspotsMigrationMessageParams;
import org.sonarsource.sonarlint.core.storage.StorageService;
import org.sonarsource.sonarlint.core.sync.HotspotsSynchronizedEvent;
import org.springframework.context.event.EventListener;

/**
 * Asks the client to tell the user, once per connection, that the server still holds hotspots to migrate, when hotspots
 * are not available anymore for a bound scope. The hotspots are read from the local storage, filled by the hotspot
 * synchronization, so the check runs when the availability turns to false and after each hotspot synchronization.
 * SonarQube Cloud is not concerned: Sonar migrates its organizations.
 */
public class HotspotsMigrationNotificationService {

  static final String DOCS_URL = "https://docs.sonarsource.com/sonarqube-server/2026.5/server-update-and-maintenance/update/post-update-steps#migrate-hotspots";
  static final String MESSAGE = "Security Hotspots are deprecated. Existing hotspots on the server still need to be migrated to issues. "
    + "Ask your administrator to run the migration.";
  private static final String NOTIFICATION_ID = "sonarlint.hotspots.migration.%s.id";
  private static final SonarLintLogger LOG = SonarLintLogger.get();

  private final SonarLintRpcClient client;
  private final ConfigurationRepository configurationRepository;
  private final ConnectionConfigurationRepository connectionRepository;
  private final HotspotsAvailabilityService hotspotsAvailabilityService;
  private final SonarProjectBranchTrackingService branchTrackingService;
  private final StorageService storageService;
  private final ExecutorService executorService = FailSafeExecutors.newSingleThreadExecutor("Hotspots Migration Notification");
  private final Set<String> notifiedConnectionIds = new HashSet<>();

  public HotspotsMigrationNotificationService(SonarLintRpcClient client, ConfigurationRepository configurationRepository,
    ConnectionConfigurationRepository connectionRepository, HotspotsAvailabilityService hotspotsAvailabilityService,
    SonarProjectBranchTrackingService branchTrackingService, StorageService storageService) {
    this.client = client;
    this.configurationRepository = configurationRepository;
    this.connectionRepository = connectionRepository;
    this.hotspotsAvailabilityService = hotspotsAvailabilityService;
    this.branchTrackingService = branchTrackingService;
    this.storageService = storageService;
  }

  @EventListener
  public void onHotspotsAvailabilityChanged(HotspotsAvailabilityChangedEvent event) {
    if (!event.available()) {
      executorService.execute(() -> checkScope(event.configScopeId()));
    }
  }

  @EventListener
  public void onHotspotsSynchronized(HotspotsSynchronizedEvent event) {
    executorService.execute(() -> configurationRepository
      .getBoundScopesToConnectionAndSonarProject(event.connectionId(), event.projectKey()).stream()
      .map(BoundScope::getConfigScopeId)
      .forEach(this::checkScope));
  }

  @EventListener
  public void onConnectionRemoved(ConnectionConfigurationRemovedEvent event) {
    executorService.execute(() -> notifiedConnectionIds.remove(event.removedConnectionId()));
  }

  private void checkScope(String scopeId) {
    var binding = configurationRepository.getEffectiveBinding(scopeId);
    if (binding.isEmpty()) {
      return;
    }
    var connectionId = binding.get().connectionId();
    if (notifiedConnectionIds.contains(connectionId)
      || !hotspotsAvailabilityService.isUnavailable(scopeId)
      || hotspotsAvailabilityService.isHotspotApiMissing(connectionId)) {
      return;
    }
    var connection = connectionRepository.getConnectionById(connectionId);
    if (connection == null || connection.getKind() != ConnectionKind.SONARQUBE) {
      return;
    }
    var branch = branchTrackingService.awaitEffectiveSonarProjectBranch(scopeId);
    if (branch.isEmpty() || !storageService.binding(binding.get()).findings().hasHotspots(branch.get())) {
      return;
    }
    if (notifiedConnectionIds.add(connectionId)) {
      LOG.debug("Connection '{}' still has hotspots to migrate", connectionId);
      client.showHotspotsMigrationMessage(new ShowHotspotsMigrationMessageParams(String.format(NOTIFICATION_ID, connectionId), scopeId, MESSAGE, DOCS_URL));
    }
  }

  @PreDestroy
  public void shutdown() {
    if (!MoreExecutors.shutdownAndAwaitTermination(executorService, 1, TimeUnit.SECONDS)) {
      LOG.warn("Unable to stop hotspots migration notification executor service in a timely manner");
    }
  }

}

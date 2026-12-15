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

import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.mockito.Answers;
import org.sonarsource.sonarlint.core.branch.SonarProjectBranchTrackingService;
import org.sonarsource.sonarlint.core.commons.Binding;
import org.sonarsource.sonarlint.core.commons.ConnectionKind;
import org.sonarsource.sonarlint.core.commons.log.SonarLintLogTester;
import org.sonarsource.sonarlint.core.event.ConnectionConfigurationRemovedEvent;
import org.sonarsource.sonarlint.core.event.HotspotsAvailabilityChangedEvent;
import org.sonarsource.sonarlint.core.repository.config.BindingConfiguration;
import org.sonarsource.sonarlint.core.repository.config.ConfigurationRepository;
import org.sonarsource.sonarlint.core.repository.config.ConfigurationScope;
import org.sonarsource.sonarlint.core.repository.connection.AbstractConnectionConfiguration;
import org.sonarsource.sonarlint.core.repository.connection.ConnectionConfigurationRepository;
import org.sonarsource.sonarlint.core.repository.connection.SonarQubeConnectionConfiguration;
import org.sonarsource.sonarlint.core.rpc.protocol.SonarLintRpcClient;
import org.sonarsource.sonarlint.core.rpc.protocol.client.hotspot.ShowHotspotsMigrationMessageParams;
import org.sonarsource.sonarlint.core.serverconnection.SonarProjectStorage;
import org.sonarsource.sonarlint.core.storage.StorageService;
import org.sonarsource.sonarlint.core.sync.HotspotsSynchronizedEvent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class HotspotsMigrationNotificationServiceTests {

  @RegisterExtension
  static SonarLintLogTester logTester = new SonarLintLogTester();

  private static final String CONNECTION_ID = "connectionId";
  private static final String PROJECT_KEY = "projectKey";
  private static final String BRANCH = "main";

  private final SonarLintRpcClient client = mock(SonarLintRpcClient.class);
  private final ConfigurationRepository configurationRepository = new ConfigurationRepository();
  private final ConnectionConfigurationRepository connectionRepository = mock(ConnectionConfigurationRepository.class);
  private final HotspotsAvailabilityService availabilityService = mock(HotspotsAvailabilityService.class);
  private final SonarProjectBranchTrackingService branchTrackingService = mock(SonarProjectBranchTrackingService.class);
  private final SonarProjectStorage projectStorage = mock(SonarProjectStorage.class, Answers.RETURNS_DEEP_STUBS);
  private HotspotsMigrationNotificationService underTest;

  @BeforeEach
  void prepare() {
    var storageService = mock(StorageService.class);
    when(storageService.binding(new Binding(CONNECTION_ID, PROJECT_KEY))).thenReturn(projectStorage);
    when(connectionRepository.getConnectionById(CONNECTION_ID)).thenReturn(new SonarQubeConnectionConfiguration(CONNECTION_ID, "http://sq", false));
    when(branchTrackingService.awaitEffectiveSonarProjectBranch("scopeId")).thenReturn(Optional.of(BRANCH));
    when(availabilityService.isUnavailable("scopeId")).thenReturn(true);
    when(projectStorage.findings().hasHotspots(BRANCH)).thenReturn(true);
    configurationRepository.addOrReplace(new ConfigurationScope("scopeId", null, true, "scopeId"), new BindingConfiguration(CONNECTION_ID, PROJECT_KEY, false));
    underTest = new HotspotsMigrationNotificationService(client, configurationRepository, connectionRepository, availabilityService, branchTrackingService, storageService);
  }

  @Test
  void it_should_ask_the_client_to_notify_when_hotspots_became_unavailable_and_the_server_still_has_hotspots() {
    underTest.onHotspotsAvailabilityChanged(new HotspotsAvailabilityChangedEvent("scopeId", false));
    underTest.shutdown();

    var captor = org.mockito.ArgumentCaptor.forClass(ShowHotspotsMigrationMessageParams.class);
    verify(client).showHotspotsMigrationMessage(captor.capture());
    var params = captor.getValue();
    assertThat(params.getDoNotShowAgainId()).isEqualTo("sonarlint.hotspots.migration.connectionId.id");
    assertThat(params.getConfigurationScopeId()).isEqualTo("scopeId");
    assertThat(params.getText()).isEqualTo(HotspotsMigrationNotificationService.MESSAGE);
    assertThat(params.getDocsUrl()).isEqualTo(HotspotsMigrationNotificationService.DOCS_URL);
  }

  @Test
  void it_should_notify_after_the_hotspots_synchronization_when_the_hotspots_were_not_stored_yet() {
    when(projectStorage.findings().hasHotspots(BRANCH)).thenReturn(false);
    underTest.onHotspotsAvailabilityChanged(new HotspotsAvailabilityChangedEvent("scopeId", false));
    when(projectStorage.findings().hasHotspots(BRANCH)).thenReturn(true);

    underTest.onHotspotsSynchronized(new HotspotsSynchronizedEvent(CONNECTION_ID, PROJECT_KEY));
    underTest.shutdown();

    verify(client).showHotspotsMigrationMessage(any());
  }

  @Test
  void it_should_notify_only_once_per_connection() {
    underTest.onHotspotsAvailabilityChanged(new HotspotsAvailabilityChangedEvent("scopeId", false));
    underTest.onHotspotsSynchronized(new HotspotsSynchronizedEvent(CONNECTION_ID, PROJECT_KEY));
    underTest.onHotspotsAvailabilityChanged(new HotspotsAvailabilityChangedEvent("scopeId", false));
    underTest.shutdown();

    verify(client, times(1)).showHotspotsMigrationMessage(any());
  }

  @Test
  void it_should_notify_again_after_the_connection_was_removed() {
    underTest.onHotspotsAvailabilityChanged(new HotspotsAvailabilityChangedEvent("scopeId", false));
    underTest.onConnectionRemoved(new ConnectionConfigurationRemovedEvent(CONNECTION_ID));
    underTest.onHotspotsSynchronized(new HotspotsSynchronizedEvent(CONNECTION_ID, PROJECT_KEY));
    underTest.shutdown();

    verify(client, times(2)).showHotspotsMigrationMessage(any());
  }

  @Test
  void it_should_not_notify_when_hotspots_are_available() {
    underTest.onHotspotsAvailabilityChanged(new HotspotsAvailabilityChangedEvent("scopeId", true));
    when(availabilityService.isUnavailable("scopeId")).thenReturn(false);
    underTest.onHotspotsSynchronized(new HotspotsSynchronizedEvent(CONNECTION_ID, PROJECT_KEY));
    underTest.shutdown();

    verify(client, never()).showHotspotsMigrationMessage(any());
  }

  @Test
  void it_should_not_notify_when_the_server_has_no_hotspots() {
    when(projectStorage.findings().hasHotspots(BRANCH)).thenReturn(false);

    underTest.onHotspotsAvailabilityChanged(new HotspotsAvailabilityChangedEvent("scopeId", false));
    underTest.shutdown();

    verify(client, never()).showHotspotsMigrationMessage(any());
  }

  @Test
  void it_should_not_notify_when_the_hotspot_api_is_missing() {
    when(availabilityService.isHotspotApiMissing(CONNECTION_ID)).thenReturn(true);

    underTest.onHotspotsAvailabilityChanged(new HotspotsAvailabilityChangedEvent("scopeId", false));
    underTest.shutdown();

    verify(client, never()).showHotspotsMigrationMessage(any());
  }

  @Test
  void it_should_not_notify_for_sonarqube_cloud() {
    var cloud = mock(AbstractConnectionConfiguration.class);
    when(cloud.getKind()).thenReturn(ConnectionKind.SONARCLOUD);
    when(connectionRepository.getConnectionById(CONNECTION_ID)).thenReturn(cloud);

    underTest.onHotspotsAvailabilityChanged(new HotspotsAvailabilityChangedEvent("scopeId", false));
    underTest.shutdown();

    verify(client, never()).showHotspotsMigrationMessage(any());
  }

  @Test
  void it_should_not_notify_when_the_branch_is_not_known_yet() {
    when(branchTrackingService.awaitEffectiveSonarProjectBranch("scopeId")).thenReturn(Optional.empty());

    underTest.onHotspotsAvailabilityChanged(new HotspotsAvailabilityChangedEvent("scopeId", false));
    underTest.shutdown();

    verify(client, never()).showHotspotsMigrationMessage(any());
  }
}

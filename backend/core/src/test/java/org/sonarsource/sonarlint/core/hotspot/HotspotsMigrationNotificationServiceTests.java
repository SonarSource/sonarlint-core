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

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.mockito.ArgumentCaptor;
import org.mockito.Answers;
import org.sonarsource.sonarlint.core.commons.Binding;
import org.sonarsource.sonarlint.core.commons.ConnectionKind;
import org.sonarsource.sonarlint.core.commons.log.SonarLintLogTester;
import org.sonarsource.sonarlint.core.event.ConnectionConfigurationRemovedEvent;
import org.sonarsource.sonarlint.core.event.ConfigurationScopeRemovedEvent;
import org.sonarsource.sonarlint.core.event.HotspotsAvailabilityChangedEvent;
import org.sonarsource.sonarlint.core.event.HotspotsSynchronizedEvent;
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
  private static final HotspotsAvailabilityChangedEvent UNAVAILABLE = new HotspotsAvailabilityChangedEvent("scopeId", false);
  private static final HotspotsSynchronizedEvent SYNCHRONIZED = new HotspotsSynchronizedEvent(CONNECTION_ID, PROJECT_KEY, BRANCH);

  private final SonarLintRpcClient client = mock(SonarLintRpcClient.class);
  private final ConfigurationRepository configurationRepository = new ConfigurationRepository();
  private final ConnectionConfigurationRepository connectionRepository = mock(ConnectionConfigurationRepository.class);
  private final SonarProjectStorage projectStorage = mock(SonarProjectStorage.class, Answers.RETURNS_DEEP_STUBS);
  private HotspotsMigrationNotificationService underTest;

  @BeforeEach
  void prepare() {
    var storageService = mock(StorageService.class);
    when(storageService.binding(new Binding(CONNECTION_ID, PROJECT_KEY))).thenReturn(projectStorage);
    when(connectionRepository.getConnectionById(CONNECTION_ID)).thenReturn(new SonarQubeConnectionConfiguration(CONNECTION_ID, "http://sq", false));
    when(projectStorage.findings().hasHotspots(BRANCH)).thenReturn(true);
    configurationRepository.addOrReplace(new ConfigurationScope("scopeId", null, true, "scopeId"), new BindingConfiguration(CONNECTION_ID, PROJECT_KEY, false));
    underTest = new HotspotsMigrationNotificationService(client, configurationRepository, connectionRepository, storageService);
  }

  @Test
  void it_should_ask_the_client_to_notify_when_hotspots_became_unavailable_after_a_synchronization_with_hotspots() {
    underTest.onHotspotsAvailabilityChanged(UNAVAILABLE);
    underTest.onHotspotsSynchronized(SYNCHRONIZED);
    underTest.shutdown();

    var captor = ArgumentCaptor.forClass(ShowHotspotsMigrationMessageParams.class);
    verify(client).showHotspotsMigrationMessage(captor.capture());
    var params = captor.getValue();
    assertThat(params.getDoNotShowAgainId()).isEqualTo("sonarlint.hotspots.migration.connectionId.id");
    assertThat(params.getConfigurationScopeId()).isEqualTo("scopeId");
    assertThat(params.getText()).isEqualTo(HotspotsMigrationNotificationService.MESSAGE);
    assertThat(params.getDocsUrl()).isEqualTo(HotspotsMigrationNotificationService.DOCS_URL);
  }

  @Test
  void it_should_notify_when_the_synchronization_comes_before_the_availability() {
    underTest.onHotspotsSynchronized(SYNCHRONIZED);
    underTest.onHotspotsAvailabilityChanged(UNAVAILABLE);
    underTest.shutdown();

    verify(client).showHotspotsMigrationMessage(any());
  }

  @Test
  void it_should_not_read_the_stored_hotspots_before_a_synchronization() {
    underTest.onHotspotsAvailabilityChanged(UNAVAILABLE);
    underTest.shutdown();

    verify(client, never()).showHotspotsMigrationMessage(any());
    verify(projectStorage.findings(), never()).hasHotspots(any());
  }

  @Test
  void it_should_notify_only_once_per_connection_whatever_the_scope() {
    configurationRepository.addOrReplace(new ConfigurationScope("otherScopeId", null, true, "otherScopeId"), new BindingConfiguration(CONNECTION_ID, PROJECT_KEY, false));
    underTest.onHotspotsAvailabilityChanged(UNAVAILABLE);
    underTest.onHotspotsAvailabilityChanged(new HotspotsAvailabilityChangedEvent("otherScopeId", false));
    underTest.onHotspotsSynchronized(SYNCHRONIZED);
    underTest.onHotspotsSynchronized(SYNCHRONIZED);
    underTest.shutdown();

    verify(client, times(1)).showHotspotsMigrationMessage(any());
  }

  @Test
  void it_should_notify_again_after_the_connection_was_removed() {
    underTest.onHotspotsAvailabilityChanged(UNAVAILABLE);
    underTest.onHotspotsSynchronized(SYNCHRONIZED);
    underTest.onConnectionRemoved(new ConnectionConfigurationRemovedEvent(CONNECTION_ID));
    underTest.onHotspotsSynchronized(SYNCHRONIZED);
    underTest.shutdown();

    verify(client, times(2)).showHotspotsMigrationMessage(any());
  }

  @Test
  void it_should_not_notify_when_hotspots_are_available() {
    underTest.onHotspotsAvailabilityChanged(UNAVAILABLE);
    underTest.onHotspotsAvailabilityChanged(new HotspotsAvailabilityChangedEvent("scopeId", true));
    underTest.onHotspotsSynchronized(SYNCHRONIZED);
    underTest.shutdown();

    verify(client, never()).showHotspotsMigrationMessage(any());
  }

  @Test
  void it_should_not_notify_for_a_removed_scope() {
    underTest.onHotspotsAvailabilityChanged(UNAVAILABLE);
    underTest.onConfigurationScopeRemoved(new ConfigurationScopeRemovedEvent(new ConfigurationScope("scopeId", null, true, "scopeId"), BindingConfiguration.noBinding()));
    underTest.onHotspotsSynchronized(SYNCHRONIZED);
    underTest.shutdown();

    verify(client, never()).showHotspotsMigrationMessage(any());
  }

  @Test
  void it_should_not_notify_when_the_synchronized_branch_has_no_hotspots() {
    when(projectStorage.findings().hasHotspots(BRANCH)).thenReturn(false);

    underTest.onHotspotsAvailabilityChanged(UNAVAILABLE);
    underTest.onHotspotsSynchronized(SYNCHRONIZED);
    underTest.shutdown();

    verify(client, never()).showHotspotsMigrationMessage(any());
  }

  @Test
  void it_should_keep_a_branch_with_hotspots_when_another_branch_of_the_project_has_none() {
    when(projectStorage.findings().hasHotspots("feature")).thenReturn(false);

    underTest.onHotspotsSynchronized(SYNCHRONIZED);
    underTest.onHotspotsSynchronized(new HotspotsSynchronizedEvent(CONNECTION_ID, PROJECT_KEY, "feature"));
    underTest.onHotspotsAvailabilityChanged(UNAVAILABLE);
    underTest.shutdown();

    verify(client).showHotspotsMigrationMessage(any());
  }

  @Test
  void it_should_forget_hotspots_that_were_migrated_since_the_previous_synchronization() {
    when(projectStorage.findings().hasHotspots(BRANCH)).thenReturn(true, false);

    underTest.onHotspotsSynchronized(SYNCHRONIZED);
    underTest.onHotspotsSynchronized(SYNCHRONIZED);
    underTest.onHotspotsAvailabilityChanged(UNAVAILABLE);
    underTest.shutdown();

    verify(client, never()).showHotspotsMigrationMessage(any());
  }

  @Test
  void it_should_not_notify_for_sonarqube_cloud() {
    var cloud = mock(AbstractConnectionConfiguration.class);
    when(cloud.getKind()).thenReturn(ConnectionKind.SONARCLOUD);
    when(connectionRepository.getConnectionById(CONNECTION_ID)).thenReturn(cloud);

    underTest.onHotspotsAvailabilityChanged(UNAVAILABLE);
    underTest.onHotspotsSynchronized(SYNCHRONIZED);
    underTest.shutdown();

    verify(client, never()).showHotspotsMigrationMessage(any());
  }
}

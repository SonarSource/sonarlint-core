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
import org.sonarsource.sonarlint.core.commons.log.SonarLintLogTester;
import org.sonarsource.sonarlint.core.event.ConnectionConfigurationRemovedEvent;
import org.sonarsource.sonarlint.core.event.ConfigurationScopeRemovedEvent;
import org.sonarsource.sonarlint.core.event.ConnectionConfigurationUpdatedEvent;
import org.sonarsource.sonarlint.core.event.HotspotsAvailabilityChangedEvent;
import org.sonarsource.sonarlint.core.event.HotspotsAvailabilityStatus;
import org.sonarsource.sonarlint.core.event.HotspotsSynchronizedEvent;
import org.sonarsource.sonarlint.core.repository.config.BindingConfiguration;
import org.sonarsource.sonarlint.core.repository.config.ConfigurationRepository;
import org.sonarsource.sonarlint.core.repository.config.ConfigurationScope;
import org.sonarsource.sonarlint.core.rpc.protocol.SonarLintRpcClient;
import org.sonarsource.sonarlint.core.rpc.protocol.client.hotspot.ShowHotspotsMigrationMessageParams;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

class HotspotsMigrationNotificationServiceTests {

  @RegisterExtension
  static SonarLintLogTester logTester = new SonarLintLogTester();

  private static final String CONNECTION_ID = "connectionId";
  private static final String PROJECT_KEY = "projectKey";
  private static final String BRANCH = "main";
  private static final HotspotsAvailabilityChangedEvent UNAVAILABLE = noHotspotRules("scopeId", CONNECTION_ID);
  private static final HotspotsSynchronizedEvent SYNCHRONIZED = new HotspotsSynchronizedEvent(CONNECTION_ID, PROJECT_KEY, BRANCH, true);
  private static final HotspotsSynchronizedEvent SYNCHRONIZED_WITHOUT_HOTSPOTS = new HotspotsSynchronizedEvent(CONNECTION_ID, PROJECT_KEY, BRANCH, false);

  private final SonarLintRpcClient client = mock(SonarLintRpcClient.class);
  private final ConfigurationRepository configurationRepository = new ConfigurationRepository();
  private HotspotsMigrationNotificationService underTest;

  @BeforeEach
  void prepare() {
    configurationRepository.addOrReplace(new ConfigurationScope("scopeId", null, true, "scopeId"), new BindingConfiguration(CONNECTION_ID, PROJECT_KEY, false));
    underTest = new HotspotsMigrationNotificationService(client, configurationRepository);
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
    assertThat(params.getText()).isEqualTo(String.format(HotspotsMigrationNotificationService.MESSAGE, CONNECTION_ID));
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
  void it_should_not_notify_before_a_synchronization() {
    underTest.onHotspotsAvailabilityChanged(UNAVAILABLE);
    underTest.shutdown();

    verify(client, never()).showHotspotsMigrationMessage(any());
  }

  @Test
  void it_should_notify_only_once_per_connection_whatever_the_scope() {
    configurationRepository.addOrReplace(new ConfigurationScope("otherScopeId", null, true, "otherScopeId"), new BindingConfiguration(CONNECTION_ID, PROJECT_KEY, false));
    underTest.onHotspotsAvailabilityChanged(UNAVAILABLE);
    underTest.onHotspotsAvailabilityChanged(noHotspotRules("otherScopeId", CONNECTION_ID));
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
    underTest.onHotspotsAvailabilityChanged(new HotspotsAvailabilityChangedEvent("scopeId", CONNECTION_ID, HotspotsAvailabilityStatus.AVAILABLE));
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
    underTest.onHotspotsAvailabilityChanged(UNAVAILABLE);
    underTest.onHotspotsSynchronized(SYNCHRONIZED_WITHOUT_HOTSPOTS);
    underTest.shutdown();

    verify(client, never()).showHotspotsMigrationMessage(any());
  }

  @Test
  void it_should_keep_a_branch_with_hotspots_when_another_branch_of_the_project_has_none() {
    underTest.onHotspotsSynchronized(SYNCHRONIZED);
    underTest.onHotspotsSynchronized(new HotspotsSynchronizedEvent(CONNECTION_ID, PROJECT_KEY, "feature", false));
    underTest.onHotspotsAvailabilityChanged(UNAVAILABLE);
    underTest.shutdown();

    verify(client).showHotspotsMigrationMessage(any());
  }

  @Test
  void it_should_forget_hotspots_that_were_migrated_since_the_previous_synchronization() {
    underTest.onHotspotsSynchronized(SYNCHRONIZED);
    underTest.onHotspotsSynchronized(SYNCHRONIZED_WITHOUT_HOTSPOTS);
    underTest.onHotspotsAvailabilityChanged(UNAVAILABLE);
    underTest.shutdown();

    verify(client, never()).showHotspotsMigrationMessage(any());
  }

  @Test
  void it_should_not_notify_for_an_unbound_scope_that_gets_bound_before_its_new_status_is_known() {
    underTest.onHotspotsAvailabilityChanged(new HotspotsAvailabilityChangedEvent("scopeId", null, HotspotsAvailabilityStatus.UNBOUND));
    underTest.onHotspotsSynchronized(SYNCHRONIZED);
    underTest.shutdown();

    verify(client, never()).showHotspotsMigrationMessage(any());
  }

  @Test
  void it_should_not_notify_for_a_scope_rebound_to_another_connection_before_its_new_status_is_known() {
    underTest.onHotspotsAvailabilityChanged(noHotspotRules("scopeId", "previousConnectionId"));
    underTest.onHotspotsSynchronized(SYNCHRONIZED);
    underTest.shutdown();

    verify(client, never()).showHotspotsMigrationMessage(any());
  }

  @Test
  void it_should_not_notify_when_the_hotspot_api_went_missing_after_a_synchronization() {
    underTest.onHotspotsSynchronized(SYNCHRONIZED);
    underTest.onHotspotsAvailabilityChanged(new HotspotsAvailabilityChangedEvent("scopeId", CONNECTION_ID, HotspotsAvailabilityStatus.HOTSPOT_API_MISSING));
    underTest.shutdown();

    verify(client, never()).showHotspotsMigrationMessage(any());
  }

  @Test
  void it_should_forget_the_synchronization_when_the_connection_is_updated() {
    underTest.onHotspotsSynchronized(SYNCHRONIZED);
    underTest.onConnectionUpdated(new ConnectionConfigurationUpdatedEvent(CONNECTION_ID));
    underTest.onHotspotsAvailabilityChanged(UNAVAILABLE);
    underTest.shutdown();

    verify(client, never()).showHotspotsMigrationMessage(any());
  }

  @Test
  void it_should_not_notify_a_connection_the_scope_is_not_bound_to_anymore() {
    configurationRepository.addOrReplace(new ConfigurationScope("scopeId", null, true, "scopeId"), new BindingConfiguration("otherConnectionId", PROJECT_KEY, false));
    underTest.onHotspotsSynchronized(new HotspotsSynchronizedEvent("otherConnectionId", PROJECT_KEY, BRANCH, true));
    underTest.onHotspotsAvailabilityChanged(UNAVAILABLE);
    underTest.shutdown();

    verify(client, never()).showHotspotsMigrationMessage(any());
  }

  private static HotspotsAvailabilityChangedEvent noHotspotRules(String scopeId, String connectionId) {
    return new HotspotsAvailabilityChangedEvent(scopeId, connectionId, HotspotsAvailabilityStatus.NO_HOTSPOT_RULES);
  }
}

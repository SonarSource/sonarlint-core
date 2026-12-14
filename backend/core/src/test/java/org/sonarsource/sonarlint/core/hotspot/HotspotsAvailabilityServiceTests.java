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
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.sonarsource.sonarlint.core.commons.log.LogOutput;
import org.sonarsource.sonarlint.core.commons.log.SonarLintLogTester;
import org.sonarsource.sonarlint.core.event.BindingConfigChangedEvent;
import org.sonarsource.sonarlint.core.event.ConnectionConfigurationUpdatedEvent;
import org.sonarsource.sonarlint.core.event.HotspotsAvailabilityChangedEvent;
import org.sonarsource.sonarlint.core.plugin.PluginsReloadedEvent;
import org.sonarsource.sonarlint.core.repository.config.BindingConfiguration;
import org.sonarsource.sonarlint.core.repository.config.ConfigurationRepository;
import org.sonarsource.sonarlint.core.repository.config.ConfigurationScope;
import org.sonarsource.sonarlint.core.repository.rules.RulesRepository;
import org.sonarsource.sonarlint.core.rpc.protocol.SonarLintRpcClient;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.BackendCapability;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.InitializeParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.hotspot.DidChangeHotspotsAvailabilityParams;
import org.springframework.context.ApplicationEventPublisher;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class HotspotsAvailabilityServiceTests {

  @RegisterExtension
  static SonarLintLogTester logTester = new SonarLintLogTester();

  private static final String CONNECTION_ID = "connectionId";
  private static final BindingConfiguration BOUND = new BindingConfiguration(CONNECTION_ID, "projectKey", false);
  private static final BindingConfiguration UNBOUND = new BindingConfiguration(null, null, false);

  private final RulesRepository rulesRepository = mock(RulesRepository.class);
  private final ConfigurationRepository configurationRepository = new ConfigurationRepository();
  private final SonarLintRpcClient client = mock(SonarLintRpcClient.class);
  private final ApplicationEventPublisher eventPublisher = mock(ApplicationEventPublisher.class);
  private HotspotsAvailabilityService underTest;

  @BeforeEach
  void prepare() {
    var params = mock(InitializeParams.class);
    when(params.getBackendCapabilities()).thenReturn(Set.of(BackendCapability.SECURITY_HOTSPOTS));
    underTest = new HotspotsAvailabilityService(rulesRepository, configurationRepository, client, eventPublisher, params);
  }

  @Test
  void it_should_stay_unknown_without_logging_an_error_when_the_rules_cannot_be_read() {
    when(rulesRepository.hasSecurityHotspotRules(CONNECTION_ID)).thenThrow(new IllegalStateException("Unable to extract rules metadata"));
    addScope("scopeId", null, BOUND);

    underTest.onPluginsReloaded(new PluginsReloadedEvent(CONNECTION_ID));
    underTest.shutdown();

    assertThat(logTester.logs(LogOutput.Level.ERROR)).isEmpty();
    verify(client, never()).didChangeHotspotsAvailability(any());
  }

  @Test
  void it_should_evaluate_the_descendants_that_inherit_the_binding_at_any_depth() {
    when(rulesRepository.hasSecurityHotspotRules(CONNECTION_ID)).thenReturn(Optional.of(true));
    addScope("grandparent", null, BOUND);
    addScope("parent", "grandparent", UNBOUND);
    addScope("child", "parent", UNBOUND);

    underTest.onBindingConfigChanged(new BindingConfigChangedEvent("grandparent", UNBOUND, BOUND));
    underTest.shutdown();

    var captor = ArgumentCaptor.forClass(DidChangeHotspotsAvailabilityParams.class);
    verify(client, times(3)).didChangeHotspotsAvailability(captor.capture());
    assertThat(captor.getAllValues()).extracting(DidChangeHotspotsAvailabilityParams::getConfigurationScopeId, DidChangeHotspotsAvailabilityParams::isAvailable)
      .containsExactlyInAnyOrder(tuple("grandparent", true), tuple("parent", true), tuple("child", true));
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void it_should_publish_the_availability_of_the_scopes_bound_to_a_connection_once_its_plugins_are_reloaded(boolean hasHotspotRules) {
    when(rulesRepository.hasSecurityHotspotRules(CONNECTION_ID)).thenReturn(Optional.of(hasHotspotRules));
    addScope("scopeId", null, BOUND);

    underTest.onPluginsReloaded(new PluginsReloadedEvent(CONNECTION_ID));
    underTest.onPluginsReloaded(new PluginsReloadedEvent(CONNECTION_ID));
    underTest.shutdown();

    verify(eventPublisher, times(1)).publishEvent(new HotspotsAvailabilityChangedEvent("scopeId", hasHotspotRules));
    verify(eventPublisher, times(1)).publishEvent(any(Object.class));
    verify(client, times(1)).didChangeHotspotsAvailability(any());
  }

  @Test
  void it_should_not_read_the_rules_of_a_connection_no_scope_is_bound_to() {
    underTest.onPluginsReloaded(new PluginsReloadedEvent(CONNECTION_ID));
    underTest.shutdown();

    verify(rulesRepository, never()).hasSecurityHotspotRules(anyString());
  }

  @Test
  void it_should_ask_the_hotspot_api_again_once_the_connection_is_updated() {
    when(rulesRepository.hasSecurityHotspotRules(CONNECTION_ID)).thenReturn(Optional.of(true));
    addScope("scopeId", null, BOUND);

    underTest.onHotspotApiMissing(CONNECTION_ID);
    underTest.onConnectionUpdated(new ConnectionConfigurationUpdatedEvent(CONNECTION_ID));
    underTest.shutdown();

    var inOrder = inOrder(eventPublisher);
    inOrder.verify(eventPublisher).publishEvent(new HotspotsAvailabilityChangedEvent("scopeId", false));
    inOrder.verify(eventPublisher).publishEvent(new HotspotsAvailabilityChangedEvent("scopeId", true));
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void it_should_not_publish_for_a_scope_removed_or_rebound_while_it_is_evaluated(boolean removed) {
    addScope("scopeId", null, BOUND);
    when(rulesRepository.hasSecurityHotspotRules(CONNECTION_ID)).thenAnswer(invocation -> {
      if (removed) {
        configurationRepository.remove("scopeId");
      } else {
        configurationRepository.updateBinding("scopeId", new BindingConfiguration("otherConnectionId", "projectKey", false));
      }
      return Optional.of(true);
    });

    underTest.onPluginsReloaded(new PluginsReloadedEvent(CONNECTION_ID));
    underTest.shutdown();

    verify(eventPublisher, never()).publishEvent(any(Object.class));
    verify(client, never()).didChangeHotspotsAvailability(any());
  }

  private void addScope(String scopeId, String parentId, BindingConfiguration binding) {
    configurationRepository.addOrReplace(new ConfigurationScope(scopeId, parentId, true, scopeId), binding);
  }
}

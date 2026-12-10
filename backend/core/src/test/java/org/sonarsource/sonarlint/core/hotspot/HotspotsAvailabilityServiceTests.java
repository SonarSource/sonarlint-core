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

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.sonarsource.sonarlint.core.commons.BoundScope;
import org.sonarsource.sonarlint.core.commons.log.LogOutput;
import org.sonarsource.sonarlint.core.commons.log.SonarLintLogTester;
import org.sonarsource.sonarlint.core.plugin.PluginsRepository;
import org.sonarsource.sonarlint.core.repository.config.ConfigurationRepository;
import org.sonarsource.sonarlint.core.repository.rules.RulesRepository;
import org.sonarsource.sonarlint.core.rpc.protocol.SonarLintRpcClient;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.BackendCapability;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.InitializeParams;
import org.springframework.context.ApplicationEventPublisher;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class HotspotsAvailabilityServiceTests {

  @RegisterExtension
  static SonarLintLogTester logTester = new SonarLintLogTester();

  @Test
  void it_should_stay_unknown_without_logging_an_error_when_the_rules_cannot_be_read() {
    var rulesRepository = mock(RulesRepository.class);
    when(rulesRepository.hasSecurityHotspotRules("connectionId")).thenThrow(new IllegalStateException("Unable to extract rules metadata"));
    var configurationRepository = mock(ConfigurationRepository.class);
    when(configurationRepository.getBoundScopesToConnection("connectionId")).thenReturn(List.of(new BoundScope("scopeId", "connectionId", "projectKey")));
    var client = mock(SonarLintRpcClient.class);
    var params = mock(InitializeParams.class);
    when(params.getBackendCapabilities()).thenReturn(Set.of(BackendCapability.SECURITY_HOTSPOTS));
    var service = new HotspotsAvailabilityService(mock(PluginsRepository.class), rulesRepository, configurationRepository, client,
      mock(ApplicationEventPublisher.class), params);

    service.onHotspotApiMissing("connectionId");
    service.onHotspotApiFound("connectionId");
    service.shutdown();

    assertThat(logTester.logs(LogOutput.Level.ERROR)).isEmpty();
    verify(client, never()).didChangeHotspotsAvailability(any());
  }
}

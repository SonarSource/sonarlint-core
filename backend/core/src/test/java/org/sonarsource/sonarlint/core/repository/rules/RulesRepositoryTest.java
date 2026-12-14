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
package org.sonarsource.sonarlint.core.repository.rules;

import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.sonarsource.sonarlint.core.commons.log.SonarLintLogTester;
import org.sonarsource.sonarlint.core.rules.RulesExtractionHelper;
import org.sonarsource.sonarlint.core.rules.RulesExtractionHelper.ConnectionRules;
import org.sonarsource.sonarlint.core.serverconnection.ConnectionStorage;
import org.sonarsource.sonarlint.core.serverconnection.storage.ServerInfoStorage;
import org.sonarsource.sonarlint.core.storage.StorageService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class RulesRepositoryTest {

  @RegisterExtension
  private static final SonarLintLogTester logTester = new SonarLintLogTester();

  @Test
  void it_should_not_touch_storage_after_rules_are_lazily_loaded_in_connected_mode() {
    var storageService = mock(StorageService.class);
    var extractionHelper = mock(RulesExtractionHelper.class);
    when(extractionHelper.extractRulesForConnection(eq("connection"), any())).thenReturn(new ConnectionRules(List.of(), false));
    var rulesRepository = new RulesRepository(extractionHelper, storageService);
    var connectionStorage = mock(ConnectionStorage.class);
    when(storageService.connection("connection")).thenReturn(connectionStorage);
    var serverInfoStorage = mock(ServerInfoStorage.class);
    when(connectionStorage.serverInfo()).thenReturn(serverInfoStorage);
    when(serverInfoStorage.read()).thenReturn(Optional.empty());
    rulesRepository.getRule("connection", "rule");
    reset(storageService);

    rulesRepository.getRule("connection", "rule");

    verifyNoInteractions(storageService);
  }

  @Test
  void it_should_tell_hotspot_rules_are_unknown_until_the_rules_are_extracted_after_the_downloads() {
    var storageService = mock(StorageService.class, RETURNS_DEEP_STUBS);
    when(storageService.connection("connection").serverInfo().read()).thenReturn(Optional.empty());
    var extractionHelper = mock(RulesExtractionHelper.class);
    when(extractionHelper.extractRulesForConnection(eq("connection"), any()))
      .thenReturn(new ConnectionRules(List.of(), true))
      .thenReturn(new ConnectionRules(List.of(), false));
    var rulesRepository = new RulesRepository(extractionHelper, storageService);

    assertThat(rulesRepository.hasSecurityHotspotRules("connection")).isEmpty();
    rulesRepository.evictFor("connection");
    assertThat(rulesRepository.hasSecurityHotspotRules("connection")).contains(false);
  }

}

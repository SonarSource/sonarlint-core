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
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.sonarsource.sonarlint.core.commons.RuleType;
import org.sonarsource.sonarlint.core.commons.log.SonarLintLogTester;
import org.sonarsource.sonarlint.core.rule.extractor.SonarLintRuleDefinition;
import org.sonarsource.sonarlint.core.rules.RulesExtractionHelper;
import org.sonarsource.sonarlint.core.serverconnection.ConnectionStorage;
import org.sonarsource.sonarlint.core.serverconnection.storage.ServerInfoStorage;
import org.sonarsource.sonarlint.core.storage.StorageService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class RulesRepositoryTest {

  @RegisterExtension
  private static final SonarLintLogTester logTester = new SonarLintLogTester();

  @Test
  void it_should_not_touch_storage_after_rules_are_lazily_loaded_in_connected_mode() {
    var storageService = mock(StorageService.class);
    var rulesRepository = new RulesRepository(mock(RulesExtractionHelper.class), storageService);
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
  void it_should_cache_and_recompute_hasSecurityHotspotRules_after_eviction() {
    var extractionHelper = mock(RulesExtractionHelper.class);
    var storageService = mock(StorageService.class);
    var connectionStorage = mock(ConnectionStorage.class);
    var serverInfoStorage = mock(ServerInfoStorage.class);
    when(storageService.connection("connection")).thenReturn(connectionStorage);
    when(connectionStorage.serverInfo()).thenReturn(serverInfoStorage);
    when(serverInfoStorage.read()).thenReturn(Optional.empty());

    var smellRule = mockRule("java:S100", RuleType.CODE_SMELL);
    var hotspotRule = mockRule("java:S4790", RuleType.SECURITY_HOTSPOT);
    when(extractionHelper.extractRulesForConnection(eq("connection"), anyMap()))
      .thenReturn(List.of(smellRule, hotspotRule))
      .thenReturn(List.of(smellRule));

    var rulesRepository = new RulesRepository(extractionHelper, storageService);

    assertThat(rulesRepository.hasSecurityHotspotRules("connection")).isTrue();
    // Second call uses cached value without re-extracting
    assertThat(rulesRepository.hasSecurityHotspotRules("connection")).isTrue();
    verify(extractionHelper, times(1)).extractRulesForConnection(eq("connection"), anyMap());

    rulesRepository.evictFor("connection");

    assertThat(rulesRepository.hasSecurityHotspotRules("connection")).isFalse();
    verify(extractionHelper, times(2)).extractRulesForConnection(eq("connection"), anyMap());
  }

  private static SonarLintRuleDefinition mockRule(String key, RuleType type) {
    var rule = mock(SonarLintRuleDefinition.class);
    when(rule.getKey()).thenReturn(key);
    when(rule.getType()).thenReturn(type);
    when(rule.getDeprecatedKeys()).thenReturn(Set.of());
    return rule;
  }

}

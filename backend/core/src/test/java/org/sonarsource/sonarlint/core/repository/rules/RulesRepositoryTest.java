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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.sonarsource.sonarlint.core.commons.RuleType;
import org.sonarsource.sonarlint.core.commons.log.SonarLintLogTester;
import org.sonarsource.sonarlint.core.rule.extractor.SonarLintRuleDefinition;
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

  private final RulesExtractionHelper extractionHelper = mock(RulesExtractionHelper.class);

  @Test
  void it_should_not_touch_storage_after_rules_are_lazily_loaded_in_connected_mode() {
    var storageService = mock(StorageService.class);
    when(extractionHelper.extractRulesForConnection(eq("connection"), any()))
      .thenReturn(new ConnectionRules(List.of(), false));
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
    when(extractionHelper.extractRulesForConnection(eq("connection"), any()))
      .thenReturn(new ConnectionRules(List.of(), true))
      .thenReturn(new ConnectionRules(List.of(), false));
    var rulesRepository = newRepository();

    assertThat(rulesRepository.hasSecurityHotspotRules("connection")).isEmpty();
    rulesRepository.evictFor("connection");
    assertThat(rulesRepository.hasSecurityHotspotRules("connection")).contains(false);
  }

  @Test
  void it_should_tell_there_are_hotspot_rules_even_when_the_rules_are_extracted_before_the_downloads() {
    var hotspotRule = rule("hotspot", RuleType.SECURITY_HOTSPOT);
    when(extractionHelper.extractRulesForConnection(eq("connection"), any()))
      .thenReturn(new ConnectionRules(List.of(hotspotRule), true));

    assertThat(newRepository().hasSecurityHotspotRules("connection")).contains(true);
  }

  @Test
  void it_should_not_cache_the_rules_extracted_before_an_eviction_that_happened_during_the_extraction() {
    var underTest = newRepository();
    var staleRule = rule("stale", RuleType.CODE_SMELL);
    var freshRule = rule("fresh", RuleType.CODE_SMELL);
    when(extractionHelper.extractRulesForConnection(eq("connection"), any()))
      .thenAnswer(invocation -> {
        underTest.evictFor("connection");
        return new ConnectionRules(List.of(staleRule), false);
      })
      .thenReturn(new ConnectionRules(List.of(freshRule), false));

    assertThat(underTest.getRule("connection", "fresh")).isPresent();
    assertThat(underTest.getRule("connection", "stale")).isEmpty();
  }

  @Test
  void it_should_not_block_the_other_connections_and_the_embedded_rules_while_one_is_extracted() throws Exception {
    var underTest = newRepository();
    var extracting = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    when(extractionHelper.extractRulesForConnection(eq("slow"), any())).thenAnswer(invocation -> {
      extracting.countDown();
      release.await();
      return new ConnectionRules(List.of(), false);
    });
    var connectionRule = rule("rule", RuleType.CODE_SMELL);
    var embeddedRule = rule("embedded", RuleType.CODE_SMELL);
    when(extractionHelper.extractRulesForConnection(eq("connection"), any()))
      .thenReturn(new ConnectionRules(List.of(connectionRule), false));
    when(extractionHelper.extractEmbeddedRules()).thenReturn(List.of(embeddedRule));
    var slow = new FutureTask<>(() -> underTest.getRule("slow", "rule"));
    // A new thread, unlike a pooled one, inherits the log output of the test.
    new Thread(slow).start();
    try {
      assertThat(extracting.await(5, TimeUnit.SECONDS)).isTrue();

      var other = new FutureTask<>(() -> underTest.getRule("connection", "rule").isPresent()
        && underTest.getEmbeddedRule("embedded").isPresent());
      new Thread(other).start();

      assertThat(other.get(5, TimeUnit.SECONDS)).isTrue();
    } finally {
      release.countDown();
    }
    assertThat(slow.get(5, TimeUnit.SECONDS)).isEmpty();
  }

  private RulesRepository newRepository() {
    var storageService = mock(StorageService.class, RETURNS_DEEP_STUBS);
    when(storageService.connection(any()).serverInfo().read()).thenReturn(Optional.empty());
    return new RulesRepository(extractionHelper, storageService);
  }

  private static SonarLintRuleDefinition rule(String key, RuleType type) {
    var rule = mock(SonarLintRuleDefinition.class);
    when(rule.getKey()).thenReturn(key);
    when(rule.getType()).thenReturn(type);
    return rule;
  }

}

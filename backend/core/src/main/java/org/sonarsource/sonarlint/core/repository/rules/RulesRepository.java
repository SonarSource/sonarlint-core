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

import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import org.sonarsource.sonarlint.core.commons.GenerationGuardedCache;
import org.sonarsource.sonarlint.core.commons.RuleType;
import org.sonarsource.sonarlint.core.commons.log.SonarLintLogger;
import org.sonarsource.sonarlint.core.rule.extractor.SonarLintRuleDefinition;
import org.sonarsource.sonarlint.core.rules.RulesExtractionHelper;
import org.sonarsource.sonarlint.core.serverconnection.ServerSettings;
import org.sonarsource.sonarlint.core.serverconnection.StoredServerInfo;
import org.sonarsource.sonarlint.core.storage.StorageService;

/**
 * Extracting rules loads the plugins, which can take long: each connection is extracted on its own, so one connection
 * never waits for another or for the embedded rules, and an eviction never waits for an extraction in progress, which
 * is discarded and done again.
 */
public class RulesRepository {

  private final SonarLintLogger logger = SonarLintLogger.get();

  private final RulesExtractionHelper extractionHelper;
  private final StorageService storageService;
  private final Object embeddedLock = new Object();
  private Map<String, SonarLintRuleDefinition> embeddedRulesByKey;
  private final GenerationGuardedCache<String, ConnectionRulesCache> rulesByConnectionId =
    new GenerationGuardedCache<>();

  public RulesRepository(RulesExtractionHelper extractionHelper, StorageService storageService) {
    this.extractionHelper = extractionHelper;
    this.storageService = storageService;
  }

  public Collection<SonarLintRuleDefinition> getEmbeddedRules() {
    return embeddedRules().values();
  }

  public Optional<SonarLintRuleDefinition> getEmbeddedRule(String ruleKey) {
    return Optional.ofNullable(embeddedRules().get(ruleKey));
  }

  private Map<String, SonarLintRuleDefinition> embeddedRules() {
    synchronized (embeddedLock) {
      if (embeddedRulesByKey == null) {
        embeddedRulesByKey = byKey(extractionHelper.extractEmbeddedRules());
      }
      return embeddedRulesByKey;
    }
  }

  public Optional<SonarLintRuleDefinition> getRule(String connectionId, String ruleKey) {
    var cache = getOrExtract(connectionId);
    return Optional.ofNullable(cache.rulesByKey().get(ruleKey))
      .or(() -> Optional.ofNullable(cache.rulesByKey().get(cache.ruleKeyReplacements().get(ruleKey))));
  }

  /**
   * @return empty when no rule is a Security Hotspot rule but the rules were extracted before some plugin downloads,
   * which can add some
   */
  public Optional<Boolean> hasSecurityHotspotRules(String connectionId) {
    return getOrExtract(connectionId).hasSecurityHotspotRules();
  }

  private ConnectionRulesCache getOrExtract(String connectionId) {
    return rulesByConnectionId.getOrLoad(connectionId, () -> extract(connectionId), discarded -> logger.debug(
      "Rules of connection '{}' were evicted while extracting them, extracting them again", connectionId)).value();
  }

  private ConnectionRulesCache extract(String connectionId) {
    var serverSettings = storageService.connection(connectionId).serverInfo().read()
      .map(StoredServerInfo::globalSettings);
    var extracted = extractionHelper.extractRulesForConnection(connectionId,
      serverSettings.map(ServerSettings::globalSettings).orElseGet(Map::of));
    var rules = extracted.rules();
    var ruleKeyReplacements = new HashMap<String, String>();
    rules.forEach(rule -> rule.getDeprecatedKeys()
      .forEach(deprecatedKey -> ruleKeyReplacements.put(deprecatedKey, rule.getKey())));
    Optional<Boolean> hasSecurityHotspotRules;
    if (rules.stream().anyMatch(rule -> rule.getType() == RuleType.SECURITY_HOTSPOT)) {
      hasSecurityHotspotRules = Optional.of(true);
    } else {
      hasSecurityHotspotRules = extracted.extractedBeforeDownloads() ? Optional.empty() : Optional.of(false);
    }
    return new ConnectionRulesCache(byKey(rules), ruleKeyReplacements, hasSecurityHotspotRules);
  }

  private static Map<String, SonarLintRuleDefinition> byKey(Collection<SonarLintRuleDefinition> rules) {
    return rules.stream()
      .collect(Collectors.toMap(SonarLintRuleDefinition::getKey, r -> r));
  }

  public void evictFor(String connectionId) {
    logger.debug("Evict cached rules definitions for connection '{}'", connectionId);
    rulesByConnectionId.evict(connectionId, evicted -> {
    });
  }

  public void evictEmbedded() {
    logger.debug("Evict cached embedded rules definitions");
    synchronized (embeddedLock) {
      embeddedRulesByKey = null;
    }
  }

  private record ConnectionRulesCache(Map<String, SonarLintRuleDefinition> rulesByKey,
    Map<String, String> ruleKeyReplacements, Optional<Boolean> hasSecurityHotspotRules) {
  }

}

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
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import org.sonarsource.sonarlint.core.commons.RuleType;
import org.sonarsource.sonarlint.core.commons.log.SonarLintLogger;
import org.sonarsource.sonarlint.core.rule.extractor.SonarLintRuleDefinition;
import org.sonarsource.sonarlint.core.rules.RulesExtractionHelper;
import org.sonarsource.sonarlint.core.serverconnection.ServerSettings;
import org.sonarsource.sonarlint.core.serverconnection.StoredServerInfo;
import org.sonarsource.sonarlint.core.storage.StorageService;

/**
 * Extracting rules loads the plugins, which can take long: each connection is extracted on its own, so one connection
 * never waits for another or for the embedded rules. An eviction does not wait for an extraction in progress: it bumps
 * the generation instead, and an extraction that sees a new generation is discarded and done again.
 */
public class RulesRepository {

  private final SonarLintLogger logger = SonarLintLogger.get();

  private final RulesExtractionHelper extractionHelper;
  private final StorageService storageService;
  private final Object embeddedLock = new Object();
  private Map<String, SonarLintRuleDefinition> embeddedRulesByKey;
  private final Map<String, ConnectionRulesCache> rulesByConnectionId = new ConcurrentHashMap<>();
  private final Map<String, LoadSlot> loadSlotsByConnectionId = new ConcurrentHashMap<>();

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
    while (true) {
      var cached = rulesByConnectionId.get(connectionId);
      if (cached != null) {
        return cached;
      }
      var slot = loadSlotsByConnectionId.computeIfAbsent(connectionId, id -> new LoadSlot());
      synchronized (slot.loadLock) {
        cached = rulesByConnectionId.get(connectionId);
        if (cached != null) {
          return cached;
        }
        var generation = slot.generation();
        var extracted = extract(connectionId);
        if (slot.storeIfUnchanged(generation, () -> rulesByConnectionId.put(connectionId, extracted))) {
          return extracted;
        }
      }
      logger.debug("Rules of connection '{}' were evicted while extracting them, extracting them again", connectionId);
    }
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
    // Done inside compute so that no slot can be created for this connection meanwhile: without a slot, no extraction
    // is in progress.
    loadSlotsByConnectionId.compute(connectionId, (id, slot) -> {
      if (slot == null) {
        rulesByConnectionId.remove(id);
      } else {
        slot.bumpAndEvict(() -> rulesByConnectionId.remove(id));
      }
      return slot;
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

  private static final class LoadSlot {
    private final Object loadLock = new Object();
    private long generation;

    private synchronized long generation() {
      return generation;
    }

    /**
     * Only held to compare and store, or to bump and evict, never while extracting, so an eviction never waits.
     */
    private synchronized boolean storeIfUnchanged(long expectedGeneration, Runnable store) {
      if (generation != expectedGeneration) {
        return false;
      }
      store.run();
      return true;
    }

    private synchronized void bumpAndEvict(Runnable evict) {
      generation++;
      evict.run();
    }
  }

}

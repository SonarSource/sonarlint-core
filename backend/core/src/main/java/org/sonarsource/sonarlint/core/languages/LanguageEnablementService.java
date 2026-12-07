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
package org.sonarsource.sonarlint.core.languages;

import com.google.common.util.concurrent.MoreExecutors;
import jakarta.annotation.PreDestroy;
import java.util.Collection;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import javax.annotation.Nullable;
import org.sonarsource.sonarlint.core.commons.api.SonarLanguage;
import org.sonarsource.sonarlint.core.commons.log.SonarLintLogger;
import org.sonarsource.sonarlint.core.commons.util.FailSafeExecutors;
import org.sonarsource.sonarlint.core.fs.ClientFile;
import org.sonarsource.sonarlint.core.fs.FileOpenedEvent;
import org.sonarsource.sonarlint.core.fs.FileSystemInitializedEvent;
import org.sonarsource.sonarlint.core.repository.config.ConfigurationRepository;
import org.sonarsource.sonarlint.core.rpc.protocol.SonarLintRpcClient;
import org.sonarsource.sonarlint.core.rpc.protocol.client.language.LanguageEnablementTrigger;
import org.sonarsource.sonarlint.core.rpc.protocol.client.language.SuggestEnablingLanguagesParams;
import org.sonarsource.sonarlint.core.rpc.protocol.common.Language;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;

/**
 * Applies the user language selection in standalone mode and suggests supported languages that are still off.
 * Connected mode keeps the whole catalog. Each language is suggested at most once per scope during the session.
 * <p>
 * The selection is stored at once. Listeners of {@link StandaloneEnabledLanguagesChangedEvent} reload plugins, so the event
 * is published on a dedicated thread and the RPC thread is not blocked by that reload.
 */
public class LanguageEnablementService {
  private static final SonarLintLogger LOG = SonarLintLogger.get();

  private final LanguageSupportRepository languageSupportRepository;
  private final ConfigurationRepository configurationRepository;
  private final ApplicationEventPublisher eventPublisher;
  private final SonarLintRpcClient client;
  private final Map<String, Set<Language>> alreadySuggestedByScope = new ConcurrentHashMap<>();
  private final ExecutorService executor = FailSafeExecutors.newSingleThreadExecutor("sonarlint-language-enablement");

  public LanguageEnablementService(LanguageSupportRepository languageSupportRepository, ConfigurationRepository configurationRepository,
    ApplicationEventPublisher eventPublisher, SonarLintRpcClient client) {
    this.languageSupportRepository = languageSupportRepository;
    this.configurationRepository = configurationRepository;
    this.eventPublisher = eventPublisher;
    this.client = client;
  }

  public void setStandaloneEnabledLanguages(@Nullable Set<Language> requested) {
    var sonarLanguages = requested == null ? null : toSonarLanguages(requested);
    if (languageSupportRepository.setStandaloneEnabledLanguages(sonarLanguages)) {
      var event = new StandaloneEnabledLanguagesChangedEvent(languageSupportRepository.getEnabledLanguagesInStandaloneMode());
      var logOutput = LOG.getTargetForCopy();
      // A single thread keeps successive changes in order.
      executor.execute(() -> {
        LOG.setTarget(logOutput);
        try {
          eventPublisher.publishEvent(event);
        } catch (RuntimeException error) {
          LOG.error("Could not apply the standalone language selection", error);
        } finally {
          LOG.setTarget(null);
        }
      });
    }
  }

  private static Set<SonarLanguage> toSonarLanguages(Set<Language> languages) {
    var sonarLanguages = EnumSet.noneOf(SonarLanguage.class);
    languages.forEach(language -> sonarLanguages.add(SonarLanguage.valueOf(language.name())));
    return sonarLanguages;
  }

  @PreDestroy
  public void shutdown() {
    if (!MoreExecutors.shutdownAndAwaitTermination(executor, 1, TimeUnit.SECONDS)) {
      LOG.warn("Unable to stop the language enablement executor in a timely manner");
    }
  }

  @EventListener
  public void onFileSystemInitialized(FileSystemInitializedEvent event) {
    if (!maySuggest(event.configurationScopeId())) {
      return;
    }
    var fileNames = event.files().stream()
      .map(ClientFile::getClientRelativePath)
      .map(path -> path.getFileName() == null ? path.toString() : path.getFileName().toString())
      .toList();
    suggest(event.configurationScopeId(), SuffixLanguageDetection.detect(fileNames), LanguageEnablementTrigger.PROJECT_FILES);
  }

  @EventListener
  public void onFileOpened(FileOpenedEvent event) {
    if (!maySuggest(event.configurationScopeId())) {
      return;
    }
    var path = event.fileUri().getPath();
    if (path == null) {
      return;
    }
    suggest(event.configurationScopeId(), SuffixLanguageDetection.detect(Set.of(SuffixLanguageDetection.fileName(path))), LanguageEnablementTrigger.FILE_OPENED);
  }

  /**
   * Bound scopes and a selection that already includes every standalone language cannot produce a suggestion.
   * Checking that first avoids reading every project file.
   */
  private boolean maySuggest(String configurationScopeId) {
    if (configurationRepository.getEffectiveBinding(configurationScopeId).isPresent()) {
      return false;
    }
    var enabled = languageSupportRepository.getEnabledLanguagesInStandaloneMode();
    return languageSupportRepository.getSupportedLanguagesInStandaloneMode().stream()
      .anyMatch(language -> !enabled.contains(language) && !languageSupportRepository.isSupportedOnlyInConnectedMode(language));
  }

  private void suggest(String configurationScopeId, Collection<SonarLanguage> detected, LanguageEnablementTrigger trigger) {
    if (configurationRepository.getEffectiveBinding(configurationScopeId).isPresent()) {
      return;
    }
    var supported = languageSupportRepository.getSupportedLanguagesInStandaloneMode();
    var enabled = languageSupportRepository.getEnabledLanguagesInStandaloneMode();
    var candidates = EnumSet.noneOf(SonarLanguage.class);
    candidates.addAll(detected);
    candidates.retainAll(supported);
    candidates.removeAll(enabled);
    var languages = EnumSet.noneOf(Language.class);
    for (var language : candidates) {
      if (languageSupportRepository.isSupportedOnlyInConnectedMode(language)) {
        continue;
      }
      languages.add(Language.valueOf(language.name()));
    }
    if (languages.isEmpty()) {
      return;
    }
    var alreadySuggested = alreadySuggestedByScope.computeIfAbsent(configurationScopeId, id -> ConcurrentHashMap.newKeySet());
    languages.removeIf(language -> !alreadySuggested.add(language));
    if (!languages.isEmpty()) {
      client.suggestEnablingLanguages(new SuggestEnablingLanguagesParams(configurationScopeId, Set.copyOf(languages), trigger));
    }
  }
}

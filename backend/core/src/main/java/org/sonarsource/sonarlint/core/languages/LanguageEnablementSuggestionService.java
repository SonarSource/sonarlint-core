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
import java.util.EnumSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import javax.annotation.Nullable;
import org.sonarsource.sonarlint.core.commons.api.SonarLanguage;
import org.sonarsource.sonarlint.core.commons.log.SonarLintLogger;
import org.sonarsource.sonarlint.core.commons.progress.ExecutorServiceShutdownWatchable;
import org.sonarsource.sonarlint.core.commons.util.FailSafeExecutors;
import org.sonarsource.sonarlint.core.event.ConfigurationScopeRemovedEvent;
import org.sonarsource.sonarlint.core.event.ConfigurationScopesAddedWithBindingEvent;
import org.sonarsource.sonarlint.core.fs.ClientFile;
import org.sonarsource.sonarlint.core.fs.ClientFileSystemService;
import org.sonarsource.sonarlint.core.fs.FileOpenedEvent;
import org.sonarsource.sonarlint.core.repository.config.ConfigurationRepository;
import org.sonarsource.sonarlint.core.rpc.protocol.SonarLintRpcClient;
import org.sonarsource.sonarlint.core.rpc.protocol.client.language.LanguageEnablementTrigger;
import org.sonarsource.sonarlint.core.rpc.protocol.client.language.SuggestEnablingLanguagesParams;
import org.sonarsource.sonarlint.core.rpc.protocol.common.Language;
import org.springframework.context.event.EventListener;

/**
 * Suggests enabling standalone languages that the user turned off, when files of those languages are in an unbound scope.
 * Each language is suggested at most once per scope while the scope stays open.
 * <p>
 * A file language comes from the IDE when it detected one, else from the default suffixes. The project files are listed
 * on a dedicated thread, and only when the scope still has a language to suggest.
 */
public class LanguageEnablementSuggestionService {
  private static final SonarLintLogger LOG = SonarLintLogger.get();

  private final LanguageSupportRepository languageSupportRepository;
  private final ConfigurationRepository configurationRepository;
  private final ClientFileSystemService clientFileSystemService;
  private final SonarLintRpcClient client;
  private final Map<String, Set<SonarLanguage>> alreadySuggestedByScope = new ConcurrentHashMap<>();
  private final ExecutorServiceShutdownWatchable<?> executorService = new ExecutorServiceShutdownWatchable<>(
    FailSafeExecutors.newSingleThreadExecutor("sonarlint-language-enablement-suggestion"));

  public LanguageEnablementSuggestionService(LanguageSupportRepository languageSupportRepository, ConfigurationRepository configurationRepository,
    ClientFileSystemService clientFileSystemService, SonarLintRpcClient client) {
    this.languageSupportRepository = languageSupportRepository;
    this.configurationRepository = configurationRepository;
    this.clientFileSystemService = clientFileSystemService;
    this.client = client;
  }

  @EventListener
  public void onConfigurationScopesAdded(ConfigurationScopesAddedWithBindingEvent event) {
    for (var configurationScopeId : event.getConfigScopeIds()) {
      if (!suggestableLanguages(configurationScopeId).isEmpty()) {
        executorService.execute(() -> suggestFromProjectFiles(configurationScopeId));
      }
    }
  }

  @EventListener
  public void onFileOpened(FileOpenedEvent event) {
    var configurationScopeId = event.configurationScopeId();
    var suggestable = suggestableLanguages(configurationScopeId);
    if (suggestable.isEmpty()) {
      return;
    }
    var clientFile = clientFileSystemService.getClientFile(event.fileUri());
    var language = clientFile == null ? languageOfPath(event.fileUri().getPath()) : languageOf(clientFile);
    language.filter(suggestable::contains)
      .ifPresent(detected -> suggest(configurationScopeId, EnumSet.of(detected), LanguageEnablementTrigger.FILE_OPENED));
  }

  @EventListener
  public void onConfigurationScopeRemoved(ConfigurationScopeRemovedEvent event) {
    alreadySuggestedByScope.remove(event.getRemovedConfigurationScopeId());
  }

  private void suggestFromProjectFiles(String configurationScopeId) {
    var suggestable = suggestableLanguages(configurationScopeId);
    if (suggestable.isEmpty()) {
      return;
    }
    var detected = EnumSet.noneOf(SonarLanguage.class);
    for (var file : clientFileSystemService.getFiles(configurationScopeId)) {
      languageOf(file).filter(suggestable::contains).ifPresent(detected::add);
      if (detected.size() == suggestable.size()) {
        break;
      }
    }
    suggest(configurationScopeId, detected, LanguageEnablementTrigger.PROJECT_FILES);
  }

  /**
   * Supported standalone languages that are off and were not suggested yet for this scope. A bound scope ignores the
   * standalone selection, so it has none. Neither has a scope removed before a queued scan runs.
   */
  private Set<SonarLanguage> suggestableLanguages(String configurationScopeId) {
    if (!isOpen(configurationScopeId) || configurationRepository.getEffectiveBinding(configurationScopeId).isPresent()) {
      return Set.of();
    }
    var suggestable = languageSupportRepository.getStandaloneLanguagesNotEnabled();
    var alreadySuggested = alreadySuggestedByScope.get(configurationScopeId);
    if (alreadySuggested != null) {
      suggestable.removeAll(alreadySuggested);
    }
    return suggestable;
  }

  private void suggest(String configurationScopeId, Set<SonarLanguage> detected, LanguageEnablementTrigger trigger) {
    // The scope may have been removed while its files were scanned: do not keep state for it
    if (detected.isEmpty() || !isOpen(configurationScopeId)) {
      return;
    }
    var alreadySuggested = alreadySuggestedByScope.computeIfAbsent(configurationScopeId, id -> ConcurrentHashMap.newKeySet());
    // Another thread may have suggested some of them in the meantime: only the languages added here are sent
    var languages = detected.stream()
      .filter(alreadySuggested::add)
      .map(language -> Language.valueOf(language.name()))
      .collect(Collectors.toSet());
    // The scope may have been removed after the check above, once its state was already cleared: forget what was just recorded
    if (!isOpen(configurationScopeId)) {
      alreadySuggestedByScope.remove(configurationScopeId, alreadySuggested);
      return;
    }
    if (!languages.isEmpty()) {
      client.suggestEnablingLanguages(new SuggestEnablingLanguagesParams(configurationScopeId, languages, trigger));
    }
  }

  private boolean isOpen(String configurationScopeId) {
    return configurationRepository.getConfigurationScope(configurationScopeId) != null;
  }

  private static Optional<SonarLanguage> languageOf(ClientFile file) {
    var detectedByClient = file.getDetectedLanguage();
    return detectedByClient != null ? Optional.of(detectedByClient) : SonarLanguage.forFileName(file.getFileName());
  }

  /**
   * A file that the backend does not know yet, for instance outside the listed project files.
   */
  private static Optional<SonarLanguage> languageOfPath(@Nullable String path) {
    return path == null ? Optional.empty() : SonarLanguage.forFileName(path);
  }

  @PreDestroy
  public void shutdown() {
    if (!MoreExecutors.shutdownAndAwaitTermination(executorService, 1, TimeUnit.SECONDS)) {
      LOG.warn("Unable to stop the language enablement suggestion executor in a timely manner");
    }
  }
}

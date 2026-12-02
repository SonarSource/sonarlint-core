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

import java.util.Collection;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import javax.annotation.Nullable;
import org.sonarsource.sonarlint.core.commons.api.SonarLanguage;
import org.sonarsource.sonarlint.core.fs.ClientFile;
import org.sonarsource.sonarlint.core.fs.FileOpenedEvent;
import org.sonarsource.sonarlint.core.fs.FileSystemInitializedEvent;
import org.sonarsource.sonarlint.core.repository.config.ConfigurationRepository;
import org.sonarsource.sonarlint.core.repository.connection.ConnectionConfigurationRepository;
import org.sonarsource.sonarlint.core.rpc.protocol.SonarLintRpcClient;
import org.sonarsource.sonarlint.core.rpc.protocol.client.language.LanguageEnablementTrigger;
import org.sonarsource.sonarlint.core.rpc.protocol.client.language.SuggestEnablingLanguagesParams;
import org.sonarsource.sonarlint.core.rpc.protocol.common.Language;
import org.sonarsource.sonarlint.core.sync.PluginsSynchronizedEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;

/**
 * Applies the user language selection in standalone mode and suggests supported languages that are still off.
 * Connected mode keeps the whole catalog. Each language is suggested at most once per scope during the session.
 */
public class LanguageEnablementService {

  private final LanguageSupportRepository languageSupportRepository;
  private final ConnectionConfigurationRepository connectionConfigurationRepository;
  private final ConfigurationRepository configurationRepository;
  private final ApplicationEventPublisher eventPublisher;
  private final SonarLintRpcClient client;
  private final Map<String, Set<Language>> alreadySuggestedByScope = new ConcurrentHashMap<>();

  public LanguageEnablementService(LanguageSupportRepository languageSupportRepository,
    ConnectionConfigurationRepository connectionConfigurationRepository, ConfigurationRepository configurationRepository,
    ApplicationEventPublisher eventPublisher, SonarLintRpcClient client) {
    this.languageSupportRepository = languageSupportRepository;
    this.connectionConfigurationRepository = connectionConfigurationRepository;
    this.configurationRepository = configurationRepository;
    this.eventPublisher = eventPublisher;
    this.client = client;
  }

  public void setEnabledLanguages(@Nullable Set<Language> requested) {
    var sonarLanguages = requested == null ? EnumSet.allOf(SonarLanguage.class)
      : requested.stream().map(language -> SonarLanguage.valueOf(language.name())).collect(Collectors.toSet());
    if (languageSupportRepository.setEnabledLanguages(sonarLanguages)) {
      eventPublisher.publishEvent(new PluginsSynchronizedEvent(null));
      connectionConfigurationRepository.getConnectionsById().keySet()
        .forEach(connectionId -> eventPublisher.publishEvent(new PluginsSynchronizedEvent(connectionId)));
    }
  }

  @EventListener
  public void onFileSystemInitialized(FileSystemInitializedEvent event) {
    var fileNames = event.files().stream()
      .map(ClientFile::getClientRelativePath)
      .map(path -> path.getFileName() == null ? path.toString() : path.getFileName().toString())
      .toList();
    suggest(event.configurationScopeId(), SuffixLanguageDetection.detect(fileNames), LanguageEnablementTrigger.PROJECT_FILES);
  }

  @EventListener
  public void onFileOpened(FileOpenedEvent event) {
    var path = event.fileUri().getPath();
    if (path == null) {
      return;
    }
    suggest(event.configurationScopeId(), SuffixLanguageDetection.detect(Set.of(SuffixLanguageDetection.fileName(path))), LanguageEnablementTrigger.FILE_OPENED);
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

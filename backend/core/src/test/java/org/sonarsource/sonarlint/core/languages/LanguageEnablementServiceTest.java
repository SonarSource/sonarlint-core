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

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.sonarsource.sonarlint.core.commons.Binding;
import org.sonarsource.sonarlint.core.commons.api.SonarLanguage;
import org.sonarsource.sonarlint.core.repository.config.ConfigurationRepository;
import org.sonarsource.sonarlint.core.fs.ClientFile;
import org.sonarsource.sonarlint.core.fs.FileOpenedEvent;
import org.sonarsource.sonarlint.core.fs.FileSystemInitializedEvent;
import org.sonarsource.sonarlint.core.repository.connection.ConnectionConfigurationRepository;
import org.sonarsource.sonarlint.core.rpc.protocol.SonarLintRpcClient;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.InitializeParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.language.LanguageEnablementTrigger;
import org.sonarsource.sonarlint.core.rpc.protocol.client.language.SuggestEnablingLanguagesParams;
import org.sonarsource.sonarlint.core.rpc.protocol.common.Language;
import org.sonarsource.sonarlint.core.sync.PluginsSynchronizedEvent;
import org.springframework.context.ApplicationEventPublisher;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class LanguageEnablementServiceTest {

  @Test
  void suggests_each_standalone_language_once_per_scope() {
    var params = mock(InitializeParams.class);
    when(params.getSupportedLanguagesInStandaloneMode()).thenReturn(Set.of(Language.JAVA, Language.PYTHON));
    when(params.getExtraSupportedLanguagesInConnectedMode()).thenReturn(Set.of(Language.C));
    when(params.getEnabledLanguages()).thenReturn(Set.of(Language.PYTHON));
    var connections = mock(ConnectionConfigurationRepository.class);
    when(connections.getConnectionsById()).thenReturn(Map.of());
    var client = mock(SonarLintRpcClient.class);
    var service = new LanguageEnablementService(new LanguageSupportRepository(params), connections, unboundConfiguration(), mock(ApplicationEventPublisher.class), client);

    var javaFile = file("src/Foo.java");
    var cFile = file("src/foo.c");
    service.onFileSystemInitialized(new FileSystemInitializedEvent("scope", List.of(javaFile, cFile)));
    service.onFileSystemInitialized(new FileSystemInitializedEvent("scope", List.of(javaFile)));
    service.onFileOpened(new FileOpenedEvent("scope", Path.of("src/Foo.java").toUri()));

    var captor = org.mockito.ArgumentCaptor.forClass(SuggestEnablingLanguagesParams.class);
    verify(client, times(1)).suggestEnablingLanguages(captor.capture());
    assertThat(captor.getValue().getConfigurationScopeId()).isEqualTo("scope");
    assertThat(captor.getValue().getLanguages()).containsExactly(Language.JAVA);
    assertThat(captor.getValue().getTrigger()).isEqualTo(LanguageEnablementTrigger.PROJECT_FILES);
  }

  @Test
  void null_selection_enables_every_supported_language() {
    var params = mock(InitializeParams.class);
    when(params.getSupportedLanguagesInStandaloneMode()).thenReturn(Set.of(Language.JAVA));
    when(params.getExtraSupportedLanguagesInConnectedMode()).thenReturn(Set.of(Language.C));
    when(params.getEnabledLanguages()).thenReturn(Set.of());
    var repository = new LanguageSupportRepository(params);
    var connections = mock(ConnectionConfigurationRepository.class);
    when(connections.getConnectionsById()).thenReturn(Map.of());
    var publisher = mock(ApplicationEventPublisher.class);
    var service = new LanguageEnablementService(repository, connections, unboundConfiguration(), publisher, mock(SonarLintRpcClient.class));

    service.setEnabledLanguages(null);

    assertThat(repository.getEnabledLanguagesInStandaloneMode()).containsExactly(SonarLanguage.JAVA);
    assertThat(repository.getEnabledLanguagesInConnectedMode()).containsExactlyInAnyOrder(SonarLanguage.JAVA, SonarLanguage.C);
    verify(publisher).publishEvent(new PluginsSynchronizedEvent(null));
  }

  @Test
  void does_not_suggest_languages_for_a_bound_scope() {
    var params = mock(InitializeParams.class);
    when(params.getSupportedLanguagesInStandaloneMode()).thenReturn(Set.of(Language.JAVA));
    when(params.getExtraSupportedLanguagesInConnectedMode()).thenReturn(Set.of());
    when(params.getEnabledLanguages()).thenReturn(Set.of());
    var configuration = mock(ConfigurationRepository.class);
    when(configuration.getEffectiveBinding(anyString())).thenReturn(Optional.of(new Binding("connection", "project")));
    var client = mock(SonarLintRpcClient.class);
    var service = new LanguageEnablementService(new LanguageSupportRepository(params), mock(ConnectionConfigurationRepository.class), configuration,
      mock(ApplicationEventPublisher.class), client);

    service.onFileOpened(new FileOpenedEvent("bound", Path.of("src/Foo.java").toUri()));

    verify(client, never()).suggestEnablingLanguages(org.mockito.ArgumentMatchers.any());
  }

  private static ConfigurationRepository unboundConfiguration() {
    var configuration = mock(ConfigurationRepository.class);
    when(configuration.getEffectiveBinding(anyString())).thenReturn(Optional.empty());
    return configuration;
  }

  private static ClientFile file(String relativePath) {
    var file = mock(ClientFile.class);
    when(file.getClientRelativePath()).thenReturn(Path.of(relativePath));
    return file;
  }
}

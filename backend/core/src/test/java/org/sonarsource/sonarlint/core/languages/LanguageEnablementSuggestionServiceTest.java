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

import java.net.URI;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import javax.annotation.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.sonarsource.sonarlint.core.commons.Binding;
import org.sonarsource.sonarlint.core.commons.api.SonarLanguage;
import org.sonarsource.sonarlint.core.event.ConfigurationScopeRemovedEvent;
import org.sonarsource.sonarlint.core.event.ConfigurationScopesAddedWithBindingEvent;
import org.sonarsource.sonarlint.core.fs.ClientFile;
import org.sonarsource.sonarlint.core.fs.ClientFileSystemService;
import org.sonarsource.sonarlint.core.fs.FileOpenedEvent;
import org.sonarsource.sonarlint.core.repository.config.BindingConfiguration;
import org.sonarsource.sonarlint.core.repository.config.ConfigurationRepository;
import org.sonarsource.sonarlint.core.repository.config.ConfigurationScope;
import org.sonarsource.sonarlint.core.repository.config.ConfigurationScopeWithBinding;
import org.sonarsource.sonarlint.core.rpc.protocol.SonarLintRpcClient;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.InitializeParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.language.LanguageEnablementTrigger;
import org.sonarsource.sonarlint.core.rpc.protocol.client.language.SuggestEnablingLanguagesParams;
import org.sonarsource.sonarlint.core.rpc.protocol.common.Language;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.after;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class LanguageEnablementSuggestionServiceTest {

  private static final String SCOPE = "scope";
  private static final String OTHER_SCOPE = "otherScope";

  private final ConfigurationRepository configurationRepository = mock(ConfigurationRepository.class);
  private final ClientFileSystemService clientFileSystemService = mock(ClientFileSystemService.class);
  private final SonarLintRpcClient client = mock(SonarLintRpcClient.class);
  private LanguageEnablementSuggestionService underTest;

  @AfterEach
  void tearDown() {
    if (underTest != null) {
      underTest.shutdown();
    }
  }

  @Test
  void should_suggest_each_project_file_language_once_per_scope() {
    createService(Set.of(Language.PYTHON));
    when(clientFileSystemService.getFiles(SCOPE)).thenReturn(List.of(file(SCOPE, "src/Foo.java"), file(SCOPE, "src/bar.py"), file(SCOPE, "src/foo.c")));

    underTest.onConfigurationScopesAdded(added(SCOPE));
    var suggestion = awaitSuggestion();
    underTest.onConfigurationScopesAdded(added(SCOPE));
    underTest.onFileOpened(new FileOpenedEvent(SCOPE, URI.create("file:///src/Foo.java")));

    assertThat(suggestion.getConfigurationScopeId()).isEqualTo(SCOPE);
    assertThat(suggestion.getLanguages()).containsExactly(Language.JAVA);
    assertThat(suggestion.getTrigger()).isEqualTo(LanguageEnablementTrigger.PROJECT_FILES);
    verify(client, after(200).times(1)).suggestEnablingLanguages(any());
  }

  @Test
  void should_suggest_the_language_of_an_opened_file() {
    createService(Set.of());
    var uri = URI.create("file:///src/Foo.java");
    when(clientFileSystemService.getClientFile(uri)).thenReturn(file(SCOPE, "src/Foo.java"));

    underTest.onFileOpened(new FileOpenedEvent(SCOPE, uri));

    var suggestion = awaitSuggestion();
    assertThat(suggestion.getLanguages()).containsExactly(Language.JAVA);
    assertThat(suggestion.getTrigger()).isEqualTo(LanguageEnablementTrigger.FILE_OPENED);
  }

  @Test
  void should_use_the_file_extension_when_the_opened_file_is_not_listed() {
    createService(Set.of());

    underTest.onFileOpened(new FileOpenedEvent(SCOPE, URI.create("file:///src/bar.py")));

    assertThat(awaitSuggestion().getLanguages()).containsExactly(Language.PYTHON);
  }

  @Test
  void should_use_the_language_detected_by_the_client() {
    createService(Set.of());
    var uri = URI.create("file:///Dockerfile");
    when(clientFileSystemService.getClientFile(uri)).thenReturn(file(SCOPE, "Dockerfile", SonarLanguage.DOCKER));

    underTest.onFileOpened(new FileOpenedEvent(SCOPE, uri));

    assertThat(awaitSuggestion().getLanguages()).containsExactly(Language.DOCKER);
  }

  @Test
  void should_suggest_independently_for_each_scope() {
    createService(Set.of());
    when(clientFileSystemService.getFiles(SCOPE)).thenReturn(List.of(file(SCOPE, "src/Foo.java")));
    when(clientFileSystemService.getFiles(OTHER_SCOPE)).thenReturn(List.of(file(OTHER_SCOPE, "src/Foo.java")));

    underTest.onConfigurationScopesAdded(added(SCOPE, OTHER_SCOPE));

    var captor = ArgumentCaptor.forClass(SuggestEnablingLanguagesParams.class);
    verify(client, timeout(5000).times(2)).suggestEnablingLanguages(captor.capture());
    assertThat(captor.getAllValues())
      .extracting(SuggestEnablingLanguagesParams::getConfigurationScopeId)
      .containsExactlyInAnyOrder(SCOPE, OTHER_SCOPE);
    assertThat(captor.getAllValues()).allSatisfy(params -> assertThat(params.getLanguages()).containsExactly(Language.JAVA));
  }

  @Test
  void should_suggest_again_after_the_scope_is_removed() {
    createService(Set.of());
    var uri = URI.create("file:///src/Foo.java");

    underTest.onFileOpened(new FileOpenedEvent(SCOPE, uri));
    underTest.onFileOpened(new FileOpenedEvent(SCOPE, uri));
    underTest.onConfigurationScopeRemoved(new ConfigurationScopeRemovedEvent(new ConfigurationScope(SCOPE, null, true, "Scope"), BindingConfiguration.noBinding()));
    underTest.onFileOpened(new FileOpenedEvent(SCOPE, uri));

    verify(client, times(2)).suggestEnablingLanguages(any());
  }

  @Test
  void should_forget_a_scope_removed_while_its_languages_are_recorded() {
    createService(Set.of());
    var scope = new ConfigurationScope(SCOPE, null, true, SCOPE);
    // Open for the two checks before recording the languages, removed right after, then added again
    when(configurationRepository.getConfigurationScope(SCOPE)).thenReturn(scope, scope, null, scope);
    var uri = URI.create("file:///src/Foo.java");

    underTest.onFileOpened(new FileOpenedEvent(SCOPE, uri));
    verify(client, never()).suggestEnablingLanguages(any());
    underTest.onFileOpened(new FileOpenedEvent(SCOPE, uri));

    verify(client, times(1)).suggestEnablingLanguages(any());
  }

  @Test
  void should_not_scan_a_scope_removed_before_its_scan_runs() {
    createService(Set.of());
    when(configurationRepository.getConfigurationScope(SCOPE)).thenReturn(new ConfigurationScope(SCOPE, null, true, SCOPE), (ConfigurationScope) null);

    underTest.onConfigurationScopesAdded(added(SCOPE));

    verify(client, after(200).never()).suggestEnablingLanguages(any());
    verify(clientFileSystemService, never()).getFiles(anyString());
  }

  @Test
  void should_not_suggest_for_a_bound_scope() {
    createService(Set.of());
    when(configurationRepository.getEffectiveBinding(SCOPE)).thenReturn(Optional.of(new Binding("connection", "project")));

    underTest.onConfigurationScopesAdded(added(SCOPE));
    underTest.onFileOpened(new FileOpenedEvent(SCOPE, URI.create("file:///src/Foo.java")));

    verify(client, after(200).never()).suggestEnablingLanguages(any());
    verify(clientFileSystemService, never()).getFiles(anyString());
  }

  @Test
  void should_not_list_project_files_when_every_standalone_language_is_enabled() {
    createService(null);

    underTest.onConfigurationScopesAdded(added(SCOPE));
    underTest.onFileOpened(new FileOpenedEvent(SCOPE, URI.create("file:///src/Foo.java")));

    verify(client, after(200).never()).suggestEnablingLanguages(any());
    verify(clientFileSystemService, never()).getFiles(anyString());
    verify(clientFileSystemService, never()).getClientFile(any());
  }

  private void createService(@Nullable Set<Language> enabled) {
    var params = mock(InitializeParams.class);
    when(params.getSupportedLanguagesInStandaloneMode()).thenReturn(Set.of(Language.JAVA, Language.PYTHON, Language.DOCKER));
    when(params.getExtraSupportedLanguagesInConnectedMode()).thenReturn(Set.of(Language.C));
    when(params.getStandaloneEnabledLanguages()).thenReturn(enabled);
    when(configurationRepository.getEffectiveBinding(anyString())).thenReturn(Optional.empty());
    when(configurationRepository.getConfigurationScope(anyString()))
      .thenAnswer(invocation -> new ConfigurationScope(invocation.getArgument(0), null, true, invocation.getArgument(0)));
    underTest = new LanguageEnablementSuggestionService(new LanguageSupportRepository(params), configurationRepository, clientFileSystemService, client);
  }

  private SuggestEnablingLanguagesParams awaitSuggestion() {
    var captor = ArgumentCaptor.forClass(SuggestEnablingLanguagesParams.class);
    verify(client, timeout(5000)).suggestEnablingLanguages(captor.capture());
    return captor.getValue();
  }

  private static ConfigurationScopesAddedWithBindingEvent added(String... scopeIds) {
    var scopes = new HashSet<ConfigurationScopeWithBinding>();
    for (var scopeId : scopeIds) {
      scopes.add(new ConfigurationScopeWithBinding(new ConfigurationScope(scopeId, null, true, scopeId), BindingConfiguration.noBinding()));
    }
    return new ConfigurationScopesAddedWithBindingEvent(scopes);
  }

  private static ClientFile file(String scopeId, String relativePath) {
    return file(scopeId, relativePath, null);
  }

  private static ClientFile file(String scopeId, String relativePath, @Nullable SonarLanguage detectedLanguage) {
    return new ClientFile(URI.create("file:///" + relativePath), scopeId, Path.of(relativePath), false, null, null, detectedLanguage, false);
  }
}

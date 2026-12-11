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
package org.sonarsource.sonarlint.core;

import java.net.URI;
import java.nio.file.Paths;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.sonarsource.sonarlint.core.commons.log.SonarLintLogTester;
import org.sonarsource.sonarlint.core.commons.progress.SonarLintCancelMonitor;
import org.sonarsource.sonarlint.core.fs.ClientFile;
import org.sonarsource.sonarlint.core.fs.ClientFileSystemService;
import org.sonarsource.sonarlint.core.fs.FileSystemUpdatedEvent;
import org.sonarsource.sonarlint.core.repository.config.ConfigurationRepository;
import org.sonarsource.sonarlint.core.repository.connection.ConnectionConfigurationRepository;
import org.sonarsource.sonarlint.core.repository.connection.SonarCloudConnectionConfiguration;
import org.sonarsource.sonarlint.core.rpc.protocol.SonarLintRpcClient;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.config.binding.BindingSuggestionOrigin;
import org.sonarsource.sonarlint.core.rpc.protocol.common.SonarCloudRegion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ConnectionSuggestionProviderTests {

  @RegisterExtension
  private static final SonarLintLogTester logTester = new SonarLintLogTester();

  private static final String CONFIG_SCOPE_ID = "scope-1";
  private static final String PROJECT_KEY = "my-project";

  private ConfigurationRepository configRepository;
  private ConnectionConfigurationRepository connectionRepository;
  private SonarLintRpcClient client;
  private BindingClueProvider bindingClueProvider;
  private BindingSuggestionProvider bindingSuggestionProvider;
  private ClientFileSystemService clientFs;
  private ConnectionSuggestionProvider underTest;

  @BeforeEach
  void setUp() {
    configRepository = mock(ConfigurationRepository.class);
    connectionRepository = mock(ConnectionConfigurationRepository.class);
    client = mock(SonarLintRpcClient.class);
    bindingClueProvider = mock(BindingClueProvider.class);
    bindingSuggestionProvider = mock(BindingSuggestionProvider.class);
    clientFs = mock(ClientFileSystemService.class);
    when(configRepository.getEffectiveBinding(CONFIG_SCOPE_ID)).thenReturn(Optional.empty());
    underTest = new ConnectionSuggestionProvider(configRepository, connectionRepository, client, bindingClueProvider, bindingSuggestionProvider, clientFs);
  }

  @AfterEach
  void tearDown() {
    underTest.shutdown();
  }

  @Test
  void should_not_query_or_suggest_connection_and_should_delegate_to_binding_suggestions_when_sonarcloud_clue_has_no_organization() {
    var clueWithoutOrg = new BindingClueProvider.SonarCloudBindingClue(PROJECT_KEY, null, SonarCloudRegion.EU, BindingSuggestionOrigin.PROPERTIES_FILE);
    when(bindingClueProvider.collectBindingClues(eq(CONFIG_SCOPE_ID), any())).thenReturn(List.of(clueWithoutOrg));

    var suggestions = underTest.getConnectionSuggestions(CONFIG_SCOPE_ID, new SonarLintCancelMonitor());

    assertThat(suggestions).isEmpty();
    verify(connectionRepository, never()).findByOrganization(any());

    var clueFile = new ClientFile(URI.create("file:///project/.sonarcloud.properties"), CONFIG_SCOPE_ID, Paths.get(".sonarcloud.properties"), false, null, null, null, true);
    underTest.filesystemUpdated(new FileSystemUpdatedEvent(List.of(), List.of(clueFile), List.of()));

    verify(bindingSuggestionProvider, timeout(5000)).suggestBindingForGivenScopesAndAllConnections(Set.of(CONFIG_SCOPE_ID));
    verify(client, never()).suggestConnection(any());
    verify(connectionRepository, never()).findByOrganization(any());
  }

  @Test
  void should_suggest_sonarcloud_connection_when_organization_has_no_matching_connection() {
    var clue = new BindingClueProvider.SonarCloudBindingClue(PROJECT_KEY, "my-org", SonarCloudRegion.US, BindingSuggestionOrigin.SHARED_CONFIGURATION);
    when(bindingClueProvider.collectBindingClues(eq(CONFIG_SCOPE_ID), any())).thenReturn(List.of(clue));
    when(connectionRepository.findByOrganization("my-org")).thenReturn(List.of());

    var suggestions = underTest.getConnectionSuggestions(CONFIG_SCOPE_ID, new SonarLintCancelMonitor());

    assertThat(suggestions).hasSize(1);
    var suggestion = suggestions.getFirst();
    assertThat(suggestion.getConnectionSuggestion().isRight()).isTrue();
    assertThat(suggestion.getConnectionSuggestion().getRight().getOrganization()).isEqualTo("my-org");
    assertThat(suggestion.getConnectionSuggestion().getRight().getProjectKey()).isEqualTo(PROJECT_KEY);
    assertThat(suggestion.getConnectionSuggestion().getRight().getRegion()).isEqualTo(SonarCloudRegion.US);
    assertThat(suggestion.getOrigin()).isEqualTo(BindingSuggestionOrigin.SHARED_CONFIGURATION);
  }

  @Test
  void should_not_suggest_connection_when_matching_organization_connection_exists() {
    var clue = new BindingClueProvider.SonarCloudBindingClue(PROJECT_KEY, "my-org", SonarCloudRegion.EU, BindingSuggestionOrigin.SHARED_CONFIGURATION);
    when(bindingClueProvider.collectBindingClues(eq(CONFIG_SCOPE_ID), any())).thenReturn(List.of(clue));
    var existingConnection = new SonarCloudConnectionConfiguration(
      org.sonarsource.sonarlint.core.SonarCloudRegion.EU.getProductionUri(),
      org.sonarsource.sonarlint.core.SonarCloudRegion.EU.getApiProductionUri(),
      "sc-1", "my-org", org.sonarsource.sonarlint.core.SonarCloudRegion.EU, false);
    when(connectionRepository.findByOrganization("my-org")).thenReturn(List.of(existingConnection));

    var suggestions = underTest.getConnectionSuggestions(CONFIG_SCOPE_ID, new SonarLintCancelMonitor());

    assertThat(suggestions).isEmpty();
  }

}

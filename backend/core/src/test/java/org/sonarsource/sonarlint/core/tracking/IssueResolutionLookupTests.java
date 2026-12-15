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
package org.sonarsource.sonarlint.core.tracking;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.sonarsource.sonarlint.core.commons.Binding;
import org.sonarsource.sonarlint.core.event.MatchingSessionEndedEvent.IssueSummary;
import org.sonarsource.sonarlint.core.repository.config.ConfigurationRepository;
import org.sonarsource.sonarlint.core.serverconnection.SonarProjectStorage;
import org.sonarsource.sonarlint.core.serverconnection.issues.LocalOnlyIssuesRepository;
import org.sonarsource.sonarlint.core.serverconnection.storage.ProjectServerIssueStore;
import org.sonarsource.sonarlint.core.storage.StorageService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class IssueResolutionLookupTests {

  private static final String CONFIG_SCOPE_ID = "configScopeId";
  private static final Binding BINDING = new Binding("connectionId", "projectKey");

  private final ConfigurationRepository configurationRepository = mock(ConfigurationRepository.class);
  private final StorageService storageService = mock(StorageService.class);
  private final SonarProjectStorage projectStorage = mock(SonarProjectStorage.class);
  private final ProjectServerIssueStore serverIssueStore = mock(ProjectServerIssueStore.class);
  private final LocalOnlyIssuesRepository localOnlyIssuesRepository = mock(LocalOnlyIssuesRepository.class);
  private final IssueResolutionLookup underTest = new IssueResolutionLookup(
    configurationRepository, storageService, localOnlyIssuesRepository);

  @BeforeEach
  void setUp() {
    when(configurationRepository.getEffectiveBinding(CONFIG_SCOPE_ID)).thenReturn(Optional.empty());
    when(storageService.binding(BINDING)).thenReturn(projectStorage);
    when(projectStorage.findings()).thenReturn(serverIssueStore);
  }

  @Test
  void should_return_empty_without_querying_when_input_is_empty() {
    assertThat(underTest.filterOpenIssues(CONFIG_SCOPE_ID, List.of())).isEmpty();

    verifyNoInteractions(configurationRepository, storageService, localOnlyIssuesRepository);
  }

  @Test
  void should_return_all_issues_without_storage_lookup_in_standalone_mode() {
    var issue = new IssueSummary(UUID.randomUUID(), null, "java:S1234", true);

    var open = underTest.filterOpenIssues(CONFIG_SCOPE_ID, List.of(issue));

    assertThat(open).containsExactly(issue);
    verifyNoInteractions(storageService, localOnlyIssuesRepository);
  }

  @Test
  void should_keep_open_bound_server_issue_without_querying_local_only_repository() {
    when(configurationRepository.getEffectiveBinding(CONFIG_SCOPE_ID)).thenReturn(Optional.of(BINDING));
    when(serverIssueStore.findResolvedIssueKeys(Set.of("server-1"))).thenReturn(Set.of());
    var issue = new IssueSummary(UUID.randomUUID(), "server-1", "java:S1234", true);

    var open = underTest.filterOpenIssues(CONFIG_SCOPE_ID, List.of(issue));

    assertThat(open).containsExactly(issue);
    verifyNoInteractions(localOnlyIssuesRepository);
  }

  @Test
  void should_filter_out_resolved_bound_server_issue() {
    when(configurationRepository.getEffectiveBinding(CONFIG_SCOPE_ID)).thenReturn(Optional.of(BINDING));
    when(serverIssueStore.findResolvedIssueKeys(Set.of("server-1"))).thenReturn(Set.of("server-1"));
    var issue = new IssueSummary(UUID.randomUUID(), "server-1", "java:S1234", true);

    var open = underTest.filterOpenIssues(CONFIG_SCOPE_ID, List.of(issue));

    assertThat(open).isEmpty();
    verifyNoInteractions(localOnlyIssuesRepository);
  }

  @Test
  void should_keep_open_bound_local_only_issue_without_querying_server_findings() {
    when(configurationRepository.getEffectiveBinding(CONFIG_SCOPE_ID)).thenReturn(Optional.of(BINDING));
    var issueId = UUID.randomUUID();
    when(localOnlyIssuesRepository.findResolvedIssueIds(List.of(issueId))).thenReturn(Set.of());
    var issue = new IssueSummary(issueId, null, "java:S1234", true);

    var open = underTest.filterOpenIssues(CONFIG_SCOPE_ID, List.of(issue));

    assertThat(open).containsExactly(issue);
    verifyNoInteractions(storageService);
  }

  @Test
  void should_filter_out_resolved_bound_local_only_issue() {
    when(configurationRepository.getEffectiveBinding(CONFIG_SCOPE_ID)).thenReturn(Optional.of(BINDING));
    var issueId = UUID.randomUUID();
    when(localOnlyIssuesRepository.findResolvedIssueIds(List.of(issueId))).thenReturn(Set.of(issueId));
    var issue = new IssueSummary(issueId, null, "java:S1234", true);

    var open = underTest.filterOpenIssues(CONFIG_SCOPE_ID, List.of(issue));

    assertThat(open).isEmpty();
    verifyNoInteractions(storageService);
  }

  @Test
  void should_check_server_findings_rather_than_local_only_when_server_key_is_present() {
    when(configurationRepository.getEffectiveBinding(CONFIG_SCOPE_ID)).thenReturn(Optional.of(BINDING));
    var issueId = UUID.randomUUID();
    when(serverIssueStore.findResolvedIssueKeys(Set.of("server-1"))).thenReturn(Set.of());
    when(localOnlyIssuesRepository.findResolvedIssueIds(List.of(issueId))).thenReturn(Set.of(issueId));
    var issue = new IssueSummary(issueId, "server-1", "java:S1234", true);

    var open = underTest.filterOpenIssues(CONFIG_SCOPE_ID, List.of(issue));

    assertThat(open).containsExactly(issue);
    verifyNoInteractions(localOnlyIssuesRepository);
  }

  @Test
  void should_filter_mixed_server_and_local_only_issues_in_one_batch() {
    when(configurationRepository.getEffectiveBinding(CONFIG_SCOPE_ID)).thenReturn(Optional.of(BINDING));
    var openServer = new IssueSummary(UUID.randomUUID(), "server-open", "java:S100", true);
    var resolvedServer = new IssueSummary(UUID.randomUUID(), "server-resolved", "java:S200", true);
    var openLocal = new IssueSummary(UUID.randomUUID(), null, "java:S300", true);
    var resolvedLocal = new IssueSummary(UUID.randomUUID(), null, "java:S400", true);

    when(serverIssueStore.findResolvedIssueKeys(Set.of("server-open", "server-resolved"))).thenReturn(Set.of("server-resolved"));
    when(localOnlyIssuesRepository.findResolvedIssueIds(List.of(openLocal.id(), resolvedLocal.id()))).thenReturn(Set.of(resolvedLocal.id()));

    var open = underTest.filterOpenIssues(CONFIG_SCOPE_ID, List.of(openServer, resolvedServer, openLocal, resolvedLocal));

    assertThat(open).containsExactly(openServer, openLocal);
  }
}

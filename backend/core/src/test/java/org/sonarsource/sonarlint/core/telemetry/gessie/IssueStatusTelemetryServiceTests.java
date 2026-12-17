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
package org.sonarsource.sonarlint.core.telemetry.gessie;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.mockito.invocation.InvocationOnMock;
import org.sonarsource.sonarlint.core.commons.KnownFinding;
import org.sonarsource.sonarlint.core.commons.Transition;
import org.sonarsource.sonarlint.core.event.LocalOnlyIssueStatusChangedEvent;
import org.sonarsource.sonarlint.core.event.LocalOnlyIssuesReopenedEvent;
import org.sonarsource.sonarlint.core.event.MatchingSessionEndedEvent;
import org.sonarsource.sonarlint.core.event.MatchingSessionEndedEvent.IssueSummary;
import org.sonarsource.sonarlint.core.event.ServerIssueStatusChangedEvent;
import org.sonarsource.sonarlint.core.serverconnection.issues.KnownFindingsRepository;
import org.sonarsource.sonarlint.core.telemetry.gessie.IssueStatusChange.Resolution;
import org.sonarsource.sonarlint.core.tracking.IssueResolutionLookup;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class IssueStatusTelemetryServiceTests {

  private static final String CONFIG_SCOPE_ID = "configScopeId";

  private final GessieService gessieService = mock(GessieService.class);
  private final KnownFindingsRepository knownFindingsRepository = mock(KnownFindingsRepository.class);
  private final IssueResolutionLookup issueResolutionLookup = mock(IssueResolutionLookup.class);
  private final IssueStatusTelemetryService underTest = new IssueStatusTelemetryService(
    gessieService, knownFindingsRepository, issueResolutionLookup);

  @BeforeEach
  void setUp() {
    when(gessieService.isEnabled()).thenReturn(true);
    doAnswer(IssueStatusTelemetryServiceTests::runOnDelivered).when(gessieService).issueStatusChanged(anyList(), any());
    when(issueResolutionLookup.filterOpenIssues(anyString(), anyList())).thenAnswer(IssueStatusTelemetryServiceTests::returnAllIssues);
  }

  @Test
  void should_send_raised_and_mark_sent_for_unannounced_appeared_issue() {
    var issueId = UUID.randomUUID();
    var issue = new IssueSummary(issueId, null, "java:S1234", false);

    underTest.onMatchingSessionEnded(sessionEnded(List.of(issue)));

    verify(gessieService).issueStatusChanged(eq(List.of(new IssueStatusChange(issueId, null, "java:S1234", Resolution.RAISED))), any());
    verify(knownFindingsRepository).markRaisedEventSent(List.of(issueId));
  }

  @Test
  void should_include_server_key_when_present() {
    var issueId = UUID.randomUUID();
    var issue = new IssueSummary(issueId, "server-key-1", "java:S1234", false);

    underTest.onMatchingSessionEnded(sessionEnded(List.of(issue)));

    verify(gessieService).issueStatusChanged(eq(List.of(new IssueStatusChange(issueId, "server-key-1", "java:S1234", Resolution.RAISED))), any());
    verify(knownFindingsRepository).markRaisedEventSent(List.of(issueId));
  }

  @Test
  void should_send_reintroduced_without_marking_for_previously_announced_issue() {
    var issueId = UUID.randomUUID();
    var issue = new IssueSummary(issueId, "server-key-2", "java:S1234", true);

    underTest.onMatchingSessionEnded(sessionEnded(List.of(issue)));

    verify(gessieService).issueStatusChanged(eq(List.of(new IssueStatusChange(issueId, "server-key-2", "java:S1234", Resolution.REINTRODUCED))), any());
    verifyNoInteractions(knownFindingsRepository);
  }

  @Test
  void should_batch_all_appeared_issues_in_one_call_and_mark_only_raised_ids() {
    var newLocalId = UUID.randomUUID();
    var newServerId = UUID.randomUUID();
    var reintroducedId = UUID.randomUUID();
    var preRolloutFixedId = UUID.randomUUID();
    var issues = List.of(
      new IssueSummary(newLocalId, null, "java:S100", false),
      new IssueSummary(newServerId, "server-1", "java:S200", false),
      new IssueSummary(reintroducedId, null, "java:S300", true),
      new IssueSummary(preRolloutFixedId, "server-2", "java:S400", false));

    underTest.onMatchingSessionEnded(sessionEnded(issues));

    verify(gessieService).issueStatusChanged(eq(List.of(
      new IssueStatusChange(newLocalId, null, "java:S100", Resolution.RAISED),
      new IssueStatusChange(newServerId, "server-1", "java:S200", Resolution.RAISED),
      new IssueStatusChange(reintroducedId, null, "java:S300", Resolution.REINTRODUCED),
      new IssueStatusChange(preRolloutFixedId, "server-2", "java:S400", Resolution.RAISED))), any());
    verify(knownFindingsRepository).markRaisedEventSent(List.of(newLocalId, newServerId, preRolloutFixedId));
  }

  @Test
  void should_do_nothing_when_no_issues_appeared() {
    underTest.onMatchingSessionEnded(sessionEnded(List.of()));

    verify(gessieService, never()).issueStatusChanged(anyList(), any());
    verifyNoInteractions(knownFindingsRepository, issueResolutionLookup);
  }

  @Test
  void should_do_nothing_when_gessie_is_disabled() {
    when(gessieService.isEnabled()).thenReturn(false);
    var appeared = new IssueSummary(UUID.randomUUID(), null, "java:S1234", false);
    var fixed = new IssueSummary(UUID.randomUUID(), "server-1", "java:S5678", true);

    underTest.onMatchingSessionEnded(sessionEnded(List.of(appeared), List.of(fixed)));

    verify(gessieService, never()).issueStatusChanged(anyList(), any());
    verifyNoInteractions(knownFindingsRepository, issueResolutionLookup);
  }

  @Test
  void should_not_mark_raised_event_sent_when_gessie_delivery_fails() {
    doNothing().when(gessieService).issueStatusChanged(anyList(), any());
    var issueId = UUID.randomUUID();
    var issue = new IssueSummary(issueId, null, "java:S1234", false);

    underTest.onMatchingSessionEnded(sessionEnded(List.of(issue)));

    verify(gessieService).issueStatusChanged(eq(List.of(new IssueStatusChange(issueId, null, "java:S1234", Resolution.RAISED))), any());
    verifyNoInteractions(knownFindingsRepository);
  }

  @Test
  void should_mark_raised_event_sent_only_after_delivery_succeeds() {
    doNothing().when(gessieService).issueStatusChanged(anyList(), any());
    var issueId = UUID.randomUUID();
    var issue = new IssueSummary(issueId, null, "java:S1234", false);

    underTest.onMatchingSessionEnded(sessionEnded(List.of(issue)));

    var onDelivered = ArgumentCaptor.forClass(Runnable.class);
    verify(gessieService).issueStatusChanged(eq(List.of(new IssueStatusChange(issueId, null, "java:S1234", Resolution.RAISED))), onDelivered.capture());
    verifyNoInteractions(knownFindingsRepository);

    onDelivered.getValue().run();

    verify(knownFindingsRepository).markRaisedEventSent(List.of(issueId));
  }

  @Test
  void should_isolate_failure_when_marking_raised_event_sent_throws() {
    var issueId = UUID.randomUUID();
    var issue = new IssueSummary(issueId, null, "java:S1234", false);
    var event = sessionEnded(List.of(issue));
    doThrow(new IllegalStateException("db closed")).when(knownFindingsRepository).markRaisedEventSent(List.of(issueId));

    assertThatCode(() -> underTest.onMatchingSessionEnded(event)).doesNotThrowAnyException();

    verify(gessieService).issueStatusChanged(eq(List.of(new IssueStatusChange(issueId, null, "java:S1234", Resolution.RAISED))), any());
    verify(knownFindingsRepository).markRaisedEventSent(List.of(issueId));
  }

  @Test
  void should_skip_unannounced_fixed_issues_without_resolution_lookup() {
    var preRolloutFixed = new IssueSummary(UUID.randomUUID(), "server-1", "java:S1234", false);

    underTest.onMatchingSessionEnded(sessionEnded(List.of(), List.of(preRolloutFixed)));

    verify(gessieService, never()).issueStatusChanged(anyList(), any());
    verifyNoInteractions(knownFindingsRepository, issueResolutionLookup);
  }

  @Test
  void should_send_fixed_for_open_announced_issues_and_suppress_resolved_ones() {
    var openServer = new IssueSummary(UUID.randomUUID(), "server-open", "java:S100", true);
    var resolvedServer = new IssueSummary(UUID.randomUUID(), "server-resolved", "java:S200", true);
    var openLocal = new IssueSummary(UUID.randomUUID(), null, "java:S300", true);
    when(issueResolutionLookup.filterOpenIssues(CONFIG_SCOPE_ID, List.of(openServer, resolvedServer, openLocal)))
      .thenReturn(List.of(openServer, openLocal));

    underTest.onMatchingSessionEnded(sessionEnded(List.of(), List.of(openServer, resolvedServer, openLocal)));

    verify(gessieService).issueStatusChanged(eq(List.of(
      new IssueStatusChange(openServer.id(), "server-open", "java:S100", Resolution.FIXED),
      new IssueStatusChange(openLocal.id(), null, "java:S300", Resolution.FIXED))), any());
    verifyNoInteractions(knownFindingsRepository);
  }

  @Test
  void should_do_nothing_when_all_announced_fixed_issues_are_already_resolved() {
    var resolved = new IssueSummary(UUID.randomUUID(), "server-1", "java:S1234", true);
    when(issueResolutionLookup.filterOpenIssues(CONFIG_SCOPE_ID, List.of(resolved))).thenReturn(List.of());

    underTest.onMatchingSessionEnded(sessionEnded(List.of(), List.of(resolved)));

    verify(gessieService, never()).issueStatusChanged(anyList(), any());
    verifyNoInteractions(knownFindingsRepository);
  }

  @Test
  void should_batch_raised_reintroduced_and_fixed_in_one_call_and_mark_only_raised() {
    var raised = new IssueSummary(UUID.randomUUID(), null, "java:S100", false);
    var reintroduced = new IssueSummary(UUID.randomUUID(), "server-reintro", "java:S200", true);
    var fixedOpenServer = new IssueSummary(UUID.randomUUID(), "server-open", "java:S300", true);
    var fixedResolvedServer = new IssueSummary(UUID.randomUUID(), "server-resolved", "java:S400", true);
    var fixedOpenLocal = new IssueSummary(UUID.randomUUID(), null, "java:S500", true);
    var fixedPreRollout = new IssueSummary(UUID.randomUUID(), "server-pre", "java:S600", false);

    when(issueResolutionLookup.filterOpenIssues(CONFIG_SCOPE_ID, List.of(fixedOpenServer, fixedResolvedServer, fixedOpenLocal)))
      .thenReturn(List.of(fixedOpenServer, fixedOpenLocal));

    underTest.onMatchingSessionEnded(sessionEnded(
      List.of(raised, reintroduced),
      List.of(fixedOpenServer, fixedResolvedServer, fixedOpenLocal, fixedPreRollout)));

    verify(gessieService).issueStatusChanged(eq(List.of(
      new IssueStatusChange(raised.id(), null, "java:S100", Resolution.RAISED),
      new IssueStatusChange(reintroduced.id(), "server-reintro", "java:S200", Resolution.REINTRODUCED),
      new IssueStatusChange(fixedOpenServer.id(), "server-open", "java:S300", Resolution.FIXED),
      new IssueStatusChange(fixedOpenLocal.id(), null, "java:S500", Resolution.FIXED))), any());
    verify(knownFindingsRepository).markRaisedEventSent(List.of(raised.id()));
  }

  @Test
  void should_isolate_failure_when_resolution_lookup_throws_and_still_send_appeared_issues() {
    var raised = new IssueSummary(UUID.randomUUID(), null, "java:S100", false);
    var fixed = new IssueSummary(UUID.randomUUID(), "server-1", "java:S200", true);
    when(issueResolutionLookup.filterOpenIssues(CONFIG_SCOPE_ID, List.of(fixed)))
      .thenThrow(new IllegalStateException("db closed"));
    var event = sessionEnded(List.of(raised), List.of(fixed));

    assertThatCode(() -> underTest.onMatchingSessionEnded(event)).doesNotThrowAnyException();

    verify(gessieService).issueStatusChanged(eq(List.of(new IssueStatusChange(raised.id(), null, "java:S100", Resolution.RAISED))), any());
    verify(knownFindingsRepository).markRaisedEventSent(List.of(raised.id()));
  }

  @Test
  void should_isolate_failure_when_resolution_lookup_throws_with_only_fixed_issues() {
    var fixed = new IssueSummary(UUID.randomUUID(), null, "java:S200", true);
    when(issueResolutionLookup.filterOpenIssues(CONFIG_SCOPE_ID, List.of(fixed)))
      .thenThrow(new IllegalStateException("db closed"));
    var event = sessionEnded(List.of(), List.of(fixed));

    assertThatCode(() -> underTest.onMatchingSessionEnded(event)).doesNotThrowAnyException();

    verify(gessieService, never()).issueStatusChanged(anyList(), any());
    verifyNoInteractions(knownFindingsRepository);
  }

  @Test
  void should_send_reintroduced_without_marking_for_reopened_announced_server_issue() {
    var issueId = UUID.randomUUID();
    var knownFinding = knownFinding(issueId, "server-key-1", "java:S1234", true);
    when(knownFindingsRepository.findActiveIssueByServerKey(CONFIG_SCOPE_ID, "server-key-1")).thenReturn(Optional.of(knownFinding));

    underTest.onServerIssueStatusChanged(serverIssueStatusChanged("server-key-1", Transition.REOPEN));

    verify(gessieService).issueStatusChanged(eq(List.of(new IssueStatusChange(issueId, "server-key-1", "java:S1234", Resolution.REINTRODUCED))), any());
    verify(knownFindingsRepository, never()).markRaisedEventSent(any());
  }

  @Test
  void should_send_raised_and_mark_sent_for_reopened_unannounced_server_issue() {
    var issueId = UUID.randomUUID();
    var knownFinding = knownFinding(issueId, "server-key-1", "java:S1234", false);
    when(knownFindingsRepository.findActiveIssueByServerKey(CONFIG_SCOPE_ID, "server-key-1")).thenReturn(Optional.of(knownFinding));

    underTest.onServerIssueStatusChanged(serverIssueStatusChanged("server-key-1", Transition.REOPEN));

    verify(gessieService).issueStatusChanged(eq(List.of(new IssueStatusChange(issueId, "server-key-1", "java:S1234", Resolution.RAISED))), any());
    verify(knownFindingsRepository).markRaisedEventSent(List.of(issueId));
  }

  @Test
  void should_mark_raised_event_sent_only_after_delivery_succeeds_for_reopened_server_issue() {
    doNothing().when(gessieService).issueStatusChanged(anyList(), any());
    var issueId = UUID.randomUUID();
    var knownFinding = knownFinding(issueId, "server-key-1", "java:S1234", false);
    when(knownFindingsRepository.findActiveIssueByServerKey(CONFIG_SCOPE_ID, "server-key-1")).thenReturn(Optional.of(knownFinding));

    underTest.onServerIssueStatusChanged(serverIssueStatusChanged("server-key-1", Transition.REOPEN));

    var onDelivered = ArgumentCaptor.forClass(Runnable.class);
    verify(gessieService).issueStatusChanged(eq(List.of(new IssueStatusChange(issueId, "server-key-1", "java:S1234", Resolution.RAISED))), onDelivered.capture());
    verify(knownFindingsRepository, never()).markRaisedEventSent(any());

    onDelivered.getValue().run();

    verify(knownFindingsRepository).markRaisedEventSent(List.of(issueId));
  }

  @Test
  void should_do_nothing_when_reopened_server_issue_has_no_active_known_finding() {
    when(knownFindingsRepository.findActiveIssueByServerKey(CONFIG_SCOPE_ID, "server-key-1")).thenReturn(Optional.empty());

    underTest.onServerIssueStatusChanged(serverIssueStatusChanged("server-key-1", Transition.REOPEN));

    verify(gessieService, never()).issueStatusChanged(anyList(), any());
    verify(knownFindingsRepository, never()).markRaisedEventSent(any());
  }

  @ParameterizedTest
  @EnumSource(value = Transition.class, names = {"ACCEPT", "WONT_FIX"})
  void should_send_accepted_without_marking_for_resolved_announced_server_issue(Transition transition) {
    var issueId = UUID.randomUUID();
    var knownFinding = knownFinding(issueId, "server-key-1", "java:S1234", true);
    when(knownFindingsRepository.findActiveIssueByServerKey(CONFIG_SCOPE_ID, "server-key-1")).thenReturn(Optional.of(knownFinding));

    underTest.onServerIssueStatusChanged(serverIssueStatusChanged("server-key-1", transition));

    verify(gessieService).issueStatusChanged(eq(List.of(new IssueStatusChange(issueId, "server-key-1", "java:S1234", Resolution.ACCEPTED))), any());
    verify(knownFindingsRepository, never()).markRaisedEventSent(any());
  }

  @Test
  void should_send_false_positive_without_marking_for_resolved_announced_server_issue() {
    var issueId = UUID.randomUUID();
    var knownFinding = knownFinding(issueId, "server-key-1", "java:S1234", true);
    when(knownFindingsRepository.findActiveIssueByServerKey(CONFIG_SCOPE_ID, "server-key-1")).thenReturn(Optional.of(knownFinding));

    underTest.onServerIssueStatusChanged(serverIssueStatusChanged("server-key-1", Transition.FALSE_POSITIVE));

    verify(gessieService).issueStatusChanged(eq(List.of(new IssueStatusChange(issueId, "server-key-1", "java:S1234", Resolution.FALSE_POSITIVE))), any());
    verify(knownFindingsRepository, never()).markRaisedEventSent(any());
  }

  @ParameterizedTest
  @EnumSource(value = Transition.class, mode = EnumSource.Mode.EXCLUDE, names = "REOPEN")
  void should_do_nothing_when_resolved_server_issue_was_not_announced(Transition transition) {
    var issueId = UUID.randomUUID();
    var knownFinding = knownFinding(issueId, "server-key-1", "java:S1234", false);
    when(knownFindingsRepository.findActiveIssueByServerKey(CONFIG_SCOPE_ID, "server-key-1")).thenReturn(Optional.of(knownFinding));

    underTest.onServerIssueStatusChanged(serverIssueStatusChanged("server-key-1", transition));

    verify(gessieService, never()).issueStatusChanged(anyList(), any());
    verify(knownFindingsRepository, never()).markRaisedEventSent(any());
  }

  @Test
  void should_do_nothing_when_resolved_server_issue_has_no_active_known_finding() {
    when(knownFindingsRepository.findActiveIssueByServerKey(CONFIG_SCOPE_ID, "server-key-1")).thenReturn(Optional.empty());

    underTest.onServerIssueStatusChanged(serverIssueStatusChanged("server-key-1", Transition.ACCEPT));

    verify(gessieService, never()).issueStatusChanged(anyList(), any());
    verify(knownFindingsRepository, never()).markRaisedEventSent(any());
  }

  @ParameterizedTest
  @EnumSource(value = Transition.class, names = {"ACCEPT", "WONT_FIX"})
  void should_send_accepted_without_marking_for_resolved_announced_local_only_issue(Transition transition) {
    var issueId = UUID.randomUUID();
    var knownFinding = knownFinding(issueId, null, "java:S1234", true);
    when(knownFindingsRepository.findActiveLocalOnlyIssuesByIds(CONFIG_SCOPE_ID, List.of(issueId))).thenReturn(List.of(knownFinding));

    underTest.onLocalOnlyIssueStatusChanged(localOnlyIssueStatusChanged(issueId, transition));

    verify(gessieService).issueStatusChanged(eq(List.of(new IssueStatusChange(issueId, null, "java:S1234", Resolution.ACCEPTED))), any());
    verify(knownFindingsRepository, never()).markRaisedEventSent(any());
  }

  @Test
  void should_send_false_positive_without_marking_for_resolved_announced_local_only_issue() {
    var issueId = UUID.randomUUID();
    var knownFinding = knownFinding(issueId, null, "java:S1234", true);
    when(knownFindingsRepository.findActiveLocalOnlyIssuesByIds(CONFIG_SCOPE_ID, List.of(issueId))).thenReturn(List.of(knownFinding));

    underTest.onLocalOnlyIssueStatusChanged(localOnlyIssueStatusChanged(issueId, Transition.FALSE_POSITIVE));

    verify(gessieService).issueStatusChanged(eq(List.of(new IssueStatusChange(issueId, null, "java:S1234", Resolution.FALSE_POSITIVE))), any());
    verify(knownFindingsRepository, never()).markRaisedEventSent(any());
  }

  @ParameterizedTest
  @EnumSource(value = Transition.class, mode = EnumSource.Mode.EXCLUDE, names = "REOPEN")
  void should_do_nothing_when_resolved_local_only_issue_was_not_announced(Transition transition) {
    var issueId = UUID.randomUUID();
    var knownFinding = knownFinding(issueId, null, "java:S1234", false);
    when(knownFindingsRepository.findActiveLocalOnlyIssuesByIds(CONFIG_SCOPE_ID, List.of(issueId))).thenReturn(List.of(knownFinding));

    underTest.onLocalOnlyIssueStatusChanged(localOnlyIssueStatusChanged(issueId, transition));

    verify(gessieService, never()).issueStatusChanged(anyList(), any());
    verify(knownFindingsRepository, never()).markRaisedEventSent(any());
  }

  @Test
  void should_do_nothing_when_resolved_local_only_issue_has_no_active_known_finding() {
    var issueId = UUID.randomUUID();
    when(knownFindingsRepository.findActiveLocalOnlyIssuesByIds(CONFIG_SCOPE_ID, List.of(issueId))).thenReturn(List.of());

    underTest.onLocalOnlyIssueStatusChanged(localOnlyIssueStatusChanged(issueId, Transition.ACCEPT));

    verify(gessieService, never()).issueStatusChanged(anyList(), any());
    verify(knownFindingsRepository, never()).markRaisedEventSent(any());
  }

  @Test
  void should_do_nothing_for_local_only_issue_when_gessie_is_disabled() {
    when(gessieService.isEnabled()).thenReturn(false);

    underTest.onLocalOnlyIssueStatusChanged(localOnlyIssueStatusChanged(UUID.randomUUID(), Transition.ACCEPT));

    verify(gessieService, never()).issueStatusChanged(anyList(), any());
    verifyNoInteractions(knownFindingsRepository);
  }

  @Test
  void should_isolate_failure_when_looking_up_known_findings_for_local_only_issue_throws() {
    var issueId = UUID.randomUUID();
    when(knownFindingsRepository.findActiveLocalOnlyIssuesByIds(CONFIG_SCOPE_ID, List.of(issueId)))
      .thenThrow(new IllegalStateException("db closed"));
    var event = localOnlyIssueStatusChanged(issueId, Transition.ACCEPT);

    assertThatCode(() -> underTest.onLocalOnlyIssueStatusChanged(event)).doesNotThrowAnyException();

    verify(gessieService, never()).issueStatusChanged(anyList(), any());
  }

  @Test
  void should_do_nothing_for_reopened_server_issue_when_gessie_is_disabled() {
    when(gessieService.isEnabled()).thenReturn(false);

    underTest.onServerIssueStatusChanged(serverIssueStatusChanged("server-key-1", Transition.REOPEN));

    verify(gessieService, never()).issueStatusChanged(anyList(), any());
    verifyNoInteractions(knownFindingsRepository);
  }

  @Test
  void should_isolate_failure_when_looking_up_known_finding_for_reopened_server_issue_throws() {
    when(knownFindingsRepository.findActiveIssueByServerKey(CONFIG_SCOPE_ID, "server-key-1"))
      .thenThrow(new IllegalStateException("db closed"));
    var event = serverIssueStatusChanged("server-key-1", Transition.REOPEN);

    assertThatCode(() -> underTest.onServerIssueStatusChanged(event)).doesNotThrowAnyException();

    verify(gessieService, never()).issueStatusChanged(anyList(), any());
  }

  @Test
  void should_isolate_failure_when_marking_raised_event_sent_for_reopened_server_issue_throws() {
    var issueId = UUID.randomUUID();
    var knownFinding = knownFinding(issueId, "server-key-1", "java:S1234", false);
    when(knownFindingsRepository.findActiveIssueByServerKey(CONFIG_SCOPE_ID, "server-key-1")).thenReturn(Optional.of(knownFinding));
    doThrow(new IllegalStateException("db closed")).when(knownFindingsRepository).markRaisedEventSent(List.of(issueId));
    var event = serverIssueStatusChanged("server-key-1", Transition.REOPEN);

    assertThatCode(() -> underTest.onServerIssueStatusChanged(event)).doesNotThrowAnyException();

    verify(gessieService).issueStatusChanged(eq(List.of(new IssueStatusChange(issueId, "server-key-1", "java:S1234", Resolution.RAISED))), any());
    verify(knownFindingsRepository).markRaisedEventSent(List.of(issueId));
  }

  @Test
  void should_send_reintroduced_without_marking_for_reopened_announced_local_only_issue() {
    var issueId = UUID.randomUUID();
    var knownFinding = knownFinding(issueId, null, "java:S1234", true);
    when(knownFindingsRepository.findActiveLocalOnlyIssuesByIds(CONFIG_SCOPE_ID, List.of(issueId))).thenReturn(List.of(knownFinding));

    underTest.onLocalOnlyIssuesReopened(localOnlyIssuesReopened(issueId));

    verify(gessieService).issueStatusChanged(eq(List.of(new IssueStatusChange(issueId, null, "java:S1234", Resolution.REINTRODUCED))), any());
    verify(knownFindingsRepository, never()).markRaisedEventSent(any());
  }

  @Test
  void should_send_raised_and_mark_sent_for_reopened_unannounced_local_only_issue() {
    var issueId = UUID.randomUUID();
    var knownFinding = knownFinding(issueId, null, "java:S1234", false);
    when(knownFindingsRepository.findActiveLocalOnlyIssuesByIds(CONFIG_SCOPE_ID, List.of(issueId))).thenReturn(List.of(knownFinding));

    underTest.onLocalOnlyIssuesReopened(localOnlyIssuesReopened(issueId));

    verify(gessieService).issueStatusChanged(eq(List.of(new IssueStatusChange(issueId, null, "java:S1234", Resolution.RAISED))), any());
    verify(knownFindingsRepository).markRaisedEventSent(List.of(issueId));
  }

  @Test
  void should_batch_reopened_local_only_issues_and_mark_only_raised_ids() {
    var announcedId = UUID.randomUUID();
    var unannouncedId = UUID.randomUUID();
    var missingId = UUID.randomUUID();
    var announcedFinding = knownFinding(announcedId, null, "java:S100", true);
    var unannouncedFinding = knownFinding(unannouncedId, null, "java:S200", false);
    when(knownFindingsRepository.findActiveLocalOnlyIssuesByIds(CONFIG_SCOPE_ID, List.of(announcedId, unannouncedId, missingId)))
      .thenReturn(List.of(announcedFinding, unannouncedFinding));

    underTest.onLocalOnlyIssuesReopened(localOnlyIssuesReopened(announcedId, unannouncedId, missingId));

    verify(gessieService).issueStatusChanged(eq(List.of(
      new IssueStatusChange(announcedId, null, "java:S100", Resolution.REINTRODUCED),
      new IssueStatusChange(unannouncedId, null, "java:S200", Resolution.RAISED))), any());
    verify(knownFindingsRepository).markRaisedEventSent(List.of(unannouncedId));
  }

  @Test
  void should_do_nothing_when_reopened_local_only_issue_ids_are_empty() {
    underTest.onLocalOnlyIssuesReopened(localOnlyIssuesReopened());

    verify(gessieService, never()).issueStatusChanged(anyList(), any());
    verifyNoInteractions(knownFindingsRepository);
  }

  private static ServerIssueStatusChangedEvent serverIssueStatusChanged(String serverKey, Transition transition) {
    return new ServerIssueStatusChangedEvent(CONFIG_SCOPE_ID, serverKey, "java:S1234", transition);
  }

  private static LocalOnlyIssueStatusChangedEvent localOnlyIssueStatusChanged(UUID issueId, Transition transition) {
    return new LocalOnlyIssueStatusChangedEvent(CONFIG_SCOPE_ID, issueId, "java:S1234", transition);
  }

  private static LocalOnlyIssuesReopenedEvent localOnlyIssuesReopened(UUID... issueIds) {
    return new LocalOnlyIssuesReopenedEvent(CONFIG_SCOPE_ID, List.of(issueIds));
  }

  private static KnownFinding knownFinding(UUID id, String serverKey, String ruleKey, boolean raisedEventSent) {
    return KnownFinding.fromStorage(id, serverKey, null, null, ruleKey, "message", Instant.EPOCH, null, null, raisedEventSent);
  }

  private static Void runOnDelivered(InvocationOnMock invocation) {
    invocation.<Runnable>getArgument(1).run();
    return null;
  }

  private static List<IssueSummary> returnAllIssues(InvocationOnMock invocation) {
    return invocation.getArgument(1);
  }

  private static MatchingSessionEndedEvent sessionEnded(List<IssueSummary> appearedIssues) {
    return sessionEnded(appearedIssues, List.of());
  }

  private static MatchingSessionEndedEvent sessionEnded(List<IssueSummary> appearedIssues, List<IssueSummary> fixedIssues) {
    return new MatchingSessionEndedEvent(CONFIG_SCOPE_ID, appearedIssues.size(), fixedIssues.size(), appearedIssues, fixedIssues);
  }
}

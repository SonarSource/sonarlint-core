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

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;
import org.sonarsource.sonarlint.core.commons.KnownFinding;
import org.sonarsource.sonarlint.core.commons.Transition;
import org.sonarsource.sonarlint.core.commons.log.SonarLintLogger;
import org.sonarsource.sonarlint.core.event.LocalOnlyIssueStatusChangedEvent;
import org.sonarsource.sonarlint.core.event.LocalOnlyIssuesReopenedEvent;
import org.sonarsource.sonarlint.core.event.MatchingSessionEndedEvent;
import org.sonarsource.sonarlint.core.event.MatchingSessionEndedEvent.IssueSummary;
import org.sonarsource.sonarlint.core.event.ServerIssueStatusChangedEvent;
import org.sonarsource.sonarlint.core.serverconnection.issues.KnownFindingsRepository;
import org.sonarsource.sonarlint.core.telemetry.gessie.IssueStatusChange.Resolution;
import org.sonarsource.sonarlint.core.tracking.IssueMapper;
import org.sonarsource.sonarlint.core.tracking.IssueResolutionLookup;
import org.springframework.context.event.EventListener;

public class IssueStatusTelemetryService {

  private static final SonarLintLogger LOG = SonarLintLogger.get();

  private final GessieService gessieService;
  private final KnownFindingsRepository knownFindingsRepository;
  private final IssueResolutionLookup issueResolutionLookup;

  public IssueStatusTelemetryService(
    GessieService gessieService,
    KnownFindingsRepository knownFindingsRepository,
    IssueResolutionLookup issueResolutionLookup) {
    this.gessieService = gessieService;
    this.knownFindingsRepository = knownFindingsRepository;
    this.issueResolutionLookup = issueResolutionLookup;
  }

  @EventListener
  public void onMatchingSessionEnded(MatchingSessionEndedEvent event) {
    if (!gessieService.isEnabled()) {
      return;
    }
    var appearedIssues = event.appearedIssues();
    var announcedFixedIssues = event.fixedIssues().stream()
      .filter(IssueSummary::raisedEventSent)
      .toList();
    if (appearedIssues.isEmpty() && announcedFixedIssues.isEmpty()) {
      return;
    }
    var appearedChanges = appearedIssues.stream()
      .map(IssueStatusTelemetryService::toAppearedStatusChange);
    var fixedChanges = fixedStatusChangesSafely(event.configurationScopeId(), announcedFixedIssues).stream();
    sendStatusChanges(Stream.concat(appearedChanges, fixedChanges).toList());
  }

  @EventListener
  public void onServerIssueStatusChanged(ServerIssueStatusChangedEvent event) {
    if (!gessieService.isEnabled()) {
      return;
    }
    var findings = findActiveIssueByServerKeySafely(event.configurationScopeId(), event.serverKey())
      .map(List::of)
      .orElseGet(List::of);
    sendTransition(findings, event.transition());
  }

  @EventListener
  public void onLocalOnlyIssueStatusChanged(LocalOnlyIssueStatusChangedEvent event) {
    sendLocalOnlyTransition(event.configurationScopeId(), List.of(event.issueId()), event.transition());
  }

  @EventListener
  public void onLocalOnlyIssuesReopened(LocalOnlyIssuesReopenedEvent event) {
    sendLocalOnlyTransition(event.configurationScopeId(), event.issueIds(), Transition.REOPEN);
  }

  private void sendLocalOnlyTransition(String configurationScopeId, Collection<UUID> issueIds, Transition transition) {
    if (!gessieService.isEnabled() || issueIds.isEmpty()) {
      return;
    }
    var findings = findActiveLocalOnlyIssuesByIdsSafely(configurationScopeId, issueIds);
    sendTransition(findings, transition);
  }

  private void sendTransition(List<KnownFinding> findings, Transition transition) {
    var changes = findings.stream()
      .map(IssueMapper::toIssueSummary)
      .map(issue -> toTransitionStatusChange(issue, transition))
      .flatMap(Optional::stream)
      .toList();
    sendStatusChanges(changes);
  }

  private void sendStatusChanges(List<IssueStatusChange> changes) {
    if (changes.isEmpty()) {
      return;
    }
    var raisedIds = changes.stream()
      .filter(IssueStatusTelemetryService::isRaised)
      .map(IssueStatusChange::issueKeyFromIde)
      .toList();
    gessieService.issueStatusChanged(changes, () -> markRaisedEventSentSafely(raisedIds));
  }

  private Optional<KnownFinding> findActiveIssueByServerKeySafely(String configurationScopeId, String serverKey) {
    try {
      return knownFindingsRepository.findActiveIssueByServerKey(configurationScopeId, serverKey);
    } catch (RuntimeException e) {
      LOG.debugSafely("Failed to find known finding for server issue status change");
      return Optional.empty();
    }
  }

  private List<KnownFinding> findActiveLocalOnlyIssuesByIdsSafely(String configurationScopeId, Collection<UUID> ids) {
    try {
      return knownFindingsRepository.findActiveLocalOnlyIssuesByIds(configurationScopeId, ids);
    } catch (RuntimeException e) {
      LOG.debugSafely("Failed to find known findings for local-only issue status change");
      return List.of();
    }
  }

  private List<IssueStatusChange> fixedStatusChangesSafely(String configurationScopeId, List<IssueSummary> announcedFixedIssues) {
    if (announcedFixedIssues.isEmpty()) {
      return List.of();
    }
    try {
      return issueResolutionLookup.filterOpenIssues(configurationScopeId, announcedFixedIssues).stream()
        .map(issue -> toStatusChange(issue, Resolution.FIXED))
        .toList();
    } catch (RuntimeException e) {
      LOG.debugSafely("Failed to check resolution status for fixed issues");
      return List.of();
    }
  }

  private void markRaisedEventSentSafely(List<UUID> raisedIds) {
    if (raisedIds.isEmpty()) {
      return;
    }
    try {
      knownFindingsRepository.markRaisedEventSent(raisedIds);
    } catch (RuntimeException e) {
      LOG.debugSafely("Failed to mark raised issue events as sent");
    }
  }

  private static Optional<IssueStatusChange> toTransitionStatusChange(IssueSummary issue, Transition transition) {
    return switch (transition) {
      case REOPEN -> Optional.of(toAppearedStatusChange(issue));
      case ACCEPT, WONT_FIX -> toResolutionStatusChange(issue, Resolution.ACCEPTED);
      case FALSE_POSITIVE -> toResolutionStatusChange(issue, Resolution.FALSE_POSITIVE);
    };
  }

  private static Optional<IssueStatusChange> toResolutionStatusChange(IssueSummary issue, Resolution resolution) {
    return issue.raisedEventSent()
      ? Optional.of(toStatusChange(issue, resolution))
      : Optional.empty();
  }

  private static IssueStatusChange toAppearedStatusChange(IssueSummary issue) {
    var resolution = issue.raisedEventSent() ? Resolution.REINTRODUCED : Resolution.RAISED;
    return toStatusChange(issue, resolution);
  }

  private static IssueStatusChange toStatusChange(IssueSummary issue, Resolution resolution) {
    return new IssueStatusChange(issue.id(), issue.serverKey(), issue.ruleKey(), resolution);
  }

  private static boolean isRaised(IssueStatusChange change) {
    return change.resolution() == Resolution.RAISED;
  }
}

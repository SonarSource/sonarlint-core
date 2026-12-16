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

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.sonarsource.sonarlint.core.commons.KnownFinding;
import org.sonarsource.sonarlint.core.commons.Transition;
import org.sonarsource.sonarlint.core.commons.log.SonarLintLogger;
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
    var fixedChanges = fixedStatusChangesSafely(event.configurationScopeId(), announcedFixedIssues);
    sendStatusChanges(appearedIssues, fixedChanges);
  }

  @EventListener
  public void onServerIssueStatusChanged(ServerIssueStatusChangedEvent event) {
    if (!gessieService.isEnabled()) {
      return;
    }
    if (event.transition() != Transition.REOPEN) {
      return;
    }
    findActiveIssueByServerKeySafely(event.configurationScopeId(), event.serverKey())
      .map(IssueMapper::toIssueSummary)
      .ifPresent(this::sendAppearedIssue);
  }

  private void sendAppearedIssue(IssueSummary issue) {
    sendStatusChanges(List.of(issue), List.of());
  }

  private void sendStatusChanges(List<IssueSummary> appearedIssues, List<IssueStatusChange> otherChanges) {
    var changes = new ArrayList<IssueStatusChange>();
    appearedIssues.stream()
      .map(IssueStatusTelemetryService::toAppearedStatusChange)
      .forEach(changes::add);
    changes.addAll(otherChanges);
    if (changes.isEmpty()) {
      return;
    }
    var raisedIds = appearedIssues.stream()
      .filter(IssueStatusTelemetryService::isFirstRaise)
      .map(IssueSummary::id)
      .toList();
    gessieService.issueStatusChanged(changes, () -> markRaisedEventSentSafely(raisedIds));
  }

  private Optional<KnownFinding> findActiveIssueByServerKeySafely(String configurationScopeId, String serverKey) {
    try {
      return knownFindingsRepository.findActiveIssueByServerKey(configurationScopeId, serverKey);
    } catch (RuntimeException e) {
      LOG.debugSafely("Failed to find known finding for reopened server issue");
      return Optional.empty();
    }
  }

  private List<IssueStatusChange> fixedStatusChangesSafely(String configurationScopeId, List<IssueSummary> announcedFixedIssues) {
    if (announcedFixedIssues.isEmpty()) {
      return List.of();
    }
    try {
      return issueResolutionLookup.filterOpenIssues(configurationScopeId, announcedFixedIssues).stream()
        .map(IssueStatusTelemetryService::toFixedStatusChange)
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

  private static IssueStatusChange toAppearedStatusChange(IssueSummary issue) {
    var resolution = issue.raisedEventSent() ? Resolution.REINTRODUCED : Resolution.RAISED;
    return new IssueStatusChange(issue.id(), issue.serverKey(), issue.ruleKey(), resolution);
  }

  private static IssueStatusChange toFixedStatusChange(IssueSummary issue) {
    return new IssueStatusChange(issue.id(), issue.serverKey(), issue.ruleKey(), Resolution.FIXED);
  }

  private static boolean isFirstRaise(IssueSummary issue) {
    return !issue.raisedEventSent();
  }
}

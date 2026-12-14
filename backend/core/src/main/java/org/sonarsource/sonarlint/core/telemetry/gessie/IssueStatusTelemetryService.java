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

import java.util.List;
import java.util.UUID;
import org.sonarsource.sonarlint.core.commons.log.SonarLintLogger;
import org.sonarsource.sonarlint.core.event.MatchingSessionEndedEvent;
import org.sonarsource.sonarlint.core.event.MatchingSessionEndedEvent.AppearedIssue;
import org.sonarsource.sonarlint.core.serverconnection.issues.KnownFindingsRepository;
import org.sonarsource.sonarlint.core.telemetry.gessie.IssueStatusChange.Resolution;
import org.springframework.context.event.EventListener;

public class IssueStatusTelemetryService {

  private static final SonarLintLogger LOG = SonarLintLogger.get();

  private final GessieService gessieService;
  private final KnownFindingsRepository knownFindingsRepository;

  public IssueStatusTelemetryService(GessieService gessieService, KnownFindingsRepository knownFindingsRepository) {
    this.gessieService = gessieService;
    this.knownFindingsRepository = knownFindingsRepository;
  }

  @EventListener
  public void onMatchingSessionEnded(MatchingSessionEndedEvent event) {
    var appearedIssues = event.appearedIssues();
    if (!gessieService.isEnabled() || appearedIssues.isEmpty()) {
      return;
    }
    var changes = appearedIssues.stream()
      .map(IssueStatusTelemetryService::toStatusChange)
      .toList();
    var submitted = gessieService.issueStatusChanged(changes);
    if (!submitted) {
      return;
    }
    var raisedIds = appearedIssues.stream()
      .filter(IssueStatusTelemetryService::isFirstRaise)
      .map(AppearedIssue::id)
      .toList();
    if (!raisedIds.isEmpty()) {
      markRaisedEventSentSafely(raisedIds);
    }
  }

  private void markRaisedEventSentSafely(List<UUID> raisedIds) {
    try {
      knownFindingsRepository.markRaisedEventSent(raisedIds);
    } catch (RuntimeException e) {
      LOG.debugSafely("Failed to mark raised issue events as sent");
    }
  }

  private static IssueStatusChange toStatusChange(AppearedIssue issue) {
    var resolution = issue.raisedEventSent() ? Resolution.REINTRODUCED : Resolution.RAISED;
    return new IssueStatusChange(issue.id(), issue.serverKey(), issue.ruleKey(), resolution);
  }

  private static boolean isFirstRaise(AppearedIssue issue) {
    return !issue.raisedEventSent();
  }
}

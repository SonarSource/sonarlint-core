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

import java.nio.file.Path;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.sonarsource.sonarlint.core.commons.KnownFinding;
import org.sonarsource.sonarlint.core.serverconnection.issues.KnownFindingsRepository;
import org.sonarsource.sonarlint.core.serverconnection.issues.KnownFindingsTransaction;

public class MatchingSessionPersister {

  private final KnownFindingsRepository knownFindingsRepository;

  public MatchingSessionPersister(KnownFindingsRepository knownFindingsRepository) {
    this.knownFindingsRepository = knownFindingsRepository;
  }

  public List<KnownFinding> persist(String configurationScopeId, Map<Path, List<TrackedIssue>> issuesByFile, Map<Path, List<TrackedIssue>> hotspotsByFile,
    Map<Path, List<KnownFinding>> unmatchedActiveIssuesByFile, Instant fixedAt) {
    var unmatchedIssues = unmatchedActiveIssuesByFile.values().stream()
      .flatMap(List::stream)
      .toList();
    var unmatchedIssueIds = unmatchedIssues.stream()
      .map(KnownFinding::getId)
      .toList();
    var fixedIds = knownFindingsRepository.inTransactionResult(tx -> persistInTransaction(tx, configurationScopeId, issuesByFile, hotspotsByFile, unmatchedIssueIds, fixedAt));
    return unmatchedIssues.stream()
      .filter(finding -> wasMarkedFixed(finding, fixedIds))
      .toList();
  }

  private static boolean wasMarkedFixed(KnownFinding finding, Set<UUID> fixedIds) {
    return fixedIds.contains(finding.getId());
  }

  private static Set<UUID> persistInTransaction(KnownFindingsTransaction tx, String configurationScopeId, Map<Path, List<TrackedIssue>> issuesByFile,
    Map<Path, List<TrackedIssue>> hotspotsByFile, Collection<UUID> unmatchedIssueIds, Instant fixedAt) {
    issuesByFile.forEach((clientRelativePath, trackedIssues) -> storeIssues(tx, configurationScopeId, clientRelativePath, trackedIssues));
    hotspotsByFile.forEach((clientRelativePath, trackedHotspots) -> storeHotspots(tx, configurationScopeId, clientRelativePath, trackedHotspots));
    return tx.markAsFixed(unmatchedIssueIds, fixedAt);
  }

  private static void storeIssues(KnownFindingsTransaction tx, String configurationScopeId, Path clientRelativePath, Collection<TrackedIssue> trackedIssues) {
    tx.storeKnownIssues(configurationScopeId, clientRelativePath, toKnownFindings(trackedIssues));
  }

  private static void storeHotspots(KnownFindingsTransaction tx, String configurationScopeId, Path clientRelativePath, Collection<TrackedIssue> trackedHotspots) {
    tx.storeKnownSecurityHotspots(configurationScopeId, clientRelativePath, toKnownFindings(trackedHotspots));
  }

  private static List<KnownFinding> toKnownFindings(Collection<TrackedIssue> trackedIssues) {
    return trackedIssues.stream().map(MatchingSessionPersister::toKnownFinding).toList();
  }

  private static KnownFinding toKnownFinding(TrackedIssue issue) {
    return KnownFinding.forStorage(issue.getId(), issue.getServerKey(), issue.getTextRangeWithHash(), issue.getLineWithHash(), issue.getRuleKey(), issue.getMessage(),
      issue.getIntroductionDate(), null);
  }
}

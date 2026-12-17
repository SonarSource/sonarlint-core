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
import java.util.UUID;
import java.util.stream.Collectors;
import javax.annotation.Nullable;
import org.sonarsource.sonarlint.core.commons.KnownFinding;
import org.sonarsource.sonarlint.core.serverconnection.issues.KnownFindingsRepository;
import org.sonarsource.sonarlint.core.serverconnection.issues.KnownFindingsTransaction;

public class MatchingSessionPersister {

  private final KnownFindingsRepository knownFindingsRepository;

  public MatchingSessionPersister(KnownFindingsRepository knownFindingsRepository) {
    this.knownFindingsRepository = knownFindingsRepository;
  }

  public List<KnownFinding> persist(String configurationScopeId, Map<Path, List<TrackedIssue>> issuesByFile, Map<Path, List<TrackedIssue>> hotspotsByFile,
    Map<Path, List<KnownFinding>> unmatchedActiveIssuesByFile, Map<Path, String> blobIdsByFile, Instant fixedAt) {
    var unmatchedIssueIds = unmatchedActiveIssuesByFile.entrySet().stream()
      .flatMap(entry -> {
        var currentBlobId = blobIdsByFile.get(entry.getKey());
        return entry.getValue().stream().filter(issue -> canMarkAsFixed(issue, currentBlobId));
      })
      .map(KnownFinding::getId)
      .toList();
    var knownIssuesByFile = issuesByFile.entrySet().stream()
      .collect(Collectors.toMap(Map.Entry::getKey, entry -> {
        var blobId = blobIdsByFile.get(entry.getKey());
        return entry.getValue().stream().map(issue -> toKnownFinding(issue, blobId)).toList();
      }));
    return knownFindingsRepository.inTransactionResult(tx -> persistInTransaction(tx, configurationScopeId, knownIssuesByFile, hotspotsByFile, unmatchedIssueIds, fixedAt));
  }

  private static boolean canMarkAsFixed(KnownFinding issue, @Nullable String currentBlobId) {
    var lastSeenBlobId = issue.getLastSeenBlobId();
    return currentBlobId == null || lastSeenBlobId == null || currentBlobId.equals(lastSeenBlobId);
  }

  private static List<KnownFinding> persistInTransaction(KnownFindingsTransaction tx, String configurationScopeId, Map<Path, List<KnownFinding>> issuesByFile,
    Map<Path, List<TrackedIssue>> hotspotsByFile, Collection<UUID> unmatchedIssueIds, Instant fixedAt) {
    issuesByFile.forEach((clientRelativePath, knownIssues) -> tx.storeKnownIssues(configurationScopeId, clientRelativePath, knownIssues));
    hotspotsByFile.forEach((clientRelativePath, trackedHotspots) -> storeHotspots(tx, configurationScopeId, clientRelativePath, trackedHotspots));
    return tx.markAsFixed(unmatchedIssueIds, fixedAt);
  }

  private static void storeHotspots(KnownFindingsTransaction tx, String configurationScopeId, Path clientRelativePath, Collection<TrackedIssue> trackedHotspots) {
    tx.storeKnownSecurityHotspots(configurationScopeId, clientRelativePath, trackedHotspots.stream().map(hotspot -> toKnownFinding(hotspot, null)).toList());
  }

  private static KnownFinding toKnownFinding(TrackedIssue issue, @Nullable String blobId) {
    return KnownFinding.forStorage(issue.getId(), issue.getServerKey(), issue.getTextRangeWithHash(), issue.getLineWithHash(), issue.getRuleKey(), issue.getMessage(),
      issue.getIntroductionDate(), blobId);
  }
}

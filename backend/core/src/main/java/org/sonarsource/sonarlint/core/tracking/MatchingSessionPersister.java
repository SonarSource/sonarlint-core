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

import java.net.URI;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import javax.annotation.CheckForNull;
import javax.annotation.Nullable;
import org.sonarsource.sonarlint.core.commons.KnownFinding;
import org.sonarsource.sonarlint.core.commons.util.git.GitService;
import org.sonarsource.sonarlint.core.serverconnection.issues.KnownFindingsRepository;
import org.sonarsource.sonarlint.core.serverconnection.issues.KnownFindingsTransaction;

public class MatchingSessionPersister {

  private final KnownFindingsRepository knownFindingsRepository;

  public MatchingSessionPersister(KnownFindingsRepository knownFindingsRepository) {
    this.knownFindingsRepository = knownFindingsRepository;
  }

  public List<KnownFinding> persist(String configurationScopeId, Map<Path, List<TrackedIssue>> issuesByFile, Map<Path, List<TrackedIssue>> hotspotsByFile,
    Map<Path, List<KnownFinding>> unmatchedActiveIssuesByFile, Instant fixedAt) {
    var unmatchedIssueIds = unmatchedActiveIssuesByFile.values().stream()
      .flatMap(List::stream)
      .map(KnownFinding::getId)
      .toList();
    var localPathsByFile = getLocalPathsByFile(issuesByFile);
    var blobIds = GitService.getCommittedBlobIds(localPathsByFile.values());
    var knownIssuesByFile = issuesByFile.entrySet().stream()
      .collect(Collectors.toMap(Map.Entry::getKey, entry -> {
        var localPath = localPathsByFile.get(entry.getKey());
        var blobId = localPath == null ? null : blobIds.get(localPath);
        return entry.getValue().stream().map(issue -> toKnownFinding(issue, blobId)).toList();
      }));
    return knownFindingsRepository.inTransactionResult(tx -> persistInTransaction(tx, configurationScopeId, knownIssuesByFile, hotspotsByFile, unmatchedIssueIds, fixedAt));
  }

  private static List<KnownFinding> persistInTransaction(KnownFindingsTransaction tx, String configurationScopeId, Map<Path, List<KnownFinding>> issuesByFile,
    Map<Path, List<TrackedIssue>> hotspotsByFile, Collection<UUID> unmatchedIssueIds, Instant fixedAt) {
    issuesByFile.forEach((clientRelativePath, knownIssues) -> tx.storeKnownIssues(configurationScopeId, clientRelativePath, knownIssues));
    hotspotsByFile.forEach((clientRelativePath, trackedHotspots) -> storeHotspots(tx, configurationScopeId, clientRelativePath, trackedHotspots));
    return tx.markAsFixed(unmatchedIssueIds, fixedAt);
  }

  private static Map<Path, Path> getLocalPathsByFile(Map<Path, List<TrackedIssue>> issuesByFile) {
    var localPaths = new HashMap<Path, Path>();
    issuesByFile.forEach((clientRelativePath, issues) -> {
      if (!issues.isEmpty()) {
        var localPath = getLocalPath(issues.get(0).getFileUri());
        if (localPath != null) {
          localPaths.put(clientRelativePath, localPath);
        }
      }
    });
    return localPaths;
  }

  @CheckForNull
  private static Path getLocalPath(@Nullable URI fileUri) {
    if (fileUri == null || !"file".equalsIgnoreCase(fileUri.getScheme())) {
      return null;
    }
    try {
      return Path.of(fileUri);
    } catch (IllegalArgumentException e) {
      return null;
    }
  }

  private static void storeHotspots(KnownFindingsTransaction tx, String configurationScopeId, Path clientRelativePath, Collection<TrackedIssue> trackedHotspots) {
    tx.storeKnownSecurityHotspots(configurationScopeId, clientRelativePath, trackedHotspots.stream().map(hotspot -> toKnownFinding(hotspot, null)).toList());
  }

  private static KnownFinding toKnownFinding(TrackedIssue issue, @Nullable String blobId) {
    return KnownFinding.forStorage(issue.getId(), issue.getServerKey(), issue.getTextRangeWithHash(), issue.getLineWithHash(), issue.getRuleKey(), issue.getMessage(),
      issue.getIntroductionDate(), blobId);
  }
}

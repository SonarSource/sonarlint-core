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
package org.sonarsource.sonarlint.core.tracking.matching;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.stream.Collectors;
import javax.annotation.CheckForNull;
import javax.annotation.Nullable;
import org.sonarsource.sonarlint.core.analysis.RawIssue;
import org.sonarsource.sonarlint.core.commons.KnownFinding;
import org.sonarsource.sonarlint.core.event.MatchingSessionEndedEvent.IssueSummary;
import org.sonarsource.sonarlint.core.tracking.IntroductionDateProvider;
import org.sonarsource.sonarlint.core.tracking.IssueMapper;
import org.sonarsource.sonarlint.core.tracking.KnownFindings;
import org.sonarsource.sonarlint.core.tracking.TextRangeUtils;
import org.sonarsource.sonarlint.core.tracking.TrackedIssue;

public class MatchingSession {
  private final Map<Path, IssueMatcher<RawIssue, KnownFinding>> issueMatchersByFile = new HashMap<>();
  private final Map<Path, IssueMatcher<RawIssue, KnownFinding>> hotspotMatchersByFile = new HashMap<>();
  private final Map<Path, List<KnownFinding>> previousActiveIssuesByFile = new HashMap<>();
  private final Map<UUID, KnownFinding> previousKnownIssuesById;

  private final IntroductionDateProvider introductionDateProvider;
  private final ConcurrentHashMap<Path, List<TrackedIssue>> issuesPerFile = new ConcurrentHashMap<>();
  private final ConcurrentHashMap<Path, List<TrackedIssue>> securityHotspotsPerFile = new ConcurrentHashMap<>();
  private final Set<Path> relativePathsInvolved = new HashSet<>();
  private final Set<UUID> newlyFoundIssueIds = ConcurrentHashMap.newKeySet();
  private long newIssuesFound = 0;

  public MatchingSession(KnownFindings previousFindings, IntroductionDateProvider introductionDateProvider, Set<String> activeRuleKeys) {
    previousFindings.getIssuesPerFile().forEach((path, issues) -> initFileIssues(path, issues, activeRuleKeys));
    previousFindings.getSecurityHotspotsPerFile().forEach(this::initFileHotspots);
    this.previousKnownIssuesById = indexIssuesById(previousFindings.getIssuesPerFile());
    this.introductionDateProvider = introductionDateProvider;
  }

  private static Map<UUID, KnownFinding> indexIssuesById(Map<Path, List<KnownFinding>> issuesPerFile) {
    return issuesPerFile.values().stream()
      .flatMap(List::stream)
      .collect(Collectors.toUnmodifiableMap(KnownFinding::getId, Function.identity()));
  }

  private void initFileIssues(Path path, List<KnownFinding> issues, Set<String> activeRuleKeys) {
    issueMatchersByFile.put(path, new IssueMatcher<>(new KnownIssueMatchingAttributesMapper(), activeFirst(issues)));
    previousActiveIssuesByFile.put(path, activeIssuesForActiveRules(issues, activeRuleKeys));
  }

  private void initFileHotspots(Path path, List<KnownFinding> hotspots) {
    hotspotMatchersByFile.put(path, new IssueMatcher<>(new KnownIssueMatchingAttributesMapper(), new ArrayList<>(hotspots)));
  }

  private static List<KnownFinding> activeFirst(List<KnownFinding> knownIssues) {
    return knownIssues.stream().sorted(Comparator.comparing(MatchingSession::isFixed)).toList();
  }

  private static boolean isFixed(KnownFinding knownIssue) {
    return knownIssue.getFixedAt() != null;
  }

  private static List<KnownFinding> activeIssuesForActiveRules(List<KnownFinding> knownIssues, Set<String> activeRuleKeys) {
    return knownIssues.stream()
      .filter(knownIssue -> isEligibleToBeFixed(knownIssue, activeRuleKeys))
      .toList();
  }

  private static boolean isEligibleToBeFixed(KnownFinding knownIssue, Set<String> activeRuleKeys) {
    return !isFixed(knownIssue) && activeRuleKeys.contains(knownIssue.getRuleKey());
  }

  public TrackedIssue matchWithKnownFinding(Path relativePath, RawIssue rawIssue) {
    if (rawIssue.isSecurityHotspot()) {
      return matchWithKnownSecurityHotspot(relativePath, rawIssue);
    } else {
      return matchWithKnownIssue(relativePath, rawIssue);
    }
  }

  public List<TrackedIssue> removeMatching(RawIssue rawIssue) {
    var findingsPerFile = rawIssue.isSecurityHotspot() ? securityHotspotsPerFile : issuesPerFile;
    var relativePath = rawIssue.getIdeRelativePath();
    if (relativePath == null) {
      return List.of();
    }
    var removed = new ArrayList<TrackedIssue>();
    findingsPerFile.computeIfPresent(relativePath, (path, issues) -> {
      var remaining = new ArrayList<TrackedIssue>();
      for (var trackedIssue : issues) {
        if (sameFinding(trackedIssue, rawIssue)) {
          removed.add(trackedIssue);
        } else {
          remaining.add(trackedIssue);
        }
      }
      return remaining;
    });
    removed.forEach(trackedIssue -> {
      if (newlyFoundIssueIds.remove(trackedIssue.getId())) {
        newIssuesFound--;
      }
    });
    return removed;
  }

  private static boolean sameFinding(TrackedIssue trackedIssue, RawIssue rawIssue) {
    if (!trackedIssue.getRuleKey().equals(rawIssue.getRuleKey())) {
      return false;
    }
    if (!Objects.equals(trackedIssue.getFileUri(), rawIssue.getFileUri())) {
      return false;
    }
    var trackedLine = trackedIssue.getLineWithHash() == null ? null : trackedIssue.getLineWithHash().getNumber();
    return Objects.equals(trackedLine, rawIssue.getLine().orElse(null));
  }

  public TrackedIssue matchWithKnownSecurityHotspot(Path relativePath, RawIssue newSecurityHotspot) {
    var hotspotMatcher = hotspotMatchersByFile.get(relativePath);
    if (hotspotMatcher == null) {
      throw new IllegalStateException("No hotspot matcher found for " + relativePath);
    }
    var trackedSecurityHotspot = matchWithKnownFinding(relativePath, hotspotMatcher, newSecurityHotspot);
    securityHotspotsPerFile.computeIfAbsent(relativePath, f -> new ArrayList<>()).add(trackedSecurityHotspot);
    relativePathsInvolved.add(relativePath);
    return trackedSecurityHotspot;
  }

  private TrackedIssue matchWithKnownIssue(Path relativePath, RawIssue rawIssue) {
    var issueMatcher = issueMatchersByFile.get(relativePath);
    if (issueMatcher == null) {
      throw new IllegalStateException("No issue matcher found for " + relativePath);
    }

    var trackedIssue = matchWithKnownFinding(relativePath, issueMatcher, rawIssue);
    issuesPerFile.computeIfAbsent(relativePath, f -> new ArrayList<>()).add(trackedIssue);
    relativePathsInvolved.add(relativePath);
    return trackedIssue;
  }

  private TrackedIssue matchWithKnownFinding(Path relativePath, IssueMatcher<RawIssue, KnownFinding> issueMatcher, RawIssue newFinding) {
    var localMatchingResult = issueMatcher.matchWith(new RawIssueFindingMatchingAttributeMapper(), List.of(newFinding));
    return localMatchingResult.getMatchOpt(newFinding)
      .map(knownFinding -> updateKnownFindingWithRawIssueData(knownFinding, newFinding))
      .orElseGet(() -> newlyKnownIssue(relativePath, newFinding));
  }

  public static TrackedIssue updateKnownFindingWithRawIssueData(KnownFinding knownIssue, RawIssue rawIssue) {
    return new TrackedIssue(knownIssue.getId(), rawIssue.getMessage(), knownIssue.getIntroductionDate(),
      false, rawIssue.getSeverity(), rawIssue.getRuleType(), rawIssue.getRuleKey(),
      TextRangeUtils.getTextRangeWithHash(rawIssue.getTextRange(), rawIssue.getClientInputFile()),
      TextRangeUtils.getLineWithHash(rawIssue.getTextRange(), rawIssue.getClientInputFile()), knownIssue.getServerKey(), rawIssue.getImpacts(), rawIssue.getFlows(),
      rawIssue.getQuickFixes(), rawIssue.getVulnerabilityProbability(), null, null, rawIssue.getRuleDescriptionContextKey(),
      rawIssue.getCleanCodeAttribute(), rawIssue.getFileUri());
  }

  private TrackedIssue newlyKnownIssue(Path relativePath, RawIssue rawFinding) {
    var introductionDate = introductionDateProvider.determineIntroductionDate(relativePath, rawFinding.getLineNumbers());
    var trackedIssue = IssueMapper.toTrackedIssue(rawFinding, introductionDate);
    newlyFoundIssueIds.add(trackedIssue.getId());
    newIssuesFound++;
    return trackedIssue;
  }

  public Map<Path, List<TrackedIssue>> getIssuesPerFile() {
    return issuesPerFile;
  }

  public Map<Path, List<TrackedIssue>> getSecurityHotspotsPerFile() {
    return securityHotspotsPerFile;
  }

  public Set<Path> getRelativePathsInvolved() {
    return relativePathsInvolved;
  }

  public long countNewIssues() {
    return newIssuesFound;
  }

  public List<IssueSummary> appearedOpenIssues(Map<Path, List<TrackedIssue>> issuesByFile) {
    return issuesByFile.values().stream()
      .flatMap(List::stream)
      .map(this::toAppearedOpenIssue)
      .filter(Objects::nonNull)
      .toList();
  }

  @CheckForNull
  private IssueSummary toAppearedOpenIssue(TrackedIssue issue) {
    if (issue.isResolved()) {
      return null;
    }
    var previous = previousKnownIssuesById.get(issue.getId());
    if (previous != null && !isFixed(previous)) {
      return null;
    }
    var raisedEventSent = previous != null && previous.isRaisedEventSent();
    return IssueMapper.toIssueSummary(issue, raisedEventSent);
  }

  public Map<Path, List<KnownFinding>> getUnmatchedActiveIssuesByFile(Set<Path> failedFilePaths) {
    return previousActiveIssuesByFile.entrySet().stream()
      .filter(entry -> !isFailedFile(entry, failedFilePaths))
      .collect(Collectors.toMap(Map.Entry::getKey, entry -> unmatchedIssues(entry.getKey(), entry.getValue())));
  }

  public static Map<Path, List<KnownFinding>> getIssuesToMarkAsFixedByFile(Map<Path, List<KnownFinding>> unmatchedActiveIssuesByFile,
    Map<Path, String> blobIdsByFile) {
    return unmatchedActiveIssuesByFile.entrySet().stream()
      .collect(Collectors.toMap(Map.Entry::getKey, entry -> {
        var currentBlobId = blobIdsByFile.get(entry.getKey());
        return entry.getValue().stream().filter(issue -> canMarkAsFixed(issue, currentBlobId)).toList();
      }));
  }

  private static boolean canMarkAsFixed(KnownFinding issue, @Nullable String currentBlobId) {
    var lastSeenBlobId = issue.getLastSeenBlobId();
    return currentBlobId == null || lastSeenBlobId == null || currentBlobId.equals(lastSeenBlobId);
  }

  private static boolean isFailedFile(Map.Entry<Path, List<KnownFinding>> entry, Set<Path> failedPaths) {
    return failedPaths.contains(entry.getKey());
  }

  private List<KnownFinding> unmatchedIssues(Path relativePath, List<KnownFinding> previousActiveIssues) {
    var survivingIds = issuesPerFile.getOrDefault(relativePath, List.of()).stream()
      .map(TrackedIssue::getId)
      .collect(Collectors.toSet());
    return previousActiveIssues.stream()
      .filter(knownIssue -> isUnmatched(knownIssue, survivingIds))
      .toList();
  }

  private static boolean isUnmatched(KnownFinding knownIssue, Set<UUID> survivingIds) {
    return !survivingIds.contains(knownIssue.getId());
  }
}

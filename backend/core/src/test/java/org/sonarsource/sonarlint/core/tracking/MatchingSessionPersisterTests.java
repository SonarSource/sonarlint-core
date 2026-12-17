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
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;
import org.sonarsource.sonarlint.core.commons.CleanCodeAttribute;
import org.sonarsource.sonarlint.core.commons.IssueSeverity;
import org.sonarsource.sonarlint.core.commons.KnownFinding;
import org.sonarsource.sonarlint.core.commons.RuleType;
import org.sonarsource.sonarlint.core.commons.log.SonarLintLogTester;
import org.sonarsource.sonarlint.core.commons.storage.SonarLintDatabase;
import org.sonarsource.sonarlint.core.serverconnection.issues.KnownFindingsRepository;

import static org.assertj.core.api.Assertions.assertThat;

class MatchingSessionPersisterTests {

  @RegisterExtension
  static SonarLintLogTester logTester = new SonarLintLogTester();

  private static final String CONFIG_SCOPE = "configScope";
  private static final Path FILE = Path.of("file.py");
  private static final Path OTHER_FILE = Path.of("other.py");
  private static final Instant INTRODUCTION_DATE = Instant.parse("2026-01-01T10:00:00Z");
  private static final Instant FIXED_AT = Instant.parse("2026-02-03T04:05:06Z");

  private SonarLintDatabase db;
  private KnownFindingsRepository repo;
  private MatchingSessionPersister underTest;

  @BeforeEach
  void prepare(@TempDir Path temp) {
    db = new SonarLintDatabase(temp.resolve("storage"));
    repo = new KnownFindingsRepository(db);
    underTest = new MatchingSessionPersister(repo);
  }

  @AfterEach
  void shutdown() {
    db.shutdown();
  }

  @Test
  void should_store_tracked_issues_and_hotspots_of_every_file() {
    var issue = trackedIssue(UUID.randomUUID(), "rule:issue");
    var issueInOtherFile = trackedIssue(UUID.randomUUID(), "rule:other");
    var hotspot = trackedIssue(UUID.randomUUID(), "rule:hotspot");

    underTest.persist(CONFIG_SCOPE, Map.of(FILE, List.of(issue), OTHER_FILE, List.of(issueInOtherFile)), Map.of(FILE, List.of(hotspot)), Map.of(), Map.of(), FIXED_AT);

    assertThat(repo.loadIssuesForFile(CONFIG_SCOPE, FILE)).usingRecursiveComparison().isEqualTo(List.of(stored(issue.getId(), issue.getRuleKey(), null)));
    assertThat(repo.loadIssuesForFile(CONFIG_SCOPE, OTHER_FILE)).usingRecursiveComparison().isEqualTo(List.of(stored(issueInOtherFile.getId(), issueInOtherFile.getRuleKey(), null)));
    assertThat(repo.loadSecurityHotspotsForFile(CONFIG_SCOPE, FILE)).usingRecursiveComparison().isEqualTo(List.of(stored(hotspot.getId(), hotspot.getRuleKey(), null)));
  }

  @Test
  void should_mark_unmatched_active_issues_as_fixed_and_return_them() {
    var stale = knownIssue("rule:stale");
    var kept = knownIssue("rule:kept");
    var expectedFixed = stored(stale.getId(), stale.getRuleKey(), FIXED_AT);
    repo.storeKnownIssues(CONFIG_SCOPE, FILE, List.of(stale, kept));

    var fixed = underTest.persist(CONFIG_SCOPE, Map.of(), Map.of(), Map.of(FILE, List.of(stale)), Map.of(), FIXED_AT);

    assertThat(fixed).usingRecursiveComparison().isEqualTo(List.of(expectedFixed));
    assertThat(repo.loadIssuesForFile(CONFIG_SCOPE, FILE)).usingRecursiveComparison().ignoringCollectionOrder()
      .isEqualTo(List.of(expectedFixed, stored(kept.getId(), kept.getRuleKey(), null)));
  }

  @Test
  void should_return_only_issues_with_matching_or_missing_stored_blobs_for_the_same_file() {
    var currentBlobId = "b".repeat(40);
    var current = issueWithBlob(currentBlobId);
    var different = issueWithBlob("a".repeat(40));
    var legacy = knownIssue("rule:legacy");
    var issues = List.of(current, different, legacy);
    repo.storeKnownIssues(CONFIG_SCOPE, FILE, issues);

    var fixed = underTest.persist(CONFIG_SCOPE, Map.of(), Map.of(), Map.of(FILE, issues), Map.of(FILE, currentBlobId), FIXED_AT);

    assertThat(fixed).extracting(KnownFinding::getId).containsExactlyInAnyOrder(current.getId(), legacy.getId());
    assertThat(repo.loadIssuesForFile(CONFIG_SCOPE, FILE)).filteredOn(issue -> issue.getFixedAt() == null)
      .extracting(KnownFinding::getId).containsExactly(different.getId());
  }

  @Test
  void should_mark_an_issue_as_fixed_when_the_current_blob_is_unavailable() {
    var issue = issueWithBlob("a".repeat(40));
    repo.storeKnownIssues(CONFIG_SCOPE, FILE, List.of(issue));

    var fixed = underTest.persist(CONFIG_SCOPE, Map.of(), Map.of(), Map.of(FILE, List.of(issue)), Map.of(), FIXED_AT);

    assertThat(fixed).extracting(KnownFinding::getId).containsExactly(issue.getId());
    assertThat(repo.loadIssuesForFile(CONFIG_SCOPE, FILE)).extracting(KnownFinding::getFixedAt).containsExactly(FIXED_AT);
  }

  private static KnownFinding issueWithBlob(String blobId) {
    return KnownFinding.fromStorage(UUID.randomUUID(), null, null, null, "rule:issue", "message", INTRODUCTION_DATE, null, blobId, false);
  }

  @Test
  void should_not_return_an_unmatched_issue_that_was_already_fixed() {
    var alreadyFixed = knownIssue("rule:fixed");
    repo.storeKnownIssues(CONFIG_SCOPE, FILE, List.of(alreadyFixed));
    repo.markAsFixed(List.of(alreadyFixed.getId()), FIXED_AT);

    var fixed = underTest.persist(CONFIG_SCOPE, Map.of(), Map.of(), Map.of(FILE, List.of(alreadyFixed)), Map.of(), FIXED_AT.plusSeconds(3600));

    assertThat(fixed).isEmpty();
    assertThat(repo.loadIssuesForFile(CONFIG_SCOPE, FILE)).usingRecursiveComparison().isEqualTo(List.of(stored(alreadyFixed.getId(), alreadyFixed.getRuleKey(), FIXED_AT)));
  }

  @Test
  void should_return_only_newly_fixed_issues_when_batch_includes_already_fixed_ones() {
    var newlyFixed = knownIssue("rule:new");
    var alreadyFixed = knownIssue("rule:already");
    var laterFixedAt = FIXED_AT.plusSeconds(3600);
    var expected = List.of(stored(newlyFixed.getId(), newlyFixed.getRuleKey(), laterFixedAt));
    repo.storeKnownIssues(CONFIG_SCOPE, FILE, List.of(newlyFixed, alreadyFixed));
    repo.markAsFixed(List.of(alreadyFixed.getId()), FIXED_AT);

    var fixed = underTest.persist(CONFIG_SCOPE, Map.of(), Map.of(), Map.of(FILE, List.of(newlyFixed, alreadyFixed)), Map.of(), laterFixedAt);

    assertThat(fixed).usingRecursiveComparison().isEqualTo(expected);
  }

  @Test
  void should_return_live_raised_event_sent_flag_when_set_after_session_loaded() {
    var staleSnapshot = knownIssue("rule:stale");
    var expected = List.of(stored(staleSnapshot.getId(), staleSnapshot.getRuleKey(), FIXED_AT, true));
    repo.storeKnownIssues(CONFIG_SCOPE, FILE, List.of(staleSnapshot));
    repo.markRaisedEventSent(List.of(staleSnapshot.getId()));

    var fixed = underTest.persist(CONFIG_SCOPE, Map.of(), Map.of(), Map.of(FILE, List.of(staleSnapshot)), Map.of(), FIXED_AT);

    assertThat(fixed).usingRecursiveComparison().isEqualTo(expected);
  }

  private static TrackedIssue trackedIssue(UUID id, String ruleKey) {
    return new TrackedIssue(id, "message", INTRODUCTION_DATE, false, IssueSeverity.MAJOR, RuleType.CODE_SMELL, ruleKey, null, null, null, Map.of(), List.of(), List.of(), null,
      null, null, null, CleanCodeAttribute.CONVENTIONAL, null);
  }

  private static KnownFinding knownIssue(String ruleKey) {
    return stored(UUID.randomUUID(), ruleKey, null);
  }

  private static KnownFinding stored(UUID id, String ruleKey, Instant fixedAt) {
    return stored(id, ruleKey, fixedAt, false);
  }

  private static KnownFinding stored(UUID id, String ruleKey, Instant fixedAt, boolean raisedEventSent) {
    return KnownFinding.fromStorage(id, null, null, null, ruleKey, "message", INTRODUCTION_DATE, fixedAt, null, raisedEventSent);
  }
}

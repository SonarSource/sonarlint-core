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
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import javax.annotation.Nullable;
import org.junit.jupiter.api.Test;
import org.sonarsource.sonarlint.core.analysis.RawIssue;
import org.sonarsource.sonarlint.core.commons.CleanCodeAttribute;
import org.sonarsource.sonarlint.core.commons.IssueSeverity;
import org.sonarsource.sonarlint.core.commons.KnownFinding;
import org.sonarsource.sonarlint.core.commons.RuleType;
import org.sonarsource.sonarlint.core.event.MatchingSessionEndedEvent.IssueSummary;
import org.sonarsource.sonarlint.core.tracking.KnownFindings;
import org.sonarsource.sonarlint.core.tracking.TrackedIssue;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class MatchingSessionTests {

  private static final Path FILE = Path.of("file.py");
  private static final Instant INTRODUCTION_DATE = Instant.parse("2026-01-01T10:00:00Z");
  private static final Instant FIXED_AT = Instant.parse("2026-02-03T04:05:06Z");
  private static final Set<String> ACTIVE_RULE_KEYS = Set.of("rule:A", "rule:B", "rule:H");

  @Test
  void should_return_known_issues_that_nothing_matched() {
    var active = knownIssue("rule:A", null);
    var session = sessionWithIssues(active);

    assertThat(session.getUnmatchedActiveIssuesByFile(Set.of())).isEqualTo(Map.of(FILE, List.of(active)));
  }

  @Test
  void should_return_only_issues_with_matching_or_missing_stored_blobs_for_the_same_file() {
    var currentBlobId = "b".repeat(40);
    var current = issueWithBlob(currentBlobId);
    var different = issueWithBlob("a".repeat(40));
    var legacy = knownIssue("rule:B", null);
    var unmatched = Map.of(FILE, List.of(current, different, legacy));

    var toFix = MatchingSession.getIssuesToMarkAsFixedByFile(unmatched, Map.of(FILE, currentBlobId));

    assertThat(toFix).isEqualTo(Map.of(FILE, List.of(current, legacy)));
  }

  @Test
  void should_mark_an_issue_as_fixed_when_the_current_blob_is_unavailable() {
    var issue = issueWithBlob("a".repeat(40));

    var toFix = MatchingSession.getIssuesToMarkAsFixedByFile(Map.of(FILE, List.of(issue)), Map.of());

    assertThat(toFix).isEqualTo(Map.of(FILE, List.of(issue)));
  }

  @Test
  void should_not_return_known_issues_that_are_already_fixed() {
    var active = knownIssue("rule:A", null);
    var fixed = knownIssue("rule:B", FIXED_AT);
    var session = sessionWithIssues(active, fixed);

    assertThat(session.getUnmatchedActiveIssuesByFile(Set.of())).isEqualTo(Map.of(FILE, List.of(active)));
  }

  @Test
  void should_not_return_known_issues_whose_rule_is_not_active() {
    var ofActiveRule = knownIssue("rule:A", null);
    var ofInactiveRule = knownIssue("rule:B", null);
    var session = sessionWithIssues(Set.of("rule:A"), ofActiveRule, ofInactiveRule);

    assertThat(session.getUnmatchedActiveIssuesByFile(Set.of())).isEqualTo(Map.of(FILE, List.of(ofActiveRule)));
  }

  @Test
  void should_not_return_any_known_issue_when_no_rule_is_active() {
    var session = sessionWithIssues(Set.of(), knownIssue("rule:A", null), knownIssue("rule:B", null));

    assertThat(session.getUnmatchedActiveIssuesByFile(Set.of())).isEqualTo(Map.of(FILE, List.of()));
  }

  @Test
  void should_not_return_a_retracted_known_issue_whose_rule_is_not_active() {
    var retracted = knownIssue("rule:A", null);
    var session = sessionWithIssues(Set.of(), retracted);
    var rawIssue = rawIssue("rule:A");
    session.matchWithKnownFinding(FILE, rawIssue);

    session.removeMatching(rawIssue);

    assertThat(session.getUnmatchedActiveIssuesByFile(Set.of())).isEqualTo(Map.of(FILE, List.of()));
  }

  @Test
  void should_not_return_known_issues_that_a_raw_issue_matched() {
    var matched = knownIssue("rule:A", null);
    var unmatched = knownIssue("rule:B", null);
    var session = sessionWithIssues(matched, unmatched);

    session.matchWithKnownFinding(FILE, rawIssue("rule:A"));

    assertThat(session.getUnmatchedActiveIssuesByFile(Set.of())).isEqualTo(Map.of(FILE, List.of(unmatched)));
  }

  @Test
  void should_return_a_known_issue_whose_match_was_retracted() {
    var retracted = knownIssue("rule:A", null);
    var session = sessionWithIssues(retracted);
    var rawIssue = rawIssue("rule:A");
    session.matchWithKnownFinding(FILE, rawIssue);

    session.removeMatching(rawIssue);

    assertThat(session.getUnmatchedActiveIssuesByFile(Set.of())).isEqualTo(Map.of(FILE, List.of(retracted)));
  }

  @Test
  void should_not_return_a_fixed_known_issue_that_a_raw_issue_matched() {
    var fixed = knownIssue("rule:A", FIXED_AT);
    var session = sessionWithIssues(fixed);

    var tracked = session.matchWithKnownFinding(FILE, rawIssue("rule:A"));

    assertThat(tracked.getId()).isEqualTo(fixed.getId());
    assertThat(session.getUnmatchedActiveIssuesByFile(Set.of())).isEqualTo(Map.of(FILE, List.of()));
    assertThat(session.countNewIssues()).isZero();
  }

  @Test
  void should_match_an_active_known_issue_before_an_identical_fixed_one() {
    var fixed = knownIssue("rule:A", FIXED_AT);
    var active = knownIssue("rule:A", null);
    var session = sessionWithIssues(fixed, active);

    var tracked = session.matchWithKnownFinding(FILE, rawIssue("rule:A"));

    assertThat(tracked.getId()).isEqualTo(active.getId());
    assertThat(session.getUnmatchedActiveIssuesByFile(Set.of())).isEqualTo(Map.of(FILE, List.of()));
  }

  @Test
  void should_not_return_known_hotspots() {
    var hotspot = knownIssue("rule:H", null);
    var session = new MatchingSession(new KnownFindings(Map.of(FILE, List.of()), Map.of(FILE, List.of(hotspot))), (path, lines) -> INTRODUCTION_DATE,
      ACTIVE_RULE_KEYS);

    assertThat(session.getUnmatchedActiveIssuesByFile(Set.of())).isEqualTo(Map.of(FILE, List.of()));
  }

  @Test
  void should_return_unmatched_known_issues_of_every_file() {
    var otherFile = Path.of("other.py");
    var inFile = knownIssue("rule:A", null);
    var inOtherFile = knownIssue("rule:B", null);
    var session = new MatchingSession(new KnownFindings(Map.of(FILE, List.of(inFile), otherFile, List.of(inOtherFile)), Map.of()),
      (path, lines) -> INTRODUCTION_DATE, ACTIVE_RULE_KEYS);

    assertThat(session.getUnmatchedActiveIssuesByFile(Set.of())).isEqualTo(Map.of(FILE, List.of(inFile), otherFile, List.of(inOtherFile)));
  }

  @Test
  void should_omit_unmatched_known_issues_of_a_failed_file() {
    var active = knownIssue("rule:A", null);
    var session = sessionWithIssues(active);

    assertThat(session.getUnmatchedActiveIssuesByFile(Set.of(FILE))).isEmpty();
  }

  @Test
  void should_return_unmatched_known_issues_of_other_files_when_one_file_failed() {
    var otherFile = Path.of("other.py");
    var inFailedFile = knownIssue("rule:A", null);
    var inOtherFile = knownIssue("rule:B", null);
    var session = new MatchingSession(new KnownFindings(Map.of(FILE, List.of(inFailedFile), otherFile, List.of(inOtherFile)), Map.of()),
      (path, lines) -> INTRODUCTION_DATE, ACTIVE_RULE_KEYS);

    assertThat(session.getUnmatchedActiveIssuesByFile(Set.of(FILE))).isEqualTo(Map.of(otherFile, List.of(inOtherFile)));
  }

  @Test
  void should_ignore_failed_file_path_unknown_to_the_session() {
    var active = knownIssue("rule:A", null);
    var session = sessionWithIssues(active);

    assertThat(session.getUnmatchedActiveIssuesByFile(Set.of(Path.of("unknown.py")))).isEqualTo(Map.of(FILE, List.of(active)));
  }

  @Test
  void should_still_track_new_issues_and_omit_unmatched_known_issues_of_a_failed_file() {
    var existing = knownIssue("rule:A", null);
    var session = sessionWithIssues(existing);

    var trackedNew = session.matchWithKnownFinding(FILE, rawIssue("rule:B"));

    assertThat(session.getIssuesPerFile()).isEqualTo(Map.of(FILE, List.of(trackedNew)));
    assertThat(session.countNewIssues()).isEqualTo(1);
    assertThat(session.getUnmatchedActiveIssuesByFile(Set.of(FILE))).isEmpty();
  }

  @Test
  void should_report_new_open_issue_as_appeared_with_raised_event_not_sent() {
    var session = sessionWithIssues();
    var issue = trackedIssue(UUID.randomUUID(), "server-1", "rule:A", false);

    assertThat(session.appearedOpenIssues(Map.of(FILE, List.of(issue))))
      .containsExactly(new IssueSummary(issue.getId(), "server-1", "rule:A", false));
  }

  @Test
  void should_skip_still_active_issues_whether_previously_announced_or_not() {
    var announced = knownIssue("rule:A", null, true);
    var preRollout = knownIssue("rule:B", null, false);
    var session = sessionWithIssues(announced, preRollout);
    var issues = List.of(
      trackedIssue(announced.getId(), null, "rule:A", false),
      trackedIssue(preRollout.getId(), null, "rule:B", false));

    assertThat(session.appearedOpenIssues(Map.of(FILE, issues))).isEmpty();
  }

  @Test
  void should_report_reappearing_fixed_issues_preserving_raised_event_sent_flag() {
    var announcedFixed = knownIssue("rule:A", FIXED_AT, true);
    var preRolloutFixed = knownIssue("rule:B", FIXED_AT, false);
    var session = sessionWithIssues(announcedFixed, preRolloutFixed);
    var issues = List.of(
      trackedIssue(announcedFixed.getId(), "server-1", "rule:A", false),
      trackedIssue(preRolloutFixed.getId(), null, "rule:B", false));

    assertThat(session.appearedOpenIssues(Map.of(FILE, issues))).containsExactly(
      new IssueSummary(announcedFixed.getId(), "server-1", "rule:A", true),
      new IssueSummary(preRolloutFixed.getId(), null, "rule:B", false));
  }

  @Test
  void should_skip_resolved_issues_whether_new_or_reappearing() {
    var announcedFixed = knownIssue("rule:A", FIXED_AT, true);
    var preRolloutFixed = knownIssue("rule:B", FIXED_AT, false);
    var session = sessionWithIssues(announcedFixed, preRolloutFixed);
    var issues = List.of(
      trackedIssue(UUID.randomUUID(), "server-1", "rule:A", true),
      trackedIssue(announcedFixed.getId(), "server-2", "rule:A", true),
      trackedIssue(preRolloutFixed.getId(), "server-3", "rule:B", true));

    assertThat(session.appearedOpenIssues(Map.of(FILE, issues))).isEmpty();
  }

  @Test
  void should_report_appeared_issues_across_files_and_ignore_known_hotspots() {
    var otherFile = Path.of("other.py");
    var fixedInFile = knownIssue("rule:A", FIXED_AT, true);
    var activeInOtherFile = knownIssue("rule:B", null, true);
    var hotspot = knownIssue("rule:H", FIXED_AT, true);
    var session = new MatchingSession(
      new KnownFindings(Map.of(FILE, List.of(fixedInFile), otherFile, List.of(activeInOtherFile)), Map.of(FILE, List.of(hotspot))),
      (path, lines) -> INTRODUCTION_DATE, ACTIVE_RULE_KEYS);
    var newInOtherFile = trackedIssue(UUID.randomUUID(), null, "rule:A", false);
    var issuesByFile = Map.of(
      FILE, List.of(trackedIssue(fixedInFile.getId(), null, "rule:A", false)),
      otherFile, List.of(trackedIssue(activeInOtherFile.getId(), null, "rule:B", false), newInOtherFile));

    assertThat(session.appearedOpenIssues(issuesByFile)).containsExactlyInAnyOrder(
      new IssueSummary(fixedInFile.getId(), null, "rule:A", true),
      new IssueSummary(newInOtherFile.getId(), null, "rule:A", false));
  }

  @Test
  void should_not_report_retracted_new_issue_as_appeared() {
    var session = sessionWithIssues();
    var rawIssue = rawIssue("rule:A");
    session.matchWithKnownFinding(FILE, rawIssue);

    session.removeMatching(rawIssue);

    assertThat(session.getIssuesPerFile()).isEqualTo(Map.of(FILE, List.of()));
    assertThat(session.appearedOpenIssues(session.getIssuesPerFile())).isEmpty();
    assertThat(session.countNewIssues()).isZero();
  }

  @Test
  void should_not_report_retracted_fixed_issue_match_as_appeared() {
    var fixed = knownIssue("rule:A", FIXED_AT, true);
    var session = sessionWithIssues(fixed);
    var rawIssue = rawIssue("rule:A");
    session.matchWithKnownFinding(FILE, rawIssue);

    session.removeMatching(rawIssue);

    assertThat(session.getIssuesPerFile()).isEqualTo(Map.of(FILE, List.of()));
    assertThat(session.appearedOpenIssues(session.getIssuesPerFile())).isEmpty();
  }

  private static MatchingSession sessionWithIssues(KnownFinding... knownIssues) {
    return sessionWithIssues(ACTIVE_RULE_KEYS, knownIssues);
  }

  private static MatchingSession sessionWithIssues(Set<String> activeRuleKeys, KnownFinding... knownIssues) {
    return new MatchingSession(new KnownFindings(Map.of(FILE, List.of(knownIssues)), Map.of()), (path, lines) -> INTRODUCTION_DATE, activeRuleKeys);
  }

  private static KnownFinding knownIssue(String ruleKey, @Nullable Instant fixedAt) {
    return knownIssue(ruleKey, fixedAt, false);
  }

  private static KnownFinding knownIssue(String ruleKey, @Nullable Instant fixedAt, boolean raisedEventSent) {
    return KnownFinding.fromStorage(UUID.randomUUID(), null, null, null, ruleKey, "message", INTRODUCTION_DATE, fixedAt, null, raisedEventSent);
  }

  private static KnownFinding issueWithBlob(String blobId) {
    return KnownFinding.fromStorage(UUID.randomUUID(), null, null, null, "rule:A", "message", INTRODUCTION_DATE, null, blobId, false);
  }

  private static TrackedIssue trackedIssue(UUID id, @Nullable String serverKey, String ruleKey, boolean resolved) {
    return new TrackedIssue(id, "message", INTRODUCTION_DATE, resolved, IssueSeverity.MAJOR, RuleType.CODE_SMELL, ruleKey,
      null, null, serverKey, Map.of(), List.of(), List.of(), null, null, null, null, CleanCodeAttribute.CONVENTIONAL, null);
  }

  private static RawIssue rawIssue(String ruleKey) {
    var rawIssue = mock(RawIssue.class);
    when(rawIssue.getRuleKey()).thenReturn(ruleKey);
    when(rawIssue.getMessage()).thenReturn("message");
    when(rawIssue.getIdeRelativePath()).thenReturn(FILE);
    return rawIssue;
  }
}

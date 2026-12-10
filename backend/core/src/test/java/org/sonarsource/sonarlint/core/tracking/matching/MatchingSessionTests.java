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
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.sonarsource.sonarlint.core.analysis.RawIssue;
import org.sonarsource.sonarlint.core.commons.KnownFinding;
import org.sonarsource.sonarlint.core.tracking.KnownFindings;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class MatchingSessionTests {

  private static final Path FILE = Path.of("file.py");
  private static final Instant INTRODUCTION_DATE = Instant.parse("2026-01-01T10:00:00Z");
  private static final Instant FIXED_AT = Instant.parse("2026-02-03T04:05:06Z");

  @Test
  void should_return_known_issues_that_nothing_matched() {
    var active = knownIssue("rule:A", null);
    var session = sessionWithIssues(active);

    assertThat(session.getUnmatchedActiveIssues()).containsExactly(active);
  }

  @Test
  void should_not_return_known_issues_that_are_already_fixed() {
    var active = knownIssue("rule:A", null);
    var fixed = knownIssue("rule:B", FIXED_AT);
    var session = sessionWithIssues(active, fixed);

    assertThat(session.getUnmatchedActiveIssues()).containsExactly(active);
  }

  @Test
  void should_not_return_known_issues_that_a_raw_issue_matched() {
    var matched = knownIssue("rule:A", null);
    var unmatched = knownIssue("rule:B", null);
    var session = sessionWithIssues(matched, unmatched);

    session.matchWithKnownFinding(FILE, rawIssue("rule:A"));

    assertThat(session.getUnmatchedActiveIssues()).containsExactly(unmatched);
  }

  @Test
  void should_not_return_a_fixed_known_issue_that_a_raw_issue_matched() {
    var fixed = knownIssue("rule:A", FIXED_AT);
    var session = sessionWithIssues(fixed);

    var tracked = session.matchWithKnownFinding(FILE, rawIssue("rule:A"));

    assertThat(tracked.getId()).isEqualTo(fixed.getId());
    assertThat(session.getUnmatchedActiveIssues()).isEmpty();
  }

  @Test
  void should_not_return_known_hotspots() {
    var hotspot = knownIssue("rule:H", null);
    var session = new MatchingSession(new KnownFindings(Map.of(FILE, List.of()), Map.of(FILE, List.of(hotspot))), (path, lines) -> INTRODUCTION_DATE);

    assertThat(session.getUnmatchedActiveIssues()).isEmpty();
  }

  @Test
  void should_return_unmatched_known_issues_of_every_file() {
    var otherFile = Path.of("other.py");
    var inFile = knownIssue("rule:A", null);
    var inOtherFile = knownIssue("rule:B", null);
    var session = new MatchingSession(new KnownFindings(Map.of(FILE, List.of(inFile), otherFile, List.of(inOtherFile)), Map.of()),
      (path, lines) -> INTRODUCTION_DATE);

    assertThat(session.getUnmatchedActiveIssues()).containsExactlyInAnyOrder(inFile, inOtherFile);
  }

  private static MatchingSession sessionWithIssues(KnownFinding... knownIssues) {
    return new MatchingSession(new KnownFindings(Map.of(FILE, List.of(knownIssues)), Map.of()), (path, lines) -> INTRODUCTION_DATE);
  }

  private static KnownFinding knownIssue(String ruleKey, Instant fixedAt) {
    return KnownFinding.fromStorage(UUID.randomUUID(), null, null, null, ruleKey, "message", INTRODUCTION_DATE, fixedAt, null, false);
  }

  private static RawIssue rawIssue(String ruleKey) {
    var rawIssue = mock(RawIssue.class);
    when(rawIssue.getRuleKey()).thenReturn(ruleKey);
    when(rawIssue.getMessage()).thenReturn("message");
    return rawIssue;
  }
}

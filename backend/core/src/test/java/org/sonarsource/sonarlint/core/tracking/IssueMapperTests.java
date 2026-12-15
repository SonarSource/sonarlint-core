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

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.annotation.Nullable;
import org.junit.jupiter.api.Test;
import org.sonarsource.sonarlint.core.commons.CleanCodeAttribute;
import org.sonarsource.sonarlint.core.commons.IssueSeverity;
import org.sonarsource.sonarlint.core.commons.KnownFinding;
import org.sonarsource.sonarlint.core.commons.RuleType;
import org.sonarsource.sonarlint.core.event.MatchingSessionEndedEvent.IssueSummary;

import static org.assertj.core.api.Assertions.assertThat;

class IssueMapperTests {

  private static final Instant INTRODUCTION_DATE = Instant.parse("2026-01-01T10:00:00Z");

  @Test
  void should_map_tracked_issue_to_issue_summary() {
    var id = UUID.randomUUID();
    var tracked = trackedIssue(id, "server-1", "java:S1234");

    assertThat(IssueMapper.toIssueSummary(tracked, true))
      .isEqualTo(new IssueSummary(id, "server-1", "java:S1234", true));
    assertThat(IssueMapper.toIssueSummary(trackedIssue(id, null, "java:S5678"), false))
      .isEqualTo(new IssueSummary(id, null, "java:S5678", false));
  }

  @Test
  void should_map_known_finding_to_issue_summary() {
    var id = UUID.randomUUID();
    var finding = knownFinding(id, "server-1", "rule:A", true);

    assertThat(IssueMapper.toIssueSummary(finding))
      .isEqualTo(new IssueSummary(id, "server-1", "rule:A", true));
  }

  @Test
  void should_map_known_findings_collection_to_issue_summaries() {
    var announcedServer = knownFinding(UUID.randomUUID(), "server-1", "rule:A", true);
    var unannouncedLocal = knownFinding(UUID.randomUUID(), null, "rule:B", false);

    assertThat(IssueMapper.toIssueSummaries(List.of(announcedServer, unannouncedLocal)))
      .containsExactly(
        new IssueSummary(announcedServer.getId(), "server-1", "rule:A", true),
        new IssueSummary(unannouncedLocal.getId(), null, "rule:B", false));
    assertThat(IssueMapper.toIssueSummaries(List.of())).isEmpty();
  }

  private static TrackedIssue trackedIssue(UUID id, @Nullable String serverKey, String ruleKey) {
    return new TrackedIssue(id, "message", INTRODUCTION_DATE, false, IssueSeverity.MAJOR, RuleType.CODE_SMELL, ruleKey,
      null, null, serverKey, Map.of(), List.of(), List.of(), null, null, null, null, CleanCodeAttribute.CONVENTIONAL, null);
  }

  private static KnownFinding knownFinding(UUID id, @Nullable String serverKey, String ruleKey, boolean raisedEventSent) {
    return KnownFinding.fromStorage(id, serverKey, null, null, ruleKey, "message", INTRODUCTION_DATE, null, null, raisedEventSent);
  }
}

/*
 * SonarLint Core - Server Connection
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
package org.sonarsource.sonarlint.core.serverconnection.issues;

import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;
import org.sonarsource.sonarlint.core.commons.KnownFinding;
import org.sonarsource.sonarlint.core.commons.LineWithHash;
import org.sonarsource.sonarlint.core.commons.api.TextRangeWithHash;
import org.sonarsource.sonarlint.core.commons.log.SonarLintLogTester;
import org.sonarsource.sonarlint.core.commons.storage.SonarLintDatabase;

import static org.assertj.core.api.Assertions.assertThat;

class KnownFindingsRepositoryTests {

  @RegisterExtension
  static SonarLintLogTester logTester = new SonarLintLogTester();
  private static final Instant FIXED_AT = Instant.parse("2026-02-03T04:05:06Z");
  private SonarLintDatabase db;

  @AfterEach
  void shutdown() {
    db.shutdown();
  }

  @Test
  void testKnownFindingsRepository(@TempDir Path temp) {
    var storageRoot = temp.resolve("storage");

    db = new SonarLintDatabase(storageRoot);
    var repo = new KnownFindingsRepository(db);

    var filePath = Path.of("/file/path");
    var configScopeId = "configScopeId";
    var issues = new ArrayList<KnownFinding>();
    var issueUuid1 = UUID.randomUUID();
    var issueIntroDate1 = Instant.now();
    var issue1 = new KnownFinding(issueUuid1, "test-message", new TextRangeWithHash(1, 2, 3, 4, "hash1"),
      new LineWithHash(1, "hash"), "test-issue-rule-1", "Test issue message 1", issueIntroDate1);
    issues.add(issue1);
    var issueUuid2 = UUID.randomUUID();
    var issueIntroDate2 = Instant.now();
    var issue2 = new KnownFinding(issueUuid2, "test-message", new TextRangeWithHash(5, 6, 7, 8, "hash2"),
      new LineWithHash(1, "hash"), "test-issue-rule-2", "Test issue message 2", issueIntroDate2);
    issues.add(issue2);
    var hotspots = new ArrayList<KnownFinding>();
    var hotspotUuid1 = UUID.randomUUID();
    var hotspotIntroDate1 = Instant.now();
    var hotspot1 = new KnownFinding(hotspotUuid1, "test-message", new TextRangeWithHash(1, 2, 3, 4, "hash1"),
      new LineWithHash(1, "hash"), "test-hotspot-rule-1", "Test hotspot message 1", hotspotIntroDate1);
    hotspots.add(hotspot1);
    var hotspotUuid2 = UUID.randomUUID();
    var hotspotIntroDate2 = Instant.now();
    var hotspot2 = new KnownFinding(hotspotUuid2, "test-message", new TextRangeWithHash(5, 6, 7, 8, "hash2"),
      new LineWithHash(1, "hash"), "test-hotspot-rule-2", "Test hotspot message 2", hotspotIntroDate2);
    hotspots.add(hotspot2);

    repo.storeKnownIssues(configScopeId, filePath, issues);
    repo.storeKnownSecurityHotspots(configScopeId, filePath, hotspots);

    var knownIssues = repo.loadIssuesForFile(configScopeId, filePath);
    var knownHotspots = repo.loadSecurityHotspotsForFile(configScopeId, filePath);

    assertThat(knownIssues).hasSize(2);
    assertThat(knownHotspots).hasSize(2);
    var knownIssue = knownIssues.get(0);
    assertThat(knownIssue.getRuleKey()).isEqualTo(issue1.getRuleKey());
    assertThat(knownIssue.getServerKey()).isEqualTo(issue1.getServerKey());
    assertThat(knownIssue.getMessage()).isEqualTo(issue1.getMessage());
    assertThat(knownIssue.getTextRangeWithHash()).isEqualTo(issue1.getTextRangeWithHash());
    assertThat(knownIssue.getLineWithHash().getNumber()).isEqualTo(issue1.getLineWithHash().getNumber());
    assertThat(knownIssue.getLineWithHash().getHash()).isEqualTo(issue1.getLineWithHash().getHash());
    var knownHotspot = knownHotspots.get(0);
    assertThat(knownHotspot.getRuleKey()).isEqualTo(hotspot1.getRuleKey());
    assertThat(knownHotspot.getServerKey()).isEqualTo(hotspot1.getServerKey());
    assertThat(knownHotspot.getMessage()).isEqualTo(hotspot1.getMessage());
    assertThat(knownHotspot.getTextRangeWithHash()).isEqualTo(hotspot1.getTextRangeWithHash());
    assertThat(knownHotspot.getLineWithHash().getNumber()).isEqualTo(hotspot1.getLineWithHash().getNumber());
    assertThat(knownHotspot.getLineWithHash().getHash()).isEqualTo(hotspot1.getLineWithHash().getHash());
  }

  @Test
  void should_allow_for_a_long_message(@TempDir Path temp) {
    var storageRoot = temp.resolve("storage");

    db = new SonarLintDatabase(storageRoot);
    var repo = new KnownFindingsRepository(db);
    var longMessage = "m".repeat(10000);
    var path = Path.of("path");
    repo.storeKnownIssues("configScope", path, List.of(new KnownFinding(UUID.randomUUID(), "serverKey", null, null, "rule:key", longMessage, Instant.now())));

    var issues = repo.loadIssuesForFile("configScope", path);

    assertThat(issues).hasSize(1);
    assertThat(issues.get(0).getMessage()).isEqualTo(longMessage);
  }

  @Test
  void should_store_and_load_lifecycle_values(@TempDir Path temp) {
    db = new SonarLintDatabase(temp.resolve("storage"));
    var repo = new KnownFindingsRepository(db);
    var path = Path.of("path");
    var finding = new KnownFinding(UUID.randomUUID(), "serverKey", null, null, "rule:key", "message", Instant.parse("2026-01-01T10:00:00Z"),
      Instant.parse("2026-02-03T04:05:06Z"), "blobId", true);

    repo.storeKnownIssues("configScope", path, List.of(finding));

    var loaded = repo.loadIssuesForFile("configScope", path);
    assertThat(loaded).usingRecursiveComparison().isEqualTo(List.of(finding));
  }

  @Test
  void should_load_default_lifecycle_values_for_a_finding_built_without_them(@TempDir Path temp) {
    db = new SonarLintDatabase(temp.resolve("storage"));
    var repo = new KnownFindingsRepository(db);
    var path = Path.of("path");
    var finding = new KnownFinding(UUID.randomUUID(), "serverKey", null, null, "rule:key", "message", Instant.parse("2026-01-01T10:00:00Z"));
    var expected = new KnownFinding(finding.getId(), "serverKey", null, null, "rule:key", "message", Instant.parse("2026-01-01T10:00:00Z"), null, null, false);

    repo.storeKnownIssues("configScope", path, List.of(finding));

    var loaded = repo.loadIssuesForFile("configScope", path);
    assertThat(loaded).usingRecursiveComparison().isEqualTo(List.of(expected));
  }

  @Test
  void should_overwrite_lifecycle_values_when_a_stored_finding_is_stored_again(@TempDir Path temp) {
    db = new SonarLintDatabase(temp.resolve("storage"));
    var repo = new KnownFindingsRepository(db);
    var path = Path.of("path");
    var id = UUID.randomUUID();
    var introductionDate = Instant.parse("2026-01-01T10:00:00Z");
    var fixed = new KnownFinding(id, "serverKey", null, null, "rule:key", "message", introductionDate, Instant.parse("2026-02-03T04:05:06Z"), "blobId", true);
    var active = new KnownFinding(id, "serverKey", null, null, "rule:key", "message", introductionDate, null, "otherBlobId", false);
    repo.storeKnownIssues("configScope", path, List.of(fixed));

    repo.storeKnownIssues("configScope", path, List.of(active));

    var loaded = repo.loadIssuesForFile("configScope", path);
    assertThat(loaded).usingRecursiveComparison().isEqualTo(List.of(active));
  }

  @Test
  void should_mark_only_the_given_findings_as_fixed(@TempDir Path temp) {
    db = new SonarLintDatabase(temp.resolve("storage"));
    var repo = new KnownFindingsRepository(db);
    var path = Path.of("path");
    var markedId = UUID.randomUUID();
    var otherId = UUID.randomUUID();
    repo.storeKnownIssues("configScope", path, List.of(findingWith(markedId, null, false), findingWith(otherId, null, false)));

    repo.markAsFixed(List.of(markedId), FIXED_AT);

    var loaded = repo.loadIssuesForFile("configScope", path);
    assertThat(loaded).usingRecursiveComparison().ignoringCollectionOrder()
      .isEqualTo(List.of(findingWith(markedId, FIXED_AT, false), findingWith(otherId, null, false)));
  }

  @Test
  void should_not_change_anything_when_marking_an_empty_list_as_fixed(@TempDir Path temp) {
    db = new SonarLintDatabase(temp.resolve("storage"));
    var repo = new KnownFindingsRepository(db);
    var path = Path.of("path");
    var id = UUID.randomUUID();
    repo.storeKnownIssues("configScope", path, List.of(findingWith(id, null, false)));

    repo.markAsFixed(List.of(), FIXED_AT);

    var loaded = repo.loadIssuesForFile("configScope", path);
    assertThat(loaded).usingRecursiveComparison().isEqualTo(List.of(findingWith(id, null, false)));
  }

  @Test
  void should_ignore_unknown_ids_and_still_mark_the_known_ones_as_fixed(@TempDir Path temp) {
    db = new SonarLintDatabase(temp.resolve("storage"));
    var repo = new KnownFindingsRepository(db);
    var path = Path.of("path");
    var knownId = UUID.randomUUID();
    repo.storeKnownIssues("configScope", path, List.of(findingWith(knownId, null, false)));

    repo.markAsFixed(List.of(UUID.randomUUID(), knownId), FIXED_AT);

    var loaded = repo.loadIssuesForFile("configScope", path);
    assertThat(loaded).usingRecursiveComparison().isEqualTo(List.of(findingWith(knownId, FIXED_AT, false)));
  }

  @Test
  void should_mark_raised_event_sent_only_for_the_given_findings(@TempDir Path temp) {
    db = new SonarLintDatabase(temp.resolve("storage"));
    var repo = new KnownFindingsRepository(db);
    var path = Path.of("path");
    var markedId = UUID.randomUUID();
    var otherId = UUID.randomUUID();
    repo.storeKnownIssues("configScope", path, List.of(findingWith(markedId, null, false), findingWith(otherId, null, false)));

    repo.markRaisedEventSent(List.of(markedId));

    var loaded = repo.loadIssuesForFile("configScope", path);
    assertThat(loaded).usingRecursiveComparison().ignoringCollectionOrder()
      .isEqualTo(List.of(findingWith(markedId, null, true), findingWith(otherId, null, false)));
  }

  @Test
  void should_not_change_anything_when_marking_raised_event_sent_for_an_empty_list(@TempDir Path temp) {
    db = new SonarLintDatabase(temp.resolve("storage"));
    var repo = new KnownFindingsRepository(db);
    var path = Path.of("path");
    var id = UUID.randomUUID();
    repo.storeKnownIssues("configScope", path, List.of(findingWith(id, null, false)));

    repo.markRaisedEventSent(List.of());

    var loaded = repo.loadIssuesForFile("configScope", path);
    assertThat(loaded).usingRecursiveComparison().isEqualTo(List.of(findingWith(id, null, false)));
  }

  @Test
  void should_ignore_unknown_ids_and_still_mark_raised_event_sent_for_the_known_ones(@TempDir Path temp) {
    db = new SonarLintDatabase(temp.resolve("storage"));
    var repo = new KnownFindingsRepository(db);
    var path = Path.of("path");
    var knownId = UUID.randomUUID();
    repo.storeKnownIssues("configScope", path, List.of(findingWith(knownId, null, false)));

    repo.markRaisedEventSent(List.of(UUID.randomUUID(), knownId));

    var loaded = repo.loadIssuesForFile("configScope", path);
    assertThat(loaded).usingRecursiveComparison().isEqualTo(List.of(findingWith(knownId, null, true)));
  }

  private static KnownFinding findingWith(UUID id, Instant fixedAt, boolean raisedEventSent) {
    return new KnownFinding(id, "serverKey", null, null, "rule:key", "message", Instant.parse("2026-01-01T10:00:00Z"), fixedAt, null, raisedEventSent);
  }

}

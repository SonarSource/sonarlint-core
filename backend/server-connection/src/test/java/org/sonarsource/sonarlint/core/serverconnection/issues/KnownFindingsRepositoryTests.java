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
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;
import org.sonarsource.sonarlint.core.commons.KnownFinding;
import org.sonarsource.sonarlint.core.commons.LineWithHash;
import org.sonarsource.sonarlint.core.commons.api.TextRangeWithHash;
import org.sonarsource.sonarlint.core.commons.log.SonarLintLogTester;
import org.sonarsource.sonarlint.core.commons.storage.SonarLintDatabase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class KnownFindingsRepositoryTests {

  @RegisterExtension
  static SonarLintLogTester logTester = new SonarLintLogTester();
  private static final Instant INTRODUCTION_DATE = Instant.parse("2026-01-01T10:00:00Z");
  private static final Instant FIXED_AT = Instant.parse("2026-02-03T04:05:06Z");
  private static final int TOO_MANY_IDS_FOR_ONE_STATEMENT = 100_000;
  private SonarLintDatabase db;
  private KnownFindingsRepository repo;

  @BeforeEach
  void prepare(@TempDir Path temp) {
    db = new SonarLintDatabase(temp.resolve("storage"));
    repo = new KnownFindingsRepository(db);
  }

  @AfterEach
  void shutdown() {
    db.shutdown();
  }

  @Test
  void testKnownFindingsRepository() {
    var filePath = Path.of("/file/path");
    var configScopeId = "configScopeId";
    var issues = new ArrayList<KnownFinding>();
    var issueUuid1 = UUID.randomUUID();
    var issueIntroDate1 = Instant.now();
    var issue1 = KnownFinding.forStorage(issueUuid1, "test-message", new TextRangeWithHash(1, 2, 3, 4, "hash1"),
      new LineWithHash(1, "hash"), "test-issue-rule-1", "Test issue message 1", issueIntroDate1, null);
    issues.add(issue1);
    var issueUuid2 = UUID.randomUUID();
    var issueIntroDate2 = Instant.now();
    var issue2 = KnownFinding.forStorage(issueUuid2, "test-message", new TextRangeWithHash(5, 6, 7, 8, "hash2"),
      new LineWithHash(1, "hash"), "test-issue-rule-2", "Test issue message 2", issueIntroDate2, null);
    issues.add(issue2);
    var hotspots = new ArrayList<KnownFinding>();
    var hotspotUuid1 = UUID.randomUUID();
    var hotspotIntroDate1 = Instant.now();
    var hotspot1 = KnownFinding.forStorage(hotspotUuid1, "test-message", new TextRangeWithHash(1, 2, 3, 4, "hash1"),
      new LineWithHash(1, "hash"), "test-hotspot-rule-1", "Test hotspot message 1", hotspotIntroDate1, null);
    hotspots.add(hotspot1);
    var hotspotUuid2 = UUID.randomUUID();
    var hotspotIntroDate2 = Instant.now();
    var hotspot2 = KnownFinding.forStorage(hotspotUuid2, "test-message", new TextRangeWithHash(5, 6, 7, 8, "hash2"),
      new LineWithHash(1, "hash"), "test-hotspot-rule-2", "Test hotspot message 2", hotspotIntroDate2, null);
    hotspots.add(hotspot2);

    repo.storeKnownIssues(configScopeId, filePath, issues);
    repo.storeKnownSecurityHotspots(configScopeId, filePath, hotspots);

    var knownIssues = repo.loadIssuesForFile(configScopeId, filePath, Instant.EPOCH);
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
  void should_allow_for_a_long_message() {
    var longMessage = "m".repeat(10000);
    var path = Path.of("path");
    repo.storeKnownIssues("configScope", path, List.of(KnownFinding.forStorage(UUID.randomUUID(), "serverKey", null, null, "rule:key", longMessage, Instant.now(), null)));

    var issues = repo.loadIssuesForFile("configScope", path, Instant.EPOCH);

    assertThat(issues).hasSize(1);
    assertThat(issues.get(0).getMessage()).isEqualTo(longMessage);
  }

  @Test
  void should_load_active_issues_and_issues_fixed_on_or_after_the_cutoff() {
    var path = Path.of("file.py");
    var active = newFinding(UUID.randomUUID());
    var atCutoff = newFinding(UUID.randomUUID());
    var expired = newFinding(UUID.randomUUID());
    repo.storeKnownIssues("configScope", path, List.of(active, atCutoff, expired));
    repo.markAsFixed(List.of(atCutoff.getId()), FIXED_AT);
    repo.markAsFixed(List.of(expired.getId()), FIXED_AT.minusSeconds(1));

    assertThat(repo.loadIssuesForFile("configScope", path, FIXED_AT))
      .extracting(KnownFinding::getId)
      .containsExactlyInAnyOrder(active.getId(), atCutoff.getId());
  }

  @Test
  void should_purge_only_issues_fixed_before_the_cutoff() {
    var path = Path.of("file.py");
    var active = newFinding(UUID.randomUUID());
    var atCutoff = newFinding(UUID.randomUUID());
    var expired = newFinding(UUID.randomUUID());
    var hotspot = newFinding(UUID.randomUUID());
    repo.storeKnownIssues("configScope", path, List.of(active, atCutoff, expired));
    repo.storeKnownSecurityHotspots("configScope", path, List.of(hotspot));
    repo.markAsFixed(List.of(atCutoff.getId()), FIXED_AT);
    repo.markAsFixed(List.of(expired.getId(), hotspot.getId()), FIXED_AT.minusSeconds(1));

    repo.purgeIssuesFixedBefore(FIXED_AT);

    assertThat(repo.loadIssuesForFile("configScope", path, Instant.EPOCH))
      .extracting(KnownFinding::getId)
      .containsExactlyInAnyOrder(active.getId(), atCutoff.getId());
    assertThat(repo.loadSecurityHotspotsForFile("configScope", path))
      .extracting(KnownFinding::getId)
      .containsExactly(hotspot.getId());
  }

  @Test
  void should_store_and_load_lifecycle_values() {
    var path = Path.of("path");
    var id = UUID.randomUUID();
    var expected = KnownFinding.fromStorage(id, "serverKey", null, null, "rule:key", "message", INTRODUCTION_DATE, FIXED_AT, "blobId", true);
    repo.storeKnownIssues("configScope", path, List.of(newFinding(id, "blobId")));
    repo.markAsFixed(List.of(id), FIXED_AT);
    repo.markRaisedEventSent(List.of(id));

    var loaded = repo.loadIssuesForFile("configScope", path, Instant.EPOCH);

    assertThat(loaded).usingRecursiveComparison().isEqualTo(List.of(expected));
  }

  @Test
  void should_load_default_lifecycle_values_for_a_newly_stored_finding() {
    var path = Path.of("path");
    var id = UUID.randomUUID();
    var expected = KnownFinding.fromStorage(id, "serverKey", null, null, "rule:key", "message", INTRODUCTION_DATE, null, null, false);

    repo.storeKnownIssues("configScope", path, List.of(newFinding(id)));

    var loaded = repo.loadIssuesForFile("configScope", path, Instant.EPOCH);
    assertThat(loaded).usingRecursiveComparison().isEqualTo(List.of(expected));
  }

  @Test
  void should_clear_fixed_at_and_overwrite_blob_id_but_keep_raised_event_sent_when_a_stored_finding_is_stored_again() {
    var path = Path.of("path");
    var id = UUID.randomUUID();
    var expected = KnownFinding.fromStorage(id, "serverKey", null, null, "rule:key", "message", INTRODUCTION_DATE, null, "otherBlobId", true);
    repo.storeKnownIssues("configScope", path, List.of(newFinding(id, "blobId")));
    repo.markAsFixed(List.of(id), FIXED_AT);
    repo.markRaisedEventSent(List.of(id));

    repo.storeKnownIssues("configScope", path, List.of(newFinding(id, "otherBlobId")));

    var loaded = repo.loadIssuesForFile("configScope", path, Instant.EPOCH);
    assertThat(loaded).usingRecursiveComparison().isEqualTo(List.of(expected));
  }

  @Test
  void should_mark_only_the_given_findings_as_fixed() {
    var path = Path.of("path");
    var markedId = UUID.randomUUID();
    var otherId = UUID.randomUUID();
    repo.storeKnownIssues("configScope", path, List.of(newFinding(markedId), newFinding(otherId)));

    repo.markAsFixed(List.of(markedId), FIXED_AT);

    var loaded = repo.loadIssuesForFile("configScope", path, Instant.EPOCH);
    assertThat(loaded).usingRecursiveComparison().ignoringCollectionOrder()
      .isEqualTo(List.of(findingWith(markedId, FIXED_AT, false), findingWith(otherId, null, false)));
  }

  @Test
  void should_keep_the_original_fixed_at_when_marking_an_already_fixed_finding_as_fixed() {
    var path = Path.of("path");
    var id = UUID.randomUUID();
    repo.storeKnownIssues("configScope", path, List.of(newFinding(id)));
    repo.markAsFixed(List.of(id), FIXED_AT);

    repo.markAsFixed(List.of(id), FIXED_AT.plusSeconds(3600));

    var loaded = repo.loadIssuesForFile("configScope", path, Instant.EPOCH);
    assertThat(loaded).usingRecursiveComparison().isEqualTo(List.of(findingWith(id, FIXED_AT, false)));
  }

  @Test
  void should_return_only_the_findings_that_changed_when_marking_as_fixed() {
    var path = Path.of("path");
    var activeId = UUID.randomUUID();
    var alreadyFixedId = UUID.randomUUID();
    var laterFixedAt = FIXED_AT.plusSeconds(3600);
    var expected = List.of(findingWith(activeId, laterFixedAt, false));
    repo.storeKnownIssues("configScope", path, List.of(newFinding(activeId), newFinding(alreadyFixedId)));
    repo.markAsFixed(List.of(alreadyFixedId), FIXED_AT);

    var updated = repo.markAsFixed(List.of(activeId, alreadyFixedId, UUID.randomUUID()), laterFixedAt);

    assertThat(updated).usingRecursiveComparison().isEqualTo(expected);
  }

  @Test
  void should_return_current_raised_event_sent_flag_when_marking_as_fixed() {
    var path = Path.of("path");
    var id = UUID.randomUUID();
    var expected = List.of(findingWith(id, FIXED_AT, true));
    repo.storeKnownIssues("configScope", path, List.of(newFinding(id)));
    repo.markRaisedEventSent(List.of(id));

    var updated = repo.markAsFixed(List.of(id), FIXED_AT);

    assertThat(updated).usingRecursiveComparison().isEqualTo(expected);
  }

  @Test
  void should_return_empty_when_marking_an_empty_list_as_fixed() {
    assertThat(repo.markAsFixed(List.of(), FIXED_AT)).isEmpty();
  }

  @Test
  void should_not_change_anything_when_marking_an_empty_list_as_fixed() {
    var path = Path.of("path");
    var id = UUID.randomUUID();
    repo.storeKnownIssues("configScope", path, List.of(newFinding(id)));

    repo.markAsFixed(List.of(), FIXED_AT);

    var loaded = repo.loadIssuesForFile("configScope", path, Instant.EPOCH);
    assertThat(loaded).usingRecursiveComparison().isEqualTo(List.of(findingWith(id, null, false)));
  }

  @Test
  void should_ignore_unknown_ids_and_still_mark_the_known_ones_as_fixed() {
    var path = Path.of("path");
    var knownId = UUID.randomUUID();
    repo.storeKnownIssues("configScope", path, List.of(newFinding(knownId)));

    repo.markAsFixed(List.of(UUID.randomUUID(), knownId), FIXED_AT);

    var loaded = repo.loadIssuesForFile("configScope", path, Instant.EPOCH);
    assertThat(loaded).usingRecursiveComparison().isEqualTo(List.of(findingWith(knownId, FIXED_AT, false)));
  }

  @Test
  void should_mark_raised_event_sent_only_for_the_given_findings() {
    var path = Path.of("path");
    var markedId = UUID.randomUUID();
    var otherId = UUID.randomUUID();
    repo.storeKnownIssues("configScope", path, List.of(newFinding(markedId), newFinding(otherId)));

    repo.markRaisedEventSent(List.of(markedId));

    var loaded = repo.loadIssuesForFile("configScope", path, Instant.EPOCH);
    assertThat(loaded).usingRecursiveComparison().ignoringCollectionOrder()
      .isEqualTo(List.of(findingWith(markedId, null, true), findingWith(otherId, null, false)));
  }

  @Test
  void should_not_change_anything_when_marking_raised_event_sent_for_an_empty_list() {
    var path = Path.of("path");
    var id = UUID.randomUUID();
    repo.storeKnownIssues("configScope", path, List.of(newFinding(id)));

    repo.markRaisedEventSent(List.of());

    var loaded = repo.loadIssuesForFile("configScope", path, Instant.EPOCH);
    assertThat(loaded).usingRecursiveComparison().isEqualTo(List.of(findingWith(id, null, false)));
  }

  @Test
  void should_ignore_unknown_ids_and_still_mark_raised_event_sent_for_the_known_ones() {
    var path = Path.of("path");
    var knownId = UUID.randomUUID();
    repo.storeKnownIssues("configScope", path, List.of(newFinding(knownId)));

    repo.markRaisedEventSent(List.of(UUID.randomUUID(), knownId));

    var loaded = repo.loadIssuesForFile("configScope", path, Instant.EPOCH);
    assertThat(loaded).usingRecursiveComparison().isEqualTo(List.of(findingWith(knownId, null, true)));
  }

  @Test
  void should_mark_as_fixed_across_chunks_when_there_are_too_many_ids_for_one_statement() {
    var path = Path.of("path");
    var firstId = UUID.randomUUID();
    var lastId = UUID.randomUUID();
    var expected = List.of(findingWith(firstId, FIXED_AT, false), findingWith(lastId, FIXED_AT, false));
    repo.storeKnownIssues("configScope", path, List.of(newFinding(firstId), newFinding(lastId)));

    var updated = repo.markAsFixed(idsAround(firstId, lastId), FIXED_AT);

    assertThat(updated).usingRecursiveComparison().ignoringCollectionOrder().isEqualTo(expected);
    var loaded = repo.loadIssuesForFile("configScope", path, Instant.EPOCH);
    assertThat(loaded).usingRecursiveComparison().ignoringCollectionOrder().isEqualTo(expected);
  }

  @Test
  void should_mark_raised_event_sent_across_chunks_when_there_are_too_many_ids_for_one_statement() {
    var path = Path.of("path");
    var firstId = UUID.randomUUID();
    var lastId = UUID.randomUUID();
    repo.storeKnownIssues("configScope", path, List.of(newFinding(firstId), newFinding(lastId)));

    repo.markRaisedEventSent(idsAround(firstId, lastId));

    var loaded = repo.loadIssuesForFile("configScope", path, Instant.EPOCH);
    assertThat(loaded).usingRecursiveComparison().ignoringCollectionOrder()
      .isEqualTo(List.of(findingWith(firstId, null, true), findingWith(lastId, null, true)));
  }

  @Test
  void should_apply_every_write_of_a_transaction_and_return_its_result() {
    var path = Path.of("path");
    var issueId = UUID.randomUUID();
    var hotspotId = UUID.randomUUID();
    var expectedFixed = List.of(findingWith(issueId, FIXED_AT, false));
    repo.storeKnownIssues("configScope", path, List.of(newFinding(issueId)));

    var fixed = repo.inTransactionResult(tx -> storeHotspotAndMarkAsFixed(tx, path, hotspotId, issueId));

    assertThat(fixed).usingRecursiveComparison().isEqualTo(expectedFixed);
    assertThat(repo.loadIssuesForFile("configScope", path, Instant.EPOCH)).usingRecursiveComparison().isEqualTo(expectedFixed);
    assertThat(repo.loadSecurityHotspotsForFile("configScope", path)).usingRecursiveComparison().isEqualTo(List.of(findingWith(hotspotId, null, false)));
  }

  @Test
  void should_roll_back_every_write_of_a_transaction_when_it_fails() {
    var path = Path.of("path");
    var alreadyKnownId = UUID.randomUUID();
    var newId = UUID.randomUUID();
    repo.storeKnownIssues("configScope", path, List.of(newFinding(alreadyKnownId)));

    assertThatThrownBy(() -> repo.inTransaction(tx -> markAsFixedStoreAndFail(tx, path, alreadyKnownId, newId)))
      .isInstanceOf(IllegalStateException.class);

    assertThat(repo.loadIssuesForFile("configScope", path, Instant.EPOCH)).usingRecursiveComparison().isEqualTo(List.of(findingWith(alreadyKnownId, null, false)));
  }

  @Test
  void should_find_active_issue_by_server_key() {
    var path = Path.of("path");
    var id = UUID.randomUUID();
    var expected = Optional.of(findingWith(id, null, true));
    repo.storeKnownIssues("configScope", path, List.of(newFinding(id)));
    repo.markRaisedEventSent(List.of(id));

    var found = repo.findActiveIssueByServerKey("configScope", "serverKey");

    assertThat(found).usingRecursiveComparison().isEqualTo(expected);
  }

  @Test
  void should_return_empty_when_no_issue_matches_server_key() {
    repo.storeKnownIssues("configScope", Path.of("path"), List.of(newFinding(UUID.randomUUID())));

    var found = repo.findActiveIssueByServerKey("configScope", "unknownServerKey");

    assertThat(found).isEmpty();
  }

  @Test
  void should_return_empty_when_active_issue_is_in_another_configuration_scope() {
    repo.storeKnownIssues("otherScope", Path.of("path"), List.of(newFinding(UUID.randomUUID())));

    var found = repo.findActiveIssueByServerKey("configScope", "serverKey");

    assertThat(found).isEmpty();
  }

  @Test
  void should_ignore_security_hotspots_when_finding_active_issue_by_server_key() {
    repo.storeKnownSecurityHotspots("configScope", Path.of("path"), List.of(newFinding(UUID.randomUUID())));

    var found = repo.findActiveIssueByServerKey("configScope", "serverKey");

    assertThat(found).isEmpty();
  }

  @Test
  void should_ignore_fixed_issues_when_finding_active_issue_by_server_key() {
    var id = UUID.randomUUID();
    repo.storeKnownIssues("configScope", Path.of("path"), List.of(newFinding(id)));
    repo.markAsFixed(List.of(id), FIXED_AT);

    var found = repo.findActiveIssueByServerKey("configScope", "serverKey");

    assertThat(found).isEmpty();
  }

  @Test
  void should_select_smallest_id_deterministically_when_multiple_active_rows_share_server_key() {
    var smallerId = UUID.fromString("00000000-0000-0000-0000-000000000001");
    var largerId = UUID.fromString("00000000-0000-0000-0000-000000000002");
    var expected = Optional.of(findingWith(smallerId, null, false));
    repo.storeKnownIssues("configScope", Path.of("path-b"), List.of(newFinding(largerId)));
    repo.storeKnownIssues("configScope", Path.of("path-a"), List.of(newFinding(smallerId)));

    var found = repo.findActiveIssueByServerKey("configScope", "serverKey");

    assertThat(found).usingRecursiveComparison().isEqualTo(expected);
  }

  @Test
  void should_find_active_local_only_issues_by_ids() {
    var path = Path.of("path");
    var announcedId = UUID.randomUUID();
    var unannouncedId = UUID.randomUUID();
    var expected = List.of(localOnlyFindingWith(announcedId, null, true), localOnlyFindingWith(unannouncedId, null, false));
    repo.storeKnownIssues("configScope", path, List.of(newLocalOnlyFinding(announcedId), newLocalOnlyFinding(unannouncedId)));
    repo.markRaisedEventSent(List.of(announcedId));

    var found = repo.findActiveLocalOnlyIssuesByIds("configScope", List.of(announcedId, unannouncedId));

    assertThat(found).usingRecursiveComparison().ignoringCollectionOrder().isEqualTo(expected);
  }

  @Test
  void should_return_empty_when_finding_active_local_only_issues_for_empty_ids() {
    repo.storeKnownIssues("configScope", Path.of("path"), List.of(newLocalOnlyFinding(UUID.randomUUID())));

    var found = repo.findActiveLocalOnlyIssuesByIds("configScope", List.of());

    assertThat(found).isEmpty();
  }

  @Test
  void should_return_empty_when_no_local_only_issue_matches_ids() {
    repo.storeKnownIssues("configScope", Path.of("path"), List.of(newLocalOnlyFinding(UUID.randomUUID())));

    var found = repo.findActiveLocalOnlyIssuesByIds("configScope", List.of(UUID.randomUUID()));

    assertThat(found).isEmpty();
  }

  @Test
  void should_ignore_local_only_issues_in_another_configuration_scope() {
    var id = UUID.randomUUID();
    repo.storeKnownIssues("otherScope", Path.of("path"), List.of(newLocalOnlyFinding(id)));

    var found = repo.findActiveLocalOnlyIssuesByIds("configScope", List.of(id));

    assertThat(found).isEmpty();
  }

  @Test
  void should_ignore_security_hotspots_when_finding_active_local_only_issues_by_ids() {
    var id = UUID.randomUUID();
    repo.storeKnownSecurityHotspots("configScope", Path.of("path"), List.of(newLocalOnlyFinding(id)));

    var found = repo.findActiveLocalOnlyIssuesByIds("configScope", List.of(id));

    assertThat(found).isEmpty();
  }

  @Test
  void should_ignore_fixed_issues_when_finding_active_local_only_issues_by_ids() {
    var id = UUID.randomUUID();
    repo.storeKnownIssues("configScope", Path.of("path"), List.of(newLocalOnlyFinding(id)));
    repo.markAsFixed(List.of(id), FIXED_AT);

    var found = repo.findActiveLocalOnlyIssuesByIds("configScope", List.of(id));

    assertThat(found).isEmpty();
  }

  @Test
  void should_ignore_server_matched_issues_when_finding_active_local_only_issues_by_ids() {
    var id = UUID.randomUUID();
    repo.storeKnownIssues("configScope", Path.of("path"), List.of(newFinding(id)));

    var found = repo.findActiveLocalOnlyIssuesByIds("configScope", List.of(id));

    assertThat(found).isEmpty();
  }

  @Test
  void should_return_only_matching_active_local_only_issues_when_mixed_with_unknown_ids() {
    var knownId = UUID.randomUUID();
    var expected = List.of(localOnlyFindingWith(knownId, null, false));
    repo.storeKnownIssues("configScope", Path.of("path"), List.of(newLocalOnlyFinding(knownId)));

    var found = repo.findActiveLocalOnlyIssuesByIds("configScope", List.of(UUID.randomUUID(), knownId));

    assertThat(found).usingRecursiveComparison().isEqualTo(expected);
  }

  @Test
  void should_find_active_local_only_issues_across_chunks_when_there_are_too_many_ids_for_one_statement() {
    var path = Path.of("path");
    var firstId = UUID.randomUUID();
    var lastId = UUID.randomUUID();
    var expected = List.of(localOnlyFindingWith(firstId, null, false), localOnlyFindingWith(lastId, null, false));
    repo.storeKnownIssues("configScope", path, List.of(newLocalOnlyFinding(firstId), newLocalOnlyFinding(lastId)));

    var found = repo.findActiveLocalOnlyIssuesByIds("configScope", idsAround(firstId, lastId));

    assertThat(found).usingRecursiveComparison().ignoringCollectionOrder().isEqualTo(expected);
  }

  private static List<KnownFinding> storeHotspotAndMarkAsFixed(KnownFindingsTransaction tx, Path path, UUID hotspotId, UUID issueId) {
    tx.storeKnownSecurityHotspots("configScope", path, List.of(newFinding(hotspotId)));
    return tx.markAsFixed(List.of(issueId), FIXED_AT);
  }

  private static void markAsFixedStoreAndFail(KnownFindingsTransaction tx, Path path, UUID toMarkAsFixed, UUID toStore) {
    tx.markAsFixed(List.of(toMarkAsFixed), FIXED_AT);
    tx.storeKnownIssues("configScope", path, List.of(newFinding(toStore)));
    throw new IllegalStateException("failure after writes");
  }

  private static List<UUID> idsAround(UUID first, UUID last) {
    var ids = new ArrayList<UUID>();
    ids.add(first);
    Stream.generate(UUID::randomUUID).limit(TOO_MANY_IDS_FOR_ONE_STATEMENT).forEach(ids::add);
    ids.add(last);
    return ids;
  }

  private static KnownFinding newFinding(UUID id) {
    return newFinding(id, null);
  }

  private static KnownFinding newFinding(UUID id, String lastSeenBlobId) {
    return KnownFinding.forStorage(id, "serverKey", null, null, "rule:key", "message", INTRODUCTION_DATE, lastSeenBlobId);
  }

  private static KnownFinding findingWith(UUID id, Instant fixedAt, boolean raisedEventSent) {
    return KnownFinding.fromStorage(id, "serverKey", null, null, "rule:key", "message", INTRODUCTION_DATE, fixedAt, null, raisedEventSent);
  }

  private static KnownFinding newLocalOnlyFinding(UUID id) {
    return KnownFinding.forStorage(id, null, null, null, "rule:key", "message", INTRODUCTION_DATE, null);
  }

  private static KnownFinding localOnlyFindingWith(UUID id, Instant fixedAt, boolean raisedEventSent) {
    return KnownFinding.fromStorage(id, null, null, null, "rule:key", "message", INTRODUCTION_DATE, fixedAt, null, raisedEventSent);
  }

}

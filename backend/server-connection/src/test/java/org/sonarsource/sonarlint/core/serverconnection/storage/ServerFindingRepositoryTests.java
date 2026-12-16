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
package org.sonarsource.sonarlint.core.serverconnection.storage;

import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import javax.annotation.Nullable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.jooq.DSLContext;
import org.jooq.TransactionContext;
import org.jooq.TransactionProvider;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;
import org.sonarsource.sonarlint.core.commons.HotspotReviewStatus;
import org.sonarsource.sonarlint.core.commons.IssueSeverity;
import org.sonarsource.sonarlint.core.commons.IssueStatus;
import org.sonarsource.sonarlint.core.commons.RuleType;
import org.sonarsource.sonarlint.core.commons.VulnerabilityProbability;
import org.sonarsource.sonarlint.core.commons.api.SonarLanguage;
import org.sonarsource.sonarlint.core.commons.api.TextRange;
import org.sonarsource.sonarlint.core.commons.api.TextRangeWithHash;
import org.sonarsource.sonarlint.core.commons.log.SonarLintLogTester;
import org.sonarsource.sonarlint.core.commons.storage.SonarLintDatabase;
import org.sonarsource.sonarlint.core.serverapi.hotspot.ServerHotspot;
import org.sonarsource.sonarlint.core.serverconnection.issues.LineLevelServerIssue;
import org.sonarsource.sonarlint.core.serverconnection.issues.RangeLevelServerIssue;
import org.sonarsource.sonarlint.core.serverconnection.issues.ServerDependencyRisk;
import org.sonarsource.sonarlint.core.serverconnection.issues.ServerIssue;
import org.sonarsource.sonarlint.core.serverconnection.issues.ServerTaintIssue;

import static org.assertj.core.api.AssertionsForInterfaceTypes.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ServerFindingRepositoryTests {

  private static final long INSTANT_TOLERANCE_MS = 1500;

  @RegisterExtension
  static SonarLintLogTester logTester = new SonarLintLogTester();

  @TempDir
  Path tempDir;

  private ServerFindingRepository repo;
  private String branch;
  private Path filePath;
  private SonarLintDatabase db;

  @BeforeEach
  void setUp() {
    var storageRoot = tempDir.resolve("storage");
    db = new SonarLintDatabase(storageRoot);
    repo = new ServerFindingRepository(db.dsl(), "conn-1", "project-1");
    branch = "main";
    filePath = Path.of("/file/path");
  }

  @AfterEach
  void tearDown() {
    if (repo != null) {
      db.shutdown();
    }
  }

  @Test
  void hasHotspots_is_true_for_a_branch_with_a_stored_hotspot_whatever_its_status() {
    assertThat(repo.hasHotspots(branch)).isFalse();

    repo.replaceAllIssuesOfFile(branch, filePath, List.of(rangeIssue("ISSUE_KEY", filePath, new TextRangeWithHash(1, 10, 1, 20, "hash"))));
    assertThat(repo.hasHotspots(branch)).isFalse();

    repo.replaceAllHotspotsOfFile(branch, filePath,
      List.of(hotspot("HOTSPOT_KEY_1", filePath, 1, HotspotReviewStatus.SAFE, VulnerabilityProbability.MEDIUM, null)));

    assertThat(repo.hasHotspots(branch)).isTrue();
    assertThat(repo.hasHotspots("other-branch")).isFalse();
    assertThat(new ServerFindingRepository(db.dsl(), "conn-1", "other-project").hasHotspots(branch)).isFalse();
    assertThat(new ServerFindingRepository(db.dsl(), "other-conn", "project-1").hasHotspots(branch)).isFalse();
  }

  @Test
  void hotspots_replace_load_get_change_update_delete() {
    var h1 = hotspot("HOTSPOT_KEY_1", filePath, 1, HotspotReviewStatus.TO_REVIEW, VulnerabilityProbability.MEDIUM, null);
    var h2 = hotspot("HOTSPOT_KEY_2", filePath, 2, HotspotReviewStatus.TO_REVIEW, VulnerabilityProbability.HIGH, "john.doe");

    repo.replaceAllHotspotsOfFile(branch, filePath, List.of(h1, h2));

    var loaded = repo.loadHotspots(branch, filePath);
    assertThat(loaded).hasSize(2);
    var loadedH1 = loaded.stream().filter(h -> h.getKey().equals(h1.getKey())).findFirst().orElseThrow();
    var loadedH2 = loaded.stream().filter(h -> h.getKey().equals(h2.getKey())).findFirst().orElseThrow();
    assertHotspotEquals(h1, loadedH1);
    assertHotspotEquals(h2, loadedH2);

    var fetched = repo.getHotspot("HOTSPOT_KEY_2");
    assertThat(fetched).isNotNull();
    assertHotspotEquals(h2, fetched);

    assertThat(repo.changeHotspotStatus("HOTSPOT_KEY_1", HotspotReviewStatus.SAFE)).isTrue();
    var afterStatus = repo.getHotspot("HOTSPOT_KEY_1");
    var expectedAfterStatus = new ServerHotspot(h1.getId(), h1.getKey(), h1.getRuleKey(), h1.getMessage(), h1.getFilePath(), h1.getTextRange(), h1.getCreationDate(),
      HotspotReviewStatus.SAFE, h1.getVulnerabilityProbability(), h1.getAssignee());
    assertHotspotEquals(expectedAfterStatus, afterStatus);

    repo.updateHotspot("HOTSPOT_KEY_2", hs -> { /* no-op */ });
    var afterUpdate = repo.getHotspot("HOTSPOT_KEY_2");
    assertHotspotEquals(h2, afterUpdate);

    repo.deleteHotspot("HOTSPOT_KEY_1");
    assertThat(repo.getHotspot("HOTSPOT_KEY_1")).isNull();
  }

  @Test
  void hotspots_replace_for_branch_load_get_change_update_delete() {
    var h1 = hotspot("HOTSPOT_KEY_1", filePath, 1, HotspotReviewStatus.TO_REVIEW, VulnerabilityProbability.MEDIUM, null);
    var h2 = hotspot("HOTSPOT_KEY_2", filePath, 2, HotspotReviewStatus.TO_REVIEW, VulnerabilityProbability.HIGH, "john.doe");

    repo.replaceAllHotspotsOfBranch(branch, List.of(h1, h2), Set.of());

    var loaded = repo.loadHotspots(branch, filePath);
    assertThat(loaded).hasSize(2);
    var loadedH1 = loaded.stream().filter(h -> h.getKey().equals(h1.getKey())).findFirst().orElseThrow();
    var loadedH2 = loaded.stream().filter(h -> h.getKey().equals(h2.getKey())).findFirst().orElseThrow();
    assertHotspotEquals(h1, loadedH1);
    assertHotspotEquals(h2, loadedH2);

    var fetched = repo.getHotspot("HOTSPOT_KEY_2");
    assertThat(fetched).isNotNull();
    assertHotspotEquals(h2, fetched);

    assertThat(repo.changeHotspotStatus("HOTSPOT_KEY_1", HotspotReviewStatus.SAFE)).isTrue();
    var afterStatus = repo.getHotspot("HOTSPOT_KEY_1");
    var expectedAfterStatus = new ServerHotspot(h1.getId(), h1.getKey(), h1.getRuleKey(), h1.getMessage(), h1.getFilePath(), h1.getTextRange(), h1.getCreationDate(),
      HotspotReviewStatus.SAFE, h1.getVulnerabilityProbability(), h1.getAssignee());
    assertHotspotEquals(expectedAfterStatus, afterStatus);

    repo.updateHotspot("HOTSPOT_KEY_2", hs -> { /* no-op */ });
    var afterUpdate = repo.getHotspot("HOTSPOT_KEY_2");
    assertHotspotEquals(h2, afterUpdate);

    repo.deleteHotspot("HOTSPOT_KEY_1");
    assertThat(repo.getHotspot("HOTSPOT_KEY_1")).isNull();
  }

  @Test
  void hotspot_update_and_delete_ignore_hotspots_of_other_connection_and_project() {
    var otherConnection = new ServerFindingRepository(db.dsl(), "conn-2", "project-1");
    var otherProject = new ServerFindingRepository(db.dsl(), "conn-1", "project-2");
    otherConnection.replaceAllHotspotsOfFile(branch, filePath, List.of(hotspot("KEY_OF_OTHER_CONNECTION", filePath, 1, HotspotReviewStatus.TO_REVIEW, VulnerabilityProbability.MEDIUM, null)));
    otherProject.replaceAllHotspotsOfFile(branch, filePath, List.of(hotspot("KEY_OF_OTHER_PROJECT", filePath, 1, HotspotReviewStatus.TO_REVIEW, VulnerabilityProbability.MEDIUM, null)));

    repo.updateHotspot("KEY_OF_OTHER_CONNECTION", hs -> hs.setStatus(HotspotReviewStatus.SAFE));
    repo.updateHotspot("KEY_OF_OTHER_PROJECT", hs -> hs.setStatus(HotspotReviewStatus.SAFE));
    repo.deleteHotspot("KEY_OF_OTHER_CONNECTION");
    repo.deleteHotspot("KEY_OF_OTHER_PROJECT");

    assertThat(otherConnection.getHotspot("KEY_OF_OTHER_CONNECTION")).isNotNull()
      .extracting(ServerHotspot::getStatus).isEqualTo(HotspotReviewStatus.TO_REVIEW);
    assertThat(otherProject.getHotspot("KEY_OF_OTHER_PROJECT")).isNotNull()
      .extracting(ServerHotspot::getStatus).isEqualTo(HotspotReviewStatus.TO_REVIEW);
  }

  @Test
  void server_dependency_risk() {
    var serverDependencyRisk1 = dependencyRisk();

    repo.replaceAllDependencyRisksOfBranch(branch, List.of(serverDependencyRisk1));

    var serverDependencyRisks = repo.loadDependencyRisks(branch);

    assertThat(serverDependencyRisks).hasSize(1);
    assertThat(serverDependencyRisks.get(0)).isEqualTo(serverDependencyRisk1);
  }

  @Test
  void issues_update() {
    var issueKey = "ISSUE_KEY";
    var file = Path.of("/file/path");
    var issue = rangeIssue(issueKey, file, new TextRangeWithHash(1, 10, 1, 20, "hash"));

    repo.replaceAllIssuesOfFile(branch, file, List.of(issue));
    var loadedIssue = repo.getIssue(issueKey);
    assertRangeIssueEquals(issue, (RangeLevelServerIssue) loadedIssue);

    repo.updateIssue(issueKey, issueToUpdate -> issueToUpdate.setUserSeverity(IssueSeverity.MAJOR));
    loadedIssue = repo.getIssue(issueKey);
    assertThat(loadedIssue.getUserSeverity()).isEqualTo(IssueSeverity.MAJOR);
  }

  @Test
  void replace_all_issues_of_branch() {
    var issueKey = "ISSUE_KEY";
    var file = Path.of("/file/path");
    var issue = rangeIssue(issueKey, file, new TextRangeWithHash(1, 10, 1, 20, "hash"));

    repo.replaceAllIssuesOfBranch(branch, List.of(issue), Set.of());

    var loadedIssue = repo.getIssue(issueKey);
    assertRangeIssueEquals(issue, (RangeLevelServerIssue) loadedIssue);
  }

  @Test
  void was_ever_updated() {
    var issueKey = "ISSUE_KEY";
    var file = Path.of("/file/path");
    var issue = rangeIssue(issueKey, file, new TextRangeWithHash(1, 10, 1, 20, "hash"));

    repo.replaceAllIssuesOfBranch(branch, List.of(issue), Set.of());
    assertThat(repo.wasEverUpdated()).isTrue();
  }

  @Test
  void was_ever_updated_for_no_issues() {
    repo.replaceAllIssuesOfBranch(branch, List.of(), Set.of());

    assertThat(repo.wasEverUpdated()).isTrue();
  }

  @Test
  void was_never_updated() {
    assertThat(repo.wasEverUpdated()).isFalse();
  }

  @Test
  void was_ever_updated_when_only_hotspots_synced() {
    var h1 = hotspot("HOTSPOT_KEY_1", filePath, 1, HotspotReviewStatus.TO_REVIEW, VulnerabilityProbability.MEDIUM, null);
    repo.mergeHotspots(branch, List.of(h1), Set.of(), Instant.now(), Set.of());

    assertThat(repo.wasEverUpdated()).isTrue();
  }

  @Test
  void was_ever_updated_when_only_taints_synced() {
    var t1 = taint("TAINT_KEY_1", filePath);
    repo.mergeTaintIssues(branch, List.of(t1), Set.of(), Instant.now(), Set.of());

    assertThat(repo.wasEverUpdated()).isTrue();
  }

  @Test
  void was_ever_updated_when_several_branches() {
    var t1 = taint("TAINT_KEY_1", filePath);
    repo.mergeTaintIssues(branch, List.of(t1), Set.of(), Instant.now(), Set.of());
    repo.mergeTaintIssues("otherbranch", List.of(t1), Set.of(), Instant.now(), Set.of());

    assertThat(repo.wasEverUpdated()).isTrue();
  }

  @Test
  void update_issue_resolution_status() {
    var issueKey = "ISSUE_KEY";
    var file = Path.of("/file/path");
    var issue = rangeIssue(issueKey, file, new TextRangeWithHash(1, 10, 1, 20, "hash"));
    repo.replaceAllIssuesOfFile(branch, file, List.of(issue));
    assertThat(issue.isResolved()).isFalse();
    var loadedIssue = repo.getIssue(issueKey);
    assertRangeIssueEquals(issue, (RangeLevelServerIssue) loadedIssue);

    var serverFinding = repo.updateIssueResolutionStatus(issueKey, false, true);
    assertThat(serverFinding).isPresent();

    var repoIssue = repo.getIssue(issueKey);
    assertThat(repoIssue.isResolved()).isTrue();
  }

  @Test
  void find_resolved_issue_keys_returns_empty_for_empty_input() {
    repo.replaceAllIssuesOfFile(branch, filePath, List.of(resolvedLineIssue("RESOLVED_KEY", filePath, 1, IssueStatus.WONT_FIX)));

    assertThat(repo.findResolvedIssueKeys(List.of())).isEmpty();
  }

  @Test
  void find_resolved_issue_keys_returns_only_resolved_issues_of_current_connection_and_project() {
    var otherConnection = new ServerFindingRepository(db.dsl(), "conn-2", "project-1");
    var otherProject = new ServerFindingRepository(db.dsl(), "conn-1", "project-2");

    repo.replaceAllIssuesOfFile(branch, filePath, List.of(
      resolvedLineIssue("RESOLVED_WITH_STATUS", filePath, 1, IssueStatus.WONT_FIX),
      resolvedLineIssue("RESOLVED_WITHOUT_STATUS", filePath, 2, null),
      lineIssue("OPEN_KEY", filePath, 3)));
    repo.replaceAllTaintsOfBranch(branch, List.of(resolvedTaint("RESOLVED_TAINT_KEY", filePath)), Set.of());
    repo.replaceAllHotspotsOfFile(branch, filePath, List.of(
      hotspot("SAFE_HOTSPOT_KEY", filePath, 4, HotspotReviewStatus.SAFE, VulnerabilityProbability.LOW, null)));
    otherConnection.replaceAllIssuesOfFile(branch, filePath, List.of(
      resolvedLineIssue("OTHER_CONN_RESOLVED_KEY", filePath, 1, IssueStatus.WONT_FIX)));
    otherProject.replaceAllIssuesOfFile(branch, filePath, List.of(
      resolvedLineIssue("OTHER_PROJ_RESOLVED_KEY", filePath, 1, IssueStatus.WONT_FIX)));

    var resolved = repo.findResolvedIssueKeys(List.of(
      "RESOLVED_WITH_STATUS",
      "RESOLVED_WITHOUT_STATUS",
      "OPEN_KEY",
      "MISSING_KEY",
      "RESOLVED_TAINT_KEY",
      "SAFE_HOTSPOT_KEY",
      "OTHER_CONN_RESOLVED_KEY",
      "OTHER_PROJ_RESOLVED_KEY"));

    assertThat(resolved).containsExactlyInAnyOrder("RESOLVED_WITH_STATUS", "RESOLVED_WITHOUT_STATUS");
  }

  @Test
  void find_resolved_issue_keys_handles_more_than_500_keys() {
    var seeded = new ArrayList<ServerIssue<?>>(
      IntStream.of(0, 499, 500, 549)
        .<ServerIssue<?>>mapToObj(this::resolvedBulkIssue)
        .toList());
    seeded.add(lineIssue("BULK_KEY_250", filePath, 1));
    repo.replaceAllIssuesOfFile(branch, filePath, seeded);

    var allKeys = IntStream.range(0, 550)
      .mapToObj(i -> "BULK_KEY_" + i)
      .toList();

    var resolved = repo.findResolvedIssueKeys(allKeys);

    assertThat(resolved).containsExactlyInAnyOrder("BULK_KEY_0", "BULK_KEY_499", "BULK_KEY_500", "BULK_KEY_549");
  }

  @Test
  void insert_taint_should_keep_already_stored_taint_and_its_id() {
    var stored = taint("TAINT_KEY_1", filePath);
    repo.replaceAllTaintsOfBranch(branch, List.of(stored), Set.of());

    var result = repo.insert(branch, taint("TAINT_KEY_1", filePath));

    assertThat(result.getId()).isEqualTo(stored.getId());
    assertThat(repo.loadTaint(branch)).extracting(ServerTaintIssue::getId).containsExactly(stored.getId());
  }

  @Test
  void merge_taints_should_keep_local_id_of_already_stored_taint() {
    var stored = taint("TAINT_KEY_1", filePath);
    repo.replaceAllTaintsOfBranch(branch, List.of(stored), Set.of());

    var merged = repo.mergeTaintIssues(branch, List.of(taint("TAINT_KEY_1", filePath)), Set.of(), Instant.now(), Set.of());

    assertThat(merged).extracting(ServerTaintIssue::getId).containsExactly(stored.getId());
    assertThat(repo.loadTaint(branch)).extracting(ServerTaintIssue::getId).containsExactly(stored.getId());
  }

  @Test
  void concurrent_taint_merge_and_insert_should_not_fail() throws Exception {
    var executor = Executors.newFixedThreadPool(2);
    try {
      for (var i = 0; i < 20; i++) {
        var key = "CONCURRENT_KEY_" + i;
        var start = new CountDownLatch(1);
        var merge = executor.submit(() -> {
          start.await();
          repo.mergeTaintIssues(branch, List.of(taint(key, filePath)), Set.of(), Instant.now(), Set.of());
          return null;
        });
        var insert = executor.submit(() -> {
          start.await();
          return repo.insert(branch, taint(key, filePath));
        });
        start.countDown();
        merge.get(10, TimeUnit.SECONDS);
        insert.get(10, TimeUnit.SECONDS);
        assertThat(repo.loadTaint(branch)).filteredOn(t -> t.getSonarServerKey().equals(key)).hasSize(1);
      }
    } finally {
      executor.shutdownNow();
    }
  }

  @Test
  void taints_replace_load_insert_delete_update() {
    var t1 = taint("TAINT_KEY_1", filePath);
    repo.replaceAllTaintsOfBranch(branch, List.of(t1), Set.of());

    var loaded = repo.loadTaint(branch);
    assertThat(loaded).hasSize(1);
    assertTaintEquals(t1, loaded.get(0));

    var t2 = taint("TAINT_KEY_2", filePath);
    repo.insert(branch, t2);
    loaded = repo.loadTaint(branch);
    assertThat(loaded).hasSize(2);
    var loadedT1 = loaded.stream().filter(t -> t.getSonarServerKey().equals("TAINT_KEY_1")).findFirst().orElseThrow();
    var loadedT2 = loaded.stream().filter(t -> t.getSonarServerKey().equals("TAINT_KEY_2")).findFirst().orElseThrow();
    assertTaintEquals(t1, loadedT1);
    assertTaintEquals(t2, loadedT2);

    var deletedId = repo.deleteTaintIssueBySonarServerKey("TAINT_KEY_2");
    assertThat(deletedId).isPresent();
    loaded = repo.loadTaint(branch);
    assertThat(loaded).hasSize(1);
    assertTaintEquals(t1, loaded.get(0));

    assertThat(repo.updateTaintIssueBySonarServerKey("TAINT_KEY_1", t -> { /* no-op */ })).isPresent();
    var afterUpdate = repo.loadTaint(branch).get(0);
    assertTaintEquals(t1, afterUpdate);
  }

  @Test
  void merge_issues_removes_closed_and_upserts() {
    var newIssue = lineIssue("ISSUE_KEY_4", filePath, 2);
    repo.mergeIssues(branch, List.of(newIssue), Set.of("ISSUE_KEY_1"), Instant.now(), Set.of());

    var afterMerge = repo.load(branch, filePath);
    assertThat(afterMerge.stream().anyMatch(i -> i.getKey().equals("ISSUE_KEY_1"))).isFalse();
    assertThat(afterMerge.stream().anyMatch(i -> i.getKey().equals("ISSUE_KEY_4"))).isTrue();
  }

  @Test
  void merge_issues_supports_a_very_large_number_of_issues_to_merge() {
    List<ServerIssue<?>> issues = IntStream.range(0, 100_000)
      .<ServerIssue<?>>mapToObj(i -> lineIssue("ISSUE_KEY_BULK_" + i, filePath, 1))
      .toList();

    assertThatCode(() -> repo.mergeIssues(branch, issues, Set.of(), Instant.now(), Set.of())).doesNotThrowAnyException();

    assertThat(repo.load(branch, filePath)).hasSizeGreaterThanOrEqualTo(100_000);
  }

  @Test
  void merge_issues_supports_a_very_large_number_of_closed_issues_to_delete() {
    var seeded = IntStream.of(0, 499, 500, 99_999)
      .<ServerIssue<?>>mapToObj(i -> lineIssue("ISSUE_KEY_CLOSED_" + i, filePath, 1)).toList();
    repo.mergeIssues(branch, seeded, Set.of(), Instant.now(), Set.of());
    var closedKeys = IntStream.range(0, 100_000).mapToObj(i -> "ISSUE_KEY_CLOSED_" + i).collect(Collectors.toSet());

    assertThatCode(() -> repo.mergeIssues(branch, List.of(), closedKeys, Instant.now(), Set.of())).doesNotThrowAnyException();

    assertThat(repo.load(branch, filePath)).noneMatch(i -> i.getKey().startsWith("ISSUE_KEY_CLOSED_"));
  }

  @Test
  void merge_taints_removes_closed_and_upserts() {
    var t3 = new ServerTaintIssue(UUID.randomUUID(), "TAINT_KEY_3", false, null, "rule", "msg", filePath,
      Instant.now(), IssueSeverity.MINOR, RuleType.CODE_SMELL, null, null, null, Map.of(), List.of());
    repo.mergeTaintIssues(branch, List.of(t3), Set.of("TAINT_KEY_1"), Instant.now(), Set.of());

    var afterMerge = repo.loadTaint(branch);
    assertThat(afterMerge.stream().anyMatch(t -> t.getSonarServerKey().equals("TAINT_KEY_1"))).isFalse();
    assertThat(afterMerge.stream().anyMatch(t -> t.getSonarServerKey().equals("TAINT_KEY_3"))).isTrue();
  }

  @Test
  void merge_hotspots_removes_closed_and_upserts() {
    var h3 = new ServerHotspot(UUID.randomUUID(), "HOTSPOT_KEY_3", "rule", "msg", filePath,
      new TextRange(4, 0, 4, 1), Instant.now(), HotspotReviewStatus.TO_REVIEW, VulnerabilityProbability.LOW, null);
    repo.mergeHotspots(branch, List.of(h3), Set.of("HOTSPOT_KEY_2"), Instant.now(), Set.of());

    var afterMerge = repo.loadHotspots(branch, filePath);
    assertThat(afterMerge.stream().anyMatch(h -> h.getKey().equals("HOTSPOT_KEY_2"))).isFalse();
    assertThat(afterMerge.stream().anyMatch(h -> h.getKey().equals("HOTSPOT_KEY_3"))).isTrue();
  }

  @Test
  void branch_metadata_is_stored_during_merges() {
    // perform one merge for each type to set metadata
    repo.mergeIssues(branch, List.of(lineIssue("ISSUE_KEY_X", filePath, 1)), Set.of(), Instant.now(), Set.of());
    repo.mergeTaintIssues(branch, List.of(taint("TAINT_KEY_X", filePath)), Set.of(), Instant.now(), Set.of());
    repo.mergeHotspots(branch, List.of(hotspot("HOTSPOT_KEY_X", filePath, 1, HotspotReviewStatus.TO_REVIEW, VulnerabilityProbability.LOW, null)), Set.of(), Instant.now(),
      Set.of());

    assertThat(repo.getLastIssueSyncTimestamp(branch)).isPresent();
    assertThat(repo.getLastTaintSyncTimestamp(branch)).isPresent();
    assertThat(repo.getLastHotspotSyncTimestamp(branch)).isPresent();

    assertThat(repo.getLastIssueEnabledLanguages(branch)).isEmpty();
    assertThat(repo.getLastHotspotEnabledLanguages(branch)).isEmpty();
    assertThat(repo.getLastTaintEnabledLanguages(branch)).isEmpty();
  }

  @Test
  void replace_all_issues_of_branch_does_not_persist_cursor_nor_findings_when_commit_fails() {
    var issues = List.<ServerIssue<?>>of(lineIssue("ISSUE_KEY_ATOMIC", filePath, 1));
    var failingRepo = repoWithFailingCommit();
    var enabledLanguages = Set.of(SonarLanguage.JAVA);

    assertThatThrownBy(() -> failingRepo.replaceAllIssuesOfBranch(branch, issues, enabledLanguages))
      .isInstanceOf(IllegalStateException.class).hasMessage("simulated commit failure");

    assertThat(repo.getLastIssueSyncTimestamp(branch)).isEmpty();
    assertThat(repo.getLastIssueEnabledLanguages(branch)).isEmpty();
    assertThat(repo.getIssue("ISSUE_KEY_ATOMIC")).isNull();
  }

  @Test
  void merge_issues_does_not_persist_cursor_nor_findings_when_commit_fails() {
    var issues = List.<ServerIssue<?>>of(lineIssue("ISSUE_KEY_ATOMIC", filePath, 1));
    var failingRepo = repoWithFailingCommit();
    var syncTimestamp = Instant.now();
    var enabledLanguages = Set.of(SonarLanguage.JAVA);

    assertThatThrownBy(() -> failingRepo.mergeIssues(branch, issues, Set.of(), syncTimestamp, enabledLanguages))
      .isInstanceOf(IllegalStateException.class).hasMessage("simulated commit failure");

    assertThat(repo.getLastIssueSyncTimestamp(branch)).isEmpty();
    assertThat(repo.getLastIssueEnabledLanguages(branch)).isEmpty();
    assertThat(repo.getIssue("ISSUE_KEY_ATOMIC")).isNull();
  }

  @Test
  void merge_taints_does_not_persist_cursor_nor_findings_when_commit_fails() {
    var taints = List.of(taint("TAINT_KEY_ATOMIC", filePath));
    var failingRepo = repoWithFailingCommit();
    var syncTimestamp = Instant.now();
    var enabledLanguages = Set.of(SonarLanguage.JAVA);

    assertThatThrownBy(() -> failingRepo.mergeTaintIssues(branch, taints, Set.of(), syncTimestamp, enabledLanguages))
      .isInstanceOf(IllegalStateException.class).hasMessage("simulated commit failure");

    assertThat(repo.getLastTaintSyncTimestamp(branch)).isEmpty();
    assertThat(repo.getLastTaintEnabledLanguages(branch)).isEmpty();
    assertThat(repo.loadTaint(branch)).isEmpty();
  }

  @Test
  void merge_hotspots_does_not_persist_cursor_nor_findings_when_commit_fails() {
    var hotspots = List.of(hotspot("HOTSPOT_KEY_ATOMIC", filePath, 1, HotspotReviewStatus.TO_REVIEW, VulnerabilityProbability.LOW, null));
    var failingRepo = repoWithFailingCommit();
    var syncTimestamp = Instant.now();
    var enabledLanguages = Set.of(SonarLanguage.JAVA);

    assertThatThrownBy(() -> failingRepo.mergeHotspots(branch, hotspots, Set.of(), syncTimestamp, enabledLanguages))
      .isInstanceOf(IllegalStateException.class).hasMessage("simulated commit failure");

    assertThat(repo.getLastHotspotSyncTimestamp(branch)).isEmpty();
    assertThat(repo.getLastHotspotEnabledLanguages(branch)).isEmpty();
    assertThat(repo.getHotspot("HOTSPOT_KEY_ATOMIC")).isNull();
  }

  @Test
  void replace_all_hotspots_of_branch_does_not_persist_cursor_nor_findings_when_commit_fails() {
    var hotspots = List.of(hotspot("HOTSPOT_KEY_ATOMIC", filePath, 1, HotspotReviewStatus.TO_REVIEW, VulnerabilityProbability.LOW, null));
    var failingRepo = repoWithFailingCommit();
    var enabledLanguages = Set.of(SonarLanguage.JAVA);

    assertThatThrownBy(() -> failingRepo.replaceAllHotspotsOfBranch(branch, hotspots, enabledLanguages))
      .isInstanceOf(IllegalStateException.class).hasMessage("simulated commit failure");

    assertThat(repo.getLastHotspotSyncTimestamp(branch)).isEmpty();
    assertThat(repo.getLastHotspotEnabledLanguages(branch)).isEmpty();
    assertThat(repo.getHotspot("HOTSPOT_KEY_ATOMIC")).isNull();
  }

  @Test
  void replace_all_taints_of_branch_does_not_persist_cursor_nor_findings_when_commit_fails() {
    var taints = List.of(taint("TAINT_KEY_ATOMIC", filePath));
    var failingRepo = repoWithFailingCommit();
    var enabledLanguages = Set.of(SonarLanguage.JAVA);

    assertThatThrownBy(() -> failingRepo.replaceAllTaintsOfBranch(branch, taints, enabledLanguages))
      .isInstanceOf(IllegalStateException.class).hasMessage("simulated commit failure");

    assertThat(repo.getLastTaintSyncTimestamp(branch)).isEmpty();
    assertThat(repo.getLastTaintEnabledLanguages(branch)).isEmpty();
    assertThat(repo.loadTaint(branch)).isEmpty();
  }

  // Helpers
  private ServerFindingRepository repoWithFailingCommit() {
    var delegate = db.dsl().configuration().transactionProvider();
    var failing = new TransactionProvider() {
      @Override
      public void begin(TransactionContext ctx) {
        delegate.begin(ctx);
      }

      @Override
      public void commit(TransactionContext ctx) {
        throw new IllegalStateException("simulated commit failure");
      }

      @Override
      public void rollback(TransactionContext ctx) {
        delegate.rollback(ctx);
      }
    };
    DSLContext failingDsl = DSL.using(db.dsl().configuration().derive(failing));
    return new ServerFindingRepository(failingDsl, "conn-1", "project-1");
  }

  private static void assertInstantsClose(Instant expected, Instant actual) {
    long diff = Math.abs(expected.toEpochMilli() - actual.toEpochMilli());
    assertThat(diff).isLessThan(INSTANT_TOLERANCE_MS);
  }

  private static void assertTextRangeEquals(TextRange expected, TextRange actual) {
    assertThat(actual.getStartLine()).isEqualTo(expected.getStartLine());
    assertThat(actual.getStartLineOffset()).isEqualTo(expected.getStartLineOffset());
    assertThat(actual.getEndLine()).isEqualTo(expected.getEndLine());
    assertThat(actual.getEndLineOffset()).isEqualTo(expected.getEndLineOffset());
  }

  private static void assertTextRangeWithHashEquals(TextRangeWithHash expected, TextRangeWithHash actual) {
    assertThat(actual.getHash()).isEqualTo(expected.getHash());
    assertTextRangeEquals(expected, actual);
  }

  private static void assertHotspotEquals(ServerHotspot expected, ServerHotspot actual) {
    assertThat(actual.getId()).isEqualTo(expected.getId());
    assertThat(actual.getKey()).isEqualTo(expected.getKey());
    assertThat(actual.getRuleKey()).isEqualTo(expected.getRuleKey());
    assertThat(actual.getMessage()).isEqualTo(expected.getMessage());
    assertThat(actual.getFilePath()).isEqualTo(expected.getFilePath());
    assertTextRangeEquals(expected.getTextRange(), actual.getTextRange());
    assertInstantsClose(expected.getCreationDate(), actual.getCreationDate());
    assertThat(actual.getStatus()).isEqualTo(expected.getStatus());
    assertThat(actual.getVulnerabilityProbability()).isEqualTo(expected.getVulnerabilityProbability());
    assertThat(actual.getAssignee()).isEqualTo(expected.getAssignee());
  }

  private static void assertTaintEquals(ServerTaintIssue expected, ServerTaintIssue actual) {
    assertThat(actual.getId()).isEqualTo(expected.getId());
    assertThat(actual.getSonarServerKey()).isEqualTo(expected.getSonarServerKey());
    assertThat(actual.getRuleKey()).isEqualTo(expected.getRuleKey());
    assertThat(actual.getMessage()).isEqualTo(expected.getMessage());
    assertThat(actual.getFilePath()).isEqualTo(expected.getFilePath());
    assertInstantsClose(expected.getCreationDate(), actual.getCreationDate());
    assertThat(actual.getSeverity()).isEqualTo(expected.getSeverity());
    assertThat(actual.getType()).isEqualTo(expected.getType());
    if (expected.getTextRange() != null && actual.getTextRange() != null) {
      assertTextRangeWithHashEquals(expected.getTextRange(), actual.getTextRange());
    } else {
      assertThat(actual.getTextRange()).isNull();
      assertThat(expected.getTextRange()).isNull();
    }
  }

  private static void assertRangeIssueEquals(RangeLevelServerIssue expected, RangeLevelServerIssue actual) {
    assertThat(actual.getId()).isEqualTo(expected.getId());
    assertThat(actual.getKey()).isEqualTo(expected.getKey());
    assertThat(actual.getRuleKey()).isEqualTo(expected.getRuleKey());
    assertThat(actual.getMessage()).isEqualTo(expected.getMessage());
    assertThat(actual.getFilePath()).isEqualTo(expected.getFilePath());
    assertInstantsClose(expected.getCreationDate(), actual.getCreationDate());
    assertThat(actual.getUserSeverity()).isEqualTo(expected.getUserSeverity());
    assertThat(actual.getType()).isEqualTo(expected.getType());
    assertTextRangeWithHashEquals(expected.getTextRange(), actual.getTextRange());
  }

  private static ServerHotspot hotspot(String key, Path file, int startLine, HotspotReviewStatus status, VulnerabilityProbability prob, String assignee) {
    return new ServerHotspot(UUID.randomUUID(), key, "hotspot:rule-" + key, "Hotspot Message " + key, file,
      new TextRange(startLine, 0, startLine, 10), Instant.now(), status, prob, assignee);
  }

  private static ServerTaintIssue taint(String key, Path file) {
    return new ServerTaintIssue(UUID.randomUUID(), key, false, null, "java:S" + Math.abs(key.hashCode() % 1000),
      "Taint message " + key, file, Instant.now(), IssueSeverity.MAJOR, RuleType.SECURITY_HOTSPOT,
      new TextRangeWithHash(3, 1, 3, 5, "hash-" + key), null, null, Map.of(), List.of());
  }

  private static LineLevelServerIssue lineIssue(String key, Path file, int line) {
    return new LineLevelServerIssue(UUID.randomUUID(), key, false, null, "rule", "msg", "h", file, Instant.now(),
      IssueSeverity.MINOR, RuleType.CODE_SMELL, line, Map.of());
  }

  private static LineLevelServerIssue resolvedLineIssue(String key, Path file, int line, @Nullable IssueStatus resolutionStatus) {
    return new LineLevelServerIssue(UUID.randomUUID(), key, true, resolutionStatus, "rule", "msg", "h", file, Instant.now(),
      IssueSeverity.MINOR, RuleType.CODE_SMELL, line, Map.of());
  }

  private LineLevelServerIssue resolvedBulkIssue(int index) {
    return resolvedLineIssue("BULK_KEY_" + index, filePath, 1, null);
  }

  private static ServerTaintIssue resolvedTaint(String key, Path file) {
    return new ServerTaintIssue(UUID.randomUUID(), key, true, IssueStatus.WONT_FIX, "java:S123",
      "Taint message " + key, file, Instant.now(), IssueSeverity.MAJOR, RuleType.VULNERABILITY,
      new TextRangeWithHash(3, 1, 3, 5, "hash-" + key), null, null, Map.of(), List.of());
  }

  private static RangeLevelServerIssue rangeIssue(String key, Path file, TextRangeWithHash range) {
    return new RangeLevelServerIssue(UUID.randomUUID(), key, false, IssueStatus.ACCEPT, "ruleKey",
      "message", file, Instant.now(), IssueSeverity.MINOR, RuleType.CODE_SMELL, range, Map.of());
  }

  private static ServerDependencyRisk dependencyRisk() {
    return new ServerDependencyRisk(UUID.randomUUID(), ServerDependencyRisk.Type.VULNERABILITY, ServerDependencyRisk.Severity.HIGH, ServerDependencyRisk.SoftwareQuality.SECURITY,
      ServerDependencyRisk.Status.ACCEPT, "package", "version", "vulnerabilityId", "cvssScore",
      List.of(ServerDependencyRisk.Transition.REOPEN, ServerDependencyRisk.Transition.CONFIRM));
  }
}

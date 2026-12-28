/*
 * SonarLint Core - Integration Tests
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
package integrationtest.gessie;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import java.net.URI;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;
import javax.annotation.Nullable;
import integrationtest.gessie.GessieIssueEvents.IssueEventRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;
import org.sonarsource.sonarlint.core.commons.IssueStatus;
import org.sonarsource.sonarlint.core.commons.KnownFinding;
import org.sonarsource.sonarlint.core.commons.api.TextRangeWithHash;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.analysis.AnalyzeFilesAndTrackParams;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.issue.ChangeIssueStatusParams;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.issue.ResolutionStatus;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.rules.StandaloneRuleConfigDto;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.rules.UpdateStandaloneRulesConfigurationParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.hotspot.RaisedHotspotDto;
import org.sonarsource.sonarlint.core.rpc.protocol.client.issue.RaisedIssueDto;
import org.sonarsource.sonarlint.core.telemetry.gessie.GessieSpringConfig;
import org.sonarsource.sonarlint.core.test.utils.SonarLintBackendFixture.SonarLintBackendBuilder;
import org.sonarsource.sonarlint.core.test.utils.SonarLintTestRpcServer;
import org.sonarsource.sonarlint.core.test.utils.junit5.SonarLintTest;
import org.sonarsource.sonarlint.core.test.utils.junit5.SonarLintTestHarness;
import org.sonarsource.sonarlint.core.test.utils.plugins.Plugin;
import uk.org.webcompere.systemstubs.jupiter.SystemStub;
import uk.org.webcompere.systemstubs.jupiter.SystemStubsExtension;
import uk.org.webcompere.systemstubs.properties.SystemProperties;
import utils.TestPlugin;
import utils.TrackedAnalysisWorkspace;

import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static java.util.Collections.emptyMap;
import static integrationtest.gessie.GessieFixtures.CONFIG_SCOPE_ID;
import static integrationtest.gessie.GessieFixtures.CONNECTION_ID;
import static integrationtest.gessie.GessieFixtures.MAIN_BRANCH;
import static integrationtest.gessie.GessieFixtures.PROJECT_KEY;
import static integrationtest.gessie.GessieFixtures.TODO_MESSAGE;
import static integrationtest.gessie.GessieFixtures.TODO_RULE_KEY;
import static integrationtest.gessie.GessieFixtures.assertKnownIssueRaisedSent;
import static integrationtest.gessie.GessieFixtures.startConnectedPython;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.awaitility.Awaitility.await;
import static org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.BackendCapability.SECURITY_HOTSPOTS;
import static org.sonarsource.sonarlint.core.test.utils.storage.ServerIssueFixtures.aServerIssue;
import static utils.AnalysisUtils.createFile;
import static utils.AnalysisUtils.editFile;
import static utils.TrackedAnalysisWorkspace.clientFileDto;
import static utils.TrackedAnalysisWorkspace.clientFileDtos;

@ExtendWith(SystemStubsExtension.class)
class IssueEventsTelemetryIntegrationTests {

  private static final String PHP_TODO_RULE_KEY = "php:S1135";
  private static final String PHP_WITH_SYNTAX_ERROR = """
    <?php
    function writeMsg($fname) {
        echo "Hello world!;
    }
    """;

  @RegisterExtension
  static WireMockExtension endpoint = WireMockExtension.newInstance()
    .options(wireMockConfig().dynamicPort())
    .build();

  private final GessieIssueEvents gessie = new GessieIssueEvents(endpoint);

  @SystemStub
  SystemProperties systemProperties;

  @BeforeEach
  void setUp() {
    gessie.stubAccepted();
    systemProperties.set("sonarlint.http.retry.interval.seconds", "0");
    systemProperties.set(GessieSpringConfig.PROPERTY_GESSIE_API_KEY, "value");
  }

  @SonarLintTest
  void should_send_one_batch_of_raised_events_for_new_issues_and_mark_raised_event_sent(SonarLintTestHarness harness, @TempDir Path baseDir) {
    var firstFile = createFile(baseDir, "first.py", "# TODO first issue\n");
    var secondFile = createFile(baseDir, "second.py", "# TODO second issue\n");
    var workspace = startStandalonePython(harness, baseDir, firstFile, secondFile);

    var issuesByFile = workspace.analyzeFilesExpectingSuccess(firstFile.toUri(), secondFile.toUri());
    var firstIssue = singleIssue(issuesByFile, firstFile.toUri());
    var secondIssue = singleIssue(issuesByFile, secondFile.toUri());

    assertThat(gessie.awaitSingleIssueBatch()).containsExactlyInAnyOrder(
      new IssueEventRecord(firstIssue.getId(), null, TODO_RULE_KEY, "raised"),
      new IssueEventRecord(secondIssue.getId(), null, TODO_RULE_KEY, "raised"));
    await().untilAsserted(() -> assertKnownIssueRaisedSent(workspace, baseDir.relativize(firstFile), firstIssue.getId(), true));
    await().untilAsserted(() -> assertKnownIssueRaisedSent(workspace, baseDir.relativize(secondFile), secondIssue.getId(), true));
  }

  @SonarLintTest
  void should_not_send_raised_again_when_same_file_is_analyzed_twice(SonarLintTestHarness harness, @TempDir Path baseDir) {
    var filePath = createFile(baseDir, "file.py", "# TODO try this\n");
    var fileUri = filePath.toUri();
    var relativePath = baseDir.relativize(filePath);
    var workspace = startStandalonePython(harness, baseDir, filePath);

    var firstIssue = workspace.analyzeSingleIssue(fileUri);
    gessie.awaitSingleIssueBatch();
    await().untilAsserted(() -> assertKnownIssueRaisedSent(workspace, relativePath, firstIssue.getId(), true));
    gessie.resetRequests();

    var secondIssue = workspace.analyzeSingleIssue(fileUri);

    assertThat(secondIssue.getId()).isEqualTo(firstIssue.getId());
    gessie.assertNoIssueBatches();
    assertKnownIssueRaisedSent(workspace, relativePath, firstIssue.getId(), true);
  }

  @SonarLintTest
  void should_send_reintroduced_with_same_issue_id_when_announced_fixed_issue_reappears(SonarLintTestHarness harness, @TempDir Path baseDir) {
    var filePath = createFile(baseDir, "file.py", "# TODO try this\n");
    var fileUri = filePath.toUri();
    var relativePath = baseDir.relativize(filePath);
    var workspace = startStandalonePython(harness, baseDir, filePath);
    var originalIssue = workspace.analyzeSingleIssue(fileUri);
    gessie.awaitSingleIssueBatch();
    await().untilAsserted(() -> assertKnownIssueRaisedSent(workspace, relativePath, originalIssue.getId(), true));
    gessie.resetRequests();

    editFile(baseDir, "file.py", "print('hello')\n");
    assertThat(workspace.analyzeAllIssues(fileUri)).isEmpty();
    assertThat(gessie.awaitSingleIssueBatch()).containsExactly(
      new IssueEventRecord(originalIssue.getId(), null, TODO_RULE_KEY, "fixed"));
    gessie.resetRequests();

    editFile(baseDir, "file.py", "# TODO try this\n");
    var reintroducedIssue = workspace.analyzeSingleIssue(fileUri);

    assertThat(reintroducedIssue.getId()).isEqualTo(originalIssue.getId());
    assertThat(gessie.awaitSingleIssueBatch()).containsExactly(
      new IssueEventRecord(originalIssue.getId(), null, TODO_RULE_KEY, "reintroduced"));
    assertKnownIssueReappeared(workspace, relativePath, originalIssue.getId(), true);
  }

  @SonarLintTest
  void should_send_raised_and_mark_sent_when_pre_rollout_fixed_issue_reappears(SonarLintTestHarness harness, @TempDir Path baseDir) {
    var filePath = createFile(baseDir, "file.py", "# TODO try this\n");
    var fileUri = filePath.toUri();
    var relativePath = baseDir.relativize(filePath);
    var workspace = startStandalonePython(harness, baseDir, filePath);
    setTelemetryEnabled(workspace.backend(), false);

    var originalIssue = workspace.analyzeSingleIssue(fileUri);
    editFile(baseDir, "file.py", "print('hello')\n");
    assertThat(workspace.analyzeAllIssues(fileUri)).isEmpty();
    assertThat(workspace.loadKnownIssues(relativePath))
      .singleElement()
      .satisfies(known -> assertPreRolloutFixedIssue(known, originalIssue.getId()));
    gessie.assertNoIssueBatches();

    setTelemetryEnabled(workspace.backend(), true);
    editFile(baseDir, "file.py", "# TODO try this\n");
    var returningIssue = workspace.analyzeSingleIssue(fileUri);

    assertThat(returningIssue.getId()).isEqualTo(originalIssue.getId());
    assertThat(gessie.awaitSingleIssueBatch()).containsExactly(
      new IssueEventRecord(originalIssue.getId(), null, TODO_RULE_KEY, "raised"));
    await().untilAsserted(() -> assertKnownIssueReappeared(workspace, relativePath, originalIssue.getId(), true));
  }

  @SonarLintTest
  void should_keep_raised_event_sent_false_when_gessie_returns_503(SonarLintTestHarness harness, @TempDir Path baseDir) {
    gessie.stubEventsStatus(503);
    var filePath = createFile(baseDir, "file.py", "# TODO try this\n");
    var fileUri = filePath.toUri();
    var relativePath = baseDir.relativize(filePath);
    var workspace = startStandalonePython(harness, baseDir, filePath);

    var originalIssue = workspace.analyzeSingleIssue(fileUri);

    await().untilAsserted(() -> gessie.assertIssueBatchCount(3));
    assertKnownIssueRaisedSent(workspace, relativePath, originalIssue.getId(), false);

    gessie.stubEventsStatus(202);
    gessie.resetRequests();

    editFile(baseDir, "file.py", "print('hello')\n");
    assertThat(workspace.analyzeAllIssues(fileUri)).isEmpty();
    editFile(baseDir, "file.py", "# TODO try this\n");
    var returningIssue = workspace.analyzeSingleIssue(fileUri);

    assertThat(returningIssue.getId()).isEqualTo(originalIssue.getId());
    assertThat(gessie.awaitSingleIssueBatch()).containsExactly(
      new IssueEventRecord(originalIssue.getId(), null, TODO_RULE_KEY, "raised"));
    await().untilAsserted(() -> assertKnownIssueReappeared(workspace, relativePath, originalIssue.getId(), true));
  }

  @SonarLintTest
  void should_set_server_key_skip_resolved_and_send_null_for_local_issue_in_connected_mode(SonarLintTestHarness harness, @TempDir Path baseDir) {
    var filePath = createFile(baseDir, "file.py", """
      # TODO open server issue
      # TODO resolved server issue
      # TODO local only issue
      """);
    var fileUri = filePath.toUri();
    var openServerIssue = aServerIssue("server-open")
      .withRuleKey(TODO_RULE_KEY)
      .withFilePath("file.py")
      .withMessage(TODO_MESSAGE)
      .withTextRange(new TextRangeWithHash(1, 0, 1, 24, ""))
      .open();
    var resolvedServerIssue = aServerIssue("server-resolved")
      .withRuleKey(TODO_RULE_KEY)
      .withFilePath("file.py")
      .withMessage(TODO_MESSAGE)
      .withTextRange(new TextRangeWithHash(2, 0, 2, 28, ""))
      .resolved(IssueStatus.ACCEPT);
    var workspace = startConnectedPython(harness, baseDir, filePath, gessie::enableTelemetry, openServerIssue, resolvedServerIssue);

    var raisedIssues = workspace.analyzeAllIssues(fileUri);

    assertThat(raisedIssues).hasSize(3);
    var openMatched = findIssueByServerKey(raisedIssues, "server-open");
    var resolvedMatched = findIssueByServerKey(raisedIssues, "server-resolved");
    var localOnly = findIssueByServerKey(raisedIssues, null);
    assertThat(resolvedMatched.isResolved()).isTrue();

    assertThat(gessie.awaitSingleIssueBatch()).containsExactlyInAnyOrder(
      new IssueEventRecord(openMatched.getId(), "server-open", TODO_RULE_KEY, "raised"),
      new IssueEventRecord(localOnly.getId(), null, TODO_RULE_KEY, "raised"));
    var relativePath = baseDir.relativize(filePath);
    await().untilAsserted(() -> assertConnectedKnownIssuesRaisedSent(workspace, relativePath, openMatched.getId(), resolvedMatched.getId(), localOnly.getId()));
  }

  @SonarLintTest
  void should_send_nothing_for_security_hotspots(SonarLintTestHarness harness, @TempDir Path baseDir) {
    var filePath = createFile(baseDir, "Foo.java", """
      public class Foo {
        void foo() throws Exception {
          java.security.MessageDigest md = java.security.MessageDigest.getInstance("MD5");
        }
      }
      """);
    var fileUri = filePath.toUri();
    var client = harness.newFakeClient()
      .withInitialFs(CONFIG_SCOPE_ID, baseDir, List.of(clientFileDto(CONFIG_SCOPE_ID, baseDir, filePath)))
      .build();
    var backend = harness.newBackend()
      .withGessieTelemetryEnabled(gessie.baseUrl())
      .withBackendCapability(SECURITY_HOTSPOTS)
      .withConnectedEmbeddedPluginAndEnabledLanguage(TestPlugin.JAVA)
      .withSonarQubeConnection(CONNECTION_ID, storage -> storage
        .withServerVersion("2025.1")
        .withProject(PROJECT_KEY, project -> project
          .withRuleSet("java", ruleSet -> ruleSet.withActiveRule("java:S4790", "BLOCKER"))
          .withMainBranch(MAIN_BRANCH)))
      .withBoundConfigScope(CONFIG_SCOPE_ID, CONNECTION_ID, PROJECT_KEY)
      .start(client);
    var workspace = new TrackedAnalysisWorkspace(CONFIG_SCOPE_ID, client, backend);

    var analysisId = UUID.randomUUID();
    backend.getAnalysisService().analyzeFilesAndTrack(
      new AnalyzeFilesAndTrackParams(CONFIG_SCOPE_ID, analysisId, List.of(fileUri), Map.of(), false)).join();

    assertThat(workspace.getPublishedIssues(analysisId)).isEqualTo(Map.of(fileUri, List.of()));
    assertThat(workspace.getPublishedHotspots(analysisId).get(fileUri))
      .extracting(RaisedHotspotDto::getRuleKey)
      .containsExactly("java:S4790");
    gessie.assertNoIssueBatches();
    assertThat(workspace.loadKnownHotspots(baseDir.relativize(filePath)))
      .extracting(KnownFinding::isRaisedEventSent)
      .containsExactly(false);
  }

  @SonarLintTest
  void should_send_nothing_and_keep_raised_event_sent_false_when_gessie_is_disabled(SonarLintTestHarness harness, @TempDir Path baseDir) {
    systemProperties.set(GessieSpringConfig.PROPERTY_GESSIE_ENDPOINT, gessie.baseUrl());
    var filePath = createFile(baseDir, "file.py", "# TODO try this\n");
    var fileUri = filePath.toUri();
    var workspace = startStandalonePythonWithoutGessie(harness, baseDir, filePath);

    var raisedIssue = workspace.analyzeSingleIssue(fileUri);

    gessie.assertNoIssueBatches();
    assertThat(workspace.loadKnownIssues(baseDir.relativize(filePath)))
      .extracting(KnownFinding::getId, KnownFinding::isRaisedEventSent)
      .containsExactly(tuple(raisedIssue.getId(), false));
  }

  @SonarLintTest
  void should_send_fixed_when_announced_issue_disappears_and_not_repeat_on_later_analyses(SonarLintTestHarness harness, @TempDir Path baseDir) {
    var filePath = createFile(baseDir, "file.py", "# TODO try this\n");
    var fileUri = filePath.toUri();
    var relativePath = baseDir.relativize(filePath);
    var workspace = startStandalonePython(harness, baseDir, filePath);
    var raisedIssueId = workspace.analyzeSingleIssue(fileUri).getId();
    gessie.awaitSingleIssueBatch();
    await().untilAsserted(() -> assertKnownIssueRaisedSent(workspace, relativePath, raisedIssueId, true));
    gessie.resetRequests();

    editFile(baseDir, "file.py", "print('hello')\n");
    assertThat(workspace.analyzeAllIssues(fileUri)).isEmpty();

    assertThat(gessie.awaitSingleIssueBatch()).containsExactly(
      new IssueEventRecord(raisedIssueId, null, TODO_RULE_KEY, "fixed"));
    assertThat(workspace.loadKnownIssues(relativePath))
      .singleElement()
      .satisfies(known -> assertAnnouncedFixedIssue(known, raisedIssueId));

    gessie.resetRequests();
    assertThat(workspace.analyzeAllIssues(fileUri)).isEmpty();
    gessie.assertNoIssueBatches();
  }

  @SonarLintTest
  void should_mark_unannounced_issue_fixed_without_sending_fixed_event(SonarLintTestHarness harness, @TempDir Path baseDir) {
    var filePath = createFile(baseDir, "file.py", "# TODO try this\n");
    var fileUri = filePath.toUri();
    var workspace = startStandalonePython(harness, baseDir, filePath);
    setTelemetryEnabled(workspace.backend(), false);
    var originalIssueId = workspace.analyzeSingleIssue(fileUri).getId();
    gessie.assertNoIssueBatches();

    setTelemetryEnabled(workspace.backend(), true);
    editFile(baseDir, "file.py", "print('hello')\n");
    assertThat(workspace.analyzeAllIssues(fileUri)).isEmpty();

    gessie.assertNoIssueBatches();
    assertThat(workspace.loadKnownIssues(baseDir.relativize(filePath)))
      .singleElement()
      .satisfies(known -> assertPreRolloutFixedIssue(known, originalIssueId));
  }

  @SonarLintTest
  void should_send_fixed_only_for_open_issues_in_connected_mode_and_suppress_resolved_ones(SonarLintTestHarness harness, @TempDir Path baseDir) {
    var filePath = createFile(baseDir, "file.py", """
      # TODO open server issue
      # TODO resolved server issue
      # TODO open local issue
      # TODO resolved local issue
      """);
    var fileUri = filePath.toUri();
    var relativePath = baseDir.relativize(filePath);
    var openServerIssue = aServerIssue("server-open")
      .withRuleKey(TODO_RULE_KEY)
      .withFilePath("file.py")
      .withMessage(TODO_MESSAGE)
      .withTextRange(new TextRangeWithHash(1, 0, 1, 24, ""))
      .open();
    var serverIssueToResolve = aServerIssue("server-resolved")
      .withRuleKey(TODO_RULE_KEY)
      .withFilePath("file.py")
      .withMessage(TODO_MESSAGE)
      .withTextRange(new TextRangeWithHash(2, 0, 2, 28, ""))
      .open();
    var workspace = startConnectedPython(harness, baseDir, filePath, gessie::enableTelemetry, openServerIssue, serverIssueToResolve);

    var raisedIssues = workspace.analyzeAllIssues(fileUri);
    assertThat(raisedIssues).hasSize(4);
    var openServerMatched = findIssueByServerKey(raisedIssues, "server-open");
    var serverMatchedToResolve = findIssueByServerKey(raisedIssues, "server-resolved");
    var openLocal = findIssueAtLine(raisedIssues, 3);
    var localToResolve = findIssueAtLine(raisedIssues, 4);
    assertThat(gessie.awaitSingleIssueBatch()).hasSize(4);
    var raisedIds = List.of(openServerMatched.getId(), serverMatchedToResolve.getId(), openLocal.getId(), localToResolve.getId());
    await().untilAsserted(() -> assertAllKnownIssuesRaisedSent(workspace, relativePath, raisedIds));
    gessie.resetRequests();

    workspace.backend().getIssueService()
      .changeStatus(new ChangeIssueStatusParams(CONFIG_SCOPE_ID, "server-resolved", ResolutionStatus.WONT_FIX, false))
      .join();
    workspace.backend().getIssueService()
      .changeStatus(new ChangeIssueStatusParams(CONFIG_SCOPE_ID, localToResolve.getId().toString(), ResolutionStatus.WONT_FIX, false))
      .join();
    await().untilAsserted(() -> gessie.assertIssueBatchCount(2));
    gessie.resetRequests();

    editFile(baseDir, "file.py", "print('hello')\n");
    assertThat(workspace.analyzeAllIssues(fileUri)).isEmpty();

    assertThat(gessie.awaitSingleIssueBatch()).containsExactlyInAnyOrder(
      new IssueEventRecord(openServerMatched.getId(), "server-open", TODO_RULE_KEY, "fixed"),
      new IssueEventRecord(openLocal.getId(), null, TODO_RULE_KEY, "fixed"));
    var knownIssues = workspace.loadKnownIssues(relativePath);
    assertThat(knownIssues)
      .extracting(KnownFinding::getId)
      .containsExactlyInAnyOrder(openServerMatched.getId(), serverMatchedToResolve.getId(), openLocal.getId(), localToResolve.getId());
    assertThat(knownIssues)
      .extracting(KnownFinding::getFixedAt)
      .doesNotContainNull();
  }

  @SonarLintTest
  void should_not_send_fixed_when_rule_becomes_inactive(SonarLintTestHarness harness, @TempDir Path baseDir) {
    var filePath = createFile(baseDir, "file.py", "# TODO try this\n");
    var fileUri = filePath.toUri();
    var relativePath = baseDir.relativize(filePath);
    var workspace = startStandalonePython(harness, baseDir, filePath);
    var raisedIssueId = workspace.analyzeSingleIssue(fileUri).getId();
    gessie.awaitSingleIssueBatch();
    await().untilAsserted(() -> assertKnownIssueRaisedSent(workspace, relativePath, raisedIssueId, true));
    gessie.resetRequests();

    workspace.backend().getRulesService()
      .updateStandaloneRulesConfiguration(new UpdateStandaloneRulesConfigurationParams(Map.of(TODO_RULE_KEY, new StandaloneRuleConfigDto(false, emptyMap()))));
    assertThat(workspace.analyzeAllIssues(fileUri)).isEmpty();

    gessie.assertNoIssueBatches();
    assertThat(workspace.loadKnownIssues(relativePath))
      .extracting(KnownFinding::getId, KnownFinding::getFixedAt)
      .containsExactly(tuple(raisedIssueId, null));
  }

  @SonarLintTest
  void should_not_send_fixed_when_file_analysis_fails(SonarLintTestHarness harness, @TempDir Path baseDir) {
    var filePath = createFile(baseDir, "file.php", "<?php\n// TODO try this\n");
    var fileUri = filePath.toUri();
    var relativePath = baseDir.relativize(filePath);
    var workspace = startStandalone(harness, baseDir, TestPlugin.PHP, gessie::enableTelemetry, filePath);
    var raisedIssueId = workspace.analyzeSingleIssue(fileUri).getId();
    assertThat(gessie.awaitSingleIssueBatch()).containsExactly(
      new IssueEventRecord(raisedIssueId, null, PHP_TODO_RULE_KEY, "raised"));
    await().untilAsserted(() -> assertKnownIssueRaisedSent(workspace, relativePath, raisedIssueId, true));
    gessie.resetRequests();

    editFile(baseDir, "file.php", PHP_WITH_SYNTAX_ERROR);
    var outcome = workspace.analyzeFiles(fileUri);

    assertThat(outcome.failedAnalysisFiles()).containsExactly(fileUri);
    gessie.assertNoIssueBatches();
    assertThat(workspace.loadKnownIssues(relativePath))
      .extracting(KnownFinding::getId, KnownFinding::getFixedAt)
      .containsExactly(tuple(raisedIssueId, null));
  }

  @SonarLintTest
  void should_send_raised_reintroduced_and_fixed_in_one_batch(SonarLintTestHarness harness, @TempDir Path baseDir) {
    var firstFile = createFile(baseDir, "first.py", "# TODO to reintroduce\n");
    var secondFile = createFile(baseDir, "second.py", "# TODO to fix\n");
    var firstRelativePath = baseDir.relativize(firstFile);
    var secondRelativePath = baseDir.relativize(secondFile);
    var workspace = startStandalonePython(harness, baseDir, firstFile, secondFile);

    var reintroducedIssueId = workspace.analyzeSingleIssue(firstFile.toUri()).getId();
    gessie.awaitSingleIssueBatch();
    await().untilAsserted(() -> assertKnownIssueRaisedSent(workspace, firstRelativePath, reintroducedIssueId, true));
    gessie.resetRequests();

    editFile(baseDir, "first.py", "print('clean')\n");
    assertThat(workspace.analyzeAllIssues(firstFile.toUri())).isEmpty();
    gessie.awaitSingleIssueBatch();
    gessie.resetRequests();

    var issueToFixId = workspace.analyzeSingleIssue(secondFile.toUri()).getId();
    gessie.awaitSingleIssueBatch();
    await().untilAsserted(() -> assertKnownIssueRaisedSent(workspace, secondRelativePath, issueToFixId, true));
    gessie.resetRequests();

    editFile(baseDir, "first.py", """
      # TODO to reintroduce
      # TODO brand new
      """);
    editFile(baseDir, "second.py", "print('clean')\n");
    var issuesByFile = workspace.analyzeFilesExpectingSuccess(firstFile.toUri(), secondFile.toUri());

    var firstFileIssues = issuesByFile.get(firstFile.toUri());
    assertThat(firstFileIssues).hasSize(2);
    var newlyRaisedIssueId = findIssueAtLine(firstFileIssues, 2).getId();
    assertThat(issuesByFile.get(secondFile.toUri())).isEmpty();

    assertThat(gessie.awaitSingleIssueBatch()).containsExactlyInAnyOrder(
      new IssueEventRecord(reintroducedIssueId, null, TODO_RULE_KEY, "reintroduced"),
      new IssueEventRecord(newlyRaisedIssueId, null, TODO_RULE_KEY, "raised"),
      new IssueEventRecord(issueToFixId, null, TODO_RULE_KEY, "fixed"));
    var expectedFirstFileIds = List.of(reintroducedIssueId, newlyRaisedIssueId);
    await().untilAsserted(() -> assertAllKnownIssuesRaisedSent(workspace, firstRelativePath, expectedFirstFileIds));
  }

  private TrackedAnalysisWorkspace startStandalonePython(SonarLintTestHarness harness, Path baseDir, Path... filePaths) {
    return startStandalonePython(harness, baseDir, gessie::enableTelemetry, filePaths);
  }

  private static TrackedAnalysisWorkspace startStandalonePythonWithoutGessie(SonarLintTestHarness harness, Path baseDir, Path... filePaths) {
    return startStandalonePython(harness, baseDir, builder -> {}, filePaths);
  }

  private static TrackedAnalysisWorkspace startStandalonePython(SonarLintTestHarness harness, Path baseDir,
    Consumer<SonarLintBackendBuilder> customize, Path... filePaths) {
    return startStandalone(harness, baseDir, TestPlugin.PYTHON, customize, filePaths);
  }

  private static TrackedAnalysisWorkspace startStandalone(SonarLintTestHarness harness, Path baseDir, Plugin plugin,
    Consumer<SonarLintBackendBuilder> customize, Path... filePaths) {
    var client = harness.newFakeClient()
      .withInitialFs(CONFIG_SCOPE_ID, baseDir, clientFileDtos(CONFIG_SCOPE_ID, baseDir, filePaths))
      .build();
    var builder = harness.newBackend()
      .withUnboundConfigScope(CONFIG_SCOPE_ID)
      .withStandaloneEmbeddedPluginAndEnabledLanguage(plugin);
    customize.accept(builder);
    return new TrackedAnalysisWorkspace(CONFIG_SCOPE_ID, client, builder.start(client));
  }

  private static void setTelemetryEnabled(SonarLintTestRpcServer backend, boolean enabled) {
    if (enabled) {
      backend.getTelemetryService().enableTelemetry();
    } else {
      backend.getTelemetryService().disableTelemetry();
    }
    await().untilAsserted(() -> assertTelemetryEnabled(backend, enabled));
  }

  private static void assertTelemetryEnabled(SonarLintTestRpcServer backend, boolean enabled) {
    assertThat(backend.getTelemetryService().getStatus().join().isEnabled()).isEqualTo(enabled);
  }

  private static RaisedIssueDto singleIssue(Map<URI, List<RaisedIssueDto>> issuesByFile, URI fileUri) {
    assertThat(issuesByFile.get(fileUri)).hasSize(1);
    return issuesByFile.get(fileUri).getFirst();
  }

  private static RaisedIssueDto findIssueByServerKey(List<RaisedIssueDto> issues, @Nullable String serverKey) {
    return issues.stream()
      .filter(issue -> Objects.equals(issue.getServerKey(), serverKey))
      .findFirst()
      .orElseThrow();
  }

  private static void assertAllKnownIssuesRaisedSent(TrackedAnalysisWorkspace workspace, Path relativePath, List<UUID> expectedIds) {
    var expected = expectedIds.stream()
      .map(id -> tuple(id, true))
      .toList();
    assertThat(workspace.loadKnownIssues(relativePath))
      .extracting(KnownFinding::getId, KnownFinding::isRaisedEventSent)
      .containsExactlyInAnyOrderElementsOf(expected);
  }

  private static void assertKnownIssueReappeared(TrackedAnalysisWorkspace workspace, Path relativePath, UUID expectedId, boolean expectedRaisedEventSent) {
    assertThat(workspace.loadKnownIssues(relativePath))
      .extracting(KnownFinding::getId, KnownFinding::getFixedAt, KnownFinding::isRaisedEventSent)
      .containsExactly(tuple(expectedId, null, expectedRaisedEventSent));
  }

  private static void assertConnectedKnownIssuesRaisedSent(TrackedAnalysisWorkspace workspace, Path relativePath, UUID openId, UUID resolvedId, UUID localId) {
    assertThat(workspace.loadKnownIssues(relativePath))
      .extracting(KnownFinding::getId, KnownFinding::isRaisedEventSent)
      .containsExactlyInAnyOrder(
        tuple(openId, true),
        tuple(resolvedId, false),
        tuple(localId, true));
  }

  private static RaisedIssueDto findIssueAtLine(List<RaisedIssueDto> issues, int line) {
    return issues.stream()
      .filter(issue -> isAtLine(issue, line))
      .findFirst()
      .orElseThrow();
  }

  private static boolean isAtLine(RaisedIssueDto issue, int line) {
    var textRange = issue.getTextRange();
    return textRange != null && textRange.getStartLine() == line;
  }

  private static void assertPreRolloutFixedIssue(KnownFinding known, UUID expectedId) {
    assertThat(known.getId()).isEqualTo(expectedId);
    assertThat(known.getFixedAt()).isNotNull();
    assertThat(known.isRaisedEventSent()).isFalse();
  }

  private static void assertAnnouncedFixedIssue(KnownFinding known, UUID expectedId) {
    assertThat(known.getId()).isEqualTo(expectedId);
    assertThat(known.getFixedAt()).isNotNull();
    assertThat(known.isRaisedEventSent()).isTrue();
  }
}

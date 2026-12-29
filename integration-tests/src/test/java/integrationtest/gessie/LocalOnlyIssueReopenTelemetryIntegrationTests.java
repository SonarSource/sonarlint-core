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
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import integrationtest.gessie.GessieIssueEvents.IssueEventRecord;
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.sonarsource.sonarlint.core.commons.IssueStatus;
import org.sonarsource.sonarlint.core.commons.LocalOnlyIssue;
import org.sonarsource.sonarlint.core.commons.LocalOnlyIssueResolution;
import org.sonarsource.sonarlint.core.commons.api.TextRangeWithHash;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.issue.ChangeIssueStatusParams;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.issue.ReopenAllIssuesForFileParams;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.issue.ReopenAllIssuesForFileResponse;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.issue.ReopenIssueParams;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.issue.ReopenIssueResponse;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.issue.ResolutionStatus;
import org.sonarsource.sonarlint.core.rpc.protocol.client.issue.RaisedIssueDto;
import org.sonarsource.sonarlint.core.telemetry.gessie.GessieSpringConfig;
import org.sonarsource.sonarlint.core.test.utils.SonarLintTestRpcServer;
import org.sonarsource.sonarlint.core.test.utils.junit5.SonarLintTest;
import org.sonarsource.sonarlint.core.test.utils.junit5.SonarLintTestHarness;
import org.sonarsource.sonarlint.core.test.utils.storage.ServerIssueFixtures.ServerIssueBuilder;
import uk.org.webcompere.systemstubs.jupiter.SystemStub;
import uk.org.webcompere.systemstubs.jupiter.SystemStubsExtension;
import uk.org.webcompere.systemstubs.properties.SystemProperties;
import utils.TrackedAnalysisWorkspace;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static integrationtest.gessie.GessieFixtures.CONFIG_SCOPE_ID;
import static integrationtest.gessie.GessieFixtures.CONNECTION_ID;
import static integrationtest.gessie.GessieFixtures.PROJECT_KEY;
import static integrationtest.gessie.GessieFixtures.TODO_MESSAGE;
import static integrationtest.gessie.GessieFixtures.TODO_RULE_KEY;
import static integrationtest.gessie.GessieFixtures.assertKnownIssueRaisedSent;
import static integrationtest.gessie.GessieFixtures.assertKnownIssuesRaisedSent;
import static integrationtest.gessie.GessieFixtures.startConnectedPython;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.awaitility.Awaitility.await;
import static org.sonarsource.sonarlint.core.test.utils.storage.ServerIssueFixtures.aServerIssue;
import static utils.AnalysisUtils.createFile;
import static utils.AnalysisUtils.editFile;

@ExtendWith(SystemStubsExtension.class)
class LocalOnlyIssueReopenTelemetryIntegrationTests {

  private static final String FILE_NAME = "file.py";
  private static final String SERVER_ISSUE_KEY = "server-issue-1";
  private static final String TODO_LINE = "# TODO local issue\n";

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
  void should_send_reintroduced_when_announced_local_only_issue_is_reopened(SonarLintTestHarness harness, @TempDir Path baseDir) {
    var filePath = createFile(baseDir, FILE_NAME, TODO_LINE);
    var relativePath = baseDir.relativize(filePath);
    var workspace = startConnectedPython(harness, baseDir, filePath, gessie::enableTelemetry);

    var issueId = analyzeAndAwaitRaised(workspace, filePath, relativePath).getId();

    workspace.backend().getIssueService()
      .changeStatus(new ChangeIssueStatusParams(CONFIG_SCOPE_ID, issueId.toString(), ResolutionStatus.ACCEPT, false))
      .join();
    assertThat(gessie.awaitSingleIssueBatch()).containsExactly(
      new IssueEventRecord(issueId, null, TODO_RULE_KEY, "accepted"));
    gessie.resetRequests();

    var response = workspace.backend().getIssueService()
      .reopenIssue(new ReopenIssueParams(CONFIG_SCOPE_ID, issueId.toString(), false))
      .join();

    assertThat(response.isSuccess()).isTrue();
    assertThat(gessie.awaitSingleIssueBatch()).containsExactly(
      new IssueEventRecord(issueId, null, TODO_RULE_KEY, "reintroduced"));
    assertKnownIssueRaisedSent(workspace, relativePath, issueId, true);
  }

  @SonarLintTest
  void should_send_raised_and_mark_sent_when_unannounced_local_only_issue_is_reopened(SonarLintTestHarness harness, @TempDir Path baseDir) {
    var filePath = createFile(baseDir, FILE_NAME, TODO_LINE);
    var relativePath = baseDir.relativize(filePath);
    var workspace = startConnectedPython(harness, baseDir, filePath, gessie::enableTelemetry);

    var issueId = analyzeUnannouncedAndResolveLocalOnly(workspace, filePath, relativePath);

    var response = workspace.backend().getIssueService()
      .reopenIssue(new ReopenIssueParams(CONFIG_SCOPE_ID, issueId.toString(), false))
      .join();

    assertThat(response.isSuccess()).isTrue();
    assertThat(gessie.awaitSingleIssueBatch()).containsExactly(
      new IssueEventRecord(issueId, null, TODO_RULE_KEY, "raised"));
    await().untilAsserted(() -> assertKnownIssueRaisedSent(workspace, relativePath, issueId, true));
  }

  @SonarLintTest
  void should_send_nothing_when_reopening_unknown_local_only_issue(SonarLintTestHarness harness) {
    var server = harness.newFakeSonarQubeServer().withProject(PROJECT_KEY).start();
    var backend = harness.newBackend()
      .withGessieTelemetryEnabled(gessie.baseUrl())
      .withSonarQubeConnection(CONNECTION_ID, server, GessieFixtures::configurePythonStorage)
      .withBoundConfigScope(CONFIG_SCOPE_ID, CONNECTION_ID, PROJECT_KEY)
      .start();

    var response = backend.getIssueService()
      .reopenIssue(new ReopenIssueParams(CONFIG_SCOPE_ID, UUID.randomUUID().toString(), false))
      .join();

    assertThat(response.isSuccess()).isFalse();
    gessie.assertNoIssueBatches();
  }

  @SonarLintTest
  void should_send_nothing_when_reopened_local_only_issue_has_no_known_finding(SonarLintTestHarness harness) {
    var server = harness.newFakeSonarQubeServer().withProject(PROJECT_KEY).start();
    var issueId = UUID.randomUUID();
    var orphanLocalOnlyIssue = resolvedLocalOnlyIssue(issueId, Path.of(FILE_NAME));
    var backend = harness.newBackend()
      .withGessieTelemetryEnabled(gessie.baseUrl())
      .withSonarQubeConnection(CONNECTION_ID, server, GessieFixtures::configurePythonStorage)
      .withBoundConfigScope(CONFIG_SCOPE_ID, CONNECTION_ID, PROJECT_KEY, storage -> storage.withLocalOnlyIssue(orphanLocalOnlyIssue))
      .start();

    var response = backend.getIssueService()
      .reopenIssue(new ReopenIssueParams(CONFIG_SCOPE_ID, issueId.toString(), false))
      .join();

    assertThat(response.isSuccess()).isTrue();
    gessie.assertNoIssueBatches();
  }

  @ParameterizedTest(name = "reopenAll={0}")
  @ValueSource(booleans = {false, true})
  @ExtendWith(SonarLintTestHarness.class)
  void should_send_nothing_when_anticipated_transitions_fails_on_local_only_reopen(
    boolean reopenAll, SonarLintTestHarness harness, @TempDir Path baseDir) {
    var filePath = createFile(baseDir, FILE_NAME, TODO_LINE);
    var relativePath = baseDir.relativize(filePath);
    var server = harness.newFakeSonarQubeServer().withProject(PROJECT_KEY).start();
    var workspace = startConnectedPython(harness, baseDir, filePath, server, gessie::enableTelemetry);

    var issueId = analyzeUnannouncedAndResolveLocalOnly(workspace, filePath, relativePath);
    server.getMockServer().stubFor(post("/api/issues/anticipated_transitions?projectKey=" + PROJECT_KEY)
      .willReturn(aResponse().withStatus(500)));

    var response = reopenLocalOnly(workspace.backend(), reopenAll, issueId, relativePath);

    assertThat(response)
      .failsWithin(Duration.ofSeconds(2))
      .withThrowableOfType(ExecutionException.class)
      .havingCause()
      .isInstanceOf(ResponseErrorException.class);
    gessie.assertNoIssueBatches();
    assertKnownIssueRaisedSent(workspace, relativePath, issueId, false);
    assertThat(workspace.backend().getLocalOnlyIssuesRepository().loadForFile(CONFIG_SCOPE_ID, relativePath))
      .extracting(LocalOnlyIssue::getId, LocalOnlyIssueReopenTelemetryIntegrationTests::resolutionStatus)
      .containsExactly(tuple(issueId, IssueStatus.ACCEPT));
  }

  @SonarLintTest
  void should_send_single_batch_for_reopen_all_with_mixed_announced_unannounced_and_missing_known_findings(
    SonarLintTestHarness harness, @TempDir Path baseDir) {
    var filePath = createFile(baseDir, FILE_NAME, "# TODO first issue\n");
    var relativePath = baseDir.relativize(filePath);
    var workspace = startConnectedPython(harness, baseDir, filePath, gessie::enableTelemetry);

    var firstId = analyzeAndAwaitRaised(workspace, filePath, relativePath).getId();

    gessie.stubEventsStatus(503);
    editFile(baseDir, FILE_NAME, """
      # TODO first issue
      # TODO second issue
      """);
    var issues = workspace.analyzeAllIssues(filePath.toUri());
    assertThat(issues).hasSize(2);
    var secondId = findIssueAtLine(issues, 2).getId();
    await().untilAsserted(() -> gessie.assertIssueBatchCount(3));
    assertKnownIssuesRaisedSent(workspace, relativePath, tuple(firstId, true), tuple(secondId, false));

    gessie.stubEventsStatus(202);
    gessie.resetRequests();
    workspace.backend().getIssueService()
      .changeStatus(new ChangeIssueStatusParams(CONFIG_SCOPE_ID, firstId.toString(), ResolutionStatus.ACCEPT, false))
      .join();
    assertThat(gessie.awaitSingleIssueBatch()).containsExactly(
      new IssueEventRecord(firstId, null, TODO_RULE_KEY, "accepted"));
    gessie.resetRequests();

    workspace.backend().getIssueService()
      .changeStatus(new ChangeIssueStatusParams(CONFIG_SCOPE_ID, secondId.toString(), ResolutionStatus.ACCEPT, false))
      .join();
    gessie.assertNoIssueBatches();

    workspace.backend().getLocalOnlyIssuesRepository()
      .storeLocalOnlyIssue(CONFIG_SCOPE_ID, resolvedLocalOnlyIssue(UUID.randomUUID(), relativePath));

    var response = workspace.backend().getIssueService()
      .reopenAllIssuesForFile(new ReopenAllIssuesForFileParams(CONFIG_SCOPE_ID, relativePath))
      .join();

    assertThat(response.isSuccess()).isTrue();
    assertThat(gessie.awaitSingleIssueBatch()).containsExactlyInAnyOrder(
      new IssueEventRecord(firstId, null, TODO_RULE_KEY, "reintroduced"),
      new IssueEventRecord(secondId, null, TODO_RULE_KEY, "raised"));
    await().untilAsserted(() -> assertKnownIssuesRaisedSent(workspace, relativePath, tuple(firstId, true), tuple(secondId, true)));
  }

  @SonarLintTest
  void should_skip_stale_local_only_row_matched_to_server_issue_on_reopen_all(SonarLintTestHarness harness, @TempDir Path baseDir) {
    var filePath = createFile(baseDir, FILE_NAME, """
      # TODO server issue
      # TODO local issue
      """);
    var relativePath = baseDir.relativize(filePath);
    var workspace = startConnectedPython(harness, baseDir, filePath, gessie::enableTelemetry, openTodoServerIssue());

    var issues = workspace.analyzeAllIssues(filePath.toUri());
    assertThat(issues).hasSize(2);
    var serverTrackedId = findIssueAtLine(issues, 1).getId();
    var localId = findIssueAtLine(issues, 2).getId();
    assertThat(gessie.awaitSingleIssueBatch()).containsExactlyInAnyOrder(
      new IssueEventRecord(serverTrackedId, SERVER_ISSUE_KEY, TODO_RULE_KEY, "raised"),
      new IssueEventRecord(localId, null, TODO_RULE_KEY, "raised"));
    await().untilAsserted(() -> assertKnownIssuesRaisedSent(workspace, relativePath, tuple(serverTrackedId, true), tuple(localId, true)));
    gessie.resetRequests();

    workspace.backend().getIssueService()
      .changeStatus(new ChangeIssueStatusParams(CONFIG_SCOPE_ID, localId.toString(), ResolutionStatus.ACCEPT, false))
      .join();
    assertThat(gessie.awaitSingleIssueBatch()).containsExactly(
      new IssueEventRecord(localId, null, TODO_RULE_KEY, "accepted"));
    gessie.resetRequests();

    workspace.backend().getLocalOnlyIssuesRepository()
      .storeLocalOnlyIssue(CONFIG_SCOPE_ID, resolvedLocalOnlyIssue(serverTrackedId, relativePath));

    var response = workspace.backend().getIssueService()
      .reopenAllIssuesForFile(new ReopenAllIssuesForFileParams(CONFIG_SCOPE_ID, relativePath))
      .join();

    assertThat(response.isSuccess()).isTrue();
    assertThat(gessie.awaitSingleIssueBatch()).containsExactly(
      new IssueEventRecord(localId, null, TODO_RULE_KEY, "reintroduced"));
  }

  @SonarLintTest
  void should_send_nothing_when_reopen_all_has_no_resolved_local_only_issues(SonarLintTestHarness harness, @TempDir Path baseDir) {
    var filePath = createFile(baseDir, FILE_NAME, TODO_LINE);
    var relativePath = baseDir.relativize(filePath);
    var workspace = startConnectedPython(harness, baseDir, filePath, gessie::enableTelemetry);

    analyzeAndAwaitRaised(workspace, filePath, relativePath);

    var response = workspace.backend().getIssueService()
      .reopenAllIssuesForFile(new ReopenAllIssuesForFileParams(CONFIG_SCOPE_ID, relativePath))
      .join();

    assertThat(response.isSuccess()).isFalse();
    gessie.assertNoIssueBatches();
  }

  private RaisedIssueDto analyzeAndAwaitRaised(TrackedAnalysisWorkspace workspace, Path filePath, Path relativePath) {
    var raisedIssue = workspace.analyzeSingleIssue(filePath.toUri());
    var issueId = raisedIssue.getId();
    assertThat(gessie.awaitSingleIssueBatch()).containsExactly(
      new IssueEventRecord(issueId, null, TODO_RULE_KEY, "raised"));
    await().untilAsserted(() -> assertKnownIssueRaisedSent(workspace, relativePath, issueId, true));
    gessie.resetRequests();
    return raisedIssue;
  }

  private UUID analyzeUnannouncedAndResolveLocalOnly(TrackedAnalysisWorkspace workspace, Path filePath, Path relativePath) {
    gessie.stubEventsStatus(503);
    var issueId = workspace.analyzeSingleIssue(filePath.toUri()).getId();
    await().untilAsserted(() -> gessie.assertIssueBatchCount(3));
    assertKnownIssueRaisedSent(workspace, relativePath, issueId, false);
    gessie.stubEventsStatus(202);
    gessie.resetRequests();

    workspace.backend().getIssueService()
      .changeStatus(new ChangeIssueStatusParams(CONFIG_SCOPE_ID, issueId.toString(), ResolutionStatus.ACCEPT, false))
      .join();
    gessie.assertNoIssueBatches();
    return issueId;
  }

  private static CompletableFuture<Boolean> reopenLocalOnly(
    SonarLintTestRpcServer backend, boolean reopenAll, UUID issueId, Path relativePath) {
    if (reopenAll) {
      return backend.getIssueService()
        .reopenAllIssuesForFile(new ReopenAllIssuesForFileParams(CONFIG_SCOPE_ID, relativePath))
        .thenApply(ReopenAllIssuesForFileResponse::isSuccess);
    }
    return backend.getIssueService()
      .reopenIssue(new ReopenIssueParams(CONFIG_SCOPE_ID, issueId.toString(), false))
      .thenApply(ReopenIssueResponse::isSuccess);
  }

  private static ServerIssueBuilder openTodoServerIssue() {
    return aServerIssue(SERVER_ISSUE_KEY)
      .withRuleKey(TODO_RULE_KEY)
      .withFilePath(FILE_NAME)
      .withMessage(TODO_MESSAGE)
      .withTextRange(new TextRangeWithHash(1, 0, 1, 19, ""))
      .open();
  }

  private static LocalOnlyIssue resolvedLocalOnlyIssue(UUID id, Path relativePath) {
    var resolution = new LocalOnlyIssueResolution(IssueStatus.ACCEPT, Instant.now().truncatedTo(ChronoUnit.MILLIS), null);
    return new LocalOnlyIssue(id, relativePath, null, null, TODO_RULE_KEY, TODO_MESSAGE, resolution);
  }

  private static RaisedIssueDto findIssueAtLine(List<RaisedIssueDto> issues, int line) {
    return issues.stream()
      .filter(issue -> isAtLine(issue, line))
      .findFirst()
      .orElseThrow();
  }

  private static IssueStatus resolutionStatus(LocalOnlyIssue issue) {
    var resolution = issue.getResolution();
    return resolution != null ? resolution.getStatus() : null;
  }

  private static boolean isAtLine(RaisedIssueDto issue, int line) {
    var textRange = issue.getTextRange();
    return textRange != null && textRange.getStartLine() == line;
  }
}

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
import java.util.List;
import java.util.concurrent.ExecutionException;
import javax.annotation.Nullable;
import integrationtest.gessie.GessieIssueEvents.IssueEventRecord;
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.sonarsource.sonarlint.core.commons.IssueStatus;
import org.sonarsource.sonarlint.core.commons.api.TextRangeWithHash;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.issue.ChangeIssueStatusParams;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.issue.ReopenIssueParams;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.issue.ResolutionStatus;
import org.sonarsource.sonarlint.core.rpc.protocol.client.issue.RaisedIssueDto;
import org.sonarsource.sonarlint.core.serverconnection.issues.ServerIssue;
import org.sonarsource.sonarlint.core.telemetry.gessie.GessieSpringConfig;
import org.sonarsource.sonarlint.core.test.utils.SonarLintBackendFixture.SonarLintBackendBuilder;
import org.sonarsource.sonarlint.core.test.utils.SonarLintTestRpcServer;
import org.sonarsource.sonarlint.core.test.utils.junit5.SonarLintTest;
import org.sonarsource.sonarlint.core.test.utils.junit5.SonarLintTestHarness;
import org.sonarsource.sonarlint.core.test.utils.storage.ServerIssueFixtures.ServerIssueBuilder;
import uk.org.webcompere.systemstubs.jupiter.SystemStub;
import uk.org.webcompere.systemstubs.jupiter.SystemStubsExtension;
import uk.org.webcompere.systemstubs.properties.SystemProperties;
import utils.TestPlugin;
import utils.TrackedAnalysisWorkspace;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static integrationtest.gessie.GessieFixtures.CONFIG_SCOPE_ID;
import static integrationtest.gessie.GessieFixtures.CONNECTION_ID;
import static integrationtest.gessie.GessieFixtures.MAIN_BRANCH;
import static integrationtest.gessie.GessieFixtures.PROJECT_KEY;
import static integrationtest.gessie.GessieFixtures.TODO_MESSAGE;
import static integrationtest.gessie.GessieFixtures.TODO_RULE_KEY;
import static integrationtest.gessie.GessieFixtures.assertKnownIssueRaisedSent;
import static integrationtest.gessie.GessieFixtures.configurePythonStorage;
import static integrationtest.gessie.GessieFixtures.startConnectedPython;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.awaitility.Awaitility.await;
import static org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.BackendCapability.SERVER_SENT_EVENTS;
import static org.sonarsource.sonarlint.core.test.utils.storage.ServerIssueFixtures.aServerIssue;
import static utils.AnalysisUtils.createFile;
import static utils.TrackedAnalysisWorkspace.clientFileDto;

@ExtendWith(SystemStubsExtension.class)
class IssueResolutionTelemetryIntegrationTests {

  private static final String FILE_NAME = "file.py";
  private static final String FIRST_SCOPE_ID = "scope-1";
  private static final String SECOND_SCOPE_ID = "scope-2";
  private static final String SERVER_ISSUE_KEY = "server-issue-1";
  private static final String TODO_LINE = "# TODO server issue\n";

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
  void should_send_reintroduced_when_announced_server_issue_is_reopened(SonarLintTestHarness harness, @TempDir Path baseDir) {
    var filePath = createFile(baseDir, FILE_NAME, TODO_LINE);
    var relativePath = baseDir.relativize(filePath);
    var workspace = startConnectedPython(harness, baseDir, filePath, gessie::enableTelemetry, openTodoServerIssue());

    var raisedIssue = analyzeAndAwaitRaised(workspace, filePath, relativePath, SERVER_ISSUE_KEY);

    workspace.backend().getIssueService()
      .changeStatus(new ChangeIssueStatusParams(CONFIG_SCOPE_ID, SERVER_ISSUE_KEY, ResolutionStatus.ACCEPT, false))
      .join();
    assertThat(gessie.awaitSingleIssueBatch()).containsExactly(
      new IssueEventRecord(raisedIssue.getId(), SERVER_ISSUE_KEY, TODO_RULE_KEY, "accepted"));
    gessie.resetRequests();

    var response = workspace.backend().getIssueService()
      .reopenIssue(new ReopenIssueParams(CONFIG_SCOPE_ID, SERVER_ISSUE_KEY, false))
      .join();

    assertThat(response.isSuccess()).isTrue();
    assertThat(gessie.awaitSingleIssueBatch()).containsExactly(
      new IssueEventRecord(raisedIssue.getId(), SERVER_ISSUE_KEY, TODO_RULE_KEY, "reintroduced"));
    assertKnownIssueRaisedSent(workspace, relativePath, raisedIssue.getId(), true);
  }

  @SonarLintTest
  void should_send_raised_and_mark_sent_when_unannounced_server_issue_is_reopened(SonarLintTestHarness harness, @TempDir Path baseDir) {
    var filePath = createFile(baseDir, FILE_NAME, TODO_LINE);
    var relativePath = baseDir.relativize(filePath);
    var workspace = startConnectedPython(harness, baseDir, filePath, gessie::enableTelemetry, resolvedTodoServerIssue());

    var trackedIssue = workspace.analyzeSingleIssue(filePath.toUri());
    assertThat(trackedIssue.isResolved()).isTrue();
    gessie.assertNoIssueBatches();
    assertKnownIssueRaisedSent(workspace, relativePath, trackedIssue.getId(), false);

    var response = workspace.backend().getIssueService()
      .reopenIssue(new ReopenIssueParams(CONFIG_SCOPE_ID, SERVER_ISSUE_KEY, false))
      .join();

    assertThat(response.isSuccess()).isTrue();
    assertThat(gessie.awaitSingleIssueBatch()).containsExactly(
      new IssueEventRecord(trackedIssue.getId(), SERVER_ISSUE_KEY, TODO_RULE_KEY, "raised"));
    await().untilAsserted(() -> assertKnownIssueRaisedSent(workspace, relativePath, trackedIssue.getId(), true));
  }

  @SonarLintTest
  void should_keep_raised_event_sent_false_when_gessie_returns_503_on_server_reopen(SonarLintTestHarness harness, @TempDir Path baseDir) {
    gessie.stubEventsStatus(503);
    var filePath = createFile(baseDir, FILE_NAME, TODO_LINE);
    var relativePath = baseDir.relativize(filePath);
    var workspace = startConnectedPython(harness, baseDir, filePath, gessie::enableTelemetry, resolvedTodoServerIssue());

    var trackedIssue = workspace.analyzeSingleIssue(filePath.toUri());
    assertKnownIssueRaisedSent(workspace, relativePath, trackedIssue.getId(), false);

    var response = workspace.backend().getIssueService()
      .reopenIssue(new ReopenIssueParams(CONFIG_SCOPE_ID, SERVER_ISSUE_KEY, false))
      .join();

    assertThat(response.isSuccess()).isTrue();
    await().untilAsserted(() -> gessie.assertIssueBatchCount(3));
    assertKnownIssueRaisedSent(workspace, relativePath, trackedIssue.getId(), false);
  }

  @SonarLintTest
  void should_send_nothing_when_reopened_server_issue_has_no_known_finding(SonarLintTestHarness harness) {
    var server = harness.newFakeSonarQubeServer().withProject(PROJECT_KEY).start();
    var backend = harness.newBackend()
      .withGessieTelemetryEnabled(gessie.baseUrl())
      .withSonarQubeConnection(CONNECTION_ID, server, storage -> configurePythonStorage(storage, resolvedTodoServerIssue()))
      .withBoundConfigScope(CONFIG_SCOPE_ID, CONNECTION_ID, PROJECT_KEY)
      .start();

    var response = backend.getIssueService()
      .reopenIssue(new ReopenIssueParams(CONFIG_SCOPE_ID, SERVER_ISSUE_KEY, false))
      .join();

    assertThat(response.isSuccess()).isTrue();
    gessie.assertNoIssueBatches();
  }

  @SonarLintTest
  void should_send_nothing_when_server_issue_is_reopened_externally_via_sse(SonarLintTestHarness harness, @TempDir Path baseDir) {
    var filePath = createFile(baseDir, FILE_NAME, TODO_LINE);
    var relativePath = baseDir.relativize(filePath);
    var server = harness.newFakeSonarQubeServer("2025.1")
      .withServerSentEventsEnabled()
      .withProject(PROJECT_KEY, project -> project.withBranch(MAIN_BRANCH))
      .start();
    var workspace = startConnectedPython(harness, baseDir, filePath, server, this::enableGessieAndSse, resolvedTodoServerIssue());

    var trackedIssue = workspace.analyzeSingleIssue(filePath.toUri());
    assertThat(trackedIssue.isResolved()).isTrue();
    gessie.assertNoIssueBatches();
    assertKnownIssueRaisedSent(workspace, relativePath, trackedIssue.getId(), false);

    server.pushEvent("""
      event: IssueChanged
      data: {\
      "projectKey": "projectKey",\
      "issues": [{\
        "issueKey": "server-issue-1",\
        "branchName": "main"\
      }],\
      "resolved": false\
      }

      """);

    await().untilAsserted(() -> assertServerIssueResolvedStatus(workspace.backend(), false));
    gessie.assertNoIssueBatches();

    var reanalyzedIssue = workspace.analyzeSingleIssue(filePath.toUri());

    assertThat(reanalyzedIssue.isResolved()).isFalse();
    gessie.assertNoIssueBatches();
    assertKnownIssueRaisedSent(workspace, relativePath, trackedIssue.getId(), false);
  }

  @SonarLintTest
  void should_send_nothing_when_server_reopen_request_fails(SonarLintTestHarness harness, @TempDir Path baseDir) {
    var filePath = createFile(baseDir, FILE_NAME, TODO_LINE);
    var relativePath = baseDir.relativize(filePath);
    var server = harness.newFakeSonarQubeServer()
      .withResponseCodes(rc -> rc.withIssueTransitionStatusCode(404))
      .withProject(PROJECT_KEY)
      .start();
    var workspace = startConnectedPython(harness, baseDir, filePath, server, gessie::enableTelemetry, resolvedTodoServerIssue());

    var trackedIssue = workspace.analyzeSingleIssue(filePath.toUri());
    assertKnownIssueRaisedSent(workspace, relativePath, trackedIssue.getId(), false);

    var response = workspace.backend().getIssueService()
      .reopenIssue(new ReopenIssueParams(CONFIG_SCOPE_ID, SERVER_ISSUE_KEY, false));

    assertThat(response)
      .failsWithin(Duration.ofSeconds(2))
      .withThrowableOfType(ExecutionException.class)
      .havingCause()
      .isInstanceOf(ResponseErrorException.class);
    gessie.assertNoIssueBatches();
    assertKnownIssueRaisedSent(workspace, relativePath, trackedIssue.getId(), false);
  }

  @SonarLintTest
  void should_send_nothing_and_keep_raised_event_sent_false_when_gessie_is_disabled(SonarLintTestHarness harness, @TempDir Path baseDir) {
    systemProperties.set(GessieSpringConfig.PROPERTY_GESSIE_ENDPOINT, gessie.baseUrl());
    var filePath = createFile(baseDir, FILE_NAME, TODO_LINE);
    var relativePath = baseDir.relativize(filePath);
    var workspace = startConnectedPython(harness, baseDir, filePath, builder -> {}, resolvedTodoServerIssue());

    var trackedIssue = workspace.analyzeSingleIssue(filePath.toUri());
    assertKnownIssueRaisedSent(workspace, relativePath, trackedIssue.getId(), false);

    var response = workspace.backend().getIssueService()
      .reopenIssue(new ReopenIssueParams(CONFIG_SCOPE_ID, SERVER_ISSUE_KEY, false))
      .join();

    assertThat(response.isSuccess()).isTrue();
    gessie.assertNoIssueBatches();
    assertKnownIssueRaisedSent(workspace, relativePath, trackedIssue.getId(), false);
  }

  @SonarLintTest
  void should_only_emit_and_update_the_reopened_scope_when_two_scopes_share_a_server_issue(
    SonarLintTestHarness harness, @TempDir Path firstBaseDir, @TempDir Path secondBaseDir) {
    var setup = startTwoScopesSharingServerIssue(harness, firstBaseDir, secondBaseDir, resolvedTodoServerIssue());
    gessie.assertNoIssueBatches();

    var response = setup.backend().getIssueService()
      .reopenIssue(new ReopenIssueParams(FIRST_SCOPE_ID, SERVER_ISSUE_KEY, false))
      .join();

    assertThat(response.isSuccess()).isTrue();
    assertThat(gessie.awaitSingleIssueBatch()).containsExactly(
      new IssueEventRecord(setup.firstIssue().getId(), SERVER_ISSUE_KEY, TODO_RULE_KEY, "raised"));
    await().untilAsserted(() -> setup.assertFirstRaisedSent(true));
    setup.assertSecondRaisedSent(false);
  }

  @ParameterizedTest(name = "serverIssue={0}, status={1} -> {2}")
  @CsvSource({
    "true, ACCEPT, accepted",
    "true, WONT_FIX, accepted",
    "true, FALSE_POSITIVE, false-positive",
    "false, ACCEPT, accepted",
    "false, FALSE_POSITIVE, false-positive"
  })
  @ExtendWith(SonarLintTestHarness.class)
  void should_send_resolution_event_when_announced_issue_is_resolved(
    boolean isServerIssue, ResolutionStatus status, String expectedResolution, SonarLintTestHarness harness, @TempDir Path baseDir) {
    var filePath = createFile(baseDir, FILE_NAME, TODO_LINE);
    var relativePath = baseDir.relativize(filePath);
    var expectedServerKey = isServerIssue ? SERVER_ISSUE_KEY : null;
    var workspace = startWorkspace(harness, baseDir, filePath, isServerIssue);

    var raisedIssue = analyzeAndAwaitRaised(workspace, filePath, relativePath, expectedServerKey);

    var issueKey = isServerIssue ? SERVER_ISSUE_KEY : raisedIssue.getId().toString();
    workspace.backend().getIssueService()
      .changeStatus(new ChangeIssueStatusParams(CONFIG_SCOPE_ID, issueKey, status, false))
      .join();

    assertThat(gessie.awaitSingleIssueBatch()).containsExactly(
      new IssueEventRecord(raisedIssue.getId(), expectedServerKey, TODO_RULE_KEY, expectedResolution));
    assertKnownIssueRaisedSent(workspace, relativePath, raisedIssue.getId(), true);
  }

  @ParameterizedTest(name = "serverIssue={0}")
  @ValueSource(booleans = {true, false})
  @ExtendWith(SonarLintTestHarness.class)
  void should_send_nothing_when_unannounced_issue_is_resolved(boolean isServerIssue, SonarLintTestHarness harness, @TempDir Path baseDir) {
    gessie.stubEventsStatus(503);
    var filePath = createFile(baseDir, FILE_NAME, TODO_LINE);
    var relativePath = baseDir.relativize(filePath);
    var workspace = startWorkspace(harness, baseDir, filePath, isServerIssue);

    var trackedIssue = workspace.analyzeSingleIssue(filePath.toUri());
    await().untilAsserted(() -> gessie.assertIssueBatchCount(3));
    assertKnownIssueRaisedSent(workspace, relativePath, trackedIssue.getId(), false);
    gessie.stubEventsStatus(202);
    gessie.resetRequests();

    var issueKey = isServerIssue ? SERVER_ISSUE_KEY : trackedIssue.getId().toString();
    workspace.backend().getIssueService()
      .changeStatus(new ChangeIssueStatusParams(CONFIG_SCOPE_ID, issueKey, ResolutionStatus.ACCEPT, false))
      .join();

    gessie.assertNoIssueBatches();
    assertKnownIssueRaisedSent(workspace, relativePath, trackedIssue.getId(), false);
  }

  @SonarLintTest
  void should_send_nothing_when_resolved_server_issue_has_no_known_finding(SonarLintTestHarness harness) {
    var server = harness.newFakeSonarQubeServer().withProject(PROJECT_KEY).start();
    var backend = harness.newBackend()
      .withGessieTelemetryEnabled(gessie.baseUrl())
      .withSonarQubeConnection(CONNECTION_ID, server, storage -> configurePythonStorage(storage, openTodoServerIssue()))
      .withBoundConfigScope(CONFIG_SCOPE_ID, CONNECTION_ID, PROJECT_KEY)
      .start();

    backend.getIssueService()
      .changeStatus(new ChangeIssueStatusParams(CONFIG_SCOPE_ID, SERVER_ISSUE_KEY, ResolutionStatus.ACCEPT, false))
      .join();

    gessie.assertNoIssueBatches();
  }

  @SonarLintTest
  void should_send_nothing_when_server_issue_is_resolved_externally_via_sse(SonarLintTestHarness harness, @TempDir Path baseDir) {
    var filePath = createFile(baseDir, FILE_NAME, TODO_LINE);
    var relativePath = baseDir.relativize(filePath);
    var server = harness.newFakeSonarQubeServer("2025.1")
      .withServerSentEventsEnabled()
      .withProject(PROJECT_KEY, project -> project.withBranch(MAIN_BRANCH))
      .start();
    var workspace = startConnectedPython(harness, baseDir, filePath, server, this::enableGessieAndSse, openTodoServerIssue());

    var raisedIssue = analyzeAndAwaitRaised(workspace, filePath, relativePath, SERVER_ISSUE_KEY);

    server.pushEvent("""
      event: IssueChanged
      data: {\
      "projectKey": "projectKey",\
      "issues": [{\
        "issueKey": "server-issue-1",\
        "branchName": "main"\
      }],\
      "resolved": true\
      }

      """);

    await().untilAsserted(() -> assertServerIssueResolvedStatus(workspace.backend(), true));
    gessie.assertNoIssueBatches();

    var reanalyzedIssue = workspace.analyzeSingleIssue(filePath.toUri());

    assertThat(reanalyzedIssue.isResolved()).isTrue();
    gessie.assertNoIssueBatches();
    assertKnownIssueRaisedSent(workspace, relativePath, raisedIssue.getId(), true);
  }

  @SonarLintTest
  void should_send_nothing_when_server_change_status_request_fails(SonarLintTestHarness harness, @TempDir Path baseDir) {
    var filePath = createFile(baseDir, FILE_NAME, TODO_LINE);
    var relativePath = baseDir.relativize(filePath);
    var server = harness.newFakeSonarQubeServer()
      .withResponseCodes(rc -> rc.withIssueTransitionStatusCode(404))
      .withProject(PROJECT_KEY)
      .start();
    var workspace = startConnectedPython(harness, baseDir, filePath, server, gessie::enableTelemetry, openTodoServerIssue());

    analyzeAndAwaitRaised(workspace, filePath, relativePath, SERVER_ISSUE_KEY);

    var response = workspace.backend().getIssueService()
      .changeStatus(new ChangeIssueStatusParams(CONFIG_SCOPE_ID, SERVER_ISSUE_KEY, ResolutionStatus.ACCEPT, false));

    assertThat(response)
      .failsWithin(Duration.ofSeconds(2))
      .withThrowableOfType(ExecutionException.class)
      .havingCause()
      .isInstanceOf(ResponseErrorException.class);
    gessie.assertNoIssueBatches();
  }

  @SonarLintTest
  void should_send_nothing_when_local_only_change_status_request_fails(SonarLintTestHarness harness, @TempDir Path baseDir) {
    var filePath = createFile(baseDir, FILE_NAME, TODO_LINE);
    var relativePath = baseDir.relativize(filePath);
    var server = harness.newFakeSonarQubeServer().withProject(PROJECT_KEY).start();
    var workspace = startConnectedPython(harness, baseDir, filePath, server, gessie::enableTelemetry);

    var raisedIssue = analyzeAndAwaitRaised(workspace, filePath, relativePath, null);
    server.getMockServer().stubFor(post("/api/issues/anticipated_transitions?projectKey=" + PROJECT_KEY)
      .willReturn(aResponse().withStatus(500)));

    var response = workspace.backend().getIssueService()
      .changeStatus(new ChangeIssueStatusParams(CONFIG_SCOPE_ID, raisedIssue.getId().toString(), ResolutionStatus.ACCEPT, false));

    assertThat(response)
      .failsWithin(Duration.ofSeconds(2))
      .withThrowableOfType(ExecutionException.class)
      .havingCause()
      .isInstanceOf(ResponseErrorException.class);
    gessie.assertNoIssueBatches();
  }

  @SonarLintTest
  void should_only_emit_for_the_resolved_scope_when_two_scopes_share_a_server_issue(
    SonarLintTestHarness harness, @TempDir Path firstBaseDir, @TempDir Path secondBaseDir) {
    var setup = startTwoScopesSharingServerIssue(harness, firstBaseDir, secondBaseDir, openTodoServerIssue());
    await().untilAsserted(() -> gessie.assertIssueBatchCount(2));
    await().untilAsserted(() -> setup.assertFirstRaisedSent(true));
    await().untilAsserted(() -> setup.assertSecondRaisedSent(true));
    gessie.resetRequests();

    setup.backend().getIssueService()
      .changeStatus(new ChangeIssueStatusParams(FIRST_SCOPE_ID, SERVER_ISSUE_KEY, ResolutionStatus.ACCEPT, false))
      .join();

    assertThat(gessie.awaitSingleIssueBatch()).containsExactly(
      new IssueEventRecord(setup.firstIssue().getId(), SERVER_ISSUE_KEY, TODO_RULE_KEY, "accepted"));
  }

  private TrackedAnalysisWorkspace startWorkspace(SonarLintTestHarness harness, Path baseDir, Path filePath, boolean withOpenServerIssue) {
    return withOpenServerIssue
      ? startConnectedPython(harness, baseDir, filePath, gessie::enableTelemetry, openTodoServerIssue())
      : startConnectedPython(harness, baseDir, filePath, gessie::enableTelemetry);
  }

  private RaisedIssueDto analyzeAndAwaitRaised(TrackedAnalysisWorkspace workspace, Path filePath, Path relativePath, @Nullable String expectedServerKey) {
    var raisedIssue = workspace.analyzeSingleIssue(filePath.toUri());
    var issueId = raisedIssue.getId();
    assertThat(gessie.awaitSingleIssueBatch()).containsExactly(
      new IssueEventRecord(issueId, expectedServerKey, TODO_RULE_KEY, "raised"));
    await().untilAsserted(() -> assertKnownIssueRaisedSent(workspace, relativePath, issueId, true));
    gessie.resetRequests();
    return raisedIssue;
  }

  private TwoScopeSetup startTwoScopesSharingServerIssue(
    SonarLintTestHarness harness, Path firstBaseDir, Path secondBaseDir, ServerIssueBuilder serverIssue) {
    var firstFile = createFile(firstBaseDir, FILE_NAME, TODO_LINE);
    var secondFile = createFile(secondBaseDir, FILE_NAME, TODO_LINE);
    var client = harness.newFakeClient()
      .withInitialFs(FIRST_SCOPE_ID, firstBaseDir, List.of(clientFileDto(FIRST_SCOPE_ID, firstBaseDir, firstFile)))
      .withInitialFs(SECOND_SCOPE_ID, secondBaseDir, List.of(clientFileDto(SECOND_SCOPE_ID, secondBaseDir, secondFile)))
      .build();
    var server = harness.newFakeSonarQubeServer().withProject(PROJECT_KEY).start();
    var backend = harness.newBackend()
      .withGessieTelemetryEnabled(gessie.baseUrl())
      .withConnectedEmbeddedPluginAndEnabledLanguage(TestPlugin.PYTHON)
      .withSonarQubeConnection(CONNECTION_ID, server, storage -> configurePythonStorage(storage, serverIssue))
      .withBoundConfigScope(FIRST_SCOPE_ID, CONNECTION_ID, PROJECT_KEY)
      .withBoundConfigScope(SECOND_SCOPE_ID, CONNECTION_ID, PROJECT_KEY)
      .start(client);
    var firstWorkspace = new TrackedAnalysisWorkspace(FIRST_SCOPE_ID, client, backend);
    var secondWorkspace = new TrackedAnalysisWorkspace(SECOND_SCOPE_ID, client, backend);
    var firstIssue = firstWorkspace.analyzeSingleIssue(firstFile.toUri());
    var secondIssue = secondWorkspace.analyzeSingleIssue(secondFile.toUri());
    assertThat(firstIssue.getId()).isNotEqualTo(secondIssue.getId());
    return new TwoScopeSetup(backend, firstWorkspace, secondWorkspace,
      firstBaseDir.relativize(firstFile), secondBaseDir.relativize(secondFile), firstIssue, secondIssue);
  }

  private record TwoScopeSetup(
    SonarLintTestRpcServer backend,
    TrackedAnalysisWorkspace firstWorkspace,
    TrackedAnalysisWorkspace secondWorkspace,
    Path firstRelativePath,
    Path secondRelativePath,
    RaisedIssueDto firstIssue,
    RaisedIssueDto secondIssue) {

    void assertFirstRaisedSent(boolean expected) {
      assertKnownIssueRaisedSent(firstWorkspace, firstRelativePath, firstIssue.getId(), expected);
    }

    void assertSecondRaisedSent(boolean expected) {
      assertKnownIssueRaisedSent(secondWorkspace, secondRelativePath, secondIssue.getId(), expected);
    }
  }

  private void enableGessieAndSse(SonarLintBackendBuilder builder) {
    gessie.enableTelemetry(builder);
    builder.withBackendCapability(SERVER_SENT_EVENTS);
  }

  private static ServerIssueBuilder openTodoServerIssue() {
    return baseTodoServerIssue().open();
  }

  private static ServerIssueBuilder resolvedTodoServerIssue() {
    return baseTodoServerIssue().resolved(IssueStatus.ACCEPT);
  }

  private static ServerIssueBuilder baseTodoServerIssue() {
    return aServerIssue(SERVER_ISSUE_KEY)
      .withRuleKey(TODO_RULE_KEY)
      .withFilePath(FILE_NAME)
      .withMessage(TODO_MESSAGE)
      .withTextRange(new TextRangeWithHash(1, 0, 1, 19, ""));
  }

  private static void assertServerIssueResolvedStatus(SonarLintTestRpcServer backend, boolean expectedResolved) {
    var issues = backend.getIssueStorageService().connection(CONNECTION_ID).project(PROJECT_KEY).findings().load(MAIN_BRANCH, Path.of(FILE_NAME));
    assertThat(issues)
      .extracting(ServerIssue::getKey, ServerIssue::isResolved)
      .containsOnly(tuple(SERVER_ISSUE_KEY, expectedResolved));
  }
}

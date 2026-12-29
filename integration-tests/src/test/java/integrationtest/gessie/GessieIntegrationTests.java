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
import com.github.tomakehurst.wiremock.matching.EqualToPattern;
import com.github.tomakehurst.wiremock.stubbing.Scenario;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;
import org.sonarsource.sonarlint.core.telemetry.gessie.GessieSpringConfig;
import org.sonarsource.sonarlint.core.test.utils.junit5.SonarLintTest;
import org.sonarsource.sonarlint.core.test.utils.junit5.SonarLintTestHarness;
import uk.org.webcompere.systemstubs.jupiter.SystemStubsExtension;
import utils.TestPlugin;
import utils.TrackedAnalysisWorkspace;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.moreThanOrExactly;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static integrationtest.gessie.GessieFixtures.CONFIG_SCOPE_ID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static utils.AnalysisUtils.createFile;
import static utils.TrackedAnalysisWorkspace.clientFileDtos;

@ExtendWith(SystemStubsExtension.class)
class GessieIntegrationTests {

  private static final String IDE_ENDPOINT = "/ide";
  private static final String FAILED_ONCE = "Failed once";

  @RegisterExtension
  static WireMockExtension gessieEndpointMock = WireMockExtension.newInstance()
    .options(wireMockConfig().dynamicPort())
    .build();

  @BeforeEach
  void setUp() {
    gessieEndpointMock.stubFor(post(IDE_ENDPOINT).willReturn(aResponse().withStatus(202)));
    System.setProperty("sonarlint.http.retry.interval.seconds", "0");
    System.setProperty(GessieSpringConfig.PROPERTY_GESSIE_API_KEY, "value");
  }

  @AfterEach
  void tearDown() {
    System.clearProperty("sonarlint.http.retry.interval.seconds");
    System.clearProperty(GessieSpringConfig.PROPERTY_GESSIE_API_KEY);
  }

  @SonarLintTest
  void it_should_send_startup_event(SonarLintTestHarness harness) throws URISyntaxException, IOException {
    harness.newBackend()
      .withGessieTelemetryEnabled(gessieEndpointMock.baseUrl())
      .start();

    var fileContent = getTestJson("GessieRequest");
    await().untilAsserted(() -> gessieEndpointMock.verify(postRequestedFor(urlEqualTo(IDE_ENDPOINT))
      .withHeader("x-api-key", new EqualToPattern("value"))
      .withRequestBody(equalToJson(fileContent, true, true))));
  }

  @SonarLintTest
  void it_should_not_send_anything_if_gessie_telemetry_is_disabled(SonarLintTestHarness harness) {
    harness.newBackend()
      .start();

    await().untilAsserted(() -> gessieEndpointMock.verify(0, anyRequestedFor(urlEqualTo(IDE_ENDPOINT))));
  }

  @SonarLintTest
  void it_should_retry_503_error(SonarLintTestHarness harness) throws URISyntaxException, IOException {
    gessieEndpointMock.stubFor(post("/ide")
      .inScenario("Retry")
      .whenScenarioStateIs(Scenario.STARTED)
      .willSetStateTo(FAILED_ONCE)
      .willReturn(aResponse().withStatus(503)));
    gessieEndpointMock.stubFor(post("/ide")
      .inScenario("Retry")
      .whenScenarioStateIs(FAILED_ONCE)
      .willReturn(aResponse().withStatus(202)));

    harness.newBackend()
      .withGessieTelemetryEnabled(gessieEndpointMock.baseUrl())
      .start();

    var fileContent = getTestJson("GessieRequest");
    await().atMost(15, TimeUnit.SECONDS)
      .untilAsserted(() -> gessieEndpointMock.verify(2, postRequestedFor(urlEqualTo(IDE_ENDPOINT))
      .withHeader("x-api-key", new EqualToPattern("value"))
      .withRequestBody(equalToJson(fileContent, true, true))));
  }

  @SonarLintTest
  void it_should_retry_503_error_only_twice(SonarLintTestHarness harness) throws URISyntaxException, IOException {
    gessieEndpointMock.stubFor(post("/ide")
      .willReturn(aResponse().withStatus(503)));

    harness.newBackend()
      .withGessieTelemetryEnabled(gessieEndpointMock.baseUrl())
      .start();

    var fileContent = getTestJson("GessieRequest");
    // Wait for timeframe enough for more than 2 retries.
    await().timeout(5, TimeUnit.SECONDS)
      .pollDelay(2, TimeUnit.SECONDS)
      .untilAsserted(() -> gessieEndpointMock.verify(3, postRequestedFor(urlEqualTo(IDE_ENDPOINT))
      .withHeader("x-api-key", new EqualToPattern("value"))
      .withRequestBody(equalToJson(fileContent, true, true))));
  }

  @SonarLintTest
  void should_retry_the_same_issue_batch_before_sending_the_next(SonarLintTestHarness harness, @TempDir Path baseDir) {
    var batch = postRequestedFor(urlEqualTo(IDE_ENDPOINT)).withRequestBody(matchingJsonPath("$.events"));
    gessieEndpointMock.stubFor(post(IDE_ENDPOINT).withRequestBody(matchingJsonPath("$.events"))
      .inScenario("Issue batch retry").whenScenarioStateIs(Scenario.STARTED).willSetStateTo(FAILED_ONCE)
      .willReturn(aResponse().withStatus(503).withHeader("Retry-After", "1")));
    var first = createFile(baseDir, "first.py", "# TODO first\n");
    var next = createFile(baseDir, "next.py", "# TODO next\n");
    var workspace = startPython(harness, baseDir, first, next);

    var firstIssue = workspace.analyzeSingleIssue(first.toUri());
    await().untilAsserted(() -> gessieEndpointMock.verify(batch));
    var nextIssue = workspace.analyzeSingleIssue(next.toUri());

    verifyBatchAttempts(firstIssue.getId(), 2, nextIssue.getId());
  }

  @SonarLintTest
  void should_send_the_next_issue_batch_after_exhausting_retries(SonarLintTestHarness harness, @TempDir Path baseDir) {
    var batch = postRequestedFor(urlEqualTo(IDE_ENDPOINT)).withRequestBody(matchingJsonPath("$.events"));
    var states = List.of(Scenario.STARTED, FAILED_ONCE, "Failed twice", "Failed three times");
    for (var attempt = 0; attempt < 3; attempt++) {
      gessieEndpointMock.stubFor(post(IDE_ENDPOINT).withRequestBody(matchingJsonPath("$.events"))
        .inScenario("Exhausted retries").whenScenarioStateIs(states.get(attempt)).willSetStateTo(states.get(attempt + 1))
        .willReturn(aResponse().withStatus(503)));
    }
    var first = createFile(baseDir, "first.py", "# TODO first\n");
    var next = createFile(baseDir, "next.py", "# TODO next\n");
    var workspace = startPython(harness, baseDir, first, next);

    var firstIssue = workspace.analyzeSingleIssue(first.toUri());
    await().untilAsserted(() -> gessieEndpointMock.verify(moreThanOrExactly(1), batch));
    var nextIssue = workspace.analyzeSingleIssue(next.toUri());

    verifyBatchAttempts(firstIssue.getId(), 3, nextIssue.getId());
  }

  @SonarLintTest
  void should_not_retry_the_issue_batch_after_shutdown(SonarLintTestHarness harness, @TempDir Path baseDir) {
    var batch = postRequestedFor(urlEqualTo(IDE_ENDPOINT)).withRequestBody(matchingJsonPath("$.events"));
    gessieEndpointMock.stubFor(post(IDE_ENDPOINT).withRequestBody(matchingJsonPath("$.events"))
      .willReturn(aResponse().withStatus(503).withHeader("Retry-After", "2")));
    var file = createFile(baseDir, "file.py", "# TODO first\n");
    var workspace = startPython(harness, baseDir, file);
    var backend = workspace.backend();

    workspace.analyzeSingleIssue(file.toUri());
    // On a loaded machine a retry may be sent before the shutdown, so do not expect exactly one request.
    await().untilAsserted(() -> gessieEndpointMock.verify(moreThanOrExactly(1), batch));
    // The test shuts this backend down itself: the harness must not do it a second time.
    harness.getBackends().remove(backend);
    try {
      assertThat(backend.requestShutdown()).succeedsWithin(Duration.ofSeconds(20));
      var shutdownReturnedAt = Instant.now();

      // Wait past Retry-After to catch any surviving scheduled POST.
      await().during(3, TimeUnit.SECONDS).untilAsserted(() -> assertThat(gessieEndpointMock.findAll(batch))
        .noneMatch(sent -> sent.getLoggedDate().toInstant().isAfter(shutdownReturnedAt)));
    } finally {
      backend.closeTransport();
    }
  }

  private static TrackedAnalysisWorkspace startPython(SonarLintTestHarness harness, Path baseDir, Path... files) {
    var client = harness.newFakeClient()
      .withInitialFs(CONFIG_SCOPE_ID, baseDir, clientFileDtos(CONFIG_SCOPE_ID, baseDir, files))
      .build();
    var backend = harness.newBackend()
      .withGessieTelemetryEnabled(gessieEndpointMock.baseUrl())
      .withUnboundConfigScope(CONFIG_SCOPE_ID)
      .withStandaloneEmbeddedPluginAndEnabledLanguage(TestPlugin.PYTHON)
      .start(client);
    return new TrackedAnalysisWorkspace(CONFIG_SCOPE_ID, client, backend);
  }

  private static void verifyBatchAttempts(UUID firstIssueId, int attempts, UUID nextIssueId) {
    var issueBatches = postRequestedFor(urlEqualTo(IDE_ENDPOINT)).withRequestBody(matchingJsonPath("$.events"));
    await().untilAsserted(() -> {
      var requests = gessieEndpointMock.findAll(issueBatches);
      assertThat(requests).hasSize(attempts + 1);
      assertThat(requests.getFirst().getBodyAsString()).contains(firstIssueId.toString());
      assertThat(requests.subList(1, attempts)).allSatisfy(retry ->
        assertThat(retry.getBody()).isEqualTo(requests.getFirst().getBody()));
      assertThat(requests.getLast().getBodyAsString()).contains(nextIssueId.toString());
    });
  }

  private String getTestJson(String fileName) throws URISyntaxException, IOException {
    var resource = Objects.requireNonNull(getClass().getResource("/response/gessie/GessieIntegrationTests/" + fileName + ".json"))
      .toURI();
    return Files.readString(Path.of(resource));
  }

}

/*
 * SonarLint Core - Medium Tests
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
package mediumtest.gessie;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import com.github.tomakehurst.wiremock.matching.EqualToPattern;
import com.github.tomakehurst.wiremock.stubbing.Scenario;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.sonarsource.sonarlint.core.telemetry.gessie.GessieService;
import org.sonarsource.sonarlint.core.telemetry.gessie.GessieSpringConfig;
import org.sonarsource.sonarlint.core.telemetry.gessie.IssueStatusChange;
import org.sonarsource.sonarlint.core.test.utils.junit5.SonarLintTest;
import org.sonarsource.sonarlint.core.test.utils.junit5.SonarLintTestHarness;
import uk.org.webcompere.systemstubs.jupiter.SystemStubsExtension;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.moreThanOrExactly;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.awaitility.Awaitility.await;

@ExtendWith(SystemStubsExtension.class)
class GessieIntegrationMediumTests {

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
  void should_retry_the_same_issue_batch_before_sending_the_next(SonarLintTestHarness harness) {
    var service = issueEventService(harness);
    var first = issueChange();
    var next = issueChange();
    gessieEndpointMock.stubFor(post(IDE_ENDPOINT).withRequestBody(containing(first.issueKeyFromIde().toString()))
      .inScenario("Issue batch retry").whenScenarioStateIs(Scenario.STARTED).willSetStateTo(FAILED_ONCE)
      .willReturn(aResponse().withStatus(503).withHeader("Retry-After", "1")));

    service.issueStatusChanged(List.of(first, issueChange()), () -> {});
    await().untilAsserted(() -> gessieEndpointMock.verify(postRequestedFor(urlEqualTo(IDE_ENDPOINT))
      .withRequestBody(containing(first.issueKeyFromIde().toString()))));
    service.issueStatusChanged(List.of(next), () -> {});

    verifyBatchAttempts(first, 2, next);
  }

  @SonarLintTest
  void should_send_the_next_issue_batch_after_exhausting_retries(SonarLintTestHarness harness) {
    var service = issueEventService(harness);
    var first = issueChange();
    var next = issueChange();
    gessieEndpointMock.stubFor(post(IDE_ENDPOINT).withRequestBody(containing(first.issueKeyFromIde().toString()))
      .willReturn(aResponse().withStatus(503)));

    service.issueStatusChanged(List.of(first), () -> {});
    service.issueStatusChanged(List.of(next), () -> {});

    verifyBatchAttempts(first, 3, next);
  }

  @SonarLintTest
  void should_cancel_the_issue_retry_during_shutdown(SonarLintTestHarness harness) {
    var service = issueEventService(harness);
    var batch = matchingJsonPath("$.events");
    gessieEndpointMock.stubFor(post(IDE_ENDPOINT).withRequestBody(batch)
      .willReturn(aResponse().withStatus(503).withHeader("Retry-After", "2")));

    service.issueStatusChanged(List.of(issueChange()), () -> {});
    var request = postRequestedFor(urlEqualTo(IDE_ENDPOINT)).withRequestBody(batch);
    // On a loaded machine the retry may legitimately be sent before the shutdown starts, so do not expect exactly one request.
    await().untilAsserted(() -> gessieEndpointMock.verify(moreThanOrExactly(1), request));
    // Attempts allowed: the first one plus 2 retries. If all were already sent, no retry is pending and the test would check nothing.
    var attemptsSentBeforeShutdown = gessieEndpointMock.findAll(request).size();
    assumeTrue(attemptsSentBeforeShutdown < 3, "all attempts were sent before the shutdown started, there is no retry left to cancel");
    service.shutdown();
    var shutdownReturnedAt = Instant.now();

    // Keep the HTTP client open past Retry-After to catch any surviving scheduled POST: nothing may be sent once shutdown returned.
    await().during(3, TimeUnit.SECONDS).untilAsserted(() -> assertThat(gessieEndpointMock.findAll(request))
      .noneMatch(sent -> sent.getLoggedDate().toInstant().isAfter(shutdownReturnedAt)));
  }

  private static GessieService issueEventService(SonarLintTestHarness harness) {
    return harness.newBackend().withGessieTelemetryEnabled(gessieEndpointMock.baseUrl()).start()
      .getApplicationContext().getBean(GessieService.class);
  }

  private static IssueStatusChange issueChange() {
    return new IssueStatusChange(UUID.randomUUID(), null, "java:S1234", IssueStatusChange.Resolution.RAISED);
  }

  private static void verifyBatchAttempts(IssueStatusChange first, int attempts, IssueStatusChange next) {
    var issueBatches = postRequestedFor(urlEqualTo(IDE_ENDPOINT)).withRequestBody(matchingJsonPath("$.events"));
    await().untilAsserted(() -> {
      var requests = gessieEndpointMock.findAll(issueBatches);
      assertThat(requests).hasSize(attempts + 1);
      assertThat(requests.getFirst().getBodyAsString()).contains(first.issueKeyFromIde().toString());
      assertThat(requests.subList(1, attempts)).allSatisfy(retry ->
        assertThat(retry.getBody()).isEqualTo(requests.getFirst().getBody()));
      assertThat(requests.getLast().getBodyAsString()).contains(next.issueKeyFromIde().toString());
    });
  }

  private String getTestJson(String fileName) throws URISyntaxException, IOException {
    var resource = Objects.requireNonNull(getClass().getResource("/response/gessie/GessieIntegrationMediumTests/" + fileName + ".json"))
      .toURI();
    return Files.readString(Path.of(resource));
  }

}

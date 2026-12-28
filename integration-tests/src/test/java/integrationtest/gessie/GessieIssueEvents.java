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
import com.github.tomakehurst.wiremock.stubbing.ServeEvent;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import javax.annotation.Nullable;
import org.sonarsource.sonarlint.core.test.utils.SonarLintBackendFixture.SonarLintBackendBuilder;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

final class GessieIssueEvents {

  private final WireMockExtension endpoint;

  GessieIssueEvents(WireMockExtension endpoint) {
    this.endpoint = endpoint;
  }

  String baseUrl() {
    return endpoint.baseUrl();
  }

  void enableTelemetry(SonarLintBackendBuilder builder) {
    builder.withGessieTelemetryEnabled(endpoint.baseUrl());
  }

  void stubAccepted() {
    endpoint.stubFor(post("/ide").willReturn(aResponse().withStatus(202)));
  }

  void stubEventsStatus(int status) {
    endpoint.stubFor(post("/ide")
      .withRequestBody(matchingJsonPath("$.events"))
      .willReturn(aResponse().withStatus(status)));
  }

  void resetRequests() {
    endpoint.resetRequests();
  }

  List<IssueEventRecord> awaitSingleIssueBatch() {
    await().untilAsserted(() -> assertIssueBatchCount(1));
    return issueBatches().getFirst();
  }

  void assertIssueBatchCount(int expectedCount) {
    assertThat(issueBatches()).hasSize(expectedCount);
  }

  void assertNoIssueBatches() {
    await().during(Duration.ofMillis(300)).untilAsserted(this::assertEmptyIssueBatches);
  }

  List<List<IssueEventRecord>> issueBatches() {
    return endpoint.getAllServeEvents().stream()
      .map(GessieIssueEvents::parseRequestBody)
      .filter(json -> json.has("events"))
      .map(GessieIssueEvents::parseBatch)
      .toList();
  }

  private void assertEmptyIssueBatches() {
    assertThat(issueBatches()).isEmpty();
  }

  private static JsonObject parseRequestBody(ServeEvent event) {
    return JsonParser.parseString(event.getRequest().getBodyAsString()).getAsJsonObject();
  }

  private static List<IssueEventRecord> parseBatch(JsonObject body) {
    var result = new ArrayList<IssueEventRecord>();
    for (var element : body.getAsJsonArray("events")) {
      var event = element.getAsJsonObject();
      assertThat(event.getAsJsonObject("metadata").get("event_type").getAsString())
        .isEqualTo("Analytics.Editor.IdeIssueStatusChanged");
      var payload = event.getAsJsonObject("event_payload");
      assertThat(payload.has("issue_key_from_server")).isTrue();
      var serverKeyElement = payload.get("issue_key_from_server");
      var serverKey = serverKeyElement.isJsonNull() ? null : serverKeyElement.getAsString();
      result.add(new IssueEventRecord(
        UUID.fromString(payload.get("issue_key_from_ide").getAsString()),
        serverKey,
        payload.get("rule_key").getAsString(),
        payload.get("resolution").getAsString()));
    }
    return result;
  }

  record IssueEventRecord(UUID issueKeyFromIde, @Nullable String issueKeyFromServer, String ruleKey, String resolution) {
  }
}

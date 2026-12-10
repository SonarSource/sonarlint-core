/*
 * SonarLint Core - Telemetry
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
package org.sonarsource.sonarlint.core.telemetry.gessie;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import com.github.tomakehurst.wiremock.matching.EqualToPattern;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;
import javax.annotation.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.sonarsource.sonarlint.core.commons.log.SonarLintLogTester;
import org.sonarsource.sonarlint.core.http.HttpClientProvider;
import org.sonarsource.sonarlint.core.telemetry.MachineIdProvider;
import org.sonarsource.sonarlint.core.telemetry.TelemetryLocalStorageManager;
import org.sonarsource.sonarlint.core.telemetry.gessie.IssueStatusChange.Resolution;
import org.sonarsource.sonarlint.core.telemetry.gessie.event.GessieEvent;
import org.sonarsource.sonarlint.core.telemetry.gessie.event.GessieMetadata;
import org.sonarsource.sonarlint.core.telemetry.gessie.event.payload.MessagePayload;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.sonarsource.sonarlint.core.telemetry.gessie.event.GessieMetadata.GessieSource;
import static org.sonarsource.sonarlint.core.telemetry.gessie.event.GessieMetadata.SonarLintDomain;

class GessieHttpClientTests {

  private static final String IDE_ENDPOINT = "/ide";
  private static final String MACHINE_ID = "97323cbb-914c-49e2-b603-9260861dbb7b";
  private static final String INSTALLATION_ID = "1b4ab807-d005-42b8-8ddd-ba5ab68a1770";

  private final MachineIdProvider machineIdProvider = mock(MachineIdProvider.class);
  private final TelemetryLocalStorageManager telemetryLocalStorageManager = mock(TelemetryLocalStorageManager.class);

  private GessieHttpClient tested;

  @RegisterExtension
  private static final SonarLintLogTester logTester = new SonarLintLogTester();

  @RegisterExtension
  static WireMockExtension mockGessie = WireMockExtension.newInstance()
    .options(wireMockConfig().dynamicPort())
    .build();

  @BeforeEach
  void setUp() {
    when(machineIdProvider.getMachineId()).thenReturn(MACHINE_ID);
    when(telemetryLocalStorageManager.ideInstallationId()).thenReturn(INSTALLATION_ID);
    tested = new GessieHttpClient(HttpClientProvider.forTesting(), mockGessie.baseUrl(), "value", machineIdProvider, telemetryLocalStorageManager);
  }

  @Test
  void should_upload_accepted_payload() throws URISyntaxException, IOException {
    mockGessie.stubFor(post(IDE_ENDPOINT)
      .willReturn(aResponse().withStatus(202)));

    tested.postEvent(getPayload());

    var fileContent = getTestJson("GessieRequest");
    await().untilAsserted(() -> mockGessie.verify(postRequestedFor(urlEqualTo(IDE_ENDPOINT))
        .withHeader("x-api-key", new EqualToPattern("value"))
      .withRequestBody(equalToJson(fileContent))));
  }

  @Test
  void should_upload_one_request_with_a_complete_event_per_issue_change() {
    mockGessie.stubFor(post(IDE_ENDPOINT).willReturn(aResponse().withStatus(202)));
    var raised = new IssueStatusChangedPayload(UUID.randomUUID(), "server-issue", "java:S1234", Resolution.RAISED, "4.19.0");
    var fixed = new IssueStatusChangedPayload(UUID.randomUUID(), null, "java:S5678", Resolution.FIXED, "4.19.0");
    var reintroduced = new IssueStatusChangedPayload(UUID.randomUUID(), null, "java:S1234", Resolution.REINTRODUCED, "4.19.0");
    var accepted = new IssueStatusChangedPayload(UUID.randomUUID(), "another-server-issue", "java:S5678", Resolution.ACCEPTED, "4.19.0");
    var falsePositive = new IssueStatusChangedPayload(UUID.randomUUID(), null, "java:S1234", Resolution.FALSE_POSITIVE, "4.19.0");
    var events = Stream.of(raised, fixed, reintroduced, accepted, falsePositive)
      .map(issue -> new GessieEvent(issueEventMetadata(), issue))
      .toList();

    tested.postEventsWithoutRetries(events, () -> true);

    var body = singlePostedEvent();
    assertThat(body.keySet()).containsExactly("events");
    assertThat(body.getAsJsonArray("events")).containsExactly(
      expectedIssueEvent(events.get(0), "raised", MACHINE_ID, INSTALLATION_ID),
      expectedIssueEvent(events.get(1), "fixed", MACHINE_ID, INSTALLATION_ID),
      expectedIssueEvent(events.get(2), "reintroduced", MACHINE_ID, INSTALLATION_ID),
      expectedIssueEvent(events.get(3), "accepted", MACHINE_ID, INSTALLATION_ID),
      expectedIssueEvent(events.get(4), "false-positive", MACHINE_ID, INSTALLATION_ID));
    verify(machineIdProvider).getMachineId();
    verify(telemetryLocalStorageManager).ideInstallationId();
  }

  @Test
  void should_keep_a_single_issue_event_in_the_batch_with_explicit_null_identity() {
    when(machineIdProvider.getMachineId()).thenReturn(null);
    when(telemetryLocalStorageManager.ideInstallationId()).thenReturn(null);
    mockGessie.stubFor(post(IDE_ENDPOINT).willReturn(aResponse().withStatus(202)));
    var issue = new IssueStatusChangedPayload(UUID.randomUUID(), null, "java:S1234", Resolution.RAISED, "4.19.0");
    var event = new GessieEvent(issueEventMetadata(), issue);

    tested.postEventsWithoutRetries(List.of(event), () -> true);

    var body = singlePostedEvent();
    assertThat(body.keySet()).containsExactly("events");
    assertThat(body.getAsJsonArray("events")).containsExactly(expectedIssueEvent(event, "raised", null, null));
  }

  @Test
  void should_reject_an_empty_batch_without_resolving_identity() {
    assertThatIllegalArgumentException().isThrownBy(() -> tested.postEventsWithoutRetries(List.of(), () -> true));

    verifyNoInteractions(machineIdProvider, telemetryLocalStorageManager);
  }

  @Test
  void should_skip_post_and_payload_log_if_cancelled_during_preparation() {
    var maySend = new AtomicBoolean(true);
    when(telemetryLocalStorageManager.ideInstallationId()).thenAnswer(invocation -> {
      maySend.set(false);
      return INSTALLATION_ID;
    });
    var loggingClient = spy(tested);
    doReturn(true).when(loggingClient).isTelemetryLogEnabled();

    assertThat(loggingClient.postEventsWithoutRetries(List.of(getPayload()), maySend::get)).isCancelled();
    mockGessie.verify(0, postRequestedFor(urlEqualTo(IDE_ENDPOINT)));
    assertThat(logTester.logs()).isEmpty();
  }

  @Test
  void should_send_a_failed_issue_batch_only_once() throws Exception {
    mockGessie.stubFor(post(IDE_ENDPOINT).willReturn(aResponse().withStatus(503)));
    var issue = new IssueStatusChangedPayload(UUID.randomUUID(), null, "java:S1234", Resolution.RAISED, "4.19.0");
    var event = new GessieEvent(issueEventMetadata(), issue);

    try (var response = tested.postEventsWithoutRetries(List.of(event), () -> true).get(15, TimeUnit.SECONDS)) {
      assertThat(response.code()).isEqualTo(503);
    }

    mockGessie.verify(1, postRequestedFor(urlEqualTo(IDE_ENDPOINT))
      .withHeader("x-api-key", new EqualToPattern("value")));
    assertThat(singlePostedEvent().getAsJsonArray("events")).containsExactly(expectedIssueEvent(event, "raised", MACHINE_ID, INSTALLATION_ID));
  }

  @Test
  void should_handle_400_error_gracefully() throws URISyntaxException, IOException {
    mockGessie.stubFor(post(IDE_ENDPOINT)
      .willReturn(aResponse().withStatus(400)));

    tested.postEvent(new GessieEvent(null, null));

    var invalidRequest = getTestJson("InvalidRequest");
    await().untilAsserted(() -> mockGessie.verify(postRequestedFor(urlEqualTo(IDE_ENDPOINT))
      .withHeader("x-api-key", new EqualToPattern("value"))
      .withRequestBody(equalToJson(invalidRequest))));
    verifyNoInteractions(machineIdProvider, telemetryLocalStorageManager);
  }

  @Test
  void should_handle_403_error_gracefully() throws URISyntaxException, IOException {
    mockGessie.stubFor(post(IDE_ENDPOINT)
      .willReturn(aResponse().withStatus(403)));

    tested.postEvent(getPayload());

    var fileContent = getTestJson("GessieRequest");
    await().untilAsserted(() -> mockGessie.verify(postRequestedFor(urlEqualTo(IDE_ENDPOINT))
      .withHeader("x-api-key", new EqualToPattern("value"))
      .withRequestBody(equalToJson(fileContent))));
  }

  @Test
  void should_serialize_a_null_machine_id_as_explicit_null() {
    when(machineIdProvider.getMachineId()).thenReturn(null);
    mockGessie.stubFor(post(IDE_ENDPOINT).willReturn(aResponse().withStatus(202)));

    tested.postEvent(getPayload());

    await().untilAsserted(() -> mockGessie.verify(postRequestedFor(urlEqualTo(IDE_ENDPOINT))
      .withRequestBody(containing("\"machine_id\":null"))));
  }

  @Test
  void should_keep_identity_fields_already_in_a_single_payload() {
    mockGessie.stubFor(post(IDE_ENDPOINT).willReturn(aResponse().withStatus(202)));
    var payload = JsonParser.parseString("""
      {"machine_id":"payload-machine","ide_installation_id":null}
      """).getAsJsonObject();
    tested.postEvent(new GessieEvent(getPayload().metadata(), payload));

    assertThat(singlePostedEvent().getAsJsonObject("event_payload")).isEqualTo(payload);
  }

  private static GessieMetadata issueEventMetadata() {
    return new GessieMetadata(UUID.randomUUID(), new GessieSource(SonarLintDomain.VS_CODE),
      "Analytics.Editor.IdeIssueStatusChanged", "1761821877867", "1");
  }

  private static JsonObject singlePostedEvent() {
    var request = postRequestedFor(urlEqualTo(IDE_ENDPOINT));
    await().untilAsserted(() -> mockGessie.verify(1, request));
    return JsonParser.parseString(mockGessie.findAll(request).get(0).getBodyAsString()).getAsJsonObject();
  }

  private static JsonObject expectedIssueEvent(GessieEvent event, String resolution, @Nullable String machineId, @Nullable String installationId) {
    var metadata = new JsonObject();
    metadata.addProperty("event_id", event.metadata().eventId().toString());
    metadata.addProperty("event_type", "Analytics.Editor.IdeIssueStatusChanged");
    metadata.addProperty("event_timestamp", event.metadata().eventTimestamp());
    metadata.addProperty("event_version", "1");
    var source = new JsonObject();
    source.addProperty("domain", "VSCode");
    metadata.add("source", source);

    var issue = (IssueStatusChangedPayload) event.eventPayload();
    var row = new JsonObject();
    row.addProperty("issue_key_from_ide", issue.issueKeyFromIde().toString());
    row.addProperty("issue_key_from_server", issue.issueKeyFromServer());
    row.addProperty("rule_key", issue.ruleKey());
    row.addProperty("resolution", resolution);
    row.addProperty("sonarlint_version", issue.sonarlintVersion());
    row.addProperty("machine_id", machineId);
    row.addProperty("ide_installation_id", installationId);
    var envelope = new JsonObject();
    envelope.add("metadata", metadata);
    envelope.add("event_payload", row);
    return envelope;
  }

  private String getTestJson(String fileName) throws URISyntaxException, IOException {
    var resource = Objects.requireNonNull(getClass().getResource("/response/gessie/GessieHttpClientTest/" + fileName + ".json"))
      .toURI();
    return Files.readString(Path.of(resource));
  }

  private static GessieEvent getPayload() {
    return new GessieEvent(
      new GessieMetadata(UUID.fromString("a36e25e8-5a92-4b5d-93b4-ba0045947b4c"),
        new GessieSource(SonarLintDomain.INTELLIJ),
        "Analytics.Test.TestEvent",
        "1761821877867",
        "0"),
      new MessagePayload("Test event", "test")
    );
  }
}

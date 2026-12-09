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
import java.util.Set;
import java.util.UUID;
import javax.annotation.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.sonarsource.sonarlint.core.commons.log.SonarLintLogTester;
import org.sonarsource.sonarlint.core.http.HttpClientProvider;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.InitializeParams;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.TelemetryClientConstantAttributesDto;
import org.sonarsource.sonarlint.core.telemetry.MachineIdProvider;
import org.sonarsource.sonarlint.core.telemetry.TelemetryLocalStorageManager;
import org.sonarsource.sonarlint.core.telemetry.common.TelemetryUserSetting;
import org.sonarsource.sonarlint.core.telemetry.gessie.event.GessieEvent;
import org.sonarsource.sonarlint.core.telemetry.gessie.event.GessieMetadata;
import org.sonarsource.sonarlint.core.telemetry.gessie.event.payload.IssueStatusChange;
import org.sonarsource.sonarlint.core.telemetry.gessie.event.payload.IssueStatusChange.Resolution;
import org.sonarsource.sonarlint.core.telemetry.gessie.event.payload.MessagePayload;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.BackendCapability.GESSIE_TELEMETRY;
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
  void should_upload_issue_changes_in_one_ordered_array() {
    mockGessie.stubFor(post(IDE_ENDPOINT).willReturn(aResponse().withStatus(202)));
    var raised = new IssueStatusChange(UUID.randomUUID(), "server-issue", "java:S1234", Resolution.RAISED);
    var fixed = new IssueStatusChange(UUID.randomUUID(), null, "java:S5678", Resolution.FIXED);
    var reintroduced = new IssueStatusChange(UUID.randomUUID(), null, "java:S1234", Resolution.REINTRODUCED);
    var accepted = new IssueStatusChange(UUID.randomUUID(), "another-server-issue", "java:S5678", Resolution.ACCEPTED);
    var falsePositive = new IssueStatusChange(UUID.randomUUID(), null, "java:S1234", Resolution.FALSE_POSITIVE);

    gessieService().issueStatusChanged(List.of(raised, fixed, reintroduced, accepted, falsePositive));

    var event = singlePostedEvent();
    assertThat(event.keySet()).containsExactlyInAnyOrder("metadata", "event_payload");
    var metadata = event.getAsJsonObject("metadata");
    assertThat(metadata.get("event_type").getAsString()).isEqualTo("Analytics.Editor.IdeIssueStatusChanged");
    assertThat(UUID.fromString(metadata.get("event_id").getAsString())).isNotNull();
    assertThat(metadata.get("event_timestamp").getAsLong()).isPositive();
    assertThat(event.getAsJsonArray("event_payload")).containsExactly(
      expectedIssue(raised, "raised", MACHINE_ID, INSTALLATION_ID),
      expectedIssue(fixed, "fixed", MACHINE_ID, INSTALLATION_ID),
      expectedIssue(reintroduced, "reintroduced", MACHINE_ID, INSTALLATION_ID),
      expectedIssue(accepted, "accepted", MACHINE_ID, INSTALLATION_ID),
      expectedIssue(falsePositive, "false-positive", MACHINE_ID, INSTALLATION_ID));
    verify(machineIdProvider).getMachineId();
    verify(telemetryLocalStorageManager).ideInstallationId();
  }

  @Test
  void should_keep_a_single_issue_in_an_array_with_explicit_null_identity() {
    when(machineIdProvider.getMachineId()).thenReturn(null);
    when(telemetryLocalStorageManager.ideInstallationId()).thenReturn(null);
    mockGessie.stubFor(post(IDE_ENDPOINT).willReturn(aResponse().withStatus(202)));
    var issue = new IssueStatusChange(UUID.randomUUID(), null, "java:S1234", Resolution.RAISED);

    gessieService().issueStatusChanged(List.of(issue));

    assertThat(singlePostedEvent().getAsJsonArray("event_payload"))
      .containsExactly(expectedIssue(issue, "raised", null, null));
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

  private GessieService gessieService() {
    var params = mock(InitializeParams.class);
    when(params.getBackendCapabilities()).thenReturn(Set.of(GESSIE_TELEMETRY));
    when(params.getTelemetryConstantAttributes()).thenReturn(new TelemetryClientConstantAttributesDto("vscode", "VS Code", "4.19.0", "1.95.0", null));
    var setting = mock(TelemetryUserSetting.class);
    when(setting.isTelemetryEnabledByUser()).thenReturn(true);
    return new GessieService(params, tested, setting);
  }

  private static JsonObject singlePostedEvent() {
    var request = postRequestedFor(urlEqualTo(IDE_ENDPOINT));
    await().untilAsserted(() -> mockGessie.verify(1, request));
    return JsonParser.parseString(mockGessie.findAll(request).get(0).getBodyAsString()).getAsJsonObject();
  }

  private static JsonObject expectedIssue(IssueStatusChange issue, String resolution, @Nullable String machineId, @Nullable String installationId) {
    var row = new JsonObject();
    row.addProperty("issue_key_from_ide", issue.issueKeyFromIde().toString());
    row.addProperty("issue_key_from_server", issue.issueKeyFromServer());
    row.addProperty("rule_key", issue.ruleKey());
    row.addProperty("resolution", resolution);
    row.addProperty("sonarlint_version", "4.19.0");
    row.addProperty("machine_id", machineId);
    row.addProperty("ide_installation_id", installationId);
    return row;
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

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
package integrationtest;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import org.apache.commons.lang3.SystemUtils;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;
import org.sonarsource.sonarlint.core.commons.KnownFinding;
import org.sonarsource.sonarlint.core.commons.LineWithHash;
import org.sonarsource.sonarlint.core.commons.api.TextRangeWithHash;
import org.sonarsource.sonarlint.core.commons.log.SonarLintLogTester;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.analysis.AnalyzeFilesAndTrackParams;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.config.binding.BindingSuggestionOrigin;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.file.DidUpdateFileSystemParams;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.hotspot.OpenHotspotInBrowserParams;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.InitializeParams;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.TelemetryMigrationDto;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.rules.StandaloneRuleConfigDto;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.rules.UpdateStandaloneRulesConfigurationParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.issue.RaisedIssueDto;
import org.sonarsource.sonarlint.core.rpc.protocol.client.log.LogParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.telemetry.AcceptedBindingSuggestionParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.telemetry.AddQuickFixAppliedForRuleParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.telemetry.AddReportedRulesParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.telemetry.AnalysisDoneOnSingleLanguageParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.telemetry.AnalysisReportingTriggeredParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.telemetry.AnalysisReportingType;
import org.sonarsource.sonarlint.core.rpc.protocol.client.telemetry.DevNotificationsClickedParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.telemetry.FindingsFilteredParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.telemetry.FixSuggestionResolvedParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.telemetry.FixSuggestionStatus;
import org.sonarsource.sonarlint.core.rpc.protocol.client.telemetry.HelpAndFeedbackClickedParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.telemetry.IdeLabsExternalLinkClickedParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.telemetry.IdeLabsFeedbackLinkClickedParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.telemetry.McpTransportMode;
import org.sonarsource.sonarlint.core.rpc.protocol.client.telemetry.McpTransportModeUsedParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.telemetry.TelemetryClientLiveAttributesResponse;
import org.sonarsource.sonarlint.core.rpc.protocol.client.telemetry.ToolCalledParams;
import org.sonarsource.sonarlint.core.rpc.protocol.common.ClientFileDto;
import org.sonarsource.sonarlint.core.rpc.protocol.common.Language;
import org.sonarsource.sonarlint.core.serverconnection.issues.KnownFindingsRepository;
import org.sonarsource.sonarlint.core.telemetry.InternalDebug;
import org.sonarsource.sonarlint.core.telemetry.TelemetryLocalStorage;
import org.sonarsource.sonarlint.core.telemetry.TelemetryLocalStorageManager;
import org.sonarsource.sonarlint.core.test.utils.SonarLintBackendFixture;
import org.sonarsource.sonarlint.core.test.utils.SonarLintTestRpcServer;
import org.sonarsource.sonarlint.core.test.utils.junit5.SonarLintTest;
import org.sonarsource.sonarlint.core.test.utils.junit5.SonarLintTestHarness;
import org.sonarsource.sonarlint.core.test.utils.plugins.Plugin;
import utils.TestPlugin;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.delete;
import static com.github.tomakehurst.wiremock.client.WireMock.deleteRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.matching;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static java.util.Collections.emptyMap;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.sonarsource.sonarlint.core.telemetry.TelemetrySpringConfig.PROPERTY_TELEMETRY_ENDPOINT;
import static utils.AnalysisUtils.analyzeFileAndGetIssue;
import static utils.AnalysisUtils.analyzeFileAndGetIssues;
import static utils.AnalysisUtils.analyzeFilesAndVerifyNoIssues;

class TelemetryIntegrationTests {

  private static final String CONFIG_SCOPE = "configScope";

  // the test thread also writes the telemetry file, which may log
  @RegisterExtension
  private static final SonarLintLogTester logTester = new SonarLintLogTester();

  @RegisterExtension
  static WireMockExtension telemetryEndpointMock = WireMockExtension.newInstance()
    .options(wireMockConfig().dynamicPort())
    .build();

  private boolean oldDebugValue;

  @BeforeAll
  static void mockTelemetryEndpoint() {
    System.setProperty("sonarlint.internal.nodejs.forcedPath", "/path/to/nodeJS");
    System.setProperty("sonarlint.internal.nodejs.forcedVersion", "v3.1.4");
    telemetryEndpointMock.stubFor(post("/sonarlint-telemetry").willReturn(aResponse().withStatus(200)));
  }

  @AfterAll
  static void clearTelemetryEndpoint() {
    System.clearProperty(PROPERTY_TELEMETRY_ENDPOINT);
    System.clearProperty("sonarlint.internal.telemetry.initialDelay");
    System.clearProperty("sonarlint.internal.nodejs.forcedPath");
    System.clearProperty("sonarlint.internal.nodejs.forcedVersion");
  }

  @BeforeEach
  void saveInternalDebugFlag() {
    this.oldDebugValue = InternalDebug.isEnabled();
    InternalDebug.setEnabled(true);
  }

  @AfterEach
  void tearDown() {
    InternalDebug.setEnabled(oldDebugValue);
  }

  @SonarLintTest
  void it_should_not_create_telemetry_file_if_telemetry_disabled_by_system_property(SonarLintTestHarness harness) throws ExecutionException, InterruptedException {
    var backend = harness.newBackend()
      .withSonarQubeConnection("connectionId", "http://localhost:12345", storage -> storage.withProject("projectKey", project -> project.withMainBranch("master")))
      .withBoundConfigScope("scopeId", "connectionId", "projectKey")
      .start();

    assertThat(backend.getTelemetryService().getStatus().get().isEnabled()).isFalse();

    backend.getHotspotService().openHotspotInBrowser(new OpenHotspotInBrowserParams("scopeId", "ab12ef45"));
    assertThat(backend.telemetryFilePath()).doesNotExist();
  }

  @SonarLintTest
  void it_should_not_enable_telemetry_if_disabled_by_system_property(SonarLintTestHarness harness) throws ExecutionException, InterruptedException {
    System.setProperty("sonarlint.internal.telemetry.initialDelay", "0");

    var fakeClient = harness.newFakeClient()
      .build();
    var backend = harness.newBackend()
      .withSonarQubeConnection("connectionId", "http://localhost:12345", storage -> storage.withProject("projectKey",
        project -> project.withMainBranch("master")))
      .withBoundConfigScope("scopeId", "connectionId", "projectKey")
      .start(fakeClient);

    assertThat(backend.getTelemetryService().getStatus().get().isEnabled()).isFalse();
    backend.getTelemetryService().enableTelemetry();

    await().untilAsserted(() -> assertThat(fakeClient.getLogs()).extracting(LogParams::getMessage).contains(("Telemetry was disabled on " +
      "server startup. Ignoring client request.")));
    assertThat(backend.getTelemetryService().getStatus().get().isEnabled()).isFalse();
  }

  @SonarLintTest
  void it_should_create_telemetry_file_if_telemetry_enabled(SonarLintTestHarness harness) {
    System.setProperty("sonarlint.internal.telemetry.initialDelay", "0");

    var fakeClient = harness.newFakeClient()
      .build();

    var backend = harness.newBackend()
      .withSonarQubeConnection("connectionId", "http://localhost:12345", storage -> storage.withProject("projectKey", project -> project.withMainBranch("master")))
      .withBoundConfigScope("scopeId", "connectionId", "projectKey")
      .withTelemetryEnabled(telemetryEndpointMock.baseUrl() + "/sonarlint-telemetry")
      .withEnabledLanguageInStandaloneMode(Language.JS)
      .start(fakeClient);

    backend.getHotspotService().openHotspotInBrowser(new OpenHotspotInBrowserParams("scopeId", "ab12ef45"));
    await().untilAsserted(() -> assertThat(backend.telemetryFileContent().openHotspotInBrowserCount()).isEqualTo(1));

    await().untilAsserted(() -> telemetryEndpointMock.verify(postRequestedFor(urlEqualTo("/sonarlint-telemetry"))
      .withRequestBody(equalToJson("{\n" +
        "  \"sonarlint_version\" : \"1.2.3\",\n" +
        "  \"sonarlint_product\" : \"integrationTests\",\n" +
        "  \"ide_version\" : \"4.5.6\",\n" +
        "  \"platform\" : \"" + SystemUtils.OS_NAME + "\",\n" +
        "  \"architecture\" : \"" + SystemUtils.OS_ARCH + "\",\n" +
        "  \"nodejs\" : \"3.1.4\",\n" +
        "  \"connected_mode_used\" : false,\n" +
        "  \"connected_mode_sonarcloud\" : false\n" +
        "}", true, true))));

    System.clearProperty("sonarlint.internal.telemetry.initialDelay");
  }

  @SonarLintTest
  void it_should_send_machine_id_and_ide_installation_id_on_upload(SonarLintTestHarness harness) {
    System.setProperty("sonarlint.internal.telemetry.initialDelay", "0");
    var fakeClient = harness.newFakeClient().build();
    when(fakeClient.getTelemetryLiveAttributes()).thenReturn(new TelemetryClientLiveAttributesResponse(emptyMap()));

    var backend = harness.newBackend()
      .withTelemetryEnabled(telemetryEndpointMock.baseUrl() + "/sonarlint-telemetry")
      .withEnabledLanguageInStandaloneMode(Language.JS)
      .start(fakeClient);

    await().untilAsserted(() -> assertThat(backend.telemetryFileContent().ideInstallationId()).isNotBlank());
    var ideInstallationId = backend.telemetryFileContent().ideInstallationId();

    await().untilAsserted(() -> telemetryEndpointMock.verify(postRequestedFor(urlEqualTo("/sonarlint-telemetry"))
      .withRequestBody(matchingJsonPath("$.machine_id", matching("[0-9a-f-]{36}")))
      .withRequestBody(matchingJsonPath("$.ide_installation_id", equalTo(ideInstallationId)))));
    System.clearProperty("sonarlint.internal.telemetry.initialDelay");
  }

  @SonarLintTest
  void it_should_omit_machine_id_and_ide_installation_id_on_opt_out(SonarLintTestHarness harness) throws ExecutionException, InterruptedException {
    telemetryEndpointMock.stubFor(delete("/sonarlint-telemetry").willReturn(aResponse().withStatus(200)));
    var backend = harness.newBackend()
      .withSonarQubeConnection("connectionId")
      .withBoundConfigScope("scopeId", "connectionId", "projectKey")
      .withTelemetryEnabled(telemetryEndpointMock.baseUrl() + "/sonarlint-telemetry")
      .start();
    assertThat(backend.getTelemetryService().getStatus().get().isEnabled()).isTrue();

    backend.getTelemetryService().disableTelemetry();

    assertThat(backend.telemetryFileContent().ideInstallationId()).isNull();
    await().untilAsserted(() -> telemetryEndpointMock.verify(deleteRequestedFor(urlEqualTo("/sonarlint-telemetry"))
      .withRequestBody(containing("\"machine_id\":null"))
      .withRequestBody(containing("\"ide_installation_id\":null"))));
  }

  @SonarLintTest
  void it_should_consider_telemetry_status_in_file(SonarLintTestHarness harness) throws ExecutionException, InterruptedException {
    var backend = harness.newBackend()
      .withSonarQubeConnection("connectionId")
      .withBoundConfigScope("scopeId", "connectionId", "projectKey")
      .withTelemetryEnabled()
      .start();

    assertThat(backend.getTelemetryService().getStatus().get().isEnabled()).isTrue();
    await().untilAsserted(() -> assertThat(backend.telemetryFileContent().enabled()).isTrue());

    // Emulate another process has disabled telemetry
    var telemetryLocalStorageManager = new TelemetryLocalStorageManager(backend.telemetryFilePath(), mock(InitializeParams.class));
    telemetryLocalStorageManager.tryUpdateAtomically(data -> data.setEnabled(false));

    assertThat(backend.getTelemetryService().getStatus().get().isEnabled()).isFalse();
    assertThat(backend.telemetryFileContent().enabled()).isFalse();
  }

  @SonarLintTest
  void it_should_ping_telemetry_endpoint(SonarLintTestHarness harness) throws ExecutionException, InterruptedException {
    System.setProperty("sonarlint.internal.telemetry.initialDelay", "0");
    var fakeClient = harness.newFakeClient().build();
    when(fakeClient.getTelemetryLiveAttributes()).thenReturn(new TelemetryClientLiveAttributesResponse(emptyMap()));

    var backend = harness.newBackend()
      .withTelemetryEnabled(telemetryEndpointMock.baseUrl() + "/sonarlint-telemetry")
      .withEnabledLanguageInStandaloneMode(Language.JS)
      .start(fakeClient);

    assertThat(backend.getTelemetryService().getStatus().get().isEnabled()).isTrue();

    await().untilAsserted(() -> telemetryEndpointMock.verify(postRequestedFor(urlEqualTo("/sonarlint-telemetry"))
      .withRequestBody(equalToJson("{\n" +
        "  \"sonarlint_version\" : \"1.2.3\",\n" +
        "  \"sonarlint_product\" : \"integrationTests\",\n" +
        "  \"ide_version\" : \"4.5.6\",\n" +
        "  \"platform\" : \"" + SystemUtils.OS_NAME + "\",\n" +
        "  \"architecture\" : \"" + SystemUtils.OS_ARCH + "\",\n" +
        "  \"nodejs\" : \"3.1.4\",\n" +
        "  \"connected_mode_used\" : false,\n" +
        "  \"connected_mode_sonarcloud\" : false\n" +
        "}", true, true))));
    System.clearProperty("sonarlint.internal.telemetry.initialDelay");
  }

  @SonarLintTest
  void it_should_disable_telemetry(SonarLintTestHarness harness) throws ExecutionException, InterruptedException {
    System.setProperty("sonarlint.internal.telemetry.initialDelay", "0");

    var fakeClient = harness.newFakeClient().build();
    when(fakeClient.getTelemetryLiveAttributes()).thenReturn(new TelemetryClientLiveAttributesResponse(emptyMap()));

    var backend = harness.newBackend()
      .withTelemetryEnabled(telemetryEndpointMock.baseUrl() + "/sonarlint-telemetry")
      .withEnabledLanguageInStandaloneMode(Language.JS)
      .start(fakeClient);

    assertThat(backend.getTelemetryService().getStatus().get().isEnabled()).isTrue();

    await().untilAsserted(() -> telemetryEndpointMock.verify(postRequestedFor(urlEqualTo("/sonarlint-telemetry"))
      .withRequestBody(equalToJson("{\n" +
        "  \"sonarlint_version\" : \"1.2.3\",\n" +
        "  \"sonarlint_product\" : \"integrationTests\",\n" +
        "  \"ide_version\" : \"4.5.6\",\n" +
        "  \"platform\" : \"" + SystemUtils.OS_NAME + "\",\n" +
        "  \"architecture\" : \"" + SystemUtils.OS_ARCH + "\",\n" +
        "  \"nodejs\" : \"3.1.4\",\n" +
        "  \"connected_mode_used\" : false,\n" +
        "  \"connected_mode_sonarcloud\" : false\n" +
        "}", true, true))));

    backend.getTelemetryService().disableTelemetry();

    assertThat(backend.getTelemetryService().getStatus().get().isEnabled()).isFalse();
    System.clearProperty("sonarlint.internal.telemetry.initialDelay");
  }

  @SonarLintTest
  void it_should_enable_disabled_telemetry(SonarLintTestHarness harness) throws ExecutionException, InterruptedException {
    System.setProperty("sonarlint.internal.telemetry.initialDelay", "0");

    var fakeClient = harness.newFakeClient().build();
    when(fakeClient.getTelemetryLiveAttributes()).thenReturn(new TelemetryClientLiveAttributesResponse(emptyMap()));

    var backend = harness.newBackend()
      .withSonarQubeConnection("connectionId")
      .withBoundConfigScope("scopeId", "connectionId", "projectKey")
      .withTelemetryEnabled()
      .start(fakeClient);

    backend.getTelemetryService().disableTelemetry();
    assertThat(backend.getTelemetryService().getStatus().get().isEnabled()).isFalse();

    backend.getTelemetryService().enableTelemetry();
    assertThat(backend.getTelemetryService().getStatus().get().isEnabled()).isTrue();
    System.clearProperty("sonarlint.internal.telemetry.initialDelay");
  }

  @SonarLintTest
  void it_should_not_crash_when_cannot_build_payload(SonarLintTestHarness harness) {
    var fakeClient = harness.newFakeClient().build();
    when(fakeClient.getTelemetryLiveAttributes()).thenThrow(new IllegalStateException("Unexpected error"));
    harness.newBackend()
      .withSonarQubeConnection("connectionId")
      .withBoundConfigScope("scopeId", "connectionId", "projectKey")
      .start(fakeClient);
    assertThat(telemetryEndpointMock.getAllServeEvents()).isEmpty();
  }

  @SonarLintTest
  void failed_upload_payload_should_log_if_debug(SonarLintTestHarness harness) {
    System.setProperty("sonarlint.internal.telemetry.initialDelay", "0");
    var originalValue = InternalDebug.isEnabled();
    InternalDebug.setEnabled(true);

    var fakeClient = harness.newFakeClient().build();
    when(fakeClient.getTelemetryLiveAttributes()).thenThrow(new IllegalStateException("Unexpected error"));
    harness.newBackend()
      .withSonarQubeConnection("connectionId")
      .withBoundConfigScope("scopeId", "connectionId", "projectKey")
      .withTelemetryEnabled()
      .start(fakeClient);

    assertThat(telemetryEndpointMock.getAllServeEvents()).isEmpty();
    await().untilAsserted(() -> assertThat(fakeClient.getLogs()).extracting(LogParams::getMessage).contains(("Failed to fetch telemetry payload")));
    InternalDebug.setEnabled(originalValue);
    System.clearProperty("sonarlint.internal.telemetry.initialDelay");
  }

  @SonarLintTest
  void should_increment_numDays_on_analysis_once_per_day(SonarLintTestHarness harness) {
    var backend = setupClientAndBackend(harness);

    backend.getTelemetryService().analysisDoneOnMultipleFiles();
    await().untilAsserted(() -> assertThat(backend.telemetryFileContent().numUseDays()).isEqualTo(1));

    backend.getTelemetryService().analysisDoneOnMultipleFiles();
    await().untilAsserted(() -> assertThat(backend.telemetryFileContent().numUseDays()).isEqualTo(1));
  }

  @SonarLintTest
  void it_should_accumulate_investigated_taint_vulnerabilities(SonarLintTestHarness harness) {
    var backend = setupClientAndBackend(harness);

    backend.getTelemetryService().taintVulnerabilitiesInvestigatedLocally();
    backend.getTelemetryService().taintVulnerabilitiesInvestigatedRemotely();
    await().untilAsserted(() -> assertThat(backend.telemetryFileContent())
      .extracting(TelemetryLocalStorage::taintVulnerabilitiesInvestigatedLocallyCount, TelemetryLocalStorage::taintVulnerabilitiesInvestigatedRemotelyCount)
      .containsExactly(1, 1));

    backend.getTelemetryService().taintVulnerabilitiesInvestigatedLocally();
    backend.getTelemetryService().taintVulnerabilitiesInvestigatedLocally();
    backend.getTelemetryService().taintVulnerabilitiesInvestigatedRemotely();

    await().untilAsserted(() -> assertThat(backend.telemetryFileContent())
      .extracting(TelemetryLocalStorage::taintVulnerabilitiesInvestigatedLocallyCount, TelemetryLocalStorage::taintVulnerabilitiesInvestigatedRemotelyCount)
      .containsExactly(3, 2));
  }

  @SonarLintTest
  void it_should_accumulate_investigated_dependency_risks(SonarLintTestHarness harness) {
    var backend = setupClientAndBackend(harness);

    backend.getTelemetryService().dependencyRiskInvestigatedLocally();

    await().untilAsserted(() -> assertThat(backend.telemetryFileContent().getDependencyRiskInvestigatedLocallyCount()).isEqualTo(1));

    backend.getTelemetryService().dependencyRiskInvestigatedLocally();
    backend.getTelemetryService().dependencyRiskInvestigatedLocally();

    await().untilAsserted(() -> assertThat(backend.telemetryFileContent().getDependencyRiskInvestigatedLocallyCount()).isEqualTo(3));
  }

  @SonarLintTest
  void it_should_accumulate_clicked_dev_notifications(SonarLintTestHarness harness) {
    var backend = setupClientAndBackend(harness);
    var notificationEvent = "myNotification";

    backend.getTelemetryService().devNotificationsClicked(new DevNotificationsClickedParams(notificationEvent));
    await().untilAsserted(() -> assertThat(backend.telemetryFileContent().notifications())
      .extractingFromEntries(Map.Entry::getKey, e -> tuple(e.getValue().getDevNotificationsCount(), e.getValue().getDevNotificationsClicked()))
      .containsOnly(tuple("myNotification", tuple(0, 1))));

    backend.getTelemetryService().devNotificationsClicked(new DevNotificationsClickedParams(notificationEvent));
    await().untilAsserted(() -> assertThat(backend.telemetryFileContent().notifications())
      .extractingFromEntries(Map.Entry::getKey, e -> tuple(e.getValue().getDevNotificationsCount(), e.getValue().getDevNotificationsClicked()))
      .containsOnly(tuple("myNotification", tuple(0, 2))));
  }

  @SonarLintTest
  void it_should_record_helpAndFeedbackLinkClicked(SonarLintTestHarness harness) {
    var backend = setupClientAndBackend(harness);

    backend.getTelemetryService().helpAndFeedbackLinkClicked(new HelpAndFeedbackClickedParams("itemId"));

    await()
      .untilAsserted(() -> assertThat(backend.telemetryFileContent().getHelpAndFeedbackLinkClickedCounter())
        .extractingFromEntries(Map.Entry::getKey, e -> e.getValue().getHelpAndFeedbackLinkClickedCount())
        .containsOnly(tuple("itemId", 1)));
  }

  @SonarLintTest
  void it_should_record_analysisReportingTriggered(SonarLintTestHarness harness) {
    var backend = setupClientAndBackend(harness);

    backend.getTelemetryService().analysisReportingTriggered(new AnalysisReportingTriggeredParams(AnalysisReportingType.ALL_FILES_ANALYSIS_TYPE));

    await().untilAsserted(
      () -> assertThat(backend.telemetryFileContent().getAnalysisReportingCountersByType())
        .extractingFromEntries(Map.Entry::getKey, e -> e.getValue().getAnalysisReportingCount())
        .containsOnly(tuple(AnalysisReportingType.ALL_FILES_ANALYSIS_TYPE, 1)));
  }

  @SonarLintTest
  void it_should_record_fixSuggestionResolved(SonarLintTestHarness harness) {
    var backend = setupClientAndBackend(harness);

    backend.getTelemetryService().fixSuggestionResolved(new FixSuggestionResolvedParams("suggestionId", FixSuggestionStatus.ACCEPTED, 0));
    backend.getTelemetryService().fixSuggestionResolved(new FixSuggestionResolvedParams("suggestionId2", FixSuggestionStatus.DECLINED, null));

    await().untilAsserted(() -> assertThat(backend.telemetryFileContent().getFixSuggestionResolved())
      .extractingFromEntries(Map.Entry::getKey,
        e -> e.getValue().stream().map(status -> tuple(status.getFixSuggestionResolvedStatus(), status.getFixSuggestionResolvedSnippetIndex())).toList())
      .containsOnly(
        tuple("suggestionId", List.of(tuple(FixSuggestionStatus.ACCEPTED, 0))),
        tuple("suggestionId2", List.of(tuple(FixSuggestionStatus.DECLINED, null)))));
  }

  @SonarLintTest
  void it_should_record_addQuickFixAppliedForRule(SonarLintTestHarness harness) {
    var backend = setupClientAndBackend(harness);

    backend.getTelemetryService().addQuickFixAppliedForRule(new AddQuickFixAppliedForRuleParams("ruleKey"));

    await().untilAsserted(() -> assertThat(backend.telemetryFileContent().getQuickFixesApplied()).isEqualTo(Set.of("ruleKey")));
  }

  @SonarLintTest
  void it_should_record_addReportedRules(SonarLintTestHarness harness) {
    var backend = setupClientAndBackend(harness);

    backend.getTelemetryService().addReportedRules(new AddReportedRulesParams(Set.of("ruleA")));

    await().untilAsserted(() -> assertThat(backend.telemetryFileContent().getRaisedIssuesRules()).isEqualTo(Set.of("ruleA")));
  }

  @SonarLintTest
  void it_should_record_taintVulnerabilitiesInvestigatedRemotely(SonarLintTestHarness harness) {
    var backend = setupClientAndBackend(harness);

    backend.getTelemetryService().taintVulnerabilitiesInvestigatedRemotely();

    await().untilAsserted(() -> assertThat(backend.telemetryFileContent().taintVulnerabilitiesInvestigatedRemotelyCount()).isEqualTo(1));
  }

  @SonarLintTest
  void it_should_record_mcpIntegrationEnabled(SonarLintTestHarness harness) {
    var backend = setupClientAndBackend(harness);

    backend.getTelemetryService().mcpIntegrationEnabled();

    await().untilAsserted(() -> assertThat(backend.telemetryFileContent().isMcpIntegrationEnabled()).isTrue());
  }

  @SonarLintTest
  void it_should_record_mcpTransportModeUsed(SonarLintTestHarness harness) {
    var backend = setupClientAndBackend(harness);

    backend.getTelemetryService().mcpTransportModeUsed(new McpTransportModeUsedParams(McpTransportMode.STDIO));

    await().untilAsserted(() -> assertThat(backend.telemetryFileContent().getMcpTransportModeUsed()).isEqualTo(McpTransportMode.STDIO));
  }

  @SonarLintTest
  void mcp_transport_mode_should_be_null_if_not_recorded(SonarLintTestHarness harness) {
    var backend = setupClientAndBackend(harness);

    await().untilAsserted(() -> assertThat(backend.telemetryFileContent().getMcpTransportModeUsed()).isNull());
  }

  @SonarLintTest
  void it_should_record_toolCalled(SonarLintTestHarness harness) {
    var backend = setupClientAndBackend(harness);

    backend.getTelemetryService().toolCalled(new ToolCalledParams("tool_name", true));
    backend.getTelemetryService().toolCalled(new ToolCalledParams("tool_name", true));
    backend.getTelemetryService().toolCalled(new ToolCalledParams("tool_name", false));

    await().untilAsserted(() -> assertThat(backend.telemetryFileContent().getCalledToolsByName())
      .extractingFromEntries(Map.Entry::getKey, e -> tuple(e.getValue().getSuccess(), e.getValue().getError()))
      .containsOnly(tuple("tool_name", tuple(2, 1))));
  }

  @SonarLintTest
  void it_should_record_taintVulnerabilitiesInvestigatedLocally(SonarLintTestHarness harness) {
    var backend = setupClientAndBackend(harness);

    backend.getTelemetryService().taintVulnerabilitiesInvestigatedLocally();

    await().untilAsserted(() -> assertThat(backend.telemetryFileContent().taintVulnerabilitiesInvestigatedLocallyCount()).isEqualTo(1));
  }

  @SonarLintTest
  void it_should_record_analysisDoneOnSingleLanguage(SonarLintTestHarness harness) {
    var backend = setupClientAndBackend(harness);

    backend.getTelemetryService().analysisDoneOnSingleLanguage(new AnalysisDoneOnSingleLanguageParams(Language.JAVA, 1000));

    await().untilAsserted(() -> assertThat(backend.telemetryFileContent().analyzers())
      .extractingFromEntries(Map.Entry::getKey, e -> tuple(e.getValue().analysisCount(), e.getValue().frequencies()))
      .containsOnly(tuple("java", tuple(1, Map.of(
        "0-300", 0,
        "300-500", 0,
        "500-1000", 0,
        "1000-2000", 1,
        "2000-4000", 0,
        "4000+", 0)))));
  }

  @SonarLintTest
  void it_should_record_analysisDoneOnMultipleFiles(SonarLintTestHarness harness) {
    var backend = setupClientAndBackend(harness);

    backend.getTelemetryService().analysisDoneOnMultipleFiles();

    await().untilAsserted(() -> assertThat(backend.telemetryFileContent().numUseDays()).isEqualTo(1));
  }

  @SonarLintTest
  void it_should_record_addedManualBindings(SonarLintTestHarness harness) {
    var backend = setupClientAndBackend(harness);

    backend.getTelemetryService().addedManualBindings();

    await().untilAsserted(() -> assertThat(backend.telemetryFileContent().getManualAddedBindingsCount()).isEqualTo(1));
  }

  @SonarLintTest
  void it_should_record_acceptedBindingSuggestion_remoteUrl(SonarLintTestHarness harness) {
    var backend = setupClientAndBackend(harness);

    backend.getTelemetryService().acceptedBindingSuggestion(new AcceptedBindingSuggestionParams(BindingSuggestionOrigin.REMOTE_URL));

    await().untilAsserted(() -> assertThat(backend.telemetryFileContent().getNewBindingsRemoteUrlCount()).isEqualTo(1));
  }

  @SonarLintTest
  void it_should_record_acceptedBindingSuggestion_sharedConfiguration(SonarLintTestHarness harness) {
    var backend = setupClientAndBackend(harness);

    backend.getTelemetryService().acceptedBindingSuggestion(new AcceptedBindingSuggestionParams(BindingSuggestionOrigin.SHARED_CONFIGURATION));

    await().untilAsserted(() -> assertThat(backend.telemetryFileContent().getNewBindingsSharedConfigurationCount()).isEqualTo(1));
  }

  @SonarLintTest
  void it_should_record_acceptedBindingSuggestion_propertiesFile(SonarLintTestHarness harness) {
    var backend = setupClientAndBackend(harness);

    backend.getTelemetryService().acceptedBindingSuggestion(new AcceptedBindingSuggestionParams(BindingSuggestionOrigin.PROPERTIES_FILE));

    await().untilAsserted(() -> assertThat(backend.telemetryFileContent().getNewBindingsPropertiesFileCount()).isEqualTo(1));
  }

  @SonarLintTest
  void it_should_record_acceptedBindingSuggestion_projectName(SonarLintTestHarness harness) {
    var backend = setupClientAndBackend(harness);

    backend.getTelemetryService().acceptedBindingSuggestion(new AcceptedBindingSuggestionParams(BindingSuggestionOrigin.PROJECT_NAME));

    await().untilAsserted(() -> assertThat(backend.telemetryFileContent().getNewBindingsProjectNameCount()).isEqualTo(1));
  }

  @SonarLintTest
  void it_should_record_addedAutomaticBindings(SonarLintTestHarness harness) {
    var backend = setupClientAndBackend(harness);

    backend.getTelemetryService().addedAutomaticBindings();

    await().untilAsserted(() -> assertThat(backend.telemetryFileContent().getAutoAddedBindingsCount()).isEqualTo(1));
  }

  @SonarLintTest
  void it_should_accumulate_investigated_findings_count(SonarLintTestHarness harness) {
    var backend = setupClientAndBackend(harness);

    backend.getTelemetryService().issueInvestigatedLocally();
    backend.getTelemetryService().taintInvestigatedLocally();
    backend.getTelemetryService().taintInvestigatedRemotely();
    backend.getTelemetryService().hotspotInvestigatedLocally();
    backend.getTelemetryService().hotspotInvestigatedRemotely();

    backend.getTelemetryService().issueInvestigatedLocally();
    backend.getTelemetryService().taintInvestigatedRemotely();
    backend.getTelemetryService().hotspotInvestigatedLocally();
    backend.getTelemetryService().hotspotInvestigatedRemotely();

    backend.getTelemetryService().issueInvestigatedLocally();
    backend.getTelemetryService().hotspotInvestigatedLocally();
    backend.getTelemetryService().hotspotInvestigatedRemotely();

    backend.getTelemetryService().issueInvestigatedLocally();
    backend.getTelemetryService().hotspotInvestigatedRemotely();

    backend.getTelemetryService().issueInvestigatedLocally();

    await().untilAsserted(() -> assertThat(backend.telemetryFileContent())
      .extracting(
        TelemetryLocalStorage::getIssueInvestigatedLocallyCount,
        TelemetryLocalStorage::getHotspotInvestigatedRemotelyCount,
        TelemetryLocalStorage::getHotspotInvestigatedLocallyCount,
        TelemetryLocalStorage::getTaintInvestigatedRemotelyCount,
        TelemetryLocalStorage::getTaintInvestigatedLocallyCount
      )
      .containsExactly(5, 4, 3, 2, 1));
  }

  @SonarLintTest
  void it_should_add_issue_uuid_when_ai_fixable(SonarLintTestHarness harness, @TempDir Path baseDir) {
    var filePath = createFile(baseDir, "pom.xml", """
      <?xml version="1.0" encoding="UTF-8"?>
      <project>
        <modelVersion>4.0.0</modelVersion>
        <groupId>com.foo</groupId>
        <artifactId>bar</artifactId>
        <version>${pom.version}</version>
      </project>""");
    var fileUri = filePath.toUri();
    var fakeClient = harness.newFakeClient()
      .withInitialFs("configScope", baseDir, List.of(new ClientFileDto(fileUri, baseDir.relativize(filePath), "configScope", false, null, filePath, null, null, true)))
      .build();
    var server = harness.newFakeSonarCloudServer()
      .withOrganization("organizationKey", organization -> organization
        .withProject("projectKey"))
      .start();
    var backend = harness.newBackend()
      .withConnectedEmbeddedPluginAndEnabledLanguage(TestPlugin.XML)
      .withSonarQubeCloudEuRegionUri(server.baseUrl())
      .withSonarCloudConnection("connectionId", "organizationKey", true, storage -> storage
        .withProject("projectKey", project -> project.withMainBranch("main").withRuleSet("xml", ruleSet -> ruleSet.withActiveRule("xml:S3421", "MAJOR")))
        .withAiCodeFixSettings(aiCodeFix -> aiCodeFix
          .withSupportedRules(Set.of("xml:S3421"))
          .organizationEligible(true)
          .enabledForProjects("projectKey")))
      .withBoundConfigScope("configScope", "connectionId", "projectKey")
      .withTelemetryEnabled()
      .start(fakeClient);

    analyzeFileAndGetIssue(fileUri, fakeClient, backend, "configScope");

    await().untilAsserted(() -> assertThat(backend.telemetryFileContent().getCountIssuesWithPossibleAiFixFromIde()).isEqualTo(1));
  }

  @SonarLintTest
  void it_should_apply_telemetry_migration(SonarLintTestHarness harness) throws ExecutionException, InterruptedException {
    var backend = harness.newBackend()
      .withTelemetryMigration(new TelemetryMigrationDto(OffsetDateTime.now(ZoneId.systemDefault()), 42, false))
      .withTelemetryEnabled()
      .start();

    assertThat(backend.getTelemetryService().getStatus().get().isEnabled()).isFalse();
  }

  @SonarLintTest
  void it_should_record_findingsFiltered(SonarLintTestHarness harness) {
    var backend = setupClientAndBackend(harness);

    backend.getTelemetryService().findingsFiltered(new FindingsFilteredParams("severity"));
    backend.getTelemetryService().findingsFiltered(new FindingsFilteredParams("severity"));
    backend.getTelemetryService().findingsFiltered(new FindingsFilteredParams("location"));
    backend.getTelemetryService().findingsFiltered(new FindingsFilteredParams("fix_availability"));
    backend.getTelemetryService().findingsFiltered(new FindingsFilteredParams("fix_availability"));
    backend.getTelemetryService().findingsFiltered(new FindingsFilteredParams("fix_availability"));

    await().untilAsserted(() -> assertThat(backend.telemetryFileContent().getFindingsFilteredCountersByType())
      .extractingFromEntries(Map.Entry::getKey, e -> e.getValue().getFindingsFilteredCount())
      .containsOnly(
        tuple("severity", 2),
        tuple("location", 1),
        tuple("fix_availability", 3)));
  }

  @SonarLintTest
  void it_should_count_new_and_fixed_issues(SonarLintTestHarness harness, @TempDir Path baseDir) {
    var filePath = createFile(baseDir, "sample.py", """
      def empty_function1():
        pass

      def empty_function2():
        pass
      """);

    var pythonFile = startBackendWithPythonFile(harness, baseDir, filePath);

    assertThat(pythonFile.analyze()).hasSize(2);

    var newContent = """
      def empty_function2():
        pass
      """;
    var updatedFile = new ClientFileDto(pythonFile.uri(), baseDir.relativize(filePath), CONFIG_SCOPE, false, null, filePath, newContent, Language.PYTHON, true);
    pythonFile.backend().getFileService().didUpdateFileSystem(new DidUpdateFileSystemParams(List.of(), List.of(updatedFile), List.of()));

    assertThat(pythonFile.analyze()).hasSize(1);
    assertThat(pythonFile.analyze()).hasSize(1);

    await().during(Duration.ofMillis(500)).untilAsserted(() -> assertThat(pythonFile.backend().telemetryFileContent())
      .extracting(TelemetryLocalStorage::getNewIssuesFoundCount, TelemetryLocalStorage::getIssuesFixedCount)
      .containsExactly(2L, 1L));
  }

  @SonarLintTest
  void it_should_not_count_an_issue_as_fixed_or_as_new_when_its_rule_is_turned_off_and_on_again(SonarLintTestHarness harness, @TempDir Path baseDir) {
    var filePath = createFile(baseDir, "sample.py", "# TODO try this\n");
    var pythonFile = startBackendWithPythonFile(harness, baseDir, filePath);
    assertThat(pythonFile.analyze()).hasSize(1);

    pythonFile.setRuleEnabled("python:S1135", false);
    pythonFile.analyzeAndVerifyNoIssues();
    pythonFile.setRuleEnabled("python:S1135", true);
    assertThat(pythonFile.analyze()).hasSize(1);

    await().during(Duration.ofMillis(500)).untilAsserted(() -> assertThat(pythonFile.backend().telemetryFileContent())
      .extracting(TelemetryLocalStorage::getNewIssuesFoundCount, TelemetryLocalStorage::getIssuesFixedCount)
      .containsExactly(1L, 0L));
  }

  @SonarLintTest
  void it_should_not_count_an_issue_as_fixed_when_the_file_fails_to_analyze(SonarLintTestHarness harness, @TempDir Path baseDir) {
    var validContent = "<?php\n// TODO try this\n";
    var brokenContent = """
      <?php
      function writeMsg($fname) {
          echo "Hello world!;
      }
      """;
    var filePath = createFile(baseDir, "sample.php", validContent);
    var phpFile = startBackendWithPhpFile(harness, baseDir, filePath);
    assertThat(phpFile.analyze()).hasSize(1);

    phpFile.updateContent(brokenContent);
    phpFile.analyzeExpectingFailure();
    phpFile.updateContent(validContent);
    assertThat(phpFile.analyze()).hasSize(1);

    var backend = phpFile.backend();
    await().during(Duration.ofMillis(500)).untilAsserted(() -> assertTelemetryIssueCounts(backend, 1L, 0L));
  }

  @SonarLintTest
  void it_should_count_a_known_issue_stored_before_the_upgrade_as_fixed_only_once(SonarLintTestHarness harness, @TempDir Path baseDir) {
    var filePath = createFile(baseDir, "sample.py", "print('hello')\n");
    var pythonFile = startBackendWithPythonFile(harness, baseDir, filePath);
    var staleIssue = KnownFinding.forStorage(UUID.randomUUID(), null, new TextRangeWithHash(1, 0, 1, 14, "hash"), new LineWithHash(1, "hash"), "python:S1135", "message",
      Instant.now(), null);
    new KnownFindingsRepository(pythonFile.backend().getSonarLintDatabase()).storeKnownIssues(CONFIG_SCOPE, baseDir.relativize(filePath), List.of(staleIssue));

    pythonFile.analyzeAndVerifyNoIssues();
    pythonFile.analyzeAndVerifyNoIssues();

    await().during(Duration.ofMillis(500)).untilAsserted(() -> assertThat(pythonFile.backend().telemetryFileContent())
      .extracting(TelemetryLocalStorage::getNewIssuesFoundCount, TelemetryLocalStorage::getIssuesFixedCount)
      .containsExactly(0L, 1L));
  }

  private static void assertTelemetryIssueCounts(SonarLintTestRpcServer backend, long expectedNew, long expectedFixed) {
    assertThat(backend.telemetryFileContent())
      .extracting(TelemetryLocalStorage::getNewIssuesFoundCount, TelemetryLocalStorage::getIssuesFixedCount)
      .containsExactly(expectedNew, expectedFixed);
  }

  private static AnalyzedFile startBackendWithPythonFile(SonarLintTestHarness harness, Path baseDir, Path filePath) {
    return startBackendWithFile(harness, baseDir, filePath, Language.PYTHON, TestPlugin.PYTHON);
  }

  private static AnalyzedFile startBackendWithPhpFile(SonarLintTestHarness harness, Path baseDir, Path filePath) {
    return startBackendWithFile(harness, baseDir, filePath, Language.PHP, TestPlugin.PHP);
  }

  private static AnalyzedFile startBackendWithFile(SonarLintTestHarness harness, Path baseDir, Path filePath, Language language, Plugin plugin) {
    var fileUri = filePath.toUri();
    var fakeClient = harness.newFakeClient()
      .withInitialFs(CONFIG_SCOPE, baseDir, List.of(new ClientFileDto(fileUri, baseDir.relativize(filePath), CONFIG_SCOPE, false, null, filePath, null, language, true)))
      .build();
    var backend = harness.newBackend()
      .withConnectedEmbeddedPluginAndEnabledLanguage(plugin)
      .withUnboundConfigScope(CONFIG_SCOPE)
      .withTelemetryEnabled()
      .start(fakeClient);
    return new AnalyzedFile(fakeClient, backend, baseDir, filePath, fileUri, language);
  }

  private record AnalyzedFile(SonarLintBackendFixture.FakeSonarLintRpcClient client, SonarLintTestRpcServer backend, Path baseDir, Path filePath, URI uri, Language language) {
    List<RaisedIssueDto> analyze() {
      return analyzeFileAndGetIssues(uri, client, backend, CONFIG_SCOPE);
    }

    void analyzeAndVerifyNoIssues() {
      analyzeFilesAndVerifyNoIssues(List.of(uri), client, backend, CONFIG_SCOPE);
    }

    void analyzeExpectingFailure() {
      var analysisResult = backend.getAnalysisService().analyzeFilesAndTrack(
        new AnalyzeFilesAndTrackParams(CONFIG_SCOPE, UUID.randomUUID(), List.of(uri), Map.of(), true)).join();
      assertThat(analysisResult.getFailedAnalysisFiles()).containsExactly(uri);
    }

    void updateContent(String newContent) {
      var updatedFile = new ClientFileDto(uri, baseDir.relativize(filePath), CONFIG_SCOPE, false, null, filePath, newContent, language, true);
      backend.getFileService().didUpdateFileSystem(new DidUpdateFileSystemParams(List.of(), List.of(updatedFile), List.of()));
    }

    void setRuleEnabled(String ruleKey, boolean enabled) {
      backend.getRulesService()
        .updateStandaloneRulesConfiguration(new UpdateStandaloneRulesConfigurationParams(Map.of(ruleKey, new StandaloneRuleConfigDto(enabled, emptyMap()))));
    }
  }

  @SonarLintTest
  void it_should_record_each_ide_labs_link_click_separately(SonarLintTestHarness harness) {
    var backend = setupClientAndBackend(harness);

    backend.getTelemetryService().ideLabsExternalLinkClicked(new IdeLabsExternalLinkClickedParams("item1"));
    backend.getTelemetryService().ideLabsExternalLinkClicked(new IdeLabsExternalLinkClickedParams("item2"));
    backend.getTelemetryService().ideLabsExternalLinkClicked(new IdeLabsExternalLinkClickedParams("item2"));

    await().untilAsserted(() -> assertThat(backend.telemetryFileContent().getLabsLinkClickedCount())
      .isEqualTo(Map.of(
        "item1", 1,
        "item2", 2
      )));
  }

  @SonarLintTest
  void it_should_record_each_ide_labs_feedback_link_click_separately(SonarLintTestHarness harness) {
    var backend = setupClientAndBackend(harness);

    backend.getTelemetryService().ideLabsFeedbackLinkClicked(new IdeLabsFeedbackLinkClickedParams("feature1"));
    backend.getTelemetryService().ideLabsFeedbackLinkClicked(new IdeLabsFeedbackLinkClickedParams("feature2"));
    backend.getTelemetryService().ideLabsFeedbackLinkClicked(new IdeLabsFeedbackLinkClickedParams("feature2"));

    await().untilAsserted(() -> assertThat(backend.telemetryFileContent().getLabsFeedbackLinkClickedCount())
      .isEqualTo(Map.of(
        "feature1", 1,
        "feature2", 2
      )));
  }

  @SonarLintTest
  void it_should_record_supported_languages_panel_opened(SonarLintTestHarness harness) {
    var backend = setupClientAndBackend(harness);

    backend.getTelemetryService().supportedLanguagesPanelOpened();
    backend.getTelemetryService().supportedLanguagesPanelOpened();
    backend.getTelemetryService().supportedLanguagesPanelOpened();

    await().untilAsserted(() -> assertThat(backend.telemetryFileContent().getSupportedLanguagesPanelOpenedCount()).isEqualTo(3));
  }

  @SonarLintTest
  void it_should_record_supported_languages_panel_cta_clicked(SonarLintTestHarness harness) {
    var backend = setupClientAndBackend(harness);

    backend.getTelemetryService().supportedLanguagesPanelCtaClicked();
    backend.getTelemetryService().supportedLanguagesPanelCtaClicked();

    await().untilAsserted(() -> assertThat(backend.telemetryFileContent().getSupportedLanguagesPanelCtaClickedCount()).isEqualTo(2));
  }

  private SonarLintTestRpcServer setupClientAndBackend(SonarLintTestHarness harness) {
    return harness.newBackend()
      .withSonarQubeConnection("connectionId")
      .withBoundConfigScope("scopeId", "connectionId", "projectKey")
      .withTelemetryEnabled()
      .start();
  }

  private static Path createFile(Path folderPath, String fileName, String content) {
    var filePath = folderPath.resolve(fileName);
    try {
      Files.writeString(filePath, content);
    } catch (IOException e) {
      throw new RuntimeException(e);
    }
    return filePath;
  }

}

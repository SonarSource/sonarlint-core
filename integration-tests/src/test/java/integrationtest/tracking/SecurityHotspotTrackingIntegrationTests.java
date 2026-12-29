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
package integrationtest.tracking;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.sonarsource.sonarlint.core.commons.HotspotReviewStatus;
import org.sonarsource.sonarlint.core.commons.VulnerabilityProbability;
import org.sonarsource.sonarlint.core.commons.api.TextRange;
import org.sonarsource.sonarlint.core.commons.api.TextRangeWithHash;
import org.sonarsource.sonarlint.core.test.utils.storage.ServerSecurityHotspotFixture.ServerSecurityHotspotBuilder;
import org.sonarsource.sonarlint.core.rpc.client.SonarLintRpcClientDelegate;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.analysis.AnalyzeFilesAndTrackParams;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.hotspot.HotspotStatus;
import org.sonarsource.sonarlint.core.rpc.protocol.client.hotspot.RaisedHotspotDto;
import org.sonarsource.sonarlint.core.rpc.protocol.common.ClientFileDto;
import org.sonarsource.sonarlint.core.rpc.protocol.common.IssueSeverity;
import org.sonarsource.sonarlint.core.rpc.protocol.common.RuleType;
import org.sonarsource.sonarlint.core.test.utils.SonarLintTestRpcServer;
import org.sonarsource.sonarlint.core.test.utils.junit5.SonarLintTest;
import org.sonarsource.sonarlint.core.test.utils.junit5.SonarLintTestHarness;
import utils.TestPlugin;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.matching;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.BackendCapability.FULL_SYNCHRONIZATION;
import static org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.BackendCapability.SECURITY_HOTSPOTS;
import static org.sonarsource.sonarlint.core.test.utils.storage.ServerSecurityHotspotFixture.aServerHotspot;

class SecurityHotspotTrackingIntegrationTests {

  private static final String CONFIG_SCOPE_ID = "CONFIG_SCOPE_ID";

  @SonarLintTest
  void it_should_track_server_hotspot(SonarLintTestHarness harness, @TempDir Path baseDir) {
    var ideFilePath = "Foo.java";
    var filePath = createFile(baseDir, ideFilePath,
      """
        public class Foo {
          void foo() throws Exception {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("MD5");
          }
        }""");
    var projectKey = "projectKey";
    var connectionId = "connectionId";
    var branchName = "main";
    var ruleKey = "java:S4790";
    var message = "Make sure this weak hash algorithm is not used in a sensitive context here.";

    var fileUri = filePath.toUri();
    var client = harness.newFakeClient()
      .withInitialFs(CONFIG_SCOPE_ID, baseDir, List.of(new ClientFileDto(fileUri, baseDir.relativize(filePath), CONFIG_SCOPE_ID, false, null, filePath, null, null, true)))
      .build();
    var server = harness.newFakeSonarQubeServer("2025.1")
      .withProject(projectKey, project -> project.withQualityProfile("qp").withBranch(branchName, branch -> branch
        .withHotspot("uuid", hotspot -> hotspot.withAuthor("author")
          .withCreationDate(Instant.ofEpochSecond(123456789L))
          .withFilePath(ideFilePath)
          .withMessage(message)
          .withRuleKey(ruleKey)
          .withTextRange(new TextRange(3, 65, 3, 76))
          .withStatus(HotspotReviewStatus.TO_REVIEW)
          .withVulnerabilityProbability(VulnerabilityProbability.HIGH))))
      .withQualityProfile("qp", qualityProfile -> qualityProfile.withLanguage("java")
        .withActiveRule(ruleKey, activeRule -> activeRule.withSeverity(IssueSeverity.MAJOR)))
      .withPlugin(TestPlugin.JAVA)
      .start();
    var backend = harness.newBackend()
      .withSonarQubeConnection(connectionId, server,
        storage -> storage.withProject(projectKey,
          project -> project.withRuleSet("java", ruleSet -> ruleSet.withActiveRule(ruleKey, "MINOR"))
            .withMainBranch(branchName, branch -> branch.withHotspot(aStoredHotspot(ideFilePath, ruleKey, message, 3, 65, 3, 76)))))
      .withBackendCapability(SECURITY_HOTSPOTS)
      .withBoundConfigScope(CONFIG_SCOPE_ID, connectionId, projectKey)
      .withConnectedEmbeddedPluginAndEnabledLanguage(TestPlugin.JAVA)
      .start(client);

    var firstPublishedHotspot = analyzeFileAndGetHotspot(backend, fileUri, client);

    assertThat(firstPublishedHotspot)
      .extracting("ruleKey", "primaryMessage", "severityMode.left.severity", "severityMode.left.type", "serverKey", "status", "introductionDate",
        "textRange.startLine", "textRange.startLineOffset", "textRange.endLine", "textRange.endLineOffset")
      .containsExactly(ruleKey, message, IssueSeverity.MINOR, RuleType.SECURITY_HOTSPOT, "uuid", HotspotStatus.TO_REVIEW, Instant.ofEpochSecond(123456789L), 3, 65, 3, 76);
  }

  @SonarLintTest
  void it_should_track_known_server_hotspots(SonarLintTestHarness harness, @TempDir Path baseDir) {
    var ideFilePath = "Foo.java";
    var filePath = createFile(baseDir, ideFilePath,
      """
        public class Foo {
          void foo() throws Exception {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("MD5");
          }
        }""");
    var projectKey = "projectKey";
    var connectionId = "connectionId";
    var branchName = "main";
    var ruleKey = "java:S4790";
    var message = "Make sure this weak hash algorithm is not used in a sensitive context here.";

    var fileUri = filePath.toUri();
    var client = harness.newFakeClient()
      .withInitialFs(CONFIG_SCOPE_ID, baseDir, List.of(new ClientFileDto(fileUri, baseDir.relativize(filePath), CONFIG_SCOPE_ID, false, null, filePath, null, null, true)))
      .build();
    var server = harness.newFakeSonarQubeServer("2025.1")
      .withProject(projectKey, project -> project.withQualityProfile("qp").withBranch(branchName, branch -> branch
        .withHotspot("uuid", hotspot -> hotspot.withAuthor("author")
          .withCreationDate(Instant.ofEpochSecond(123456789L))
          .withFilePath(ideFilePath)
          .withMessage(message)
          .withRuleKey(ruleKey)
          .withTextRange(new TextRange(3, 65, 3, 76))
          .withStatus(HotspotReviewStatus.TO_REVIEW)
          .withVulnerabilityProbability(VulnerabilityProbability.HIGH))))
      .withQualityProfile("qp", qualityProfile -> qualityProfile.withLanguage("java")
        .withActiveRule(ruleKey, activeRule -> activeRule.withSeverity(IssueSeverity.MAJOR)))
      .withPlugin(TestPlugin.JAVA)
      .start();
    var backend = harness.newBackend()
      .withSonarQubeConnection(connectionId, server,
        storage -> storage.withProject(projectKey,
          project -> project.withRuleSet("java", ruleSet -> ruleSet.withActiveRule(ruleKey, "MINOR"))
            .withMainBranch(branchName, branch -> branch.withHotspot(aStoredHotspot(ideFilePath, ruleKey, message, 3, 65, 3, 76)))))
      .withBackendCapability(SECURITY_HOTSPOTS)
      .withBoundConfigScope(CONFIG_SCOPE_ID, connectionId, projectKey)
      .withConnectedEmbeddedPluginAndEnabledLanguage(TestPlugin.JAVA)
      .start(client);

    var firstPublishedHotspot = analyzeFileAndGetHotspot(backend, fileUri, client);
    var secondPublishedHotspot = analyzeFileAndGetHotspot(backend, fileUri, client);

    assertThat(secondPublishedHotspot)
      .extracting("id", "ruleKey", "primaryMessage", "severityMode.left.severity", "severityMode.left.type", "serverKey", "introductionDate",
        "textRange.startLine", "textRange.startLineOffset", "textRange.endLine", "textRange.endLineOffset")
      .containsExactly(firstPublishedHotspot.getId(), ruleKey, message, IssueSeverity.MINOR, RuleType.SECURITY_HOTSPOT, "uuid", Instant.ofEpochSecond(123456789L), 3, 65, 3, 76);
  }

  @ParameterizedTest
  @ValueSource(strings = {"2025.1", "2025.4", "2026.1", "2026.5", "25.1", "26.9", "26.10", "26.11"})
  @ExtendWith(SonarLintTestHarness.class)
  void it_should_complete_analysis_after_refreshing_project_hotspots(String version, SonarLintTestHarness harness, @TempDir Path baseDir) {
    var files = createHotspotFiles(baseDir);
    var client = harness.newFakeClient().withInitialFs(CONFIG_SCOPE_ID, baseDir, files).build();
    var ruleKey = "java:S4790";
    var server = harness.newFakeSonarQubeServer(version)
      .withProject("projectKey", project -> {
        files.forEach(file -> project.withFile(file.getIdeRelativePath().toString()));
        return project.withQualityProfile("qp").withBranch("main");
      })
      .withQualityProfile("qp", profile -> profile.withLanguage("java")
        .withActiveRule(ruleKey, rule -> rule.withSeverity(IssueSeverity.MAJOR)))
      .withPlugin(TestPlugin.JAVA)
      .start();
    var backend = harness.newBackend()
      .withSonarQubeConnection("connectionId", server)
      .withBackendCapability(FULL_SYNCHRONIZATION)
      .withBackendCapability(SECURITY_HOTSPOTS)
      .withBoundConfigScope(CONFIG_SCOPE_ID, "connectionId", "projectKey")
      .withConnectedEmbeddedPluginAndEnabledLanguage(TestPlugin.JAVA)
      .start(client);
    client.waitForSynchronization();

    analyzeFilesAndVerifyFinalHotspots(backend, files, client);

    server.getMockServer().verify(getRequestedFor(urlEqualTo("/api/system/status")));
    server.getMockServer().verify(getRequestedFor(urlEqualTo("/api/hotspots/search.protobuf?project=projectKey&branch=main&ps=500&p=1")));
    server.getMockServer().verify(0, getRequestedFor(urlPathEqualTo("/api/hotspots/search.protobuf")).withQueryParam("projectKey", matching(".*")));
  }

  @SonarLintTest
  void it_should_complete_analysis_after_refreshing_cloud_project_hotspots(SonarLintTestHarness harness, @TempDir Path baseDir) {
    var files = createHotspotFiles(baseDir);
    var client = harness.newFakeClient().withInitialFs(CONFIG_SCOPE_ID, baseDir, files).build();
    var server = harness.newFakeSonarCloudServer()
      .withOrganization("organization", organization -> organization
        .withProject("projectKey", project -> {
          files.forEach(file -> project.withFile(file.getIdeRelativePath().toString()));
          return project.withQualityProfile("qp").withBranch("main");
        })
        .withQualityProfile("qp", profile -> profile.withLanguage("java")
          .withActiveRule("java:S4790", rule -> rule.withSeverity(IssueSeverity.MAJOR))))
      .withPlugin(TestPlugin.JAVA)
      .start();
    var backend = harness.newBackend()
      .withSonarCloudConnection("connectionId", "organization", true, storage -> storage.withGlobalSettings(Map.of())
        .withProject("projectKey", project -> project
          .withRuleSet("java", ruleSet -> ruleSet.withActiveRule("java:S4790", "MAJOR"))
          .withMainBranch("main")))
      .withSonarQubeCloudEuRegionUri(server.baseUrl())
      .withSonarQubeCloudEuRegionApiUri(server.baseUrl())
      .withBackendCapability(SECURITY_HOTSPOTS)
      .withBoundConfigScope(CONFIG_SCOPE_ID, "connectionId", "projectKey")
      .withConnectedEmbeddedPluginAndEnabledLanguage(TestPlugin.JAVA)
      .start(client);

    analyzeFilesAndVerifyFinalHotspots(backend, files, client);

    server.getMockServer().verify(getRequestedFor(urlEqualTo("/batch/issues?key=projectKey&branch=main")));
    server.getMockServer().verify(getRequestedFor(urlEqualTo("/api/hotspots/search.protobuf?projectKey=projectKey&branch=main&ps=500&p=1")));
    server.getMockServer().verify(0, getRequestedFor(urlPathEqualTo("/api/hotspots/search.protobuf")).withQueryParam("project", matching(".*")));
    server.getMockServer().verify(0, getRequestedFor(urlPathEqualTo("/api/hotspots/pull")));
  }

  @SonarLintTest
  void it_should_complete_analysis_and_refresh_issues_when_the_hotspot_api_is_not_found_while_refreshing_project_findings(SonarLintTestHarness harness, @TempDir Path baseDir) {
    var files = createHotspotFiles(baseDir);
    var client = harness.newFakeClient().withInitialFs(CONFIG_SCOPE_ID, baseDir, files).build();
    var server = harness.newFakeSonarQubeServer("2025.1")
      .withProject("projectKey", project -> project.withQualityProfile("qp").withBranch("main"))
      .withQualityProfile("qp", profile -> profile.withLanguage("java").withActiveRule("java:S4790", rule -> rule.withSeverity(IssueSeverity.MAJOR)))
      .withPlugin(TestPlugin.JAVA)
      .start();
    server.getMockServer().stubFor(get(urlPathMatching("/api/hotspots/.*")).willReturn(aResponse().withStatus(404)));
    var backend = harness.newBackend()
      .withSonarQubeConnection("connectionId", server, storage -> storage.withProject("projectKey",
        project -> project.withRuleSet("java", ruleSet -> ruleSet.withActiveRule("java:S4790", "MAJOR")).withMainBranch("main")))
      .withBackendCapability(SECURITY_HOTSPOTS)
      .withBoundConfigScope(CONFIG_SCOPE_ID, "connectionId", "projectKey")
      .withConnectedEmbeddedPluginAndEnabledLanguage(TestPlugin.JAVA)
      .start(client);

    analyzeFilesAndVerifyFinalHotspots(backend, files, client);

    server.getMockServer().verify(getRequestedFor(urlPathEqualTo("/api/issues/pull")));
    server.getMockServer().verify(getRequestedFor(urlPathEqualTo("/api/hotspots/search.protobuf")).withoutQueryParam("files"));
  }

  @ParameterizedTest
  @ValueSource(ints = {1, 11})
  @ExtendWith(SonarLintTestHarness.class)
  void it_should_complete_analysis_and_refresh_issues_when_the_cloud_hotspot_api_is_not_found(int filesCount, SonarLintTestHarness harness, @TempDir Path baseDir) {
    var files = createHotspotFiles(baseDir, filesCount);
    var client = harness.newFakeClient().withInitialFs(CONFIG_SCOPE_ID, baseDir, files).build();
    var server = harness.newFakeSonarCloudServer()
      .withOrganization("organization", organization -> organization
        .withProject("projectKey", project -> {
          files.forEach(file -> project.withFile(file.getIdeRelativePath().toString()));
          return project.withQualityProfile("qp").withBranch("main");
        })
        .withQualityProfile("qp", profile -> profile.withLanguage("java")
          .withActiveRule("java:S4790", rule -> rule.withSeverity(IssueSeverity.MAJOR))))
      .withPlugin(TestPlugin.JAVA)
      .start();
    server.getMockServer().stubFor(get(urlPathMatching("/api/hotspots/.*")).willReturn(aResponse().withStatus(404)));
    var backend = harness.newBackend()
      .withSonarCloudConnection("connectionId", "organization", true, storage -> storage.withGlobalSettings(Map.of())
        .withProject("projectKey", project -> project
          .withRuleSet("java", ruleSet -> ruleSet.withActiveRule("java:S4790", "MAJOR"))
          .withMainBranch("main")))
      .withSonarQubeCloudEuRegionUri(server.baseUrl())
      .withSonarQubeCloudEuRegionApiUri(server.baseUrl())
      .withBackendCapability(SECURITY_HOTSPOTS)
      .withBoundConfigScope(CONFIG_SCOPE_ID, "connectionId", "projectKey")
      .withConnectedEmbeddedPluginAndEnabledLanguage(TestPlugin.JAVA)
      .start(client);

    analyzeFilesAndVerifyFinalHotspots(backend, files, client);

    server.getMockServer().verify(getRequestedFor(urlPathEqualTo("/batch/issues")));
    var hotspotSearch = getRequestedFor(urlPathEqualTo("/api/hotspots/search.protobuf"));
    server.getMockServer().verify(filesCount == 1 ? hotspotSearch.withQueryParam("files", matching(".+")) : hotspotSearch.withoutQueryParam("files"));
  }

  private static List<ClientFileDto> createHotspotFiles(Path baseDir) {
    return createHotspotFiles(baseDir, 11);
  }

  private static List<ClientFileDto> createHotspotFiles(Path baseDir, int count) {
    return IntStream.range(0, count)
      .mapToObj(index -> createFile(baseDir, "Foo" + index + ".java", """
        public class Foo%d {
          void foo() throws Exception {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("MD5");
          }
        }""".formatted(index)))
      .map(file -> new ClientFileDto(file.toUri(), baseDir.relativize(file), CONFIG_SCOPE_ID, false, null, file, null, null, true))
      .toList();
  }

  private void analyzeFilesAndVerifyFinalHotspots(SonarLintTestRpcServer backend, List<ClientFileDto> files, SonarLintRpcClientDelegate client) {
    var fileUris = files.stream().map(ClientFileDto::getUri).toList();
    var analysisId = UUID.randomUUID();
    var analysisResult = backend.getAnalysisService().analyzeFilesAndTrack(
      new AnalyzeFilesAndTrackParams(CONFIG_SCOPE_ID, analysisId, fileUris, Map.of(), true)).join();

    assertThat(analysisResult.getFailedAnalysisFiles()).isEmpty();
    var publishedHotspots = getPublishedHotspots(client, analysisId);
    assertThat(publishedHotspots).containsOnlyKeys(fileUris);
    assertThat(publishedHotspots.values()).allSatisfy(hotspots -> {
      assertThat(hotspots).hasSize(1);
      assertThat(hotspots.get(0).getRuleKey()).isEqualTo("java:S4790");
    });
  }

  @SonarLintTest
  void it_should_not_track_server_hotspots_in_standalone_mode(SonarLintTestHarness harness, @TempDir Path baseDir) {
    var ideFilePath = "Foo.java";
    var filePath = createFile(baseDir, ideFilePath,
      """
        package sonar;
        import java.security.MessageDigest;
        public class Foo {
          public void run() throws Exception {
            MessageDigest md = MessageDigest.getInstance("MD5");
          }
        }""");
    var fileUri = filePath.toUri();
    var client = harness.newFakeClient()
      .withInitialFs(CONFIG_SCOPE_ID, baseDir, List.of(new ClientFileDto(fileUri, baseDir.relativize(filePath), CONFIG_SCOPE_ID, false, null, filePath, null, null, true)))
      .build();
    var backend = harness.newBackend()
      .withBackendCapability(SECURITY_HOTSPOTS)
      .withUnboundConfigScope(CONFIG_SCOPE_ID)
      .withStandaloneEmbeddedPluginAndEnabledLanguage(TestPlugin.JAVA)
      .start(client);

    var analysisId = UUID.randomUUID();
    backend.getAnalysisService().analyzeFilesAndTrack(
      new AnalyzeFilesAndTrackParams(CONFIG_SCOPE_ID, analysisId, List.of(fileUri), Map.of(), true))
      .join();

    verify(client, timeout(2000).times(0)).raiseHotspots(any(), any(), anyBoolean(), any());
  }

  private RaisedHotspotDto analyzeFileAndGetHotspot(SonarLintTestRpcServer backend, URI fileUri, SonarLintRpcClientDelegate client) {
    var analysisId = UUID.randomUUID();
    var analysisResult = backend.getAnalysisService().analyzeFilesAndTrack(
      new AnalyzeFilesAndTrackParams(CONFIG_SCOPE_ID, analysisId, List.of(fileUri), Map.of(), true))
      .join();
    var publishedHotspotsByFile = getPublishedHotspots(client, analysisId);
    assertThat(analysisResult.getFailedAnalysisFiles()).isEmpty();
    assertThat(publishedHotspotsByFile).containsOnlyKeys(fileUri);
    var publishedHotspots = publishedHotspotsByFile.get(fileUri);
    assertThat(publishedHotspots).hasSize(1);
    return publishedHotspots.get(0);
  }

  private Map<URI, List<RaisedHotspotDto>> getPublishedHotspots(SonarLintRpcClientDelegate client, UUID analysisId) {
    await().atMost(20, TimeUnit.SECONDS).untilAsserted(() -> verify(client).raiseHotspots(eq(CONFIG_SCOPE_ID), any(), eq(false), eq(analysisId)));
    ArgumentCaptor<Map<URI, List<RaisedHotspotDto>>> trackedIssuesCaptor = ArgumentCaptor.forClass(Map.class);
    verify(client).raiseHotspots(eq(CONFIG_SCOPE_ID), trackedIssuesCaptor.capture(), eq(false), eq(analysisId));
    return trackedIssuesCaptor.getValue();
  }

  private static ServerSecurityHotspotBuilder aStoredHotspot(String ideFilePath, String ruleKey, String message, int startLine, int startOffset,
    int endLine, int endOffset) {
    return aServerHotspot("uuid")
      .withAssignee("author")
      .withIntroductionDate(Instant.ofEpochSecond(123456789L))
      .withFilePath(ideFilePath)
      .withMessage(message)
      .withRuleKey(ruleKey)
      .withTextRange(new TextRangeWithHash(startLine, startOffset, endLine, endOffset, "hash"))
      .withStatus(HotspotReviewStatus.TO_REVIEW)
      .withVulnerabilityProbability(VulnerabilityProbability.HIGH);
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

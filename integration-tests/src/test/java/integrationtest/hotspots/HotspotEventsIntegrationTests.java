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
package integrationtest.hotspots;

import com.github.tomakehurst.wiremock.client.WireMock;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.sonarsource.sonarlint.core.commons.HotspotReviewStatus;
import org.sonarsource.sonarlint.core.commons.RuleType;
import org.sonarsource.sonarlint.core.commons.VulnerabilityProbability;
import org.sonarsource.sonarlint.core.commons.api.TextRange;
import org.sonarsource.sonarlint.core.commons.api.TextRangeWithHash;
import org.sonarsource.sonarlint.core.commons.log.SonarLintLogTester;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.hotspot.HotspotStatus;
import org.sonarsource.sonarlint.core.rpc.protocol.common.ClientFileDto;
import org.sonarsource.sonarlint.core.rpc.protocol.common.IssueSeverity;
import org.sonarsource.sonarlint.core.serverapi.hotspot.ServerHotspot;
import org.sonarsource.sonarlint.core.test.utils.SonarLintTestRpcServer;
import org.sonarsource.sonarlint.core.test.utils.junit5.SonarLintTest;
import org.sonarsource.sonarlint.core.test.utils.junit5.SonarLintTestHarness;
import utils.TestPlugin;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.BackendCapability.FULL_SYNCHRONIZATION;
import static org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.BackendCapability.SECURITY_HOTSPOTS;
import static org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.BackendCapability.SERVER_SENT_EVENTS;
import static org.sonarsource.sonarlint.core.rpc.protocol.common.Language.JAVA;
import static org.sonarsource.sonarlint.core.test.utils.storage.ServerIssueFixtures.aServerIssue;
import static org.sonarsource.sonarlint.core.test.utils.storage.ServerSecurityHotspotFixture.aServerHotspot;
import static utils.AnalysisUtils.analyzeFileAndGetHotspots;

class HotspotEventsIntegrationTests {

  @RegisterExtension
  static SonarLintLogTester logTester = new SonarLintLogTester();
  private static final String CONFIG_SCOPE_ID = "CONFIG_SCOPE_ID";

  @Nested
  class WhenReceivingSecurityHotspotRaisedEvent {
    @SonarLintTest
    void it_should_add_hotspot_in_storage(SonarLintTestHarness harness) {
      var server = harness.newFakeSonarQubeServer("2025.1")
        .withServerSentEventsEnabled()
        .withProject("projectKey",
          project -> project.withBranch("branchName"))
        .start();
      var backend = harness.newBackend()
        .withExtraEnabledLanguagesInConnectedMode(JAVA)
        .withBackendCapability(SERVER_SENT_EVENTS)
        .withSonarQubeConnection("connectionId", server,
          storage -> storage.withProject("projectKey", project -> project.withMainBranch("branchName")))
        .withBoundConfigScope("configScope", "connectionId", "projectKey")
        .start();

      server.pushEvent("""
        event: SecurityHotspotRaised
        data: {\
          "status": "TO_REVIEW",\
          "vulnerabilityProbability": "MEDIUM",\
          "creationDate": 1685006550000,\
          "mainLocation": {\
            "filePath": "file/path",\
            "message": "Make sure that using this pseudorandom number generator is safe here.",\
            "textRange": {\
              "startLine": 12,\
              "startLineOffset": 29,\
              "endLine": 12,\
              "endLineOffset": 36,\
              "hash": "43b5c9175984c071f30b873fdce0a000"\
            }\
          },\
          "ruleKey": "java:S2245",\
          "key": "AYhSN6mVrRF_krvNbHl1",\
          "projectKey": "projectKey",\
          "branch": "branchName"\
        }

        """);

      await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> assertThat(readHotspots(backend, "connectionId", "projectKey", "branchName", "file/path"))
        .extracting(ServerHotspot::getKey)
        .containsOnly("AYhSN6mVrRF_krvNbHl1"));
    }

    @SonarLintTest
    void it_should_add_reviewed_hotspot_in_storage(SonarLintTestHarness harness) {
      var server = harness.newFakeSonarQubeServer("2025.1")
        .withServerSentEventsEnabled()
        .withProject("projectKey",
          project -> project.withBranch("branchName"))
        .start();
      var backend = harness.newBackend()
        .withExtraEnabledLanguagesInConnectedMode(JAVA)
        .withBackendCapability(SERVER_SENT_EVENTS)
        .withSonarQubeConnection("connectionId", server,
          storage -> storage.withProject("projectKey", project -> project.withMainBranch("branchName")))
        .withBoundConfigScope("configScope", "connectionId", "projectKey")
        .start();

      server.pushEvent("""
        event: SecurityHotspotRaised
        data: {\
          "status": "REVIEWED",\
          "resolution": "ACKNOWLEDGED",\
          "vulnerabilityProbability": "MEDIUM",\
          "creationDate": 1685006550000,\
          "mainLocation": {\
            "filePath": "file/path",\
            "message": "Make sure that using this pseudorandom number generator is safe here.",\
            "textRange": {\
              "startLine": 12,\
              "startLineOffset": 29,\
              "endLine": 12,\
              "endLineOffset": 36,\
              "hash": "43b5c9175984c071f30b873fdce0a000"\
            }\
          },\
          "ruleKey": "java:S2245",\
          "key": "AYhSN6mVrRF_krvNbHl1",\
          "projectKey": "projectKey",\
          "branch": "branchName"\
        }

        """);

      await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> assertThat(readHotspots(backend, "connectionId", "projectKey", "branchName", "file/path"))
        .extracting(ServerHotspot::getKey, ServerHotspot::getStatus)
        .containsExactly(tuple("AYhSN6mVrRF_krvNbHl1", HotspotReviewStatus.ACKNOWLEDGED)));
    }
  }

  @Nested
  class WhenReceivingSecurityHotspotClosedEvent {
    @SonarLintTest
    void it_should_remove_hotspot_from_storage(SonarLintTestHarness harness) {
      var server = harness.newFakeSonarQubeServer("2025.1")
        .withServerSentEventsEnabled()
        .withProject("projectKey",
          project -> project.withBranch("branchName"))
        .start();
      var backend = harness.newBackend()
        .withExtraEnabledLanguagesInConnectedMode(JAVA)
        .withBackendCapability(SERVER_SENT_EVENTS)
        .withSonarQubeConnection("connectionId", server,
          storage -> storage.withProject("projectKey", project -> project.withMainBranch("branchName", branch -> branch.withHotspot(aServerHotspot("hotspotKey")))))
        .withBoundConfigScope("configScope", "connectionId", "projectKey")
        .start();

      server.pushEvent("""
        event: SecurityHotspotClosed
        data: {\
            "key": "hotspotKey",\
            "projectKey": "projectKey",\
            "filePath": "file/path"\
        }

        """);

      await().untilAsserted(() -> assertThat(readHotspots(backend, "connectionId", "projectKey", "branchName", "file/path"))
        .isEmpty());
    }

    @SonarLintTest
    void should_republish_hotspots_without_closed_one(SonarLintTestHarness harness, @TempDir Path baseDir) {
      var filePath = createFile(baseDir, "Foo.java",
        """
          public class Foo {
            void foo() throws Exception {
              java.security.MessageDigest md1 = java.security.MessageDigest.getInstance("MD5");
              java.security.MessageDigest md2 = java.security.MessageDigest.getInstance("SHA1");
            }
          }
          """);
      var fileUri = filePath.toUri();
      var connectionId = "connectionId";
      var branchName = "branchName";
      var projectKey = "projectKey";
      var serverHotspotKey1 = "myHotspotKey1";
      var serverHotspotKey2 = "myHotspotKey2";
      var client = harness.newFakeClient()
        .withToken(connectionId, "token")
        .withInitialFs(CONFIG_SCOPE_ID, baseDir, List.of(new ClientFileDto(fileUri, baseDir.relativize(filePath), CONFIG_SCOPE_ID, false, null, filePath, null, null, true)))
        .build();
      when(client.matchSonarProjectBranch(eq(CONFIG_SCOPE_ID), eq("main"), eq(Set.of("main", branchName)), any())).thenReturn(branchName);
      var introductionDate = Instant.now().truncatedTo(ChronoUnit.SECONDS);
      var serverWithHotspots = harness.newFakeSonarQubeServer("2025.1")
        .withServerSentEventsEnabled()
        .withQualityProfile("qpKey", qualityProfile -> qualityProfile.withLanguage("java").withActiveRule("java:S4790", activeRule -> activeRule
          .withSeverity(IssueSeverity.MAJOR)))
        .withProject(projectKey,
          project -> project
            .withQualityProfile("qpKey")
            .withBranch(branchName,
              branch -> branch.withHotspot(serverHotspotKey1, hotspot -> hotspot
                  .withFilePath(baseDir.relativize(filePath).toString())
                  .withStatus(HotspotReviewStatus.TO_REVIEW)
                  .withVulnerabilityProbability(VulnerabilityProbability.HIGH)
                  .withTextRange(new TextRange(3, 39, 3, 50))
                  .withRuleKey("java:S4790")
                  .withMessage("Make sure this weak hash algorithm is not used in a sensitive context here.")
                  .withCreationDate(introductionDate)
                  .withAuthor("author"))
                .withHotspot(serverHotspotKey2, hotspot -> hotspot
                  .withFilePath(baseDir.relativize(filePath).toString())
                  .withStatus(HotspotReviewStatus.TO_REVIEW)
                  .withVulnerabilityProbability(VulnerabilityProbability.HIGH)
                  .withTextRange(new TextRange(4, 39, 4, 51))
                  .withRuleKey("java:S4790")
                  .withMessage("Make sure this weak hash algorithm is not used in a sensitive context here.")
                  .withCreationDate(introductionDate)
                  .withAuthor("author"))))
        .withPlugin(TestPlugin.JAVA)
        .start();
      var backend = harness.newBackend()
        .withExtraEnabledLanguagesInConnectedMode(JAVA)
        .withBackendCapability(SECURITY_HOTSPOTS, SERVER_SENT_EVENTS, FULL_SYNCHRONIZATION)
        .withSonarQubeConnection(connectionId, serverWithHotspots)
        .withBoundConfigScope(CONFIG_SCOPE_ID, connectionId, projectKey)
        .start(client);
      await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> assertThat(client.getSynchronizedConfigScopeIds()).contains(CONFIG_SCOPE_ID));
      analyzeFileAndGetHotspots(fileUri, client, backend, CONFIG_SCOPE_ID);
      var raisedHotspots = client.getRaisedHotspotsForScopeId(CONFIG_SCOPE_ID).get(fileUri);
      assertThat(raisedHotspots).hasSize(2);
      client.cleanRaisedHotspots();

      serverWithHotspots.pushEvent("""
        event: SecurityHotspotClosed
        data: {\
            "key": "myHotspotKey1",\
            "projectKey": "projectKey",\
            "filePath": "Foo.java"\
        }

        """);

      await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> assertThat(client.getRaisedHotspotsForScopeId(CONFIG_SCOPE_ID)).isNotEmpty());
      raisedHotspots = client.getRaisedHotspotsForScopeId(CONFIG_SCOPE_ID).get(fileUri);

      assertThat(raisedHotspots).hasSize(1);
      var raisedHotspot = raisedHotspots.get(0);
      assertThat(raisedHotspot.getServerKey()).isEqualTo(serverHotspotKey2);
    }
  }

  @Nested
  class WhenReceivingSecurityHotspotChangedEvent {

    @SonarLintTest
    void it_should_update_hotspot_in_storage_when_changing_status(SonarLintTestHarness harness) {
      var server = harness.newFakeSonarQubeServer("2025.1")
        .withServerSentEventsEnabled()
        .withProject("projectKey",
          project -> project.withBranch("branchName"))
        .start();
      var backend = harness.newBackend()
        .withExtraEnabledLanguagesInConnectedMode(JAVA)
        .withBackendCapability(SERVER_SENT_EVENTS)
        .withSonarQubeConnection("connectionId", server,
          storage -> storage.withProject("projectKey",
            project -> project.withMainBranch("branchName", branch -> branch.withHotspot(aServerHotspot("AYhSN6mVrRF_krvNbHl1").withStatus(HotspotReviewStatus.TO_REVIEW)))))
        .withBoundConfigScope("configScope", "connectionId", "projectKey")
        .start();

      server.pushEvent("""
        event: SecurityHotspotChanged
        data: {\
          "key": "AYhSN6mVrRF_krvNbHl1",\
          "projectKey": "projectKey",\
          "updateDate": 1685007187000,\
          "status": "REVIEWED",\
          "assignee": "assigneeEmail",\
          "resolution": "SAFE",\
          "filePath": "file/path"\
        }

        """);

      await().untilAsserted(() -> assertThat(readHotspots(backend, "connectionId", "projectKey", "branchName", "file/path"))
        .extracting(ServerHotspot::getKey, ServerHotspot::getStatus)
        .containsOnly(tuple("AYhSN6mVrRF_krvNbHl1", HotspotReviewStatus.SAFE)));
    }

    @SonarLintTest
    void it_should_update_known_findings_store_when_changing_status(SonarLintTestHarness harness, @TempDir Path baseDir) {
      // create a file with hotspot in it
      var filePath = createFile(baseDir, "Foo.java", """
        public class Foo {
          String ip = "192.168.12.42"; // Sensitive
          Socket socket = new Socket(ip, 6667);
        }
        """);
      var fileUri = filePath.toUri();

      var connectionId = "connectionId";
      var branchName = "branchName";
      String projectKey = "projectKey";
      var serverHotspotKey = "myHotspotKey";

      var client = harness.newFakeClient()
        .withToken(connectionId, "token")
        .withInitialFs(CONFIG_SCOPE_ID, baseDir, List.of(new ClientFileDto(fileUri, baseDir.relativize(filePath), CONFIG_SCOPE_ID, false, null, filePath, null, null, true)))
        .withMatchedBranch(CONFIG_SCOPE_ID, branchName)
        .build();

      var server = harness.newFakeSonarQubeServer("2025.1")
        .withPlugin(TestPlugin.JAVA)
        .withProject(projectKey,
          project -> project
            .withBranch(branchName))
        .withServerSentEventsEnabled()
        .start();

      // initialize backend with pre-filled storage with matching hotspot and active rule
      var backend = harness.newBackend()
        .withExtraEnabledLanguagesInConnectedMode(JAVA)
        .withBackendCapability(SERVER_SENT_EVENTS, SECURITY_HOTSPOTS)
        .withSonarQubeConnection(connectionId, server,
          storage -> storage.withProject(projectKey,
              project -> project
                .withMainBranch(branchName, branch -> branch.withHotspot(aServerHotspot(serverHotspotKey)
                  .withStatus(HotspotReviewStatus.TO_REVIEW)
                  .withFilePath(baseDir.relativize(filePath).toString())
                  .withTextRange(new TextRangeWithHash(2, 14, 2, 29, "c50a46d24d0975188e037e408583ad30"))
                  .withRuleKey("java:S1313")
                  .withMessage("Make sure using this hardcoded IP address is safe here.")
                  .withVulnerabilityProbability(VulnerabilityProbability.LOW)
                ))
                .withRuleSet("java", ruleSetBuilder -> ruleSetBuilder.withActiveRule("java:S1313", "BLOCKER"))
            )
            .withPlugin(TestPlugin.JAVA))
        .withBoundConfigScope(CONFIG_SCOPE_ID, connectionId, projectKey)
        .start(client);

      // run analysis in order to populate known findings repository
      analyzeFileAndGetHotspots(fileUri, client, backend, CONFIG_SCOPE_ID);

      // trigger an SSE
      server.pushEvent(String.format("""
        event: SecurityHotspotChanged
        data: {\
          "key": "%s",\
          "projectKey": %s,\
          "updateDate": 1685007187000,\
          "status": "REVIEWED",\
          "assignee": "assigneeEmail",\
          "resolution": "SAFE",\
          "filePath": "%s"\
        }
        
        """, serverHotspotKey, projectKey, baseDir.relativize(filePath)));

      // assert that the backend has updated the hotspot status
      await().untilAsserted(() -> assertThat(readHotspots(backend, connectionId, projectKey, branchName, baseDir.relativize(filePath).toString()))
        .extracting(ServerHotspot::getKey, ServerHotspot::getStatus)
        .containsOnly(tuple(serverHotspotKey, HotspotReviewStatus.SAFE)));

      // assert that the client has updated the known findings store
      await().atMost(Duration.ofMinutes(1)).untilAsserted(() -> assertThat(client.getRaisedHotspotsForScopeId(CONFIG_SCOPE_ID)).isNotEmpty());
      var raisedHotspots = client.getRaisedHotspotsForScopeId(CONFIG_SCOPE_ID).get(fileUri);

      assertThat(raisedHotspots).isNotEmpty();
      var raisedIssueDto = raisedHotspots.get(0);
      assertTrue(raisedIssueDto.isResolved());
      assertThat(raisedIssueDto.getServerKey()).isEqualTo(serverHotspotKey);
    }

    @SonarLintTest
    void it_should_update_hotspot_in_storage_when_changing_assignee(SonarLintTestHarness harness) {
      var server = harness.newFakeSonarQubeServer("2025.1")
        .withServerSentEventsEnabled()
        .withProject("projectKey",
          project -> project.withBranch("branchName"))
        .start();
      var backend = harness.newBackend()
        .withExtraEnabledLanguagesInConnectedMode(JAVA)
        .withBackendCapability(SERVER_SENT_EVENTS)
        .withSonarQubeConnection("connectionId", server,
          storage -> storage.withProject("projectKey",
            project -> project.withMainBranch("branchName", branch -> branch.withHotspot(aServerHotspot("AYhSN6mVrRF_krvNbHl1").withAssignee("previousAssignee")))))
        .withBoundConfigScope("configScope", "connectionId", "projectKey")
        .start();

      server.pushEvent("""
        event: SecurityHotspotChanged
        data: {\
          "key": "AYhSN6mVrRF_krvNbHl1",\
          "projectKey": "projectKey",\
          "updateDate": 1685007187000,\
          "status": "REVIEWED",\
          "assignee": "assigneeEmail",\
          "resolution": "SAFE",\
          "filePath": "file/path"\
        }

        """);

      await().untilAsserted(() -> assertThat(readHotspots(backend, "connectionId", "projectKey", "branchName", "file/path"))
        .extracting(ServerHotspot::getKey, ServerHotspot::getAssignee)
        .containsOnly(tuple("AYhSN6mVrRF_krvNbHl1", "assigneeEmail")));
    }

    @SonarLintTest
    void should_raise_hotspot_with_changed_data(SonarLintTestHarness harness, @TempDir Path baseDir) {
      var filePath = createFile(baseDir, "Foo.java",
        """
          public class Foo {
            void foo() throws Exception {
              java.security.MessageDigest md = java.security.MessageDigest.getInstance("MD5");
            }
          }
          """);
      var fileUri = filePath.toUri();
      var connectionId = "connectionId";
      var branchName = "branchName";
      var projectKey = "projectKey";
      var serverHotspotKey = "myHotspotKey";
      var client = harness.newFakeClient()
        .withToken(connectionId, "token")
        .withInitialFs(CONFIG_SCOPE_ID, baseDir, List.of(new ClientFileDto(fileUri, baseDir.relativize(filePath), CONFIG_SCOPE_ID, false, null, filePath, null, null, true)))
        .build();
      when(client.matchSonarProjectBranch(eq(CONFIG_SCOPE_ID), eq("main"), eq(Set.of("main", branchName)), any())).thenReturn(branchName);
      var introductionDate = Instant.now().truncatedTo(ChronoUnit.SECONDS);
      var serverWithHotspots = harness.newFakeSonarQubeServer("2025.1")
        .withServerSentEventsEnabled()
        .withQualityProfile("qpKey", qualityProfile -> qualityProfile.withLanguage("java").withActiveRule("java:S4790", activeRule -> activeRule
          .withSeverity(IssueSeverity.MAJOR)))
        .withProject(projectKey,
          project -> project
            .withQualityProfile("qpKey")
            .withBranch(branchName,
              branch -> branch.withHotspot(serverHotspotKey, hotspot -> hotspot
                .withFilePath(baseDir.relativize(filePath).toString())
                .withStatus(HotspotReviewStatus.TO_REVIEW)
                .withVulnerabilityProbability(VulnerabilityProbability.HIGH)
                .withTextRange(new TextRange(3, 37, 3, 48))
                .withRuleKey("java:S4790")
                .withMessage("Make sure this weak hash algorithm is not used in a sensitive context here.")
                .withCreationDate(introductionDate)
                .withAuthor("author"))))
        .withPlugin(TestPlugin.JAVA)
        .start();
      var backend = harness.newBackend()
        .withExtraEnabledLanguagesInConnectedMode(JAVA)
        .withBackendCapability(SECURITY_HOTSPOTS, SERVER_SENT_EVENTS, FULL_SYNCHRONIZATION)
        .withSonarQubeConnection(connectionId, serverWithHotspots)
        .withBoundConfigScope(CONFIG_SCOPE_ID, connectionId, projectKey)
        .start(client);
      await().untilAsserted(() -> assertThat(client.getSynchronizedConfigScopeIds()).contains(CONFIG_SCOPE_ID));
      analyzeFileAndGetHotspots(fileUri, client, backend, CONFIG_SCOPE_ID);
      client.cleanRaisedHotspots();

      serverWithHotspots.pushEvent("event: SecurityHotspotChanged\n" +
        "data: {" +
        "  \"key\": \"myHotspotKey\"," +
        "  \"projectKey\": \"projectKey\"," +
        "  \"updateDate\": 1685007187000," +
        "  \"status\": \"REVIEWED\"," +
        "  \"assignee\": \"assigneeEmail\"," +
        "  \"resolution\": \"SAFE\"," +
        "  \"filePath\": \"" + baseDir.relativize(filePath) + "\"" +
        "}\n\n");

      await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> assertThat(client.getRaisedHotspotsForScopeIdAsList(CONFIG_SCOPE_ID)).isNotEmpty());
      var raisedHotspots = client.getRaisedHotspotsForScopeId(CONFIG_SCOPE_ID).get(fileUri);

      assertThat(raisedHotspots).hasSize(1);
      var raisedHotspot = raisedHotspots.get(0);
      assertThat(raisedHotspot.getServerKey()).isEqualTo(serverHotspotKey);
      assertThat(raisedHotspot.getStatus()).isEqualTo(HotspotStatus.SAFE);
    }
  }

  @Nested
  class WhenReceivingHotspotEventsThatCannotBeApplied {

    @SonarLintTest
    void it_should_drop_them_and_keep_processing_following_events(SonarLintTestHarness harness) {
      var server = harness.newFakeSonarQubeServer("2025.1")
        .withServerSentEventsEnabled()
        .withProject("projectKey",
          project -> project.withBranch("branchName"))
        .start();
      var client = harness.newFakeClient().build();
      var backend = harness.newBackend()
        .withExtraEnabledLanguagesInConnectedMode(JAVA)
        .withBackendCapability(SERVER_SENT_EVENTS)
        .withSonarQubeConnection("connectionId", server,
          storage -> storage.withProject("projectKey",
            project -> project.withMainBranch("branchName", branch -> branch.withHotspot(aServerHotspot("knownKey").withStatus(HotspotReviewStatus.TO_REVIEW)))))
        .withBoundConfigScope("configScope", "connectionId", "projectKey")
        .start(client);

      // unknown hotspot
      server.pushEvent("""
        event: SecurityHotspotChanged
        data: {\
          "key": "unknownKey",\
          "projectKey": "projectKey",\
          "updateDate": 1685007187000,\
          "status": "REVIEWED",\
          "resolution": "SAFE",\
          "filePath": "file/path"\
        }

        """);
      // unknown hotspot
      server.pushEvent("""
        event: SecurityHotspotClosed
        data: {\
          "key": "unknownKey",\
          "projectKey": "projectKey",\
          "filePath": "file/path"\
        }

        """);
      // payload that cannot be parsed
      server.pushEvent("""
        event: SecurityHotspotRaised
        data: {\
          "status": "TO_REVIEW",\
          "vulnerabilityProbability": "NOT_A_PROBABILITY",\
          "creationDate": 1685006550000,\
          "mainLocation": {\
            "filePath": "file/path",\
            "message": "msg",\
            "textRange": {"startLine": 12, "startLineOffset": 29, "endLine": 12, "endLineOffset": 36, "hash": "hash"}\
          },\
          "ruleKey": "java:S2245",\
          "key": "malformedKey",\
          "projectKey": "projectKey",\
          "branch": "branchName"\
        }

        """);
      // the event stream must still process this one
      server.pushEvent("""
        event: SecurityHotspotChanged
        data: {\
          "key": "knownKey",\
          "projectKey": "projectKey",\
          "updateDate": 1685007187000,\
          "status": "REVIEWED",\
          "resolution": "SAFE",\
          "filePath": "file/path"\
        }

        """);

      await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> assertThat(readHotspots(backend, "connectionId", "projectKey", "branchName", "file/path"))
        .extracting(ServerHotspot::getKey, ServerHotspot::getStatus)
        .containsExactly(tuple("knownKey", HotspotReviewStatus.SAFE)));
      await().untilAsserted(() -> assertThat(client.getLogMessages()).anyMatch(log -> log.contains("Cannot parse 'SecurityHotspotRaised' received event")));
      await().untilAsserted(() -> assertThat(client.getLogMessages()).contains("Ignoring 'changed' event for unknown hotspot 'unknownKey' of project 'projectKey'"));
      await().untilAsserted(() -> assertThat(client.getLogMessages()).contains("Ignoring 'closed' event for unknown hotspot 'unknownKey' of project 'projectKey'"));
    }

    // Documents that handling a hotspot event never depends on the hotspot API, which is going away on the server.
    @ParameterizedTest(name = "hotspot event should be handled and not break the stream when api/hotspots/* answers HTTP {0}")
    @ValueSource(ints = {404, 410})
    @ExtendWith(SonarLintTestHarness.class)
    void it_should_handle_hotspot_event_and_following_issue_event_when_hotspot_api_is_gone(int status, SonarLintTestHarness harness) {
      var server = harness.newFakeSonarQubeServer("2025.1")
        .withServerSentEventsEnabled()
        .withProject("projectKey",
          project -> project.withBranch("branchName"))
        .start();
      server.getMockServer().stubFor(WireMock.any(urlPathMatching("/api/hotspots/.*")).willReturn(aResponse().withStatus(status)));
      var client = harness.newFakeClient().build();
      var backend = harness.newBackend()
        .withExtraEnabledLanguagesInConnectedMode(JAVA)
        .withBackendCapability(SERVER_SENT_EVENTS)
        .withSonarQubeConnection("connectionId", server,
          storage -> storage.withProject("projectKey",
            project -> project.withMainBranch("branchName", branch -> branch.withIssue(aServerIssue("issueKey").withType(RuleType.BUG)))))
        .withBoundConfigScope("configScope", "connectionId", "projectKey")
        .start(client);

      server.pushEvent("""
        event: SecurityHotspotRaised
        data: {\
          "status": "TO_REVIEW",\
          "vulnerabilityProbability": "MEDIUM",\
          "creationDate": 1685006550000,\
          "mainLocation": {\
            "filePath": "file/path",\
            "message": "msg",\
            "textRange": {"startLine": 12, "startLineOffset": 29, "endLine": 12, "endLineOffset": 36, "hash": "hash"}\
          },\
          "ruleKey": "java:S2245",\
          "key": "hotspotKey",\
          "projectKey": "projectKey",\
          "branch": "branchName"\
        }

        """);
      server.pushEvent("""
        event: IssueChanged
        data: {\
          "projectKey": "projectKey",\
          "issues": [{"issueKey": "issueKey", "branchName": "branchName"}],\
          "resolved": true\
        }

        """);

      await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
        assertThat(readHotspots(backend, "connectionId", "projectKey", "branchName", "file/path"))
          .extracting(ServerHotspot::getKey)
          .containsExactly("hotspotKey");
        assertThat(backend.getIssueStorageService().connection("connectionId").project("projectKey").findings().getIssue("issueKey").isResolved()).isTrue();
      });
      assertThat(server.getMockServer().findAll(anyRequestedFor(urlPathMatching("/api/hotspots/.*")))).isEmpty();
    }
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

  private Collection<ServerHotspot> readHotspots(SonarLintTestRpcServer backend, String connectionId, String projectKey, String branchName, String filePath) {
    return backend.getIssueStorageService().connection(connectionId).project(projectKey).findings().loadHotspots(branchName, Path.of(filePath));
  }
}

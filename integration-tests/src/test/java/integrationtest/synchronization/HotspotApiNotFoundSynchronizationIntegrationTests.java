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
package integrationtest.synchronization;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.sonarsource.sonarlint.core.commons.RuleType;
import org.sonarsource.sonarlint.core.commons.api.TextRange;
import org.sonarsource.sonarlint.core.rpc.protocol.common.Language;
import org.sonarsource.sonarlint.core.test.utils.SonarLintTestRpcServer;
import org.sonarsource.sonarlint.core.test.utils.junit5.SonarLintTest;
import org.sonarsource.sonarlint.core.test.utils.junit5.SonarLintTestHarness;
import org.sonarsource.sonarlint.core.test.utils.server.ServerFixture.AbstractServerBuilder.ServerProjectBuilder.ServerProjectBranchBuilder;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.BackendCapability.FULL_SYNCHRONIZATION;
import static org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.BackendCapability.SECURITY_HOTSPOTS;
import static org.sonarsource.sonarlint.core.test.utils.storage.ServerSecurityHotspotFixture.aServerHotspot;

class HotspotApiNotFoundSynchronizationIntegrationTests {

  @ParameterizedTest
  @ValueSource(ints = {404, 410})
  @ExtendWith(SonarLintTestHarness.class)
  void it_should_still_synchronize_issues_and_taint_of_every_project_and_branch_when_the_hotspot_api_is_gone(int status, SonarLintTestHarness harness) {
    var server = harness.newFakeSonarQubeServer("2025.1")
      .withProject("projectA", project -> project
        .withBranch("main", branch -> withIssueAndTaint(branch, "issueA-main", "taintA-main"))
        .withBranch("dev", branch -> withIssueAndTaint(branch, "issueA-dev", "taintA-dev")))
      .withProject("projectB", project -> project
        .withBranch("main", branch -> withIssueAndTaint(branch, "issueB-main", "taintB-main")))
      .start();
    server.getMockServer().stubFor(get(urlPathMatching("/api/hotspots/.*")).willReturn(aResponse().withStatus(status)));
    var client = harness.newFakeClient()
      .withMatchedBranch("scopeA-main", "main")
      .withMatchedBranch("scopeA-dev", "dev")
      .withMatchedBranch("scopeB-main", "main")
      .build();

    var backend = harness.newBackend()
      .withSonarQubeConnection("connectionId", server)
      .withBoundConfigScope("scopeA-main", "connectionId", "projectA")
      .withBoundConfigScope("scopeA-dev", "connectionId", "projectA")
      .withBoundConfigScope("scopeB-main", "connectionId", "projectB")
      .withEnabledLanguageInStandaloneMode(Language.JAVA)
      .withBackendCapability(FULL_SYNCHRONIZATION, SECURITY_HOTSPOTS)
      .start(client);

    await().untilAsserted(() -> assertThat(client.getSynchronizedConfigScopeIds()).containsExactlyInAnyOrder("scopeA-main", "scopeA-dev", "scopeB-main"));
    assertIssueAndTaintStored(backend, "projectA", "main", "issueA-main", "taintA-main");
    assertIssueAndTaintStored(backend, "projectA", "dev", "issueA-dev", "taintA-dev");
    assertIssueAndTaintStored(backend, "projectB", "main", "issueB-main", "taintB-main");
    server.getMockServer().verify(3, getRequestedFor(urlPathEqualTo("/api/hotspots/pull")));
  }

  @SonarLintTest
  void it_should_keep_the_stored_hotspots_when_the_hotspot_api_is_not_found(SonarLintTestHarness harness) {
    var server = harness.newFakeSonarQubeServer("2025.1")
      .withProject("projectKey", project -> project.withBranch("main"))
      .start();
    server.getMockServer().stubFor(get(urlPathMatching("/api/hotspots/.*")).willReturn(aResponse().withStatus(404)));
    var client = harness.newFakeClient().withMatchedBranch("configScopeId", "main").build();

    var backend = harness.newBackend()
      .withSonarQubeConnection("connectionId", server, storage -> storage.withProject("projectKey",
        project -> project.withMainBranch("main", branch -> branch.withHotspot(aServerHotspot("hotspotKey").withFilePath("file/path")))))
      .withBoundConfigScope("configScopeId", "connectionId", "projectKey")
      .withBackendCapability(FULL_SYNCHRONIZATION, SECURITY_HOTSPOTS)
      .start(client);

    client.waitForSynchronization();

    server.getMockServer().verify(getRequestedFor(urlPathEqualTo("/api/hotspots/pull")));
    var findings = backend.getIssueStorageService().connection("connectionId").project("projectKey").findings();
    assertThat(findings.loadHotspots("main", Path.of("file/path"))).extracting("key").containsExactly("hotspotKey");
  }

  private static ServerProjectBranchBuilder withIssueAndTaint(ServerProjectBranchBuilder branch, String issueKey, String taintKey) {
    return branch
      .withIssue(issueKey, "java:S2094", "msg", "author", "file/path", "OPEN", Instant.now(), new TextRange(1, 0, 3, 4))
      .withTaintIssue(taintKey, "rule:key", "message", "author", "file/path", "OPEN", Instant.now(), new TextRange(1, 2, 3, 4), RuleType.VULNERABILITY);
  }

  private static void assertIssueAndTaintStored(SonarLintTestRpcServer backend, String projectKey, String branchName, String issueKey, String taintKey) {
    var findings = backend.getIssueStorageService().connection("connectionId").project(projectKey).findings();
    await().untilAsserted(() -> {
      assertThat(findings.load(branchName, Path.of("file/path"))).extracting("key").isEqualTo(List.of(issueKey));
      assertThat(findings.loadTaint(branchName)).extracting("key").isEqualTo(List.of(taintKey));
    });
  }
}

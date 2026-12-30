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
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.io.TempDir;
import org.sonarsource.sonarlint.core.commons.RuleType;
import org.sonarsource.sonarlint.core.commons.api.TextRange;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.config.binding.BindingConfigurationDto;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.config.binding.DidUpdateBindingParams;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.config.scope.ConfigurationScopeDto;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.config.scope.DidAddConfigurationScopesParams;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.connection.config.DidChangeCredentialsParams;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.connection.config.DidUpdateConnectionsParams;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.connection.config.SonarCloudConnectionConfigurationDto;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.connection.config.SonarQubeConnectionConfigurationDto;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.rules.EffectiveRuleDetailsDto;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.rules.GetEffectiveRuleDetailsParams;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.tracking.ListAllParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.message.MessageType;
import org.sonarsource.sonarlint.core.rpc.protocol.common.SonarCloudRegion;
import org.sonarsource.sonarlint.core.test.utils.SonarLintBackendFixture.FakeSonarLintRpcClient;
import org.sonarsource.sonarlint.core.test.utils.SonarLintTestRpcServer;
import org.sonarsource.sonarlint.core.test.utils.junit5.SonarLintTest;
import org.sonarsource.sonarlint.core.test.utils.junit5.SonarLintTestHarness;
import utils.TestPlugin;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.BackendCapability.FULL_SYNCHRONIZATION;
import static org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.BackendCapability.PROJECT_SYNCHRONIZATION;
import static org.sonarsource.sonarlint.core.rpc.protocol.common.Language.JAVA;
import static org.sonarsource.sonarlint.core.test.utils.SonarLintBackendFixture.newBackend;
import static org.sonarsource.sonarlint.core.test.utils.SonarLintBackendFixture.newFakeClient;
import static org.sonarsource.sonarlint.core.test.utils.server.ServerFixture.newSonarQubeServer;
import static utils.TrackedAnalysisWorkspace.clientFileDtos;

class ConnectionSyncIntegrationTests {
  public static final String CONNECTION_ID = "connectionId";
  public static final String SCOPE_ID = "scopeId";
  private static final String QUALITY_PROFILES_PATH = "/api/qualityprofiles/search.protobuf";

  @SonarLintTest
  void it_should_cache_extracted_rule_metadata_per_connection(SonarLintTestHarness harness) {
    var client = harness.newFakeClient()
      .withToken(CONNECTION_ID, "token")
      .build();

    var server = harness.newFakeSonarQubeServer().withPlugin(TestPlugin.JAVA).start();
    var backend = harness.newBackend()
      .withSonarQubeConnection(CONNECTION_ID, server, storage -> storage.withPlugin(TestPlugin.JAVA))
      .withBoundConfigScope(SCOPE_ID, CONNECTION_ID, "projectKey")
      .withEnabledLanguageInStandaloneMode(JAVA)
      .start(client);
    await().untilAsserted(() -> assertThat(client.getLogMessages()).contains("Binding suggestion computation queued for config scopes 'scopeId'..."));

    assertThat(client.getLogMessages()).doesNotContain("Extracting rules metadata for connection 'connectionId'");

    // Trigger lazy initialization of the rules metadata
    getEffectiveRuleDetails(backend, SCOPE_ID, "java:S106");
    await().untilAsserted(() -> assertThat(client.getLogMessages()).contains("Extracting rules metadata for connection 'connectionId'"));

    // Second call should not trigger init as results are already cached
    client.clearLogs();

    getEffectiveRuleDetails(backend, SCOPE_ID, "java:S106");
  }

  @SonarLintTest
  void it_should_evict_cache_when_connection_is_removed(SonarLintTestHarness harness) {
    var client = harness.newFakeClient()
      .withToken(CONNECTION_ID, "token")
      .build();

    var server = harness.newFakeSonarQubeServer().withPlugin(TestPlugin.JAVA).start();
    var backend = harness.newBackend()
      .withSonarQubeConnection(CONNECTION_ID, server, storage -> storage.withPlugin(TestPlugin.JAVA))
      .withBoundConfigScope(SCOPE_ID, CONNECTION_ID, "projectKey")
      .withEnabledLanguageInStandaloneMode(JAVA)
      .start(client);
    await().untilAsserted(() -> assertThat(client.getLogMessages()).contains("Binding suggestion computation queued for config scopes 'scopeId'..."));
    getEffectiveRuleDetails(backend, SCOPE_ID, "java:S106");

    backend.getConnectionService().didUpdateConnections(new DidUpdateConnectionsParams(List.of(), List.of()));

    await().untilAsserted(() -> assertThat(client.getLogMessages()).contains("Evict cached rules definitions for connection 'connectionId'"));
  }

  @SonarLintTest
  void it_should_sync_when_credentials_are_updated(SonarLintTestHarness harness, @TempDir Path baseDir) {
    var idePath = Path.of("src/Foo.java");
    var serverPath = "module/src/Foo.java";
    var client = harness.newFakeClient()
      .withToken(CONNECTION_ID, "revoked")
      .withInitialFs(SCOPE_ID, baseDir, clientFileDtos(SCOPE_ID, baseDir, baseDir.resolve(idePath)))
      .build();

    var introductionDate = Instant.now().truncatedTo(ChronoUnit.MILLIS);
    var server = harness.newFakeSonarQubeServer()
      .withProject("projectKey",
        project -> project.withFile(serverPath).withBranch("main",
          branch -> branch.withTaintIssue("issueKey", "rule:key", "message", "author", serverPath, "OPEN", introductionDate, new TextRange(1, 2, 3, 4),
            RuleType.VULNERABILITY)))
      .start();
    server.getMockServer().stubFor(get(anyUrl()).withHeader("Authorization", equalTo("Bearer revoked")).willReturn(aResponse().withStatus(401)));

    var backend = harness.newBackend()
      .withSonarQubeConnection(CONNECTION_ID, server, storage -> storage.withProject("projectKey", project -> project.withMainBranch("main")))
      .withBoundConfigScope(SCOPE_ID, CONNECTION_ID, "projectKey")
      .withEnabledLanguageInStandaloneMode(JAVA)
      .withBackendCapability(PROJECT_SYNCHRONIZATION, FULL_SYNCHRONIZATION)
      .start(client);
    await().untilAsserted(() -> assertThat(client.getConnectionIdsWithInvalidToken(CONNECTION_ID)).isPositive());
    assertThat(backend.getTaintVulnerabilityTrackingService().listAll(new ListAllParams(SCOPE_ID)).join().getTaintVulnerabilities()).isEmpty();

    client.setToken(CONNECTION_ID, "valid");
    backend.getConnectionService().didChangeCredentials(new DidChangeCredentialsParams(CONNECTION_ID));

    await().untilAsserted(() -> assertThat(client.getTaintVulnerabilityChanges()).singleElement().satisfies(change -> {
      assertThat(change.getConfigurationScopeId()).isEqualTo(SCOPE_ID);
      assertThat(change.getAddedTaintVulnerabilities()).singleElement().satisfies(taint -> {
        assertThat(taint.getSonarServerKey()).isEqualTo("issueKey");
        assertThat(taint.getIdeFilePath()).isEqualTo(idePath);
      });
    }));
  }

  @SonarLintTest
  void it_should_report_denied_cloud_access_once_and_sync_after_credentials_change(SonarLintTestHarness harness) {
    var client = harness.newFakeClient().withToken(CONNECTION_ID, "initialToken").build();
    var backend = startCloudSyncWithQualityProfileError(harness, client, 403);
    await().untilAsserted(() -> verify(client).showMessage(MessageType.ERROR,
      "SonarQube Cloud denied access while synchronizing one or more projects in organization 'myOrg'. " +
        "Check your connected mode settings or request access from your organization administrator."));
    verify(client, never()).didSynchronizeConfigurationScopes(any());

    client.setToken(CONNECTION_ID, "memberToken");
    backend.getConnectionService().didChangeCredentials(new DidChangeCredentialsParams(CONNECTION_ID));

    client.waitForSynchronization();
    verify(client).showMessage(any(), any());
    verify(client, never()).invalidToken(any());
  }

  @SonarLintTest
  void it_should_notify_once_per_connection_across_projects_until_credentials_change(SonarLintTestHarness harness) {
    var client = harness.newFakeClient().withToken(CONNECTION_ID, "initialToken").build();
    var backend = startCloudSyncWithQualityProfileError(harness, client, 403);
    await().untilAsserted(() -> verify(client).showMessage(any(), any()));

    var secondScope = new ConfigurationScopeDto("secondScope", null, true, "Second", new BindingConfigurationDto(CONNECTION_ID, "secondProject", true));
    backend.getConfigurationService().didAddConfigurationScopes(new DidAddConfigurationScopesParams(List.of(secondScope)));

    await().untilAsserted(() -> assertThat(client.getLogMessages()).filteredOn("Error during synchronization"::equals).hasSize(2));
    verify(client).showMessage(any(), any());

    backend.getConnectionService().didChangeCredentials(new DidChangeCredentialsParams(CONNECTION_ID));

    await().untilAsserted(() -> verify(client, times(2)).showMessage(any(), any()));
  }

  @SonarLintTest
  void it_should_notify_again_when_the_connection_switches_organizations(SonarLintTestHarness harness) {
    var client = harness.newFakeClient().withToken(CONNECTION_ID, "initialToken").build();
    var backend = startCloudSyncWithQualityProfileError(harness, client, 403);
    await().untilAsserted(() -> verify(client).showMessage(eq(MessageType.ERROR), contains("'myOrg'")));

    var updatedConnection = new SonarCloudConnectionConfigurationDto(CONNECTION_ID, "otherOrg", SonarCloudRegion.EU, true);
    backend.getConnectionService().didUpdateConnections(new DidUpdateConnectionsParams(List.of(), List.of(updatedConnection)));
    backend.getConfigurationService().didUpdateBinding(new DidUpdateBindingParams(SCOPE_ID, new BindingConfigurationDto(CONNECTION_ID, "otherProject", true)));

    await().untilAsserted(() -> verify(client).showMessage(eq(MessageType.ERROR), contains("'otherOrg'")));
  }

  @SonarLintTest
  void it_should_only_report_an_invalid_token_when_cloud_quality_profiles_return_401(SonarLintTestHarness harness) {
    var client = harness.newFakeClient().withToken(CONNECTION_ID, "initialToken").build();

    startCloudSyncWithQualityProfileError(harness, client, 401);

    await().untilAsserted(() -> verify(client).invalidToken(CONNECTION_ID));
    verify(client, never()).showMessage(any(), any());
  }

  @SonarLintTest
  void it_should_not_report_a_cloud_permission_error_for_sonarqube_server(SonarLintTestHarness harness) {
    var server = harness.newFakeSonarQubeServer().withProject("projectKey").start();
    server.getMockServer().stubFor(get(urlPathEqualTo(QUALITY_PROFILES_PATH)).willReturn(aResponse().withStatus(403)));
    var client = harness.newFakeClient().build();

    harness.newBackend()
      .withSonarQubeConnection(CONNECTION_ID, server)
      .withBoundConfigScope(SCOPE_ID, CONNECTION_ID, "projectKey")
      .withBackendCapability(FULL_SYNCHRONIZATION)
      .start(client);

    await().untilAsserted(() -> assertThat(client.getLogMessages()).contains("Error during synchronization"));
    server.getMockServer().verify(getRequestedFor(urlPathEqualTo(QUALITY_PROFILES_PATH)));
    verify(client, never()).showMessage(any(), any());
  }

  private static SonarLintTestRpcServer startCloudSyncWithQualityProfileError(SonarLintTestHarness harness, FakeSonarLintRpcClient client, int status) {
    var server = harness.newFakeSonarCloudServer()
      .withOrganization("myOrg", org -> org.withProject("projectKey", project -> project.withBranch("main")).withProject("secondProject"))
      .withOrganization("otherOrg", org -> org.withProject("otherProject"))
      .start();
    server.getMockServer().stubFor(get(urlPathEqualTo(QUALITY_PROFILES_PATH))
      .withHeader("Authorization", equalTo("Bearer initialToken"))
      .willReturn(aResponse().withStatus(status)));
    return harness.newBackend()
      .withSonarQubeCloudEuRegionUri(server.baseUrl())
      .withSonarQubeCloudEuRegionApiUri(server.baseUrl())
      .withSonarCloudConnection(CONNECTION_ID, "myOrg")
      .withBoundConfigScope(SCOPE_ID, CONNECTION_ID, "projectKey")
      .withBackendCapability(FULL_SYNCHRONIZATION)
      .start(client);
  }

  @SonarLintTest
  void it_should_notify_client_on_invalid_token_exactly_once() {
    var status = 401;
    var client = newFakeClient()
      .withToken(CONNECTION_ID, "token")
      .build();

    var server = newSonarQubeServer()
      .withProject("projectKey", project -> project.withBranch("main"))
      .withResponseCodes(responseCodes -> responseCodes.withStatusCode(status))
      .start();

    newBackend()
      .withSonarQubeConnection(CONNECTION_ID, server, storage -> storage.withPlugin(TestPlugin.JAVA).withProject("projectKey"))
      .withBoundConfigScope(SCOPE_ID, CONNECTION_ID, "projectKey")
      .withEnabledLanguageInStandaloneMode(JAVA)
      .withBackendCapability(PROJECT_SYNCHRONIZATION, FULL_SYNCHRONIZATION)
      .start(client);

    await().untilAsserted(() -> assertThat(client.getLogMessages()).contains("Error during synchronization"));
    await().during(5, TimeUnit.SECONDS).untilAsserted(() -> assertThat(client.getConnectionIdsWithInvalidToken(CONNECTION_ID)).isEqualTo(1));
  }

  @SonarLintTest
  void it_should_renotify_client_on_invalid_token_after_connection_is_recreated() {
    var status = 401;
    var client = newFakeClient()
      .withToken(CONNECTION_ID, "token")
      .build();

    var server = newSonarQubeServer()
      .withProject("projectKey", project -> project.withBranch("main"))
      .withResponseCodes(responseCodes -> responseCodes.withStatusCode(status))
      .start();

    var backend = newBackend()
      .withSonarQubeConnection(CONNECTION_ID, server, storage -> storage.withPlugin(TestPlugin.JAVA).withProject("projectKey"))
      .withBoundConfigScope(SCOPE_ID, CONNECTION_ID, "projectKey")
      .withEnabledLanguageInStandaloneMode(JAVA)
      .withBackendCapability(PROJECT_SYNCHRONIZATION, FULL_SYNCHRONIZATION)
      .start(client);
    await().untilAsserted(() -> assertThat(client.getConnectionIdsWithInvalidToken(CONNECTION_ID)).isEqualTo(1));
    backend.getConnectionService().didUpdateConnections(new DidUpdateConnectionsParams(List.of(), List.of()));
    backend.getConnectionService()
      .didUpdateConnections(new DidUpdateConnectionsParams(List.of(new SonarQubeConnectionConfigurationDto(CONNECTION_ID, server.baseUrl(), true)), List.of()));
    backend.getConfigurationService().didUpdateBinding(new DidUpdateBindingParams(SCOPE_ID, new BindingConfigurationDto(CONNECTION_ID, "projectKey", true)));

    await().untilAsserted(() -> assertThat(client.getConnectionIdsWithInvalidToken(CONNECTION_ID)).isGreaterThan(1));
  }

  @SonarLintTest
  void it_should_renotify_client_on_invalid_token_after_connection_credentials_are_changed() {
    var status = 401;
    var client = newFakeClient()
      .withToken(CONNECTION_ID, "token")
      .build();

    var server = newSonarQubeServer()
      .withProject("projectKey", project -> project.withBranch("main"))
      .withResponseCodes(responseCodes -> responseCodes.withStatusCode(status))
      .start();

    var backend = newBackend()
      .withSonarQubeConnection(CONNECTION_ID, server, storage -> storage.withPlugin(TestPlugin.JAVA).withProject("projectKey"))
      .withBoundConfigScope(SCOPE_ID, CONNECTION_ID, "projectKey")
      .withEnabledLanguageInStandaloneMode(JAVA)
      .withBackendCapability(PROJECT_SYNCHRONIZATION, FULL_SYNCHRONIZATION)
      .start(client);
    await().untilAsserted(() -> assertThat(client.getConnectionIdsWithInvalidToken(CONNECTION_ID)).isEqualTo(1));
    backend.getConnectionService().didChangeCredentials(new DidChangeCredentialsParams(CONNECTION_ID));

    await().untilAsserted(() -> assertThat(client.getConnectionIdsWithInvalidToken(CONNECTION_ID)).isEqualTo(2));
  }

  private EffectiveRuleDetailsDto getEffectiveRuleDetails(SonarLintTestRpcServer backend, String configScopeId, String ruleKey) {
    try {
      return backend.getRulesService().getEffectiveRuleDetails(new GetEffectiveRuleDetailsParams(configScopeId, ruleKey, null)).get().details();
    } catch (InterruptedException | ExecutionException e) {
      throw new RuntimeException(e);
    }
  }

}

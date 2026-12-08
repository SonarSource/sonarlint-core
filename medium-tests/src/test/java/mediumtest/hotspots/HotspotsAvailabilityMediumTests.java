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
package mediumtest.hotspots;

import com.github.tomakehurst.wiremock.WireMockServer;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.sonar.api.server.rule.RulesDefinition;
import org.sonarsource.sonarlint.core.commons.log.SonarLintLogTester;
import org.sonarsource.sonarlint.core.event.HotspotsAvailabilityChangedEvent;
import org.sonarsource.sonarlint.core.plugin.PluginLifecycleService;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.config.binding.BindingConfigurationDto;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.config.binding.DidUpdateBindingParams;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.config.scope.ConfigurationScopeDto;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.config.scope.DidAddConfigurationScopesParams;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.connection.config.DidChangeCredentialsParams;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.connection.config.DidUpdateConnectionsParams;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.connection.config.SonarQubeConnectionConfigurationDto;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.plugin.GetPluginStatusesParams;
import org.sonarsource.sonarlint.core.rpc.protocol.common.ClientFileDto;
import org.sonarsource.sonarlint.core.rpc.protocol.common.Language;
import org.sonarsource.sonarlint.core.sync.FindingsSynchronizationService;
import org.sonarsource.sonarlint.core.test.utils.junit5.SonarLintTest;
import org.sonarsource.sonarlint.core.test.utils.junit5.SonarLintTestHarness;
import org.sonarsource.sonarlint.core.test.utils.plugins.SonarPluginBuilder;
import org.springframework.context.ApplicationListener;
import org.springframework.context.PayloadApplicationEvent;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.BackendCapability.FULL_SYNCHRONIZATION;
import static org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.BackendCapability.SECURITY_HOTSPOTS;

class HotspotsAvailabilityMediumTests {

  @RegisterExtension
  private static final SonarLintLogTester logTester = new SonarLintLogTester();

  private static final String CONNECTION_ID = "connectionId";
  private static final String PROJECT_KEY = "projectKey";
  private static final String SCOPE_ID = "configScopeId";

  private static Path generatePlugin(Path tempDir, String subfolder, String pluginKey, Class<? extends RulesDefinition> rulesDefinition) throws IOException {
    var pluginDir = tempDir.resolve(subfolder);
    Files.createDirectories(pluginDir);
    return SonarPluginBuilder.newSonarPlugin(pluginKey)
      .withRulesDefinition(rulesDefinition)
      .generate(pluginDir);
  }

  @SonarLintTest
  void should_notify_true_when_connected_analyzer_has_security_hotspot_rules(SonarLintTestHarness harness, @TempDir Path tempDir) throws IOException {
    var hotspotJar = generatePlugin(tempDir, "hotspot-java", "java", HotspotRulesDefinition.class);
    var server = harness.newFakeSonarQubeServer("2025.1")
      .withProject(PROJECT_KEY, project -> project.withBranch("main"))
      .withPlugin("java", plugin -> plugin.withJarPath(hotspotJar).withHash("hash-hotspot-v1"))
      .start();
    var client = harness.newFakeClient().withMatchedBranch(SCOPE_ID, "main").build();

    var backend = harness.newBackend()
      .withSonarQubeConnection(CONNECTION_ID, server)
      .withBoundConfigScope(SCOPE_ID, CONNECTION_ID, PROJECT_KEY)
      .withExtraEnabledLanguagesInConnectedMode(Language.JAVA)
      .withBackendCapability(FULL_SYNCHRONIZATION, SECURITY_HOTSPOTS)
      .start(client);

    client.waitForSynchronization();

    await().atMost(10, TimeUnit.SECONDS)
      .untilAsserted(() -> assertThat(client.getHotspotsAvailabilityHistoryForScope(SCOPE_ID)).containsExactly(true));

    // Also verify internal Spring events are published on both false and true transitions
    var capturedEvents = new CopyOnWriteArrayList<HotspotsAvailabilityChangedEvent>();
    ApplicationListener<PayloadApplicationEvent<?>> listener = event -> {
      if (event.getPayload() instanceof HotspotsAvailabilityChangedEvent changedEvent) {
        capturedEvents.add(changedEvent);
      }
    };
    backend.getApplicationContext().addApplicationListener(listener);

    backend.getConfigurationService().didUpdateBinding(new DidUpdateBindingParams(SCOPE_ID, new BindingConfigurationDto(null, null, false)));
    await().atMost(10, TimeUnit.SECONDS)
      .untilAsserted(() -> assertThat(capturedEvents).containsExactly(new HotspotsAvailabilityChangedEvent(SCOPE_ID, false)));

    backend.getConfigurationService().didUpdateBinding(new DidUpdateBindingParams(SCOPE_ID, new BindingConfigurationDto(CONNECTION_ID, PROJECT_KEY, false)));
    await().atMost(10, TimeUnit.SECONDS)
      .untilAsserted(() -> assertThat(capturedEvents).containsExactly(
        new HotspotsAvailabilityChangedEvent(SCOPE_ID, false),
        new HotspotsAvailabilityChangedEvent(SCOPE_ID, true)));
  }

  @SonarLintTest
  void should_notify_true_when_hotspot_rules_come_from_plugin_disabled_for_analysis(SonarLintTestHarness harness, @TempDir Path tempDir) throws IOException {
    var csharpJar = generatePlugin(tempDir, "hotspot-csharp", "csharp", CSharpHotspotRulesDefinition.class);
    var server = harness.newFakeSonarQubeServer("2025.1")
      .withProject(PROJECT_KEY, project -> project.withBranch("main"))
      .withPlugin("csharp", plugin -> plugin.withJarPath(csharpJar).withHash("hash-csharp-v1"))
      .start();
    var client = harness.newFakeClient().withMatchedBranch(SCOPE_ID, "main").build();

    harness.newBackend()
      .withSonarQubeConnection(CONNECTION_ID, server)
      .withBoundConfigScope(SCOPE_ID, CONNECTION_ID, PROJECT_KEY)
      .withExtraEnabledLanguagesInConnectedMode(Language.CS)
      .withDisabledPluginsForAnalysis("csharp")
      .withBackendCapability(FULL_SYNCHRONIZATION, SECURITY_HOTSPOTS)
      .start(client);

    client.waitForSynchronization();

    await().atMost(10, TimeUnit.SECONDS)
      .untilAsserted(() -> assertThat(client.getHotspotsAvailabilityHistoryForScope(SCOPE_ID)).containsExactly(true));
  }

  @SonarLintTest
  void should_notify_false_when_connected_analyzer_has_no_security_hotspot_rules(SonarLintTestHarness harness, @TempDir Path tempDir) throws IOException {
    var migratedJar = generatePlugin(tempDir, "migrated-java", "java", MigratedRulesDefinition.class);
    var server = harness.newFakeSonarQubeServer("2025.1")
      .withProject(PROJECT_KEY, project -> project.withBranch("main"))
      .withPlugin("java", plugin -> plugin.withJarPath(migratedJar).withHash("hash-migrated-v1"))
      .start();
    var client = harness.newFakeClient().withMatchedBranch(SCOPE_ID, "main").build();

    harness.newBackend()
      .withSonarQubeConnection(CONNECTION_ID, server)
      .withBoundConfigScope(SCOPE_ID, CONNECTION_ID, PROJECT_KEY)
      .withExtraEnabledLanguagesInConnectedMode(Language.JAVA)
      .withBackendCapability(FULL_SYNCHRONIZATION, SECURITY_HOTSPOTS)
      .start(client);

    client.waitForSynchronization();

    await().atMost(10, TimeUnit.SECONDS)
      .untilAsserted(() -> assertThat(client.getHotspotsAvailabilityHistoryForScope(SCOPE_ID)).containsExactly(false));
  }

  @SonarLintTest
  void should_notify_false_in_standalone_mode_and_on_unbinding(SonarLintTestHarness harness, @TempDir Path tempDir) throws IOException {
    var hotspotJar = generatePlugin(tempDir, "standalone-java", "java", HotspotRulesDefinition.class);
    var server = harness.newFakeSonarQubeServer("2025.1")
      .withProject(PROJECT_KEY, project -> project.withBranch("main"))
      .withPlugin("java", plugin -> plugin.withJarPath(hotspotJar).withHash("hash-hotspot-v1"))
      .start();
    var client = harness.newFakeClient().withMatchedBranch("boundScope", "main").build();

    var backend = harness.newBackend()
      .withSonarQubeConnection(CONNECTION_ID, server)
      .withStandaloneEmbeddedPlugin(hotspotJar)
      .withEnabledLanguageInStandaloneMode(Language.JAVA)
      .withUnboundConfigScope("standalone1")
      .withBoundConfigScope("boundScope", CONNECTION_ID, PROJECT_KEY)
      .withBackendCapability(FULL_SYNCHRONIZATION, SECURITY_HOTSPOTS)
      .start(client);

    await().atMost(10, TimeUnit.SECONDS).untilAsserted(() -> {
      assertThat(client.getHotspotsAvailabilityHistoryForScope("standalone1")).containsExactly(false);
      assertThat(client.getHotspotsAvailabilityHistoryForScope("boundScope")).containsExactly(true);
    });

    // Adding a second standalone scope emits false
    backend.getConfigurationService().didAddConfigurationScopes(
      new DidAddConfigurationScopesParams(List.of(new ConfigurationScopeDto("standalone2", null, true, "standalone2", null))));
    await().atMost(10, TimeUnit.SECONDS)
      .untilAsserted(() -> assertThat(client.getHotspotsAvailabilityHistoryForScope("standalone2")).containsExactly(false));

    // Unbinding boundScope transitions true -> false
    backend.getConfigurationService().didUpdateBinding(new DidUpdateBindingParams("boundScope", new BindingConfigurationDto(null, null, false)));
    await().atMost(10, TimeUnit.SECONDS)
      .untilAsserted(() -> assertThat(client.getHotspotsAvailabilityHistoryForScope("boundScope")).containsExactly(true, false));
  }

  @SonarLintTest
  void should_flip_availability_on_plugin_reload(SonarLintTestHarness harness, @TempDir Path tempDir) throws IOException {
    var hotspotJar = generatePlugin(tempDir, "reload-hotspot", "java", HotspotRulesDefinition.class);
    var migratedJar = generatePlugin(tempDir, "reload-migrated", "java", MigratedRulesDefinition.class);
    var server = harness.newFakeSonarQubeServer("2025.1")
      .withProject(PROJECT_KEY, project -> project.withBranch("main"))
      .withPlugin("java", plugin -> plugin.withJarPath(hotspotJar).withHash("hash-v1"))
      .start();
    var client = harness.newFakeClient().withMatchedBranch(SCOPE_ID, "main").build();

    var backend = harness.newBackend()
      .withSonarQubeConnection(CONNECTION_ID, server)
      .withBoundConfigScope(SCOPE_ID, CONNECTION_ID, PROJECT_KEY)
      .withExtraEnabledLanguagesInConnectedMode(Language.JAVA)
      .withBackendCapability(FULL_SYNCHRONIZATION, SECURITY_HOTSPOTS)
      .start(client);

    client.waitForSynchronization();
    await().atMost(10, TimeUnit.SECONDS)
      .untilAsserted(() -> assertThat(client.getHotspotsAvailabilityHistoryForScope(SCOPE_ID)).containsExactly(true));

    // Swap server plugin to migrated analyzer (zero hotspot rules)
    stubServerPlugin(server.getMockServer(), "java", "hash-v2", migratedJar);
    // Invalidate ServerPluginsCache by flipping disableNotifications on the connection, then fence RPC sequential executor
    backend.getConnectionService().didUpdateConnections(new DidUpdateConnectionsParams(
      List.of(new SonarQubeConnectionConfigurationDto(CONNECTION_ID, server.baseUrl(), false)), List.of()));
    backend.getPluginService().getPluginStatuses(new GetPluginStatusesParams(SCOPE_ID)).join();
    backend.getApplicationContext().getBean(PluginLifecycleService.class).reloadPluginsAndEvictCaches(CONNECTION_ID);

    await().atMost(15, TimeUnit.SECONDS)
      .untilAsserted(() -> assertThat(client.getHotspotsAvailabilityHistoryForScope(SCOPE_ID)).containsExactly(true, false));

    // Swap back to analyzer with hotspot rules
    stubServerPlugin(server.getMockServer(), "java", "hash-v3", hotspotJar);
    backend.getConnectionService().didUpdateConnections(new DidUpdateConnectionsParams(
      List.of(new SonarQubeConnectionConfigurationDto(CONNECTION_ID, server.baseUrl(), true)), List.of()));
    backend.getPluginService().getPluginStatuses(new GetPluginStatusesParams(SCOPE_ID)).join();
    backend.getApplicationContext().getBean(PluginLifecycleService.class).reloadPluginsAndEvictCaches(CONNECTION_ID);

    await().atMost(15, TimeUnit.SECONDS)
      .untilAsserted(() -> assertThat(client.getHotspotsAvailabilityHistoryForScope(SCOPE_ID)).containsExactly(true, false, true));
  }

  @ParameterizedTest
  @ValueSource(ints = {404, 410})
  @ExtendWith(SonarLintTestHarness.class)
  void should_notify_false_without_flicker_when_sonarqube_server_hotspot_api_is_gone(int status, SonarLintTestHarness harness, @TempDir Path tempDir) throws IOException {
    var hotspotJar = generatePlugin(tempDir, "gone-java-" + status, "java", HotspotRulesDefinition.class);
    var server = harness.newFakeSonarQubeServer("2025.1")
      .withProject(PROJECT_KEY, project -> project.withBranch("main"))
      .withPlugin("java", plugin -> plugin.withJarPath(hotspotJar).withHash("hash-hotspot-v1"))
      .start();
    server.getMockServer().stubFor(get(urlPathMatching("/api/hotspots/.*")).willReturn(aResponse().withStatus(status)));
    var client = harness.newFakeClient().withMatchedBranch(SCOPE_ID, "main").build();

    harness.newBackend()
      .withSonarQubeConnection(CONNECTION_ID, server)
      .withBoundConfigScope(SCOPE_ID, CONNECTION_ID, PROJECT_KEY)
      .withExtraEnabledLanguagesInConnectedMode(Language.JAVA)
      .withBackendCapability(FULL_SYNCHRONIZATION, SECURITY_HOTSPOTS)
      .start(client);

    client.waitForSynchronization();

    await().atMost(10, TimeUnit.SECONDS)
      .untilAsserted(() -> assertThat(client.getHotspotsAvailabilityHistoryForScope(SCOPE_ID)).containsExactly(false));
    server.getMockServer().verify(1, getRequestedFor(urlPathEqualTo("/api/hotspots/pull")));
  }

  @SonarLintTest
  void should_transition_to_false_on_sonarqube_cloud_when_findings_refresh_gets_404(SonarLintTestHarness harness, @TempDir Path tempDir) throws IOException {
    var hotspotJar = generatePlugin(tempDir, "sqc-java", "java", HotspotRulesDefinition.class);
    var filePath = tempDir.resolve("Foo.java");
    Files.writeString(filePath, "class Foo {}");
    var orgKey = "my-org";
    var server = harness.newFakeSonarCloudServer()
      .withOrganization(orgKey, org -> org.withProject(PROJECT_KEY, project -> project.withBranch("main").withFile("Foo.java")))
      .withPlugin("java", plugin -> plugin.withJarPath(hotspotJar).withHash("hash-sqc-v1"))
      .start();
    server.getMockServer().stubFor(get(urlPathMatching("/api/hotspots/.*")).willReturn(aResponse().withStatus(404)));
    var client = harness.newFakeClient()
      .withMatchedBranch(SCOPE_ID, "main")
      .withInitialFs(SCOPE_ID, List.of(new ClientFileDto(filePath.toUri(), Path.of("Foo.java"), SCOPE_ID, false, null, filePath, null, null, true)))
      .build();

    var backend = harness.newBackend()
      .withSonarQubeCloudEuRegionUri(server.baseUrl())
      .withSonarQubeCloudEuRegionApiUri(server.baseUrl())
      .withSonarQubeCloudEuRegionCdnUri(server.baseUrl())
      .withSonarCloudConnection(CONNECTION_ID, orgKey)
      .withBoundConfigScope(SCOPE_ID, CONNECTION_ID, PROJECT_KEY)
      .withExtraEnabledLanguagesInConnectedMode(Language.JAVA)
      .withBackendCapability(FULL_SYNCHRONIZATION, SECURITY_HOTSPOTS)
      .start(client);

    await().atMost(10, TimeUnit.SECONDS)
      .untilAsserted(() -> assertThat(client.getHotspotsAvailabilityHistoryForScope(SCOPE_ID)).containsExactly(true));

    // Trigger server findings refresh (SQC calls /api/hotspots/search.protobuf -> 404)
    backend.getApplicationContext().getBean(FindingsSynchronizationService.class)
      .refreshServerFindings(SCOPE_ID, Set.of(Path.of("Foo.java")));

    await().atMost(10, TimeUnit.SECONDS)
      .untilAsserted(() -> assertThat(client.getHotspotsAvailabilityHistoryForScope(SCOPE_ID)).containsExactly(true, false));
  }

  @SonarLintTest
  void should_fan_out_to_multi_level_inherited_scopes_and_isolate_connections(SonarLintTestHarness harness, @TempDir Path tempDir) throws IOException {
    var hotspotJar = generatePlugin(tempDir, "fanout-hotspot", "java", HotspotRulesDefinition.class);
    var migratedJar = generatePlugin(tempDir, "fanout-migrated", "java", MigratedRulesDefinition.class);
    var server1 = harness.newFakeSonarQubeServer("2025.1")
      .withProject(PROJECT_KEY, project -> project.withBranch("main"))
      .withPlugin("java", plugin -> plugin.withJarPath(hotspotJar).withHash("hash-conn1"))
      .start();
    var server2 = harness.newFakeSonarQubeServer("2025.1")
      .withProject("otherProject", project -> project.withBranch("main"))
      .withPlugin("java", plugin -> plugin.withJarPath(migratedJar).withHash("hash-conn2"))
      .start();
    var client = harness.newFakeClient()
      .withMatchedBranch("parent", "main")
      .withMatchedBranch("child", "main")
      .withMatchedBranch("grandchild", "main")
      .withMatchedBranch("other", "main")
      .build();

    var backend = harness.newBackend()
      .withSonarQubeConnection("conn1", server1)
      .withSonarQubeConnection("conn2", server2)
      .withBoundConfigScope("parent", "conn1", PROJECT_KEY)
      .withUnboundConfigScope("child", "child", "parent")
      .withUnboundConfigScope("grandchild", "grandchild", "child")
      .withBoundConfigScope("other", "conn2", "otherProject")
      .withExtraEnabledLanguagesInConnectedMode(Language.JAVA)
      .withBackendCapability(FULL_SYNCHRONIZATION, SECURITY_HOTSPOTS)
      .start(client);

    await().atMost(15, TimeUnit.SECONDS).untilAsserted(() -> {
      assertThat(client.getHotspotsAvailabilityHistoryForScope("parent")).containsExactly(true);
      assertThat(client.getHotspotsAvailabilityHistoryForScope("child")).containsExactly(true);
      assertThat(client.getHotspotsAvailabilityHistoryForScope("grandchild")).containsExactly(true);
      assertThat(client.getHotspotsAvailabilityHistoryForScope("other")).containsExactly(false);
    });

    // Unbind parent -> parent, child, and grandchild all flip to false; other stays untouched
    backend.getConfigurationService().didUpdateBinding(new DidUpdateBindingParams("parent", new BindingConfigurationDto(null, null, false)));

    await().atMost(10, TimeUnit.SECONDS).untilAsserted(() -> {
      assertThat(client.getHotspotsAvailabilityHistoryForScope("parent")).containsExactly(true, false);
      assertThat(client.getHotspotsAvailabilityHistoryForScope("child")).containsExactly(true, false);
      assertThat(client.getHotspotsAvailabilityHistoryForScope("grandchild")).containsExactly(true, false);
      assertThat(client.getHotspotsAvailabilityHistoryForScope("other")).containsExactly(false);
    });
  }

  @SonarLintTest
  void should_keep_availability_true_on_transient_500_from_hotspot_api(SonarLintTestHarness harness, @TempDir Path tempDir) throws IOException {
    var hotspotJar = generatePlugin(tempDir, "transient-500-java", "java", HotspotRulesDefinition.class);
    var server = harness.newFakeSonarQubeServer("2025.1")
      .withProject(PROJECT_KEY, project -> project.withBranch("main"))
      .withPlugin("java", plugin -> plugin.withJarPath(hotspotJar).withHash("hash-hotspot-v1"))
      .start();
    server.getMockServer().stubFor(get(urlPathMatching("/api/hotspots/pull.*")).willReturn(aResponse().withStatus(500)));
    var client = harness.newFakeClient().withMatchedBranch(SCOPE_ID, "main").build();

    harness.newBackend()
      .withSonarQubeConnection(CONNECTION_ID, server)
      .withBoundConfigScope(SCOPE_ID, CONNECTION_ID, PROJECT_KEY)
      .withExtraEnabledLanguagesInConnectedMode(Language.JAVA)
      .withBackendCapability(FULL_SYNCHRONIZATION, SECURITY_HOTSPOTS)
      .start(client);

    await().atMost(15, TimeUnit.SECONDS)
      .untilAsserted(() -> assertThat(client.getHotspotsAvailabilityHistoryForScope(SCOPE_ID)).containsExactly(true));
    server.getMockServer().verify(1, getRequestedFor(urlPathEqualTo("/api/hotspots/pull")));
  }

  @SonarLintTest
  void should_notify_when_plugin_download_finishes_without_analysis_scheduler(SonarLintTestHarness harness, @TempDir Path tempDir) throws IOException {
    var hotspotJar = generatePlugin(tempDir, "no-scheduler-java", "java", HotspotRulesDefinition.class);
    var server = harness.newFakeSonarQubeServer("2025.1")
      .withProject(PROJECT_KEY, project -> project.withBranch("main"))
      .withPlugin("java", plugin -> plugin.withJarPath(hotspotJar).withHash("hash-hotspot-v1"))
      .start();
    var client = harness.newFakeClient().withMatchedBranch(SCOPE_ID, "main").build();

    // Without FULL_SYNCHRONIZATION, no AnalysisScheduler is created when plugins are fetched via getPluginStatuses
    var backend = harness.newBackend()
      .withSonarQubeConnection(CONNECTION_ID, server)
      .withBoundConfigScope(SCOPE_ID, CONNECTION_ID, PROJECT_KEY)
      .withExtraEnabledLanguagesInConnectedMode(Language.JAVA)
      .withBackendCapability(SECURITY_HOTSPOTS)
      .start(client);

    backend.getPluginService().getPluginStatuses(new GetPluginStatusesParams(SCOPE_ID)).join();

    await().atMost(15, TimeUnit.SECONDS)
      .untilAsserted(() -> assertThat(client.getHotspotsAvailabilityHistoryForScope(SCOPE_ID)).containsExactly(true));
  }

  @SonarLintTest
  void should_not_poison_synced_connections_when_credentials_change_with_no_bound_scopes(SonarLintTestHarness harness, @TempDir Path tempDir) throws IOException {
    var hotspotJar = generatePlugin(tempDir, "zero-scope-creds-java", "java", HotspotRulesDefinition.class);
    var server = harness.newFakeSonarQubeServer("2025.1")
      .withProject(PROJECT_KEY, project -> project.withBranch("main"))
      .withPlugin("java", plugin -> plugin.withJarPath(hotspotJar).withHash("hash-hotspot-v1"))
      .start();
    server.getMockServer().stubFor(get(urlPathMatching("/api/hotspots/.*")).willReturn(aResponse().withStatus(404)));
    var client = harness.newFakeClient().withMatchedBranch(SCOPE_ID, "main").build();

    var backend = harness.newBackend()
      .withSonarQubeConnection(CONNECTION_ID, server)
      .withExtraEnabledLanguagesInConnectedMode(Language.JAVA)
      .withBackendCapability(FULL_SYNCHRONIZATION, SECURITY_HOTSPOTS)
      .start(client);

    // Credentials change with zero bound scopes must NOT mark CONNECTION_ID as synced
    backend.getConnectionService().didChangeCredentials(new DidChangeCredentialsParams(CONNECTION_ID));
    backend.getPluginService().getPluginStatuses(new GetPluginStatusesParams(null)).join();

    // Now bind a scope to the 404 server -> must wait for sync and emit [false] with zero true->false flicker
    backend.getConfigurationService().didAddConfigurationScopes(new DidAddConfigurationScopesParams(List.of(
      new ConfigurationScopeDto(SCOPE_ID, null, true, SCOPE_ID, new BindingConfigurationDto(CONNECTION_ID, PROJECT_KEY, false)))));

    client.waitForSynchronization();
    await().atMost(15, TimeUnit.SECONDS)
      .untilAsserted(() -> assertThat(client.getHotspotsAvailabilityHistoryForScope(SCOPE_ID)).containsExactly(false));
  }

  @SonarLintTest
  void should_not_emit_premature_false_on_401_and_should_recover_after_credentials_fixed(SonarLintTestHarness harness, @TempDir Path tempDir) throws IOException {
    var hotspotJar = generatePlugin(tempDir, "auth-recovery-java", "java", HotspotRulesDefinition.class);
    var server = harness.newFakeSonarQubeServer("2025.1")
      .withProject(PROJECT_KEY, project -> project.withBranch("main"))
      .withPlugin("java", plugin -> plugin.withJarPath(hotspotJar).withHash("hash-hotspot-v1"))
      .start();
    var unauthorizedStub = server.getMockServer().stubFor(get(urlPathMatching("/api/.*")).atPriority(1).willReturn(aResponse().withStatus(401)));
    var client = harness.newFakeClient().withMatchedBranch(SCOPE_ID, "main").build();

    var backend = harness.newBackend()
      .withSonarQubeConnection(CONNECTION_ID, server)
      .withBoundConfigScope(SCOPE_ID, CONNECTION_ID, PROJECT_KEY)
      .withExtraEnabledLanguagesInConnectedMode(Language.JAVA)
      .withBackendCapability(FULL_SYNCHRONIZATION, SECURITY_HOTSPOTS)
      .start(client);

    // Wait until initial sync finishes failing with 401 (both invalidToken and sync error logged), and verify no premature false was emitted
    await().atMost(10, TimeUnit.SECONDS).untilAsserted(() -> {
      assertThat(client.getConnectionIdsWithInvalidToken(CONNECTION_ID)).isGreaterThanOrEqualTo(1);
      assertThat(client.getLogMessages()).contains("Error during synchronization");
    });
    assertThat(client.getHotspotsAvailabilityHistoryForScope(SCOPE_ID)).isEmpty();

    // Fix credentials and remove the 401 override -> sync should recover, download plugins, and notify [true]
    server.getMockServer().removeStub(unauthorizedStub);
    client.setToken(CONNECTION_ID, "valid-token");
    backend.getConnectionService().didChangeCredentials(new DidChangeCredentialsParams(CONNECTION_ID));

    client.waitForSynchronization();
    await().atMost(15, TimeUnit.SECONDS)
      .untilAsserted(() -> assertThat(client.getHotspotsAvailabilityHistoryForScope(SCOPE_ID)).containsExactly(true));
  }

  private static void stubServerPlugin(WireMockServer mockServer, String pluginKey, String hash, Path jarPath) throws IOException {
    var jarBytes = Files.readAllBytes(jarPath);
    mockServer.stubFor(get("/api/plugins/installed")
      .willReturn(aResponse().withStatus(200)
        .withBody("{\"plugins\": [{\"key\": \"" + pluginKey + "\", \"hash\": \"" + hash + "\", \"filename\": \"" + jarPath.getFileName() + "\", \"sonarLintSupported\": true}]}")));
    mockServer.stubFor(get(urlEqualTo("/api/plugins/download?plugin=" + pluginKey))
      .willReturn(aResponse().withStatus(200).withBody(jarBytes)));
  }

}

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

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import org.sonar.api.server.rule.RulesDefinition;
import org.junit.jupiter.api.io.TempDir;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.config.binding.BindingConfigurationDto;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.config.binding.DidUpdateBindingParams;
import org.sonarsource.sonarlint.core.rpc.protocol.common.Language;
import org.sonarsource.sonarlint.core.test.utils.junit5.SonarLintTest;
import org.sonarsource.sonarlint.core.test.utils.junit5.SonarLintTestHarness;
import org.sonarsource.sonarlint.core.test.utils.plugins.Plugin;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.BackendCapability.FULL_SYNCHRONIZATION;
import static org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.BackendCapability.SECURITY_HOTSPOTS;
import static org.sonarsource.sonarlint.core.test.utils.plugins.SonarPluginBuilder.newSonarPlugin;

class HotspotsAvailabilityMediumTests {

  private static final String CONFIG_SCOPE_ID = "configScopeId";
  private static final String CONNECTION_ID = "connectionId";
  private static final String PROJECT_KEY = "projectKey";

  @SonarLintTest
  void it_should_be_available_when_the_analyzers_of_the_connection_contribute_hotspot_rules(SonarLintTestHarness harness, @TempDir Path baseDir) {
    var plugin = javaPlugin(HotspotRulesDefinition.class, baseDir);
    var server = harness.newFakeSonarQubeServer().withProject(PROJECT_KEY, project -> project.withBranch("main")).start();
    var client = harness.newFakeClient().build();

    harness.newBackend()
      .withConnectedEmbeddedPluginAndEnabledLanguage(plugin)
      .withSonarQubeConnection(CONNECTION_ID, server, storage -> storage.withPlugin(plugin))
      .withBoundConfigScope(CONFIG_SCOPE_ID, CONNECTION_ID, PROJECT_KEY)
      .withBackendCapability(SECURITY_HOTSPOTS)
      .start(client);

    await().untilAsserted(() -> assertThat(client.getHotspotsAvailabilityHistoryForScope(CONFIG_SCOPE_ID)).containsExactly(true));
  }

  @SonarLintTest
  void it_should_not_be_available_when_the_analyzers_of_the_connection_are_migrated(SonarLintTestHarness harness, @TempDir Path baseDir) {
    var plugin = javaPlugin(MigratedRulesDefinition.class, baseDir);
    var server = harness.newFakeSonarQubeServer().withProject(PROJECT_KEY, project -> project.withBranch("main")).start();
    var client = harness.newFakeClient().build();

    harness.newBackend()
      .withConnectedEmbeddedPluginAndEnabledLanguage(plugin)
      .withSonarQubeConnection(CONNECTION_ID, server, storage -> storage.withPlugin(plugin))
      .withBoundConfigScope(CONFIG_SCOPE_ID, CONNECTION_ID, PROJECT_KEY)
      .withBackendCapability(SECURITY_HOTSPOTS)
      .start(client);

    await().untilAsserted(() -> assertThat(client.getHotspotsAvailabilityHistoryForScope(CONFIG_SCOPE_ID)).containsExactly(false));
  }

  @SonarLintTest
  void it_should_not_be_available_in_standalone_mode(SonarLintTestHarness harness, @TempDir Path baseDir) {
    var plugin = javaPlugin(HotspotRulesDefinition.class, baseDir);
    var client = harness.newFakeClient().build();

    harness.newBackend()
      .withStandaloneEmbeddedPlugin(plugin.getPath())
      .withEnabledLanguageInStandaloneMode(Language.JAVA)
      .withUnboundConfigScope(CONFIG_SCOPE_ID)
      .withBackendCapability(SECURITY_HOTSPOTS)
      .start(client);

    await().untilAsserted(() -> assertThat(client.getHotspotsAvailabilityHistoryForScope(CONFIG_SCOPE_ID)).containsExactly(false));
  }

  @SonarLintTest
  void it_should_not_be_available_when_the_server_has_no_hotspot_api(SonarLintTestHarness harness, @TempDir Path baseDir) {
    var plugin = javaPlugin(HotspotRulesDefinition.class, baseDir);
    var server = harness.newFakeSonarQubeServer("2025.1").withProject(PROJECT_KEY, project -> project.withBranch("main")).start();
    server.getMockServer().stubFor(get(urlPathMatching("/api/hotspots/.*")).willReturn(aResponse().withStatus(404)));
    var client = harness.newFakeClient().withMatchedBranch(CONFIG_SCOPE_ID, "main").build();

    harness.newBackend()
      .withConnectedEmbeddedPluginAndEnabledLanguage(plugin)
      .withSonarQubeConnection(CONNECTION_ID, server, storage -> storage.withPlugin(plugin))
      .withBoundConfigScope(CONFIG_SCOPE_ID, CONNECTION_ID, PROJECT_KEY)
      .withBackendCapability(FULL_SYNCHRONIZATION, SECURITY_HOTSPOTS)
      .start(client);

    client.waitForSynchronization();
    await().atMost(20, SECONDS).untilAsserted(() -> assertThat(client.getHotspotsAvailabilityHistoryForScope(CONFIG_SCOPE_ID)).endsWith(false));
  }

  @SonarLintTest
  void it_should_become_available_once_the_plugin_with_hotspot_rules_is_downloaded_without_telling_it_is_unavailable_before(SonarLintTestHarness harness,
    @TempDir Path baseDir) {
    var plugin = javaPlugin(HotspotRulesDefinition.class, baseDir);
    var server = harness.newFakeSonarQubeServer().withProject(PROJECT_KEY, project -> project.withBranch("main")).withPlugin(plugin).start();
    var client = harness.newFakeClient().build();

    harness.newBackend()
      .withSonarQubeConnection(CONNECTION_ID, server)
      .withBoundConfigScope(CONFIG_SCOPE_ID, CONNECTION_ID, PROJECT_KEY)
      .withExtraEnabledLanguagesInConnectedMode(Language.JAVA)
      .withBackendCapability(SECURITY_HOTSPOTS)
      .start(client);

    await().atMost(20, SECONDS).untilAsserted(() -> assertThat(client.getHotspotsAvailabilityHistoryForScope(CONFIG_SCOPE_ID)).containsExactly(true));
  }

  @SonarLintTest
  void it_should_follow_the_connection_a_scope_is_bound_to(SonarLintTestHarness harness, @TempDir Path baseDir) {
    var hotspotPlugin = javaPlugin(HotspotRulesDefinition.class, baseDir.resolve("hotspot"));
    var migratedPlugin = javaPlugin(MigratedRulesDefinition.class, baseDir.resolve("migrated"));
    var hotspotServer = harness.newFakeSonarQubeServer().withProject(PROJECT_KEY, project -> project.withBranch("main")).withPlugin(hotspotPlugin).start();
    var migratedServer = harness.newFakeSonarQubeServer().withProject(PROJECT_KEY, project -> project.withBranch("main")).withPlugin(migratedPlugin).start();
    var client = harness.newFakeClient().build();
    var backend = harness.newBackend()
      .withSonarQubeConnection("hotspotConnection", hotspotServer, storage -> storage.withPlugin(hotspotPlugin))
      .withSonarQubeConnection("migratedConnection", migratedServer, storage -> storage.withPlugin(migratedPlugin))
      .withBoundConfigScope(CONFIG_SCOPE_ID, "hotspotConnection", PROJECT_KEY)
      .withExtraEnabledLanguagesInConnectedMode(Language.JAVA)
      .withBackendCapability(SECURITY_HOTSPOTS)
      .start(client);
    await().untilAsserted(() -> assertThat(client.getHotspotsAvailabilityHistoryForScope(CONFIG_SCOPE_ID)).containsExactly(true));

    backend.getConfigurationService().didUpdateBinding(new DidUpdateBindingParams(CONFIG_SCOPE_ID, new BindingConfigurationDto("migratedConnection", PROJECT_KEY, true)));

    await().untilAsserted(() -> assertThat(client.getHotspotsAvailabilityHistoryForScope(CONFIG_SCOPE_ID)).containsExactly(true, false));
  }

  @SonarLintTest
  void it_should_not_tell_it_is_unavailable_while_the_plugin_is_downloaded_for_a_scope_ready_for_analysis(SonarLintTestHarness harness, @TempDir Path baseDir) {
    var plugin = javaPlugin(HotspotRulesDefinition.class, baseDir);
    var server = harness.newFakeSonarQubeServer().withProject(PROJECT_KEY, project -> project.withBranch("main")).withPlugin(plugin).start();
    var client = harness.newFakeClient().build();

    harness.newBackend()
      .withSonarQubeConnection(CONNECTION_ID, server, storage -> storage.withProject(PROJECT_KEY, project -> project.withMainBranch("main")))
      .withBoundConfigScope(CONFIG_SCOPE_ID, CONNECTION_ID, PROJECT_KEY)
      .withExtraEnabledLanguagesInConnectedMode(Language.JAVA)
      .withBackendCapability(SECURITY_HOTSPOTS)
      .start(client);

    await().atMost(20, SECONDS).untilAsserted(() -> assertThat(client.getHotspotsAvailabilityHistoryForScope(CONFIG_SCOPE_ID)).containsExactly(true));
  }

  @SonarLintTest
  void it_should_include_the_rules_of_the_plugins_disabled_for_analysis(SonarLintTestHarness harness, @TempDir Path baseDir) {
    var plugin = javaPlugin(HotspotRulesDefinition.class, baseDir);
    var server = harness.newFakeSonarQubeServer().withProject(PROJECT_KEY, project -> project.withBranch("main")).start();
    var client = harness.newFakeClient().build();

    harness.newBackend()
      .withConnectedEmbeddedPluginAndEnabledLanguage(plugin)
      .withDisabledPluginsForAnalysis("java")
      .withSonarQubeConnection(CONNECTION_ID, server, storage -> storage.withPlugin(plugin))
      .withBoundConfigScope(CONFIG_SCOPE_ID, CONNECTION_ID, PROJECT_KEY)
      .withBackendCapability(SECURITY_HOTSPOTS)
      .start(client);

    await().untilAsserted(() -> assertThat(client.getHotspotsAvailabilityHistoryForScope(CONFIG_SCOPE_ID)).containsExactly(true));
  }

  @SonarLintTest
  void it_should_update_the_scopes_inheriting_the_binding_of_a_rebound_scope(SonarLintTestHarness harness, @TempDir Path baseDir) {
    var hotspotPlugin = javaPlugin(HotspotRulesDefinition.class, baseDir.resolve("hotspot"));
    var migratedPlugin = javaPlugin(MigratedRulesDefinition.class, baseDir.resolve("migrated"));
    var hotspotServer = harness.newFakeSonarQubeServer().withProject(PROJECT_KEY, project -> project.withBranch("main")).withPlugin(hotspotPlugin).start();
    var migratedServer = harness.newFakeSonarQubeServer().withProject(PROJECT_KEY, project -> project.withBranch("main")).withPlugin(migratedPlugin).start();
    var client = harness.newFakeClient().build();
    var backend = harness.newBackend()
      .withSonarQubeConnection("hotspotConnection", hotspotServer, storage -> storage.withPlugin(hotspotPlugin))
      .withSonarQubeConnection("migratedConnection", migratedServer, storage -> storage.withPlugin(migratedPlugin))
      .withBoundConfigScope("parent", "hotspotConnection", PROJECT_KEY)
      .withChildConfigScope("child", "parent")
      .withBoundConfigScope("other", "migratedConnection", PROJECT_KEY)
      .withExtraEnabledLanguagesInConnectedMode(Language.JAVA)
      .withBackendCapability(SECURITY_HOTSPOTS)
      .start(client);
    await().untilAsserted(() -> assertThat(client.getHotspotsAvailabilityHistoryForScope("child")).containsExactly(true));

    backend.getConfigurationService().didUpdateBinding(new DidUpdateBindingParams("parent", new BindingConfigurationDto("migratedConnection", PROJECT_KEY, true)));

    await().untilAsserted(() -> assertThat(client.getHotspotsAvailabilityHistoryForScope("child")).containsExactly(true, false));
  }

  private static Plugin javaPlugin(Class<? extends RulesDefinition> rulesDefinition, Path folder) {
    try {
      Files.createDirectories(folder);
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
    var path = newSonarPlugin("java").withRulesDefinition(rulesDefinition).generate(folder);
    return new Plugin(Language.JAVA, path, "1.0", md5(path));
  }

  private static String md5(Path path) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(Files.readAllBytes(path)));
    } catch (IOException | NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}

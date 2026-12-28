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

import java.nio.file.Path;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.io.TempDir;
import org.sonarsource.sonarlint.core.commons.HotspotReviewStatus;
import org.sonarsource.sonarlint.core.test.utils.junit5.SonarLintTest;
import org.sonarsource.sonarlint.core.test.utils.junit5.SonarLintTestHarness;
import org.sonarsource.sonarlint.core.test.utils.server.ServerFixture.AbstractServerBuilder.ServerProjectBuilder;
import org.sonarsource.sonarlint.core.test.utils.storage.ProjectStorageFixture.ProjectStorageBuilder;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static java.util.concurrent.TimeUnit.SECONDS;
import static integrationtest.hotspots.HotspotPlugins.javaPlugin;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.BackendCapability.FULL_SYNCHRONIZATION;
import static org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.BackendCapability.SECURITY_HOTSPOTS;
import static org.sonarsource.sonarlint.core.test.utils.storage.ServerSecurityHotspotFixture.aServerHotspot;

class HotspotsMigrationMessageIntegrationTests {

  private static final String CONFIG_SCOPE_ID = "configScopeId";
  private static final String CONNECTION_ID = "connectionId";
  private static final String PROJECT_KEY = "projectKey";
  private static final String MESSAGE_ID = "sonarlint.hotspots.migration.connectionId.id";

  @SonarLintTest
  void it_should_ask_to_migrate_once_when_hotspots_are_unavailable_and_the_server_has_only_reviewed_hotspots(SonarLintTestHarness harness, @TempDir Path baseDir) {
    var plugin = javaPlugin(MigratedRulesDefinition.class, baseDir);
    var server = harness.newFakeSonarQubeServer().withProject(PROJECT_KEY, withHotspot(HotspotReviewStatus.SAFE)).start();
    var client = harness.newFakeClient().withMatchedBranch(CONFIG_SCOPE_ID, "main").build();

    harness.newBackend()
      .withConnectedEmbeddedPluginAndEnabledLanguage(plugin)
      .withSonarQubeConnection(CONNECTION_ID, server, storage -> storage.withPlugin(plugin))
      .withBoundConfigScope(CONFIG_SCOPE_ID, CONNECTION_ID, PROJECT_KEY)
      .withBackendCapability(FULL_SYNCHRONIZATION, SECURITY_HOTSPOTS)
      .start(client);

    await().untilAsserted(() -> assertThat(client.getHotspotsMigrationMessagesForScope(CONFIG_SCOPE_ID))
      .singleElement().satisfies(message -> assertThat(message.getDoNotShowAgainId()).isEqualTo(MESSAGE_ID)));
    assertThat(client.getHotspotsAvailabilityHistoryForScope(CONFIG_SCOPE_ID)).containsExactly(false);
  }

  @SonarLintTest
  void it_should_not_ask_to_migrate_when_the_server_has_no_hotspots(SonarLintTestHarness harness, @TempDir Path baseDir) {
    var plugin = javaPlugin(MigratedRulesDefinition.class, baseDir);
    var server = harness.newFakeSonarQubeServer().withProject(PROJECT_KEY, project -> project.withBranch("main")).start();
    var client = harness.newFakeClient().withMatchedBranch(CONFIG_SCOPE_ID, "main").build();

    harness.newBackend()
      .withConnectedEmbeddedPluginAndEnabledLanguage(plugin)
      .withSonarQubeConnection(CONNECTION_ID, server, storage -> storage.withPlugin(plugin))
      .withBoundConfigScope(CONFIG_SCOPE_ID, CONNECTION_ID, PROJECT_KEY)
      .withBackendCapability(FULL_SYNCHRONIZATION, SECURITY_HOTSPOTS)
      .start(client);

    client.waitForSynchronization();
    await().untilAsserted(() -> assertThat(client.getHotspotsAvailabilityHistoryForScope(CONFIG_SCOPE_ID)).containsExactly(false));
    await().during(2, SECONDS).atMost(5, SECONDS).untilAsserted(() -> assertThat(client.getHotspotsMigrationMessagesForScope(CONFIG_SCOPE_ID)).isEmpty());
  }

  @SonarLintTest
  void it_should_not_ask_to_migrate_when_hotspots_are_still_available(SonarLintTestHarness harness, @TempDir Path baseDir) {
    var plugin = javaPlugin(HotspotRulesDefinition.class, baseDir);
    var server = harness.newFakeSonarQubeServer().withProject(PROJECT_KEY, withHotspot(HotspotReviewStatus.TO_REVIEW)).start();
    var client = harness.newFakeClient().withMatchedBranch(CONFIG_SCOPE_ID, "main").build();

    harness.newBackend()
      .withConnectedEmbeddedPluginAndEnabledLanguage(plugin)
      .withSonarQubeConnection(CONNECTION_ID, server, storage -> storage.withPlugin(plugin))
      .withBoundConfigScope(CONFIG_SCOPE_ID, CONNECTION_ID, PROJECT_KEY)
      .withBackendCapability(FULL_SYNCHRONIZATION, SECURITY_HOTSPOTS)
      .start(client);

    client.waitForSynchronization();
    await().untilAsserted(() -> assertThat(client.getHotspotsAvailabilityHistoryForScope(CONFIG_SCOPE_ID)).containsExactly(true));
    await().during(2, SECONDS).atMost(5, SECONDS).untilAsserted(() -> assertThat(client.getHotspotsMigrationMessagesForScope(CONFIG_SCOPE_ID)).isEmpty());
  }

  @SonarLintTest
  void it_should_not_ask_to_migrate_from_stored_hotspots_when_the_hotspot_api_is_gone(SonarLintTestHarness harness, @TempDir Path baseDir) {
    var plugin = javaPlugin(MigratedRulesDefinition.class, baseDir);
    var server = harness.newFakeSonarQubeServer("2025.1").withProject(PROJECT_KEY, project -> project.withBranch("main")).start();
    server.getMockServer().stubFor(get(urlPathMatching("/api/hotspots/.*")).willReturn(aResponse().withStatus(404)));
    var client = harness.newFakeClient().withMatchedBranch(CONFIG_SCOPE_ID, "main").build();

    harness.newBackend()
      .withConnectedEmbeddedPluginAndEnabledLanguage(plugin)
      .withSonarQubeConnection(CONNECTION_ID, server, storage -> storage.withPlugin(plugin).withProject(PROJECT_KEY, withStoredHotspot()))
      .withBoundConfigScope(CONFIG_SCOPE_ID, CONNECTION_ID, PROJECT_KEY)
      .withBackendCapability(FULL_SYNCHRONIZATION, SECURITY_HOTSPOTS)
      .start(client);

    client.waitForSynchronization();
    await().untilAsserted(() -> assertThat(client.getHotspotsAvailabilityHistoryForScope(CONFIG_SCOPE_ID)).endsWith(false));
    await().during(2, SECONDS).atMost(5, SECONDS).untilAsserted(() -> assertThat(client.getHotspotsMigrationMessagesForScope(CONFIG_SCOPE_ID)).isEmpty());
  }

  @SonarLintTest
  void it_should_not_ask_to_migrate_from_stored_hotspots_without_the_hotspots_capability(SonarLintTestHarness harness, @TempDir Path baseDir) {
    var plugin = javaPlugin(HotspotRulesDefinition.class, baseDir);
    var server = harness.newFakeSonarQubeServer().withProject(PROJECT_KEY, project -> project.withBranch("main")).start();
    var client = harness.newFakeClient().withMatchedBranch(CONFIG_SCOPE_ID, "main").build();

    harness.newBackend()
      .withConnectedEmbeddedPluginAndEnabledLanguage(plugin)
      .withSonarQubeConnection(CONNECTION_ID, server, storage -> storage.withPlugin(plugin).withProject(PROJECT_KEY, withStoredHotspot()))
      .withBoundConfigScope(CONFIG_SCOPE_ID, CONNECTION_ID, PROJECT_KEY)
      .withBackendCapability(FULL_SYNCHRONIZATION)
      .start(client);

    client.waitForSynchronization();
    await().untilAsserted(() -> assertThat(client.getHotspotsAvailabilityHistoryForScope(CONFIG_SCOPE_ID)).containsExactly(false));
    await().during(2, SECONDS).atMost(5, SECONDS).untilAsserted(() -> assertThat(client.getHotspotsMigrationMessagesForScope(CONFIG_SCOPE_ID)).isEmpty());
  }

  private static UnaryOperator<ServerProjectBuilder> withHotspot(HotspotReviewStatus status) {
    return project -> project.withBranch("main", branch -> branch.withHotspot("hotspotKey", hotspot -> hotspot.withFilePath("file/path").withStatus(status)));
  }

  private static Consumer<ProjectStorageBuilder> withStoredHotspot() {
    return project -> project.withMainBranch("main", branch -> branch.withHotspot(aServerHotspot("storedHotspot").withFilePath("file/path")));
  }
}

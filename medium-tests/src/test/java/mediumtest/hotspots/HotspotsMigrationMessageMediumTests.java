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
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.io.TempDir;
import org.sonar.api.server.rule.RulesDefinition;
import org.sonarsource.sonarlint.core.commons.HotspotReviewStatus;
import org.sonarsource.sonarlint.core.rpc.protocol.common.Language;
import org.sonarsource.sonarlint.core.test.utils.junit5.SonarLintTest;
import org.sonarsource.sonarlint.core.test.utils.junit5.SonarLintTestHarness;
import org.sonarsource.sonarlint.core.test.utils.plugins.Plugin;
import org.sonarsource.sonarlint.core.test.utils.server.ServerFixture.AbstractServerBuilder.ServerProjectBuilder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.BackendCapability.FULL_SYNCHRONIZATION;
import static org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.BackendCapability.SECURITY_HOTSPOTS;
import static org.sonarsource.sonarlint.core.test.utils.plugins.SonarPluginBuilder.newSonarPlugin;

class HotspotsMigrationMessageMediumTests {

  private static final String CONFIG_SCOPE_ID = "configScopeId";
  private static final String CONNECTION_ID = "connectionId";
  private static final String PROJECT_KEY = "projectKey";
  private static final String MESSAGE_ID = "sonarlint.hotspots.migration.connectionId.id";

  @SonarLintTest
  void it_should_ask_to_migrate_once_when_hotspots_are_unavailable_and_the_server_has_only_reviewed_hotspots(SonarLintTestHarness harness, @TempDir Path baseDir) {
    var plugin = javaPlugin(MigratedRulesDefinition.class, baseDir);
    var server = harness.newFakeSonarQubeServer()
      .withProject(PROJECT_KEY, withHotspot(HotspotReviewStatus.SAFE)).start();
    var client = harness.newFakeClient().withMatchedBranch(CONFIG_SCOPE_ID, "main").build();

    harness.newBackend()
      .withConnectedEmbeddedPluginAndEnabledLanguage(plugin)
      .withSonarQubeConnection(CONNECTION_ID, server, storage -> storage.withPlugin(plugin))
      .withBoundConfigScope(CONFIG_SCOPE_ID, CONNECTION_ID, PROJECT_KEY)
      .withBackendCapability(FULL_SYNCHRONIZATION, SECURITY_HOTSPOTS)
      .start(client);

    await().untilAsserted(() -> assertThat(client.getHotspotsMigrationMessageIdsForScope(CONFIG_SCOPE_ID)).containsExactly(MESSAGE_ID));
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
    assertThat(client.getHotspotsMigrationMessageIdsForScope(CONFIG_SCOPE_ID)).isEmpty();
  }

  @SonarLintTest
  void it_should_not_ask_to_migrate_when_hotspots_are_still_available(SonarLintTestHarness harness, @TempDir Path baseDir) {
    var plugin = javaPlugin(HotspotRulesDefinition.class, baseDir);
    var server = harness.newFakeSonarQubeServer()
      .withProject(PROJECT_KEY, withHotspot(HotspotReviewStatus.TO_REVIEW)).start();
    var client = harness.newFakeClient().withMatchedBranch(CONFIG_SCOPE_ID, "main").build();

    harness.newBackend()
      .withConnectedEmbeddedPluginAndEnabledLanguage(plugin)
      .withSonarQubeConnection(CONNECTION_ID, server, storage -> storage.withPlugin(plugin))
      .withBoundConfigScope(CONFIG_SCOPE_ID, CONNECTION_ID, PROJECT_KEY)
      .withBackendCapability(FULL_SYNCHRONIZATION, SECURITY_HOTSPOTS)
      .start(client);

    client.waitForSynchronization();
    await().untilAsserted(() -> assertThat(client.getHotspotsAvailabilityHistoryForScope(CONFIG_SCOPE_ID)).containsExactly(true));
    assertThat(client.getHotspotsMigrationMessageIdsForScope(CONFIG_SCOPE_ID)).isEmpty();
  }

  private static UnaryOperator<ServerProjectBuilder> withHotspot(HotspotReviewStatus status) {
    return project -> project.withBranch("main", branch -> branch.withHotspot("hotspotKey", hotspot -> hotspot.withFilePath("file/path").withStatus(status)));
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

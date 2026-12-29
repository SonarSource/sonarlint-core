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
package integrationtest.plugin;

import java.util.List;
import java.util.Objects;
import javax.annotation.Nullable;
import org.sonarsource.sonarlint.core.plugin.source.binaries.BinariesArtifact;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.plugin.ArtifactSourceDto;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.plugin.GetPluginStatusesParams;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.plugin.PluginStateDto;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.plugin.PluginStatusDto;
import org.sonarsource.sonarlint.core.rpc.protocol.client.plugin.DidChangePluginStatusesParams;
import org.sonarsource.sonarlint.core.rpc.protocol.common.Language;
import org.sonarsource.sonarlint.core.test.utils.SonarLintBackendFixture.FakeSonarLintRpcClient;
import org.sonarsource.sonarlint.core.test.utils.junit5.SonarLintTest;
import org.sonarsource.sonarlint.core.test.utils.junit5.SonarLintTestHarness;
import utils.TestPlugin;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * Checks {@code didChangePluginStatuses} notifications and the statuses sent to each scope.
 * No test opens a file or starts an analysis: the notifications come from the download alone.
 */
class PluginDownloadStatusNotificationIntegrationTests {

  private static final String SCOPE_ID = "scopeId";
  private static final String CONNECTION_ID = "connectionId";

  @SonarLintTest
  void should_notify_downloading_then_active_for_a_plugin_download(SonarLintTestHarness harness) {
    harness.fakeBinariesServerBuilder()
      .withArtifactFromResource(BinariesArtifact.CFAMILY_PLUGIN, "fake-cpp-plugin.jar")
      .start();
    var client = harness.newFakeClient().build();
    harness.newBackend()
      .withEnabledLanguageInStandaloneMode(Language.CPP)
      .withUnboundConfigScope(SCOPE_ID)
      .start(client);

    await().atMost(20, SECONDS).untilAsserted(() -> assertThat(notifiedStates(client, SCOPE_ID, Language.CPP))
      .containsSubsequence(PluginStateDto.DOWNLOADING, PluginStateDto.ACTIVE));

    assertThat(client.getPluginStatusChanges())
      .extracting(DidChangePluginStatusesParams::getConfigScopeId)
      .containsOnly(SCOPE_ID, null);
  }

  @SonarLintTest
  void should_notify_only_scopes_bound_to_the_connection_when_a_server_plugin_downloads(SonarLintTestHarness harness) {
    var server = harness.newFakeSonarQubeServer().withPlugin(TestPlugin.JAVA).start();
    var otherServer = harness.newFakeSonarQubeServer().start();
    var client = harness.newFakeClient().withToken(CONNECTION_ID, "token").withToken("otherConnection", "token").build();
    var backend = harness.newBackend()
      .withSonarQubeConnection(CONNECTION_ID, server)
      .withSonarQubeConnection("otherConnection", otherServer)
      .withExtraEnabledLanguagesInConnectedMode(Language.JAVA)
      .withBoundConfigScope(SCOPE_ID, CONNECTION_ID, "project1")
      .withBoundConfigScope("secondBoundScope", CONNECTION_ID, "project2")
      .withChildConfigScope("inheritedScope", SCOPE_ID)
      .withBoundConfigScope("otherConnectionScope", "otherConnection", "otherProject")
      .withUnboundConfigScope("unboundScope")
      .start(client);

    backend.getPluginService().getPluginStatuses(new GetPluginStatusesParams(SCOPE_ID)).join();

    var boundScopeIds = List.of(SCOPE_ID, "secondBoundScope", "inheritedScope");
    await().atMost(20, SECONDS).untilAsserted(() -> {
      for (var scopeId : boundScopeIds) {
        assertThat(notifiedStates(client, scopeId, Language.JAVA))
          .containsSubsequence(PluginStateDto.DOWNLOADING, PluginStateDto.SYNCED);
      }
    });

    var serverDownloadNotifications = client.getPluginStatusChanges().stream()
      .filter(change -> {
        var status = statusOf(change.getPluginStatuses(), Language.JAVA);
        var state = status.getState();
        return status.getSource() == ArtifactSourceDto.SONARQUBE_SERVER
          && (state == PluginStateDto.DOWNLOADING || state == PluginStateDto.SYNCED);
      })
      .toList();
    assertThat(serverDownloadNotifications)
      .extracting(DidChangePluginStatusesParams::getConfigScopeId)
      .containsOnlyElementsOf(boundScopeIds);
    assertThat(serverDownloadNotifications)
      .filteredOn(change -> statusOf(change.getPluginStatuses(), Language.JAVA).getState() == PluginStateDto.SYNCED)
      .allSatisfy(change -> assertThat(statusOf(change.getPluginStatuses(), Language.JAVA).getSource()).isEqualTo(ArtifactSourceDto.SONARQUBE_SERVER));
  }

  /**
   * A binaries download is application-wide, but it must not load connected plugins: bound scopes get their connection
   * statuses once something loads that connection, and those statuses include the finished on-demand download.
   */
  @SonarLintTest
  void should_notify_every_scope_with_its_effective_connection_statuses_when_a_binaries_download_finishes(SonarLintTestHarness harness) {
    harness.fakeBinariesServerBuilder()
      .withArtifactFromResource(BinariesArtifact.CFAMILY_PLUGIN, "fake-cpp-plugin.jar")
      // The connection has no Python plugin, so it falls back to binaries, where that download fails
      .withArtifact(BinariesArtifact.PYTHON, 404)
      .start();
    var server = harness.newFakeSonarQubeServer().withPlugin(TestPlugin.JAVA).start();
    var client = harness.newFakeClient().withToken(CONNECTION_ID, "token").build();
    var backend = harness.newBackend()
      .withSonarQubeConnection(CONNECTION_ID, server,
        storage -> storage.withPlugin("java", TestPlugin.JAVA.getPath(), TestPlugin.JAVA.getHash()))
      .withStandaloneEmbeddedPluginAndEnabledLanguage(TestPlugin.PYTHON)
      .withEnabledLanguageInStandaloneMode(Language.CPP)
      .withExtraEnabledLanguagesInConnectedMode(Language.JAVA)
      .withUnboundConfigScope(SCOPE_ID)
      .withUnboundConfigScope("secondUnboundScope")
      .withBoundConfigScope("boundScope", CONNECTION_ID, "project")
      .withChildConfigScope("inheritedScope", "boundScope")
      .start(client);

    await().atMost(20, SECONDS).untilAsserted(() -> {
      assertLatestStatus(client, SCOPE_ID, Language.CPP, PluginStateDto.ACTIVE, ArtifactSourceDto.ON_DEMAND);
      assertLatestStatus(client, "secondUnboundScope", Language.CPP, PluginStateDto.ACTIVE, ArtifactSourceDto.ON_DEMAND);
      assertLatestStatus(client, null, Language.CPP, PluginStateDto.ACTIVE, ArtifactSourceDto.ON_DEMAND);
      assertLatestStatus(client, SCOPE_ID, Language.PYTHON, PluginStateDto.ACTIVE, ArtifactSourceDto.EMBEDDED);
      assertLatestStatus(client, "secondUnboundScope", Language.PYTHON, PluginStateDto.ACTIVE, ArtifactSourceDto.EMBEDDED);
      assertLatestStatus(client, SCOPE_ID, Language.JAVA, PluginStateDto.PREMIUM, null);
      assertLatestStatus(client, "secondUnboundScope", Language.JAVA, PluginStateDto.PREMIUM, null);
    });

    backend.getPluginService().getPluginStatuses(new GetPluginStatusesParams("boundScope")).join();

    await().atMost(20, SECONDS).untilAsserted(() -> {
      for (var scopeId : List.of("boundScope", "inheritedScope")) {
        assertLatestStatus(client, scopeId, Language.CPP, PluginStateDto.ACTIVE, ArtifactSourceDto.ON_DEMAND);
        assertLatestStatus(client, scopeId, Language.JAVA, PluginStateDto.SYNCED, ArtifactSourceDto.SONARQUBE_SERVER);
        assertLatestStatus(client, scopeId, Language.PYTHON, PluginStateDto.FAILED, ArtifactSourceDto.ON_DEMAND);
      }
    });
  }

  private static void assertLatestStatus(FakeSonarLintRpcClient client, @Nullable String scopeId, Language language, PluginStateDto state,
    @Nullable ArtifactSourceDto source) {
    var latest = client.getPluginStatusChanges().stream()
      .filter(change -> Objects.equals(change.getConfigScopeId(), scopeId))
      .reduce((first, second) -> second);
    assertThat(latest).isPresent();
    var status = statusOf(latest.get().getPluginStatuses(), language);
    assertThat(status.getState()).isEqualTo(state);
    assertThat(status.getSource()).isEqualTo(source);
  }

  private static List<PluginStateDto> notifiedStates(FakeSonarLintRpcClient client, String scopeId, Language language) {
    return client.getPluginStatusChanges().stream()
      .filter(change -> scopeId.equals(change.getConfigScopeId()))
      .map(change -> statusOf(change.getPluginStatuses(), language).getState())
      .toList();
  }

  private static PluginStatusDto statusOf(List<PluginStatusDto> statuses, Language language) {
    return statuses.stream()
      .filter(status -> status.getLanguage() == language)
      .findFirst()
      .orElseThrow();
  }

}

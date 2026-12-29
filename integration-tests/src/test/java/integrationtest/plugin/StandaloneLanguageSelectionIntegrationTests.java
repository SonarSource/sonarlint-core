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
import java.util.Set;
import javax.annotation.Nullable;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.plugin.ArtifactSourceDto;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.plugin.GetPluginStatusesParams;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.plugin.PluginStateDto;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.plugin.PluginStatusDto;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.plugin.SetStandaloneEnabledLanguagesParams;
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
 * Covers the standalone language selection: {@code InitializeParams.standaloneEnabledLanguages}, {@code plugin/setStandaloneEnabledLanguages},
 * the {@code DISABLED} state, and the null-scope status notification sent for global settings.
 */
class StandaloneLanguageSelectionIntegrationTests {

  private static final String UNBOUND_SCOPE = "unboundScope";
  private static final String BOUND_SCOPE = "boundScope";
  private static final String CONNECTION_ID = "connectionId";

  @SonarLintTest
  void should_report_disabled_for_a_supported_language_left_out_of_the_initial_selection(SonarLintTestHarness harness) {
    var backend = harness.newBackend()
      .withStandaloneEmbeddedPluginAndEnabledLanguage(TestPlugin.PYTHON)
      .withStandaloneEmbeddedPluginAndEnabledLanguage(TestPlugin.JAVA)
      .withStandaloneEnabledLanguages(Language.JAVA)
      .start();

    var statuses = backend.getPluginService().getPluginStatuses(new GetPluginStatusesParams(null)).join().getPluginStatuses();

    assertThat(statusOf(statuses, Language.PYTHON).getState()).isEqualTo(PluginStateDto.DISABLED);
    assertThat(statusOf(statuses, Language.JAVA).getState()).isEqualTo(PluginStateDto.ACTIVE);
    assertThat(statusOf(statuses, Language.JAVA).getSource()).isEqualTo(ArtifactSourceDto.EMBEDDED);
  }

  @SonarLintTest
  void should_publish_standalone_statuses_for_global_settings_when_no_scope_is_open(SonarLintTestHarness harness) {
    var client = harness.newFakeClient().build();
    var backend = harness.newBackend()
      .withStandaloneEmbeddedPluginAndEnabledLanguage(TestPlugin.PYTHON)
      .start(client);

    backend.getPluginService().setStandaloneEnabledLanguages(new SetStandaloneEnabledLanguagesParams(Set.of()));

    await().atMost(20, SECONDS).untilAsserted(() -> assertLatestState(client, null, Language.PYTHON, PluginStateDto.DISABLED));
    assertThat(statusOf(backend.getPluginService().getPluginStatuses(new GetPluginStatusesParams(null)).join().getPluginStatuses(), Language.PYTHON).getState())
      .isEqualTo(PluginStateDto.DISABLED);

    backend.getPluginService().setStandaloneEnabledLanguages(new SetStandaloneEnabledLanguagesParams(null));

    await().atMost(20, SECONDS).untilAsserted(() -> assertLatestState(client, null, Language.PYTHON, PluginStateDto.ACTIVE));
    assertThat(client.getPluginStatusChanges()).extracting(DidChangePluginStatusesParams::getConfigScopeId).containsOnlyNulls();
  }

  @SonarLintTest
  void should_publish_standalone_statuses_to_an_unbound_scope_and_global_settings(SonarLintTestHarness harness) {
    var client = harness.newFakeClient().build();
    var backend = harness.newBackend()
      .withStandaloneEmbeddedPluginAndEnabledLanguage(TestPlugin.PYTHON)
      .withStandaloneEmbeddedPluginAndEnabledLanguage(TestPlugin.JAVA)
      .withUnboundConfigScope(UNBOUND_SCOPE)
      .start(client);

    backend.getPluginService().setStandaloneEnabledLanguages(new SetStandaloneEnabledLanguagesParams(Set.of(Language.JAVA)));

    await().atMost(20, SECONDS).untilAsserted(() -> {
      assertLatestState(client, null, Language.PYTHON, PluginStateDto.DISABLED);
      assertLatestState(client, UNBOUND_SCOPE, Language.PYTHON, PluginStateDto.DISABLED);
      assertLatestState(client, UNBOUND_SCOPE, Language.JAVA, PluginStateDto.ACTIVE);
    });
  }

  @SonarLintTest
  void should_not_notify_a_bound_scope_when_the_standalone_selection_changes(SonarLintTestHarness harness) {
    var server = harness.newFakeSonarQubeServer().withPlugin(TestPlugin.PYTHON).start();
    var client = harness.newFakeClient().withToken(CONNECTION_ID, "token").build();
    var backend = harness.newBackend()
      .withSonarQubeConnection(CONNECTION_ID, server,
        storage -> storage.withPlugin("python", TestPlugin.PYTHON.getPath(), TestPlugin.PYTHON.getHash()))
      .withStandaloneEmbeddedPluginAndEnabledLanguage(TestPlugin.PYTHON)
      .withUnboundConfigScope(UNBOUND_SCOPE)
      .withBoundConfigScope(BOUND_SCOPE, CONNECTION_ID, "project")
      .start(client);
    var boundStatuses = backend.getPluginService().getPluginStatuses(new GetPluginStatusesParams(BOUND_SCOPE)).join().getPluginStatuses();
    assertThat(statusOf(boundStatuses, Language.PYTHON).getState()).isNotEqualTo(PluginStateDto.DISABLED);
    await().atMost(20, SECONDS).untilAsserted(() -> assertThat(client.getPluginStatusChanges()).isNotEmpty());
    var boundNotificationsBefore = notificationsFor(client, BOUND_SCOPE).size();

    backend.getPluginService().setStandaloneEnabledLanguages(new SetStandaloneEnabledLanguagesParams(Set.of()));

    await().atMost(20, SECONDS).untilAsserted(() -> {
      assertLatestState(client, null, Language.PYTHON, PluginStateDto.DISABLED);
      assertLatestState(client, UNBOUND_SCOPE, Language.PYTHON, PluginStateDto.DISABLED);
    });
    assertThat(notificationsFor(client, BOUND_SCOPE)).hasSize(boundNotificationsBefore);
    var boundStatusesAfter = backend.getPluginService().getPluginStatuses(new GetPluginStatusesParams(BOUND_SCOPE)).join().getPluginStatuses();
    assertThat(statusOf(boundStatusesAfter, Language.PYTHON).getState()).isEqualTo(statusOf(boundStatuses, Language.PYTHON).getState());
  }

  private static void assertLatestState(FakeSonarLintRpcClient client, @Nullable String scopeId, Language language, PluginStateDto state) {
    var notifications = notificationsFor(client, scopeId);
    assertThat(notifications).isNotEmpty();
    assertThat(statusOf(notifications.get(notifications.size() - 1).getPluginStatuses(), language).getState()).isEqualTo(state);
  }

  private static List<DidChangePluginStatusesParams> notificationsFor(FakeSonarLintRpcClient client, @Nullable String scopeId) {
    return List.copyOf(client.getPluginStatusChanges()).stream()
      .filter(change -> Objects.equals(change.getConfigScopeId(), scopeId))
      .toList();
  }

  private static PluginStatusDto statusOf(List<PluginStatusDto> statuses, Language language) {
    return statuses.stream()
      .filter(status -> status.getLanguage() == language)
      .findFirst()
      .orElseThrow();
  }
}

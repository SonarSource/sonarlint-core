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
package integrationtest.gessie;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import org.assertj.core.groups.Tuple;
import org.sonarsource.sonarlint.core.commons.KnownFinding;
import org.sonarsource.sonarlint.core.test.utils.SonarLintBackendFixture.SonarLintBackendBuilder;
import org.sonarsource.sonarlint.core.test.utils.junit5.SonarLintTestHarness;
import org.sonarsource.sonarlint.core.test.utils.server.ServerFixture.Server;
import org.sonarsource.sonarlint.core.test.utils.storage.ProjectStorageFixture.ProjectStorageBuilder;
import org.sonarsource.sonarlint.core.test.utils.storage.ProjectStorageFixture.ProjectStorageBuilder.BranchBuilder;
import org.sonarsource.sonarlint.core.test.utils.storage.ServerIssueFixtures.ServerIssueBuilder;
import org.sonarsource.sonarlint.core.test.utils.storage.StorageFixture.StorageBuilder;
import utils.TestPlugin;
import utils.TrackedAnalysisWorkspace;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static utils.TrackedAnalysisWorkspace.clientFileDto;

final class GessieFixtures {

  static final String CONFIG_SCOPE_ID = "CONFIG_SCOPE_ID";
  static final String CONNECTION_ID = "connectionId";
  static final String PROJECT_KEY = "projectKey";
  static final String MAIN_BRANCH = "main";
  static final String TODO_RULE_KEY = "python:S1135";
  static final String TODO_MESSAGE = "Complete the task associated to this \"TODO\" comment.";

  private GessieFixtures() {
  }

  static TrackedAnalysisWorkspace startConnectedPython(SonarLintTestHarness harness, Path baseDir, Path filePath,
    Consumer<SonarLintBackendBuilder> customize, ServerIssueBuilder... serverIssues) {
    var server = harness.newFakeSonarQubeServer()
      .withProject(PROJECT_KEY)
      .start();
    return startConnectedPython(harness, baseDir, filePath, server, customize, serverIssues);
  }

  static TrackedAnalysisWorkspace startConnectedPython(SonarLintTestHarness harness, Path baseDir, Path filePath,
    Server server, Consumer<SonarLintBackendBuilder> customize, ServerIssueBuilder... serverIssues) {
    var client = harness.newFakeClient()
      .withInitialFs(CONFIG_SCOPE_ID, baseDir, List.of(clientFileDto(CONFIG_SCOPE_ID, baseDir, filePath)))
      .build();
    var builder = harness.newBackend()
      .withConnectedEmbeddedPluginAndEnabledLanguage(TestPlugin.PYTHON)
      .withSonarQubeConnection(CONNECTION_ID, server, storage -> configurePythonStorage(storage, serverIssues))
      .withBoundConfigScope(CONFIG_SCOPE_ID, CONNECTION_ID, PROJECT_KEY);
    customize.accept(builder);
    return new TrackedAnalysisWorkspace(CONFIG_SCOPE_ID, client, builder.start(client));
  }

  static void configurePythonStorage(StorageBuilder storage, ServerIssueBuilder... serverIssues) {
    storage
      .withServerVersion("2025.1")
      .withProject(PROJECT_KEY, project -> configurePythonProject(project, serverIssues));
  }

  static void assertKnownIssueRaisedSent(TrackedAnalysisWorkspace workspace, Path relativePath, UUID expectedId, boolean expectedRaisedEventSent) {
    assertKnownIssuesRaisedSent(workspace, relativePath, tuple(expectedId, expectedRaisedEventSent));
  }

  static void assertKnownIssuesRaisedSent(TrackedAnalysisWorkspace workspace, Path relativePath, Tuple... expected) {
    assertThat(workspace.loadKnownIssues(relativePath))
      .extracting(KnownFinding::getId, KnownFinding::isRaisedEventSent)
      .containsExactlyInAnyOrder(expected);
  }

  private static void configurePythonProject(ProjectStorageBuilder project, ServerIssueBuilder... serverIssues) {
    project
      .withRuleSet("py", ruleSet -> ruleSet.withActiveRule(TODO_RULE_KEY, "INFO"))
      .withMainBranch(MAIN_BRANCH, branch -> addIssues(branch, serverIssues));
  }

  private static void addIssues(BranchBuilder branch, ServerIssueBuilder... serverIssues) {
    for (var issue : serverIssues) {
      branch.withIssue(issue);
    }
  }
}

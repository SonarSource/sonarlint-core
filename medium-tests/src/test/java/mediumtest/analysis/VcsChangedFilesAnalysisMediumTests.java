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
package mediumtest.analysis;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.junit.jupiter.api.io.TempDir;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.analysis.AnalyzeVCSChangedFilesParams;
import org.sonarsource.sonarlint.core.rpc.protocol.common.ClientFileDto;
import org.sonarsource.sonarlint.core.rpc.protocol.common.Language;
import org.sonarsource.sonarlint.core.test.utils.SonarLintBackendFixture;
import org.sonarsource.sonarlint.core.test.utils.junit5.SonarLintTest;
import org.sonarsource.sonarlint.core.test.utils.junit5.SonarLintTestHarness;
import utils.TestPlugin;
import utils.TrackedAnalysisWorkspace;

import static org.assertj.core.api.Assertions.assertThat;
import static org.sonarsource.sonarlint.core.commons.testutils.GitUtils.commit;
import static org.sonarsource.sonarlint.core.commons.testutils.GitUtils.createRepository;
import static utils.AnalysisUtils.createFile;
import static utils.AnalysisUtils.editFile;

class VcsChangedFilesAnalysisMediumTests {

  private static final String CONFIG_SCOPE_ID = "CONFIG_SCOPE_ID";

  @SonarLintTest
  void it_should_analyze_a_changed_file_whose_uri_has_an_encoded_plus(SonarLintTestHarness harness, @TempDir Path repoDir) throws IOException, GitAPIException {
    try (var git = createRepository(repoDir)) {
      Files.createDirectories(repoDir.resolve("c++"));
      var file = createFile(repoDir, "c++/main.py", "# TODO\n");
      commit(git, "c++/main.py");
      editFile(repoDir, "c++/main.py", "# TODO changed\n");
      // Path.toUri() leaves '+' as is, while some clients percent-encode it
      var encodedUri = URI.create(file.toUri().toString().replace("+", "%2B"));
      var client = newClient(harness, repoDir,
        List.of(new ClientFileDto(encodedUri, repoDir.relativize(file), CONFIG_SCOPE_ID, false, null, file, null, null, true),
          // a URI which cannot be turned into a path does not prevent analyzing the other files
          new ClientFileDto(URI.create("file:other.py"), Path.of("other.py"), CONFIG_SCOPE_ID, false, null, null, "", null, true)));
      var workspace = start(harness, client);

      var issuesByFile = analyzeChangedFiles(workspace);

      assertThat(issuesByFile).containsOnlyKeys(encodedUri);
      assertThat(client.getLogMessages()).contains("Unable to resolve local path for file:other.py");
    }
  }

  private static SonarLintBackendFixture.FakeSonarLintRpcClient newClient(SonarLintTestHarness harness, Path baseDir, List<ClientFileDto> files) {
    return harness.newFakeClient().withInitialFs(CONFIG_SCOPE_ID, baseDir, files).build();
  }

  private static TrackedAnalysisWorkspace start(SonarLintTestHarness harness, SonarLintBackendFixture.FakeSonarLintRpcClient client) {
    var backend = harness.newBackend()
      .withUnboundConfigScope(CONFIG_SCOPE_ID)
      .withStandaloneEmbeddedPlugin(TestPlugin.PYTHON.getPath())
      .withEnabledLanguageInStandaloneMode(Language.PYTHON)
      .start(client);
    return new TrackedAnalysisWorkspace(CONFIG_SCOPE_ID, client, backend);
  }

  private static Map<URI, ?> analyzeChangedFiles(TrackedAnalysisWorkspace workspace) {
    var response = workspace.backend().getAnalysisService().analyzeVCSChangedFiles(new AnalyzeVCSChangedFilesParams(CONFIG_SCOPE_ID)).join();
    // longer than the default timeout: the first analysis also loads the plugin, which can be slow on CI
    return workspace.getPublishedIssues(response.getAnalysisId(), 30_000);
  }

}

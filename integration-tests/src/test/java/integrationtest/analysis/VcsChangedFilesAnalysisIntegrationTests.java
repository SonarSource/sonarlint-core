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
package integrationtest.analysis;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.apache.commons.io.FileUtils;
import org.apache.commons.lang3.SystemUtils;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.eclipse.jgit.dircache.DirCacheEntry;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.FileMode;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.analysis.AnalyzeVCSChangedFilesParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.issue.RaisedIssueDto;
import org.sonarsource.sonarlint.core.rpc.protocol.common.ClientFileDto;
import org.sonarsource.sonarlint.core.rpc.protocol.common.Language;
import org.sonarsource.sonarlint.core.test.utils.SonarLintBackendFixture;
import org.sonarsource.sonarlint.core.test.utils.junit5.SonarLintTest;
import org.sonarsource.sonarlint.core.test.utils.junit5.SonarLintTestHarness;
import utils.TestPlugin;
import utils.TrackedAnalysisWorkspace;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.sonarsource.sonarlint.core.commons.testutils.GitUtils.commit;
import static org.sonarsource.sonarlint.core.commons.testutils.GitUtils.createRepository;
import static utils.AnalysisUtils.createFile;
import static utils.AnalysisUtils.editFile;

class VcsChangedFilesAnalysisIntegrationTests {

  private static final String CONFIG_SCOPE_ID = "CONFIG_SCOPE_ID";

  @SonarLintTest
  void it_should_only_analyze_changed_files_of_the_project_sub_folder(SonarLintTestHarness harness, @TempDir Path repoDir) throws IOException, GitAPIException {
    try (var git = createRepository(repoDir)) {
      var baseDir = Files.createDirectories(repoDir.resolve("project"));
      var outside = createFile(repoDir, "outside.py", "# TODO\n");
      var committed = createFile(baseDir, "committed.py", "# TODO\n");
      var modified = createFile(baseDir, "modified.py", "# TODO\n");
      var deleted = createFile(baseDir, "deleted.py", "# TODO\n");
      commit(git, ".");
      editFile(repoDir, "outside.py", "# TODO changed\n");
      editFile(baseDir, "modified.py", "# TODO changed\n");
      Files.delete(deleted);
      var untrackedInFolder = createFile(Files.createDirectories(baseDir.resolve("new folder")), "untracked.py", "# TODO\n");
      // the client knows about a file outside the project folder, only the folder makes it irrelevant
      var client = newClient(harness, baseDir, List.of(
        clientFile(baseDir, committed), clientFile(baseDir, modified), clientFile(baseDir, untrackedInFolder), clientFile(baseDir, outside)));
      var workspace = start(harness, client);

      var issuesByFile = analyzeChangedFiles(workspace);

      assertThat(issuesByFile).containsOnlyKeys(modified.toUri(), untrackedInFolder.toUri());
    }
  }

  @ParameterizedTest
  @ExtendWith(SonarLintTestHarness.class)
  @ValueSource(strings = {"dir with spaces/my file.py", "c++/main+1.py", "répertoire/fïchier_日本.py"})
  void it_should_analyze_changed_files_with_awkward_paths(String relativePath, SonarLintTestHarness harness, @TempDir Path repoDir)
    throws IOException, GitAPIException {
    try (var git = createRepository(repoDir)) {
      Files.createDirectories(repoDir.resolve(relativePath).getParent());
      var file = createFile(repoDir, relativePath, "# TODO\n");
      commit(git, relativePath);
      editFile(repoDir, relativePath, "# TODO changed\n");
      var workspace = start(harness, newClient(harness, repoDir, List.of(clientFile(repoDir, file))));

      var issuesByFile = analyzeChangedFiles(workspace);

      assertThat(issuesByFile).containsOnlyKeys(file.toUri());
    }
  }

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

  @SonarLintTest
  void it_should_not_analyze_anything_outside_a_git_repository(SonarLintTestHarness harness, @TempDir Path baseDir) {
    var file = createFile(baseDir, "file.py", "# TODO\n");
    var client = newClient(harness, baseDir, List.of(clientFile(baseDir, file)));
    var workspace = start(harness, client);

    workspace.backend().getAnalysisService().analyzeVCSChangedFiles(new AnalyzeVCSChangedFilesParams(CONFIG_SCOPE_ID)).join();

    await().during(1, TimeUnit.SECONDS).untilAsserted(() -> assertThat(client.getRaisedIssuesForScopeId(CONFIG_SCOPE_ID)).isEmpty());
  }

  /**
   * Windows cannot check out a file named after a device, but a repository can still contain one (SLCORE-2501). The commit is
   * written with low-level commands, as JGit refuses to stage such a name on Windows.
   */
  @SonarLintTest
  void it_should_not_fail_when_the_repository_contains_a_windows_reserved_name(SonarLintTestHarness harness, @TempDir Path repoDir)
    throws IOException, GitAPIException {
    try (var git = createRepository(repoDir)) {
      var file = createFile(repoDir, "file.py", "# TODO\n");
      commit(git, "file.py");
      commitWindowsReservedName(git);
      editFile(repoDir, "file.py", "# TODO changed\n");
      var client = newClient(harness, repoDir, List.of(clientFile(repoDir, file)));
      var workspace = start(harness, client);

      var issuesByFile = analyzeChangedFiles(workspace);

      if (SystemUtils.IS_OS_WINDOWS) {
        // SLCORE-2914: JGit cannot give the status of such a repository on Windows, so no changed file is found
        assertThat(issuesByFile).isEmpty();
        assertThat(client.getLogMessages()).anyMatch(message -> message.startsWith("Git repository access error"));
        // the backend remains usable
        assertThat(workspace.analyzeAllIssues(file.toUri())).hasSize(1);
      } else {
        assertThat(issuesByFile).containsOnlyKeys(file.toUri());
        assertThat(issuesByFile.get(file.toUri())).hasSize(1);
      }
    }
  }

  @SonarLintTest
  void it_should_not_keep_git_files_locked(SonarLintTestHarness harness, @TempDir Path repoDir) throws IOException, GitAPIException {
    var files = new ArrayList<Path>();
    // from 10 files, blame is done with JGit, in this process
    for (var i = 0; i < 10; i++) {
      files.add(createFile(repoDir, "file" + i + ".py", "# TODO\n"));
    }
    try (var git = createRepository(repoDir)) {
      commit(git, ".");
      // pack files are the ones which stay open when a repository is not closed
      git.gc().call();
      files.forEach(file -> editFile(repoDir, file.getFileName().toString(), "# TODO changed\n"));
      // closing the Git instance is not enough to release the repository
      git.getRepository().close();
    }
    var client = newClient(harness, repoDir, files.stream().map(file -> clientFile(repoDir, file)).toList());
    var workspace = start(harness, client);
    assertThat(analyzeChangedFiles(workspace)).hasSize(10);
    assertThat(client.getLogMessages()).contains("Falling back to JGit");

    // only Linux can list the open files, while only Windows prevents deleting them (SLCORE-2038)
    assertThat(openFilesUnder(repoDir.resolve(".git"))).isEmpty();
    FileUtils.deleteDirectory(repoDir.resolve(".git").toFile());
    assertThat(repoDir.resolve(".git")).doesNotExist();
  }

  private static List<Path> openFilesUnder(Path folder) throws IOException {
    var descriptors = Path.of("/proc/self/fd");
    if (!Files.isDirectory(descriptors)) {
      return List.of();
    }
    var realFolder = folder.toRealPath();
    try (var links = Files.list(descriptors)) {
      return links.map(VcsChangedFilesAnalysisIntegrationTests::target)
        .filter(target -> target != null && target.startsWith(realFolder))
        .toList();
    }
  }

  private static Path target(Path link) {
    try {
      return Files.readSymbolicLink(link);
    } catch (IOException e) {
      // the descriptor was closed since it was listed
      return null;
    }
  }

  /**
   * Adds a tracked file under an {@code aux} folder. JGit refuses to create such an entry on Windows, so it is staged under a
   * placeholder of the same length, which is then renamed directly in the index file.
   */
  private static void commitWindowsReservedName(Git git) throws IOException, GitAPIException {
    var repository = git.getRepository();
    var index = repository.lockDirCache();
    try (var inserter = repository.newObjectInserter()) {
      var entry = new DirCacheEntry("a__/file.py");
      entry.setFileMode(FileMode.REGULAR_FILE);
      entry.setObjectId(inserter.insert(Constants.OBJ_BLOB, "# reserved\n".getBytes(StandardCharsets.UTF_8)));
      inserter.flush();
      var builder = index.builder();
      for (var i = 0; i < index.getEntryCount(); i++) {
        builder.add(index.getEntry(i));
      }
      builder.add(entry);
      builder.commit();
    }
    git.commit().setMessage("Add a reserved name").call();
    renameInIndex(repository.getIndexFile().toPath(), "a__/", "aux/");
  }

  private static void renameInIndex(Path indexFile, String from, String to) throws IOException {
    var content = new String(Files.readAllBytes(indexFile), StandardCharsets.ISO_8859_1);
    // the index ends with the SHA-1 of what precedes it
    var body = content.substring(0, content.length() - Constants.OBJECT_ID_LENGTH).replace(from, to).getBytes(StandardCharsets.ISO_8859_1);
    var digest = Constants.newMessageDigest();
    var updated = Arrays.copyOf(body, body.length + Constants.OBJECT_ID_LENGTH);
    System.arraycopy(digest.digest(body), 0, updated, body.length, Constants.OBJECT_ID_LENGTH);
    Files.write(indexFile, updated);
  }

  private static ClientFileDto clientFile(Path baseDir, Path file) {
    return TrackedAnalysisWorkspace.clientFileDto(CONFIG_SCOPE_ID, baseDir, file);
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

  private static Map<URI, List<RaisedIssueDto>> analyzeChangedFiles(TrackedAnalysisWorkspace workspace) {
    var response = workspace.backend().getAnalysisService().analyzeVCSChangedFiles(new AnalyzeVCSChangedFilesParams(CONFIG_SCOPE_ID)).join();
    // longer than the default timeout: the first analysis also loads the plugin, which can be slow on CI
    return workspace.getPublishedIssues(response.getAnalysisId(), 30_000);
  }

}

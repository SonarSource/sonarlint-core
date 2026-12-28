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
package integrationtest.file;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.junit.jupiter.api.io.TempDir;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.file.GetFilesStatusParams;
import org.sonarsource.sonarlint.core.rpc.protocol.common.ClientFileDto;
import org.sonarsource.sonarlint.core.test.utils.junit5.SonarLintTest;
import org.sonarsource.sonarlint.core.test.utils.junit5.SonarLintTestHarness;

import static org.assertj.core.api.Assertions.assertThat;
import static org.sonarsource.sonarlint.core.commons.testutils.GitUtils.commit;
import static org.sonarsource.sonarlint.core.commons.testutils.GitUtils.createRepository;
import static utils.AnalysisUtils.createFile;

class GitIgnoreIntegrationTests {

  private static final String CONFIG_SCOPE_ID = "CONFIG_SCOPE_ID";

  @SonarLintTest
  void it_should_exclude_ignored_files(SonarLintTestHarness harness, @TempDir Path baseDir) throws IOException, GitAPIException {
    createRepository(baseDir).close();
    createFile(baseDir, ".gitignore", "ignored.py\n*.log\n");

    var excluded = excludedFiles(harness, baseDir, "kept.py", "ignored.py", "folder/ignored.py", "folder/trace.log", "Sönar.py", "Sönar.log");

    assertThat(excluded).containsExactlyInAnyOrder("ignored.py", "folder/ignored.py", "folder/trace.log", "Sönar.log");
  }

  @SonarLintTest
  void it_should_apply_directory_and_negation_rules(SonarLintTestHarness harness, @TempDir Path baseDir) throws IOException, GitAPIException {
    createRepository(baseDir).close();
    createFile(baseDir, ".gitignore", "app/\n!frontend/app/\n");

    var excluded = excludedFiles(harness, baseDir, "main.py", "app/main.py", "frontend/app/main.py");

    assertThat(excluded).containsExactly("app/main.py");
  }

  @SonarLintTest
  void it_should_apply_rules_to_awkward_paths(SonarLintTestHarness harness, @TempDir Path baseDir) throws IOException, GitAPIException {
    createRepository(baseDir).close();
    createFile(baseDir, ".gitignore", "my folder/\nc++/\nrépertoire/\n");

    var excluded = excludedFiles(harness, baseDir, "kept.py", "my folder/a.py", "c++/main+1.py", "répertoire/fïchier_日本.py");

    assertThat(excluded).containsExactlyInAnyOrder("my folder/a.py", "c++/main+1.py", "répertoire/fïchier_日本.py");
  }

  @SonarLintTest
  void it_should_not_exclude_anything_without_a_gitignore_file(SonarLintTestHarness harness, @TempDir Path baseDir) throws IOException, GitAPIException {
    createRepository(baseDir).close();
    Files.delete(baseDir.resolve(".gitignore"));

    var excluded = excludedFiles(harness, baseDir, "main.py", "folder/other.py");

    assertThat(excluded).isEmpty();
  }

  @SonarLintTest
  void it_should_ignore_the_gitignore_file_outside_a_git_repository(SonarLintTestHarness harness, @TempDir Path baseDir) {
    createFile(baseDir, ".gitignore", "*.py\n");

    var excluded = excludedFiles(harness, baseDir, "main.py");

    assertThat(excluded).isEmpty();
  }

  @SonarLintTest
  void it_should_apply_the_repository_gitignore_to_a_project_sub_folder(SonarLintTestHarness harness, @TempDir Path repoDir) throws IOException, GitAPIException {
    createRepository(repoDir).close();
    createFile(repoDir, ".gitignore", "*.js\n");
    var baseDir = Files.createDirectory(repoDir.resolve("project"));

    var excluded = excludedFiles(harness, baseDir, "main.py", "frontend/app.js");

    assertThat(excluded).containsExactly("frontend/app.js");
  }

  @SonarLintTest
  void it_should_apply_the_committed_gitignore_of_a_bare_repository(SonarLintTestHarness harness, @TempDir Path tmp) throws IOException, GitAPIException {
    var workTree = Files.createDirectory(tmp.resolve("work-tree"));
    var bareRepository = tmp.resolve("bare.git");
    try (var git = createRepository(workTree)) {
      createFile(workTree, ".gitignore", "*.log\n");
      commit(git, ".gitignore");
      Git.cloneRepository().setBare(true).setURI(workTree.toUri().toString()).setDirectory(bareRepository.toFile()).call().close();
    }

    var excluded = excludedFiles(harness, bareRepository, "main.py", "trace.log");

    assertThat(excluded).containsExactly("trace.log");
  }

  @SonarLintTest
  void it_should_apply_nested_gitignore_rules_to_deeper_files(SonarLintTestHarness harness, @TempDir Path baseDir) throws IOException, GitAPIException {
    createRepository(baseDir).close();
    Files.createDirectory(baseDir.resolve("folder"));
    createFile(baseDir, "folder/.gitignore", "*.log\nsub/*.py\n");

    var excluded = excludedFiles(harness, baseDir,
      "folder/file.log", "folder/nested/file.log", "folder/sub/a.py", "folder/sub/deep/a.py", "folder/nested/sub/a.py");

    // a pattern without a slash matches at any depth, one with a slash is relative to the folder of its ignore file
    assertThat(excluded).containsExactly("folder/file.log", "folder/nested/file.log", "folder/sub/a.py");
  }

  @SonarLintTest
  void it_should_apply_rules_relative_to_the_repository_root_in_a_project_sub_folder(SonarLintTestHarness harness, @TempDir Path repoDir)
    throws IOException, GitAPIException {
    createRepository(repoDir).close();
    createFile(repoDir, ".gitignore", "project/generated/\n");
    var baseDir = Files.createDirectory(repoDir.resolve("project"));

    var excluded = excludedFiles(harness, baseDir, "main.py", "generated/code.py");

    assertThat(excluded).containsExactly("generated/code.py");
  }

  @SonarLintTest
  void it_should_apply_nested_gitignore_files(SonarLintTestHarness harness, @TempDir Path baseDir) throws IOException, GitAPIException {
    createRepository(baseDir).close();
    Files.createDirectory(baseDir.resolve("folder"));
    createFile(baseDir, "folder/.gitignore", "ignored.py\n");

    var excluded = excludedFiles(harness, baseDir, "folder/kept.py", "folder/ignored.py");

    assertThat(excluded).containsExactly("folder/ignored.py");
  }

  @SonarLintTest
  void it_should_give_priority_to_the_closest_gitignore_file(SonarLintTestHarness harness, @TempDir Path baseDir) throws IOException, GitAPIException {
    createRepository(baseDir).close();
    createFile(baseDir, ".gitignore", "*.log\nbuild/\n");
    Files.createDirectory(baseDir.resolve("folder"));
    createFile(baseDir, "folder/.gitignore", "!kept.log\n");
    Files.createDirectory(baseDir.resolve("build"));
    createFile(baseDir, "build/.gitignore", "!kept.py\n");

    var excluded = excludedFiles(harness, baseDir, "trace.log", "folder/kept.log", "folder/other.log", "build/kept.py");

    // nothing can be included again below an ignored directory
    assertThat(excluded).containsExactlyInAnyOrder("trace.log", "folder/other.log", "build/kept.py");
  }

  @SonarLintTest
  void it_should_analyze_the_files_of_a_project_located_in_an_ignored_folder(SonarLintTestHarness harness, @TempDir Path repoDir)
    throws IOException, GitAPIException {
    createRepository(repoDir).close();
    createFile(repoDir, ".gitignore", "projects/\n*.log\n");
    var baseDir = Files.createDirectories(repoDir.resolve("projects/my-project"));

    var excluded = excludedFiles(harness, baseDir, "main.py", "folder/other.py", "trace.log");

    assertThat(excluded).containsExactly("trace.log");
  }

  private static List<String> excludedFiles(SonarLintTestHarness harness, Path baseDir, String... relativePaths) {
    var files = Arrays.stream(relativePaths)
      .map(relativePath -> {
        var path = baseDir.resolve(relativePath);
        return new ClientFileDto(path.toUri(), Path.of(relativePath), CONFIG_SCOPE_ID, false, null, path, "", null, true);
      })
      .toList();
    var client = harness.newFakeClient().withInitialFs(CONFIG_SCOPE_ID, baseDir, files).build();
    var backend = harness.newBackend()
      .withUnboundConfigScope(CONFIG_SCOPE_ID)
      .start(client);
    List<URI> uris = files.stream().map(ClientFileDto::getUri).toList();

    var statuses = backend.getFileService().getFilesStatus(new GetFilesStatusParams(Map.of(CONFIG_SCOPE_ID, uris))).join().getFileStatuses();

    return files.stream()
      .filter(file -> statuses.get(file.getUri()).isExcluded())
      .map(file -> file.getIdeRelativePath().toString().replace('\\', '/'))
      .toList();
  }

}

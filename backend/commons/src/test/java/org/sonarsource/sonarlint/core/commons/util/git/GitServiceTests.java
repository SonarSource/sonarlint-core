/*
 * SonarLint Core - Commons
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
package org.sonarsource.sonarlint.core.commons.util.git;

import java.io.File;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.apache.commons.io.FileUtils;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.eclipse.jgit.transport.URIish;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.sonarsource.sonarlint.core.commons.LogTestStartAndEnd;
import org.sonarsource.sonarlint.core.commons.log.LogOutput;
import org.sonarsource.sonarlint.core.commons.log.SonarLintLogTester;

import static java.util.function.Predicate.not;
import static org.assertj.core.api.Assertions.assertThat;
import static org.eclipse.jgit.util.FileUtils.RECURSIVE;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.sonarsource.sonarlint.core.commons.testutils.GitUtils.commit;
import static org.sonarsource.sonarlint.core.commons.testutils.GitUtils.createFile;
import static org.sonarsource.sonarlint.core.commons.testutils.GitUtils.createRepository;
import static org.sonarsource.sonarlint.core.commons.util.git.GitService.blameWithGitFilesBlameLibrary;
import static org.sonarsource.sonarlint.core.commons.util.git.GitService.getVCSChangedFiles;

@ExtendWith(LogTestStartAndEnd.class)
class GitServiceTests {

  @RegisterExtension
  private static final SonarLintLogTester logTester = new SonarLintLogTester();
  private static Path bareRepoPath;
  private static Path workingRepoPath;
  @TempDir
  private Path projectDirPath;
  private Git git;

  @BeforeAll
  static void beforeAll() throws GitAPIException, IOException {
    setUpBareRepo(Map.of(
      ".gitignore", "*.log\n*.tmp\n",
      "fileA", "lineA1\nlineA2\n",
      "fileB", "lineB1\nlineB2\n"
    ));
  }

  @AfterAll
  static void afterAll() {
    try {
      FileUtils.forceDelete(bareRepoPath.toFile());
      FileUtils.forceDelete(workingRepoPath.toFile());
    } catch (Exception ignored) {
      //It throws an exception in windows
    }
  }

  private static void setUpBareRepo(Map<String, String> filePathContentMap) throws IOException, GitAPIException {
    bareRepoPath = Files.createTempDirectory("bare-repo");
    workingRepoPath = Files.createTempDirectory("working-repo");
    // Initialize a bare repository
    try (var ignored = Git.init().setBare(true).setDirectory(bareRepoPath.toFile()).call()) {
      // Initialize a working directory repository
      try (var workingGit = Git.init().setDirectory(workingRepoPath.toFile()).call()) {
        // Create a .gitignore file in the working directory
        for (var filePath : filePathContentMap.keySet()) {
          var gitignoreFile = new File(workingRepoPath.toFile(), filePath);
          Files.writeString(gitignoreFile.toPath(), filePathContentMap.get(filePath));

          // Stage and commit the .gitignore file
          workingGit.add().addFilepattern(filePath).call();
          workingGit.commit().setMessage("Add " + filePath).call();
        }

        // Add the bare repository as a remote and push the commit
        workingGit.remoteAdd()
          .setName("origin")
          .setUri(new URIish(bareRepoPath.toUri().toString()))
          .call();
        workingGit.push().setRemote("origin").call();
      } catch (Exception e) {
        throw new RuntimeException(e);
      }
    }
  }

  @BeforeEach
  void prepare() throws Exception {
    git = createRepository(projectDirPath);
  }

  @AfterEach
  void cleanup() throws IOException {
    org.eclipse.jgit.util.FileUtils.delete(projectDirPath.toFile(), RECURSIVE);
  }

  @Test
  void should_read_the_committed_blob_of_a_symlink_without_following_it() throws IOException, GitAPIException {
    createFile(projectDirPath, "src/target.py", "target");
    var link = createSymlink(projectDirPath.toRealPath().resolve("src/link.py"), Path.of("target.py"));
    commit(git, "src/target.py", "src/link.py");

    assertThat(GitService.getCommittedBlobId(link)).isEqualTo(git.getRepository().resolve("HEAD:src/link.py").name());
  }

  @Test
  void should_read_the_committed_blob_through_a_directory_symlink() throws IOException, GitAPIException {
    createFile(projectDirPath, "src/file.py", "tracked");
    commit(git, "src/file.py");
    var alias = createSymlink(projectDirPath.resolve("alias"), projectDirPath.resolve("src"));

    assertThat(GitService.getCommittedBlobId(alias.resolve("file.py"))).isEqualTo(git.getRepository().resolve("HEAD:src/file.py").name());
  }

  private static Path createSymlink(Path link, Path target) throws IOException {
    try {
      return Files.createSymbolicLink(link, target);
    } catch (FileSystemException e) {
      assumeFalse(OS.WINDOWS.isCurrentOs(), "Creating symlinks requires Windows privileges");
      throw e;
    }
  }

  @Test
  void should_read_the_committed_blob_after_deleting_the_file_and_its_directory() throws IOException, GitAPIException {
    createFile(projectDirPath, "src/file.py", "tracked");
    commit(git, "src/file.py");
    var file = projectDirPath.toRealPath().resolve("src/file.py");
    var blobId = git.getRepository().resolve("HEAD:src/file.py").name();

    Files.delete(file);
    assertThat(GitService.getCommittedBlobId(file)).isEqualTo(blobId);

    Files.delete(file.getParent());
    assertThat(GitService.getCommittedBlobId(file)).isEqualTo(blobId);
  }

  @Test
  void should_batch_blobs_from_their_own_repositories(@TempDir Path outsideRepo) throws IOException, GitAPIException {
    createFile(projectDirPath, "parent.py", "parent");
    createFile(projectDirPath, "nested/tracked.py", "parent copy");
    createFile(projectDirPath, "nested/untracked.py", "parent copy");
    commit(git, "parent.py", "nested/tracked.py", "nested/untracked.py");
    var nested = projectDirPath.resolve("nested");
    try (var nestedGit = createRepository(nested)) {
      createFile(nested, "tracked.py", "nested copy");
      commit(nestedGit, "tracked.py");
      createFile(outsideRepo, "outside.py", "outside");

      var parentFile = projectDirPath.resolve("parent.py");
      var nestedFile = nested.resolve("tracked.py");
      var blobs = GitService.getCommittedBlobIds(List.of(parentFile, nestedFile, nested.resolve("untracked.py"), outsideRepo.resolve("outside.py")));

      assertThat(blobs).containsExactlyInAnyOrderEntriesOf(Map.of(
        parentFile, git.getRepository().resolve("HEAD:parent.py").name(),
        nestedFile, nestedGit.getRepository().resolve("HEAD:tracked.py").name()));
    }
  }

  @Test
  void should_keep_blobs_from_other_repositories_when_one_head_is_unreadable(@TempDir Path brokenWorkTree) throws IOException, GitAPIException {
    createFile(projectDirPath, "tracked.py", "valid");
    commit(git, "tracked.py");
    try (var broken = createRepository(brokenWorkTree)) {
      createFile(brokenWorkTree, "tracked.py", "broken");
      commit(broken, "tracked.py");
      Files.writeString(broken.getRepository().getDirectory().toPath().resolve("HEAD"), "1111111111111111111111111111111111111111\n");

      var validFile = projectDirPath.resolve("tracked.py");
      var blobs = GitService.getCommittedBlobIds(List.of(brokenWorkTree.resolve("tracked.py"), validFile));

      assertThat(blobs).containsExactlyEntriesOf(Map.of(validFile, git.getRepository().resolve("HEAD:tracked.py").name()));
    }
  }

  @Test
  void should_return_no_blob_when_head_has_no_commit(@TempDir Path workTree) throws IOException, GitAPIException {
    try (var emptyRepo = Git.init().setDirectory(workTree.toFile()).call()) {
      createFile(workTree, "staged.py", "staged");
      emptyRepo.add().addFilepattern("staged.py").call();

      assertThat(GitService.getCommittedBlobId(workTree.resolve("staged.py"))).isNull();
    }
  }

  @Test
  void should_keep_blobs_from_the_same_repository_when_one_file_tree_is_unreadable() throws IOException, GitAPIException {
    createFile(projectDirPath, "broken/tracked.py", "broken");
    createFile(projectDirPath, "valid.py", "valid");
    commit(git, "broken/tracked.py", "valid.py");
    var repository = git.getRepository();
    var brokenTreeId = repository.resolve("HEAD:broken").name();
    var brokenTree = repository.getDirectory().toPath().resolve("objects").resolve(brokenTreeId.substring(0, 2)).resolve(brokenTreeId.substring(2));
    assertThat(brokenTree.toFile().setWritable(true)).isTrue();
    Files.delete(brokenTree);

    var brokenFile = projectDirPath.resolve("broken/tracked.py");
    var validFile = projectDirPath.resolve("valid.py");
    var blobs = GitService.getCommittedBlobIds(List.of(brokenFile, validFile));

    assertThat(blobs).containsExactlyEntriesOf(Map.of(validFile, repository.resolve("HEAD:valid.py").name()));
    assertThat(logTester.logs(LogOutput.Level.DEBUG)).anySatisfy(message -> assertThat(message).contains("Unable to read the committed blob for", brokenFile.toString()));
  }

  @Test
  void it_should_fallback_to_jgit_blame() throws IOException, GitAPIException {
    createFile(projectDirPath, "fileA", "line1", "line2", "line3");
    var c1 = commit(git, "fileA");

    var locator = mock(NativeGitLocator.class);
    when(locator.getNativeGitExecutable()).thenReturn(Optional.empty());
    var service = new GitService(locator);
    var sonarLintBlameResult = service.getBlameResult(projectDirPath, Set.of(Path.of("fileA")), Set.of(Path.of("fileA").toUri()), null, Instant.now());
    assertThat(IntStream.of(1, 2, 3)
      .mapToObj(lineNumber -> sonarLintBlameResult.getLatestChangeDateForLinesInFile(Path.of("fileA"), List.of(lineNumber))))
      .map(Optional::get)
      .allMatch(date -> date.equals(c1));
  }

  @Test
  void it_should_return_empty_list_if_base_dir_not_resolved() {
    assertThat(getVCSChangedFiles(null)).isEmpty();
  }

  @Test
  void should_continue_normally_with_null_basedir() {
    var sonarLintGitIgnore = GitService.createSonarLintGitIgnore(null);

    assertThat(sonarLintGitIgnore.isIgnored(Path.of("file/path"))).isFalse();
  }

  @Test
  void should_not_read_git_ignore_on_bare_repo_with_no_commit(@TempDir Path bareRepoNoCommitPath) throws GitAPIException {
    try (var ignored = Git.init().setBare(true).setDirectory(bareRepoNoCommitPath.toFile()).call()) {
      var sonarLintGitIgnore = GitService.createSonarLintGitIgnore(bareRepoNoCommitPath);

      assertThat(sonarLintGitIgnore.isIgnored(Path.of("Sonar.txt"))).isFalse();
      assertThat(sonarLintGitIgnore.isIgnored(Path.of("Sonar.log"))).isFalse();
    }
  }

  @Test
  void git_blame_works_for_bare_repos_too() {
    var sonarLintBlameResult = blameWithGitFilesBlameLibrary(bareRepoPath, Stream.of("fileA", "fileB").map(Path::of).collect(Collectors.toSet()), null);

    assertThat(sonarLintBlameResult.getLatestChangeDateForLinesInFile(Path.of("fileA"), List.of(1, 2))).isPresent();
    assertThat(sonarLintBlameResult.getLatestChangeDateForLinesInFile(Path.of("fileA"), List.of(3))).isEmpty();
    assertThat(sonarLintBlameResult.getLatestChangeDateForLinesInFile(Path.of("fileB"), List.of(1, 2))).isPresent();
    assertThat(sonarLintBlameResult.getLatestChangeDateForLinesInFile(Path.of("fileB"), List.of(3))).isEmpty();
  }

  @Test
  void it_should_return_null_when_no_origin_remote() {
    var retrievedUrl = GitService.getRemoteUrl(projectDirPath);

    assertThat(retrievedUrl).isNull();
  }

  @Test
  void it_should_return_null_for_null_base_dir() {
    var retrievedUrl = GitService.getRemoteUrl(null);

    assertThat(retrievedUrl).isNull();
  }

  @Test
  void it_should_return_null_for_non_git_directory(@TempDir Path nonGitDir) {
    var retrievedUrl = GitService.getRemoteUrl(nonGitDir);

    assertThat(retrievedUrl).isNull();
    assertThat(logTester.logs(LogOutput.Level.INFO))
      .anyMatch(s -> s.contains("Git repository not found for"));
  }

  @Test
  void it_should_return_null_when_config_access_fails() throws GitAPIException, URISyntaxException, IOException {
    var remoteUrl = "https://github.com/org/project.git";
    git.remoteAdd()
      .setName("origin")
      .setUri(new URIish(remoteUrl))
      .call();

    var gitConfigFile = projectDirPath.resolve(".git").resolve("config");
    Files.write(gitConfigFile, "invalid config content".getBytes());

    var retrievedUrl = GitService.getRemoteUrl(projectDirPath);

    assertThat(retrievedUrl).isNull();
    assertThat(logTester.logs(LogOutput.Level.DEBUG))
      .anyMatch(s -> s.contains("Error retrieving remote URL for"));
  }

  @ParameterizedTest
  @ValueSource(strings = {
    "https://github.com/myorg/myproj.git",
    "git@github.com:myorg/myproj.git",
    "https://github.com//myorg/myproj.git"
  })
  void it_should_resolve_github_organization_from_remote_url(String remoteUrl) throws GitAPIException, URISyntaxException {
    git.remoteAdd().setName("origin").setUri(new URIish(remoteUrl)).call();

    assertThat(GitService.resolveGithubOrganization(projectDirPath, Map.of())).isEqualTo("myorg");
  }

  @Test
  void it_should_not_fall_back_to_env_when_remote_is_configured_but_not_github() throws GitAPIException, URISyntaxException {
    git.remoteAdd().setName("origin").setUri(new URIish("https://gitlab.com/myorg/myproj.git")).call();

    assertThat(GitService.resolveGithubOrganization(projectDirPath, Map.of("GITHUB_REPOSITORY_OWNER", "envorg"))).isNull();
  }

  @Test
  void it_should_resolve_github_organization_from_env_when_no_remote_configured() {
    assertThat(GitService.resolveGithubOrganization(projectDirPath, Map.of("GITHUB_REPOSITORY_OWNER", "envorg"))).isEqualTo("envorg");
  }

  @Test
  void it_should_resolve_github_organization_from_env_when_server_url_is_public_github() {
    var env = Map.of("GITHUB_REPOSITORY_OWNER", "envorg", "GITHUB_SERVER_URL", "https://github.com");

    assertThat(GitService.resolveGithubOrganization(projectDirPath, env)).isEqualTo("envorg");
  }

  @Test
  void it_should_not_resolve_github_organization_from_env_when_server_url_is_github_enterprise() {
    var env = Map.of("GITHUB_REPOSITORY_OWNER", "envorg", "GITHUB_SERVER_URL", "https://github.acme.com");

    assertThat(GitService.resolveGithubOrganization(projectDirPath, env)).isNull();
  }

  @Test
  void it_should_not_resolve_github_organization_when_no_remote_and_no_env() {
    assertThat(GitService.resolveGithubOrganization(projectDirPath, Map.of())).isNull();
  }

}

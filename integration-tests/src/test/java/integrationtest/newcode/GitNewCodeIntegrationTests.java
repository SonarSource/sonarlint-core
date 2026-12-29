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
package integrationtest.newcode;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.apache.commons.io.FileUtils;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.sonarsource.sonarlint.core.rpc.protocol.client.issue.RaisedIssueDto;
import org.sonarsource.sonarlint.core.rpc.protocol.common.ClientFileDto;
import org.sonarsource.sonarlint.core.rpc.protocol.common.Language;
import org.sonarsource.sonarlint.core.test.utils.SonarLintBackendFixture;
import org.sonarsource.sonarlint.core.test.utils.junit5.SonarLintTest;
import org.sonarsource.sonarlint.core.test.utils.junit5.SonarLintTestHarness;
import utils.TestPlugin;
import utils.TrackedAnalysisWorkspace;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.sonarsource.sonarlint.core.commons.testutils.GitUtils.commit;
import static org.sonarsource.sonarlint.core.commons.testutils.GitUtils.createRepository;
import static utils.AnalysisUtils.createFile;
import static utils.AnalysisUtils.editFile;

class GitNewCodeIntegrationTests {

  private static final String CONFIG_SCOPE_ID = "CONFIG_SCOPE_ID";
  private static final Instant OLD_COMMIT_DATE = Instant.now().minus(100, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS);
  private static final Instant RECENT_COMMIT_DATE = Instant.now().minus(5, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS);

  /**
   * The backend blames with the installed Git for a few files, and with JGit from 10 files onwards.
   */
  enum BlameEngine {
    NATIVE_GIT(1, "Using native git blame", "Command failed with code"),
    JGIT(10, "Falling back to JGit", "Cannot access blame info for " + CONFIG_SCOPE_ID);

    private final int analyzedFilesCount;
    private final String expectedLog;
    private final String expectedFailureLog;

    BlameEngine(int analyzedFilesCount, String expectedLog, String expectedFailureLog) {
      this.analyzedFilesCount = analyzedFilesCount;
      this.expectedLog = expectedLog;
      this.expectedFailureLog = expectedFailureLog;
    }
  }

  @ParameterizedTest
  @ExtendWith(SonarLintTestHarness.class)
  @EnumSource(BlameEngine.class)
  void it_should_date_each_issue_from_the_last_change_of_its_line(BlameEngine engine, SonarLintTestHarness harness, @TempDir Path repoDir)
    throws IOException, GitAPIException {
    try (var git = createRepository(repoDir)) {
      var files = createFiles(repoDir, engine.analyzedFilesCount, "# TODO old\n");
      commit(git, OLD_COMMIT_DATE, ".");
      var file = files.get(0);
      editFile(repoDir, "file0.py", "# TODO old\n# TODO recent\n");
      commit(git, RECENT_COMMIT_DATE, "file0.py");
      editFile(repoDir, "file0.py", "# TODO old\n# TODO recent\n# TODO uncommitted\n");
      var client = newClient(harness, repoDir, files);
      var workspace = start(harness, client);
      var analysisStart = Instant.now().truncatedTo(ChronoUnit.SECONDS);

      var issues = analyze(workspace, files).get(file.toUri());

      assertThat(issues)
        .extracting(issue -> issue.getTextRange().getStartLine(), RaisedIssueDto::isOnNewCode)
        .containsExactlyInAnyOrder(tuple(1, false), tuple(2, true), tuple(3, true));
      assertThat(issueAtLine(issues, 1).getIntroductionDate()).isEqualTo(OLD_COMMIT_DATE);
      assertThat(issueAtLine(issues, 2).getIntroductionDate()).isEqualTo(RECENT_COMMIT_DATE);
      assertThat(issueAtLine(issues, 3).getIntroductionDate()).isAfterOrEqualTo(analysisStart);
      assertThat(client.getLogMessages()).contains(engine.expectedLog);
    }
  }

  @ParameterizedTest
  @ExtendWith(SonarLintTestHarness.class)
  @ValueSource(strings = {"dir with spaces/my file.py", "c++/main+1.py", "répertoire/fïchier_日本.py"})
  void it_should_blame_files_with_awkward_paths(String relativePath, SonarLintTestHarness harness, @TempDir Path repoDir)
    throws IOException, GitAPIException {
    try (var git = createRepository(repoDir)) {
      Files.createDirectories(repoDir.resolve(relativePath).getParent());
      var file = createFile(repoDir, relativePath, "# TODO old\n");
      commit(git, OLD_COMMIT_DATE, relativePath);
      var workspace = start(harness, newClient(harness, repoDir, List.of(file)));

      var issue = workspace.analyzeSingleIssue(file.toUri());

      assertThat(issue.getIntroductionDate()).isEqualTo(OLD_COMMIT_DATE);
    }
  }

  @SonarLintTest
  void it_should_blame_a_file_whose_uri_has_an_encoded_plus(SonarLintTestHarness harness, @TempDir Path repoDir) throws IOException, GitAPIException {
    try (var git = createRepository(repoDir)) {
      Files.createDirectories(repoDir.resolve("c++"));
      var file = createFile(repoDir, "c++/main.py", "# TODO old\n");
      commit(git, OLD_COMMIT_DATE, "c++/main.py");
      // Path.toUri() leaves '+' as is, while some clients percent-encode it
      var encodedUri = URI.create(file.toUri().toString().replace("+", "%2B"));
      var client = harness.newFakeClient()
        .withInitialFs(CONFIG_SCOPE_ID, repoDir,
          List.of(new ClientFileDto(encodedUri, repoDir.relativize(file), CONFIG_SCOPE_ID, false, null, file, null, null, true)))
        .build();
      var workspace = start(harness, client);

      var issue = workspace.analyzeSingleIssue(encodedUri);

      assertThat(issue.getIntroductionDate()).isEqualTo(OLD_COMMIT_DATE);
    }
  }

  @ParameterizedTest
  @ExtendWith(SonarLintTestHarness.class)
  @EnumSource(BlameEngine.class)
  void it_should_blame_files_when_the_project_is_a_sub_folder_of_the_repository(BlameEngine engine, SonarLintTestHarness harness, @TempDir Path repoDir)
    throws IOException, GitAPIException {
    try (var git = createRepository(repoDir)) {
      var baseDir = Files.createDirectories(repoDir.resolve("project"));
      var files = createFiles(baseDir, engine.analyzedFilesCount, "# TODO old\n");
      commit(git, OLD_COMMIT_DATE, ".");
      var client = newClient(harness, baseDir, files);
      var workspace = start(harness, client);

      var issues = analyze(workspace, files).get(files.get(0).toUri());

      assertThat(issues).extracting(RaisedIssueDto::getIntroductionDate).containsExactly(OLD_COMMIT_DATE);
      assertThat(client.getLogMessages()).contains(engine.expectedLog);
    }
  }

  @ParameterizedTest
  @ExtendWith(SonarLintTestHarness.class)
  @EnumSource(BlameEngine.class)
  void it_should_date_issues_from_detection_when_the_repository_has_no_commit(BlameEngine engine, SonarLintTestHarness harness, @TempDir Path repoDir)
    throws GitAPIException {
    try (var ignored = Git.init().setDirectory(repoDir.toFile()).call()) {
      var files = createFiles(repoDir, engine.analyzedFilesCount, "# TODO new\n");
      var client = newClient(harness, repoDir, files);
      var workspace = start(harness, client);
      var analysisStart = Instant.now().truncatedTo(ChronoUnit.SECONDS);

      var issues = analyze(workspace, files).get(files.get(0).toUri());

      assertThat(issues).singleElement().satisfies(issue -> assertThat(issue.getIntroductionDate()).isAfterOrEqualTo(analysisStart));
      assertThat(client.getLogMessages()).contains(engine.expectedLog);
    }
  }

  @ParameterizedTest
  @ExtendWith(SonarLintTestHarness.class)
  @EnumSource(BlameEngine.class)
  void it_should_still_raise_issues_when_blame_fails(BlameEngine engine, SonarLintTestHarness harness, @TempDir Path repoDir)
    throws IOException, GitAPIException {
    try (var git = createRepository(repoDir)) {
      var files = createFiles(repoDir, engine.analyzedFilesCount, "# TODO old\n");
      commit(git, OLD_COMMIT_DATE, ".");
      // the objects folder has to remain, or this would not be seen as a repository anymore
      FileUtils.cleanDirectory(repoDir.resolve(".git/objects").toFile());
      var client = newClient(harness, repoDir, files);
      var workspace = start(harness, client);
      var analysisStart = Instant.now().truncatedTo(ChronoUnit.SECONDS);

      var issues = analyze(workspace, files).get(files.get(0).toUri());

      assertThat(issues).singleElement().satisfies(issue -> assertThat(issue.getIntroductionDate()).isAfterOrEqualTo(analysisStart));
      assertThat(client.getLogMessages()).anyMatch(message -> message.startsWith(engine.expectedFailureLog));
    }
  }

  @ParameterizedTest
  @ExtendWith(SonarLintTestHarness.class)
  @EnumSource(BlameEngine.class)
  void it_should_date_issues_of_an_uncommitted_file_from_detection(BlameEngine engine, SonarLintTestHarness harness, @TempDir Path repoDir)
    throws IOException, GitAPIException {
    try (var git = createRepository(repoDir)) {
      var files = createFiles(repoDir, engine.analyzedFilesCount, "# TODO old\n");
      commit(git, OLD_COMMIT_DATE, ".");
      var newFile = createFile(repoDir, "new_file.py", "# TODO new\n");
      files.add(0, newFile);
      var client = newClient(harness, repoDir, files);
      var workspace = start(harness, client);
      var analysisStart = Instant.now().truncatedTo(ChronoUnit.SECONDS);

      var issues = analyze(workspace, files).get(newFile.toUri());

      assertThat(issues).singleElement().satisfies(issue -> assertThat(issue.getIntroductionDate()).isAfterOrEqualTo(analysisStart));
      assertThat(client.getLogMessages()).contains(engine.expectedLog);
    }
  }

  @ParameterizedTest
  @ExtendWith(SonarLintTestHarness.class)
  @EnumSource(BlameEngine.class)
  void it_should_blame_the_unsaved_content_of_the_editor(BlameEngine engine, SonarLintTestHarness harness, @TempDir Path repoDir)
    throws IOException, GitAPIException {
    var testStart = Instant.now();

    var issues = analyzeUnsavedContent(engine, harness, repoDir, StandardCharsets.UTF_8, "# TODO old\n", "# TODO unsaved\n# TODO old\n");

    assertThat(issueAtLine(issues, 1).getIntroductionDate()).isAfter(testStart);
    assertThat(issueAtLine(issues, 2).getIntroductionDate()).isEqualTo(OLD_COMMIT_DATE);
  }

  /**
   * Editors give the content without the byte order mark, while it is part of the committed first line.
   */
  @ParameterizedTest
  @ExtendWith(SonarLintTestHarness.class)
  @EnumSource(BlameEngine.class)
  void it_should_blame_the_unsaved_content_of_a_file_with_a_byte_order_mark(BlameEngine engine, SonarLintTestHarness harness, @TempDir Path repoDir)
    throws IOException, GitAPIException {
    var testStart = Instant.now();

    var issues = analyzeUnsavedContent(engine, harness, repoDir, StandardCharsets.UTF_8, "\uFEFF# TODO old\n", "# TODO old\n# TODO unsaved\n");

    assertThat(issueAtLine(issues, 1).getIntroductionDate()).isEqualTo(OLD_COMMIT_DATE);
    assertThat(issueAtLine(issues, 2).getIntroductionDate()).isAfter(testStart);
  }

  @ParameterizedTest
  @ExtendWith(SonarLintTestHarness.class)
  @EnumSource(BlameEngine.class)
  void it_should_blame_the_unsaved_content_of_a_file_not_encoded_in_utf8(BlameEngine engine, SonarLintTestHarness harness, @TempDir Path repoDir)
    throws IOException, GitAPIException {
    var testStart = Instant.now();

    var issues = analyzeUnsavedContent(engine, harness, repoDir, StandardCharsets.ISO_8859_1, "# TODO déjà vu\n# TODO été\n",
      "# TODO unsaved\n# TODO déjà vu\n# TODO hiver\n# TODO été\n");

    assertThat(issueAtLine(issues, 1).getIntroductionDate()).isAfter(testStart);
    assertThat(issueAtLine(issues, 2).getIntroductionDate()).isEqualTo(OLD_COMMIT_DATE);
    assertThat(issueAtLine(issues, 3).getIntroductionDate()).isAfter(testStart);
    assertThat(issueAtLine(issues, 4).getIntroductionDate()).isEqualTo(OLD_COMMIT_DATE);
  }

  /**
   * Some editors give the content with Unix line endings whatever the ones of the file.
   */
  @ParameterizedTest
  @ExtendWith(SonarLintTestHarness.class)
  @EnumSource(BlameEngine.class)
  void it_should_blame_the_unsaved_content_of_a_file_with_windows_line_endings(BlameEngine engine, SonarLintTestHarness harness, @TempDir Path repoDir)
    throws IOException, GitAPIException {
    var testStart = Instant.now();

    var issues = analyzeUnsavedContent(engine, harness, repoDir, StandardCharsets.UTF_8, "# TODO old\r\n", "# TODO old\n# TODO unsaved\n");

    assertThat(issueAtLine(issues, 1).getIntroductionDate()).isEqualTo(OLD_COMMIT_DATE);
    assertThat(issueAtLine(issues, 2).getIntroductionDate()).isAfter(testStart);
  }

  @SonarLintTest
  void it_should_date_issues_of_a_large_unsaved_file_unknown_to_git_from_detection(SonarLintTestHarness harness, @TempDir Path repoDir)
    throws IOException, GitAPIException {
    try (var git = createRepository(repoDir)) {
      var file = Files.writeString(repoDir.resolve("new_file.py"), "");
      // larger than the buffer of a pipe, so that git exits before having read everything
      var content = "# TODO new\n" + ("# " + "x".repeat(1_000) + "\n").repeat(100);
      var client = harness.newFakeClient()
        .withInitialFs(CONFIG_SCOPE_ID, repoDir,
          List.of(new ClientFileDto(file.toUri(), repoDir.relativize(file), CONFIG_SCOPE_ID, false, null, file, content, null, true)))
        .build();
      var workspace = start(harness, client);
      var testStart = Instant.now();

      var issues = workspace.analyzeAllIssues(file.toUri());

      assertThat(issueAtLine(issues, 1).getIntroductionDate()).isAfter(testStart);
      assertThat(client.getLogMessages()).noneMatch(message -> message.startsWith("Command failed: ["));
    }
  }

  @ParameterizedTest
  @ExtendWith(SonarLintTestHarness.class)
  @EnumSource(BlameEngine.class)
  void it_should_blame_the_unsaved_content_when_the_project_is_a_sub_folder_of_the_repository(BlameEngine engine, SonarLintTestHarness harness,
    @TempDir Path repoDir) throws IOException, GitAPIException {
    try (var git = createRepository(repoDir)) {
      var baseDir = Files.createDirectories(repoDir.resolve("project"));
      var files = new ArrayList<Path>();
      for (var i = 0; i < engine.analyzedFilesCount; i++) {
        files.add(Files.writeString(baseDir.resolve("file" + i + ".py"), "# TODO old\n"));
      }
      commit(git, OLD_COMMIT_DATE, ".");
      var file = files.get(0);
      var dtos = new ArrayList<>(TrackedAnalysisWorkspace.clientFileDtos(CONFIG_SCOPE_ID, baseDir, files.toArray(Path[]::new)));
      dtos.set(0, new ClientFileDto(file.toUri(), baseDir.relativize(file), CONFIG_SCOPE_ID, false, null, file, "# TODO unsaved\n# TODO old\n", null, true));
      var client = harness.newFakeClient().withInitialFs(CONFIG_SCOPE_ID, baseDir, dtos).build();
      var workspace = start(harness, client);
      var testStart = Instant.now();

      var issues = analyze(workspace, files).get(file.toUri());

      assertThat(issueAtLine(issues, 1).getIntroductionDate()).isAfter(testStart);
      assertThat(issueAtLine(issues, 2).getIntroductionDate()).isEqualTo(OLD_COMMIT_DATE);
      assertThat(client.getLogMessages()).contains(engine.expectedLog);
    }
  }

  @ParameterizedTest
  @ExtendWith(SonarLintTestHarness.class)
  @EnumSource(BlameEngine.class)
  void it_should_blame_the_unsaved_content_of_a_utf16_file_with_windows_line_endings(BlameEngine engine, SonarLintTestHarness harness, @TempDir Path repoDir)
    throws IOException, GitAPIException {
    var testStart = Instant.now();

    var issues = analyzeUnsavedContent(engine, harness, repoDir, StandardCharsets.UTF_16LE, "\uFEFF# TODO old\r\n", "# TODO old\r\n# TODO unsaved\r\n");

    assertThat(issueAtLine(issues, 1).getIntroductionDate()).isEqualTo(OLD_COMMIT_DATE);
    assertThat(issueAtLine(issues, 2).getIntroductionDate()).isAfter(testStart);
  }

  /**
   * Commits files in a sub folder, then analyzes them while the first one has unsaved changes.
   *
   * @return the issues of the file with unsaved changes
   */
  private static List<RaisedIssueDto> analyzeUnsavedContent(BlameEngine engine, SonarLintTestHarness harness, Path repoDir, Charset charset,
    String committedContent, String unsavedContent) throws IOException, GitAPIException {
    try (var git = createRepository(repoDir)) {
      var folder = Files.createDirectories(repoDir.resolve("folder"));
      var files = new ArrayList<Path>();
      for (var i = 0; i < engine.analyzedFilesCount; i++) {
        files.add(Files.write(folder.resolve("file" + i + ".py"), committedContent.getBytes(charset)));
      }
      commit(git, OLD_COMMIT_DATE, ".");
      var file = files.get(0);
      var dtos = new ArrayList<>(TrackedAnalysisWorkspace.clientFileDtos(CONFIG_SCOPE_ID, repoDir, files.toArray(Path[]::new)));
      dtos.set(0, new ClientFileDto(file.toUri(), repoDir.relativize(file), CONFIG_SCOPE_ID, false, charset.name(), file, unsavedContent, null, true));
      var client = harness.newFakeClient().withInitialFs(CONFIG_SCOPE_ID, repoDir, dtos).build();
      var workspace = start(harness, client);

      // the other files are only there to select the blame implementation, the analyzer fails on the ones in UTF-16
      var issues = workspace.analyzeFiles(files.stream().map(Path::toUri).toList()).raisedIssuesByFile().get(file.toUri());

      assertThat(client.getLogMessages()).contains(engine.expectedLog);
      return issues;
    }
  }

  private static List<Path> createFiles(Path dir, int count, String content) {
    var files = new ArrayList<Path>();
    for (var i = 0; i < count; i++) {
      files.add(createFile(dir, "file" + i + ".py", content));
    }
    return files;
  }

  private static SonarLintBackendFixture.FakeSonarLintRpcClient newClient(SonarLintTestHarness harness, Path baseDir, List<Path> files) {
    return harness.newFakeClient()
      .withInitialFs(CONFIG_SCOPE_ID, baseDir, TrackedAnalysisWorkspace.clientFileDtos(CONFIG_SCOPE_ID, baseDir, files.toArray(Path[]::new)))
      .build();
  }

  private static TrackedAnalysisWorkspace start(SonarLintTestHarness harness, SonarLintBackendFixture.FakeSonarLintRpcClient client) {
    var backend = harness.newBackend()
      .withUnboundConfigScope(CONFIG_SCOPE_ID)
      .withStandaloneEmbeddedPlugin(TestPlugin.PYTHON.getPath())
      .withEnabledLanguageInStandaloneMode(Language.PYTHON)
      .start(client);
    return new TrackedAnalysisWorkspace(CONFIG_SCOPE_ID, client, backend);
  }

  private static Map<URI, List<RaisedIssueDto>> analyze(TrackedAnalysisWorkspace workspace, List<Path> files) {
    return workspace.analyzeFilesExpectingSuccess(files.stream().map(Path::toUri).toArray(URI[]::new));
  }

  private static RaisedIssueDto issueAtLine(List<RaisedIssueDto> issues, int line) {
    return issues.stream().filter(issue -> issue.getTextRange().getStartLine() == line).findFirst().orElseThrow();
  }

}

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
package integrationtest.tracking;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.junit.jupiter.api.io.TempDir;
import org.sonarsource.sonarlint.core.commons.KnownFinding;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.analysis.AnalyzeFullProjectParams;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.rules.StandaloneRuleConfigDto;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.rules.UpdateStandaloneRulesConfigurationParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.issue.RaisedFindingDto;
import org.sonarsource.sonarlint.core.rpc.protocol.client.issue.RaisedIssueDto;
import org.sonarsource.sonarlint.core.rpc.protocol.common.IssueSeverity;
import org.sonarsource.sonarlint.core.rpc.protocol.common.Language;
import org.sonarsource.sonarlint.core.serverconnection.issues.KnownFindingsRepository;
import org.sonarsource.sonarlint.core.test.utils.SonarLintTestRpcServer;
import org.sonarsource.sonarlint.core.test.utils.junit5.SonarLintTest;
import org.sonarsource.sonarlint.core.test.utils.junit5.SonarLintTestHarness;
import org.sonarsource.sonarlint.core.test.utils.plugins.Plugin;
import utils.TestPlugin;
import utils.TrackedAnalysisWorkspace;

import static java.util.Collections.emptyMap;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.awaitility.Awaitility.await;
import static org.sonarsource.sonarlint.core.commons.testutils.GitUtils.commit;
import static org.sonarsource.sonarlint.core.commons.testutils.GitUtils.createRepository;
import static org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.BackendCapability.FULL_SYNCHRONIZATION;
import static org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.BackendCapability.SECURITY_HOTSPOTS;
import static org.sonarsource.sonarlint.core.test.utils.plugins.SonarPluginBuilder.newSonarPlugin;
import static utils.AnalysisUtils.createFile;
import static utils.AnalysisUtils.editFile;
import static utils.TrackedAnalysisWorkspace.clientFileDto;
import static utils.TrackedAnalysisWorkspace.clientFileDtos;

class IssueLifecycleIntegrationTests {

  private static final String CONFIG_SCOPE_ID = "CONFIG_SCOPE_ID";
  private static final String TODO_RULE_KEY = "python:S1135";
  private static final String PHP_WITH_SYNTAX_ERROR = """
    <?php
    function writeMsg($fname) {
        echo "Hello world!;
    }
    """;

  @SonarLintTest
  void it_should_store_and_refresh_the_committed_blob_for_a_matched_issue(SonarLintTestHarness harness, @TempDir Path repoDir) throws IOException, GitAPIException {
    try (var git = createRepository(repoDir)) {
      var baseDir = Files.createDirectories(repoDir.resolve("project"));
      var tracked = createFile(baseDir, "tracked.py", "# TODO try this\n");
      var untracked = createFile(baseDir, "untracked.py", "# TODO try that\n");
      var gitPath = "project/tracked.py";
      commit(git, gitPath);
      var initialBlob = git.getRepository().resolve("HEAD:" + gitPath).name();
      var workspace = startStandalonePython(harness, baseDir, tracked, untracked);
      var issueId = workspace.analyzeSingleIssue(tracked.toUri()).getId();
      assertThat(workspace.loadKnownIssues(baseDir.relativize(tracked)))
        .extracting(KnownFinding::getId, KnownFinding::getLastSeenBlobId)
        .containsExactly(tuple(issueId, initialBlob));

      editFile(baseDir, "tracked.py", "# TODO try this\n\nprint('hello')\n");
      assertThat(workspace.analyzeSingleIssue(tracked.toUri()).getId()).isEqualTo(issueId);
      assertThat(workspace.loadKnownIssues(baseDir.relativize(tracked)))
        .extracting(KnownFinding::getLastSeenBlobId)
        .containsExactly(initialBlob);

      git.add().addFilepattern(gitPath).call();
      assertThat(workspace.analyzeSingleIssue(tracked.toUri()).getId()).isEqualTo(issueId);
      assertThat(workspace.loadKnownIssues(baseDir.relativize(tracked)))
        .extracting(KnownFinding::getLastSeenBlobId)
        .containsExactly(initialBlob);

      commit(git, gitPath);
      var updatedBlob = git.getRepository().resolve("HEAD:" + gitPath).name();
      assertThat(updatedBlob).isNotEqualTo(initialBlob);
      assertThat(workspace.analyzeSingleIssue(tracked.toUri()).getId()).isEqualTo(issueId);
      assertThat(workspace.loadKnownIssues(baseDir.relativize(tracked)))
        .extracting(KnownFinding::getLastSeenBlobId)
        .containsExactly(updatedBlob);

      var untrackedIssueId = workspace.analyzeSingleIssue(untracked.toUri()).getId();
      assertThat(workspace.loadKnownIssues(baseDir.relativize(untracked)))
        .extracting(KnownFinding::getId, KnownFinding::getLastSeenBlobId)
        .containsExactly(tuple(untrackedIssueId, null));
    }
  }

  @SonarLintTest
  void it_should_keep_an_issue_active_across_branch_switches_until_fixed_locally(SonarLintTestHarness harness, @TempDir Path repoDir) throws IOException, GitAPIException {
    try (var git = createRepository(repoDir)) {
      var file = createFile(repoDir, "file.py", "# TODO try this\n");
      commit(git, "file.py");
      var originalBranch = git.getRepository().getBranch();
      var originalBlob = git.getRepository().resolve("HEAD:file.py").name();
      var cleanContents = "print('hello')\n";
      git.checkout().setCreateBranch(true).setName("without-issue").call();
      editFile(repoDir, "file.py", cleanContents);
      commit(git, "file.py");
      git.checkout().setName(originalBranch).call();

      var workspace = startStandalonePython(harness, repoDir, file);
      var issueId = workspace.analyzeSingleIssue(file.toUri()).getId();

      git.checkout().setName("without-issue").call();
      assertThat(workspace.analyzeAllIssues(file.toUri())).isEmpty();
      assertThat(workspace.loadKnownIssues(file.getFileName()))
        .extracting(KnownFinding::getId, KnownFinding::getFixedAt, KnownFinding::getLastSeenBlobId)
        .containsExactly(tuple(issueId, null, originalBlob));

      git.checkout().setName(originalBranch).call();
      assertThat(workspace.analyzeSingleIssue(file.toUri()).getId()).isEqualTo(issueId);

      editFile(repoDir, "file.py", cleanContents);
      assertThat(workspace.analyzeAllIssues(file.toUri())).isEmpty();
      assertThat(workspace.loadKnownIssues(file.getFileName())).singleElement()
        .satisfies(issue -> assertKnownIssue(issue, issueId, true));
    }
  }

  @SonarLintTest
  void it_should_store_no_blob_for_an_issue_outside_git(SonarLintTestHarness harness, @TempDir Path baseDir) {
    var file = createFile(baseDir, "file.py", "# TODO try this\n");
    var workspace = startStandalonePython(harness, baseDir, file);
    var issueId = workspace.analyzeSingleIssue(file.toUri()).getId();

    assertThat(workspace.loadKnownIssues(baseDir.relativize(file)))
      .extracting(KnownFinding::getId, KnownFinding::getLastSeenBlobId)
      .containsExactly(tuple(issueId, null));
  }

  @SonarLintTest
  void it_should_reuse_the_id_of_a_fixed_issue_when_it_reappears(SonarLintTestHarness harness, @TempDir Path baseDir) {
    var twoIssues = """
      # TODO try this
      # TODO try that
      """;
    var filePath = createFile(baseDir, "file.py", twoIssues);
    var fileUri = filePath.toUri();
    var workspace = startStandalonePython(harness, baseDir, filePath);
    var initialIds = workspace.analyzeAllIssues(fileUri).stream().map(RaisedFindingDto::getId).toList();
    assertThat(initialIds).hasSize(2);

    editFile(baseDir, "file.py", "# TODO try that\n");
    assertThat(workspace.analyzeAllIssues(fileUri)).hasSize(1);
    editFile(baseDir, "file.py", twoIssues);
    var idsAfterReappearance = workspace.analyzeAllIssues(fileUri).stream().map(RaisedFindingDto::getId).toList();

    assertThat(idsAfterReappearance).containsExactlyInAnyOrderElementsOf(initialIds);
    assertThat(workspace.loadKnownIssues(baseDir.relativize(filePath)))
      .extracting(KnownFinding::getFixedAt)
      .containsOnlyNulls();
  }

  @SonarLintTest
  void it_should_only_reuse_the_id_and_introduction_date_within_seven_days_of_a_fix(SonarLintTestHarness harness, @TempDir Path baseDir) {
    var file = createFile(baseDir, "file.py", "# TODO try this\n");
    var workspace = startStandalonePython(harness, baseDir, file);
    var repository = new KnownFindingsRepository(workspace.backend().getSonarLintDatabase());
    var original = workspace.analyzeSingleIssue(file.toUri());

    repository.markAsFixed(List.of(original.getId()), Instant.now().minus(6, ChronoUnit.DAYS));
    var recent = workspace.analyzeSingleIssue(file.toUri());
    assertThat(recent.getId()).isEqualTo(original.getId());
    assertThat(recent.getIntroductionDate()).isEqualTo(original.getIntroductionDate());

    repository.markAsFixed(List.of(original.getId()), Instant.now().minus(8, ChronoUnit.DAYS));
    var returning = workspace.analyzeSingleIssue(file.toUri());
    assertThat(returning.getId()).isNotEqualTo(original.getId());
    assertThat(returning.getIntroductionDate()).isAfter(original.getIntroductionDate());
  }

  @SonarLintTest
  void it_should_mark_the_last_issue_of_a_file_as_fixed_when_no_issue_is_left(SonarLintTestHarness harness, @TempDir Path baseDir) {
    var filePath = createFile(baseDir, "file.py", "# TODO try this\n");
    var fileUri = filePath.toUri();
    var workspace = startStandalonePython(harness, baseDir, filePath);
    var raisedIssue = workspace.analyzeSingleIssue(fileUri);

    editFile(baseDir, "file.py", "print('hello')\n");
    assertThat(workspace.analyzeAllIssues(fileUri)).isEmpty();

    assertThat(workspace.loadKnownIssues(baseDir.relativize(filePath)))
      .singleElement()
      .satisfies(knownIssue -> assertKnownIssue(knownIssue, raisedIssue.getId(), true));
  }

  @SonarLintTest
  void it_should_not_mark_issues_of_files_that_were_not_analyzed_as_fixed(SonarLintTestHarness harness, @TempDir Path baseDir) {
    var analyzedFilePath = createFile(baseDir, "analyzed.py", "# TODO try this\n");
    var otherFilePath = createFile(baseDir, "other.py", "# TODO try this\n");
    var analyzedFileUri = analyzedFilePath.toUri();
    var otherFileUri = otherFilePath.toUri();
    var workspace = startStandalonePython(harness, baseDir, analyzedFilePath, otherFilePath);
    workspace.analyzeSingleIssue(analyzedFileUri);
    workspace.analyzeSingleIssue(otherFileUri);

    editFile(baseDir, "analyzed.py", "print('hello')\n");
    editFile(baseDir, "other.py", "print('hello')\n");
    assertThat(workspace.analyzeAllIssues(analyzedFileUri)).isEmpty();

    assertThat(workspace.loadKnownIssues(baseDir.relativize(analyzedFilePath)))
      .extracting(KnownFinding::getFixedAt)
      .doesNotContainNull();
    assertThat(workspace.loadKnownIssues(baseDir.relativize(otherFilePath)))
      .extracting(KnownFinding::getFixedAt)
      .containsOnlyNulls();
  }

  @SonarLintTest
  void it_should_keep_inactive_rule_issues_active_while_marking_fixed_active_rule_issues(SonarLintTestHarness harness, @TempDir Path baseDir) {
    var filePath = createFile(baseDir, "file.py", """
      def empty_function():
        pass

      # TODO try this
      """);
    var fileUri = filePath.toUri();
    var workspace = startStandalonePython(harness, baseDir, filePath);
    var initialIssues = workspace.analyzeAllIssues(fileUri);
    assertThat(initialIssues).hasSize(2);
    var todoIssue = findIssueByRuleKey(initialIssues, TODO_RULE_KEY);
    var activeRuleIssue = findIssueOtherThan(initialIssues, TODO_RULE_KEY);

    setRuleEnabled(workspace.backend(), TODO_RULE_KEY, false);
    editFile(baseDir, "file.py", "# TODO try this\n");
    assertThat(workspace.analyzeAllIssues(fileUri)).isEmpty();

    assertThat(workspace.loadKnownIssues(baseDir.relativize(filePath)))
      .satisfiesExactlyInAnyOrder(
        knownIssue -> assertKnownIssue(knownIssue, todoIssue.getId(), false),
        knownIssue -> assertKnownIssue(knownIssue, activeRuleIssue.getId(), true));
  }

  @SonarLintTest
  void it_should_match_the_same_issue_when_its_rule_is_active_again(SonarLintTestHarness harness, @TempDir Path baseDir) {
    var filePath = createFile(baseDir, "file.py", "# TODO try this\n");
    var fileUri = filePath.toUri();
    var workspace = startStandalonePython(harness, baseDir, filePath);
    var raisedIssue = workspace.analyzeSingleIssue(fileUri);
    setRuleEnabled(workspace.backend(), TODO_RULE_KEY, false);
    assertThat(workspace.analyzeAllIssues(fileUri)).isEmpty();

    setRuleEnabled(workspace.backend(), TODO_RULE_KEY, true);
    var issueAfterReactivation = workspace.analyzeSingleIssue(fileUri);

    assertThat(issueAfterReactivation.getId()).isEqualTo(raisedIssue.getId());
    assertThat(workspace.loadKnownIssues(baseDir.relativize(filePath)))
      .extracting(KnownFinding::getId, KnownFinding::getFixedAt)
      .containsExactly(tuple(raisedIssue.getId(), null));
  }

  @SonarLintTest
  void it_should_not_mark_issues_as_fixed_when_only_hotspot_rules_are_active_in_the_analysis(SonarLintTestHarness harness, @TempDir Path baseDir) {
    var filePath = createFile(baseDir, "Foo.java", """
      public class Foo {
        void foo() throws Exception {
          java.security.MessageDigest md = java.security.MessageDigest.getInstance("MD5");
        }
      }
      """);
    var fileUri = filePath.toUri();
    var projectKey = "projectKey";
    var server = harness.newFakeSonarQubeServer("2025.1")
      .withQualityProfile("qpKey", qualityProfile -> qualityProfile.withLanguage("java")
        .withActiveRule("java:S4790", activeRule -> activeRule.withSeverity(IssueSeverity.MAJOR))
        .withActiveRule("java:S1220", activeRule -> activeRule.withSeverity(IssueSeverity.MAJOR)))
      .withProject(projectKey, project -> project.withQualityProfile("qpKey").withBranch("branchName"))
      .withPlugin(TestPlugin.JAVA)
      .start();
    var client = harness.newFakeClient()
      .withInitialFs(CONFIG_SCOPE_ID, baseDir, List.of(clientFileDto(CONFIG_SCOPE_ID, baseDir, filePath)))
      .build();
    var backend = harness.newBackend()
      .withBackendCapability(FULL_SYNCHRONIZATION, SECURITY_HOTSPOTS)
      .withSonarQubeConnection("connectionId", server)
      .withBoundConfigScope(CONFIG_SCOPE_ID, "connectionId", projectKey)
      .withExtraEnabledLanguagesInConnectedMode(Language.JAVA)
      .start(client);
    await().untilAsserted(() -> assertThat(client.getSynchronizedConfigScopeIds()).contains(CONFIG_SCOPE_ID));
    var workspace = new TrackedAnalysisWorkspace(CONFIG_SCOPE_ID, client, backend, true);
    var raisedIssue = workspace.analyzeSingleIssue(fileUri);
    assertThat(raisedIssue.getRuleKey()).isEqualTo("java:S1220");

    var hotspotsAnalysisId = backend.getAnalysisService().analyzeFullProject(new AnalyzeFullProjectParams(CONFIG_SCOPE_ID, true)).join().getAnalysisId();

    assertThat(workspace.getPublishedIssues(hotspotsAnalysisId, 40_000)).isEqualTo(Map.of(fileUri, List.of()));
    assertThat(workspace.getPublishedHotspots(hotspotsAnalysisId, 40_000).get(fileUri))
      .extracting(RaisedFindingDto::getRuleKey)
      .containsExactly("java:S4790");
    assertThat(workspace.loadKnownIssues(baseDir.relativize(filePath)))
      .extracting(KnownFinding::getId, KnownFinding::getFixedAt)
      .containsExactly(tuple(raisedIssue.getId(), null));
  }

  @SonarLintTest
  void it_should_not_mark_known_issues_of_a_failed_file_as_fixed(SonarLintTestHarness harness, @TempDir Path baseDir) {
    var filePath = createFile(baseDir, "file.php", "<?php\n// TODO try this\n");
    var fileUri = filePath.toUri();
    var workspace = startStandalonePhp(harness, baseDir, filePath);
    var raisedIssueId = workspace.analyzeSingleIssue(fileUri).getId();

    editFile(baseDir, "file.php", PHP_WITH_SYNTAX_ERROR);
    var outcome = workspace.analyzeFiles(fileUri);

    assertThat(outcome.failedAnalysisFiles()).containsExactly(fileUri);
    assertThat(outcome.raisedIssuesByFile()).isEqualTo(Map.of(fileUri, List.of()));
    assertThat(workspace.loadKnownIssues(baseDir.relativize(filePath)))
      .singleElement()
      .satisfies(knownIssue -> assertKnownIssue(knownIssue, raisedIssueId, false));
  }

  @SonarLintTest
  void it_should_still_mark_issues_of_other_files_as_fixed_when_one_file_failed(SonarLintTestHarness harness, @TempDir Path baseDir) {
    var failedFilePath = createFile(baseDir, "failed.php", "<?php\n// TODO try this\n");
    var fixedFilePath = createFile(baseDir, "fixed.php", "<?php\n// TODO try that\n");
    var failedFileUri = failedFilePath.toUri();
    var fixedFileUri = fixedFilePath.toUri();
    var workspace = startStandalonePhp(harness, baseDir, failedFilePath, fixedFilePath);
    var failedFileIssueId = workspace.analyzeSingleIssue(failedFileUri).getId();
    var fixedFileIssueId = workspace.analyzeSingleIssue(fixedFileUri).getId();

    editFile(baseDir, "failed.php", PHP_WITH_SYNTAX_ERROR);
    editFile(baseDir, "fixed.php", "<?php\necho \"hello\";\n");
    var outcome = workspace.analyzeFiles(failedFileUri, fixedFileUri);

    assertThat(outcome.failedAnalysisFiles()).containsExactly(failedFileUri);
    assertThat(workspace.loadKnownIssues(baseDir.relativize(failedFilePath)))
      .singleElement()
      .satisfies(knownIssue -> assertKnownIssue(knownIssue, failedFileIssueId, false));
    assertThat(workspace.loadKnownIssues(baseDir.relativize(fixedFilePath)))
      .singleElement()
      .satisfies(knownIssue -> assertKnownIssue(knownIssue, fixedFileIssueId, true));
  }

  @SonarLintTest
  void it_should_record_new_issues_and_keep_known_issues_active_for_a_failed_file(SonarLintTestHarness harness, @TempDir Path baseDir) {
    var filePath = createFile(baseDir, "Foo.java", "ISSUE_1\n");
    var fileUri = filePath.toUri();
    var pluginPath = newSonarPlugin("java")
      .withSensor(FailingFileSensor.class)
      .withRulesDefinition(FailingFileRulesDefinition.class)
      .generate(baseDir);
    var workspace = startStandalone(harness, baseDir, pluginPath, Language.JAVA, filePath);
    var initialIssueId = workspace.analyzeSingleIssue(fileUri).getId();

    editFile(baseDir, "Foo.java", "ISSUE_2\nFAIL\n");
    var outcome = workspace.analyzeFiles(fileUri);

    assertThat(outcome.failedAnalysisFiles()).containsExactly(fileUri);
    var raisedIssues = outcome.raisedIssuesByFile().get(fileUri);
    assertThat(raisedIssues)
      .extracting(RaisedFindingDto::getRuleKey)
      .containsExactly("repo:rule2");
    var newIssueId = raisedIssues.get(0).getId();
    assertThat(newIssueId).isNotEqualTo(initialIssueId);
    assertThat(workspace.loadKnownIssues(baseDir.relativize(filePath)))
      .satisfiesExactlyInAnyOrder(
        knownIssue -> assertKnownIssue(knownIssue, initialIssueId, false),
        knownIssue -> assertKnownIssue(knownIssue, newIssueId, false));
  }

  private static TrackedAnalysisWorkspace startStandalonePython(SonarLintTestHarness harness, Path baseDir, Path... filePaths) {
    return startStandalone(harness, baseDir, TestPlugin.PYTHON, filePaths);
  }

  private static TrackedAnalysisWorkspace startStandalonePhp(SonarLintTestHarness harness, Path baseDir, Path... filePaths) {
    return startStandalone(harness, baseDir, TestPlugin.PHP, filePaths);
  }

  private static TrackedAnalysisWorkspace startStandalone(SonarLintTestHarness harness, Path baseDir, Plugin plugin, Path... filePaths) {
    return startStandalone(harness, baseDir, plugin.getPath(), plugin.getLanguages(), filePaths);
  }

  private static TrackedAnalysisWorkspace startStandalone(SonarLintTestHarness harness, Path baseDir, Path pluginPath, Language language, Path... filePaths) {
    return startStandalone(harness, baseDir, pluginPath, Set.of(language), filePaths);
  }

  private static TrackedAnalysisWorkspace startStandalone(SonarLintTestHarness harness, Path baseDir, Path pluginPath, Set<Language> languages, Path... filePaths) {
    var client = harness.newFakeClient()
      .withInitialFs(CONFIG_SCOPE_ID, baseDir, clientFileDtos(CONFIG_SCOPE_ID, baseDir, filePaths))
      .build();
    var backendBuilder = harness.newBackend()
      .withUnboundConfigScope(CONFIG_SCOPE_ID)
      .withStandaloneEmbeddedPlugin(pluginPath);
    for (var language : languages) {
      backendBuilder = backendBuilder.withEnabledLanguageInStandaloneMode(language);
    }
    var backend = backendBuilder.start(client);
    return new TrackedAnalysisWorkspace(CONFIG_SCOPE_ID, client, backend, true);
  }

  private static void setRuleEnabled(SonarLintTestRpcServer backend, String ruleKey, boolean enabled) {
    backend.getRulesService()
      .updateStandaloneRulesConfiguration(new UpdateStandaloneRulesConfigurationParams(Map.of(ruleKey, new StandaloneRuleConfigDto(enabled, emptyMap()))));
  }

  private static RaisedIssueDto findIssueByRuleKey(List<RaisedIssueDto> issues, String ruleKey) {
    return issues.stream().filter(issue -> hasRuleKey(issue, ruleKey)).findFirst().orElseThrow();
  }

  private static RaisedIssueDto findIssueOtherThan(List<RaisedIssueDto> issues, String ruleKey) {
    return issues.stream().filter(issue -> !hasRuleKey(issue, ruleKey)).findFirst().orElseThrow();
  }

  private static boolean hasRuleKey(RaisedFindingDto finding, String ruleKey) {
    return finding.getRuleKey().equals(ruleKey);
  }

  private static void assertKnownIssue(KnownFinding knownIssue, UUID expectedId, boolean expectedFixed) {
    assertThat(knownIssue.getId()).isEqualTo(expectedId);
    if (expectedFixed) {
      assertThat(knownIssue.getFixedAt()).isNotNull();
    } else {
      assertThat(knownIssue.getFixedAt()).isNull();
    }
  }
}

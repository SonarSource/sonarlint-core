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
package mediumtest.tracking;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.sonarsource.sonarlint.core.commons.KnownFinding;
import org.sonarsource.sonarlint.core.rpc.client.SonarLintRpcClientDelegate;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.analysis.AnalyzeFilesAndTrackParams;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.analysis.AnalyzeFullProjectParams;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.rules.StandaloneRuleConfigDto;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.rules.UpdateStandaloneRulesConfigurationParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.hotspot.RaisedHotspotDto;
import org.sonarsource.sonarlint.core.rpc.protocol.client.issue.RaisedFindingDto;
import org.sonarsource.sonarlint.core.rpc.protocol.client.issue.RaisedIssueDto;
import org.sonarsource.sonarlint.core.rpc.protocol.common.ClientFileDto;
import org.sonarsource.sonarlint.core.rpc.protocol.common.IssueSeverity;
import org.sonarsource.sonarlint.core.rpc.protocol.common.Language;
import org.sonarsource.sonarlint.core.serverconnection.issues.KnownFindingsRepository;
import org.sonarsource.sonarlint.core.test.utils.SonarLintTestRpcServer;
import org.sonarsource.sonarlint.core.test.utils.junit5.SonarLintTest;
import org.sonarsource.sonarlint.core.test.utils.junit5.SonarLintTestHarness;
import org.sonarsource.sonarlint.core.test.utils.plugins.Plugin;
import utils.TestPlugin;

import static java.util.Collections.emptyMap;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.BackendCapability.FULL_SYNCHRONIZATION;
import static org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.BackendCapability.SECURITY_HOTSPOTS;
import static org.sonarsource.sonarlint.core.test.utils.plugins.SonarPluginBuilder.newSonarPlugin;

class IssueLifecycleMediumTests {

  private static final String CONFIG_SCOPE_ID = "CONFIG_SCOPE_ID";
  private static final String TODO_RULE_KEY = "python:S1135";
  private static final String PHP_WITH_SYNTAX_ERROR = """
    <?php
    function writeMsg($fname) {
        echo "Hello world!;
    }
    """;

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

    changeFileContent(baseDir, "file.py", "# TODO try that\n");
    assertThat(workspace.analyzeAllIssues(fileUri)).hasSize(1);
    changeFileContent(baseDir, "file.py", twoIssues);
    var idsAfterReappearance = workspace.analyzeAllIssues(fileUri).stream().map(RaisedFindingDto::getId).toList();

    assertThat(idsAfterReappearance).containsExactlyInAnyOrderElementsOf(initialIds);
    assertThat(workspace.loadKnownIssues(baseDir.relativize(filePath)))
      .extracting(KnownFinding::getFixedAt)
      .containsOnlyNulls();
  }

  @SonarLintTest
  void it_should_mark_the_last_issue_of_a_file_as_fixed_when_no_issue_is_left(SonarLintTestHarness harness, @TempDir Path baseDir) {
    var filePath = createFile(baseDir, "file.py", "# TODO try this\n");
    var fileUri = filePath.toUri();
    var workspace = startStandalonePython(harness, baseDir, filePath);
    var raisedIssue = workspace.analyzeSingleIssue(fileUri);

    changeFileContent(baseDir, "file.py", "print('hello')\n");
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

    changeFileContent(baseDir, "analyzed.py", "print('hello')\n");
    changeFileContent(baseDir, "other.py", "print('hello')\n");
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

    workspace.setRuleEnabled(TODO_RULE_KEY, false);
    changeFileContent(baseDir, "file.py", "# TODO try this\n");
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
    workspace.setRuleEnabled(TODO_RULE_KEY, false);
    assertThat(workspace.analyzeAllIssues(fileUri)).isEmpty();

    workspace.setRuleEnabled(TODO_RULE_KEY, true);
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
      .withInitialFs(CONFIG_SCOPE_ID, baseDir, List.of(getClientFileDto(baseDir, filePath)))
      .build();
    var backend = harness.newBackend()
      .withBackendCapability(FULL_SYNCHRONIZATION, SECURITY_HOTSPOTS)
      .withSonarQubeConnection("connectionId", server)
      .withBoundConfigScope(CONFIG_SCOPE_ID, "connectionId", projectKey)
      .withExtraEnabledLanguagesInConnectedMode(Language.JAVA)
      .start(client);
    await().untilAsserted(() -> assertThat(client.getSynchronizedConfigScopeIds()).contains(CONFIG_SCOPE_ID));
    var raisedIssue = analyzeFileAndGetIssue(backend, client, fileUri);
    assertThat(raisedIssue.getRuleKey()).isEqualTo("java:S1220");

    var hotspotsAnalysisId = backend.getAnalysisService().analyzeFullProject(new AnalyzeFullProjectParams(CONFIG_SCOPE_ID, true)).join().getAnalysisId();

    assertThat(getPublishedIssues(client, hotspotsAnalysisId, 40_000)).isEqualTo(Map.of(fileUri, List.of()));
    assertThat(getPublishedHotspots(client, hotspotsAnalysisId, 40_000).get(fileUri))
      .extracting(RaisedFindingDto::getRuleKey)
      .containsExactly("java:S4790");
    assertThat(loadKnownIssues(backend, baseDir.relativize(filePath)))
      .extracting(KnownFinding::getId, KnownFinding::getFixedAt)
      .containsExactly(tuple(raisedIssue.getId(), null));
  }

  @SonarLintTest
  void it_should_not_mark_known_issues_of_a_failed_file_as_fixed(SonarLintTestHarness harness, @TempDir Path baseDir) {
    var filePath = createFile(baseDir, "file.php", "<?php\n// TODO try this\n");
    var fileUri = filePath.toUri();
    var workspace = startStandalonePhp(harness, baseDir, filePath);
    var raisedIssueId = workspace.analyzeSingleIssue(fileUri).getId();

    changeFileContent(baseDir, "file.php", PHP_WITH_SYNTAX_ERROR);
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

    changeFileContent(baseDir, "failed.php", PHP_WITH_SYNTAX_ERROR);
    changeFileContent(baseDir, "fixed.php", "<?php\necho \"hello\";\n");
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

    changeFileContent(baseDir, "Foo.java", "ISSUE_2\nFAIL\n");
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

  private static StandaloneWorkspace startStandalonePython(SonarLintTestHarness harness, Path baseDir, Path... filePaths) {
    return startStandalone(harness, baseDir, TestPlugin.PYTHON, filePaths);
  }

  private static StandaloneWorkspace startStandalonePhp(SonarLintTestHarness harness, Path baseDir, Path... filePaths) {
    return startStandalone(harness, baseDir, TestPlugin.PHP, filePaths);
  }

  private static StandaloneWorkspace startStandalone(SonarLintTestHarness harness, Path baseDir, Plugin plugin, Path... filePaths) {
    return startStandalone(harness, baseDir, plugin.getPath(), plugin.getLanguages(), filePaths);
  }

  private static StandaloneWorkspace startStandalone(SonarLintTestHarness harness, Path baseDir, Path pluginPath, Language language, Path... filePaths) {
    return startStandalone(harness, baseDir, pluginPath, Set.of(language), filePaths);
  }

  private static StandaloneWorkspace startStandalone(SonarLintTestHarness harness, Path baseDir, Path pluginPath, Set<Language> languages, Path... filePaths) {
    var clientFiles = Arrays.stream(filePaths).map(filePath -> getClientFileDto(baseDir, filePath)).toList();
    var client = harness.newFakeClient()
      .withInitialFs(CONFIG_SCOPE_ID, baseDir, clientFiles)
      .build();
    var backendBuilder = harness.newBackend()
      .withUnboundConfigScope(CONFIG_SCOPE_ID)
      .withStandaloneEmbeddedPlugin(pluginPath);
    for (var language : languages) {
      backendBuilder = backendBuilder.withEnabledLanguageInStandaloneMode(language);
    }
    var backend = backendBuilder.start(client);
    return new StandaloneWorkspace(client, backend);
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

  private record StandaloneWorkspace(SonarLintRpcClientDelegate client, SonarLintTestRpcServer backend) {
    List<RaisedIssueDto> analyzeAllIssues(URI fileUri) {
      return analyzeFileAndGetAllIssues(backend, client, fileUri);
    }

    RaisedIssueDto analyzeSingleIssue(URI fileUri) {
      return analyzeFileAndGetIssue(backend, client, fileUri);
    }

    AnalysisOutcome analyzeFiles(URI... fileUris) {
      return IssueLifecycleMediumTests.analyzeFiles(backend, client, List.of(fileUris));
    }

    void setRuleEnabled(String ruleKey, boolean enabled) {
      backend.getRulesService()
        .updateStandaloneRulesConfiguration(new UpdateStandaloneRulesConfigurationParams(Map.of(ruleKey, new StandaloneRuleConfigDto(enabled, emptyMap()))));
    }

    List<KnownFinding> loadKnownIssues(Path ideRelativePath) {
      return IssueLifecycleMediumTests.loadKnownIssues(backend, ideRelativePath);
    }
  }

  private record AnalysisOutcome(Set<URI> failedAnalysisFiles, Map<URI, List<RaisedIssueDto>> raisedIssuesByFile) {
  }

  private static List<KnownFinding> loadKnownIssues(SonarLintTestRpcServer backend, Path ideRelativePath) {
    return new KnownFindingsRepository(backend.getSonarLintDatabase()).loadIssuesForFile(CONFIG_SCOPE_ID, ideRelativePath);
  }

  private static AnalysisOutcome analyzeFiles(SonarLintTestRpcServer backend, SonarLintRpcClientDelegate client, List<URI> fileUris) {
    var analysisId = UUID.randomUUID();
    var analysisResult = backend.getAnalysisService().analyzeFilesAndTrack(
      new AnalyzeFilesAndTrackParams(CONFIG_SCOPE_ID, analysisId, fileUris, Map.of(), true)).join();
    var publishedIssuesByFile = getPublishedIssues(client, analysisId, 5_000);
    return new AnalysisOutcome(analysisResult.getFailedAnalysisFiles(), publishedIssuesByFile);
  }

  private static List<RaisedIssueDto> analyzeFileAndGetAllIssues(SonarLintTestRpcServer backend, SonarLintRpcClientDelegate client, URI fileUri) {
    var outcome = analyzeFiles(backend, client, List.of(fileUri));
    assertThat(outcome.failedAnalysisFiles()).isEmpty();
    assertThat(outcome.raisedIssuesByFile()).containsOnlyKeys(fileUri);
    return outcome.raisedIssuesByFile().get(fileUri);
  }

  private static RaisedIssueDto analyzeFileAndGetIssue(SonarLintTestRpcServer backend, SonarLintRpcClientDelegate client, URI fileUri) {
    var publishedIssues = analyzeFileAndGetAllIssues(backend, client, fileUri);
    assertThat(publishedIssues).hasSize(1);
    return publishedIssues.get(0);
  }

  private static Map<URI, List<RaisedIssueDto>> getPublishedIssues(SonarLintRpcClientDelegate client, UUID analysisId, long timeoutMillis) {
    ArgumentCaptor<Map<URI, List<RaisedIssueDto>>> trackedIssuesCaptor = ArgumentCaptor.forClass(Map.class);
    verify(client, timeout(timeoutMillis)).raiseIssues(eq(CONFIG_SCOPE_ID), trackedIssuesCaptor.capture(), eq(false), eq(analysisId));
    return trackedIssuesCaptor.getValue();
  }

  private static Map<URI, List<RaisedHotspotDto>> getPublishedHotspots(SonarLintRpcClientDelegate client, UUID analysisId, long timeoutMillis) {
    ArgumentCaptor<Map<URI, List<RaisedHotspotDto>>> trackedHotspotsCaptor = ArgumentCaptor.forClass(Map.class);
    verify(client, timeout(timeoutMillis)).raiseHotspots(eq(CONFIG_SCOPE_ID), trackedHotspotsCaptor.capture(), eq(false), eq(analysisId));
    return trackedHotspotsCaptor.getValue();
  }

  private static Path createFile(Path folderPath, String fileName, String content) {
    var filePath = folderPath.resolve(fileName);
    try {
      Files.createDirectories(folderPath);
      Files.writeString(filePath, content);
    } catch (IOException e) {
      throw new RuntimeException(e);
    }
    return filePath;
  }

  private static void changeFileContent(Path folderPath, String fileName, String content) {
    var filePath = folderPath.resolve(fileName);
    try {
      Files.writeString(filePath, content);
    } catch (IOException e) {
      throw new RuntimeException(e);
    }
  }

  private static ClientFileDto getClientFileDto(Path baseDir, Path filePath) {
    return new ClientFileDto(filePath.toUri(), baseDir.relativize(filePath), CONFIG_SCOPE_ID, false, null, filePath, null, null, true);
  }
}

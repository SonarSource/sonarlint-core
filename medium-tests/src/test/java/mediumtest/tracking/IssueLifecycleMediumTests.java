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
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.sonarsource.sonarlint.core.commons.KnownFinding;
import org.sonarsource.sonarlint.core.rpc.client.SonarLintRpcClientDelegate;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.analysis.AnalyzeFilesAndTrackParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.issue.RaisedFindingDto;
import org.sonarsource.sonarlint.core.rpc.protocol.client.issue.RaisedIssueDto;
import org.sonarsource.sonarlint.core.rpc.protocol.common.ClientFileDto;
import org.sonarsource.sonarlint.core.serverconnection.issues.KnownFindingsRepository;
import org.sonarsource.sonarlint.core.test.utils.SonarLintTestRpcServer;
import org.sonarsource.sonarlint.core.test.utils.junit5.SonarLintTest;
import org.sonarsource.sonarlint.core.test.utils.junit5.SonarLintTestHarness;
import utils.TestPlugin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;

class IssueLifecycleMediumTests {

  private static final String CONFIG_SCOPE_ID = "CONFIG_SCOPE_ID";

  @SonarLintTest
  void it_should_reuse_the_id_of_a_fixed_issue_when_it_reappears(SonarLintTestHarness harness, @TempDir Path baseDir) {
    var twoIssues = """
      # TODO try this
      # TODO try that
      """;
    var filePath = createFile(baseDir, "file.py", twoIssues);
    var fileUri = filePath.toUri();
    var client = harness.newFakeClient()
      .withInitialFs(CONFIG_SCOPE_ID, baseDir, List.of(getClientFileDto(baseDir, filePath)))
      .build();
    var backend = harness.newBackend()
      .withUnboundConfigScope(CONFIG_SCOPE_ID)
      .withStandaloneEmbeddedPluginAndEnabledLanguage(TestPlugin.PYTHON)
      .start(client);
    var initialIds = analyzeFileAndGetAllIssues(backend, client, fileUri).stream().map(RaisedFindingDto::getId).toList();
    assertThat(initialIds).hasSize(2);

    changeFileContent(baseDir, "file.py", "# TODO try that\n");
    assertThat(analyzeFileAndGetAllIssues(backend, client, fileUri)).hasSize(1);
    changeFileContent(baseDir, "file.py", twoIssues);
    var idsAfterReappearance = analyzeFileAndGetAllIssues(backend, client, fileUri).stream().map(RaisedFindingDto::getId).toList();

    assertThat(idsAfterReappearance).containsExactlyInAnyOrderElementsOf(initialIds);
    assertThat(loadKnownIssues(backend, baseDir.relativize(filePath)))
      .extracting(KnownFinding::getFixedAt)
      .containsOnlyNulls();
  }

  @SonarLintTest
  void it_should_mark_the_last_issue_of_a_file_as_fixed_when_no_issue_is_left(SonarLintTestHarness harness, @TempDir Path baseDir) {
    var filePath = createFile(baseDir, "file.py", "# TODO try this\n");
    var fileUri = filePath.toUri();
    var client = harness.newFakeClient()
      .withInitialFs(CONFIG_SCOPE_ID, baseDir, List.of(getClientFileDto(baseDir, filePath)))
      .build();
    var backend = harness.newBackend()
      .withUnboundConfigScope(CONFIG_SCOPE_ID)
      .withStandaloneEmbeddedPluginAndEnabledLanguage(TestPlugin.PYTHON)
      .start(client);
    var raisedIssue = analyzeFileAndGetIssue(backend, client, fileUri);

    changeFileContent(baseDir, "file.py", "print('hello')\n");
    assertThat(analyzeFileAndGetAllIssues(backend, client, fileUri)).isEmpty();

    assertThat(loadKnownIssues(backend, baseDir.relativize(filePath)))
      .singleElement()
      .satisfies(
        knownIssue -> assertThat(knownIssue.getId()).isEqualTo(raisedIssue.getId()),
        knownIssue -> assertThat(knownIssue.getFixedAt()).isNotNull());
  }

  @SonarLintTest
  void it_should_not_mark_issues_of_files_that_were_not_analyzed_as_fixed(SonarLintTestHarness harness, @TempDir Path baseDir) {
    var analyzedFilePath = createFile(baseDir, "analyzed.py", "# TODO try this\n");
    var otherFilePath = createFile(baseDir, "other.py", "# TODO try this\n");
    var analyzedFileUri = analyzedFilePath.toUri();
    var otherFileUri = otherFilePath.toUri();
    var client = harness.newFakeClient()
      .withInitialFs(CONFIG_SCOPE_ID, baseDir, List.of(getClientFileDto(baseDir, analyzedFilePath), getClientFileDto(baseDir, otherFilePath)))
      .build();
    var backend = harness.newBackend()
      .withUnboundConfigScope(CONFIG_SCOPE_ID)
      .withStandaloneEmbeddedPluginAndEnabledLanguage(TestPlugin.PYTHON)
      .start(client);
    analyzeFileAndGetIssue(backend, client, analyzedFileUri);
    analyzeFileAndGetIssue(backend, client, otherFileUri);

    changeFileContent(baseDir, "analyzed.py", "print('hello')\n");
    changeFileContent(baseDir, "other.py", "print('hello')\n");
    assertThat(analyzeFileAndGetAllIssues(backend, client, analyzedFileUri)).isEmpty();

    assertThat(loadKnownIssues(backend, baseDir.relativize(analyzedFilePath)))
      .extracting(KnownFinding::getFixedAt)
      .doesNotContainNull();
    assertThat(loadKnownIssues(backend, baseDir.relativize(otherFilePath)))
      .extracting(KnownFinding::getFixedAt)
      .containsOnlyNulls();
  }

  private static List<KnownFinding> loadKnownIssues(SonarLintTestRpcServer backend, Path ideRelativePath) {
    return new KnownFindingsRepository(backend.getSonarLintDatabase()).loadIssuesForFile(CONFIG_SCOPE_ID, ideRelativePath);
  }

  private List<RaisedIssueDto> analyzeFileAndGetAllIssues(SonarLintTestRpcServer backend, SonarLintRpcClientDelegate client, URI fileUri) {
    var analysisId = UUID.randomUUID();
    var analysisResult = backend.getAnalysisService().analyzeFilesAndTrack(
      new AnalyzeFilesAndTrackParams(CONFIG_SCOPE_ID, analysisId, List.of(fileUri), Map.of(), true)).join();
    var publishedIssuesByFile = getPublishedIssues(client, analysisId);
    assertThat(analysisResult.getFailedAnalysisFiles()).isEmpty();
    assertThat(publishedIssuesByFile).containsOnlyKeys(fileUri);
    return publishedIssuesByFile.get(fileUri);
  }

  private RaisedIssueDto analyzeFileAndGetIssue(SonarLintTestRpcServer backend, SonarLintRpcClientDelegate client, URI fileUri) {
    var publishedIssues = analyzeFileAndGetAllIssues(backend, client, fileUri);
    assertThat(publishedIssues).hasSize(1);
    return publishedIssues.get(0);
  }

  private Map<URI, List<RaisedIssueDto>> getPublishedIssues(SonarLintRpcClientDelegate client, UUID analysisId) {
    ArgumentCaptor<Map<URI, List<RaisedIssueDto>>> trackedIssuesCaptor = ArgumentCaptor.forClass(Map.class);
    verify(client, timeout(300)).raiseIssues(eq(CONFIG_SCOPE_ID), trackedIssuesCaptor.capture(), eq(false), eq(analysisId));
    return trackedIssuesCaptor.getValue();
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

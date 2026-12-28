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
package utils;

import java.net.URI;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.mockito.ArgumentCaptor;
import org.sonarsource.sonarlint.core.commons.KnownFinding;
import org.sonarsource.sonarlint.core.rpc.client.SonarLintRpcClientDelegate;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.analysis.AnalyzeFilesAndTrackParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.hotspot.RaisedHotspotDto;
import org.sonarsource.sonarlint.core.rpc.protocol.client.issue.RaisedIssueDto;
import org.sonarsource.sonarlint.core.rpc.protocol.common.ClientFileDto;
import org.sonarsource.sonarlint.core.serverconnection.issues.KnownFindingsRepository;
import org.sonarsource.sonarlint.core.test.utils.SonarLintTestRpcServer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;

public record TrackedAnalysisWorkspace(
  String configScopeId,
  SonarLintRpcClientDelegate client,
  SonarLintTestRpcServer backend,
  boolean shouldFetchServerIssues) {

  private static final long DEFAULT_TIMEOUT_MILLIS = 5_000;

  public TrackedAnalysisWorkspace(String configScopeId, SonarLintRpcClientDelegate client, SonarLintTestRpcServer backend) {
    this(configScopeId, client, backend, false);
  }

  public AnalysisOutcome analyzeFiles(URI... fileUris) {
    return analyzeFiles(List.of(fileUris));
  }

  public AnalysisOutcome analyzeFiles(List<URI> fileUris) {
    var analysisId = UUID.randomUUID();
    var result = backend.getAnalysisService().analyzeFilesAndTrack(
      new AnalyzeFilesAndTrackParams(configScopeId, analysisId, fileUris, Map.of(), shouldFetchServerIssues)).join();
    var publishedIssuesByFile = getPublishedIssues(analysisId);
    return new AnalysisOutcome(result.getFailedAnalysisFiles(), publishedIssuesByFile);
  }

  public Map<URI, List<RaisedIssueDto>> analyzeFilesExpectingSuccess(URI... fileUris) {
    var outcome = analyzeFiles(fileUris);
    assertThat(outcome.failedAnalysisFiles()).isEmpty();
    return outcome.raisedIssuesByFile();
  }

  public List<RaisedIssueDto> analyzeAllIssues(URI fileUri) {
    var issuesByFile = analyzeFilesExpectingSuccess(fileUri);
    assertThat(issuesByFile).containsOnlyKeys(fileUri);
    return issuesByFile.get(fileUri);
  }

  public RaisedIssueDto analyzeSingleIssue(URI fileUri) {
    var issues = analyzeAllIssues(fileUri);
    assertThat(issues).hasSize(1);
    return issues.getFirst();
  }

  public Map<URI, List<RaisedIssueDto>> getPublishedIssues(UUID analysisId) {
    return getPublishedIssues(analysisId, DEFAULT_TIMEOUT_MILLIS);
  }

  public Map<URI, List<RaisedIssueDto>> getPublishedIssues(UUID analysisId, long timeoutMillis) {
    ArgumentCaptor<Map<URI, List<RaisedIssueDto>>> captor = ArgumentCaptor.forClass(Map.class);
    verify(client, timeout(timeoutMillis)).raiseIssues(eq(configScopeId), captor.capture(), eq(false), eq(analysisId));
    return captor.getValue();
  }

  public Map<URI, List<RaisedHotspotDto>> getPublishedHotspots(UUID analysisId) {
    return getPublishedHotspots(analysisId, DEFAULT_TIMEOUT_MILLIS);
  }

  public Map<URI, List<RaisedHotspotDto>> getPublishedHotspots(UUID analysisId, long timeoutMillis) {
    ArgumentCaptor<Map<URI, List<RaisedHotspotDto>>> captor = ArgumentCaptor.forClass(Map.class);
    verify(client, timeout(timeoutMillis)).raiseHotspots(eq(configScopeId), captor.capture(), eq(false), eq(analysisId));
    return captor.getValue();
  }

  public List<KnownFinding> loadKnownIssues(Path ideRelativePath) {
    return new KnownFindingsRepository(backend.getSonarLintDatabase()).loadIssuesForFile(configScopeId, ideRelativePath, Instant.EPOCH);
  }

  public List<KnownFinding> loadKnownHotspots(Path ideRelativePath) {
    return new KnownFindingsRepository(backend.getSonarLintDatabase()).loadSecurityHotspotsForFile(configScopeId, ideRelativePath);
  }

  public static ClientFileDto clientFileDto(String configScopeId, Path baseDir, Path filePath) {
    return new ClientFileDto(filePath.toUri(), baseDir.relativize(filePath), configScopeId, false, null, filePath, null, null, true);
  }

  public static List<ClientFileDto> clientFileDtos(String configScopeId, Path baseDir, Path... filePaths) {
    return Arrays.stream(filePaths)
      .map(filePath -> clientFileDto(configScopeId, baseDir, filePath))
      .toList();
  }

  public record AnalysisOutcome(Set<URI> failedAnalysisFiles, Map<URI, List<RaisedIssueDto>> raisedIssuesByFile) {
  }
}

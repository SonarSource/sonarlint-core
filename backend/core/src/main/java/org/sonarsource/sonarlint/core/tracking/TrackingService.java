/*
 * SonarLint Core - Implementation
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
package org.sonarsource.sonarlint.core.tracking;

import java.net.URI;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import javax.annotation.CheckForNull;
import org.sonarsource.sonarlint.core.analysis.AnalysisFailedEvent;
import org.sonarsource.sonarlint.core.analysis.AnalysisFinishedEvent;
import org.sonarsource.sonarlint.core.analysis.AnalysisStartedEvent;
import org.sonarsource.sonarlint.core.analysis.RawIssueDetectedEvent;
import org.sonarsource.sonarlint.core.analysis.RawIssueRetractedEvent;
import org.sonarsource.sonarlint.core.branch.SonarProjectBranchTrackingService;
import org.sonarsource.sonarlint.core.commons.KnownFinding;
import org.sonarsource.sonarlint.core.commons.LocalOnlyIssue;
import org.sonarsource.sonarlint.core.commons.MultiFileBlameResult;
import org.sonarsource.sonarlint.core.commons.NewCodeDefinition;
import org.sonarsource.sonarlint.core.commons.RuleType;
import org.sonarsource.sonarlint.core.commons.log.SonarLintLogger;
import org.sonarsource.sonarlint.core.commons.util.FileUtils;
import org.sonarsource.sonarlint.core.commons.util.git.EditorContent;
import org.sonarsource.sonarlint.core.commons.util.git.GitService;
import org.sonarsource.sonarlint.core.commons.util.git.exceptions.GitException;
import org.sonarsource.sonarlint.core.event.MatchingSessionEndedEvent;
import org.sonarsource.sonarlint.core.file.PathTranslationService;
import org.sonarsource.sonarlint.core.newcode.NewCodeService;
import org.sonarsource.sonarlint.core.reporting.FindingReportingService;
import org.sonarsource.sonarlint.core.repository.config.ConfigurationRepository;
import org.sonarsource.sonarlint.core.rpc.protocol.SonarLintRpcClient;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.hotspot.HotspotStatus;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.issue.ResolutionStatus;
import org.sonarsource.sonarlint.core.rpc.protocol.client.fs.GetBaseDirParams;
import org.sonarsource.sonarlint.core.serverapi.hotspot.ServerHotspot;
import org.sonarsource.sonarlint.core.serverconnection.issues.KnownFindingsRepository;
import org.sonarsource.sonarlint.core.serverconnection.issues.LocalOnlyIssuesRepository;
import org.sonarsource.sonarlint.core.serverconnection.issues.ServerIssue;
import org.sonarsource.sonarlint.core.storage.StorageService;
import org.sonarsource.sonarlint.core.sync.FindingsSynchronizationService;
import org.sonarsource.sonarlint.core.tracking.matching.IssueMatcher;
import org.sonarsource.sonarlint.core.tracking.matching.LocalOnlyIssueMatchingAttributesMapper;
import org.sonarsource.sonarlint.core.tracking.matching.MatchingSession;
import org.sonarsource.sonarlint.core.tracking.matching.ServerHotspotMatchingAttributesMapper;
import org.sonarsource.sonarlint.core.tracking.matching.ServerIssueMatchingAttributesMapper;
import org.sonarsource.sonarlint.core.tracking.matching.TrackedIssueFindingMatchingAttributeMapper;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;

import static java.util.Objects.requireNonNull;
import static java.util.stream.Collectors.toMap;

public class TrackingService {
  private static final SonarLintLogger LOG = SonarLintLogger.get();

  private final SonarLintRpcClient client;
  private final ConfigurationRepository configurationRepository;
  private final SonarProjectBranchTrackingService branchTrackingService;
  private final PathTranslationService pathTranslationService;
  private final FindingReportingService reportingService;
  private final Map<UUID, AnalysisMatchingSession> matchingSessionByAnalysisId = new HashMap<>();
  private final StorageService storageService;
  private final LocalOnlyIssueRepository localOnlyIssueRepository;
  private final FindingsSynchronizationService findingsSynchronizationService;
  private final NewCodeService newCodeService;
  private final ApplicationEventPublisher eventPublisher;
  private final KnownFindingsRepository knownFindingsRepository;
  private final LocalOnlyIssuesRepository localOnlyIssuesRepository;
  private final MatchingSessionPersister matchingSessionPersister;
  private final GitService gitService;

  public TrackingService(SonarLintRpcClient client, ConfigurationRepository configurationRepository, SonarProjectBranchTrackingService branchTrackingService,
    PathTranslationService pathTranslationService, FindingReportingService reportingService,
    StorageService storageService, LocalOnlyIssueRepository localOnlyIssueRepository, FindingsSynchronizationService findingsSynchronizationService, NewCodeService newCodeService,
    ApplicationEventPublisher eventPublisher, KnownFindingsRepository knownFindingsRepository, LocalOnlyIssuesRepository localOnlyIssuesRepository,
    MatchingSessionPersister matchingSessionPersister) {
    this.client = client;
    this.configurationRepository = configurationRepository;
    this.branchTrackingService = branchTrackingService;
    this.pathTranslationService = pathTranslationService;
    this.reportingService = reportingService;
    this.storageService = storageService;
    this.localOnlyIssueRepository = localOnlyIssueRepository;
    this.findingsSynchronizationService = findingsSynchronizationService;
    this.newCodeService = newCodeService;
    this.eventPublisher = eventPublisher;
    this.knownFindingsRepository = knownFindingsRepository;
    this.localOnlyIssuesRepository = localOnlyIssuesRepository;
    this.matchingSessionPersister = matchingSessionPersister;
    this.gitService = GitService.create();
  }

  @EventListener
  public void onAnalysisStarted(AnalysisStartedEvent event) {
    var configurationScopeId = event.getConfigurationScopeId();
    var fileUris = event.getFileUris();
    var fileUrisByPath = event.getFileUrisByRelativePath();
    var matchingSession = startMatchingSession(configurationScopeId, fileUrisByPath.keySet(), fileUris, event.getEditorContentProvider(), event.getActiveRuleKeys());
    matchingSessionByAnalysisId.put(event.getAnalysisId(), new AnalysisMatchingSession(matchingSession, fileUrisByPath));
    reportingService.resetFindingsForFiles(configurationScopeId, fileUris);
    reportingService.initFilesToAnalyze(event.getAnalysisId(), fileUris);
  }

  @EventListener
  public void onIssueDetected(RawIssueDetectedEvent event) {
    var analysisId = event.analysisId();
    var matchingSession = matchingSessionByAnalysisId.get(analysisId);
    if (matchingSession == null) {
      // an issue was detected outside any analysis, this normally shouldn't happen
      return;
    }
    var detectedIssue = event.detectedIssue();
    var isSupported = detectedIssue.isInFile();
    if (isSupported) {
      // we don't support global issues for now
      var trackedIssue = matchingSession.session().matchWithKnownFinding(requireNonNull(detectedIssue.getIdeRelativePath()), detectedIssue);
      reportingService.streamIssue(event.configurationScopeId(), analysisId, trackedIssue);
    }
  }

  @EventListener
  public void onIssueRetracted(RawIssueRetractedEvent event) {
    var matchingSession = matchingSessionByAnalysisId.get(event.analysisId());
    if (matchingSession == null) {
      return;
    }
    var retractedIssue = event.retractedIssue();
    if (!retractedIssue.isInFile()) {
      return;
    }
    matchingSession.session().removeMatching(retractedIssue)
      .forEach(trackedIssue -> reportingService.retractIssue(event.configurationScopeId(), event.analysisId(), trackedIssue));
  }

  @EventListener
  public void onAnalysisFailed(AnalysisFailedEvent event) {
    matchingSessionByAnalysisId.remove(event.analysisId());
  }

  @EventListener
  public void onAnalysisFinished(AnalysisFinishedEvent event) {
    var analysisId = event.getAnalysisId();
    var analysisMatchingSession = matchingSessionByAnalysisId.remove(analysisId);
    if (analysisMatchingSession == null) {
      // a not-started analysis finished, this normally shouldn't happen
      return;
    }
    var matchingSession = analysisMatchingSession.session();
    var configurationScopeId = event.getConfigurationScopeId();
    if (event.shouldFetchServerIssues()) {
      findingsSynchronizationService.refreshServerFindings(configurationScopeId, matchingSession.getRelativePathsInvolved());
    }
    var result = matchWithServerFindings(configurationScopeId, matchingSession);
    var unmatchedActiveIssuesByFile = matchingSession.getUnmatchedActiveIssuesByFile(event.getFailedAnalysisFiles());
    var blobIdsByFile = getCommittedBlobIds(result.issuesToReport, unmatchedActiveIssuesByFile, analysisMatchingSession.fileUrisByPath());
    var issuesToMarkAsFixedByFile = MatchingSession.getIssuesToMarkAsFixedByFile(unmatchedActiveIssuesByFile, blobIdsByFile);
    var fixedIssues = matchingSessionPersister.persist(configurationScopeId, result.issuesToReport, result.hotspotsToReport,
      issuesToMarkAsFixedByFile, blobIdsByFile, Instant.now());
    reportingService.reportTrackedFindings(configurationScopeId, analysisId, result.issuesToReport, result.hotspotsToReport);
    eventPublisher.publishEvent(new MatchingSessionEndedEvent(
      configurationScopeId,
      matchingSession.countNewIssues(),
      fixedIssues.size(),
      matchingSession.appearedOpenIssues(result.issuesToReport),
      IssueMapper.toIssueSummaries(fixedIssues)));
  }

  private static Map<Path, String> getCommittedBlobIds(Map<Path, List<TrackedIssue>> issuesByFile,
    Map<Path, List<KnownFinding>> unmatchedActiveIssuesByFile, Map<Path, URI> fileUrisByPath) {
    var localPaths = new HashMap<Path, Path>();
    issuesByFile.forEach((relativePath, issues) -> issues.stream().findFirst()
      .map(TrackedIssue::getFileUri)
      .flatMap(TrackingService::getLocalPath)
      .ifPresent(path -> localPaths.put(relativePath, path)));
    unmatchedActiveIssuesByFile.forEach((path, issues) -> {
      if (!localPaths.containsKey(path) && issues.stream().anyMatch(issue -> issue.getLastSeenBlobId() != null)) {
        Optional.ofNullable(fileUrisByPath.get(path)).flatMap(TrackingService::getLocalPath).ifPresent(localPath -> localPaths.put(path, localPath));
      }
    });
    var blobIds = GitService.getCommittedBlobIds(localPaths.values());
    var result = new HashMap<Path, String>();
    localPaths.forEach((relativePath, localPath) -> Optional.ofNullable(blobIds.get(localPath)).ifPresent(id -> result.put(relativePath, id)));
    return result;
  }

  private static Optional<Path> getLocalPath(URI uri) {
    if (!"file".equalsIgnoreCase(uri.getScheme())) {
      return Optional.empty();
    }
    try {
      return Optional.of(FileUtils.getFilePathFromUri(uri));
    } catch (IllegalArgumentException e) {
      LOG.debug("Unable to resolve local path for {}", uri, e);
      return Optional.empty();
    }
  }

  private MatchingResult matchWithServerFindings(String configurationScopeId, MatchingSession matchingSession) {
    var effectiveBindingOpt = configurationRepository.getEffectiveBinding(configurationScopeId);
    var activeBranchOpt = branchTrackingService.awaitEffectiveSonarProjectBranch(configurationScopeId);
    var translationOpt = pathTranslationService.getOrComputePathTranslation(configurationScopeId);
    var issuesToReport = matchingSession.getIssuesPerFile();
    var hotspotsToReport = matchingSession.getSecurityHotspotsPerFile();
    if (effectiveBindingOpt.isPresent() && activeBranchOpt.isPresent() && translationOpt.isPresent()) {
      var binding = effectiveBindingOpt.get();
      var activeBranch = activeBranchOpt.get();
      var translation = translationOpt.get();
      issuesToReport = issuesToReport.entrySet().stream().map(e -> {
        var ideRelativePath = e.getKey();
        var serverRelativePath = translation.ideToServerPath(ideRelativePath);
        var serverIssues = storageService.binding(binding).findings().load(activeBranch, serverRelativePath);
        var localOnlyIssues = localOnlyIssuesRepository.loadForFile(configurationScopeId, serverRelativePath);
        var matches = matchWithServerIssues(serverRelativePath, serverIssues, localOnlyIssues, e.getValue());
        return Map.entry(ideRelativePath, matches);
      }).collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
      hotspotsToReport = hotspotsToReport.entrySet().stream().map(e -> {
        var ideRelativePath = e.getKey();
        var serverRelativePath = translation.ideToServerPath(ideRelativePath);
        var serverHotspots = storageService.binding(binding).findings().loadHotspots(activeBranch, serverRelativePath);
        var matches = matchWithServerHotspots(serverHotspots, e.getValue());
        return Map.entry(ideRelativePath, matches);
      }).collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
    }
    return new MatchingResult(issuesToReport, hotspotsToReport);
  }

  private List<TrackedIssue> matchWithServerIssues(Path serverRelativePath, List<ServerIssue<?>> serverIssues,
    List<LocalOnlyIssue> localOnlyIssues, Collection<TrackedIssue> trackedIssues) {
    var serverIssueMatcher = new IssueMatcher<TrackedIssue, ServerIssue<?>>(new ServerIssueMatchingAttributesMapper(), serverIssues);
    var serverMatchingResult = serverIssueMatcher.matchWith(new TrackedIssueFindingMatchingAttributeMapper(), trackedIssues);
    var localIssueMatcher = new IssueMatcher<TrackedIssue, LocalOnlyIssue>(new LocalOnlyIssueMatchingAttributesMapper(), localOnlyIssues);
    var localMatchingResult = localIssueMatcher.matchWith(new TrackedIssueFindingMatchingAttributeMapper(), trackedIssues);
    var matches = trackedIssues.stream().map(trackedIssue -> {
      var matchToServer = serverMatchingResult.getMatch(trackedIssue);
      if (matchToServer != null) {
        return updateTrackedIssueWithServerData(trackedIssue, matchToServer);
      } else {
        var matchToLocal = localMatchingResult.getMatch(trackedIssue);
        if (matchToLocal != null) {
          return updateTrackedIssueWithLocalOnlyIssueData(trackedIssue, matchToLocal);
        }
        return trackedIssue;
      }
    }).toList();
    localOnlyIssueRepository.save(serverRelativePath,
      matches.stream().filter(issue -> issue.getServerKey() == null).map(issue -> newLocalOnlyIssue(serverRelativePath, issue)).toList());
    return matches;
  }

  private static List<TrackedIssue> matchWithServerHotspots(Collection<ServerHotspot> serverHotspots, Collection<TrackedIssue> trackedIssues) {
    var serverIssueMatcher = new IssueMatcher<TrackedIssue, ServerHotspot>(new ServerHotspotMatchingAttributesMapper(), serverHotspots);
    var serverMatchingResult = serverIssueMatcher.matchWith(new TrackedIssueFindingMatchingAttributeMapper(), trackedIssues);
    return trackedIssues.stream().map(trackedIssue -> {
      var matchToServer = serverMatchingResult.getMatch(trackedIssue);
      if (matchToServer != null) {
        return updateRawHotspotWithServerData(trackedIssue, matchToServer);
      } else {
        return trackedIssue;
      }
    }).toList();
  }

  private static LocalOnlyIssue newLocalOnlyIssue(Path serverRelativePath, TrackedIssue issue) {
    return new LocalOnlyIssue(issue.getId(), serverRelativePath, issue.getTextRangeWithHash(), issue.getLineWithHash(),
      issue.getRuleKey(), issue.getMessage(), null);
  }

  private static TrackedIssue updateTrackedIssueWithServerData(TrackedIssue trackedIssue, ServerIssue<?> serverIssue) {
    var serverSeverity = serverIssue.getUserSeverity();
    var severity = serverSeverity != null ? serverSeverity : trackedIssue.getSeverity();
    var impacts = serverIssue.getImpacts().isEmpty() ? trackedIssue.getImpacts() : serverIssue.getImpacts();
    var status = IssueMapper.mapStatus(serverIssue.getResolutionStatus());
    return new TrackedIssue(trackedIssue.getId(), trackedIssue.getMessage(), serverIssue.getCreationDate(),
      serverIssue.isResolved(), severity, serverIssue.getType(), serverIssue.getRuleKey(), trackedIssue.getTextRangeWithHash(),
      trackedIssue.getLineWithHash(), serverIssue.getKey(), impacts, trackedIssue.getFlows(),
      trackedIssue.getQuickFixes(), trackedIssue.getVulnerabilityProbability(), trackedIssue.getHotspotStatus(), status, trackedIssue.getRuleDescriptionContextKey(),
      trackedIssue.getCleanCodeAttribute(), trackedIssue.getFileUri());
  }

  private static TrackedIssue updateRawHotspotWithServerData(TrackedIssue trackedHotspot, ServerHotspot serverHotspot) {
    return new TrackedIssue(trackedHotspot.getId(), trackedHotspot.getMessage(), serverHotspot.getCreationDate(),
      serverHotspot.getStatus().isResolved(), trackedHotspot.getSeverity(), RuleType.SECURITY_HOTSPOT, trackedHotspot.getRuleKey(),
      trackedHotspot.getTextRangeWithHash(), trackedHotspot.getLineWithHash(),
      serverHotspot.getKey(), trackedHotspot.getImpacts(), trackedHotspot.getFlows(), trackedHotspot.getQuickFixes(),
      serverHotspot.getVulnerabilityProbability(), HotspotStatus.valueOf(serverHotspot.getStatus().name()), null, trackedHotspot.getRuleDescriptionContextKey(),
      trackedHotspot.getCleanCodeAttribute(), trackedHotspot.getFileUri());
  }

  private static TrackedIssue updateTrackedIssueWithLocalOnlyIssueData(TrackedIssue trackedIssue, LocalOnlyIssue localOnlyIssue) {
    var resolution = localOnlyIssue.getResolution();
    ResolutionStatus status = null;
    if (resolution != null) {
      status = IssueMapper.mapStatus(resolution.getStatus());
    }
    return new TrackedIssue(trackedIssue.getId(), trackedIssue.getMessage(), trackedIssue.getIntroductionDate(),
      resolution != null, trackedIssue.getSeverity(), trackedIssue.getType(), trackedIssue.getRuleKey(), trackedIssue.getTextRangeWithHash(),
      trackedIssue.getLineWithHash(), trackedIssue.getServerKey(), trackedIssue.getImpacts(), trackedIssue.getFlows(),
      trackedIssue.getQuickFixes(), trackedIssue.getVulnerabilityProbability(), trackedIssue.getHotspotStatus(), status, trackedIssue.getRuleDescriptionContextKey(),
      trackedIssue.getCleanCodeAttribute(), trackedIssue.getFileUri());
  }

  private MatchingSession startMatchingSession(String configurationScopeId, Set<Path> fileRelativePaths, Set<URI> fileUris,
    Function<String, EditorContent> editorContentProvider, Set<String> activeRuleKeys) {
    var fixedSince = Instant.now().minus(KnownFindingsRepository.FIXED_ISSUE_RETENTION);
    var issuesByRelativePath = fileRelativePaths.stream()
      .collect(toMap(Function.identity(), relativePath -> knownFindingsRepository.loadIssuesForFile(configurationScopeId, relativePath, fixedSince)));
    var hotspotsByRelativePath = fileRelativePaths.stream()
      .collect(toMap(Function.identity(), relativePath -> knownFindingsRepository.loadSecurityHotspotsForFile(configurationScopeId, relativePath)));
    var introductionDateProvider = getIntroductionDateProvider(configurationScopeId, fileRelativePaths, fileUris, editorContentProvider);
    var previousFindings = new KnownFindings(issuesByRelativePath, hotspotsByRelativePath);
    return new MatchingSession(previousFindings, introductionDateProvider, activeRuleKeys);
  }

  private IntroductionDateProvider getIntroductionDateProvider(String configurationScopeId, Set<Path> fileRelativePaths, Set<URI> fileUris,
    Function<String, EditorContent> editorContentProvider) {
    var baseDir = getBaseDir(configurationScopeId);
    if (baseDir != null) {
      try {
        var newCodeDefinition = newCodeService.getFullNewCodeDefinition(configurationScopeId);
        var thresholdDate = newCodeDefinition.map(NewCodeDefinition::getThresholdDate).orElse(NewCodeDefinition.withAlwaysNew().getThresholdDate());
        var blameResult = gitService.getBlameResult(baseDir, fileRelativePaths, fileUris, editorContentProvider, thresholdDate);
        return (filePath, lineNumbers) -> determineIntroductionDate(filePath, lineNumbers, blameResult);
      } catch (GitException e) {
        LOG.info("Could not get git blame data for file {} in {}. ", e.getPath(), configurationScopeId);
      } catch (Exception e) {
        LOG.error("Cannot access blame info for " + configurationScopeId, e);
      }
    }
    LOG.debug("Git blame is not working. Falling back to detection date as the introduction date");
    // we keep the detection date as the introduction date
    return (filePath, lineNumber) -> Instant.now();
  }

  @CheckForNull
  private Path getBaseDir(String configurationScopeId) {
    try {
      return client.getBaseDir(new GetBaseDirParams(configurationScopeId)).join().getBaseDir();
    } catch (Exception e) {
      LOG.error("Error when requesting the base dir", e);
      return null;
    }
  }

  private static Instant determineIntroductionDate(Path path, Collection<Integer> lineNumbers, MultiFileBlameResult multiFileBlameResult) {
    return multiFileBlameResult.getLatestChangeDateForLinesInFile(path, lineNumbers).orElse(Instant.now());
  }

  private record AnalysisMatchingSession(MatchingSession session, Map<Path, URI> fileUrisByPath) {
  }

  private record MatchingResult(Map<Path, List<TrackedIssue>> issuesToReport,
    Map<Path, List<TrackedIssue>> hotspotsToReport) {
  }
}

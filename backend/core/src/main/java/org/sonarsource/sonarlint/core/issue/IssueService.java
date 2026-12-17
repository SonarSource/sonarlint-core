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
package org.sonarsource.sonarlint.core.issue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseError;
import org.sonarsource.sonarlint.core.SonarQubeClientManager;
import org.sonarsource.sonarlint.core.active.rules.ActiveRulesService;
import org.sonarsource.sonarlint.core.commons.Binding;
import org.sonarsource.sonarlint.core.commons.ImpactSeverity;
import org.sonarsource.sonarlint.core.commons.LocalOnlyIssue;
import org.sonarsource.sonarlint.core.commons.NewCodeDefinition;
import org.sonarsource.sonarlint.core.commons.Transition;
import org.sonarsource.sonarlint.core.commons.progress.SonarLintCancelMonitor;
import org.sonarsource.sonarlint.core.event.LocalOnlyIssueStatusChangedEvent;
import org.sonarsource.sonarlint.core.event.LocalOnlyIssuesReopenedEvent;
import org.sonarsource.sonarlint.core.event.ServerIssueStatusChangedEvent;
import org.sonarsource.sonarlint.core.event.ServerTaintIssueStatusChangedEvent;
import org.sonarsource.sonarlint.core.event.SonarServerEventReceivedEvent;
import org.sonarsource.sonarlint.core.mode.SeverityModeService;
import org.sonarsource.sonarlint.core.newcode.NewCodeService;
import org.sonarsource.sonarlint.core.remediation.aicodefix.AiCodeFixService;
import org.sonarsource.sonarlint.core.reporting.FindingReportingService;
import org.sonarsource.sonarlint.core.repository.config.ConfigurationRepository;
import org.sonarsource.sonarlint.core.rpc.protocol.SonarLintRpcErrorCode;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.issue.CheckStatusChangePermittedResponse;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.issue.EffectiveIssueDetailsDto;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.issue.ReopenAllIssuesForFileParams;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.issue.ResolutionStatus;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.rules.ImpactDto;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.tracking.TaintVulnerabilityDto;
import org.sonarsource.sonarlint.core.rpc.protocol.client.issue.RaisedFindingDto;
import org.sonarsource.sonarlint.core.rpc.protocol.client.issue.RaisedIssueDto;
import org.sonarsource.sonarlint.core.rpc.protocol.common.IssueSeverity;
import org.sonarsource.sonarlint.core.rpc.protocol.common.RuleType;
import org.sonarsource.sonarlint.core.rpc.protocol.common.SoftwareQuality;
import org.sonarsource.sonarlint.core.rules.RuleDetails;
import org.sonarsource.sonarlint.core.rules.RuleDetailsAdapter;
import org.sonarsource.sonarlint.core.rules.RuleNotFoundException;
import org.sonarsource.sonarlint.core.serverapi.ServerApi;
import org.sonarsource.sonarlint.core.serverapi.exception.NotFoundException;
import org.sonarsource.sonarlint.core.serverapi.proto.sonarqube.ws.Issues;
import org.sonarsource.sonarlint.core.serverapi.push.IssueChangedEvent;
import org.sonarsource.sonarlint.core.serverconnection.issues.LocalOnlyIssuesRepository;
import org.sonarsource.sonarlint.core.serverconnection.issues.ServerFinding;
import org.sonarsource.sonarlint.core.serverconnection.issues.ServerIssue;
import org.sonarsource.sonarlint.core.serverconnection.issues.ServerTaintIssue;
import org.sonarsource.sonarlint.core.storage.StorageService;
import org.sonarsource.sonarlint.core.tracking.LocalOnlyIssueRepository;
import org.sonarsource.sonarlint.core.tracking.TaintVulnerabilityTrackingService;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;

public class IssueService {
  private static final String STATUS_CHANGE_PERMISSION_MISSING_REASON = "Marking an issue as resolved requires the 'Administer Issues' permission";
  private static final String UNSUPPORTED_LOCAL_ONLY_STATUS_CHANGE_REASON = "Marking a local-only issue as resolved requires a SonarQube Server connection";
  private static final List<ResolutionStatus> LOCAL_ONLY_RESOLUTION_STATUSES = List.of(ResolutionStatus.ACCEPT, ResolutionStatus.FALSE_POSITIVE);
  private static final List<ResolutionStatus> SERVER_ACCEPTED_RESOLUTION_STATUSES = List.of(ResolutionStatus.ACCEPT, ResolutionStatus.FALSE_POSITIVE);
  private static final List<ResolutionStatus> SERVER_WONT_FIX_RESOLUTION_STATUSES = List.of(ResolutionStatus.WONT_FIX, ResolutionStatus.FALSE_POSITIVE);
  private static final Map<ResolutionStatus, Transition> transitionByResolutionStatus = Map.of(
    ResolutionStatus.ACCEPT, Transition.ACCEPT,
    ResolutionStatus.WONT_FIX, Transition.WONT_FIX,
    ResolutionStatus.FALSE_POSITIVE, Transition.FALSE_POSITIVE);

  private final ConfigurationRepository configurationRepository;
  private final SonarQubeClientManager sonarQubeClientManager;
  private final StorageService storageService;
  private final LocalOnlyIssueRepository localOnlyIssueRepository;
  private final ApplicationEventPublisher eventPublisher;
  private final FindingReportingService findingReportingService;
  private final SeverityModeService severityModeService;
  private final NewCodeService newCodeService;
  private final ActiveRulesService activeRulesService;
  private final TaintVulnerabilityTrackingService taintVulnerabilityTrackingService;
  private final AiCodeFixService aiCodeFixService;
  private final LocalOnlyIssuesRepository localOnlyIssuesRepository;

  public IssueService(ConfigurationRepository configurationRepository, SonarQubeClientManager sonarQubeClientManager, StorageService storageService,
    LocalOnlyIssueRepository localOnlyIssueRepository, ApplicationEventPublisher eventPublisher,
    FindingReportingService findingReportingService, SeverityModeService severityModeService, NewCodeService newCodeService, ActiveRulesService activeRulesService,
    TaintVulnerabilityTrackingService taintVulnerabilityTrackingService, AiCodeFixService aiCodeFixService, LocalOnlyIssuesRepository localOnlyIssuesRepository) {
    this.configurationRepository = configurationRepository;
    this.sonarQubeClientManager = sonarQubeClientManager;
    this.storageService = storageService;
    this.localOnlyIssueRepository = localOnlyIssueRepository;
    this.eventPublisher = eventPublisher;
    this.findingReportingService = findingReportingService;
    this.severityModeService = severityModeService;
    this.newCodeService = newCodeService;
    this.activeRulesService = activeRulesService;
    this.taintVulnerabilityTrackingService = taintVulnerabilityTrackingService;
    this.aiCodeFixService = aiCodeFixService;
    this.localOnlyIssuesRepository = localOnlyIssuesRepository;
  }

  public void changeStatus(String configurationScopeId, String issueKey, ResolutionStatus newStatus, boolean isTaintIssue, SonarLintCancelMonitor cancelMonitor) {
    var binding = configurationRepository.getEffectiveBindingOrThrow(configurationScopeId);
    var reviewStatus = transitionByResolutionStatus.get(newStatus);
    var projectServerIssueStore = storageService.binding(binding).findings();
    boolean isServerIssue = projectServerIssueStore.containsIssue(issueKey);
    if (isServerIssue) {
      transitionServerIssue(configurationScopeId, binding, issueKey, reviewStatus, isTaintIssue, cancelMonitor);
    } else {
      var serverConnection = sonarQubeClientManager.getValidClientOrThrow(binding.connectionId());
      var localIssueOpt = asUUID(issueKey).flatMap(localOnlyIssueRepository::findByKey);
      if (localIssueOpt.isEmpty()) {
        // this happens in case if VS client trying to change status of the issue for Roslyn analysed language
        // since analysis was executed outside the backend on the client side we trust client to provide valid issue key
        try {
          serverConnection.withClientApi(serverApi -> serverApi.issue().changeStatus(issueKey, reviewStatus, cancelMonitor));
          return;
        } catch (NotFoundException ex) {
          throw issueNotFoundException(issueKey);
        }
      }
      var coreStatus = org.sonarsource.sonarlint.core.commons.IssueStatus.valueOf(newStatus.name());
      var issue = localIssueOpt.get();
      issue.resolve(coreStatus);
      var allIssues = localOnlyIssuesRepository.loadAll(configurationScopeId);
      serverConnection.withClientApi(serverApi -> serverApi.issue()
        .anticipatedTransitions(binding.sonarProjectKey(), concat(allIssues, issue), cancelMonitor));
      localOnlyIssuesRepository.storeLocalOnlyIssue(configurationScopeId, issue);
      eventPublisher.publishEvent(new LocalOnlyIssueStatusChangedEvent(configurationScopeId, issue.getId(), issue.getRuleKey(), reviewStatus));
    }
  }

  private static List<LocalOnlyIssue> concat(List<LocalOnlyIssue> issues, LocalOnlyIssue issue) {
    return Stream.concat(issues.stream(), Stream.of(issue)).toList();
  }

  public boolean checkAnticipatedStatusChangeSupported(String configScopeId) {
    var binding = configurationRepository.getEffectiveBindingOrThrow(configScopeId);
    var connectionId = binding.connectionId();
    return sonarQubeClientManager.getValidClientOrThrow(binding.connectionId())
      .withClientApiAndReturn(serverApi -> checkAnticipatedStatusChangeSupported(serverApi, connectionId));
  }

  private boolean checkAnticipatedStatusChangeSupported(ServerApi api, String connectionId) {
    return !api.isSonarCloud() && storageService.connection(connectionId).serverInfo().read().isPresent();
  }

  public CheckStatusChangePermittedResponse checkStatusChangePermitted(String connectionId, String issueKey, SonarLintCancelMonitor cancelMonitor) {
    return sonarQubeClientManager.getValidClientOrThrow(connectionId).withClientApiAndReturn(serverApi -> asUUID(issueKey)
      .flatMap(localOnlyIssueRepository::findByKey)
      .map(r -> {
        // For anticipated issues we currently don't get the information from SonarQube (as there is no web API
        // endpoint) regarding the available transitions. SonarCloud doesn't provide it currently anyway.
        List<ResolutionStatus> statuses = List.of();
        if (checkAnticipatedStatusChangeSupported(serverApi, connectionId)) {
          statuses = LOCAL_ONLY_RESOLUTION_STATUSES;
        }

        return toResponse(statuses, UNSUPPORTED_LOCAL_ONLY_STATUS_CHANGE_REASON);
      })
      .orElseGet(() -> {
        var issue = serverApi.issue().searchByKey(issueKey, cancelMonitor);
        return toResponse(getAdministerIssueTransitions(issue), STATUS_CHANGE_PERMISSION_MISSING_REASON);
      }));
  }

  private static CheckStatusChangePermittedResponse toResponse(List<ResolutionStatus> statuses, String reason) {
    var permitted = !statuses.isEmpty();

    // No status available means it is not permitted or not supported (e.g. SonarCloud for anticipated issues)
    return new CheckStatusChangePermittedResponse(permitted, permitted ? null : reason, statuses);
  }

  private static List<ResolutionStatus> getAdministerIssueTransitions(Issues.Issue issue) {
    // the 2 required transitions are not available when the 'Administer Issues' permission is missing
    // normally the 'Browse' permission is also required, but we assume it's present as the client knows the issue key
    var possibleTransitions = new HashSet<>(issue.getTransitions().getTransitionsList());

    if (possibleTransitions.containsAll(toTransitionStatus(SERVER_ACCEPTED_RESOLUTION_STATUSES))) {
      return SERVER_ACCEPTED_RESOLUTION_STATUSES;
    }

    // No transitions meaning you're not allowed. That's it.
    return possibleTransitions.containsAll(toTransitionStatus(SERVER_WONT_FIX_RESOLUTION_STATUSES))
      ? SERVER_WONT_FIX_RESOLUTION_STATUSES
      : List.of();
  }

  private static Set<String> toTransitionStatus(List<ResolutionStatus> resolutions) {
    return resolutions.stream()
      .map(resolution -> transitionByResolutionStatus.get(resolution).getStatus())
      .collect(Collectors.toSet());
  }

  public void addComment(String configurationScopeId, String issueKey, String text, SonarLintCancelMonitor cancelMonitor) {
    var binding = configurationRepository.getEffectiveBindingOrThrow(configurationScopeId);
    var projectServerIssueStore = storageService.binding(binding).findings();
    boolean isServerIssue = projectServerIssueStore.containsIssue(issueKey);
    if (isServerIssue) {
      addCommentOnServerIssue(configurationScopeId, issueKey, text, cancelMonitor);
    } else {
      var optionalId = asUUID(issueKey);
      if (optionalId.isPresent()) {
        setCommentOnLocalOnlyIssue(configurationScopeId, optionalId.get(), text, cancelMonitor);
      } else {
        // this happens in case if VS client trying to add comment of the issue for Roslyn analysed language
        // since analysis was executed outside the backend on the client side we trust client to provide valid issue key
        try {
          addCommentOnServerIssue(configurationScopeId, issueKey, text, cancelMonitor);
        } catch (NotFoundException ex) {
          throw issueNotFoundException(issueKey);
        }
      }
    }
  }

  public boolean reopenIssue(String configurationScopeId, String issueId, boolean isTaintIssue, SonarLintCancelMonitor cancelMonitor) {
    var binding = configurationRepository.getEffectiveBindingOrThrow(configurationScopeId);
    var projectServerIssueStore = storageService.binding(binding).findings();
    boolean isServerIssue = projectServerIssueStore.containsIssue(issueId);
    if (isServerIssue) {
      return transitionServerIssue(configurationScopeId, binding, issueId, Transition.REOPEN, isTaintIssue, cancelMonitor);
    } else {
      return reopenLocalIssue(issueId, configurationScopeId, cancelMonitor);
    }
  }

  public boolean reopenAllIssuesForFile(ReopenAllIssuesForFileParams params, SonarLintCancelMonitor cancelMonitor) {
    var configurationScopeId = params.getConfigurationScopeId();
    var ideRelativePath = params.getIdeRelativePath();
    return reopenLocalOnlyIssues(
      configurationScopeId,
      issue -> isForFile(issue, ideRelativePath),
      () -> localOnlyIssuesRepository.removeAllIssuesForFile(configurationScopeId, ideRelativePath),
      cancelMonitor);
  }

  private boolean reopenLocalOnlyIssues(
    String configurationScopeId,
    Predicate<LocalOnlyIssue> isReopened,
    Supplier<List<UUID>> removeLocally,
    SonarLintCancelMonitor cancelMonitor) {
    var allIssues = localOnlyIssuesRepository.loadAll(configurationScopeId);
    var issuesToSync = allIssues.stream().filter(isReopened.negate()).toList();
    var binding = configurationRepository.getEffectiveBindingOrThrow(configurationScopeId);
    var sonarProjectKey = binding.sonarProjectKey();
    sonarQubeClientManager.getValidClientOrThrow(binding.connectionId())
      .withClientApi(serverApi -> syncAnticipatedTransitions(serverApi, sonarProjectKey, issuesToSync, cancelMonitor));
    var removedIds = removeLocally.get();
    if (removedIds.isEmpty()) {
      return false;
    }
    eventPublisher.publishEvent(new LocalOnlyIssuesReopenedEvent(configurationScopeId, removedIds));
    return true;
  }

  private static void syncAnticipatedTransitions(ServerApi serverApi, String sonarProjectKey, List<LocalOnlyIssue> issuesToSync, SonarLintCancelMonitor cancelMonitor) {
    serverApi.issue().anticipatedTransitions(sonarProjectKey, issuesToSync, cancelMonitor);
  }

  private static boolean isForFile(LocalOnlyIssue issue, Path ideRelativePath) {
    return issue.getServerRelativePath().toString().equals(ideRelativePath.toString());
  }

  private static boolean hasId(LocalOnlyIssue issue, UUID issueUuid) {
    return issue.getId().equals(issueUuid);
  }

  private void setCommentOnLocalOnlyIssue(String configurationScopeId, UUID issueId, String comment, SonarLintCancelMonitor cancelMonitor) {
    var optionalLocalOnlyIssue = localOnlyIssuesRepository.find(issueId);
    if (optionalLocalOnlyIssue.isPresent()) {
      var commentedIssue = optionalLocalOnlyIssue.get();
      var resolution = commentedIssue.getResolution();
      if (resolution != null) {
        resolution.setComment(comment);
        var issuesToSync = new ArrayList<>(localOnlyIssuesRepository.loadAll(configurationScopeId));
        issuesToSync.replaceAll(issue -> issue.getId().equals(issueId) ? commentedIssue : issue);
        var binding = configurationRepository.getEffectiveBindingOrThrow(configurationScopeId);
        sonarQubeClientManager.getValidClientOrThrow(binding.connectionId())
          .withClientApi(serverApi -> serverApi.issue().anticipatedTransitions(binding.sonarProjectKey(), issuesToSync, cancelMonitor));
        localOnlyIssuesRepository.storeLocalOnlyIssue(configurationScopeId, commentedIssue);
      }
    } else {
      throw issueNotFoundException(issueId.toString());
    }
  }

  private static ResponseErrorException issueNotFoundException(String issueId) {
    var error = new ResponseError(SonarLintRpcErrorCode.ISSUE_NOT_FOUND, "Issue key " + issueId + " was not found", issueId);
    throw new ResponseErrorException(error);
  }

  private void addCommentOnServerIssue(String configurationScopeId, String issueKey, String comment, SonarLintCancelMonitor cancelMonitor) {
    var binding = configurationRepository.getEffectiveBindingOrThrow(configurationScopeId);
    sonarQubeClientManager.getValidClientOrThrow(binding.connectionId())
      .withClientApi(serverApi -> serverApi.issue().addComment(issueKey, comment, cancelMonitor));
  }

  private boolean transitionServerIssue(String configurationScopeId, Binding binding, String issueKey, Transition transition,
    boolean isTaintIssue, SonarLintCancelMonitor cancelMonitor) {
    var result = sonarQubeClientManager.getValidClientOrThrow(binding.connectionId())
      .withClientApiAndReturn(serverApi -> applyServerIssueTransition(
        serverApi, configurationScopeId, binding, issueKey, transition, isTaintIssue, cancelMonitor));
    return Boolean.TRUE.equals(result);
  }

  private boolean applyServerIssueTransition(ServerApi serverApi, String configurationScopeId, Binding binding, String issueKey, Transition transition,
    boolean isTaintIssue, SonarLintCancelMonitor cancelMonitor) {
    serverApi.issue().changeStatus(issueKey, transition, cancelMonitor);
    var isResolved = transition != Transition.REOPEN;
    storageService.binding(binding).findings().updateIssueResolutionStatus(issueKey, isTaintIssue, isResolved)
      .ifPresent(finding -> publishServerFindingStatusChanged(configurationScopeId, binding, finding, transition));
    return true;
  }

  private void publishServerFindingStatusChanged(String configurationScopeId, Binding binding, ServerFinding finding, Transition transition) {
    if (finding instanceof ServerTaintIssue taintIssue) {
      eventPublisher.publishEvent(new ServerTaintIssueStatusChangedEvent(binding.connectionId(), binding.sonarProjectKey(), taintIssue));
    } else if (finding instanceof ServerIssue<?> serverIssue) {
      eventPublisher.publishEvent(new ServerIssueStatusChangedEvent(configurationScopeId, serverIssue.getKey(), serverIssue.getRuleKey(), transition));
    }
  }

  private boolean reopenLocalIssue(String issueId, String configurationScopeId, SonarLintCancelMonitor cancelMonitor) {
    return asUUID(issueId)
      .map(issueUuid -> reopenLocalIssueById(configurationScopeId, issueUuid, cancelMonitor))
      .orElse(false);
  }

  private boolean reopenLocalIssueById(String configurationScopeId, UUID issueUuid, SonarLintCancelMonitor cancelMonitor) {
    return reopenLocalOnlyIssues(
      configurationScopeId,
      issue -> hasId(issue, issueUuid),
      () -> removeSingleLocalOnlyIssue(configurationScopeId, issueUuid),
      cancelMonitor);
  }

  private List<UUID> removeSingleLocalOnlyIssue(String configurationScopeId, UUID issueUuid) {
    var removed = localOnlyIssuesRepository.removeIssue(configurationScopeId, issueUuid);
    return removed ? List.of(issueUuid) : List.of();
  }

  public EffectiveIssueDetailsDto getEffectiveIssueDetails(String configurationScopeId, UUID findingId, SonarLintCancelMonitor cancelMonitor)
    throws IssueNotFoundException, RuleNotFoundException {
    var effectiveBinding = configurationRepository.getEffectiveBinding(configurationScopeId);
    String connectionId = null;
    if (effectiveBinding.isPresent()) {
      connectionId = effectiveBinding.get().connectionId();
    }
    var isMQRMode = severityModeService.isMQRModeForConnection(connectionId);
    var newCodeDefinition = newCodeService.getFullNewCodeDefinition(configurationScopeId).orElseGet(NewCodeDefinition::withAlwaysNew);
    var aiCodeFixFeature = effectiveBinding.flatMap(aiCodeFixService::getFeature);
    var maybeIssue = findingReportingService.findReportedIssue(findingId, newCodeDefinition, isMQRMode, aiCodeFixFeature);
    var maybeHotspot = findingReportingService.findReportedHotspot(findingId, newCodeDefinition, isMQRMode);
    var maybeTaint = taintVulnerabilityTrackingService.getTaintVulnerability(configurationScopeId, findingId, cancelMonitor);

    if (maybeIssue != null) {
      return getFindingDetails(maybeIssue, configurationScopeId, cancelMonitor);
    } else if (maybeHotspot != null) {
      return getFindingDetails(maybeHotspot, configurationScopeId, cancelMonitor);
    } else if (maybeTaint.isPresent()) {
      return getTaintDetails(maybeTaint.get(), configurationScopeId, cancelMonitor);
    }
    throw new IssueNotFoundException("Failed to retrieve finding details. Finding with key '"
      + findingId + "' not found.", findingId);
  }

  private EffectiveIssueDetailsDto getFindingDetails(RaisedFindingDto finding, String configurationScopeId, SonarLintCancelMonitor cancelMonitor) throws RuleNotFoundException {
    var ruleKey = finding.getRuleKey();
    var ruleDetails = activeRulesService.getActiveRuleDetails(configurationScopeId, ruleKey, cancelMonitor);
    var ruleDetailsEnrichedWithActualIssueSeverity = RuleDetails.merging(ruleDetails, finding);
    var effectiveRuleDetails = RuleDetailsAdapter.transform(ruleDetailsEnrichedWithActualIssueSeverity, finding.getRuleDescriptionContextKey());
    return new EffectiveIssueDetailsDto(ruleKey, effectiveRuleDetails.getName(), effectiveRuleDetails.getLanguage(),
      // users cannot customize vulnerability probability
      effectiveRuleDetails.getVulnerabilityProbability(),
      effectiveRuleDetails.getDescription(), effectiveRuleDetails.getParams(), finding.getSeverityMode(), finding.getRuleDescriptionContextKey());
  }

  private EffectiveIssueDetailsDto getTaintDetails(TaintVulnerabilityDto finding, String configurationScopeId, SonarLintCancelMonitor cancelMonitor) throws RuleNotFoundException {
    var ruleKey = finding.getRuleKey();
    var ruleDetails = activeRulesService.getActiveRuleDetails(configurationScopeId, ruleKey, cancelMonitor);
    var ruleDetailsEnrichedWithActualIssueSeverity = RuleDetails.merging(ruleDetails, finding);
    var effectiveRuleDetails = RuleDetailsAdapter.transform(ruleDetailsEnrichedWithActualIssueSeverity, finding.getRuleDescriptionContextKey());
    return new EffectiveIssueDetailsDto(ruleKey, effectiveRuleDetails.getName(), effectiveRuleDetails.getLanguage(),
      effectiveRuleDetails.getVulnerabilityProbability(),
      effectiveRuleDetails.getDescription(), effectiveRuleDetails.getParams(), finding.getSeverityMode(), finding.getRuleDescriptionContextKey());
  }

  @EventListener
  public void onServerEventReceived(SonarServerEventReceivedEvent eventReceived) {
    var connectionId = eventReceived.getConnectionId();
    var serverEvent = eventReceived.getEvent();
    if (serverEvent instanceof IssueChangedEvent issueChangedEvent) {
      handleEvent(connectionId, issueChangedEvent);
    }
  }

  private void handleEvent(String connectionId, IssueChangedEvent event) {
    updateProjectIssueStorage(connectionId, event);
    republishPreviouslyRaisedIssues(connectionId, event);
  }

  private void republishPreviouslyRaisedIssues(String connectionId, IssueChangedEvent event) {
    var isMQRMode = severityModeService.isMQRModeForConnection(connectionId);
    var boundScopes = configurationRepository.getBoundScopesToConnectionAndSonarProject(connectionId, event.getProjectKey());
    boundScopes.forEach(scope -> {
      var scopeId = scope.getConfigScopeId();
      findingReportingService.updateAndReportIssues(scopeId, previouslyRaisedIssue -> raisedIssueUpdater(previouslyRaisedIssue, isMQRMode, event));
    });
  }

  public static RaisedIssueDto raisedIssueUpdater(RaisedIssueDto previouslyRaisedIssue, boolean isMQRMode, IssueChangedEvent event) {
    var updatedIssue = previouslyRaisedIssue;
    var resolved = event.getResolved();
    var userSeverity = event.getUserSeverity();
    var userType = event.getUserType();
    var impactedIssueKeys = event.getImpactedIssues().stream().map(IssueChangedEvent.Issue::getIssueKey).collect(Collectors.toSet());
    if (resolved != null) {
      UnaryOperator<RaisedIssueDto> issueUpdater = it -> it.builder().withResolution(resolved).buildIssue();
      updatedIssue = updateIssue(updatedIssue, impactedIssueKeys, issueUpdater);
    }
    if (updatedIssue.getSeverityMode().isLeft()) {
      // if the event does not match the local severity mode, we skip updating as we would only have partial information
      // the data will be updated at the next sync
      var standardModeDetails = updatedIssue.getSeverityMode().getLeft();
      if (userSeverity != null) {
        UnaryOperator<RaisedIssueDto> issueUpdater = it -> it.builder().withStandardModeDetails(IssueSeverity.valueOf(userSeverity.name()), standardModeDetails.getType())
          .buildIssue();
        updatedIssue = updateIssue(updatedIssue, impactedIssueKeys, issueUpdater);
      }
      if (userType != null) {
        UnaryOperator<RaisedIssueDto> issueUpdater = it -> it.builder().withStandardModeDetails(standardModeDetails.getSeverity(), RuleType.valueOf(userType.name()))
          .buildIssue();
        updatedIssue = updateIssue(updatedIssue, impactedIssueKeys, issueUpdater);
      }
    }
    for (var issue : event.getImpactedIssues()) {
      if (!issue.getImpacts().isEmpty() && isMQRMode && updatedIssue.getSeverityMode().isRight()) {
        var mqrModeDetails = updatedIssue.getSeverityMode().getRight();
        var impacts = issue.getImpacts().entrySet().stream()
          .map(impact -> new ImpactDto(
            SoftwareQuality.valueOf(impact.getKey().name()),
            org.sonarsource.sonarlint.core.rpc.protocol.common.ImpactSeverity.valueOf(impact.getValue().name())))
          .toList();
        UnaryOperator<RaisedIssueDto> issueUpdater = it -> it.builder()
          .withMQRModeDetails(mqrModeDetails.getCleanCodeAttribute(), mergeImpacts(it.getSeverityMode().getRight().getImpacts(), impacts)).buildIssue();
        updatedIssue = updateIssue(updatedIssue, impactedIssueKeys, issueUpdater);
      }

    }
    return updatedIssue;
  }

  private static List<ImpactDto> mergeImpacts(List<ImpactDto> currentImpacts, List<ImpactDto> overriddenImpacts) {
    var mergedImpacts = new ArrayList<>(currentImpacts);
    for (var impact : overriddenImpacts) {
      mergedImpacts.removeIf(i -> i.getSoftwareQuality().equals(impact.getSoftwareQuality()));
      mergedImpacts.add(new ImpactDto(impact.getSoftwareQuality(), impact.getImpactSeverity()));
    }

    return mergedImpacts;
  }

  private static RaisedIssueDto updateIssue(RaisedIssueDto issue, Set<String> impactedIssueKeys, UnaryOperator<RaisedIssueDto> issueUpdater) {
    var serverKey = issue.getServerKey();
    if (serverKey != null && impactedIssueKeys.contains(serverKey)) {
      return issueUpdater.apply(issue);
    }
    return issue;
  }

  private void updateProjectIssueStorage(String connectionId, IssueChangedEvent event) {
    var findingsStorage = storageService.connection(connectionId).project(event.getProjectKey()).findings();
    event.getImpactedIssues().forEach(issue -> findingsStorage.updateIssue(issue.getIssueKey(), storedIssue -> {
      var userSeverity = event.getUserSeverity();
      if (userSeverity != null) {
        storedIssue.setUserSeverity(userSeverity);
      }
      var userType = event.getUserType();
      if (userType != null) {
        storedIssue.setType(userType);
      }
      var resolved = event.getResolved();
      if (resolved != null) {
        storedIssue.setResolved(resolved);
      }
      var impacts = issue.getImpacts();
      if (!impacts.isEmpty()) {
        storedIssue.setImpacts(mergeImpacts(storedIssue.getImpacts(), impacts));
      }
    }));
  }

  private static Map<org.sonarsource.sonarlint.core.commons.SoftwareQuality, ImpactSeverity> mergeImpacts(
    Map<org.sonarsource.sonarlint.core.commons.SoftwareQuality, ImpactSeverity> defaultImpacts,
    Map<org.sonarsource.sonarlint.core.commons.SoftwareQuality, ImpactSeverity> overriddenImpacts) {
    var mergedImpacts = new EnumMap<org.sonarsource.sonarlint.core.commons.SoftwareQuality, ImpactSeverity>(org.sonarsource.sonarlint.core.commons.SoftwareQuality.class);
    if (!defaultImpacts.isEmpty()) {
      mergedImpacts = new EnumMap<>(defaultImpacts);
    }

    for (var entry : overriddenImpacts.entrySet()) {
      var quality = org.sonarsource.sonarlint.core.commons.SoftwareQuality.valueOf(entry.getKey().name());
      var severity = ImpactSeverity.mapSeverity(entry.getValue().name());
      mergedImpacts.put(quality, severity);
    }

    return Collections.unmodifiableMap(mergedImpacts);
  }

  private static Optional<UUID> asUUID(String key) {
    try {
      return Optional.of(UUID.fromString(key));
    } catch (Exception e) {
      return Optional.empty();
    }
  }
}

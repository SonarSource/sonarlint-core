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

import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.sonarsource.sonarlint.core.commons.Binding;
import org.sonarsource.sonarlint.core.event.MatchingSessionEndedEvent.IssueSummary;
import org.sonarsource.sonarlint.core.repository.config.ConfigurationRepository;
import org.sonarsource.sonarlint.core.serverconnection.issues.LocalOnlyIssuesRepository;
import org.sonarsource.sonarlint.core.storage.StorageService;

public class IssueResolutionLookup {

  private final ConfigurationRepository configurationRepository;
  private final StorageService storageService;
  private final LocalOnlyIssuesRepository localOnlyIssuesRepository;

  public IssueResolutionLookup(
    ConfigurationRepository configurationRepository,
    StorageService storageService,
    LocalOnlyIssuesRepository localOnlyIssuesRepository) {
    this.configurationRepository = configurationRepository;
    this.storageService = storageService;
    this.localOnlyIssuesRepository = localOnlyIssuesRepository;
  }

  public List<IssueSummary> filterOpenIssues(String configurationScopeId, List<IssueSummary> issues) {
    if (issues.isEmpty()) {
      return List.of();
    }
    return configurationRepository.getEffectiveBinding(configurationScopeId)
      .map(binding -> filterOpenBoundIssues(binding, issues))
      .orElse(issues);
  }

  private List<IssueSummary> filterOpenBoundIssues(Binding binding, List<IssueSummary> issues) {
    var resolvedServerKeys = findResolvedServerKeys(binding, issues);
    var resolvedLocalOnlyIds = findResolvedLocalOnlyIds(issues);
    return issues.stream()
      .filter(issue -> isOpen(issue, resolvedServerKeys, resolvedLocalOnlyIds))
      .toList();
  }

  private Set<String> findResolvedServerKeys(Binding binding, List<IssueSummary> issues) {
    var serverKeys = issues.stream()
      .map(IssueSummary::serverKey)
      .filter(Objects::nonNull)
      .collect(Collectors.toSet());
    if (serverKeys.isEmpty()) {
      return Set.of();
    }
    return storageService.binding(binding).findings().findResolvedIssueKeys(serverKeys);
  }

  private Set<UUID> findResolvedLocalOnlyIds(List<IssueSummary> issues) {
    var localOnlyIds = issues.stream()
      .filter(IssueResolutionLookup::hasNoServerKey)
      .map(IssueSummary::id)
      .toList();
    if (localOnlyIds.isEmpty()) {
      return Set.of();
    }
    return localOnlyIssuesRepository.findResolvedIssueIds(localOnlyIds);
  }

  private static boolean isOpen(IssueSummary issue, Set<String> resolvedServerKeys, Set<UUID> resolvedLocalOnlyIds) {
    var serverKey = issue.serverKey();
    if (serverKey != null) {
      return !resolvedServerKeys.contains(serverKey);
    }
    return !resolvedLocalOnlyIds.contains(issue.id());
  }

  private static boolean hasNoServerKey(IssueSummary issue) {
    return issue.serverKey() == null;
  }
}

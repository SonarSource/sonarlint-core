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
package org.sonarsource.sonarlint.core;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseError;
import org.sonarsource.sonarlint.core.commons.log.SonarLintLogger;
import org.sonarsource.sonarlint.core.commons.progress.SonarLintCancelMonitor;
import org.sonarsource.sonarlint.core.event.ConnectionConfigurationRemovedEvent;
import org.sonarsource.sonarlint.core.event.ConnectionConfigurationUpdatedEvent;
import org.sonarsource.sonarlint.core.rpc.protocol.SonarLintRpcErrorCode;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.connection.projects.SonarProjectDto;
import org.sonarsource.sonarlint.core.serverapi.component.ServerProject;
import org.sonarsource.sonarlint.core.serverapi.component.ServerProjectsCatalog;
import org.sonarsource.sonarlint.core.serverapi.exception.UnauthorizedException;
import org.springframework.context.event.EventListener;

import static org.sonarsource.sonarlint.core.commons.log.SonarLintLogger.singlePlural;

public class SonarProjectsCache {

  private static final SonarLintLogger LOG = SonarLintLogger.get();
  private final SonarQubeClientManager sonarQubeClientManager;

  private final Cache<String, CachedProjectIndex> textSearchIndexCacheByConnectionId = CacheBuilder.newBuilder()
    .expireAfterWrite(Duration.ofHours(1))
    .build();

  private final Cache<SonarProjectKey, Optional<ServerProject>> singleProjectsCache = CacheBuilder.newBuilder()
    .expireAfterWrite(Duration.ofHours(1))
    .build();

  public SonarProjectsCache(SonarQubeClientManager sonarQubeClientManager) {
    this.sonarQubeClientManager = sonarQubeClientManager;
  }

  public List<SonarProjectDto> fuzzySearchProjects(String connectionId, String searchText, SonarLintCancelMonitor cancelMonitor) {
    var trimmedSearchText = searchText.strip();
    if (trimmedSearchText.isEmpty()) {
      return List.of();
    }

    cancelMonitor.checkCanceled();
    try {
      return sonarQubeClientManager.getValidClientOrThrow(connectionId).withClientApiAndReturnThrowing(serverApi -> {
        var projects = serverApi.component().searchProjectsByNameOrKey(trimmedSearchText, cancelMonitor);
        cancelMonitor.checkCanceled();

        var exactProject = projects.stream()
          .filter(project -> trimmedSearchText.equals(project.key()))
          .findFirst()
          .or(() -> serverApi.component().getProjectByExactKey(trimmedSearchText, cancelMonitor));
        cancelMonitor.checkCanceled();

        var projectsByKey = new LinkedHashMap<String, ServerProject>();
        exactProject.ifPresent(project -> projectsByKey.put(project.key(), project));
        projects.forEach(project -> projectsByKey.putIfAbsent(project.key(), project));
        var cachedIndex = textSearchIndexCacheByConnectionId.getIfPresent(connectionId);
        // Only reuse a cached catalog that is known to be complete.
        if (cachedIndex != null && projectsByKey.size() < 10) {
          cachedIndex.searchIfComplete(trimmedSearchText)
            .forEach(project -> projectsByKey.putIfAbsent(project.key(), project));
        }
        return projectsByKey.values().stream()
          .limit(10)
          .map(project -> new SonarProjectDto(project.key(), project.name()))
          .toList();
      });
    } catch (UnauthorizedException e) {
      throw new ResponseErrorException(new ResponseError(SonarLintRpcErrorCode.UNAUTHORIZED,
        "The authorization has failed. Please check your credentials.", null));
    }
  }

  private static class SonarProjectKey {
    private final String connectionId;
    private final String projectKey;

    private SonarProjectKey(String connectionId, String projectKey) {
      this.connectionId = connectionId;
      this.projectKey = projectKey;
    }

    @Override
    public boolean equals(Object o) {
      if (this == o) {
        return true;
      }
      if (o == null || getClass() != o.getClass()) {
        return false;
      }
      var that = (SonarProjectKey) o;
      return connectionId.equals(that.connectionId) && projectKey.equals(that.projectKey);
    }

    @Override
    public int hashCode() {
      return Objects.hash(connectionId, projectKey);
    }
  }

  @EventListener
  public void connectionRemoved(ConnectionConfigurationRemovedEvent e) {
    evictAll(e.removedConnectionId());
  }

  @EventListener
  public void connectionUpdated(ConnectionConfigurationUpdatedEvent e) {
    // If connection config was modified (url, credentials, ...) then the projects the user might be able to "see" could be different
    evictAll(e.updatedConnectionId());
  }

  private void evictAll(String connectionId) {
    textSearchIndexCacheByConnectionId.invalidate(connectionId);
    // Not possible to evict only entries of the given connection, so simply evict all
    singleProjectsCache.invalidateAll();
  }

  public Optional<ServerProject> getSonarProject(String connectionId, String sonarProjectKey, SonarLintCancelMonitor cancelMonitor) {
    try {
      return singleProjectsCache.get(new SonarProjectKey(connectionId, sonarProjectKey), () -> {
        LOG.debug("Query project '{}' on connection '{}'...", sonarProjectKey, connectionId);
        try {
          return sonarQubeClientManager.withActiveClientAndReturn(connectionId,
            s -> s.component().getProject(sonarProjectKey, cancelMonitor)).orElse(Optional.empty());
        } catch (Exception e) {
          LOG.error("Error while querying project '{}' from connection '{}'", sonarProjectKey, connectionId, e);
          return Optional.empty();
        }
      });
    } catch (ExecutionException e) {
      throw new IllegalStateException(e.getCause());
    }
  }

  public TextSearchIndex<ServerProject> getTextSearchIndex(String connectionId, SonarLintCancelMonitor cancelMonitor) {
    try {
      return textSearchIndexCacheByConnectionId.get(connectionId, () -> loadProjectIndex(connectionId, cancelMonitor)).index();
    } catch (ExecutionException e) {
      throw new IllegalStateException(e.getCause());
    }
  }

  private CachedProjectIndex loadProjectIndex(String connectionId, SonarLintCancelMonitor cancelMonitor) {
    LOG.debug("Load projects from connection '{}'...", connectionId);
    ServerProjectsCatalog catalog;
    try {
      catalog = sonarQubeClientManager.withActiveClientAndReturn(connectionId,
          s -> s.component().getAllProjectsCatalog(cancelMonitor))
        .orElse(null);
    } catch (Exception e) {
      LOG.error("Error while querying projects from connection '{}'", connectionId, e);
      return CachedProjectIndex.incomplete();
    }
    if (catalog == null || catalog.projects().isEmpty()) {
      LOG.debug("No projects found for connection '{}'", connectionId);
      return CachedProjectIndex.incomplete();
    }

    var index = new TextSearchIndex<ServerProject>();
    catalog.projects().forEach(p -> index.index(p, p.key() + " " + p.name()));
    LOG.debug("Created index for {} {}", index.size(), singlePlural(index.size(), "project"));
    return new CachedProjectIndex(index, catalog.complete());
  }

  private record CachedProjectIndex(TextSearchIndex<ServerProject> index, boolean complete) {
    private static CachedProjectIndex incomplete() {
      return new CachedProjectIndex(new TextSearchIndex<>(), false);
    }

    private Set<ServerProject> searchIfComplete(String query) {
      if (!complete || index.isEmpty()) {
        return Set.of();
      }
      return index.search(query).keySet();
    }
  }

}

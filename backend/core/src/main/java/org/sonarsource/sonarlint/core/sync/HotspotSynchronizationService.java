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
package org.sonarsource.sonarlint.core.sync;

import java.net.HttpURLConnection;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.stream.Collectors;
import org.sonarsource.sonarlint.core.SonarQubeClientManager;
import org.sonarsource.sonarlint.core.commons.Binding;
import org.sonarsource.sonarlint.core.commons.api.SonarLanguage;
import org.sonarsource.sonarlint.core.commons.log.SonarLintLogger;
import org.sonarsource.sonarlint.core.commons.progress.SonarLintCancelMonitor;
import org.sonarsource.sonarlint.core.event.HotspotsSynchronizedEvent;
import org.sonarsource.sonarlint.core.hotspot.HotspotsAvailabilityService;
import org.sonarsource.sonarlint.core.languages.LanguageSupportRepository;
import org.sonarsource.sonarlint.core.serverapi.ServerApi;
import org.sonarsource.sonarlint.core.serverapi.exception.NotFoundException;
import org.sonarsource.sonarlint.core.serverapi.exception.UnexpectedServerResponseException;
import org.sonarsource.sonarlint.core.serverconnection.ConnectionStorage;
import org.sonarsource.sonarlint.core.serverconnection.HotspotDownloader;
import org.sonarsource.sonarlint.core.serverconnection.ServerHotspotUpdater;
import org.sonarsource.sonarlint.core.storage.StorageService;
import org.springframework.context.ApplicationEventPublisher;

public class HotspotSynchronizationService {
  private static final SonarLintLogger LOG = SonarLintLogger.get();
  private final StorageService storageService;
  private final LanguageSupportRepository languageSupportRepository;
  private final SonarQubeClientManager sonarQubeClientManager;
  private final HotspotsAvailabilityService hotspotsAvailabilityService;
  private final ApplicationEventPublisher eventPublisher;

  public HotspotSynchronizationService(StorageService storageService,
    LanguageSupportRepository languageSupportRepository, SonarQubeClientManager sonarQubeClientManager,
    HotspotsAvailabilityService hotspotsAvailabilityService, ApplicationEventPublisher eventPublisher) {
    this.storageService = storageService;
    this.languageSupportRepository = languageSupportRepository;
    this.sonarQubeClientManager = sonarQubeClientManager;
    this.hotspotsAvailabilityService = hotspotsAvailabilityService;
    this.eventPublisher = eventPublisher;
  }

  public void syncServerHotspotsForProject(ServerApi serverApi, String connectionId, String projectKey, String branchName, SonarLintCancelMonitor cancelMonitor) {
    var storage = storageService.connection(connectionId);
    var enabledLanguagesToSync = languageSupportRepository.getEnabledLanguagesInConnectedMode().stream().filter(SonarLanguage::shouldSyncInConnectedMode)
      .collect(Collectors.toCollection(LinkedHashSet::new));
    var hotspotsUpdater = new ServerHotspotUpdater(storage, new HotspotDownloader(enabledLanguagesToSync));
    if (serverApi.hotspot().supportHotspotsPull()) {
      LOG.info("[SYNC] Synchronizing hotspots for project '{}' on branch '{}'", projectKey, branchName);
      var hotspotApiAnswered = skipIfHotspotApiGone(connectionId, projectKey, branchName,
        () -> hotspotsUpdater.sync(serverApi.hotspot(), projectKey, branchName, enabledLanguagesToSync, cancelMonitor));
      if (hotspotApiAnswered) {
        publishHotspotsSynchronized(connectionId, projectKey, branchName);
      }
    } else {
      LOG.debug("Incremental hotspot sync is not supported. Skipping.");
    }
  }

  public void fetchProjectHotspots(Binding binding, String activeBranch, SonarLintCancelMonitor cancelMonitor) {
    var connectionId = binding.connectionId();
    var projectKey = binding.sonarProjectKey();
    sonarQubeClientManager.withActiveClient(connectionId, serverApi -> {
      var hotspotApiAnswered = skipIfHotspotApiGone(connectionId, projectKey, activeBranch,
        () -> downloadAllServerHotspots(connectionId, serverApi, projectKey, activeBranch, cancelMonitor));
      if (hotspotApiAnswered && serverApi.hotspot().supportHotspotsPull()) {
        publishHotspotsSynchronized(connectionId, projectKey, activeBranch);
      }
    });
  }

  private void publishHotspotsSynchronized(String connectionId, String projectKey, String branchName) {
    eventPublisher.publishEvent(new HotspotsSynchronizedEvent(connectionId, projectKey, branchName,
      storageService.connection(connectionId).project(projectKey).findings().hasHotspots(branchName)));
  }

  private void downloadAllServerHotspots(String connectionId, ServerApi serverApi, String projectKey, String branchName,
    SonarLintCancelMonitor cancelMonitor) {
    var storage = storageService.connection(connectionId);
    var enabledLanguagesToSync = languageSupportRepository.getEnabledLanguagesInConnectedMode().stream().filter(SonarLanguage::shouldSyncInConnectedMode)
      .collect(Collectors.toCollection(LinkedHashSet::new));
    var hotspotsUpdater = new ServerHotspotUpdater(storage, new HotspotDownloader(enabledLanguagesToSync));
    hotspotsUpdater.updateAll(serverApi.hotspot(), projectKey, branchName, enabledLanguagesToSync, cancelMonitor);
  }

  public void fetchFileHotspots(Binding binding, String activeBranch, Path serverFilePath, SonarLintCancelMonitor cancelMonitor) {
    var connectionId = binding.connectionId();
    var projectKey = binding.sonarProjectKey();
    sonarQubeClientManager.withActiveClient(connectionId, serverApi -> {
      if (serverApi.hotspot().supportHotspotsPull()) {
        LOG.debug("Skip downloading file hotspots on SonarQube Server");
        return;
      }
      skipIfHotspotApiGone(connectionId, projectKey, activeBranch,
        () -> downloadAllServerHotspotsForFile(connectionId, serverApi, projectKey, serverFilePath, activeBranch,
          cancelMonitor));
    });
  }

  /**
   * The server may not expose the hotspot API (404/410): keep syncing the other findings and keep the hotspots
   * already stored.
   *
   * @return true when the server answered the hotspot request, false when the hotspot API is gone
   */
  private boolean skipIfHotspotApiGone(String connectionId, String projectKey, String branchName, Runnable hotspotCall) {
    try {
      hotspotCall.run();
      hotspotsAvailabilityService.onHotspotApiFound(connectionId);
      return true;
    } catch (NotFoundException e) {
      logHotspotApiGone(projectKey, branchName, e);
      hotspotsAvailabilityService.onHotspotApiMissing(connectionId);
      return false;
    } catch (UnexpectedServerResponseException e) {
      if (e.getStatusCode() != HttpURLConnection.HTTP_GONE) {
        throw e;
      }
      logHotspotApiGone(projectKey, branchName, e);
      hotspotsAvailabilityService.onHotspotApiMissing(connectionId);
      return false;
    }
  }

  private static void logHotspotApiGone(String projectKey, String branchName, Exception e) {
    LOG.info("[SYNC] Hotspot API not found for project '{}' on branch '{}', skipping hotspots: {}", projectKey, branchName, e.getMessage());
  }

  private void downloadAllServerHotspotsForFile(String connectionId, ServerApi serverApi, String projectKey,
    Path serverRelativeFilePath, String branchName, SonarLintCancelMonitor cancelMonitor) {
    var storage = storageService.connection(connectionId);
    var enabledLanguagesToSync = languageSupportRepository.getEnabledLanguagesInConnectedMode().stream().filter(SonarLanguage::shouldSyncInConnectedMode)
      .collect(Collectors.toCollection(LinkedHashSet::new));
    var hotspotsUpdater = new ServerHotspotUpdater(storage, new HotspotDownloader(enabledLanguagesToSync));
    hotspotsUpdater.updateForFile(serverApi.hotspot(), projectKey, serverRelativeFilePath, branchName, cancelMonitor);
  }

}

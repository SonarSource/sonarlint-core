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
package org.sonarsource.sonarlint.core.analysis;

import java.nio.file.Path;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import javax.annotation.CheckForNull;
import javax.annotation.Nullable;
import javax.annotation.PreDestroy;
import org.sonar.api.scanner.ResourceFetcher;
import org.sonarsource.sonarlint.core.SonarQubeClientManager;
import org.sonarsource.sonarlint.core.UserPaths;
import org.sonarsource.sonarlint.core.analysis.api.AnalysisSchedulerConfiguration;
import org.sonarsource.sonarlint.core.analysis.api.ClientModuleFileSystem;
import org.sonarsource.sonarlint.core.analysis.command.UnregisterModuleCommand;
import org.sonarsource.sonarlint.core.commons.log.SonarLintLogger;
import org.sonarsource.sonarlint.core.commons.tracing.Trace;
import org.sonarsource.sonarlint.core.event.BindingConfigChangedEvent;
import org.sonarsource.sonarlint.core.event.ConnectionConfigurationRemovedEvent;
import org.sonarsource.sonarlint.core.fs.ClientFileSystemService;
import org.sonarsource.sonarlint.core.plugin.PluginLifecycleService;
import org.sonarsource.sonarlint.core.plugin.PluginsConfiguration;
import org.sonarsource.sonarlint.core.plugin.PluginsReloadedEvent;
import org.sonarsource.sonarlint.core.plugin.PluginsService;
import org.sonarsource.sonarlint.core.plugin.resources.ConnectedResourceFetcher;
import org.sonarsource.sonarlint.core.plugin.resources.ConnectedWithFallbackResourceFetcher;
import org.sonarsource.sonarlint.core.plugin.resources.StandaloneResourceFetcher;
import org.sonarsource.sonarlint.core.storage.StorageService;
import org.sonarsource.sonarlint.core.repository.config.ConfigurationRepository;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;

import static org.sonarsource.sonarlint.core.commons.tracing.Trace.startChild;

public class AnalysisSchedulerCache {
  private static final SonarLintLogger LOG = SonarLintLogger.get();

  private final Path workDir;
  private final ClientFileSystemService clientFileSystemService;
  private final ConfigurationRepository configurationRepository;
  private final PluginsService pluginsService;
  private final PluginLifecycleService pluginLifecycleService;
  private final NodeJsService nodeJsService;
  private final StorageService storageService;
  private final SonarQubeClientManager sonarQubeClientManager;
  private final StandaloneResourceFetcher standaloneResourceFetcher;
  private final ApplicationEventPublisher eventPublisher;
  private final AtomicReference<AnalysisScheduler> standaloneScheduler = new AtomicReference<>();
  private final ConcurrentHashMap<String, AnalysisScheduler> connectedSchedulerByConnectionId = new ConcurrentHashMap<>();

  public AnalysisSchedulerCache(UserPaths userPaths, ConfigurationRepository configurationRepository,
    NodeJsService nodeJsService, PluginsService pluginsService, PluginLifecycleService pluginLifecycleService, ClientFileSystemService clientFileSystemService,
    StorageService storageService, SonarQubeClientManager sonarQubeClientManager, StandaloneResourceFetcher standaloneResourceFetcher,
    ApplicationEventPublisher eventPublisher) {
    this.eventPublisher = eventPublisher;
    this.configurationRepository = configurationRepository;
    this.pluginsService = pluginsService;
    this.pluginLifecycleService = pluginLifecycleService;
    this.nodeJsService = nodeJsService;
    this.storageService = storageService;
    this.sonarQubeClientManager = sonarQubeClientManager;
    this.standaloneResourceFetcher = standaloneResourceFetcher;
    this.workDir = userPaths.getWorkDir();
    this.clientFileSystemService = clientFileSystemService;
  }

  @CheckForNull
  public AnalysisScheduler getAnalysisSchedulerIfStarted(String configurationScopeId) {
    return configurationRepository.getEffectiveBinding(configurationScopeId)
      .map(binding -> getConnectedSchedulerIfStarted(binding.connectionId()))
      .orElseGet(this::getStandaloneSchedulerIfStarted);
  }

  public AnalysisScheduler getOrCreateAnalysisScheduler(String configurationScopeId) {
    return getOrCreateAnalysisScheduler(configurationScopeId, null);
  }

  public AnalysisScheduler getOrCreateAnalysisScheduler(String configurationScopeId, @Nullable Trace trace) {
    return configurationRepository.getEffectiveBinding(configurationScopeId)
      .map(binding -> getOrCreateConnectedScheduler(binding.connectionId(), trace))
      .orElseGet(() -> getOrCreateStandaloneScheduler(trace));
  }

  private synchronized AnalysisScheduler getOrCreateConnectedScheduler(String connectionId, @Nullable Trace trace) {
    var existing = connectedSchedulerByConnectionId.get(connectionId);
    if (existing != null) {
      return existing;
    }
    // Resolved before the scheduler is stored: a download publishes a status that may create it reentrantly.
    var plugins = pluginsReadyForAnalysis(pluginsService.getPlugins(connectionId), connectionId);
    return connectedSchedulerByConnectionId.computeIfAbsent(connectionId,
      k -> createScheduler(plugins, connectedResourceFetcher(connectionId), trace));
  }

  @CheckForNull
  private synchronized AnalysisScheduler getConnectedSchedulerIfStarted(String connectionId) {
    return connectedSchedulerByConnectionId.get(connectionId);
  }

  private synchronized AnalysisScheduler getOrCreateStandaloneScheduler(@Nullable Trace trace) {
    var scheduler = standaloneScheduler.get();
    if (scheduler != null) {
      return scheduler;
    }
    var plugins = pluginsReadyForAnalysis(pluginsService.getEmbeddedPlugins(), null);
    scheduler = standaloneScheduler.get();
    if (scheduler == null) {
      scheduler = createScheduler(plugins, standaloneResourceFetcher, trace);
      standaloneScheduler.set(scheduler);
    }
    return scheduler;
  }

  /**
   * Plugin resolution can still be downloading analyzers. The scheduler is created from the plugins that are on disk,
   * which is what the reload after the download returns.
   */
  private PluginsConfiguration pluginsReadyForAnalysis(PluginsConfiguration plugins, @Nullable String connectionId) {
    if (!plugins.downloads().hasDownloads()) {
      return plugins;
    }
    awaitDownloads(plugins);
    return connectionId == null ? pluginLifecycleService.reloadEmbeddedPluginsAndEvictCaches()
      : pluginLifecycleService.reloadPluginsAndEvictCaches(connectionId);
  }

  private static void awaitDownloads(PluginsConfiguration plugins) {
    try {
      plugins.downloads().completion().get(5, TimeUnit.MINUTES);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Interrupted while downloading plugins", e);
    } catch (ExecutionException | TimeoutException e) {
      throw new IllegalStateException("Failed to download plugins", e);
    }
  }

  @CheckForNull
  private synchronized AnalysisScheduler getStandaloneSchedulerIfStarted() {
    return standaloneScheduler.get();
  }

  private AnalysisScheduler createScheduler(PluginsConfiguration pluginsConfiguration, ResourceFetcher resourceFetcher, @Nullable Trace trace) {
    var config = buildSchedulerConfiguration(pluginsConfiguration.extraProperties(), resourceFetcher, trace);
    return new AnalysisScheduler(config, pluginsConfiguration.plugins(), SonarLintLogger.get().getTargetForCopy());
  }

  private AnalysisSchedulerConfiguration buildSchedulerConfiguration(Map<String, String> extraProperties, ResourceFetcher resourceFetcher, @Nullable Trace trace) {
    var activeNodeJs = startChild(trace, "getActiveNodeJs", "createSchedulerConfiguration", nodeJsService::getActiveNodeJs);
    var nodeJsPath = activeNodeJs == null ? null : activeNodeJs.getPath();
    return AnalysisSchedulerConfiguration.builder()
      .setWorkDir(workDir)
      .setClientPid(ProcessHandle.current().pid())
      .setExtraProperties(extraProperties)
      .setNodeJs(nodeJsPath)
      .setFileSystemProvider(this::getFileSystem)
      .setResourceFetcher(resourceFetcher)
      .build();
  }

  private ResourceFetcher connectedResourceFetcher(String connectionId) {
    var connection = storageService.connection(connectionId);
    var storedPlugins = connection.plugins().getStoredPluginsByKey();
    var server = new ConnectedResourceFetcher(connectionId, storedPlugins, connection.staticResources(), sonarQubeClientManager);
    return new ConnectedWithFallbackResourceFetcher(storedPlugins.keySet(), server, standaloneResourceFetcher);
  }

  private SchedulerResetConfiguration toSchedulerResetConfiguration(PluginsConfiguration pluginsConfiguration, @Nullable String connectionId) {
    var resourceFetcher = connectionId == null ? standaloneResourceFetcher : connectedResourceFetcher(connectionId);
    return new SchedulerResetConfiguration(buildSchedulerConfiguration(pluginsConfiguration.extraProperties(), resourceFetcher, null), pluginsConfiguration.plugins());
  }

  private ClientModuleFileSystem getFileSystem(String configurationScopeId) {
    return new BackendModuleFileSystem(clientFileSystemService, configurationScopeId);
  }

  @EventListener
  public void onConnectionRemoved(ConnectionConfigurationRemovedEvent event) {
    stop(event.removedConnectionId());
  }

  public void reloadPlugins(String connectionId) {
    // With a scheduler, ResetPluginsCommand stops the previous container before calling the supplier.
    // Reloading plugins then runs ServerPluginSource.load, which purges only when the server is reachable and nothing is downloading.
    // Without one, only the cached plugins are unloaded. The download that published the event has finished,
    // and load() skipped its purge while that download was pending. Purge the stored inventory here; loading again would schedule downloads.
    reload(connectionId, () -> connectedSchedulerByConnectionId.get(connectionId), configurationAfterUnload(connectionId), () -> {
      pluginLifecycleService.unloadPluginsAndEvictCaches(connectionId);
      purgeStaticResources(connectionId);
    });
  }

  /**
   * Resets the started scheduler, or runs {@code withoutScheduler}, then publishes {@link PluginsReloadedEvent} once the plugins have
   * been reloaded or unloaded. Without a scheduler the event is published after leaving the monitor: {@link #stop(String)} holds it
   * while it waits for the analysis thread, so a listener that needs it would otherwise deadlock.
   */
  private void reload(@Nullable String connectionId, Supplier<AnalysisScheduler> startedScheduler, Supplier<SchedulerResetConfiguration> reset,
    Runnable withoutScheduler) {
    if (resetOrRun(startedScheduler, reset, withoutScheduler, () -> publishPluginsReloaded(connectionId))) {
      publishPluginsReloaded(connectionId);
    }
  }

  /**
   * A failing listener is logged rather than thrown: the reset calls this from the analysis thread, which would only log it at debug level.
   */
  private void publishPluginsReloaded(@Nullable String connectionId) {
    try {
      eventPublisher.publishEvent(new PluginsReloadedEvent(connectionId));
    } catch (RuntimeException e) {
      LOG.error("A listener failed after the plugins were reloaded", e);
    }
  }

  /**
   * @return true when there was no scheduler and {@code withoutScheduler} has completed
   */
  private boolean resetOrRun(Supplier<AnalysisScheduler> startedScheduler, Supplier<SchedulerResetConfiguration> reset,
    Runnable withoutScheduler, Runnable afterReset) {
    // The instance monitor, shared with the other synchronized methods, not the class one a static method would take
    synchronized (this) {
      var scheduler = startedScheduler.get();
      if (scheduler != null) {
        scheduler.reset(reset, afterReset);
        return false;
      }
      withoutScheduler.run();
      return true;
    }
  }

  Supplier<SchedulerResetConfiguration> configurationAfterUnload(String connectionId) {
    return () -> toSchedulerResetConfiguration(pluginLifecycleService.reloadPluginsAndEvictCaches(connectionId), connectionId);
  }

  private void purgeStaticResources(String connectionId) {
    try {
      var connection = storageService.connection(connectionId);
      connection.staticResources().purgeExcept(connection.plugins().getStoredPlugins());
    } catch (RuntimeException e) {
      LOG.debug("Cannot purge cached static resources for connection {}", connectionId, e);
    }
  }

  public void reloadStandalonePlugins() {
    reload(null, standaloneScheduler::get, standaloneConfigurationAfterReload(), pluginLifecycleService::unloadEmbeddedPluginsAndEvictCaches);
  }

  private Supplier<SchedulerResetConfiguration> standaloneConfigurationAfterReload() {
    return () -> toSchedulerResetConfiguration(pluginLifecycleService.reloadEmbeddedPluginsAndEvictCaches(), null);
  }

  /**
   * The standalone language selection changed. Unlike a finished download, nothing else publishes the new standalone
   * statuses, and global settings show them even when no analysis scheduler exists. Without a scheduler the plugins are
   * therefore reloaded at once, which also starts the downloads of newly enabled languages.
   */
  public void reloadStandalonePluginsForLanguageSelection() {
    reload(null, standaloneScheduler::get, standaloneConfigurationAfterReload(), pluginLifecycleService::reloadEmbeddedPluginsAndEvictCaches);
  }

  @EventListener
  public void onClientNodeJsPathChanged(ClientNodeJsPathChanged event) {
    resetStartedSchedulers();
  }

  @EventListener
  public void onBindingConfigurationChanged(BindingConfigChangedEvent event) {
    var schedulerBeforeBindingChange = event.previousConfig().isBound() ? getConnectedSchedulerIfStarted(Objects.requireNonNull(event.previousConfig().connectionId()))
      : getStandaloneSchedulerIfStarted();
    var schedulerAfterBindingChange = getAnalysisSchedulerIfStarted(event.configScopeId());
    if (schedulerBeforeBindingChange != null && schedulerAfterBindingChange != schedulerBeforeBindingChange) {
      schedulerBeforeBindingChange.post(new UnregisterModuleCommand(event.configScopeId()));
      configurationRepository.getChildrenWithInheritedBinding(event.configScopeId())
        .forEach(childId -> schedulerBeforeBindingChange.post(new UnregisterModuleCommand(childId)));
    }
  }

  @PreDestroy
  public void shutdown() {
    try {
      stopAll();
    } catch (Exception e) {
      SonarLintLogger.get().error("Error shutting down analysis scheduler cache", e);
    }
  }

  private synchronized void resetStartedSchedulers() {
    var standaloneAnalysisScheduler = this.standaloneScheduler.get();
    if (standaloneAnalysisScheduler != null) {
      standaloneAnalysisScheduler.reset(() -> toSchedulerResetConfiguration(pluginsService.getEmbeddedPlugins(), null));
    }
    connectedSchedulerByConnectionId.forEach(
      (connectionId, scheduler) -> scheduler.reset(() -> toSchedulerResetConfiguration(pluginsService.getPlugins(connectionId), connectionId)));
  }

  private synchronized void stopAll() {
    var standaloneAnalysisScheduler = this.standaloneScheduler.getAndSet(null);
    if (standaloneAnalysisScheduler != null) {
      standaloneAnalysisScheduler.stop();
    }
    connectedSchedulerByConnectionId.forEach((connectionId, scheduler) -> scheduler.stop());
    connectedSchedulerByConnectionId.clear();
  }

  private synchronized void stop(String connectionId) {
    var scheduler = connectedSchedulerByConnectionId.remove(connectionId);
    if (scheduler != null) {
      scheduler.stop();
    }
    pluginLifecycleService.unloadPluginsAndEvictCaches(connectionId);
  }

  public void unregisterModule(String scopeId, @Nullable String connectionId) {
    var analysisScheduler = connectionId == null ? getStandaloneSchedulerIfStarted() : getConnectedSchedulerIfStarted(connectionId);
    if (analysisScheduler != null) {
      if (connectionId != null && !configurationRepository.hasScopesBoundToConnection(connectionId)) {
        stop(connectionId);
      } else {
        analysisScheduler.post(new UnregisterModuleCommand(scopeId));
      }
    } else if (connectionId != null && !configurationRepository.hasScopesBoundToConnection(connectionId)) {
      pluginLifecycleService.unloadPluginsAndEvictCaches(connectionId);
    }
  }
}

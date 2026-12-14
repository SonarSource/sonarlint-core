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
package org.sonarsource.sonarlint.core.plugin;

import com.google.common.annotations.VisibleForTesting;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import javax.annotation.Nullable;
import org.sonarsource.sonarlint.core.analysis.NodeJsService;
import org.sonarsource.sonarlint.core.commons.ConnectionKind;
import org.sonarsource.sonarlint.core.commons.api.SonarLanguage;
import org.sonarsource.sonarlint.core.commons.log.SonarLintLogger;
import org.sonarsource.sonarlint.core.commons.plugins.SonarPlugin;
import org.sonarsource.sonarlint.core.event.ConnectionConfigurationRemovedEvent;
import org.sonarsource.sonarlint.core.event.PluginStatusUpdateEvent;
import org.sonarsource.sonarlint.core.languages.LanguageSupportRepository;
import org.sonarsource.sonarlint.core.plugin.commons.PluginsLoader;
import org.sonarsource.sonarlint.core.plugin.commons.api.SkipReason;
import org.sonarsource.sonarlint.core.plugin.commons.loading.PluginRequirementsCheckResult;
import org.sonarsource.sonarlint.core.plugin.loading.strategy.ArtifactsLoadingResult;
import org.sonarsource.sonarlint.core.plugin.loading.strategy.ArtifactsLoadingStrategy;
import org.sonarsource.sonarlint.core.plugin.loading.strategy.ConnectedArtifactsLoadingStrategyFactory;
import org.sonarsource.sonarlint.core.plugin.loading.strategy.StandaloneArtifactsLoadingStrategy;
import org.sonarsource.sonarlint.core.plugin.skipped.SkippedPlugin;
import org.sonarsource.sonarlint.core.plugin.skipped.SkippedPluginsRepository;
import org.sonarsource.sonarlint.core.plugin.source.ArtifactOrigin;
import org.sonarsource.sonarlint.core.plugin.source.ArtifactState;
import org.sonarsource.sonarlint.core.plugin.source.ResolvedArtifact;
import org.sonarsource.sonarlint.core.plugin.source.binaries.BinariesArtifactSource;
import org.sonarsource.sonarlint.core.repository.connection.ConnectionConfigurationRepository;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.InitializeParams;
import org.sonarsource.sonarlint.core.serverconnection.StoredPlugin;
import org.sonarsource.sonarlint.core.storage.StorageService;
import org.sonarsource.sonarlint.core.sync.PluginsSynchronizedEvent;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;

import static org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.BackendCapability.DATAFLOW_BUG_DETECTION;

public class PluginsService {
  public static final String CSHARP_ENTERPRISE_PLUGIN_ID = "csharpenterprise";
  public static final String VBNET_ENTERPRISE_PLUGIN_ID = "vbnetenterprise";

  private final SonarLintLogger logger = SonarLintLogger.get();
  private final PluginsRepository pluginsRepository;
  private final SkippedPluginsRepository skippedPluginsRepository;
  private final StorageService storageService;
  private final InitializeParams initializeParams;
  private final ConnectionConfigurationRepository connectionConfigurationRepository;
  private final NodeJsService nodeJsService;
  private final boolean enableDataflowBugDetection;
  private final ApplicationEventPublisher eventPublisher;
  private final StandaloneArtifactsLoadingStrategy standaloneArtifactsLoadingStrategy;
  private final ConnectedArtifactsLoadingStrategyFactory connectedArtifactsLoadingStrategyFactory;
  private final BinariesArtifactSource binariesArtifactSource;
  private final LanguageSupportRepository languageSupportRepository;
  private final ExecutorService pluginDownloadExecutor;
  private final LoadSlot embeddedLoadSlot = new LoadSlot();
  private final Map<String, LoadSlot> loadSlotsByConnectionId = new ConcurrentHashMap<>();

  public PluginsService(PluginsRepository pluginsRepository, SkippedPluginsRepository skippedPluginsRepository,
    StorageService storageService, InitializeParams params, ConnectionConfigurationRepository connectionConfigurationRepository,
    NodeJsService nodeJsService, ApplicationEventPublisher eventPublisher,
    StandaloneArtifactsLoadingStrategy standaloneArtifactsLoadingStrategy,
    ConnectedArtifactsLoadingStrategyFactory connectedArtifactsLoadingStrategyFactory,
    BinariesArtifactSource binariesArtifactSource, LanguageSupportRepository languageSupportRepository,
    @Qualifier("pluginDownloadExecutor") ExecutorService pluginDownloadExecutor) {
    this.pluginsRepository = pluginsRepository;
    this.skippedPluginsRepository = skippedPluginsRepository;
    this.storageService = storageService;
    this.enableDataflowBugDetection = params.getBackendCapabilities().contains(DATAFLOW_BUG_DETECTION);
    this.initializeParams = params;
    this.connectionConfigurationRepository = connectionConfigurationRepository;
    this.nodeJsService = nodeJsService;
    this.eventPublisher = eventPublisher;
    this.standaloneArtifactsLoadingStrategy = standaloneArtifactsLoadingStrategy;
    this.connectedArtifactsLoadingStrategyFactory = connectedArtifactsLoadingStrategyFactory;
    this.binariesArtifactSource = binariesArtifactSource;
    this.languageSupportRepository = languageSupportRepository;
    this.pluginDownloadExecutor = pluginDownloadExecutor;
  }

  /**
   * A download ends with a {@link PluginStatusUpdateEvent} that carries only the languages of that artifact. The cached
   * artifacts keep the {@code DOWNLOADING} placeholder until the plugins are reloaded, so the end of the download is
   * written into every cached configuration it belongs to, and the full statuses of each changed configuration are
   * published from that cache. C and C++ share one CFamily download, and this keeps the second language from staying
   * on Downloading after the jar is on disk.
   * <p>
   * An on-demand download publishes a null connection id, including when a connected configuration started it.
   */
  @EventListener
  public void onPluginStatusUpdate(PluginStatusUpdateEvent event) {
    var connectionId = event.connectionId();
    if (connectionId == null) {
      applyAndPublish(null, pluginsRepository.getEmbeddedPlugins(), event);
      pluginsRepository.getLoadedConnectionPlugins().forEach((loadedConnectionId, config) -> applyAndPublish(loadedConnectionId, config, event));
    } else {
      applyAndPublish(connectionId, pluginsRepository.getPlugins(connectionId), event);
    }
  }

  private void applyAndPublish(@Nullable String connectionId, @Nullable PluginsConfiguration config, PluginStatusUpdateEvent event) {
    // A companion artifact, such as OmniSharp, has no language status of its own to report.
    var reportsLanguage = event.newStatuses().stream().anyMatch(status -> status.language() != null);
    if (config != null && applyCompletedDownload(config, event) && reportsLanguage) {
      eventPublisher.publishEvent(new PluginStatusesChangedEvent(connectionId, getPluginStatuses(connectionId, config)));
    }
  }

  private static boolean applyCompletedDownload(PluginsConfiguration config, PluginStatusUpdateEvent event) {
    var artifacts = config.artifactsResult();
    var binariesDownload = event.connectionId() == null;
    var changed = false;
    for (var status : event.newStatuses()) {
      if (status.state() == ArtifactState.DOWNLOADING) {
        continue;
      }
      // A language status carries the base key. A connected configuration may cache the enterprise variant instead.
      var pluginKey = status.language() == null ? status.pluginKey() : resolvePluginKey(status.language(), artifacts.resolvedArtifactsByKey());
      changed |= artifacts.updateArtifact(pluginKey, current -> completedDownload(current, status, binariesDownload));
    }
    return changed;
  }

  private static ResolvedArtifact completedDownload(ResolvedArtifact current, PluginStatus status, boolean binariesDownload) {
    if (current.state() != ArtifactState.DOWNLOADING || !isSameDownload(current.source(), binariesDownload)) {
      return current;
    }
    var source = status.source() != null ? status.source() : current.source();
    return new ResolvedArtifact(status.state(), status.path(), source, status.actualVersion());
  }

  /**
   * An on-demand completion only ends an on-demand download, and a server completion only ends a server download, even
   * when both are pending for the same plugin key.
   */
  static boolean isSameDownload(@Nullable ArtifactOrigin source, boolean binariesDownload) {
    if (binariesDownload) {
      return source == ArtifactOrigin.ON_DEMAND;
    }
    return source == ArtifactOrigin.SONARQUBE_SERVER || source == ArtifactOrigin.SONARQUBE_CLOUD;
  }

  /**
   * Restarts a failed on-demand download for {@code language}. On-demand jars are shared, so every loaded configuration
   * where the same artifact failed goes back to Downloading, and only those configurations are reloaded once the
   * download succeeds. A download that cannot start puts them back on Failed.
   */
  public void retryDownload(@Nullable String connectionId, SonarLanguage language) {
    if (!getEnabledLanguages(connectionId).contains(language)) {
      return;
    }
    var requester = connectionId == null ? pluginsRepository.getEmbeddedPlugins() : pluginsRepository.getPlugins(connectionId);
    if (requester == null) {
      return;
    }
    var pluginKey = resolvePluginKey(language, requester.artifactsResult().resolvedArtifactsByKey());
    if (!requester.isFailedOnDemandDownload(pluginKey)) {
      return;
    }
    var download = binariesArtifactSource.planDownload(pluginKey);
    if (download.isEmpty()) {
      return;
    }
    var affected = loadedConfigurationsWithFailedOnDemandDownload(pluginKey);
    affected.forEach(loaded -> {
      loaded.config().downloads().clearFailure(pluginKey);
      loaded.config().artifactsResult().updateArtifact(pluginKey, artifact -> ResolvedArtifact.downloading(ArtifactOrigin.ON_DEMAND));
    });
    // Published before the download starts, so a fast completion is not followed by a stale Downloading status.
    // A publication failure must not skip the start, or the artifacts would stay on Downloading and could not be retried.
    var publicationFailure = publishStatuses(affected, null);
    var batch = new DownloadBatch(List.of(download.get()), pluginDownloadExecutor);
    batch.start(() -> affected.forEach(loaded -> publishPluginsSynchronized(loaded.connectionId())));
    if (batch.failureToStart() != null) {
      affected.forEach(loaded -> loaded.config().artifactsResult().updateArtifact(pluginKey, PluginsService::failedIfDownloading));
      publicationFailure = publishStatuses(affected, publicationFailure);
    }
    if (publicationFailure != null) {
      throw publicationFailure;
    }
  }

  private List<LoadedConfiguration> loadedConfigurationsWithFailedOnDemandDownload(String pluginKey) {
    var configurations = new ArrayList<LoadedConfiguration>();
    var embedded = pluginsRepository.getEmbeddedPlugins();
    if (embedded != null && embedded.isFailedOnDemandDownload(pluginKey)) {
      configurations.add(new LoadedConfiguration(null, embedded));
    }
    pluginsRepository.getLoadedConnectionPlugins().forEach((loadedConnectionId, config) -> {
      if (config.isFailedOnDemandDownload(pluginKey)) {
        configurations.add(new LoadedConfiguration(loadedConnectionId, config));
      }
    });
    return configurations;
  }

  /**
   * @return the earlier failure, with a new one suppressed into it, or the new failure when there was none
   */
  @Nullable
  private RuntimeException publishStatuses(List<LoadedConfiguration> configurations, @Nullable RuntimeException earlierFailure) {
    try {
      configurations.forEach(loaded -> eventPublisher.publishEvent(
        new PluginStatusesChangedEvent(loaded.connectionId(), getPluginStatuses(loaded.connectionId(), loaded.config()))));
      return earlierFailure;
    } catch (RuntimeException error) {
      if (earlierFailure == null) {
        return error;
      }
      earlierFailure.addSuppressed(error);
      return earlierFailure;
    }
  }

  /**
   * @param connectionId {@code null} for the standalone configuration
   */
  private record LoadedConfiguration(@Nullable String connectionId, PluginsConfiguration config) {
  }

  private static ResolvedArtifact failedIfDownloading(ResolvedArtifact artifact) {
    if (artifact.state() != ArtifactState.DOWNLOADING) {
      return artifact;
    }
    return new ResolvedArtifact(ArtifactState.FAILED, artifact.path(), artifact.source(), artifact.version());
  }

  public List<PluginStatus> getPluginStatuses(@Nullable String connectionId) {
    var plugins = connectionId == null ? getEmbeddedPlugins() : getPlugins(connectionId);
    return getPluginStatuses(connectionId, plugins);
  }

  private List<PluginStatus> getPluginStatuses(@Nullable String connectionId, PluginsConfiguration plugins) {
    // One snapshot per call: the standalone selection can change concurrently.
    var enabledLanguages = getEnabledLanguages(connectionId);
    return Arrays.stream(SonarLanguage.values())
      .map(language -> buildPluginStatus(connectionId, language, enabledLanguages, plugins.artifactsResult(), plugins.downloads()))
      .toList();
  }

  private PluginStatus buildPluginStatus(@Nullable String connectionId, SonarLanguage language, Set<SonarLanguage> enabledLanguages, ArtifactsLoadingResult result,
    DownloadBatch downloads) {
    if (!enabledLanguages.contains(language)) {
      return statusWhenNotEnabled(connectionId, language);
    }
    var pluginKey = resolvePluginKey(language, result.resolvedArtifactsByKey());
    return result.getResolvedArtifactByKey(pluginKey)
      .map(artifact -> toPluginStatus(language, artifact, downloads.hasFailed(pluginKey), isFailedSkip(connectionId, pluginKey)))
      .orElseGet(() -> PluginStatus.unsupported(language));
  }

  /**
   * Connected mode enables its whole catalog, so a language it does not enable is unsupported. Standalone mode tells apart
   * a language the user turned off from one that needs a bound scope.
   */
  private PluginStatus statusWhenNotEnabled(@Nullable String connectionId, SonarLanguage language) {
    if (connectionId == null) {
      if (languageSupportRepository.getSupportedLanguagesInStandaloneMode().contains(language)) {
        return PluginStatus.disabled(language);
      }
      if (languageSupportRepository.isSupportedOnlyInConnectedMode(language)) {
        return PluginStatus.premium(language);
      }
    }
    return PluginStatus.unsupported(language);
  }

  private static PluginStatus toPluginStatus(SonarLanguage language, ResolvedArtifact artifact, boolean downloadFailed, boolean skippedAsFailure) {
    var state = artifact.state();
    if ((state == ArtifactState.DOWNLOADING && downloadFailed) || skippedAsFailure) {
      state = ArtifactState.FAILED;
    }
    return PluginStatus.forLanguage(language, state, artifact.source(), artifact.version(), null, artifact.path(), null);
  }

  /**
   * Load failures that mean the analyzer cannot run. {@link SkipReason.LanguagesNotEnabled} and
   * {@link SkipReason.UnsupportedFeature} keep the status derived from the artifact.
   */
  private boolean isFailedSkip(@Nullable String connectionId, String pluginKey) {
    var skipped = connectionId == null ? skippedPluginsRepository.getSkippedEmbeddedPlugins()
      : skippedPluginsRepository.getSkippedPlugins(connectionId);
    if (skipped == null) {
      return false;
    }
    return skipped.stream().anyMatch(plugin -> plugin.getKey().equals(pluginKey) && reportsFailure(plugin.getReason()));
  }

  private static boolean reportsFailure(SkipReason reason) {
    return reason instanceof SkipReason.IncompatiblePluginApi
      || reason instanceof SkipReason.UnsatisfiedRuntimeRequirement
      || reason instanceof SkipReason.UnsatisfiedDependency;
  }

  private Set<SonarLanguage> getEnabledLanguages(@Nullable String connectionId) {
    return connectionId == null ? languageSupportRepository.getEnabledLanguagesInStandaloneMode()
      : languageSupportRepository.getEnabledLanguagesInConnectedMode();
  }

  private ArtifactsLoadingStrategy getPluginLoadingStrategy(@Nullable String connectionId) {
    return connectionId != null ? connectedArtifactsLoadingStrategyFactory.getOrCreate(connectionId) : standaloneArtifactsLoadingStrategy;
  }

  /**
   * Returns the effective plugin key for a language, preferring the enterprise variant if it is
   * already present in the resolved map.
   */
  private static String resolvePluginKey(SonarLanguage language, Map<String, ResolvedArtifact> resolved) {
    var baseKey = language.getPlugin().getKey();
    var enterpriseKeys = SonarPlugin.findByKey(baseKey)
      .map(SonarPlugin::getEnterpriseVariants)
      .map(variants -> variants.stream().map(SonarPlugin::getKey).collect(Collectors.toSet()))
      .orElseGet(Set::of);
    return enterpriseKeys.stream()
      .filter(resolved::containsKey)
      .findFirst()
      .orElse(baseKey);
  }

  public PluginsConfiguration getEmbeddedPlugins() {
    return getOrLoad(null, pluginsRepository::getEmbeddedPlugins, pluginsRepository::setEmbeddedPlugins);
  }

  public PluginsConfiguration getPlugins(String connectionId) {
    return getOrLoad(connectionId, () -> pluginsRepository.getPlugins(connectionId), config -> pluginsRepository.setPlugins(connectionId, config));
  }

  /**
   * Loads are serialized per connection (and for the embedded plugins), so the same plugins are never loaded twice at once, which
   * would leave the classloader of the load that is not cached open. An unload does not wait for a load in progress, as a load can
   * fetch the plugin list from the server: it bumps the generation instead, and a load that sees a new generation closes what it
   * loaded from the state before the unload and loads again, so a reload never ends up with the plugins it meant to replace.
   */
  private PluginsConfiguration getOrLoad(@Nullable String connectionId, Supplier<PluginsConfiguration> cache, Consumer<PluginsConfiguration> store) {
    while (true) {
      var cached = cache.get();
      if (cached != null) {
        return cached;
      }
      var slot = connectionId == null ? embeddedLoadSlot : loadSlotsByConnectionId.computeIfAbsent(connectionId, id -> new LoadSlot());
      PluginsConfiguration loaded;
      boolean stored;
      synchronized (slot.loadLock) {
        cached = cache.get();
        if (cached != null) {
          return cached;
        }
        var generation = slot.generation();
        loaded = loadPlugins(connectionId);
        stored = slot.storeIfUnchanged(generation, () -> store.accept(loaded));
      }
      if (stored) {
        return publishStatusesAndStart(connectionId, loaded);
      }
      logger.debug("Plugins were unloaded while loading them, loading them again");
      closeQuietly(loaded);
    }
  }

  private void closeQuietly(PluginsConfiguration config) {
    try {
      config.plugins().close();
    } catch (IOException e) {
      logger.debug("Unable to close plugins loaded before an unload", e);
    }
  }

  private static final class LoadSlot {
    private final Object loadLock = new Object();
    private long generation;

    private synchronized long generation() {
      return generation;
    }

    /**
     * Only held to compare and store, or to bump and evict, never while loading, so an unload never waits for a load.
     */
    private synchronized boolean storeIfUnchanged(long expectedGeneration, Runnable store) {
      if (generation != expectedGeneration) {
        return false;
      }
      store.run();
      return true;
    }

    /**
     * Bumps and evicts in one step, so no load can store between them and have its new plugins evicted by an older unload.
     */
    private synchronized void bumpAndEvict(Runnable evict) {
      generation++;
      evict.run();
    }

    private synchronized void bump() {
      generation++;
    }
  }

  private PluginsConfiguration publishStatusesAndStart(@Nullable String connectionId, PluginsConfiguration config) {
    // A publication failure must not skip the start-failure check, or a download that never started stays cached.
    RuntimeException publicationFailure = null;
    try {
      eventPublisher.publishEvent(new PluginStatusesChangedEvent(connectionId, getPluginStatuses(connectionId, config)));
    } catch (RuntimeException error) {
      publicationFailure = error;
    }
    config.downloads().start(() -> publishPluginsSynchronized(connectionId));
    var startFailure = config.downloads().failureToStart();
    if (startFailure != null) {
      discardFailedStart(connectionId);
      if (publicationFailure != null) {
        publicationFailure.addSuppressed(startFailure);
      } else {
        throw startFailure;
      }
    } else if (config.downloads().hasFailedArtifact()) {
      publicationFailure = publishFailedStatuses(connectionId, config, publicationFailure);
    }
    if (publicationFailure != null) {
      throw publicationFailure;
    }
    return config;
  }

  @Nullable
  private RuntimeException publishFailedStatuses(@Nullable String connectionId, PluginsConfiguration config, @Nullable RuntimeException publicationFailure) {
    try {
      eventPublisher.publishEvent(new PluginStatusesChangedEvent(connectionId, getPluginStatuses(connectionId, config)));
      return publicationFailure;
    } catch (RuntimeException error) {
      if (publicationFailure == null) {
        return error;
      }
      publicationFailure.addSuppressed(error);
      return publicationFailure;
    }
  }

  private void discardFailedStart(@Nullable String connectionId) {
    if (connectionId == null) {
      unloadEmbeddedPlugins();
    } else {
      unloadPlugins(connectionId);
    }
  }

  private PluginsConfiguration loadPlugins(@Nullable String connectionId) {
    var strategy = getPluginLoadingStrategy(connectionId);
    var plan = strategy.resolveArtifacts();
    var artifactsResult = plan.artifacts();
    var downloads = new DownloadBatch(plan.pendingDownloads(), pluginDownloadExecutor);

    var config = new PluginsLoader.Configuration(new HashSet<>(artifactsResult.getPluginPaths()), getEnabledLanguages(connectionId),
      enableDataflowBugDetection, nodeJsService.getActiveNodeJsVersion());
    var pluginsLoadResult = new PluginsLoader().load(config, initializeParams.getDisabledPluginKeysForAnalysis());

    var skippedPlugins = pluginsLoadResult.getPluginCheckResultByKeys().values().stream()
      .filter(PluginRequirementsCheckResult::isSkipped)
      .map(plugin -> new SkippedPlugin(plugin.getPlugin().getKey(), plugin.getSkipReason().get()))
      .toList();
    if (connectionId == null) {
      skippedPluginsRepository.setSkippedEmbeddedPlugins(skippedPlugins);
    } else {
      skippedPluginsRepository.setSkippedPlugins(connectionId, skippedPlugins);
    }

    return new PluginsConfiguration(artifactsResult, pluginsLoadResult.getLoadedPlugins(), buildExtraProperties(connectionId, artifactsResult), downloads);
  }

  private void publishPluginsSynchronized(@Nullable String connectionId) {
    eventPublisher.publishEvent(new PluginsSynchronizedEvent(connectionId));
  }

  private Map<String, String> buildExtraProperties(@Nullable String connectionId, ArtifactsLoadingResult result) {
    var properties = new HashMap<String, String>();
    var dotnetSupport = getDotnetSupport(connectionId, result);
    if (dotnetSupport.getActualCsharpAnalyzerPath() != null) {
      properties.put("sonar.cs.internal.analyzerPath", dotnetSupport.getActualCsharpAnalyzerPath().toString());
    }
    if (dotnetSupport.isSupportsCsharp()) {
      properties.put("sonar.cs.internal.shouldUseCsharpEnterprise", String.valueOf(dotnetSupport.isShouldUseCsharpEnterprise()));
    }
    if (dotnetSupport.isSupportsVbNet()) {
      properties.put("sonar.cs.internal.shouldUseVbEnterprise", String.valueOf(dotnetSupport.isShouldUseVbNetEnterprise()));
    }
    properties.putAll(binariesArtifactSource.getOmnisharpExtraProperties());
    return properties;
  }

  public void unloadPlugins(String connectionId) {
    logger.debug("Evict loaded plugins for connection '{}'", connectionId);
    // Evicted first, so a load that retries after the bump resolves the artifacts again instead of reusing the stale strategy.
    connectedArtifactsLoadingStrategyFactory.evict(connectionId);
    // Done inside compute so that no slot can be created for this connection meanwhile: without a slot, no load is in progress.
    loadSlotsByConnectionId.compute(connectionId, (id, slot) -> {
      if (slot == null) {
        pluginsRepository.unload(id);
      } else {
        slot.bumpAndEvict(() -> pluginsRepository.unload(id));
      }
      return slot;
    });
  }

  public boolean shouldUseEnterpriseCSharpAnalyzer(String connectionId) {
    return shouldUseEnterpriseDotNetAnalyzer(connectionId, CSHARP_ENTERPRISE_PLUGIN_ID);
  }

  private boolean shouldUseEnterpriseDotNetAnalyzer(String connectionId, String analyzerName) {
    if (isSonarQubeCloud(connectionId)) {
      return true;
    } else {
      var connectionStorage = storageService.connection(connectionId);
      var serverInfo = connectionStorage.serverInfo().read();
      if (serverInfo.isEmpty()) {
        return false;
      }
      return connectionStorage.plugins().getStoredPlugins().stream().map(StoredPlugin::getKey).anyMatch(analyzerName::equals);
    }
  }

  private boolean isSonarQubeCloud(String connectionId) {
    var connection = connectionConfigurationRepository.getConnectionById(connectionId);
    return connection != null && connection.getKind() == ConnectionKind.SONARCLOUD;
  }

  public boolean shouldUseEnterpriseVbAnalyzer(String connectionId) {
    return shouldUseEnterpriseDotNetAnalyzer(connectionId, VBNET_ENTERPRISE_PLUGIN_ID);
  }

  private DotnetSupport getDotnetSupport(@Nullable String connectionId, ArtifactsLoadingResult result) {
    var ossPath = resolveOssCsharpAnalyzerPath(result);
    if (connectionId == null) {
      return new DotnetSupport(initializeParams, ossPath, false, false);
    }
    var useEnterpriseCs = shouldUseEnterpriseCSharpAnalyzer(connectionId);
    var useEnterpriseVb = shouldUseEnterpriseVbAnalyzer(connectionId);
    var actualPath = selectCsharpAnalyzerPath(connectionId, ossPath, useEnterpriseCs);
    return new DotnetSupport(initializeParams, actualPath, useEnterpriseCs, useEnterpriseVb);
  }

  @Nullable
  private static Path resolveOssCsharpAnalyzerPath(ArtifactsLoadingResult result) {
    return result.getResolvedArtifactByKey(SonarPlugin.CS_OSS.getKey())
      .map(ResolvedArtifact::path)
      .orElse(null);
  }

  @Nullable
  private Path selectCsharpAnalyzerPath(String connectionId, @Nullable Path ossPath, boolean useEnterprise) {
    if (useEnterprise) {
      return getStoredEnterprisePath(connectionId).orElse(ossPath);
    }
    return ossPath;
  }

  private Optional<Path> getStoredEnterprisePath(String connectionId) {
    return Optional.ofNullable(storageService.connection(connectionId).plugins().getStoredPluginsByKey().get(CSHARP_ENTERPRISE_PLUGIN_ID))
      .map(StoredPlugin::getJarPath);
  }

  public void unloadEmbeddedPlugins() {
    logger.debug("Evict loaded embedded plugins");
    embeddedLoadSlot.bumpAndEvict(pluginsRepository::unloadEmbedded);
  }

  @EventListener
  public void onConnectionRemoved(ConnectionConfigurationRemovedEvent event) {
    var slot = loadSlotsByConnectionId.remove(event.removedConnectionId());
    if (slot != null) {
      // Once removed, the slot is out of reach of the unload of this connection, so a load still running would not see that unload.
      slot.bump();
    }
  }

  @VisibleForTesting
  int loadSlotCount() {
    return loadSlotsByConnectionId.size();
  }

  @PreDestroy
  public void shutdown() throws IOException {
    try {
      pluginsRepository.unloadAllPlugins();
    } catch (Exception e) {
      SonarLintLogger.get().error("Error shutting down plugins service", e);
    }
  }
}

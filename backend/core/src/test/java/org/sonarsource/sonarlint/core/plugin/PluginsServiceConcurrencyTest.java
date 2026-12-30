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

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.sonarsource.sonarlint.core.analysis.NodeJsService;
import org.sonarsource.sonarlint.core.commons.GenerationGuardedCache.Lookup;
import org.sonarsource.sonarlint.core.commons.log.SonarLintLogTester;
import org.sonarsource.sonarlint.core.event.ConnectionConfigurationRemovedEvent;
import org.sonarsource.sonarlint.core.languages.LanguageSupportRepository;
import org.sonarsource.sonarlint.core.plugin.commons.LoadedPlugins;
import org.sonarsource.sonarlint.core.plugin.commons.PluginsLoadResult;
import org.sonarsource.sonarlint.core.plugin.commons.PluginsLoader;
import org.sonarsource.sonarlint.core.plugin.loading.strategy.ArtifactsLoadingResult;
import org.sonarsource.sonarlint.core.plugin.loading.strategy.ConnectedArtifactsLoadingStrategy;
import org.sonarsource.sonarlint.core.plugin.loading.strategy.ConnectedArtifactsLoadingStrategyFactory;
import org.sonarsource.sonarlint.core.plugin.loading.strategy.ResolutionPlan;
import org.sonarsource.sonarlint.core.plugin.loading.strategy.StandaloneArtifactsLoadingStrategy;
import org.sonarsource.sonarlint.core.plugin.skipped.SkippedPluginsRepository;
import org.sonarsource.sonarlint.core.plugin.source.ArtifactOrigin;
import org.sonarsource.sonarlint.core.plugin.source.ArtifactState;
import org.sonarsource.sonarlint.core.plugin.source.ResolvedArtifact;
import org.sonarsource.sonarlint.core.plugin.source.binaries.BinariesArtifactSource;
import org.sonarsource.sonarlint.core.repository.connection.ConnectionConfigurationRepository;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.InitializeParams;
import org.sonarsource.sonarlint.core.serverconnection.ConnectionStorage;
import org.sonarsource.sonarlint.core.serverconnection.storage.PluginsStorage;
import org.sonarsource.sonarlint.core.serverconnection.storage.ServerInfoStorage;
import org.sonarsource.sonarlint.core.storage.StorageService;
import org.sonarsource.sonarlint.core.sync.ServerInfoSynchronization;
import org.springframework.context.ApplicationEventPublisher;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Loads and unloads of the same plugins racing each other.
 */
class PluginsServiceConcurrencyTest {

  @RegisterExtension
  private static final SonarLintLogTester logTester = new SonarLintLogTester();

  private static final String CONNECTION_ID = "conn";

  private final AtomicBoolean holdNextUnload = new AtomicBoolean();
  private final CountDownLatch unloadEvicting = new CountDownLatch(1);
  private final CountDownLatch pluginsStored = new CountDownLatch(1);
  private PluginsRepository pluginsRepository;
  private ConnectedArtifactsLoadingStrategyFactory strategyFactory;
  private ConnectedArtifactsLoadingStrategy connectedStrategy;
  private StandaloneArtifactsLoadingStrategy standaloneStrategy;
  private PluginsService underTest;

  @BeforeEach
  void prepare() {
    pluginsRepository = new SlowUnloadRepository();
    strategyFactory = mock(ConnectedArtifactsLoadingStrategyFactory.class);
    connectedStrategy = mock(ConnectedArtifactsLoadingStrategy.class);
    standaloneStrategy = mock(StandaloneArtifactsLoadingStrategy.class);
    when(strategyFactory.getOrCreate(CONNECTION_ID)).thenReturn(connectedStrategy);
    var storageService = mock(StorageService.class);
    var connectionStorage = mock(ConnectionStorage.class);
    var pluginsStorage = mock(PluginsStorage.class);
    var serverInfoStorage = mock(ServerInfoStorage.class);
    when(storageService.connection(CONNECTION_ID)).thenReturn(connectionStorage);
    when(connectionStorage.serverInfo()).thenReturn(serverInfoStorage);
    when(connectionStorage.plugins()).thenReturn(pluginsStorage);
    when(pluginsStorage.getStoredPluginsByKey()).thenReturn(Map.of());
    var initializeParams = mock(InitializeParams.class);
    when(initializeParams.getDisabledPluginKeysForAnalysis()).thenReturn(Set.of());
    var binaries = mock(BinariesArtifactSource.class);
    underTest = new PluginsService(pluginsRepository, mock(SkippedPluginsRepository.class), storageService, initializeParams,
      mock(ConnectionConfigurationRepository.class), mock(NodeJsService.class), mock(ApplicationEventPublisher.class), standaloneStrategy,
      strategyFactory, binaries, mock(LanguageSupportRepository.class), mock(ExecutorService.class), mock(ServerInfoSynchronization.class));
  }

  @Test
  void should_load_the_plugins_once_when_two_threads_ask_for_them_at_the_same_time() throws Exception {
    var firstLoadStarted = new CountDownLatch(1);
    var releaseFirstLoad = new CountDownLatch(1);
    when(connectedStrategy.resolveArtifacts()).thenAnswer(invocation -> {
      firstLoadStarted.countDown();
      assertThat(releaseFirstLoad.await(5, TimeUnit.SECONDS)).isTrue();
      return plan("first.jar");
    }).thenReturn(plan("second.jar"));

    try (var executor = Executors.newFixedThreadPool(2)) {
      var first = executor.submit(() -> underTest.getPlugins(CONNECTION_ID));
      assertThat(firstLoadStarted.await(5, TimeUnit.SECONDS)).isTrue();
      var secondThread = new AtomicReference<Thread>();
      Future<PluginsConfiguration> second = executor.submit(() -> {
        secondThread.set(Thread.currentThread());
        return underTest.getPlugins(CONNECTION_ID);
      });
      // Either waiting for the first load, or done because it loaded the plugins a second time.
      await().atMost(5, TimeUnit.SECONDS).until(() -> second.isDone() || (secondThread.get() != null && secondThread.get().getState() == Thread.State.BLOCKED));
      releaseFirstLoad.countDown();

      assertThat(second.get(5, TimeUnit.SECONDS)).isSameAs(first.get(5, TimeUnit.SECONDS));
    }
    // One resolution per load, so exactly one set of plugins was loaded.
    verify(connectedStrategy, times(1)).resolveArtifacts();
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void should_not_let_an_unload_close_the_plugins_loaded_again_after_it(boolean connected) throws Exception {
    var loadedPlugins = new ArrayList<LoadedPlugins>();
    // Evicting replaces the cached strategy, which keeps resolving the state from before the unload. An eviction that comes after the
    // unload waits for the retry to have read the strategy, so that the retry resolves with the stale one.
    var freshStrategy = mock(ConnectedArtifactsLoadingStrategy.class);
    when(freshStrategy.resolveArtifacts()).thenReturn(plan("fresh.jar"));
    var cachedStrategy = new AtomicReference<>(connectedStrategy);
    var retryReadStrategy = new CountDownLatch(2);
    when(strategyFactory.getOrCreate(CONNECTION_ID)).thenAnswer(invocation -> {
      retryReadStrategy.countDown();
      return cachedStrategy.get();
    });
    doAnswer(invocation -> {
      retryReadStrategy.await(500, TimeUnit.MILLISECONDS);
      cachedStrategy.set(freshStrategy);
      return null;
    }).when(strategyFactory).evict(CONNECTION_ID);
    try (var unloader = Executors.newSingleThreadExecutor();
      var ignored = mockConstruction(PluginsLoader.class, (loader, context) -> when(loader.load(any(), any())).thenAnswer(invocation -> loadResult(loadedPlugins)))) {
      var unload = new AtomicReference<Future<?>>();
      var resolution = connected ? when(connectedStrategy.resolveArtifacts()) : when(standaloneStrategy.resolveArtifacts());
      // The unload starts while the first load is in progress, and is held once its eviction has started.
      resolution.thenAnswer(invocation -> {
        holdNextUnload.set(true);
        unload.set(unloader.submit(connected ? () -> underTest.unloadPlugins(CONNECTION_ID) : underTest::unloadEmbeddedPlugins));
        assertThat(unloadEvicting.await(5, TimeUnit.SECONDS)).isTrue();
        return plan("stale.jar");
      }).thenReturn(plan(connected ? "stale.jar" : "fresh.jar"));

      var config = connected ? underTest.getPlugins(CONNECTION_ID) : underTest.getEmbeddedPlugins();
      unload.get().get(5, TimeUnit.SECONDS);

      assertThat(config.artifactsResult().getResolvedArtifactByKey("java")).map(ResolvedArtifact::path).contains(Path.of("fresh.jar"));
      assertThat(connected ? pluginsRepository.getPlugins(CONNECTION_ID) : pluginsRepository.getEmbeddedPlugins()).isSameAs(config);
      assertThat(loadedPlugins).hasSize(2);
      verify(loadedPlugins.get(0)).close();
      verify(loadedPlugins.get(1), never()).close();
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void should_not_cache_plugins_loaded_before_an_unload_that_happened_during_the_load(boolean connected) throws Exception {
    // The first load reads the state from before the unload, which runs on another thread while that load is in progress.
    var resolution = connected ? when(connectedStrategy.resolveArtifacts()) : when(standaloneStrategy.resolveArtifacts());
    resolution.thenAnswer(invocation -> unloadDuringLoad(connected, "stale.jar")).thenReturn(plan("fresh.jar"));
    var loadedPlugins = new ArrayList<LoadedPlugins>();

    try (var ignored = mockConstruction(PluginsLoader.class, (loader, context) -> when(loader.load(any(), any())).thenAnswer(invocation -> loadResult(loadedPlugins)))) {
      var config = connected ? underTest.getPlugins(CONNECTION_ID) : underTest.getEmbeddedPlugins();

      assertThat(config.artifactsResult().getResolvedArtifactByKey("java")).map(ResolvedArtifact::path).contains(Path.of("fresh.jar"));
      assertThat(connected ? pluginsRepository.getPlugins(CONNECTION_ID) : pluginsRepository.getEmbeddedPlugins()).isSameAs(config);
      assertThat(loadedPlugins).hasSize(2);
      verify(loadedPlugins.get(0)).close();
      verify(loadedPlugins.get(1), never()).close();
    }
  }

  private ResolutionPlan unloadDuringLoad(boolean connected, String jar) throws Exception {
    // A new thread, unlike a pooled one, inherits the log output of the test. Times out if the unload waits for the load in progress.
    try (var unloader = Executors.newSingleThreadExecutor()) {
      unloader.submit(connected ? () -> underTest.unloadPlugins(CONNECTION_ID) : underTest::unloadEmbeddedPlugins).get(5, TimeUnit.SECONDS);
    }
    return plan(jar);
  }

  @Test
  void should_forget_the_load_state_of_a_removed_connection() {
    when(connectedStrategy.resolveArtifacts()).thenReturn(plan("loaded.jar"));
    try (var ignored = mockConstruction(PluginsLoader.class, (loader, context) -> when(loader.load(any(), any())).thenAnswer(invocation -> loadResult(new ArrayList<>())))) {
      underTest.getPlugins(CONNECTION_ID);
    }

    underTest.onConnectionRemoved(new ConnectionConfigurationRemovedEvent(CONNECTION_ID));
    underTest.unloadPlugins(CONNECTION_ID);

    assertThat(pluginsRepository.loadStateCount()).isZero();
  }

  private static ResolutionPlan plan(String jar) {
    return new ResolutionPlan(new ArtifactsLoadingResult(Map.of("java", new ResolvedArtifact(ArtifactState.ACTIVE, Path.of(jar), ArtifactOrigin.EMBEDDED, null))), List.of());
  }

  private static PluginsLoadResult loadResult(List<LoadedPlugins> loadedPlugins) {
    var plugins = mock(LoadedPlugins.class);
    loadedPlugins.add(plugins);
    var result = mock(PluginsLoadResult.class);
    when(result.getLoadedPlugins()).thenReturn(plugins);
    when(result.getPluginCheckResultByKeys()).thenReturn(Map.of());
    return result;
  }

  /**
   * Holds an unload once it evicted the plugins, until plugins are stored again or for a short while.
   */
  private class SlowUnloadRepository extends PluginsRepository {
    @Override
    public void unload(String connectionId) {
      super.unload(connectionId);
      holdAfterEviction();
    }

    @Override
    public void unloadEmbedded() {
      super.unloadEmbedded();
      holdAfterEviction();
    }

    @Override
    Lookup<PluginsConfiguration> getOrLoadPlugins(String connectionId, Supplier<PluginsConfiguration> loader) {
      return countStored(super.getOrLoadPlugins(connectionId, loader));
    }

    @Override
    Lookup<PluginsConfiguration> getOrLoadEmbeddedPlugins(Supplier<PluginsConfiguration> loader) {
      return countStored(super.getOrLoadEmbeddedPlugins(loader));
    }

    private Lookup<PluginsConfiguration> countStored(Lookup<PluginsConfiguration> lookup) {
      if (lookup.loaded()) {
        pluginsStored.countDown();
      }
      return lookup;
    }

    private void holdAfterEviction() {
      if (holdNextUnload.getAndSet(false)) {
        unloadEvicting.countDown();
        try {
          pluginsStored.await(500, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
        }
      }
    }
  }
}

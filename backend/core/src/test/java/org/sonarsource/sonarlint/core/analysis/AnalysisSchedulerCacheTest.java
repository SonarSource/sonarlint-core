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

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;
import org.sonarsource.sonarlint.core.commons.log.SonarLintLogTester;
import org.sonarsource.sonarlint.core.SonarQubeClientManager;
import org.sonarsource.sonarlint.core.UserPaths;
import org.sonarsource.sonarlint.core.plugin.resources.StandaloneResourceFetcher;
import org.sonarsource.sonarlint.core.fs.ClientFileSystemService;
import org.sonarsource.sonarlint.core.plugin.DownloadBatch;
import org.sonarsource.sonarlint.core.plugin.PluginLifecycleService;
import org.sonarsource.sonarlint.core.plugin.PluginsConfiguration;
import org.sonarsource.sonarlint.core.plugin.PluginsReloadedEvent;
import org.sonarsource.sonarlint.core.plugin.PluginsService;
import org.sonarsource.sonarlint.core.plugin.commons.LoadedPlugins;
import org.sonarsource.sonarlint.core.plugin.loading.strategy.ArtifactsLoadingResult;
import org.sonarsource.sonarlint.core.repository.config.ConfigurationRepository;
import org.sonarsource.sonarlint.core.serverconnection.ConnectionStorage;
import org.sonarsource.sonarlint.core.serverconnection.storage.PluginsStorage;
import org.sonarsource.sonarlint.core.serverconnection.storage.StaticResourceStorage;
import org.sonarsource.sonarlint.core.storage.StorageService;
import org.springframework.context.ApplicationEventPublisher;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AnalysisSchedulerCacheTest {

  @RegisterExtension
  private static final SonarLintLogTester logTester = new SonarLintLogTester();

  private final ApplicationEventPublisher eventPublisher = mock(ApplicationEventPublisher.class);

  @Test
  void reloadStandalonePlugins_evicts_caches_when_no_scheduler_started(@TempDir Path tempDir) {
    var userPaths = mockUserPaths(tempDir);
    var pluginLifecycleService = mock(PluginLifecycleService.class);

    var cache = new AnalysisSchedulerCache(userPaths,
      mock(ConfigurationRepository.class), mock(NodeJsService.class),
      mock(PluginsService.class), pluginLifecycleService,
      mock(ClientFileSystemService.class), mock(StorageService.class), mock(SonarQubeClientManager.class), mock(StandaloneResourceFetcher.class), eventPublisher);

    cache.reloadStandalonePlugins();

    var order = inOrder(pluginLifecycleService, eventPublisher);
    order.verify(pluginLifecycleService).unloadEmbeddedPluginsAndEvictCaches();
    order.verify(eventPublisher).publishEvent(new PluginsReloadedEvent(null));
  }

  @Test
  void reloadStandalonePluginsForLanguageSelection_reloads_plugins_when_no_scheduler_started(@TempDir Path tempDir) {
    var userPaths = mockUserPaths(tempDir);
    var pluginLifecycleService = mock(PluginLifecycleService.class);

    var cache = new AnalysisSchedulerCache(userPaths,
      mock(ConfigurationRepository.class), mock(NodeJsService.class),
      mock(PluginsService.class), pluginLifecycleService,
      mock(ClientFileSystemService.class), mock(StorageService.class), mock(SonarQubeClientManager.class), mock(StandaloneResourceFetcher.class), eventPublisher);

    cache.reloadStandalonePluginsForLanguageSelection();

    var order = inOrder(pluginLifecycleService, eventPublisher);
    order.verify(pluginLifecycleService).reloadEmbeddedPluginsAndEvictCaches();
    order.verify(eventPublisher).publishEvent(new PluginsReloadedEvent(null));
    verify(pluginLifecycleService, never()).unloadEmbeddedPluginsAndEvictCaches();
  }

  @Test
  void reloadPlugins_evicts_caches_when_no_connected_scheduler_exists(@TempDir Path tempDir) {
    var userPaths = mockUserPaths(tempDir);
    var pluginLifecycleService = mock(PluginLifecycleService.class);
    var resources = staticResources("conn1");

    var cache = new AnalysisSchedulerCache(userPaths,
      mock(ConfigurationRepository.class), mock(NodeJsService.class),
      mock(PluginsService.class), pluginLifecycleService,
      mock(ClientFileSystemService.class), resources.storage(), mock(SonarQubeClientManager.class), mock(StandaloneResourceFetcher.class), eventPublisher);

    cache.reloadPlugins("conn1");

    var order = inOrder(pluginLifecycleService, resources.resources(), eventPublisher);
    order.verify(pluginLifecycleService).unloadPluginsAndEvictCaches("conn1");
    order.verify(resources.resources()).purgeExcept(List.of());
    order.verify(eventPublisher).publishEvent(new PluginsReloadedEvent("conn1"));
  }

  @Test
  void reset_supplier_reloads_plugins_without_purging_again(@TempDir Path tempDir) {
    var pluginLifecycleService = mock(PluginLifecycleService.class);
    var resources = staticResources("conn");
    when(pluginLifecycleService.reloadPluginsAndEvictCaches("conn"))
      .thenReturn(new PluginsConfiguration(new ArtifactsLoadingResult(Map.of()), mock(LoadedPlugins.class), Map.of(), mock(DownloadBatch.class)));

    var cache = new AnalysisSchedulerCache(mockUserPaths(tempDir),
      mock(ConfigurationRepository.class), mock(NodeJsService.class),
      mock(PluginsService.class), pluginLifecycleService,
      mock(ClientFileSystemService.class), resources.storage(), mock(SonarQubeClientManager.class), mock(StandaloneResourceFetcher.class), eventPublisher);

    assertThat(cache.configurationAfterUnload("conn").get()).isNotNull();

    verify(pluginLifecycleService).reloadPluginsAndEvictCaches("conn");
    verify(resources.resources(), never()).purgeExcept(any());
  }

  @Test
  void reloadPlugins_still_unloads_when_the_purge_fails(@TempDir Path tempDir) {
    var pluginLifecycleService = mock(PluginLifecycleService.class);
    var resources = staticResources("conn");
    doThrow(new UncheckedIOException(new IOException("busy"))).when(resources.resources()).purgeExcept(any());

    var cache = new AnalysisSchedulerCache(mockUserPaths(tempDir),
      mock(ConfigurationRepository.class), mock(NodeJsService.class),
      mock(PluginsService.class), pluginLifecycleService,
      mock(ClientFileSystemService.class), resources.storage(), mock(SonarQubeClientManager.class), mock(StandaloneResourceFetcher.class), eventPublisher);

    cache.reloadPlugins("conn");

    verify(pluginLifecycleService).unloadPluginsAndEvictCaches("conn");
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void standalone_reload_with_a_started_scheduler_publishes_once_the_reset_has_reloaded_the_plugins(boolean forLanguageSelection, @TempDir Path tempDir) throws Exception {
    var pluginsService = mock(PluginsService.class);
    var pluginLifecycleService = mock(PluginLifecycleService.class);
    var configurationRepository = mock(ConfigurationRepository.class);
    when(configurationRepository.getEffectiveBinding("scope")).thenReturn(Optional.empty());
    when(pluginsService.getEmbeddedPlugins()).thenReturn(emptyPlugins());
    var reloading = new CountDownLatch(1);
    var releaseReload = new CountDownLatch(1);
    when(pluginLifecycleService.reloadEmbeddedPluginsAndEvictCaches()).thenAnswer(invocation -> {
      reloading.countDown();
      assertThat(releaseReload.await(5, TimeUnit.SECONDS)).isTrue();
      return emptyPlugins();
    });
    var cache = new AnalysisSchedulerCache(mockUserPaths(tempDir), configurationRepository, mock(NodeJsService.class),
      pluginsService, pluginLifecycleService,
      mock(ClientFileSystemService.class), mock(StorageService.class), mock(SonarQubeClientManager.class), mock(StandaloneResourceFetcher.class), eventPublisher);
    try {
      cache.getOrCreateAnalysisScheduler("scope");

      if (forLanguageSelection) {
        cache.reloadStandalonePluginsForLanguageSelection();
      } else {
        cache.reloadStandalonePlugins();
      }

      // The reset reloads on the analysis thread: nothing is published while that reload is in progress.
      assertThat(reloading.await(5, TimeUnit.SECONDS)).isTrue();
      verify(eventPublisher, never()).publishEvent(any(Object.class));
      releaseReload.countDown();

      verify(eventPublisher, timeout(5000)).publishEvent(new PluginsReloadedEvent(null));
      verify(pluginLifecycleService, never()).unloadEmbeddedPluginsAndEvictCaches();
    } finally {
      cache.shutdown();
    }
  }

  @Test
  void reloadPlugins_publishes_outside_the_monitor_held_by_stop(@TempDir Path tempDir) {
    var pluginLifecycleService = mock(PluginLifecycleService.class);
    var cache = new AnalysisSchedulerCache(mockUserPaths(tempDir),
      mock(ConfigurationRepository.class), mock(NodeJsService.class),
      mock(PluginsService.class), pluginLifecycleService,
      mock(ClientFileSystemService.class), staticResources("conn").storage(), mock(SonarQubeClientManager.class), mock(StandaloneResourceFetcher.class), eventPublisher);
    var publishedUnderMonitor = new AtomicBoolean(true);
    doAnswer(invocation -> {
      publishedUnderMonitor.set(Thread.holdsLock(cache));
      return null;
    }).when(eventPublisher).publishEvent(new PluginsReloadedEvent("conn"));

    cache.reloadPlugins("conn");

    verify(eventPublisher).publishEvent(new PluginsReloadedEvent("conn"));
    assertThat(publishedUnderMonitor).isFalse();
  }

  @Test
  void reloadPlugins_does_not_publish_when_the_unload_fails(@TempDir Path tempDir) {
    var pluginLifecycleService = mock(PluginLifecycleService.class);
    doThrow(new IllegalStateException("Unable to unload plugins")).when(pluginLifecycleService).unloadPluginsAndEvictCaches("conn");
    var cache = new AnalysisSchedulerCache(mockUserPaths(tempDir),
      mock(ConfigurationRepository.class), mock(NodeJsService.class),
      mock(PluginsService.class), pluginLifecycleService,
      mock(ClientFileSystemService.class), staticResources("conn").storage(), mock(SonarQubeClientManager.class), mock(StandaloneResourceFetcher.class), eventPublisher);

    assertThatThrownBy(() -> cache.reloadPlugins("conn")).hasMessage("Unable to unload plugins");

    verify(eventPublisher, never()).publishEvent(any(Object.class));
  }

  @Test
  void reloadPlugins_logs_a_failing_listener_instead_of_throwing(@TempDir Path tempDir) {
    doThrow(new IllegalStateException("listener failed")).when(eventPublisher).publishEvent(any(PluginsReloadedEvent.class));
    var cache = new AnalysisSchedulerCache(mockUserPaths(tempDir),
      mock(ConfigurationRepository.class), mock(NodeJsService.class),
      mock(PluginsService.class), mock(PluginLifecycleService.class),
      mock(ClientFileSystemService.class), staticResources("conn").storage(), mock(SonarQubeClientManager.class), mock(StandaloneResourceFetcher.class), eventPublisher);

    cache.reloadPlugins("conn");

    assertThat(logTester.logs()).contains("A listener failed after the plugins were reloaded");
  }

  private static PluginsConfiguration emptyPlugins() {
    return new PluginsConfiguration(new ArtifactsLoadingResult(Map.of()), mock(LoadedPlugins.class), Map.of(), mock(DownloadBatch.class));
  }

  private static Storage staticResources(String connectionId) {
    var storageService = mock(StorageService.class);
    var connection = mock(ConnectionStorage.class);
    var plugins = mock(PluginsStorage.class);
    var resources = mock(StaticResourceStorage.class);
    when(storageService.connection(connectionId)).thenReturn(connection);
    when(connection.plugins()).thenReturn(plugins);
    when(connection.staticResources()).thenReturn(resources);
    when(plugins.getStoredPlugins()).thenReturn(List.of());
    return new Storage(storageService, resources);
  }

  private record Storage(StorageService storage, StaticResourceStorage resources) {
  }

  private static UserPaths mockUserPaths(Path tempDir) {
    var userPaths = mock(UserPaths.class);
    when(userPaths.getWorkDir()).thenReturn(tempDir.resolve("work"));
    when(userPaths.getStorageRoot()).thenReturn(tempDir.resolve("storage"));
    return userPaths;
  }

}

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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;
import org.sonarsource.sonarlint.core.commons.log.SonarLintLogTester;
import org.sonarsource.sonarlint.core.SonarQubeClientManager;
import org.sonarsource.sonarlint.core.UserPaths;
import org.sonarsource.sonarlint.core.event.ConnectionCredentialsChangedEvent;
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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AnalysisSchedulerCacheTest {

  @RegisterExtension
  private static final SonarLintLogTester logTester = new SonarLintLogTester();

  @Test
  void reloadStandalonePlugins_evicts_caches_when_no_scheduler_started(@TempDir Path tempDir) {
    var userPaths = mockUserPaths(tempDir);
    var pluginLifecycleService = mock(PluginLifecycleService.class);

    var cache = new AnalysisSchedulerCache(userPaths,
      mock(ConfigurationRepository.class), mock(NodeJsService.class),
      mock(PluginsService.class), pluginLifecycleService,
      mock(ClientFileSystemService.class), mock(StorageService.class), mock(SonarQubeClientManager.class), mock(StandaloneResourceFetcher.class),
      mock(ApplicationEventPublisher.class));

    cache.reloadStandalonePlugins();

    verify(pluginLifecycleService).unloadEmbeddedPluginsAndEvictCaches();
  }

  @Test
  void reloadPlugins_evicts_caches_and_publishes_reloaded_event_when_no_connected_scheduler_exists(@TempDir Path tempDir) {
    var userPaths = mockUserPaths(tempDir);
    var pluginLifecycleService = mock(PluginLifecycleService.class);
    var resources = staticResources("conn1");
    var eventPublisher = mock(ApplicationEventPublisher.class);

    var cache = new AnalysisSchedulerCache(userPaths,
      mock(ConfigurationRepository.class), mock(NodeJsService.class),
      mock(PluginsService.class), pluginLifecycleService,
      mock(ClientFileSystemService.class), resources.storage(), mock(SonarQubeClientManager.class), mock(StandaloneResourceFetcher.class),
      eventPublisher);

    cache.reloadPlugins("conn1");

    var order = inOrder(pluginLifecycleService, resources.resources(), eventPublisher);
    order.verify(pluginLifecycleService).unloadPluginsAndEvictCaches("conn1");
    order.verify(resources.resources()).purgeExcept(List.of());
    order.verify(eventPublisher).publishEvent(new PluginsReloadedEvent("conn1"));
  }

  @Test
  void onCredentialsChanged_evicts_caches_when_no_connected_scheduler_exists(@TempDir Path tempDir) {
    var pluginLifecycleService = mock(PluginLifecycleService.class);
    var cache = new AnalysisSchedulerCache(mockUserPaths(tempDir),
      mock(ConfigurationRepository.class), mock(NodeJsService.class),
      mock(PluginsService.class), pluginLifecycleService,
      mock(ClientFileSystemService.class), mock(StorageService.class), mock(SonarQubeClientManager.class), mock(StandaloneResourceFetcher.class),
      mock(ApplicationEventPublisher.class));

    cache.onCredentialsChanged(new ConnectionCredentialsChangedEvent("conn1"));

    verify(pluginLifecycleService).unloadPluginsAndEvictCaches("conn1");
  }

  @Test
  void reset_supplier_reloads_plugins_without_purging_again(@TempDir Path tempDir) {
    var pluginLifecycleService = mock(PluginLifecycleService.class);
    var resources = staticResources("conn");
    when(pluginLifecycleService.reloadPluginsAndEvictCaches("conn"))
      .thenReturn(new PluginsConfiguration(mock(ArtifactsLoadingResult.class), mock(LoadedPlugins.class), Map.of(), mock(DownloadBatch.class)));

    var cache = new AnalysisSchedulerCache(mockUserPaths(tempDir),
      mock(ConfigurationRepository.class), mock(NodeJsService.class),
      mock(PluginsService.class), pluginLifecycleService,
      mock(ClientFileSystemService.class), resources.storage(), mock(SonarQubeClientManager.class), mock(StandaloneResourceFetcher.class),
      mock(ApplicationEventPublisher.class));

    assertThat(cache.configurationAfterUnload("conn").get()).isNotNull();

    verify(pluginLifecycleService).reloadPluginsAndEvictCaches("conn");
    verify(resources.resources(), never()).purgeExcept(any());
  }

  @Test
  void reloadPlugins_still_unloads_when_the_purge_fails(@TempDir Path tempDir) {
    var pluginLifecycleService = mock(PluginLifecycleService.class);
    var resources = staticResources("conn");
    var eventPublisher = mock(ApplicationEventPublisher.class);
    doThrow(new UncheckedIOException(new IOException("busy"))).when(resources.resources()).purgeExcept(any());

    var cache = new AnalysisSchedulerCache(mockUserPaths(tempDir),
      mock(ConfigurationRepository.class), mock(NodeJsService.class),
      mock(PluginsService.class), pluginLifecycleService,
      mock(ClientFileSystemService.class), resources.storage(), mock(SonarQubeClientManager.class), mock(StandaloneResourceFetcher.class),
      eventPublisher);

    cache.reloadPlugins("conn");

    verify(pluginLifecycleService).unloadPluginsAndEvictCaches("conn");
    verify(eventPublisher).publishEvent(new PluginsReloadedEvent("conn"));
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

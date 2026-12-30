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

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.sonarsource.sonarlint.core.analysis.NodeJsService;
import org.sonarsource.sonarlint.core.commons.api.SonarLanguage;
import org.sonarsource.sonarlint.core.commons.log.SonarLintLogTester;
import org.sonarsource.sonarlint.core.languages.LanguageSupportRepository;
import org.sonarsource.sonarlint.core.plugin.commons.LoadedPlugins;
import org.sonarsource.sonarlint.core.plugin.loading.strategy.ArtifactsLoadingResult;
import org.sonarsource.sonarlint.core.plugin.loading.strategy.ConnectedArtifactsLoadingStrategyFactory;
import org.sonarsource.sonarlint.core.plugin.loading.strategy.StandaloneArtifactsLoadingStrategy;
import org.sonarsource.sonarlint.core.plugin.skipped.SkippedPluginsRepository;
import org.sonarsource.sonarlint.core.plugin.source.ArtifactOrigin;
import org.sonarsource.sonarlint.core.plugin.source.ArtifactState;
import org.sonarsource.sonarlint.core.plugin.source.PendingDownload;
import org.sonarsource.sonarlint.core.plugin.source.ResolvedArtifact;
import org.sonarsource.sonarlint.core.plugin.source.binaries.BinariesArtifactSource;
import org.sonarsource.sonarlint.core.repository.connection.ConnectionConfigurationRepository;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.InitializeParams;
import org.sonarsource.sonarlint.core.storage.StorageService;
import org.sonarsource.sonarlint.core.sync.PluginsSynchronizedEvent;
import org.sonarsource.sonarlint.core.sync.ServerInfoSynchronization;
import org.springframework.context.ApplicationEventPublisher;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PluginsServiceRetryDownloadTest {

  @RegisterExtension
  private static final SonarLintLogTester logTester = new SonarLintLogTester();

  private static final String CPP = "cpp";

  private final PluginsRepository pluginsRepository = new PluginsRepository();
  private final LanguageSupportRepository languageSupportRepository = mock(LanguageSupportRepository.class);
  private final BinariesArtifactSource binariesArtifactSource = mock(BinariesArtifactSource.class);
  private final ApplicationEventPublisher eventPublisher = mock(ApplicationEventPublisher.class);
  private final List<Object> publishedEvents = new ArrayList<>();
  private final CompletableFuture<Void> download = new CompletableFuture<>();
  private int downloadStarts;
  private PluginsService underTest;

  @BeforeEach
  void prepare() {
    doAnswer(invocation -> publishedEvents.add(invocation.getArgument(0))).when(eventPublisher).publishEvent(any(Object.class));
    when(languageSupportRepository.getEnabledLanguagesInStandaloneMode()).thenReturn(Set.of(SonarLanguage.CPP));
    when(languageSupportRepository.getSupportedLanguagesInStandaloneMode()).thenReturn(Set.of(SonarLanguage.CPP));
    when(languageSupportRepository.getEnabledLanguagesInConnectedMode()).thenReturn(Set.of(SonarLanguage.CPP));
    when(binariesArtifactSource.planDownload(anyString())).thenReturn(Optional.empty());
    when(binariesArtifactSource.planDownload(CPP)).thenReturn(Optional.of(new PendingDownload(CPP, this::startDownload)));
    var initializeParams = mock(InitializeParams.class);
    when(initializeParams.getBackendCapabilities()).thenReturn(Set.of());
    underTest = new PluginsService(pluginsRepository, mock(SkippedPluginsRepository.class), mock(StorageService.class), initializeParams,
      mock(ConnectionConfigurationRepository.class), mock(NodeJsService.class), eventPublisher, mock(StandaloneArtifactsLoadingStrategy.class),
      mock(ConnectedArtifactsLoadingStrategyFactory.class), binariesArtifactSource, languageSupportRepository, blockingExecutor(),
      mock(ServerInfoSynchronization.class));
  }

  @Test
  void should_restart_a_failed_standalone_download_and_reload_standalone_plugins_once_it_succeeds() {
    var standalone = loadStandalone(failedOnDemand());

    underTest.retryDownload(null, SonarLanguage.CPP);

    assertThat(cachedState(standalone)).isEqualTo(ArtifactState.DOWNLOADING);
    assertThat(downloadStarts).isEqualTo(1);
    assertThat(publishedStatuses()).singleElement().satisfies(event -> {
      assertThat(event.connectionId()).isNull();
      assertThat(cppState(event)).isEqualTo(ArtifactState.DOWNLOADING);
    });
    assertThat(synchronizedConnections()).isEmpty();

    download.complete(null);

    assertThat(synchronizedConnections()).containsExactly((String) null);
  }

  @Test
  void should_retry_every_loaded_configuration_where_the_same_download_failed() {
    var standalone = loadStandalone(failedOnDemand());
    var requester = loadConnection("conn1", failedOnDemand());
    var active = new ResolvedArtifact(ArtifactState.ACTIVE, null, ArtifactOrigin.ON_DEMAND, null);
    var unaffected = loadConnection("conn2", active);

    underTest.retryDownload("conn1", SonarLanguage.CPP);

    assertThat(cachedState(standalone)).isEqualTo(ArtifactState.DOWNLOADING);
    assertThat(cachedState(requester)).isEqualTo(ArtifactState.DOWNLOADING);
    assertThat(unaffected.artifactsResult().getResolvedArtifactByKey(CPP)).contains(active);
    assertThat(publishedStatuses()).extracting(PluginStatusesChangedEvent::connectionId).containsExactlyInAnyOrder(null, "conn1");
    assertThat(downloadStarts).isEqualTo(1);

    download.complete(null);

    assertThat(synchronizedConnections()).containsExactlyInAnyOrder(null, "conn1");
  }

  @Test
  void should_not_reload_standalone_plugins_that_were_not_loaded() {
    loadConnection("conn", failedOnDemand());

    underTest.retryDownload("conn", SonarLanguage.CPP);
    download.complete(null);

    assertThat(synchronizedConnections()).containsExactly("conn");
  }

  @Test
  void should_not_reload_plugins_when_the_retried_download_fails() {
    loadStandalone(failedOnDemand());

    underTest.retryDownload(null, SonarLanguage.CPP);
    download.completeExceptionally(new IOException("download failed"));

    assertThat(synchronizedConnections()).isEmpty();
  }

  @Test
  void should_put_the_failure_back_when_the_download_cannot_start() {
    when(binariesArtifactSource.planDownload(CPP)).thenReturn(Optional.of(new PendingDownload(CPP, PluginsServiceRetryDownloadTest::failToStart)));
    var standalone = loadStandalone(failedOnDemand());

    underTest.retryDownload(null, SonarLanguage.CPP);

    assertThat(cachedState(standalone)).isEqualTo(ArtifactState.FAILED);
    assertThat(publishedStatuses()).extracting(PluginsServiceRetryDownloadTest::cppState)
      .containsExactly(ArtifactState.DOWNLOADING, ArtifactState.FAILED);
    assertThat(standalone.isFailedOnDemandDownload(CPP)).isTrue();
  }

  @Test
  void should_start_the_download_and_rethrow_when_publishing_the_statuses_fails() {
    var publicationFailure = new IllegalStateException("status listener failed");
    doThrow(publicationFailure).when(eventPublisher).publishEvent(any(PluginStatusesChangedEvent.class));
    var standalone = loadStandalone(failedOnDemand());

    var thrown = assertThrows(IllegalStateException.class, () -> underTest.retryDownload(null, SonarLanguage.CPP));

    assertThat(thrown).isSameAs(publicationFailure);
    assertThat(downloadStarts).isEqualTo(1);
    assertThat(cachedState(standalone)).isEqualTo(ArtifactState.DOWNLOADING);
    download.complete(null);
    assertThat(synchronizedConnections()).containsExactly((String) null);
  }

  @Test
  void should_put_the_failure_back_when_publishing_fails_and_the_download_cannot_start() {
    var publicationFailure = new IllegalStateException("status listener failed");
    doThrow(publicationFailure).doNothing().when(eventPublisher).publishEvent(any(PluginStatusesChangedEvent.class));
    when(binariesArtifactSource.planDownload(CPP)).thenReturn(Optional.of(new PendingDownload(CPP, PluginsServiceRetryDownloadTest::failToStart)));
    var standalone = loadStandalone(failedOnDemand());

    var thrown = assertThrows(IllegalStateException.class, () -> underTest.retryDownload(null, SonarLanguage.CPP));

    assertThat(thrown).isSameAs(publicationFailure);
    assertThat(cachedState(standalone)).isEqualTo(ArtifactState.FAILED);
    when(binariesArtifactSource.planDownload(CPP)).thenReturn(Optional.of(new PendingDownload(CPP, this::startDownload)));
    underTest.retryDownload(null, SonarLanguage.CPP);
    assertThat(downloadStarts).isEqualTo(1);
    assertThat(cachedState(standalone)).isEqualTo(ArtifactState.DOWNLOADING);
  }

  @Test
  void should_retry_a_download_whose_failure_is_only_known_to_its_batch() {
    var failedBatch = new DownloadBatch(List.of(new PendingDownload(CPP, () -> CompletableFuture.failedFuture(new IOException("failed")))), blockingExecutor());
    failedBatch.start(() -> {
    });
    var standalone = new PluginsConfiguration(new ArtifactsLoadingResult(Map.of(CPP, ResolvedArtifact.downloading(ArtifactOrigin.ON_DEMAND))), mock(LoadedPlugins.class),
      Map.of(), failedBatch);
    pluginsRepository.getOrLoadEmbeddedPlugins(() -> standalone);

    underTest.retryDownload(null, SonarLanguage.CPP);

    assertThat(failedBatch.hasFailed(CPP)).isFalse();
    assertThat(downloadStarts).isEqualTo(1);
    assertThat(cppState(publishedStatuses().get(0))).isEqualTo(ArtifactState.DOWNLOADING);
  }

  @Test
  void should_not_retry_a_language_that_is_not_enabled() {
    when(languageSupportRepository.getEnabledLanguagesInStandaloneMode()).thenReturn(Set.of(SonarLanguage.JAVA));
    loadStandalone(failedOnDemand());

    underTest.retryDownload(null, SonarLanguage.CPP);

    assertNothingRetried();
  }

  @Test
  void should_not_retry_an_embedded_failure() {
    loadStandalone(new ResolvedArtifact(ArtifactState.FAILED, null, ArtifactOrigin.EMBEDDED, null));

    underTest.retryDownload(null, SonarLanguage.CPP);

    assertNothingRetried();
  }

  @Test
  void should_not_retry_when_plugins_are_not_loaded() {
    underTest.retryDownload(null, SonarLanguage.CPP);
    underTest.retryDownload("conn", SonarLanguage.CPP);

    assertNothingRetried();
  }

  @Test
  void should_not_retry_an_artifact_that_binaries_does_not_publish() {
    when(binariesArtifactSource.planDownload(CPP)).thenReturn(Optional.empty());
    var standalone = loadStandalone(failedOnDemand());

    underTest.retryDownload(null, SonarLanguage.CPP);

    assertNothingRetried();
    assertThat(cachedState(standalone)).isEqualTo(ArtifactState.FAILED);
  }

  private CompletableFuture<Void> startDownload() {
    downloadStarts++;
    return download;
  }

  private static CompletableFuture<Void> failToStart() {
    throw new IllegalStateException("cannot start");
  }

  private void assertNothingRetried() {
    assertThat(downloadStarts).isZero();
    assertThat(publishedEvents).isEmpty();
  }

  private PluginsConfiguration loadStandalone(ResolvedArtifact cpp) {
    var config = configuration(cpp);
    pluginsRepository.getOrLoadEmbeddedPlugins(() -> config);
    return config;
  }

  private PluginsConfiguration loadConnection(String connectionId, ResolvedArtifact cpp) {
    var config = configuration(cpp);
    pluginsRepository.getOrLoadPlugins(connectionId, () -> config);
    return config;
  }

  private static PluginsConfiguration configuration(ResolvedArtifact cpp) {
    return new PluginsConfiguration(new ArtifactsLoadingResult(Map.of(CPP, cpp)), mock(LoadedPlugins.class), Map.of(), new DownloadBatch(List.of(), Runnable::run));
  }

  private static ResolvedArtifact failedOnDemand() {
    return new ResolvedArtifact(ArtifactState.FAILED, null, ArtifactOrigin.ON_DEMAND, null);
  }

  private static ArtifactState cachedState(PluginsConfiguration config) {
    return config.artifactsResult().getResolvedArtifactByKey(CPP).orElseThrow().state();
  }

  private List<PluginStatusesChangedEvent> publishedStatuses() {
    return publishedEvents.stream().filter(PluginStatusesChangedEvent.class::isInstance).map(PluginStatusesChangedEvent.class::cast).toList();
  }

  private List<String> synchronizedConnections() {
    return publishedEvents.stream().filter(PluginsSynchronizedEvent.class::isInstance).map(event -> ((PluginsSynchronizedEvent) event).connectionId()).toList();
  }

  private static ArtifactState cppState(PluginStatusesChangedEvent event) {
    return event.pluginStatuses().stream().filter(status -> status.language() == SonarLanguage.CPP).findFirst().orElseThrow().state();
  }

  /**
   * Runs each task to completion before returning, on another thread: the download callback clears the log target of
   * the thread it runs on, and the test thread must keep the one set by the log tester.
   */
  private static ExecutorService blockingExecutor() {
    var executor = mock(ExecutorService.class);
    doAnswer(invocation -> {
      var thread = new Thread(invocation.getArgument(0, Runnable.class));
      thread.start();
      thread.join();
      return null;
    }).when(executor).execute(any());
    return executor;
  }
}

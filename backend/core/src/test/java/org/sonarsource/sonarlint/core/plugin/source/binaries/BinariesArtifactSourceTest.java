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
package org.sonarsource.sonarlint.core.plugin.source.binaries;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.jar.Attributes;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import javax.annotation.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;
import org.sonarsource.sonarlint.core.UserPaths;
import org.sonarsource.sonarlint.core.commons.Version;
import org.sonarsource.sonarlint.core.commons.api.SonarLanguage;
import org.sonarsource.sonarlint.core.commons.log.SonarLintLogTester;
import org.sonarsource.sonarlint.core.event.PluginStatusUpdateEvent;
import org.sonarsource.sonarlint.core.http.HttpClient;
import org.sonarsource.sonarlint.core.http.HttpClientProvider;
import org.sonarsource.sonarlint.core.plugin.PluginStatus;
import org.sonarsource.sonarlint.core.plugin.source.ArtifactOrigin;
import org.sonarsource.sonarlint.core.plugin.source.ArtifactState;
import org.sonarsource.sonarlint.core.plugin.source.AvailableArtifact;
import org.sonarsource.sonarlint.core.plugin.source.PendingDownload;
import org.sonarsource.sonarlint.core.plugin.source.ResolvedArtifact;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.CSharpRuntime;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.InitializeParams;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.LanguageSpecificRequirements;
import org.springframework.context.ApplicationEventPublisher;
import uk.org.webcompere.systemstubs.jupiter.SystemStub;
import uk.org.webcompere.systemstubs.jupiter.SystemStubsExtension;
import uk.org.webcompere.systemstubs.properties.SystemProperties;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(SystemStubsExtension.class)
class BinariesArtifactSourceTest {

  @SystemStub
  private SystemProperties systemProperties;

  @RegisterExtension
  private static final SonarLintLogTester logTester = new SonarLintLogTester();

  @TempDir
  Path tempDir;

  private HttpClientProvider httpClientProvider;
  private ApplicationEventPublisher eventPublisher;
  private List<PluginStatus> capturedStatuses;
  private BinariesSignatureVerifier signatureVerifier;
  private BinariesLocalCacheManager cacheManager;

  @BeforeEach
  void setUp() {
    httpClientProvider = mock(HttpClientProvider.class);
    eventPublisher = mock(ApplicationEventPublisher.class);
    signatureVerifier = mock(BinariesSignatureVerifier.class);
    cacheManager = mock(BinariesLocalCacheManager.class);
    capturedStatuses = new CopyOnWriteArrayList<>();
    doAnswer(inv -> {
      capturedStatuses.addAll(inv.getArgument(0, PluginStatusUpdateEvent.class).newStatuses());
      return null;
    }).when(eventPublisher).publishEvent(any(PluginStatusUpdateEvent.class));
  }

  @Test
  void load_should_return_empty_when_plugin_key_not_handled() {
    var source = buildSource();

    var result = source.load(Set.of("java"));

    assertThat(result.resolvedArtifactsByKey()).doesNotContainKey("java");
  }

  @Test
  void load_should_return_downloading_on_first_async_call_for_cfamily() {
    var executor = mock(ExecutorService.class);
    var source = buildSource(executor);

    var result = source.load(Set.of("cpp"));

    verifyNoInteractions(executor, httpClientProvider);
    assertThat(result.pendingDownloads()).hasSize(1);
    var pending = result.pendingDownloads().getFirst();
    assertThat(pending.artifactKey()).isEqualTo("cpp");
    var future = pending.starter().get();
    verify(executor).execute(any(Runnable.class));
    assertThat(future).isNotDone();
    assertThat(result.resolvedArtifactsByKey().get("cpp"))
      .usingRecursiveComparison()
      .isEqualTo(downloading());
  }

  @Test
  void load_should_return_downloading_while_same_artifact_is_in_progress() {
    var proceedLatch = new CountDownLatch(1);
    mockBlockingHttpClient(proceedLatch);
    var source = buildSource();
    try {
      var running = source.load(Set.of("cpp")).pendingDownloads().getFirst().starter().get();

      var result = source.load(Set.of("cpp"));
      assertThat(result.pendingDownloads().getFirst().starter().get()).isSameAs(running);

      assertThat(result.resolvedArtifactsByKey().get("cpp"))
        .usingRecursiveComparison()
        .isEqualTo(downloading());
    } finally {
      proceedLatch.countDown();
      await().atMost(5, TimeUnit.SECONDS).until(() -> !capturedStatuses.isEmpty());
    }
  }

  @Test
  void load_should_fire_failed_event_on_async_download_error() {
    var httpClient = mock(HttpClient.class);
    when(httpClient.get(anyString())).thenThrow(new RuntimeException("Connection refused"));
    when(httpClientProvider.getHttpClientWithoutAuth()).thenReturn(httpClient);
    var source = buildSource();

    var result = source.load(Set.of("cpp"));
    var downloadFuture = result.pendingDownloads().getFirst().starter().get();

    await().atMost(5, TimeUnit.SECONDS).until(() -> capturedStatuses.size() == 3);
    assertThat(capturedStatuses).containsExactlyInAnyOrder(
      failedStatus(SonarLanguage.C),
      failedStatus(SonarLanguage.CPP),
      failedStatus(SonarLanguage.OBJC));
    await().atMost(5, TimeUnit.SECONDS).until(downloadFuture::isCompletedExceptionally);
  }

  @Test
  void load_should_fire_failed_event_when_signature_verification_fails() throws Exception {
    mockSuccessfulHttpClient();
    when(signatureVerifier.verify(any(Path.class), any(BinariesArtifact.class))).thenReturn(false);
    var source = buildSource();

    var result = source.load(Set.of("cpp"));
    var downloadFuture = result.pendingDownloads().getFirst().starter().get();

    await().atMost(5, TimeUnit.SECONDS).until(() -> capturedStatuses.size() == 3);
    assertThat(capturedStatuses).containsExactlyInAnyOrder(
      failedStatus(SonarLanguage.C),
      failedStatus(SonarLanguage.CPP),
      failedStatus(SonarLanguage.OBJC));
    await().atMost(5, TimeUnit.SECONDS).until(downloadFuture::isCompletedExceptionally);
  }

  @Test
  void load_should_fire_failed_event_when_the_jar_of_a_zip_plugin_does_not_match_its_bundled_hash() throws Exception {
    mockSuccessfulHttpClient();
    when(signatureVerifier.verify(any(Path.class), any(BinariesArtifact.class))).thenReturn(false);
    var source = buildSource();

    var result = source.load(Set.of("javascript"));
    var downloadFuture = result.pendingDownloads().getFirst().starter().get();

    await().atMost(5, TimeUnit.SECONDS).until(() -> capturedStatuses.size() == BinariesArtifact.JS.getLanguages().size());
    assertThat(capturedStatuses).containsExactlyInAnyOrderElementsOf(BinariesArtifact.JS.getLanguages().stream().map(BinariesArtifactSourceTest::failedStatus).toList());
    await().atMost(5, TimeUnit.SECONDS).until(downloadFuture::isCompletedExceptionally);
    assertThatThrownBy(downloadFuture::get).hasRootCauseMessage("Integrity verification failed for javascript");
    assertThat(cachedJar(BinariesArtifact.JS)).doesNotExist();
  }

  @Test
  void load_should_download_again_a_cached_jar_of_a_zip_plugin_that_does_not_match_its_bundled_hash() throws Exception {
    mockSuccessfulHttpClient();
    var cached = cachedJar(BinariesArtifact.JS);
    Files.createDirectories(cached.getParent());
    Files.writeString(cached, "tampered");
    when(signatureVerifier.verify(any(Path.class), any(BinariesArtifact.class))).thenReturn(false);
    var source = buildSource();

    var result = source.load(Set.of("javascript"));

    assertThat(result.resolvedArtifactsByKey().get("javascript").state()).isEqualTo(ArtifactState.DOWNLOADING);
    assertThat(result.pendingDownloads()).hasSize(1);
    assertThat(cached).doesNotExist();
  }

  @Test
  void load_should_use_a_cached_jar_of_a_zip_plugin_that_matches_its_bundled_hash() throws Exception {
    var cached = cachedJar(BinariesArtifact.JS);
    Files.createDirectories(cached.getParent());
    Files.writeString(cached, "genuine");
    when(signatureVerifier.verify(cached, BinariesArtifact.JS)).thenReturn(true);
    var source = buildSource();

    var result = source.load(Set.of("javascript"));

    assertThat(result.resolvedArtifactsByKey().get("javascript").state()).isEqualTo(ArtifactState.ACTIVE);
    assertThat(result.pendingDownloads()).isEmpty();
    assertThat(cached).exists();
  }

  private Path cachedJar(BinariesArtifact artifact) {
    return BinariesArtifactSource.versionDirectory(tempDir, artifact.artifactKey(), artifact.version())
      .resolve(String.format("sonar-%s-plugin-%s.jar", artifact.artifactKey(), artifact.version()));
  }

  /**
   * Regression test for the infinite plugin reload loop triggered by a failed on-demand download.
   *
   * The bug: downloadAndFireEvent() swallowed exceptions, completing the download future normally.
   * whenAllArtifactsDownloaded therefore always published PluginsSynchronizedEvent, which
   * triggered ResetPluginsCommand -> cache clear -> new download -> infinite loop.
   *
   * The fix: rethrow the exception so the future completes exceptionally, preventing
   * PluginsSynchronizedEvent from being published and stopping the loop.
   */
  @Test
  void failed_download_future_completes_exceptionally_preventing_plugin_reload_loop() {
    var httpClient = mock(HttpClient.class);
    when(httpClient.get(anyString())).thenThrow(new RuntimeException("Connection refused"));
    when(httpClientProvider.getHttpClientWithoutAuth()).thenReturn(httpClient);
    var source = buildSource();

    var loadResult = source.load(Set.of("cpp"));
    var downloadFuture = loadResult.pendingDownloads().getFirst().starter().get();

    await().atMost(5, TimeUnit.SECONDS).until(downloadFuture::isDone);
    assertThat(downloadFuture).isCompletedExceptionally();
  }

  @Test
  void load_should_fire_active_event_covering_all_languages_on_successful_async_download() throws Exception {
    mockSuccessfulHttpClient();
    when(signatureVerifier.verify(any(Path.class), any(BinariesArtifact.class))).thenReturn(true);
    var source = buildSource();

    source.load(Set.of("cpp")).pendingDownloads().forEach(BinariesArtifactSourceTest::startDownload);

    await().atMost(10, TimeUnit.SECONDS).until(() -> capturedStatuses.size() == 3);
    var artifactVersion = BinariesArtifact.CFAMILY_PLUGIN.version();
    var pluginPath = tempDir.resolve("ondemand-plugins").resolve("cpp").resolve(artifactVersion)
      .resolve("sonar-cpp-plugin-" + artifactVersion + ".jar");
    assertThat(capturedStatuses).containsExactlyInAnyOrder(
      activeStatus(SonarLanguage.C, pluginPath),
      activeStatus(SonarLanguage.CPP, pluginPath),
      activeStatus(SonarLanguage.OBJC, pluginPath));
    // cleanupOldVersions must receive the artifact-key directory (.../ondemand-plugins/cpp/),
    // not the version directory or the JAR's parent
    verify(cacheManager).cleanupOldVersions(
      tempDir.resolve("ondemand-plugins").resolve("cpp"),
      artifactVersion);
  }

  @Test
  void list_AvailablePlugins_should_return_entries_for_all_plugins() throws Exception {
    mockSuccessfulHttpClient();
    when(signatureVerifier.verify(any(Path.class), any(BinariesArtifact.class))).thenReturn(true);
    var source = buildSource(Executors.newCachedThreadPool(), CSharpRuntime.ROSLYN);

    var listed = source.listAvailableArtifacts(EnumSet.allOf(SonarLanguage.class));
    // Java is embedded by the IDEs. C and C++ share the "cpp" artifact.
    assertThat(listed)
      .extracting(AvailableArtifact::key)
      .containsExactlyInAnyOrder(
        "cpp", "csharp", "javascript", "php", "python", "kotlin", "ruby", "go",
        "web", "xml", "text", "iac", "vbnet");
  }

  @Test
  void offers_omnisharp_only_to_clients_using_the_omnisharp_runtime() {
    assertThat(buildSource(Executors.newCachedThreadPool(), CSharpRuntime.OMNISHARP).listAvailableArtifacts(Set.of(SonarLanguage.CS)))
      .extracting(AvailableArtifact::key)
      .contains("omnisharp");
    assertThat(buildSource(Executors.newCachedThreadPool(), CSharpRuntime.ROSLYN).listAvailableArtifacts(Set.of(SonarLanguage.CS)))
      .extracting(AvailableArtifact::key)
      .doesNotContain("omnisharp");
    assertThat(buildSource(Executors.newCachedThreadPool(), null).listAvailableArtifacts(Set.of(SonarLanguage.CS)))
      .extracting(AvailableArtifact::key)
      .doesNotContain("omnisharp");
  }

  @Test
  void does_not_offer_omnisharp_when_c_sharp_is_not_enabled() {
    assertThat(buildSource(Executors.newCachedThreadPool(), CSharpRuntime.OMNISHARP).listAvailableArtifacts(Set.of(SonarLanguage.CPP)))
      .extracting(AvailableArtifact::key)
      .doesNotContain("omnisharp");
  }

  @Test
  void plans_a_download_only_for_artifacts_published_on_binaries() {
    var executor = mock(ExecutorService.class);
    var source = buildSource(executor);

    assertThat(source.planDownload("not-a-plugin")).isEmpty();
    var download = source.planDownload("cpp").orElseThrow();
    verify(executor, never()).execute(any(Runnable.class));

    var started = download.starter().get();

    assertThat(download.artifactKey()).isEqualTo("cpp");
    assertThat(started).isNotDone();
    verify(executor).execute(any(Runnable.class));
  }

  @Test
  void offers_nothing_when_downloads_are_disabled() {
    var executor = mock(ExecutorService.class);
    var source = buildSource(executor);
    systemProperties.set(BinariesArtifact.PROPERTY_URL_PATTERN, "");

    assertThat(source.listAvailableArtifacts(Set.of(SonarLanguage.CPP))).isEmpty();
    assertThat(source.load(Set.of("cpp")).resolvedArtifactsByKey()).isEmpty();
    assertThat(source.load(Set.of("cpp")).pendingDownloads()).isEmpty();
    assertThat(source.planDownload("cpp")).isEmpty();
    verify(executor, never()).execute(any(Runnable.class));
  }

  private static void startDownload(PendingDownload download) {
    download.starter().get();
  }

  private BinariesArtifactSource buildSource() {
    return buildSource(Executors.newCachedThreadPool());
  }

  private BinariesArtifactSource buildSource(ExecutorService executor) {
    return buildSource(executor, null);
  }

  private BinariesArtifactSource buildSource(ExecutorService executor, @Nullable CSharpRuntime csharpRuntime) {
    var userPaths = mock(UserPaths.class);
    when(userPaths.getStorageRoot()).thenReturn(tempDir);
    var initializeParams = mock(InitializeParams.class);
    when(initializeParams.getLanguageSpecificRequirements()).thenReturn(new LanguageSpecificRequirements(null, csharpRuntime));
    return new BinariesArtifactSource(userPaths, httpClientProvider, eventPublisher, executor, signatureVerifier, cacheManager, initializeParams);
  }

  private void mockSuccessfulHttpClient() throws Exception {
    var jarBytes = createMinimalPluginJarBytes("cpp", "1.0.0");
    var httpClient = mock(HttpClient.class);
    var response = mock(HttpClient.Response.class);
    when(response.code()).thenReturn(200);
    when(response.isSuccessful()).thenReturn(true);
    when(response.bodyAsStream()).thenReturn(new ByteArrayInputStream(jarBytes));
    when(httpClient.get(anyString())).thenReturn(response);
    when(httpClientProvider.getHttpClientWithoutAuth()).thenReturn(httpClient);
  }

  private void mockBlockingHttpClient(CountDownLatch proceedLatch) {
    var httpClient = mock(HttpClient.class);
    var response = mock(HttpClient.Response.class);
    when(response.isSuccessful()).thenReturn(true);
    when(response.code()).thenReturn(200);
    when(response.bodyAsStream()).thenAnswer(inv -> awaitAndReturnEmpty(proceedLatch));
    when(httpClient.get(anyString())).thenReturn(response);
    when(httpClientProvider.getHttpClientWithoutAuth()).thenReturn(httpClient);
  }

  private static InputStream awaitAndReturnEmpty(CountDownLatch latch) throws InterruptedException {
    latch.await();
    return InputStream.nullInputStream();
  }

  private static byte[] createMinimalPluginJarBytes(String pluginKey, String pluginVersion) throws IOException {
    var tempJar = Files.createTempFile("test-plugin", ".jar");
    try {
      var manifest = new Manifest();
      manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
      manifest.getMainAttributes().putValue("Plugin-Key", pluginKey);
      manifest.getMainAttributes().putValue("Plugin-Version", pluginVersion);
      try (var jos = new JarOutputStream(Files.newOutputStream(tempJar), manifest)) {
        // minimal JAR with only the manifest
      }
      return Files.readAllBytes(tempJar);
    } finally {
      Files.deleteIfExists(tempJar);
    }
  }

  private static ResolvedArtifact downloading() {
    return new ResolvedArtifact(ArtifactState.DOWNLOADING, null, ArtifactOrigin.ON_DEMAND, null);
  }

  private static PluginStatus activeStatus(SonarLanguage lang, Path path) {
    return PluginStatus.forLanguage(lang, ArtifactState.ACTIVE, ArtifactOrigin.ON_DEMAND,
      Version.create(BinariesArtifact.CFAMILY_PLUGIN.version()), null, path, null);
  }

  private static PluginStatus failedStatus(SonarLanguage lang) {
    return PluginStatus.forLanguage(lang, ArtifactState.FAILED, null, null, null, null, null);
  }
}

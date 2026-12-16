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

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import org.apache.commons.io.FileUtils;
import org.sonarsource.sonarlint.core.UserPaths;
import org.sonarsource.sonarlint.core.commons.Version;
import org.sonarsource.sonarlint.core.commons.api.SonarLanguage;
import org.sonarsource.sonarlint.core.commons.log.SonarLintLogger;
import org.sonarsource.sonarlint.core.commons.plugins.SonarArtifact;
import org.sonarsource.sonarlint.core.commons.plugins.SonarPlugin;
import org.sonarsource.sonarlint.core.event.PluginStatusUpdateEvent;
import org.sonarsource.sonarlint.core.http.HttpClientProvider;
import org.sonarsource.sonarlint.core.plugin.PluginStatus;
import org.sonarsource.sonarlint.core.plugin.source.ArtifactOrigin;
import org.sonarsource.sonarlint.core.plugin.source.ArtifactSource;
import org.sonarsource.sonarlint.core.plugin.source.ArtifactState;
import org.sonarsource.sonarlint.core.plugin.source.AvailableArtifact;
import org.sonarsource.sonarlint.core.plugin.source.LoadResult;
import org.sonarsource.sonarlint.core.plugin.source.PendingDownload;
import org.sonarsource.sonarlint.core.plugin.source.ResolvedArtifact;
import org.sonarsource.sonarlint.core.plugin.source.UniqueTaskExecutor;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.CSharpRuntime;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.InitializeParams;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.ApplicationEventPublisher;

/**
 * Artifact source backed by publicly downloadable artifacts from binaries.sonarsource.com.
 * Handles plugins published on binaries.sonarsource.com. The OmniSharp plugin is only offered to clients that declare the
 * {@link CSharpRuntime#OMNISHARP} runtime.
 *
 * <p>{@link #listAvailableArtifacts(Set)} is a pure query: it returns all known artifacts, with a
 * non-null {@code jarPath} only for those already cached and verified on disk. {@link #load(Set)}
 * plans a background download when the artifact is not yet cached, returning
 * {@link ArtifactState#DOWNLOADING} immediately. A {@link PluginStatusUpdateEvent} is published
 * when the download completes. When {@link BinariesArtifact#areDownloadsDisabled()}, this source offers nothing.</p>
 */
public class BinariesArtifactSource implements ArtifactSource {

  private static final SonarLintLogger LOG = SonarLintLogger.get();
  private static final String CACHE_SUBDIR = "ondemand-plugins";

  private final Path cacheBaseDirectory;
  private final HttpClientProvider httpClientProvider;
  private final BinariesSignatureVerifier signatureVerifier;
  private final BinariesLocalCacheManager cacheManager;
  private final ApplicationEventPublisher eventPublisher;
  private final UniqueTaskExecutor uniqueTaskExecutor;
  private final boolean omnisharpRuntimeDeclared;

  private final Map<String, Path> cachedArtifactPaths = new ConcurrentHashMap<>();

  BinariesArtifactSource(UserPaths userPaths, HttpClientProvider httpClientProvider,
    ApplicationEventPublisher eventPublisher, @Qualifier("pluginDownloadExecutor") ExecutorService downloadExecutor,
    BinariesSignatureVerifier signatureVerifier, BinariesLocalCacheManager binariesLocalCacheManager, InitializeParams initializeParams) {
    this.cacheBaseDirectory = cacheDirectory(userPaths.getStorageRoot());
    this.httpClientProvider = httpClientProvider;
    this.signatureVerifier = signatureVerifier;
    this.cacheManager = binariesLocalCacheManager;
    this.eventPublisher = eventPublisher;
    this.uniqueTaskExecutor = new UniqueTaskExecutor(downloadExecutor);
    var languageSpecificRequirements = initializeParams.getLanguageSpecificRequirements();
    this.omnisharpRuntimeDeclared = languageSpecificRequirements != null && languageSpecificRequirements.getCsharpRuntime() == CSharpRuntime.OMNISHARP;
  }

  /**
   * Returns all artifacts known to this source whose languages intersect {@code enabledLanguages}.
   * No downloads triggered.
   */
  @Override
  public List<AvailableArtifact> listAvailableArtifacts(Set<SonarLanguage> enabledLanguages) {
    if (BinariesArtifact.areDownloadsDisabled()) {
      return List.of();
    }
    return Arrays.stream(BinariesArtifact.values())
      .filter(this::isEnabledByClientRuntime)
      .filter(artifact -> artifact.getLanguages().stream().anyMatch(enabledLanguages::contains))
      .map(artifact -> new AvailableArtifact(artifact.artifactKey(), Version.create(artifact.version()), false,
        SonarPlugin.findByKey(artifact.artifactKey()).<SonarArtifact>map(p -> p)))
      .toList();
  }

  /**
   * The OmniSharp plugin is only downloaded for a client that declares the {@code OMNISHARP} C# runtime.
   */
  private boolean isEnabledByClientRuntime(BinariesArtifact artifact) {
    return artifact != BinariesArtifact.OMNISHARP || omnisharpRuntimeDeclared;
  }

  @Override
  public LoadResult load(Set<String> artifactKeys) {
    var resolved = new HashMap<String, ResolvedArtifact>();
    var pendingDownloads = new ArrayList<PendingDownload>();
    if (BinariesArtifact.areDownloadsDisabled()) {
      return new LoadResult(resolved, pendingDownloads);
    }
    for (var key : artifactKeys) {
      var artifact = BinariesArtifact.findByKey(key).orElse(null);
      if (artifact == null) {
        continue;
      }
      var cached = findCachedArtifact(artifact);
      if (cached.isPresent()) {
        resolved.put(key, cached.get());
      } else {
        resolved.put(key, ResolvedArtifact.downloading(ArtifactOrigin.ON_DEMAND));
        pendingDownloads.add(new PendingDownload(key, () -> startDownload(artifact)));
      }
    }
    return new LoadResult(resolved, pendingDownloads);
  }

  private CompletableFuture<Void> startDownload(BinariesArtifact artifact) {
    return uniqueTaskExecutor.scheduleIfAbsent(artifact.artifactKey(), () -> downloadAndFireEvent(artifact));
  }

  /**
   * The download of this artifact from binaries, empty when binaries does not publish it. Starting it keeps a download
   * already in progress for the same artifact.
   */
  public Optional<PendingDownload> planDownload(String artifactKey) {
    if (BinariesArtifact.areDownloadsDisabled()) {
      return Optional.empty();
    }
    return BinariesArtifact.findByKey(artifactKey).map(artifact -> new PendingDownload(artifactKey, () -> startDownload(artifact)));
  }

  private Optional<ResolvedArtifact> findCachedArtifact(BinariesArtifact artifact) {
    var artifactKey = artifact.artifactKey();
    var cached = cachedArtifactPaths.get(artifactKey);
    if (cached != null && Files.exists(cached)) {
      return Optional.of(toActiveArtifact(artifact, cached));
    }
    var pluginPath = buildArtifactLocalPath(artifact);
    if (Files.exists(pluginPath)) {
      if (isValidCache(pluginPath, artifact)) {
        cachedArtifactPaths.put(artifactKey, pluginPath);
        return Optional.of(toActiveArtifact(artifact, pluginPath));
      }
      LOG.warn("Invalid cached artifact {}, will re-download", artifactKey);
      FileUtils.deleteQuietly(pluginPath.toFile());
    }
    return Optional.empty();
  }

  /**
   * Returns {@code true} when the cached artifact at {@code pluginPath} is considered valid and
   * does not need to be re-downloaded: its PGP signature (or, for a ZIP plugin, the bundled hash) is re-verified against the file on disk.
   */
  private boolean isValidCache(Path pluginPath, BinariesArtifact artifact) {
    return signatureVerifier.verify(pluginPath, artifact);
  }

  private static ResolvedArtifact toActiveArtifact(BinariesArtifact artifact, Path artifactPath) {
    return new ResolvedArtifact(ArtifactState.ACTIVE, artifactPath, ArtifactOrigin.ON_DEMAND, Version.create(artifact.version()));
  }

  private Path downloadAndCache(BinariesArtifact artifact) throws IOException {
    var pluginPath = buildArtifactLocalPath(artifact);
    downloadAndVerify(artifact, pluginPath);
    cacheManager.cleanupOldVersions(cacheBaseDirectory.resolve(artifact.artifactKey()), artifact.version());
    cachedArtifactPaths.put(artifact.artifactKey(), pluginPath);
    return pluginPath;
  }

  private void downloadAndFireEvent(BinariesArtifact artifact) {
    try {
      var path = downloadAndCache(artifact);
      eventPublisher.publishEvent(new PluginStatusUpdateEvent(null, createSuccessStatuses(artifact, path)));
    } catch (Exception e) {
      logAndPublishFailure(artifact, e);
      // Rethrow so the download future completes exceptionally, preventing the plugin reload loop.
      // IOException is wrapped because this method is invoked as a Runnable and cannot declare checked exceptions.
      if (e instanceof RuntimeException re) {
        throw re;
      }
      if (e instanceof IOException ioe) {
        throw new UncheckedIOException(ioe);
      }
      throw new IllegalStateException("Unexpected checked exception from downloadAndCache", e);
    }
  }

  private void logAndPublishFailure(BinariesArtifact artifact, Exception e) {
    LOG.error("Failed to download artifact with key {}", artifact.artifactKey(), e);
    eventPublisher.publishEvent(new PluginStatusUpdateEvent(null, createdFailedStatuses(artifact)));
  }

  private static List<PluginStatus> createSuccessStatuses(BinariesArtifact artifact, Path pluginPath) {
    if (!artifact.hasOwnLanguageStatus()) {
      return List.of(PluginStatus.forCompanion(artifact.artifactKey(), ArtifactState.ACTIVE, ArtifactOrigin.ON_DEMAND, pluginPath, null));
    }
    var version = Version.create(artifact.version());
    return artifact.getLanguages().stream()
      .map(language -> PluginStatus.forLanguage(language, ArtifactState.ACTIVE, ArtifactOrigin.ON_DEMAND, version, null, pluginPath, null))
      .toList();
  }

  private static List<PluginStatus> createdFailedStatuses(BinariesArtifact artifact) {
    if (!artifact.hasOwnLanguageStatus()) {
      return List.of(PluginStatus.forCompanion(artifact.artifactKey(), ArtifactState.FAILED, null, null, null));
    }
    return artifact.getLanguages().stream()
      .map(PluginStatus::failed)
      .toList();
  }

  private void downloadAndVerify(BinariesArtifact artifact, Path targetPath) throws IOException {
    Files.createDirectories(targetPath.getParent());
    var tempFile = targetPath.getParent().resolve(targetPath.getFileName() + ".tmp");
    try {
      downloadArtifact(artifact, tempFile);
      if (!signatureVerifier.verify(tempFile, artifact)) {
        throw new IOException("Integrity verification failed for " + artifact.artifactKey());
      }
      moveAtomically(tempFile, targetPath);
      LOG.info("Successfully downloaded {} plugin version {}", artifact.artifactKey(), artifact.version());
    } finally {
      Files.deleteIfExists(tempFile);
    }
  }

  private static void moveAtomically(Path source, Path target) throws IOException {
    try {
      Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    } catch (AtomicMoveNotSupportedException e) {
      Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
    }
  }

  private void downloadArtifact(BinariesArtifact artifact, Path destination) throws IOException {
    var url = artifact.downloadUrl();
    var httpClient = httpClientProvider.getHttpClientWithoutAuth();
    LOG.info("Downloading {} plugin version {} from {}", artifact.artifactKey(), artifact.version(), url);
    try (var response = httpClient.get(url)) {
      if (!response.isSuccessful()) {
        throw new IOException("Failed to download plugin: HTTP " + response.code());
      }
      try (var inputStream = response.bodyAsStream()) {
        FileUtils.copyInputStreamToFile(inputStream, destination.toFile());
      }
    }
  }

  /**
   * Root of the on-demand plugin cache. Each plugin version lives in {@code <root>/<artifactKey>/<version>}. After a
   * plugin is downloaded, {@link BinariesLocalCacheManager#cleanupOldVersions} deletes its other version directories
   * once they have not been modified for 60 days, so an IDE still on an older version keeps its files meanwhile.
   */
  public static Path cacheDirectory(Path storageRoot) {
    return storageRoot.resolve(CACHE_SUBDIR);
  }

  /**
   * Directory that holds one version of an on-demand plugin, including the static resources fetched for it. It is
   * deleted with that version, following the rules of {@link #cacheDirectory}.
   */
  public static Path versionDirectory(Path storageRoot, String artifactKey, String version) {
    return cacheDirectory(storageRoot).resolve(artifactKey).resolve(version);
  }

  private Path buildArtifactLocalPath(BinariesArtifact artifact) {
    var artifactKey = artifact.artifactKey();
    var version = artifact.version();
    return cacheBaseDirectory.resolve(artifactKey).resolve(version).resolve(String.format("sonar-%s-plugin-%s.jar", artifactKey, version));
  }

}

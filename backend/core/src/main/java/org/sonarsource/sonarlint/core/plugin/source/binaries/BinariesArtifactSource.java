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
import org.sonarsource.sonarlint.core.commons.plugins.SonarPluginDependency;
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
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.ApplicationEventPublisher;

import static org.sonarsource.sonarlint.core.serverconnection.storage.TarGzUtils.extractTarGz;

/**
 * Artifact source backed by publicly downloadable artifacts from binaries.sonarsource.com.
 * Handles both plugins (CFamily, C# OSS) and plugin dependencies (OmniSharp distributions).
 *
 * <p>{@link #listAvailableArtifacts(Set)} is a pure query: it returns all known artifacts, with a
 * non-null {@code jarPath} only for those already cached and verified on disk. {@link #load(Set)}
 * plans a background download when the artifact is not yet cached, returning
 * {@link ArtifactState#DOWNLOADING} immediately. A {@link PluginStatusUpdateEvent} is published
 * when the download completes.</p>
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
  private BinariesArtifact explodedForTests;
  private String explodedJarUrlForTests;
  private String explodedManifestUrlForTests;

  private final Map<String, Path> cachedArtifactPaths = new ConcurrentHashMap<>();

  BinariesArtifactSource(UserPaths userPaths, HttpClientProvider httpClientProvider,
    ApplicationEventPublisher eventPublisher, @Qualifier("pluginDownloadExecutor") ExecutorService downloadExecutor,
    BinariesSignatureVerifier signatureVerifier, BinariesLocalCacheManager binariesLocalCacheManager) {
    this.cacheBaseDirectory = userPaths.getStorageRoot().resolve(CACHE_SUBDIR);
    this.httpClientProvider = httpClientProvider;
    this.signatureVerifier = signatureVerifier;
    this.cacheManager = binariesLocalCacheManager;
    this.eventPublisher = eventPublisher;
    this.uniqueTaskExecutor = new UniqueTaskExecutor(downloadExecutor);
  }

  /**
   * Treats an existing catalog constant as an exploded ZIP plugin for this source.
   * The enum keeps the flat URL published for that constant.
   */
  void useExplodedLayoutForTests(BinariesArtifact artifact, String jarUrl, String manifestUrl) {
    this.explodedForTests = artifact;
    this.explodedJarUrlForTests = jarUrl;
    this.explodedManifestUrlForTests = manifestUrl;
  }

  /**
   * Returns all artifacts known to this source whose languages intersect {@code enabledLanguages}.
   * No downloads triggered.
   */
  @Override
  public List<AvailableArtifact> listAvailableArtifacts(Set<SonarLanguage> enabledLanguages) {
    return Arrays.stream(BinariesArtifact.values())
      .filter(artifact -> artifact.getLanguages().stream().anyMatch(enabledLanguages::contains))
      .map(artifact -> new AvailableArtifact(artifact.artifactKey(), Version.create(artifact.version()), false,
        SonarPlugin.findByKey(artifact.artifactKey()).<SonarArtifact>map(p -> p).or(() -> SonarPluginDependency.findByKey(artifact.artifactKey()))))
      .toList();
  }

  @Override
  public LoadResult load(Set<String> artifactKeys) {
    var resolved = new HashMap<String, ResolvedArtifact>();
    var pendingDownloads = new ArrayList<PendingDownload>();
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
   * does not need to be re-downloaded.
   *
   * <p>For <b>JAR artifacts</b> the PGP signature is re-verified against the file on disk.
   *
   * <p>For <b>archive artifacts</b> (OmniSharp tar.gz distributions), {@code pluginPath} is the
   * extracted directory. The PGP signature was already verified against the original archive at
   * download time; the archive is deleted after extraction, so the signature cannot be re-checked.
   * A non-empty directory is used as the completion marker instead.
   */
  private boolean isValidCache(Path pluginPath, BinariesArtifact artifact) {
    if (artifact.isArchive()) {
      try (var entries = Files.list(pluginPath)) {
        return entries.findFirst().isPresent();
      } catch (IOException e) {
        LOG.warn("Could not read cached archive directory for {}", artifact.artifactKey(), e);
        return false;
      }
    }
    if (isExploded(artifact) && !Files.isRegularFile(manifestPath(pluginPath))) {
      return false;
    }
    return signatureVerifier.verify(pluginPath, artifact);
  }

  private static ResolvedArtifact toActiveArtifact(BinariesArtifact artifact, Path artifactPath) {
    return new ResolvedArtifact(ArtifactState.ACTIVE, artifactPath, ArtifactOrigin.ON_DEMAND, Version.create(artifact.version()));
  }

  /**
   * Downloads the artifact into the cache. Retention cleanup runs only after the download and signature check succeed.
   */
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
    if (artifact.isArchive()) {
      return List.of(PluginStatus.forCompanion(artifact.artifactKey(), ArtifactState.ACTIVE, ArtifactOrigin.ON_DEMAND, pluginPath, null));
    }
    var version = Version.create(artifact.version());
    return artifact.getLanguages().stream()
      .map(language -> PluginStatus.forLanguage(language, ArtifactState.ACTIVE, ArtifactOrigin.ON_DEMAND, version, null, pluginPath, null))
      .toList();
  }

  private static List<PluginStatus> createdFailedStatuses(BinariesArtifact artifact) {
    if (artifact.isArchive()) {
      return List.of(PluginStatus.forCompanion(artifact.artifactKey(), ArtifactState.FAILED, null, null, null));
    }
    return artifact.getLanguages().stream()
      .map(PluginStatus::failed)
      .toList();
  }

  public Map<String, String> getOmnisharpExtraProperties() {
    var properties = new HashMap<String, String>();
    putIfCached(properties, SonarPluginDependency.OMNISHARP_MONO.getKey(), "sonar.cs.internal.omnisharpMonoLocation");
    putIfCached(properties, SonarPluginDependency.OMNISHARP_NET472.getKey(), "sonar.cs.internal.omnisharpWinLocation");
    putIfCached(properties, SonarPluginDependency.OMNISHARP_NET6.getKey(), "sonar.cs.internal.omnisharpNet6Location");
    return properties;
  }

  private void putIfCached(Map<String, String> properties, String artifactKey, String propertyKey) {
    var path = cachedArtifactPaths.get(artifactKey);
    if (path != null && Files.exists(path)) {
      properties.put(propertyKey, path.toString());
    }
  }

  private void downloadAndVerify(BinariesArtifact artifact, Path targetPath) throws IOException {
    Files.createDirectories(targetPath.getParent());
    if (isExploded(artifact)) {
      downloadExploded(artifact, targetPath);
      return;
    }
    var tempFile = targetPath.getParent().resolve(targetPath.getFileName() + ".tmp");
    try {
      downloadTo(artifact.downloadUrl(), tempFile, artifact);
      if (!signatureVerifier.verify(tempFile, artifact)) {
        throw new IOException("Signature verification failed for " + artifact.artifactKey());
      }
      if (artifact.isArchive()) {
        var tempExtractDir = targetPath.getParent().resolve(targetPath.getFileName() + ".extracting");
        try {
          Files.createDirectories(tempExtractDir);
          extractTarGz(tempFile, tempExtractDir);
          moveAtomically(tempExtractDir, targetPath);
        } finally {
          FileUtils.deleteQuietly(tempExtractDir.toFile());
        }
      } else {
        moveAtomically(tempFile, targetPath);
      }
      LOG.info("Successfully downloaded {} plugin version {}", artifact.artifactKey(), artifact.version());
    } finally {
      Files.deleteIfExists(tempFile);
    }
  }

  private void downloadExploded(BinariesArtifact artifact, Path jarPath) throws IOException {
    downloadExploded(artifact, explodedJarUrl(artifact), explodedManifestUrl(artifact), jarPath);
  }

  private boolean isExploded(BinariesArtifact artifact) {
    return artifact.isExploded() || artifact == explodedForTests;
  }

  private String explodedJarUrl(BinariesArtifact artifact) {
    if (artifact == explodedForTests) {
      return explodedJarUrlForTests;
    }
    return artifact.downloadUrl();
  }

  private String explodedManifestUrl(BinariesArtifact artifact) {
    if (artifact == explodedForTests) {
      return explodedManifestUrlForTests;
    }
    return artifact.manifestUrl();
  }

  /**
   * Downloads {@code plugin/<artifact>-<version>.jar} and {@code manifest.json}. A failed download or PGP check leaves
   * the previous version directory in place.
   */
  void downloadExploded(BinariesArtifact artifact, String jarUrl, String manifestUrl, Path jarPath) throws IOException {
    var versionDirectory = jarPath.getParent().getParent();
    if (versionDirectory == null) {
      throw new IOException("Cannot resolve version directory for " + jarPath);
    }
    var tempJar = jarPath.resolveSibling(jarPath.getFileName() + ".tmp");
    var manifestPath = versionDirectory.resolve(BinariesArtifact.MANIFEST_FILE_NAME);
    var tempManifest = versionDirectory.resolve(BinariesArtifact.MANIFEST_FILE_NAME + ".tmp");
    try {
      downloadTo(jarUrl, tempJar, artifact);
      downloadTo(manifestUrl, tempManifest, artifact);
      if (!signatureVerifier.verify(tempJar, artifact)) {
        throw new IOException("Signature verification failed for " + artifact.artifactKey());
      }
      moveAtomically(tempJar, jarPath);
      moveAtomically(tempManifest, manifestPath);
      LOG.info("Successfully downloaded {} plugin version {}", artifact.artifactKey(), artifact.version());
    } finally {
      Files.deleteIfExists(tempJar);
      Files.deleteIfExists(tempManifest);
    }
  }

  private static void moveAtomically(Path source, Path target) throws IOException {
    try {
      Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    } catch (AtomicMoveNotSupportedException e) {
      Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
    }
  }

  private void downloadTo(String url, Path destination, BinariesArtifact artifact) throws IOException {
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

  private static Path manifestPath(Path jarPath) {
    var versionDirectory = jarPath.getParent().getParent();
    return versionDirectory.resolve(BinariesArtifact.MANIFEST_FILE_NAME);
  }

  private Path buildArtifactLocalPath(BinariesArtifact artifact) {
    var artifactKey = artifact.artifactKey();
    var version = artifact.version();
    var base = cacheBaseDirectory.resolve(artifactKey).resolve(version);
    if (artifact.isArchive()) {
      return base;
    }
    if (isExploded(artifact)) {
      return base.resolve("plugin").resolve(artifact.jarFileName());
    }
    return base.resolve(String.format("sonar-%s-plugin-%s.jar", artifactKey, version));
  }

}

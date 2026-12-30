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
import java.util.Map;
import java.util.Set;
import javax.annotation.Nullable;
import org.sonarsource.sonarlint.core.plugin.commons.LoadedPlugins;
import org.sonarsource.sonarlint.core.plugin.loading.strategy.ArtifactsLoadingResult;
import org.sonarsource.sonarlint.core.plugin.source.ArtifactOrigin;
import org.sonarsource.sonarlint.core.plugin.source.ArtifactState;

public record PluginsConfiguration(ArtifactsLoadingResult artifactsResult, LoadedPlugins plugins, Map<String, String> extraProperties, DownloadBatch downloads,
  Set<Path> loadedPluginPaths) {

  public PluginsConfiguration(@Nullable ArtifactsLoadingResult artifactsResult, LoadedPlugins plugins, Map<String, String> extraProperties, DownloadBatch downloads) {
    this(orEmpty(artifactsResult), plugins, extraProperties, downloads, Set.copyOf(orEmpty(artifactsResult).getPluginPaths()));
  }

  private static ArtifactsLoadingResult orEmpty(@Nullable ArtifactsLoadingResult artifactsResult) {
    return artifactsResult == null ? new ArtifactsLoadingResult(Map.of()) : artifactsResult;
  }

  /**
   * A download that ends updates the artifact in place. The plugins were loaded before that path existed, so analysis waits
   * for a reload. A failed download has no path and does not need one.
   */
  public boolean isSettledForAnalysis() {
    for (var entry : artifactsResult.resolvedArtifactsByKey().entrySet()) {
      var artifact = entry.getValue();
      if (artifact.state() == ArtifactState.DOWNLOADING && !downloads.hasFailed(entry.getKey())) {
        return false;
      }
      if (artifact.path() != null && !loadedPluginPaths.contains(artifact.path())) {
        return false;
      }
    }
    return true;
  }

  /**
   * The on-demand download of this artifact failed, whether the failure is already cached or only known to the download batch.
   */
  public boolean isFailedOnDemandDownload(String artifactKey) {
    return artifactsResult.getResolvedArtifactByKey(artifactKey)
      .filter(artifact -> artifact.source() == ArtifactOrigin.ON_DEMAND)
      .map(artifact -> artifact.state() == ArtifactState.FAILED || (artifact.state() == ArtifactState.DOWNLOADING && downloads.hasFailed(artifactKey)))
      .orElse(false);
  }
}

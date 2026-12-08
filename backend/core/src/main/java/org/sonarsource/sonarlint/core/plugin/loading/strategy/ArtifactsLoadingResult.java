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
package org.sonarsource.sonarlint.core.plugin.loading.strategy;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.UnaryOperator;
import org.sonarsource.sonarlint.core.commons.plugins.SonarPlugin;
import org.sonarsource.sonarlint.core.commons.plugins.SonarPluginDependency;
import org.sonarsource.sonarlint.core.plugin.source.ResolvedArtifact;

/**
 * Artifacts resolved for one plugin configuration. A download that ends updates its entry while other threads read the
 * statuses, so the map is concurrent and only {@link #updateArtifact} changes it.
 */
public record ArtifactsLoadingResult(Map<String, ResolvedArtifact> resolvedArtifactsByKey) {

  public ArtifactsLoadingResult(Map<String, ResolvedArtifact> resolvedArtifactsByKey) {
    this.resolvedArtifactsByKey = new ConcurrentHashMap<>(resolvedArtifactsByKey);
  }

  /**
   * Read-only view. It reflects later updates.
   */
  @Override
  public Map<String, ResolvedArtifact> resolvedArtifactsByKey() {
    return Collections.unmodifiableMap(resolvedArtifactsByKey);
  }

  public Optional<ResolvedArtifact> getResolvedArtifactByKey(String key) {
    return Optional.ofNullable(resolvedArtifactsByKey.get(key));
  }

  /**
   * Atomically replaces the artifact cached for {@code key}. The updater receives the current artifact and returns the
   * replacement, or the same instance to keep it. A missing key is left absent.
   *
   * @return whether the cached artifact changed
   */
  public boolean updateArtifact(String key, UnaryOperator<ResolvedArtifact> updater) {
    var changed = new AtomicBoolean();
    resolvedArtifactsByKey.computeIfPresent(key, (k, current) -> {
      var next = updater.apply(current);
      changed.set(!next.equals(current));
      return next;
    });
    return changed.get();
  }

  /**
   * All artifacts must not be loaded, only real Sonar plugins.
   */
  public List<Path> getPluginPaths() {
    var pluginPaths = new ArrayList<Path>();
    for (var entry : resolvedArtifactsByKey.entrySet()) {
      var key = entry.getKey();
      var artifact = entry.getValue();
      // only load artifacts that are ready on disk and not dependencies
      if (artifact == null || artifact.path() == null || SonarPluginDependency.findByKey(key).isPresent()) {
        continue;
      }
      // only load plugins whose required dependencies are also present on disk
      if (areRequiredDependenciesPresent(key)) {
        pluginPaths.add(artifact.path());
      }
    }
    return pluginPaths;
  }

  private boolean areRequiredDependenciesPresent(String key) {
    return SonarPlugin.findByKey(key)
      .map(plugin -> plugin.getDependencies().stream()
        .allMatch(dep -> dep.anyRequiredArtifacts().stream()
          .anyMatch(artifact -> {
            var depArtifact = resolvedArtifactsByKey.get(artifact.getKey());
            return depArtifact != null && depArtifact.path() != null;
          })))
      .orElse(true);
  }
}

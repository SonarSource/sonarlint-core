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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.sonarsource.sonarlint.core.plugin.commons.LoadedPlugins;
import org.sonarsource.sonarlint.core.plugin.loading.strategy.ArtifactsLoadingResult;
import org.sonarsource.sonarlint.core.plugin.source.ArtifactOrigin;
import org.sonarsource.sonarlint.core.plugin.source.ArtifactState;
import org.sonarsource.sonarlint.core.plugin.source.ResolvedArtifact;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class PluginsConfigurationTest {

  @Test
  void stays_unsettled_while_a_download_is_in_progress_and_after_the_jar_arrives(@TempDir Path tempDir) {
    var artifacts = new ArtifactsLoadingResult(Map.of("java", ResolvedArtifact.downloading(ArtifactOrigin.SONARQUBE_SERVER)));
    var configuration = new PluginsConfiguration(artifacts, mock(LoadedPlugins.class), Map.of(), new DownloadBatch(java.util.List.of(), Runnable::run));
    assertThat(configuration.isSettledForAnalysis()).isFalse();

    var jar = tempDir.resolve("java.jar");
    artifacts.updateArtifact("java", current -> new ResolvedArtifact(ArtifactState.SYNCED, jar, current.source(), null));

    assertThat(configuration.isSettledForAnalysis()).isFalse();
  }

  @Test
  void settles_when_the_download_fails() {
    var artifacts = new ArtifactsLoadingResult(Map.of("java", ResolvedArtifact.downloading(ArtifactOrigin.SONARQUBE_SERVER)));
    var configuration = new PluginsConfiguration(artifacts, mock(LoadedPlugins.class), Map.of(), new DownloadBatch(java.util.List.of(), Runnable::run));

    artifacts.updateArtifact("java", current -> new ResolvedArtifact(ArtifactState.FAILED, null, current.source(), null));

    assertThat(configuration.isSettledForAnalysis()).isTrue();
  }

  @Test
  void settles_when_the_loaded_plugins_already_contain_the_jar(@TempDir Path tempDir) {
    var jar = tempDir.resolve("java.jar");
    var artifacts = new ArtifactsLoadingResult(Map.of("java", new ResolvedArtifact(ArtifactState.SYNCED, jar, ArtifactOrigin.SONARQUBE_SERVER, null)));
    var configuration = new PluginsConfiguration(artifacts, mock(LoadedPlugins.class), Map.of(), new DownloadBatch(java.util.List.of(), Runnable::run));

    assertThat(configuration.isSettledForAnalysis()).isTrue();
  }
}

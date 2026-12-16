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
package org.sonarsource.sonarlint.core.plugin.resources;

import java.nio.file.Path;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.sonar.api.scanner.ResourceFetcher;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ConnectedWithFallbackResourceFetcherTests {

  private final ResourceFetcher server = mock(ResourceFetcher.class);
  private final ResourceFetcher binaries = mock(ResourceFetcher.class);
  private final ConnectedWithFallbackResourceFetcher underTest = new ConnectedWithFallbackResourceFetcher(Set.of("javascript"), server, binaries);

  @Test
  void fetches_the_resources_of_a_plugin_stored_for_the_connection_from_the_server() {
    when(server.fetch("javascript", "node")).thenReturn(Path.of("server-node"));
    when(server.fetchAndExtract("javascript", "node.zip")).thenReturn(Path.of("server-dir"));

    assertThat(underTest.fetch("javascript", "node")).isEqualTo(Path.of("server-node"));
    assertThat(underTest.fetchAndExtract("javascript", "node.zip")).isEqualTo(Path.of("server-dir"));
  }

  @Test
  void fetches_the_resources_of_any_other_plugin_like_in_standalone_mode() {
    when(binaries.fetch("omnisharp", "omnisharp-net6.0.zip")).thenReturn(Path.of("binaries-zip"));
    when(binaries.fetchAndExtract("omnisharp", "omnisharp-net6.0.zip")).thenReturn(Path.of("binaries-dir"));

    assertThat(underTest.fetch("omnisharp", "omnisharp-net6.0.zip")).isEqualTo(Path.of("binaries-zip"));
    assertThat(underTest.fetchAndExtract("omnisharp", "omnisharp-net6.0.zip")).isEqualTo(Path.of("binaries-dir"));
  }
}

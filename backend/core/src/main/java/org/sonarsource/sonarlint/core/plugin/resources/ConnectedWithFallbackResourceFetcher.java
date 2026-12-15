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
import org.sonar.api.scanner.ResourceFetcher;

/**
 * Fetches the resources of a plugin stored for the connection from the server, and those of any other plugin, such as one
 * downloaded on demand from binaries when the server does not provide it (e.g. OmniSharp), like in standalone mode.
 */
public class ConnectedWithFallbackResourceFetcher implements ResourceFetcher {

  private final Set<String> serverPluginKeys;
  private final ResourceFetcher server;
  private final ResourceFetcher binaries;

  public ConnectedWithFallbackResourceFetcher(Set<String> serverPluginKeys, ResourceFetcher server, ResourceFetcher binaries) {
    this.serverPluginKeys = Set.copyOf(serverPluginKeys);
    this.server = server;
    this.binaries = binaries;
  }

  @Override
  public Path fetch(String pluginKey, String resourcePath) {
    return fetcherFor(pluginKey).fetch(pluginKey, resourcePath);
  }

  @Override
  public Path fetchAndExtract(String pluginKey, String resourcePath) {
    return fetcherFor(pluginKey).fetchAndExtract(pluginKey, resourcePath);
  }

  private ResourceFetcher fetcherFor(String pluginKey) {
    return serverPluginKeys.contains(pluginKey) ? server : binaries;
  }
}

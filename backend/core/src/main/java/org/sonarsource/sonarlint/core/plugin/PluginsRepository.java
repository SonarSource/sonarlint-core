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

import com.google.common.annotations.VisibleForTesting;
import java.io.IOException;
import java.util.LinkedList;
import java.util.Map;
import java.util.Queue;
import java.util.function.Supplier;
import javax.annotation.CheckForNull;
import org.sonarsource.sonarlint.core.commons.GenerationGuardedCache;
import org.sonarsource.sonarlint.core.commons.GenerationGuardedCache.Lookup;
import org.sonarsource.sonarlint.core.commons.log.SonarLintLogger;

import static org.sonarsource.sonarlint.core.commons.IOExceptionUtils.throwFirstWithOtherSuppressed;
import static org.sonarsource.sonarlint.core.commons.IOExceptionUtils.tryAndCollectIOException;

/**
 * Loads are serialized per connection (and for the embedded plugins), so the same plugins are never loaded twice at
 * once, which would leave the classloader of the load that is not cached open. An unload does not wait for a load in
 * progress, as a load can fetch the plugin list from the server: a load that overlapped an unload closes what it loaded
 * from the state before the unload and loads again, so a reload never ends up with the plugins it meant to replace.
 */
public class PluginsRepository {
  private static final SonarLintLogger LOG = SonarLintLogger.get();

  private enum Embedded {
    PLUGINS
  }

  private final GenerationGuardedCache<Embedded, PluginsConfiguration> embeddedPlugins = new GenerationGuardedCache<>();
  private final GenerationGuardedCache<String, PluginsConfiguration> pluginsByConnectionId =
    new GenerationGuardedCache<>();

  @CheckForNull
  public PluginsConfiguration getEmbeddedPlugins() {
    return embeddedPlugins.get(Embedded.PLUGINS);
  }

  @CheckForNull
  public PluginsConfiguration getPlugins(String connectionId) {
    return pluginsByConnectionId.get(connectionId);
  }

  Lookup<PluginsConfiguration> getOrLoadEmbeddedPlugins(Supplier<PluginsConfiguration> loader) {
    return embeddedPlugins.getOrLoad(Embedded.PLUGINS, loader, PluginsRepository::closeDiscarded);
  }

  Lookup<PluginsConfiguration> getOrLoadPlugins(String connectionId, Supplier<PluginsConfiguration> loader) {
    return pluginsByConnectionId.getOrLoad(connectionId, loader, PluginsRepository::closeDiscarded);
  }

  private static void closeDiscarded(PluginsConfiguration config) {
    LOG.debug("Plugins were unloaded while loading them, loading them again");
    try {
      config.plugins().close();
    } catch (IOException e) {
      LOG.debug("Unable to close plugins loaded before an unload", e);
    }
  }

  /**
   * Snapshot of the connections whose plugins are loaded, keyed by connection id.
   */
  public Map<String, PluginsConfiguration> getLoadedConnectionPlugins() {
    return pluginsByConnectionId.snapshot();
  }

  void unloadAllPlugins() throws IOException {
    Queue<IOException> exceptions = new LinkedList<>();
    embeddedPlugins.evict(Embedded.PLUGINS, config -> tryAndCollectIOException(config.plugins()::close, exceptions));
    for (var connectionId : pluginsByConnectionId.snapshot().keySet()) {
      pluginsByConnectionId.evict(connectionId,
        config -> tryAndCollectIOException(config.plugins()::close, exceptions));
    }
    throwFirstWithOtherSuppressed(exceptions);
  }

  public void unload(String connectionId) {
    pluginsByConnectionId.evict(connectionId, config -> close(config, "Unable to unload plugins"));
  }

  public void unloadEmbedded() {
    embeddedPlugins.evict(Embedded.PLUGINS, config -> close(config, "Unable to unload embedded plugins"));
  }

  private static void close(PluginsConfiguration config, String failureMessage) {
    try {
      config.plugins().close();
    } catch (IOException e) {
      throw new IllegalStateException(failureMessage, e);
    }
  }

  /**
   * Forgets the load state of a removed connection.
   */
  void forget(String connectionId) {
    pluginsByConnectionId.forget(connectionId);
  }

  @VisibleForTesting
  int loadStateCount() {
    return pluginsByConnectionId.loadStateCount();
  }

}

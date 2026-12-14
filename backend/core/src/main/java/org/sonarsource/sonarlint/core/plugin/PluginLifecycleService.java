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

import javax.annotation.Nullable;
import org.sonarsource.sonarlint.core.active.rules.ActiveRulesService;
import org.sonarsource.sonarlint.core.commons.log.SonarLintLogger;
import org.sonarsource.sonarlint.core.repository.rules.RulesRepository;
import org.springframework.context.ApplicationEventPublisher;

/**
 * Coordinates plugin lifecycle operations and cache eviction.
 * This service sits at a higher architectural level than PluginsService, RulesRepository,
 * and ActiveRulesService, orchestrating operations across these services without creating
 * circular dependencies.
 */
public class PluginLifecycleService {
  private static final SonarLintLogger LOG = SonarLintLogger.get();

  private final PluginsService pluginsService;
  private final RulesRepository rulesRepository;
  private final ActiveRulesService activeRulesService;
  private final ApplicationEventPublisher eventPublisher;

  public PluginLifecycleService(PluginsService pluginsService, RulesRepository rulesRepository, ActiveRulesService activeRulesService,
    ApplicationEventPublisher eventPublisher) {
    this.pluginsService = pluginsService;
    this.rulesRepository = rulesRepository;
    this.activeRulesService = activeRulesService;
    this.eventPublisher = eventPublisher;
  }

  /**
   * To be called once the plugins of a connection ({@code null} for the embedded plugins) have been unloaded or reloaded, which is
   * only after the reset has run when an analysis scheduler uses them. See {@link PluginsReloadedEvent}.
   * <p>
   * A failing listener is logged rather than thrown: the reset calls this from the analysis thread, which would only log it at debug
   * level or let it hide a failure of the reset itself.
   */
  public void publishPluginsReloaded(@Nullable String connectionId) {
    try {
      eventPublisher.publishEvent(new PluginsReloadedEvent(connectionId));
    } catch (RuntimeException e) {
      LOG.error("A listener failed after the plugins were reloaded", e);
    }
  }

  public PluginsConfiguration reloadPluginsAndEvictCaches(String connectionId) {
    LOG.debug("Reloading plugins and evicting all related caches for connection '{}'", connectionId);

    unloadPluginsAndEvictCaches(connectionId);
    return pluginsService.getPlugins(connectionId);
  }

  public void unloadPluginsAndEvictCaches(String connectionId) {
    LOG.debug("Unloading plugins and evicting all related caches for connection '{}'", connectionId);

    pluginsService.unloadPlugins(connectionId);
    rulesRepository.evictFor(connectionId);
    activeRulesService.evictFor(connectionId);
  }

  public PluginsConfiguration reloadEmbeddedPluginsAndEvictCaches() {
    LOG.debug("Reloading embedded plugins and evicting all related caches");

    unloadEmbeddedPluginsAndEvictCaches();
    return pluginsService.getEmbeddedPlugins();
  }

  public void unloadEmbeddedPluginsAndEvictCaches() {
    LOG.debug("Unloading embedded plugins and evicting all related caches");

    pluginsService.unloadEmbeddedPlugins();
    rulesRepository.evictEmbedded();
    activeRulesService.evictStandalone();
  }

}

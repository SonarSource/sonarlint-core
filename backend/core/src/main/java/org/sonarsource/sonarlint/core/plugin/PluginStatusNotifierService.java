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

import java.util.List;
import javax.annotation.Nullable;
import org.sonarsource.sonarlint.core.commons.BoundScope;
import org.sonarsource.sonarlint.core.repository.config.ConfigurationRepository;
import org.sonarsource.sonarlint.core.rpc.protocol.SonarLintRpcClient;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.plugin.PluginStatusDto;
import org.sonarsource.sonarlint.core.rpc.protocol.client.plugin.DidChangePluginStatusesParams;
import org.springframework.context.event.EventListener;

/**
 * Forwards plugin statuses to the client. {@link PluginsService} computes them from its cache, both when plugins are
 * loaded and when a download ends, so this service only routes each snapshot to the scopes it describes.
 */
public class PluginStatusNotifierService {

  private final SonarLintRpcClient client;
  private final ConfigurationRepository configurationRepository;

  public PluginStatusNotifierService(SonarLintRpcClient client, ConfigurationRepository configurationRepository) {
    this.client = client;
    this.configurationRepository = configurationRepository;
  }

  /**
   * Statuses of a connection go to the scopes bound to it. Standalone statuses go to unbound scopes, and to the
   * global settings with a null scope id, including when no project is open.
   */
  @EventListener
  public void onPluginStatusesChanged(PluginStatusesChangedEvent event) {
    var statusDtos = PluginStatusMapper.toDto(event.pluginStatuses());
    var connectionId = event.connectionId();
    if (connectionId != null) {
      configurationRepository.getBoundScopesToConnection(connectionId).stream()
        .map(BoundScope::getConfigScopeId)
        .forEach(scopeId -> notify(scopeId, statusDtos));
    } else {
      configurationRepository.getConfigScopeIds().stream()
        .filter(scopeId -> configurationRepository.getEffectiveBinding(scopeId).isEmpty())
        .forEach(scopeId -> notify(scopeId, statusDtos));
      notify(null, statusDtos);
    }
  }

  private void notify(@Nullable String configScopeId, List<PluginStatusDto> statusDtos) {
    client.didChangePluginStatuses(new DidChangePluginStatusesParams(configScopeId, statusDtos));
  }

}

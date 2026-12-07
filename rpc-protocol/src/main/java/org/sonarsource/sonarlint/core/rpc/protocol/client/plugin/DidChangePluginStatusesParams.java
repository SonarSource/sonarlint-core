/*
 * SonarLint Core - RPC Protocol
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
package org.sonarsource.sonarlint.core.rpc.protocol.client.plugin;

import java.util.List;
import javax.annotation.Nullable;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.plugin.PluginStatusDto;

public class DidChangePluginStatusesParams {

  @Nullable
  private final String configScopeId;
  private final List<PluginStatusDto> pluginStatuses;

  /**
   * @param configScopeId the bound scope, or null for the standalone snapshot shown in global settings
   */
  public DidChangePluginStatusesParams(@Nullable String configScopeId, List<PluginStatusDto> pluginStatuses) {
    this.configScopeId = configScopeId;
    this.pluginStatuses = pluginStatuses;
  }

  @Nullable
  public String getConfigScopeId() {
    return configScopeId;
  }

  public List<PluginStatusDto> getPluginStatuses() {
    return pluginStatuses;
  }

}

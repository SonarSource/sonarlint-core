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
package org.sonarsource.sonarlint.core.rpc.protocol.backend.plugin;

import javax.annotation.Nullable;
import org.sonarsource.sonarlint.core.rpc.protocol.common.Language;

public class RetryDownloadParams {

  @Nullable
  private final String configurationScopeId;
  private final Language language;

  /**
   * @param configurationScopeId the ID of the configuration scope used to resolve a bound connection, or
   *                             {@code null} to retry a standalone download
   * @param language             the language whose analyzer download failed. Languages that share one artifact retry that artifact once.
   */
  public RetryDownloadParams(@Nullable String configurationScopeId, Language language) {
    this.configurationScopeId = configurationScopeId;
    this.language = language;
  }

  @Nullable
  public String getConfigurationScopeId() {
    return configurationScopeId;
  }

  public Language getLanguage() {
    return language;
  }
}

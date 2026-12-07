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
package org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize;

import com.google.gson.Gson;
import org.junit.jupiter.api.Test;
import org.sonarsource.sonarlint.core.rpc.protocol.common.Language;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class InitializeParamsTests {

  @Test
  void should_replace_null_collections_by_empty() {
    var params = new InitializeParams(null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, false, null, false, null);
    assertNotNull(params.getEmbeddedPluginPaths());
    assertNotNull(params.getConnectedModeEmbeddedPluginPathsByKey());
    assertNotNull(params.getSupportedLanguagesInStandaloneMode());
    assertNotNull(params.getExtraSupportedLanguagesInConnectedMode());
    assertNotNull(params.getSonarQubeConnections());
    assertNotNull(params.getSonarCloudConnections());
    assertNotNull(params.getStandaloneRuleConfigByKey());
    assertNotNull(params.getDisabledPluginKeysForAnalysis());
  }

  @Test
  void should_accept_previous_and_current_language_catalog_json_keys() {
    var gson = new Gson();
    var previous = gson.fromJson(
      "{\"enabledLanguagesInStandaloneMode\":[\"JAVA\"],\"extraEnabledLanguagesInConnectedMode\":[\"C\"]}",
      InitializeParams.class);
    var current = gson.fromJson(
      "{\"supportedLanguagesInStandaloneMode\":[\"PYTHON\"],\"extraSupportedLanguagesInConnectedMode\":[\"GO\"]}",
      InitializeParams.class);

    assertThat(previous.getSupportedLanguagesInStandaloneMode()).containsExactly(Language.JAVA);
    assertThat(previous.getExtraSupportedLanguagesInConnectedMode()).containsExactly(Language.C);
    assertThat(current.getSupportedLanguagesInStandaloneMode()).containsExactly(Language.PYTHON);
    assertThat(current.getExtraSupportedLanguagesInConnectedMode()).containsExactly(Language.GO);
  }

}

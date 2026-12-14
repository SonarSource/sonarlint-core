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
package org.sonarsource.sonarlint.core.rpc.protocol.backend.analysis;

import com.google.gson.Gson;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class AnalyzeFullProjectParamsTests {

  @Test
  void single_arg_constructor_defaults_hotspots_only_to_false() {
    var params = new AnalyzeFullProjectParams("scope");

    assertThat(params.getConfigScopeId()).isEqualTo("scope");
    assertThat(params.isHotspotsOnly()).isFalse();
  }

  @Test
  void two_arg_constructor_preserves_hotspots_only_flag() {
    var hotspotsOnlyParams = new AnalyzeFullProjectParams("scope", true);
    var fullParams = new AnalyzeFullProjectParams("scope", false);

    assertThat(hotspotsOnlyParams.getConfigScopeId()).isEqualTo("scope");
    assertThat(hotspotsOnlyParams.isHotspotsOnly()).isTrue();
    assertThat(fullParams.getConfigScopeId()).isEqualTo("scope");
    assertThat(fullParams.isHotspotsOnly()).isFalse();
  }

  @Test
  void gson_deserializes_with_or_without_hotspots_only_field() {
    var gson = new Gson();
    var withoutFlag = gson.fromJson("{\"configScopeId\":\"scope\"}", AnalyzeFullProjectParams.class);
    var withFlagFalse = gson.fromJson("{\"configScopeId\":\"scope\",\"hotspotsOnly\":false}", AnalyzeFullProjectParams.class);
    var withFlagTrue = gson.fromJson("{\"configScopeId\":\"scope\",\"hotspotsOnly\":true}", AnalyzeFullProjectParams.class);

    assertThat(withoutFlag.getConfigScopeId()).isEqualTo("scope");
    assertThat(withoutFlag.isHotspotsOnly()).isFalse();
    assertThat(withFlagFalse.getConfigScopeId()).isEqualTo("scope");
    assertThat(withFlagFalse.isHotspotsOnly()).isFalse();
    assertThat(withFlagTrue.getConfigScopeId()).isEqualTo("scope");
    assertThat(withFlagTrue.isHotspotsOnly()).isTrue();
  }

  @Test
  void gson_serializes_single_arg_constructor_with_hotspots_only_false() {
    var gson = new Gson();
    var json = gson.toJson(new AnalyzeFullProjectParams("scope"));

    assertThat(json).isEqualTo("{\"configScopeId\":\"scope\",\"hotspotsOnly\":false}");
  }
}

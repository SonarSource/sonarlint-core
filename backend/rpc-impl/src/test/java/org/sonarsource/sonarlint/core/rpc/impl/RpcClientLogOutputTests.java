/*
 * SonarLint Core - RPC Implementation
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
package org.sonarsource.sonarlint.core.rpc.impl;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.sonarsource.sonarlint.core.commons.log.LogOutput;
import org.sonarsource.sonarlint.core.rpc.protocol.SonarLintRpcClient;
import org.sonarsource.sonarlint.core.rpc.protocol.client.log.LogParams;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

class RpcClientLogOutputTests {
  @Test
  void snapshot_should_keep_the_submitting_scope_after_the_rpc_context_changes() {
    var client = mock(SonarLintRpcClient.class);
    var output = new RpcClientLogOutput(client);
    output.setConfigScopeId("first");
    var first = output.snapshot();
    output.setConfigScopeId("second");
    var second = output.snapshot();
    output.setConfigScopeId(null);

    first.log("first message", LogOutput.Level.INFO, null);
    second.log("second message", LogOutput.Level.INFO, null);
    output.log("unscoped", LogOutput.Level.INFO, null);

    var messages = ArgumentCaptor.forClass(LogParams.class);
    verify(client, times(3)).log(messages.capture());
    assertThat(messages.getAllValues()).extracting(LogParams::getConfigScopeId).containsExactly("first", "second", null);
  }
}

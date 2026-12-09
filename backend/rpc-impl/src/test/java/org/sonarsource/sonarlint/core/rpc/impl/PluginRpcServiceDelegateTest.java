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

import java.util.Optional;
import java.util.concurrent.ExecutorService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.sonarsource.sonarlint.core.commons.Binding;
import org.sonarsource.sonarlint.core.commons.api.SonarLanguage;
import org.sonarsource.sonarlint.core.plugin.PluginsService;
import org.sonarsource.sonarlint.core.repository.config.ConfigurationRepository;
import org.sonarsource.sonarlint.core.rpc.protocol.SonarLintRpcClient;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.plugin.RetryDownloadParams;
import org.sonarsource.sonarlint.core.rpc.protocol.common.Language;
import org.springframework.context.ConfigurableApplicationContext;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PluginRpcServiceDelegateTest {

  private PluginsService plugins;
  private ConfigurationRepository configuration;
  private PluginRpcServiceDelegate underTest;

  @BeforeEach
  void setUp() {
    plugins = mock(PluginsService.class);
    configuration = mock(ConfigurationRepository.class);
    var context = mock(ConfigurableApplicationContext.class);
    when(context.getBean(PluginsService.class)).thenReturn(plugins);
    when(context.getBean(ConfigurationRepository.class)).thenReturn(configuration);

    var executor = mock(ExecutorService.class);
    doAnswer(invocation -> {
      invocation.getArgument(0, Runnable.class).run();
      return null;
    }).when(executor).execute(any());

    var server = mock(SonarLintRpcServerImpl.class);
    when(server.getInitializedApplicationContext()).thenReturn(context);
    when(server.getRequestAndNotificationsSequentialExecutor()).thenReturn(executor);
    when(server.getLogOutput()).thenReturn(new RpcClientLogOutput(mock(SonarLintRpcClient.class)));
    underTest = new PluginRpcServiceDelegate(server);
  }

  @Test
  void retries_a_standalone_download_when_the_scope_is_absent() {
    underTest.retryDownload(new RetryDownloadParams(null, Language.JAVA));

    verify(plugins).retryDownload(isNull(), eq(SonarLanguage.JAVA));
  }

  @Test
  void retries_the_bound_connection() {
    when(configuration.getEffectiveBinding("scope")).thenReturn(Optional.of(new Binding("conn", "project")));

    underTest.retryDownload(new RetryDownloadParams("scope", Language.CPP));

    verify(plugins).retryDownload("conn", SonarLanguage.CPP);
  }

  @Test
  void retries_standalone_when_the_scope_is_not_bound() {
    when(configuration.getEffectiveBinding("scope")).thenReturn(Optional.empty());

    underTest.retryDownload(new RetryDownloadParams("scope", Language.JS));

    verify(plugins).retryDownload(isNull(), eq(SonarLanguage.JS));
  }

  @Test
  void ignores_a_retry_without_a_language() {
    underTest.retryDownload(new RetryDownloadParams(null, null));

    verify(plugins, never()).retryDownload(any(), any());
  }
}

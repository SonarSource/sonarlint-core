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
package org.sonarsource.sonarlint.core.sync;

import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;
import org.sonarsource.sonarlint.core.SonarQubeClientManager;
import org.sonarsource.sonarlint.core.commons.Version;
import org.sonarsource.sonarlint.core.commons.log.SonarLintLogTester;
import org.sonarsource.sonarlint.core.commons.progress.SonarLintCancelMonitor;
import org.sonarsource.sonarlint.core.commons.storage.SonarLintDatabase;
import org.sonarsource.sonarlint.core.serverapi.ServerApi;
import org.sonarsource.sonarlint.core.serverapi.features.FeaturesApi;
import org.sonarsource.sonarlint.core.serverapi.settings.SettingsApi;
import org.sonarsource.sonarlint.core.serverapi.system.ServerStatusInfo;
import org.sonarsource.sonarlint.core.serverapi.system.SystemApi;
import org.sonarsource.sonarlint.core.serverconnection.ConnectionStorage;
import org.sonarsource.sonarlint.core.serverconnection.StoredServerInfo;
import org.sonarsource.sonarlint.core.storage.StorageService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ServerInfoSynchronizationTest {
  private static final String CONNECTION_ID = "connectionId";

  @RegisterExtension
  static final SonarLintLogTester logTester = new SonarLintLogTester();

  @TempDir
  private Path storageRoot;

  private final StorageService storageService = mock(StorageService.class);
  private final SonarQubeClientManager clientManager = mock(SonarQubeClientManager.class);
  private ConnectionStorage storage;
  private ServerInfoSynchronization underTest;

  @BeforeEach
  void prepare() {
    storage = new ConnectionStorage(storageRoot, CONNECTION_ID, mock(SonarLintDatabase.class));
    when(storageService.connection(CONNECTION_ID)).thenReturn(storage);
    underTest = new ServerInfoSynchronization(storageService, clientManager);
  }

  @Test
  void ensureStored_does_not_contact_the_server_when_the_version_is_already_stored() {
    storage.serverInfo().store(new ServerStatusInfo("id", "UP", "2026.6"), Set.of(), Map.of());

    underTest.ensureStored(CONNECTION_ID);

    verify(clientManager, never()).withRegisteredClient(any(), any());
  }

  @Test
  void ensureStored_fetches_the_version_when_storage_is_empty() {
    var serverApi = serverApiWithVersion("2026.6");
    doAnswer(invocation -> {
      invocation.getArgument(1, Consumer.class).accept(serverApi);
      return null;
    }).when(clientManager).withRegisteredClient(eq(CONNECTION_ID), any());

    underTest.ensureStored(CONNECTION_ID);

    assertThat(storage.serverInfo().read()).get()
      .extracting(StoredServerInfo::version)
      .isEqualTo(Version.create("2026.6"));
  }

  @Test
  void ensureStored_keeps_going_when_the_server_cannot_be_read() {
    doThrow(new IllegalStateException("down")).when(clientManager).withRegisteredClient(eq(CONNECTION_ID), any());

    assertThatCode(() -> underTest.ensureStored(CONNECTION_ID)).doesNotThrowAnyException();
  }

  @Test
  void refresh_waits_while_plugins_are_resolving_the_version() throws Exception {
    var fetchStarted = new CountDownLatch(1);
    var releaseFetch = new CountDownLatch(1);
    doAnswer(invocation -> {
      fetchStarted.countDown();
      assertThat(releaseFetch.await(5, TimeUnit.SECONDS)).isTrue();
      return null;
    }).when(clientManager).withRegisteredClient(eq(CONNECTION_ID), any());
    var serverCalls = new AtomicInteger();
    var serverApi = mock(ServerApi.class);
    when(serverApi.system()).thenAnswer(invocation -> {
      serverCalls.incrementAndGet();
      throw new IllegalStateException("stop");
    });

    var resolution = new Thread(() -> underTest.ensureStored(CONNECTION_ID));
    var refresh = new Thread(() -> {
      try {
        underTest.refresh(CONNECTION_ID, serverApi, new SonarLintCancelMonitor());
      } catch (RuntimeException ignored) {
        // The fake server stops the refresh once it is past the lock.
      }
    });
    resolution.start();
    assertThat(fetchStarted.await(5, TimeUnit.SECONDS)).isTrue();
    refresh.start();
    var blockedUntil = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    while (refresh.getState() != Thread.State.BLOCKED && System.nanoTime() < blockedUntil) {
      Thread.onSpinWait();
    }

    assertThat(refresh.getState()).isEqualTo(Thread.State.BLOCKED);
    assertThat(serverCalls).hasValue(0);
    releaseFetch.countDown();
    resolution.join(5_000);
    refresh.join(5_000);
    assertThat(resolution.isAlive()).isFalse();
    assertThat(refresh.isAlive()).isFalse();
    assertThat(serverCalls).hasValue(1);
  }

  private static ServerApi serverApiWithVersion(String version) {
    var serverApi = mock(ServerApi.class);
    var system = mock(SystemApi.class);
    when(serverApi.system()).thenReturn(system);
    when(system.getStatus(any())).thenReturn(new ServerStatusInfo("id", "UP", version));
    when(serverApi.isSonarCloud()).thenReturn(false);
    var settings = mock(SettingsApi.class);
    when(serverApi.settings()).thenReturn(settings);
    when(settings.getGlobalSettings(any())).thenReturn(Map.of());
    var features = mock(FeaturesApi.class);
    when(serverApi.features()).thenReturn(features);
    when(features.list(any())).thenReturn(Set.of());
    return serverApi;
  }
}

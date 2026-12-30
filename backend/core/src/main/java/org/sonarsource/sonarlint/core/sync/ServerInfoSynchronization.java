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

import java.util.concurrent.ConcurrentHashMap;
import org.sonarsource.sonarlint.core.SonarQubeClientManager;
import org.sonarsource.sonarlint.core.commons.log.SonarLintLogger;
import org.sonarsource.sonarlint.core.commons.progress.SonarLintCancelMonitor;
import org.sonarsource.sonarlint.core.serverapi.ServerApi;
import org.sonarsource.sonarlint.core.serverconnection.ServerInfoSynchronizer;
import org.sonarsource.sonarlint.core.serverconnection.StoredServerInfo;
import org.sonarsource.sonarlint.core.storage.StorageService;

/**
 * Stores the server version for a connection.
 * <p>
 * Connection synchronization refreshes it. Plugin resolution reads it, and fetches it when it is still missing.
 * Both take the same per-connection lock, so a resolution cannot cache an embedded analyzer for a same-key
 * enterprise plugin because the version was not stored yet.
 */
public class ServerInfoSynchronization {
  private static final SonarLintLogger LOG = SonarLintLogger.get();

  private final StorageService storageService;
  private final SonarQubeClientManager clientManager;
  private final ConcurrentHashMap<String, Object> locks = new ConcurrentHashMap<>();

  public ServerInfoSynchronization(StorageService storageService, SonarQubeClientManager clientManager) {
    this.storageService = storageService;
    this.clientManager = clientManager;
  }

  public void refresh(String connectionId, ServerApi serverApi, SonarLintCancelMonitor cancelMonitor) {
    synchronized (lock(connectionId)) {
      synchronizer(connectionId).synchronize(serverApi, cancelMonitor);
    }
  }

  public StoredServerInfo readOrSynchronize(String connectionId, ServerApi serverApi, SonarLintCancelMonitor cancelMonitor) {
    synchronized (lock(connectionId)) {
      return synchronizer(connectionId).readOrSynchronizeServerInfo(serverApi, cancelMonitor);
    }
  }

  /**
   * Makes the stored server version available before connected plugins are resolved.
   * A failure leaves the storage unchanged: resolution then keeps the embedded analyzers.
   */
  public void ensureStored(String connectionId) {
    synchronized (lock(connectionId)) {
      if (storageService.connection(connectionId).serverInfo().read().isPresent()) {
        return;
      }
      try {
        clientManager.withRegisteredClient(connectionId,
          api -> synchronizer(connectionId).readOrSynchronizeServerInfo(api, new SonarLintCancelMonitor()));
      } catch (RuntimeException e) {
        LOG.debug("Could not store the server version before resolving plugins for connection '{}'", connectionId, e);
      }
    }
  }

  private ServerInfoSynchronizer synchronizer(String connectionId) {
    return new ServerInfoSynchronizer(storageService.connection(connectionId));
  }

  private Object lock(String connectionId) {
    return locks.computeIfAbsent(connectionId, k -> new Object());
  }
}

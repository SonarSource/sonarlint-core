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
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.annotation.Nullable;
import org.sonarsource.sonarlint.core.commons.log.LogOutput;
import org.sonarsource.sonarlint.core.commons.log.SonarLintLogger;
import org.sonarsource.sonarlint.core.plugin.source.PendingDownload;

public class DownloadBatch {
  private static final SonarLintLogger LOG = SonarLintLogger.get();

  private final List<PendingDownload> pending;
  private final Executor callbackExecutor;
  private final CompletableFuture<Void> completion;
  private final Set<String> failedArtifactKeys = ConcurrentHashMap.newKeySet();
  private final AtomicBoolean anyDownloadSucceeded = new AtomicBoolean(false);
  private boolean startedAnyDownload;
  private RuntimeException supplierFailure;

  DownloadBatch(List<PendingDownload> pending, Executor callbackExecutor) {
    this.pending = List.copyOf(pending);
    this.callbackExecutor = callbackExecutor;
    this.completion = pending.isEmpty() ? CompletableFuture.completedFuture(null) : new CompletableFuture<>();
  }

  public CompletableFuture<Void> completion() {
    return completion;
  }

  /**
   * Supplier error when every pending download failed before it was scheduled.
   * A download that was scheduled and later failed does not count.
   */
  RuntimeException failureToStart() {
    if (startedAnyDownload) {
      return null;
    }
    return supplierFailure;
  }

  public boolean hasFailed(String artifactKey) {
    return failedArtifactKeys.contains(artifactKey);
  }

  public boolean hasFailedArtifact() {
    return !failedArtifactKeys.isEmpty();
  }

  public boolean hasPendingDownloads() {
    return !pending.isEmpty();
  }

  public boolean hasAnySucceededDownload() {
    return anyDownloadSucceeded.get();
  }

  void start(Runnable onSomeDownloadSucceeded) {
    if (pending.isEmpty()) {
      return;
    }
    var logOutput = LOG.getTargetForCopy();
    var futures = pending.stream().map(this::startDownload).toList();
    var normalized = futures.stream().map(f -> f.exceptionally(e -> null)).toArray(CompletableFuture[]::new);
    var allEnded = CompletableFuture.allOf(normalized);
    allEnded.thenRun(this::completeNormally);
    allEnded.thenRunAsync(() -> runCallback(logOutput, futures, onSomeDownloadSucceeded), callbackExecutor)
      .exceptionallyAsync(error -> logCallbackFailure(logOutput, error), callbackExecutor);
  }

  private void completeNormally() {
    completion.complete(null);
  }

  private static void runCallback(LogOutput logOutput, List<CompletableFuture<Void>> futures, Runnable onSomeDownloadSucceeded) {
    LOG.setTarget(logOutput);
    try {
      if (futures.stream().anyMatch(f -> !f.isCompletedExceptionally())) {
        onSomeDownloadSucceeded.run();
      }
    } finally {
      LOG.setTarget(null);
    }
  }

  private static Void logCallbackFailure(LogOutput logOutput, Throwable error) {
    LOG.setTarget(logOutput);
    try {
      LOG.error("Could not publish plugin download completion", error);
      return null;
    } finally {
      LOG.setTarget(null);
    }
  }

  private CompletableFuture<Void> startDownload(PendingDownload download) {
    try {
      var future = download.starter().get();
      startedAnyDownload = true;
      return future.whenComplete((ignored, error) -> recordDownloadResult(download.artifactKey(), error));
    } catch (Exception e) {
      LOG.error("Could not start download for '{}'", download.artifactKey(), e);
      rememberStartFailure(e);
      return CompletableFuture.failedFuture(e);
    }
  }

  private void rememberStartFailure(Exception error) {
    if (startedAnyDownload) {
      return;
    }
    var runtime = error instanceof RuntimeException runtimeError ? runtimeError : new IllegalStateException(error);
    if (supplierFailure == null) {
      supplierFailure = runtime;
    } else {
      supplierFailure.addSuppressed(runtime);
    }
  }

  private void recordDownloadResult(String artifactKey, @Nullable Throwable error) {
    if (error != null) {
      failedArtifactKeys.add(artifactKey);
    } else {
      anyDownloadSucceeded.set(true);
    }
  }
}

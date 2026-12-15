/*
 * SonarLint Core - Telemetry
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
package org.sonarsource.sonarlint.core.telemetry.gessie;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.sonarsource.sonarlint.core.commons.log.LogOutput;
import org.sonarsource.sonarlint.core.commons.log.SonarLintLogTester;
import org.sonarsource.sonarlint.core.commons.log.SonarLintLogger;
import org.sonarsource.sonarlint.core.http.HttpClient;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.InitializeParams;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.TelemetryClientConstantAttributesDto;
import org.sonarsource.sonarlint.core.telemetry.gessie.event.GessieEvent;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.BackendCapability.GESSIE_TELEMETRY;
import static org.sonarsource.sonarlint.core.telemetry.gessie.IssueStatusChange.Resolution.RAISED;

@Timeout(10)
class GessieIssueEventDispatchTests {
  @RegisterExtension
  private static final SonarLintLogTester logTester = new SonarLintLogTester();

  private final AtomicBoolean consent = new AtomicBoolean(true);
  private final List<Thread> constructionThreads = new CopyOnWriteArrayList<>();
  private CompletableFuture<HttpClient.Response> firstResponse = new CompletableFuture<>();
  private final CompletableFuture<PostedRequest> firstPost = new CompletableFuture<>();
  private final CompletableFuture<PostedRequest> secondPost = new CompletableFuture<>();
  private final GessieHttpClient client = mock(GessieHttpClient.class);
  private GessieService service;

  @BeforeEach
  void setUp() {
    var accepted = mock(HttpClient.Response.class);
    when(accepted.isSuccessful()).thenReturn(true);
    when(client.postEvents(anyList(), any())).thenAnswer(invocation -> {
      var request = new PostedRequest(Thread.currentThread(), invocation.getArgument(0), firstResponse.isDone(),
        SonarLintLogger.get().getTargetForCopy());
      if (firstPost.complete(request)) {
        return firstResponse;
      }
      secondPost.complete(request);
      return CompletableFuture.completedFuture(accepted);
    });
    var attributes = mock(TelemetryClientConstantAttributesDto.class);
    when(attributes.getProductKey()).thenReturn("vscode");
    when(attributes.getProductVersion()).thenAnswer(invocation -> {
      constructionThreads.add(Thread.currentThread());
      return "version";
    });
    var params = mock(InitializeParams.class);
    when(params.getBackendCapabilities()).thenReturn(Set.of(GESSIE_TELEMETRY));
    when(params.getTelemetryConstantAttributes()).thenReturn(attributes);
    service = new GessieService(params, client, consent::get);
  }

  @AfterEach
  void tearDown() {
    try {
      service.shutdown();
    } finally {
      SonarLintLogger.get().setTarget(logTester.getLogOutput());
    }
  }

  @Test
  void should_build_and_post_singletons_in_order_using_the_caller_snapshot_and_timestamp() throws Exception {
    var firstDelivered = mock(Runnable.class);
    service.issueStatusChanged(List.of(change()), firstDelivered);
    var worker = firstPost.get(5, SECONDS).thread();
    assertThat(worker).isNotSameAs(Thread.currentThread());

    var nextChange = change();
    var changes = new ArrayList<>(List.of(nextChange));
    var before = System.currentTimeMillis();
    var secondDelivered = new CompletableFuture<Void>();
    service.issueStatusChanged(changes, () -> secondDelivered.complete(null));
    var after = System.currentTimeMillis();
    changes.clear();

    // Make a timestamp taken when the worker resumes distinguishable from the submission timestamp.
    await().until(() -> System.currentTimeMillis() > after);
    firstResponse.completeExceptionally(new IOException("upload failed"));
    var posted = secondPost.get(5, SECONDS);
    assertThat(secondDelivered).succeedsWithin(5, SECONDS);
    verifyNoInteractions(firstDelivered);
    assertThat(posted.firstRequestFinished()).isTrue();
    assertThat(posted.thread()).isSameAs(worker);
    assertThat(constructionThreads).containsExactly(worker, worker);
    assertThat(posted.events()).singleElement().satisfies(event -> {
      assertThat(event.eventPayload()).isEqualTo(new IssueStatusChangedPayload(nextChange.issueKeyFromIde(), null, nextChange.ruleKey(), RAISED, "version"));
      assertThat(Long.parseLong(event.metadata().eventTimestamp())).isBetween(before, after);
    });
  }

  @Test
  void should_not_invoke_on_delivered_when_upload_returns_non_2xx_response() throws Exception {
    var rejected = mock(HttpClient.Response.class);
    when(rejected.isSuccessful()).thenReturn(false);
    when(rejected.code()).thenReturn(503);
    var onDelivered = mock(Runnable.class);

    service.issueStatusChanged(List.of(change()), onDelivered);
    firstPost.get(5, SECONDS);
    firstResponse.complete(rejected);
    service.shutdown();

    verifyNoInteractions(onDelivered);
    assertThat(logTester.logs()).contains("Failed to upload issue telemetry to Gessie (HTTP 503)");
  }

  @Test
  void should_drop_a_queued_batch_if_consent_is_withdrawn() throws Exception {
    var firstDelivered = mock(Runnable.class);
    var secondDelivered = mock(Runnable.class);
    service.issueStatusChanged(List.of(change()), firstDelivered);
    firstPost.get(5, SECONDS);
    service.issueStatusChanged(List.of(change()), secondDelivered);

    consent.set(false);
    firstResponse.completeExceptionally(new IOException("upload failed"));
    service.shutdown();

    verifyNoInteractions(firstDelivered, secondDelivered);
    assertThat(secondPost).isNotDone();
    assertThat(constructionThreads).hasSize(1);
  }

  @Test
  void should_use_the_submitting_log_target_for_each_batch() throws Exception {
    var firstScope = mock(LogOutput.class);
    var secondScope = mock(LogOutput.class);
    var logger = SonarLintLogger.get();

    logger.runWithTarget(firstScope, () -> service.issueStatusChanged(List.of(change()), () -> {}));
    assertThat(firstPost.get(5, SECONDS).logTarget()).isSameAs(firstScope);
    logger.runWithTarget(secondScope, () -> service.issueStatusChanged(List.of(change()), () -> {}));
    firstResponse.completeExceptionally(new IOException("upload failed"));

    assertThat(secondPost.get(5, SECONDS).logTarget()).isSameAs(secondScope);
  }

  @Test
  void should_cancel_an_in_flight_request_and_isolate_submissions_after_shutdown() throws Exception {
    var firstDelivered = mock(Runnable.class);
    var afterShutdownDelivered = mock(Runnable.class);
    service.issueStatusChanged(List.of(change()), firstDelivered);
    firstPost.get(5, SECONDS);

    service.shutdown();
    assertThat(firstResponse).isCancelled();
    service.issueStatusChanged(List.of(change()), afterShutdownDelivered);
    verifyNoInteractions(firstDelivered, afterShutdownDelivered);
    assertThat(logTester.logs()).doesNotContain("Failed to submit Gessie telemetry event", "Failed to upload issue telemetry to Gessie");
    assertThat(secondPost).isNotDone();
  }

  @Test
  void should_cancel_a_timed_out_request_before_sending_the_next_batch() throws Exception {
    firstResponse = new TimedOutRequest();
    var firstDelivered = mock(Runnable.class);
    var secondDelivered = new CompletableFuture<Void>();

    service.issueStatusChanged(List.of(change()), firstDelivered);
    service.issueStatusChanged(List.of(change()), () -> secondDelivered.complete(null));

    assertThat(secondPost.get(5, SECONDS).firstRequestFinished()).isTrue();
    assertThat(firstResponse).isCancelled();
    assertThat(secondDelivered).succeedsWithin(5, SECONDS);
    verifyNoInteractions(firstDelivered);
    assertThat(logTester.logs()).contains("Issue telemetry upload to Gessie timed out");
  }

  @Test
  void should_close_a_late_response_when_timeout_cancellation_loses_the_race() throws Exception {
    firstResponse = new TimedOutRequest() {
      @Override
      public boolean cancel(boolean mayInterruptIfRunning) {
        // The transport already finished, but its completion callback has not run yet.
        return false;
      }
    };

    service.issueStatusChanged(List.of(change()), () -> {});
    service.issueStatusChanged(List.of(change()), () -> {});
    secondPost.get(5, SECONDS);

    var lateResponse = mock(HttpClient.Response.class);
    firstResponse.complete(lateResponse);
    verify(lateResponse).close();
  }

  @Test
  void should_isolate_submission_failure_when_log_output_is_unavailable() {
    var onDelivered = mock(Runnable.class);
    SonarLintLogger.get().setTarget(null);
    service.issueStatusChanged(Collections.singletonList(null), onDelivered);
    var closedOutput = mock(LogOutput.class);
    doThrow(new IllegalStateException("log destination closed")).when(closedOutput).log(any(), any(), any());
    SonarLintLogger.get().runWithTarget(closedOutput, () -> service.issueStatusChanged(Collections.singletonList(null), onDelivered));
    verifyNoInteractions(onDelivered);
    assertThat(firstPost).isNotDone();
  }

  @Test
  void should_wait_for_a_worker_interrupted_during_batch_preparation() throws Exception {
    var preparing = new CompletableFuture<Void>();
    var interrupted = new CompletableFuture<Void>();
    var finishPreparation = new CompletableFuture<Void>();
    var sendAllowed = new CompletableFuture<Boolean>();
    when(client.postEvents(anyList(), any())).thenAnswer(invocation -> {
      BooleanSupplier maySend = invocation.getArgument(1);
      preparing.complete(null);
      try {
        finishPreparation.get();
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        interrupted.complete(null);
        finishPreparation.join();
      }
      sendAllowed.complete(maySend.getAsBoolean());
      return CompletableFuture.failedFuture(new CancellationException());
    });

    service.issueStatusChanged(List.of(change()), () -> {});
    preparing.get(5, SECONDS);
    var shutdown = CompletableFuture.runAsync(service::shutdown);
    try {
      interrupted.get(5, SECONDS);
      await().pollInterval(Duration.ofMillis(10)).during(Duration.ofMillis(50)).atMost(Duration.ofMillis(250))
        .untilAsserted(() -> assertThat(shutdown).isNotDone());
    } finally {
      finishPreparation.complete(null);
    }
    shutdown.get(5, SECONDS);
    assertThat(sendAllowed.resultNow()).isFalse();
    assertThat(logTester.logs()).doesNotContain("Failed to submit Gessie telemetry event");
  }

  @Test
  void should_cancel_a_request_registered_after_shutdown() throws Exception {
    var starting = new CompletableFuture<Thread>();
    var returnRequest = new CompletableFuture<Void>();
    when(client.postEvents(anyList(), any())).thenAnswer(invocation -> {
      starting.complete(Thread.currentThread());
      returnRequest.join();
      return firstResponse;
    });

    service.issueStatusChanged(List.of(change()), () -> {});
    try {
      var worker = starting.get(5, SECONDS);
      service.shutdown();
      returnRequest.complete(null);

      assertThat(worker.join(Duration.ofSeconds(5))).isTrue();
      assertThat(firstResponse).isCancelled();
      assertThat(logTester.logs()).doesNotContain("Failed to submit Gessie telemetry event");
    } finally {
      returnRequest.complete(null);
    }
  }

  private static IssueStatusChange change() {
    return new IssueStatusChange(UUID.randomUUID(), null, "java:S1234", RAISED);
  }

  private static class TimedOutRequest extends CompletableFuture<HttpClient.Response> {
    @Override
    public HttpClient.Response get(long timeout, TimeUnit unit) throws TimeoutException {
      assertThat(unit.toSeconds(timeout)).isEqualTo(30);
      throw new TimeoutException();
    }
  }

  private record PostedRequest(Thread thread, List<GessieEvent> events, boolean firstRequestFinished, LogOutput logTarget) {
  }
}

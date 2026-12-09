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

import com.google.gson.JsonParser;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.sonarsource.sonarlint.core.commons.log.LogOutput;
import org.sonarsource.sonarlint.core.commons.log.SonarLintLogTester;
import org.sonarsource.sonarlint.core.commons.log.SonarLintLogger;
import org.sonarsource.sonarlint.core.http.HttpClient;
import org.sonarsource.sonarlint.core.http.HttpClientProvider;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.InitializeParams;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.TelemetryClientConstantAttributesDto;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.BackendCapability.GESSIE_TELEMETRY;
import static org.sonarsource.sonarlint.core.telemetry.gessie.IssueStatusChange.Resolution.RAISED;

@Timeout(10)
class GessieIssueEventDispatchTests {
  @RegisterExtension
  private static final SonarLintLogTester logTester = new SonarLintLogTester();

  private static final String ENDPOINT = "https://gessie.test";
  private final AtomicBoolean consent = new AtomicBoolean(true);
  private final List<Thread> constructionThreads = new CopyOnWriteArrayList<>();
  private final CompletableFuture<HttpClient.Response> firstResponse = new CompletableFuture<>();
  private final CompletableFuture<PostedRequest> firstPost = new CompletableFuture<>();
  private final CompletableFuture<PostedRequest> secondPost = new CompletableFuture<>();
  private GessieHttpClient client;
  private GessieService service;

  @BeforeEach
  void setUp() {
    var transport = mock(HttpClient.class);
    var accepted = mock(HttpClient.Response.class);
    when(accepted.isSuccessful()).thenReturn(true);
    when(transport.postAsync(eq(ENDPOINT + "/ide"), eq(HttpClient.JSON_CONTENT_TYPE), anyString())).thenAnswer(invocation -> {
      var request = new PostedRequest(Thread.currentThread(), invocation.getArgument(2), firstResponse.isDone());
      if (firstPost.complete(request)) {
        return firstResponse;
      }
      secondPost.complete(request);
      return CompletableFuture.completedFuture(accepted);
    });
    var provider = mock(HttpClientProvider.class);
    when(provider.getHttpClientWithXApiKey("key")).thenReturn(transport);
    client = spy(new GessieHttpClient(provider, ENDPOINT, "key", mock(), mock()));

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
    service.issueStatusChanged(List.of(change()));
    var worker = firstPost.get(5, SECONDS).thread();
    assertThat(worker).isNotSameAs(Thread.currentThread());

    var nextChange = change();
    var changes = new ArrayList<>(List.of(nextChange));
    var before = System.currentTimeMillis();
    service.issueStatusChanged(changes);
    var after = System.currentTimeMillis();
    changes.clear();

    // Make a timestamp taken when the worker resumes distinguishable from the submission timestamp.
    await().until(() -> System.currentTimeMillis() > after);
    firstResponse.completeExceptionally(new IOException("upload failed"));
    var posted = secondPost.get(5, SECONDS);
    assertThat(posted.firstAttemptFinished()).isTrue();
    assertThat(posted.thread()).isSameAs(worker);
    assertThat(constructionThreads).containsExactly(worker, worker);
    var events = JsonParser.parseString(posted.body()).getAsJsonObject().getAsJsonArray("events");
    assertThat(events).hasSize(1);
    var event = events.get(0).getAsJsonObject();
    assertThat(event.getAsJsonObject("event_payload").get("issue_key_from_ide").getAsString()).isEqualTo(nextChange.issueKeyFromIde().toString());
    assertThat(event.getAsJsonObject("metadata").get("event_timestamp").getAsLong()).isBetween(before, after);
  }

  @Test
  void should_drop_a_queued_batch_if_consent_is_withdrawn() throws Exception {
    service.issueStatusChanged(List.of(change()));
    firstPost.get(5, SECONDS);
    service.issueStatusChanged(List.of(change()));

    consent.set(false);
    firstResponse.completeExceptionally(new IOException("upload failed"));
    service.shutdown();

    assertThat(secondPost).isNotDone();
    assertThat(constructionThreads).hasSize(1);
  }

  @Test
  void should_log_each_payload_to_the_scope_captured_at_submission() throws Exception {
    doReturn(true).when(client).isTelemetryLogEnabled();
    var submittingOutput = mock(LogOutput.class);
    var firstScope = mock(LogOutput.class);
    var secondScope = mock(LogOutput.class);
    var currentScope = new AtomicReference<>(firstScope);
    when(submittingOutput.snapshot()).thenAnswer(invocation -> currentScope.get());
    SonarLintLogger.get().setTarget(submittingOutput);

    var first = change();
    var second = change();
    service.issueStatusChanged(List.of(first));
    firstPost.get(5, SECONDS);
    currentScope.set(secondScope);
    service.issueStatusChanged(List.of(second));
    currentScope.set(firstScope);
    firstResponse.completeExceptionally(new IOException("upload failed"));
    secondPost.get(5, SECONDS);

    verify(firstScope).log(contains(first.issueKeyFromIde().toString()), eq(LogOutput.Level.INFO), isNull());
    verify(secondScope).log(contains(second.issueKeyFromIde().toString()), eq(LogOutput.Level.INFO), isNull());
  }

  @Test
  void should_cancel_an_in_flight_request_and_isolate_submissions_after_shutdown() throws Exception {
    doReturn(true).when(client).isTelemetryLogEnabled();
    SonarLintLogger.get().setTarget(null);
    service.issueStatusChanged(List.of(change()));
    firstPost.get(5, SECONDS);

    service.shutdown();
    assertThat(firstResponse).isCancelled();
    assertThatCode(() -> service.issueStatusChanged(List.of(change()))).doesNotThrowAnyException();
    assertThat(secondPost).isNotDone();
  }

  private static IssueStatusChange change() {
    return new IssueStatusChange(UUID.randomUUID(), null, "java:S1234", RAISED);
  }

  private record PostedRequest(Thread thread, String body, boolean firstAttemptFinished) {
  }
}

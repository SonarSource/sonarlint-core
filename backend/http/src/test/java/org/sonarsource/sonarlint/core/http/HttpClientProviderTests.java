/*
 * SonarLint Core - HTTP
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
package org.sonarsource.sonarlint.core.http;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import java.io.IOException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import org.apache.hc.client5.http.async.methods.SimpleHttpRequest;
import org.apache.hc.client5.http.async.methods.SimpleHttpResponse;
import org.apache.hc.client5.http.impl.async.CloseableHttpAsyncClient;
import org.apache.hc.core5.concurrent.FutureCallback;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.HttpStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.mockito.ArgumentCaptor;
import org.sonarsource.sonarlint.core.commons.log.LogOutput;
import org.sonarsource.sonarlint.core.commons.log.SonarLintLogTester;
import org.sonarsource.sonarlint.core.commons.log.SonarLintLogger;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.absent;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class HttpClientProviderTests {
  @RegisterExtension
  private static final SonarLintLogTester logTester = new SonarLintLogTester();

  @RegisterExtension
  static WireMockExtension sonarqubeMock = WireMockExtension.newInstance()
    .options(wireMockConfig().dynamicPort())
    .build();

  @Test
  void it_should_use_user_agent() {
    var underTest = HttpClientProvider.forTesting();

    underTest.getHttpClientWithoutAuth().get(sonarqubeMock.url("/test"));

    sonarqubeMock.verify(getRequestedFor(urlEqualTo("/test"))
      .withHeader("User-Agent", equalTo("SonarLint tests")));
  }

  @Test
  void it_should_support_cancellation() {
    sonarqubeMock.stubFor(get("/delayed")
      .willReturn(aResponse()
        .withFixedDelay(20000)));

    var underTest = HttpClientProvider.forTesting();

    var future = underTest.getHttpClientWithoutAuth().getAsync(sonarqubeMock.url("/delayed"));
    assertThrows(TimeoutException.class, () -> future.get(100, TimeUnit.MILLISECONDS));
    assertThat(future.cancel(true)).isTrue();
    assertThat(future).isCancelled();

    assertThat(logTester.logs()).containsExactly("Request cancelled");
  }

  @Test
  void should_scope_the_log_target_to_request_completion_on_a_reused_callback_thread() throws Exception {
    var success = checkCallbackLogTarget(callback -> callback.completed(SimpleHttpResponse.create(202)), true);
    try (var response = success.resultNow()) {
      assertThat(response.code()).isEqualTo(202);
    }
    var failure = new IOException("request failed");
    assertThat(checkCallbackLogTarget(callback -> callback.failed(failure), false).exceptionNow()).isSameAs(failure);
    assertThat(checkCallbackLogTarget(FutureCallback::cancelled, false)).isCancelled();
  }

  private static CompletableFuture<HttpClient.Response> checkCallbackLogTarget(Consumer<FutureCallback<SimpleHttpResponse>> complete,
    boolean asyncCompletion) throws Exception {
    var apache = mock(CloseableHttpAsyncClient.class);
    var completion = new CompletableFuture<Runnable>();
    var client = ApacheHttpClientAdapter.builder().withInnerClient(apache).withCompletionExecutor(completion::complete).build();
    var logger = SonarLintLogger.get();
    var previous = logger.getTargetForCopy();
    var submittingOutput = mock(LogOutput.class);
    doThrow(new IllegalStateException("log destination closed")).when(submittingOutput).log(any(), any(), any());
    try {
      logger.setTarget(submittingOutput);
      var request = client.postAsync("https://gessie.test/ide", HttpClient.JSON_CONTENT_TYPE, "{}");
      var dependent = request.handle((response, failure) -> logger.getTargetForCopy());
      var callback = ArgumentCaptor.<FutureCallback<SimpleHttpResponse>>captor();
      verify(apache).execute(any(SimpleHttpRequest.class), any(), callback.capture());

      logger.setTarget(previous);
      complete.accept(callback.getValue());

      assertThat(logger.getTargetForCopy()).isSameAs(previous);
      if (asyncCompletion) {
        var task = completion.get(5, TimeUnit.SECONDS);
        try (var executor = Executors.newSingleThreadExecutor()) {
          var restored = executor.submit(() -> {
            var workerOutput = mock(LogOutput.class);
            logger.setTarget(workerOutput);
            task.run();
            assertThat(logger.getTargetForCopy()).isSameAs(workerOutput);
          });
          restored.get(5, TimeUnit.SECONDS);
        }
      }
      assertThat(dependent.get(5, TimeUnit.SECONDS)).isSameAs(submittingOutput);
      return request;
    } finally {
      logger.setTarget(previous);
    }
  }

  @Test
  void it_should_disable_compression_for_event_streams() throws InterruptedException {
    sonarqubeMock.stubFor(get("/events")
      .willReturn(aResponse()
        .withHeader("Content-Type", "text/event-stream")
        .withBody("data: event\n\n")));

    var connected = new CountDownLatch(1);
    var listener = mock(HttpConnectionListener.class);
    doAnswer(invocation -> {
      connected.countDown();
      return null;
    }).when(listener).onConnected();
    var request = HttpClientProvider.forTesting().getHttpClientWithoutAuth().getEventStream(
      sonarqubeMock.url("/events"), listener, message -> assertThat(message).isNotEmpty());

    assertThat(connected.await(5, TimeUnit.SECONDS)).isTrue();
    sonarqubeMock.verify(getRequestedFor(urlEqualTo("/events")).withHeader("Accept-Encoding", absent()));

    request.cancel();
  }

  @Test
  void it_should_preserve_post_on_permanent_moved_status() {
    sonarqubeMock.stubFor(post("/afterMove").willReturn(aResponse()));
    sonarqubeMock.stubFor(post("/permanentMoved")
      .willReturn(aResponse()
        .withStatus(HttpStatus.SC_MOVED_PERMANENTLY)
        .withHeader("Location", sonarqubeMock.url("/afterMove"))));

    HttpClientProvider.forTesting().getHttpClientWithoutAuth().post(sonarqubeMock.url("/permanentMoved"), "text/html", "Foo");

    sonarqubeMock.verify(postRequestedFor(urlEqualTo("/afterMove")));
  }

  @Test
  void it_should_preserve_post_on_temporarily_moved_status() {
    sonarqubeMock.stubFor(post("/afterMove").willReturn(aResponse()));
    sonarqubeMock.stubFor(post("/tempMoved")
      .willReturn(aResponse()
        .withStatus(HttpStatus.SC_MOVED_TEMPORARILY)
        .withHeader("Location", sonarqubeMock.url("/afterMove"))));

    HttpClientProvider.forTesting().getHttpClientWithoutAuth().post(sonarqubeMock.url("/tempMoved"), "text/html", "Foo");

    sonarqubeMock.verify(postRequestedFor(urlEqualTo("/afterMove")));
  }

  @Test
  void it_should_preserve_post_on_see_other_status() {
    sonarqubeMock.stubFor(post("/afterMove").willReturn(aResponse()));
    sonarqubeMock.stubFor(post("/seeOther")
      .willReturn(aResponse()
        .withStatus(HttpStatus.SC_SEE_OTHER)
        .withHeader("Location", sonarqubeMock.url("/afterMove"))));

    HttpClientProvider.forTesting().getHttpClientWithoutAuth().post(sonarqubeMock.url("/seeOther"), "text/html", "Foo");

    sonarqubeMock.verify(postRequestedFor(urlEqualTo("/afterMove")));
  }

  @Test
  void it_should_not_retry_non_idempotent_by_default() {
    sonarqubeMock.stubFor(post("/error").willReturn(aResponse().withStatus(HttpStatus.SC_SERVICE_UNAVAILABLE)));

    var underTest = HttpClientProvider.forTesting();

    underTest.getHttpClientWithoutAuth().post(sonarqubeMock.url("/error"), ContentType.TEXT_PLAIN.getMimeType(), "body");

    sonarqubeMock.verify(1, postRequestedFor(urlEqualTo("/error"))
      .withHeader("User-Agent", equalTo("SonarLint tests")));
  }
}

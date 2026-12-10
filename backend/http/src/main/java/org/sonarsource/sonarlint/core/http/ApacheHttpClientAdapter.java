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

import java.io.InterruptedIOException;
import java.net.URISyntaxException;
import java.nio.CharBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import javax.annotation.Nullable;
import org.apache.hc.client5.http.async.methods.AbstractCharResponseConsumer;
import org.apache.hc.client5.http.async.methods.SimpleHttpRequest;
import org.apache.hc.client5.http.async.methods.SimpleHttpResponse;
import org.apache.hc.client5.http.async.methods.SimpleRequestBuilder;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.async.CloseableHttpAsyncClient;
import org.apache.hc.client5.http.protocol.HttpClientContext;
import org.apache.hc.core5.concurrent.FutureCallback;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.HttpResponse;
import org.apache.hc.core5.http.nio.support.BasicRequestProducer;
import org.apache.hc.core5.util.Timeout;
import org.sonarsource.sonarlint.core.commons.log.SonarLintLogger;

class ApacheHttpClientAdapter implements HttpClient {

  private static final SonarLintLogger LOG = SonarLintLogger.get();
  private static final String AUTHORIZATION_HEADER = "Authorization";
  private static final String X_API_KEY_HEADER = "x-api-key";
  private static final Timeout STREAM_CONNECTION_REQUEST_TIMEOUT = Timeout.ofSeconds(10);
  private static final Timeout STREAM_CONNECTION_TIMEOUT = Timeout.ofMinutes(1);
  private static final Executor DEFAULT_COMPLETION_EXECUTOR = new CompletableFuture<>().defaultExecutor();

  private final CloseableHttpAsyncClient apacheClient;
  @Nullable
  private final String usernameOrToken;
  @Nullable
  private final String password;
  private final boolean tokenAuth;
  @Nullable
  private final String xApiKey;
  private final boolean withRetries;
  private final Executor completionExecutor;
  private boolean connected = false;

  private ApacheHttpClientAdapter(CloseableHttpAsyncClient apacheClient, @Nullable String usernameOrToken, @Nullable String password, boolean tokenAuth,
    @Nullable String xApiKey, boolean withRetries, Executor completionExecutor) {
    this.apacheClient = apacheClient;
    this.usernameOrToken = usernameOrToken;
    this.password = password;
    this.tokenAuth = tokenAuth;
    this.xApiKey = xApiKey;
    this.withRetries = withRetries;
    this.completionExecutor = completionExecutor;
  }

  @Override
  public Response post(String url, String contentType, String bodyContent) {
    return waitFor(postAsync(url, contentType, bodyContent));
  }

  @Override
  public CompletableFuture<Response> postAsync(String url, String contentType, String body) {
    var request = SimpleRequestBuilder.post(url)
      .setBody(body, ContentType.parse(contentType))
      .build();
    return executeAsync(request);
  }

  @Override
  public Response get(String url) {
    return waitFor(getAsync(url));
  }

  @Override
  public CompletableFuture<Response> getAsync(String url) {
    return executeAsync(SimpleRequestBuilder.get(url).build());
  }

  @Override
  public CompletableFuture<Response> getAsyncAnonymous(String url) {
    return executeAsyncAnonymous(SimpleRequestBuilder.get(url).build());
  }

  @Override
  public CompletableFuture<Response> deleteAsync(String url, String contentType, String body) {
    var httpRequest = SimpleRequestBuilder
      .delete(url)
      .setBody(body, ContentType.parse(contentType))
      .build();
    return executeAsync(httpRequest);
  }

  private static Response waitFor(CompletableFuture<Response> f) {
    return f.join();
  }

  @Override
  public AsyncRequest getEventStream(String url, HttpConnectionListener connectionListener, Consumer<String> messageConsumer) {
    var request = SimpleRequestBuilder.get(url).build();
    request.setConfig(RequestConfig.custom()
      .setContentCompressionEnabled(false)
      .setConnectionRequestTimeout(STREAM_CONNECTION_REQUEST_TIMEOUT)
      .setConnectTimeout(STREAM_CONNECTION_TIMEOUT)
      .setResponseTimeout(Timeout.ZERO_MILLISECONDS)
      .build());

    setAuthHeader(request);
    request.setHeader("Accept", "text/event-stream");
    connected = false;
    var cancelled = new AtomicBoolean();
    var httpFuture = apacheClient.execute(new BasicRequestProducer(request, null),
      new AbstractCharResponseConsumer<>() {
        @Override
        public void releaseResources() {
          // should we close something ?
        }

        @Override
        protected int capacityIncrement() {
          return Integer.MAX_VALUE;
        }

        @Override
        protected void data(CharBuffer src, boolean endOfStream) {
          if (cancelled.get()) {
            throw new CancellationException();
          }
          if (connected) {
            messageConsumer.accept(src.toString());
          } else {
            var possiblyErrorMessage = src.toString();
            if (!possiblyErrorMessage.isEmpty()) {
              LOG.debug("Received event-stream data while not connected: " + possiblyErrorMessage);
            }
          }
        }

        @Override
        protected void start(HttpResponse httpResponse, ContentType contentType) {
          if (httpResponse.getCode() < 200 || httpResponse.getCode() >= 300) {
            connectionListener.onError(httpResponse.getCode());
          } else {
            connected = true;
            connectionListener.onConnected();
          }
        }

        @Override
        protected Object buildResult() {
          return null;
        }

        @Override
        public void failed(Exception cause) {
          if (cause instanceof CancellationException || cause instanceof InterruptedIOException) {
            return;
          }
          LOG.error("Stream failed", cause);
        }
      }, new FutureCallback<>() {

        @Override
        public void completed(Object result) {
          if (connected) {
            connectionListener.onClosed();
          }
        }

        @Override
        public void failed(Exception ex) {
          if (connected) {
            // called when disconnected from server
            connectionListener.onClosed();
          } else {
            connectionListener.onError(null);
          }
        }

        @Override
        public void cancelled() {
          cancelled.set(true);
          LOG.debug("Stream has been cancelled");
        }
      });

    return new HttpAsyncRequest(httpFuture);
  }

  private void setAuthHeader(SimpleHttpRequest request) {
    if (usernameOrToken != null) {
      if (tokenAuth) {
        request.setHeader(AUTHORIZATION_HEADER, bearer(usernameOrToken));
      } else {
        request.setHeader(AUTHORIZATION_HEADER, basic(usernameOrToken, Objects.requireNonNullElse(password, "")));
      }
    } else if (xApiKey != null) {
      request.setHeader(X_API_KEY_HEADER, xApiKey);
    }
  }

  private class CompletableFutureWrappingFuture extends CompletableFuture<HttpClient.Response> {

    private final Future<SimpleHttpResponse> wrapped;

    private CompletableFutureWrappingFuture(SimpleHttpRequest httpRequest) {
      var callingThreadLogOutput = LOG.getTargetForCopy();
      var context = new HttpClientContext();
      context.setAttribute(ContextAttributes.RETRIES_ENABLED, withRetries);
      this.wrapped = apacheClient.execute(httpRequest, context, new FutureCallback<>() {
        @Override
        public void completed(SimpleHttpResponse result) {
          completeAsync(() -> {
            try {
              // getRequestUri may be relative, so we prefer getUri
              return new ApacheHttpResponse(httpRequest.getUri().toString(), result);
            } catch (URISyntaxException e) {
              return new ApacheHttpResponse(httpRequest.getRequestUri(), result);
            }
          }, completion -> completionExecutor.execute(() -> LOG.runWithTarget(callingThreadLogOutput, completion)));
        }

        @Override
        public void failed(Exception ex) {
          LOG.runWithTarget(callingThreadLogOutput, () -> {
            LOG.debugSafely("Request failed", ex);
            completeExceptionally(ex);
          });
        }

        @Override
        public void cancelled() {
          LOG.runWithTarget(callingThreadLogOutput, () -> {
            LOG.debugSafely("Request cancelled");
            CompletableFutureWrappingFuture.this.cancel();
          });
        }
      });
    }

    private void cancel() {
      super.cancel(true);
    }

    @Override
    public boolean cancel(boolean mayInterruptIfRunning) {
      return wrapped.cancel(mayInterruptIfRunning);
    }
  }

  private CompletableFuture<Response> executeAsync(SimpleHttpRequest httpRequest) {
    try {
      setAuthHeader(httpRequest);
      return new CompletableFutureWrappingFuture(httpRequest);
    } catch (Exception e) {
      throw new IllegalStateException("Unable to execute request: " + e.getMessage(), e);
    }
  }

  private CompletableFuture<Response> executeAsyncAnonymous(SimpleHttpRequest httpRequest) {
    try {
      return new CompletableFutureWrappingFuture(httpRequest);
    } catch (Exception e) {
      throw new IllegalStateException("Unable to execute request: " + e.getMessage(), e);
    }
  }

  private static String basic(String username, String password) {
    var usernameAndPassword = String.format("%s:%s", username, password);
    var encoded = Base64.getEncoder().encodeToString(usernameAndPassword.getBytes(StandardCharsets.UTF_8));
    return String.format("Basic %s", encoded);
  }

  private static String bearer(String token) {
    return String.format("Bearer %s", token);
  }

  public static class HttpAsyncRequest implements AsyncRequest {
    private final Future<?> response;

    private HttpAsyncRequest(Future<?> response) {
      this.response = response;
    }

    @Override
    public void cancel() {
      try {
        response.cancel(true);
      } catch (Exception e) {
        // ignore errors
      }
    }
  }

  public static Builder builder() {
    return new Builder();
  }

  public static final class Builder {

    private CloseableHttpAsyncClient apacheClient;
    @Nullable
    private String usernameOrToken;
    @Nullable
    private String password;
    private boolean tokenAuth = false;
    @Nullable
    private String xApiKey;
    private boolean withRetries = false;
    private Executor completionExecutor = DEFAULT_COMPLETION_EXECUTOR;

    public Builder withInnerClient(CloseableHttpAsyncClient apacheClient) {
      this.apacheClient = apacheClient;
      return this;
    }

    public Builder withUserNamePassword(String username, @Nullable String password) {
      this.usernameOrToken = username;
      this.password = password;
      this.tokenAuth = false;
      return this;
    }

    public Builder withToken(String token) {
      this.usernameOrToken = token;
      this.password = null;
      this.tokenAuth = true;
      return this;
    }

    public Builder withXApiKey(String xApiKey) {
      this.xApiKey = xApiKey;
      return this;
    }

    public Builder withRetries() {
      this.withRetries = true;
      return this;
    }

    Builder withCompletionExecutor(Executor executor) {
      this.completionExecutor = executor;
      return this;
    }

    ApacheHttpClientAdapter build() {
      if (apacheClient == null) {
        throw new IllegalStateException("Required an Apache HTTP client to wrap.");
      }

      return new ApacheHttpClientAdapter(apacheClient, usernameOrToken, password, tokenAuth, xApiKey, withRetries, completionExecutor);
    }
  }
}

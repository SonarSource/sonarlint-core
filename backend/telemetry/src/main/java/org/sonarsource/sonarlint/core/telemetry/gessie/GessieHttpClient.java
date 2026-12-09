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

import com.google.common.annotations.VisibleForTesting;
import com.google.gson.FieldNamingPolicy;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import org.sonarsource.sonarlint.core.commons.log.SonarLintLogger;
import org.sonarsource.sonarlint.core.http.HttpClient;
import org.sonarsource.sonarlint.core.http.HttpClientProvider;
import org.sonarsource.sonarlint.core.telemetry.InternalDebug;
import org.sonarsource.sonarlint.core.telemetry.MachineIdProvider;
import org.sonarsource.sonarlint.core.telemetry.TelemetryLocalStorageManager;
import org.sonarsource.sonarlint.core.telemetry.gessie.event.GessieEvent;
import org.sonarsource.sonarlint.core.telemetry.gessie.event.GessieIdentity;
import org.springframework.beans.factory.annotation.Qualifier;

public class GessieHttpClient {

  private static final SonarLintLogger LOG = SonarLintLogger.get();

  private final Gson gson = configureGson();
  private final HttpClient client;
  private final HttpClient issueEventClient;
  private final String endpoint;
  private final MachineIdProvider machineIdProvider;
  private final TelemetryLocalStorageManager telemetryLocalStorageManager;

  public GessieHttpClient(HttpClientProvider httpClientProvider,
    @Qualifier("gessieEndpoint") String gessieEndpoint,
    @Qualifier("gessieApiKey") String gessieApiKey,
    MachineIdProvider machineIdProvider,
    TelemetryLocalStorageManager telemetryLocalStorageManager) {
    this.client = httpClientProvider.getHttpClientWithXApiKeyAndRetries(gessieApiKey);
    this.issueEventClient = httpClientProvider.getHttpClientWithXApiKey(gessieApiKey);
    this.endpoint = gessieEndpoint;
    this.machineIdProvider = machineIdProvider;
    this.telemetryLocalStorageManager = telemetryLocalStorageManager;
  }

  public void postEvent(GessieEvent event) {
    var json = gson.toJson(enrichEvents(List.of(event)).getFirst());
    handleGessieResponse(post(client, json));
  }

  public void postEvents(List<GessieEvent> events) {
    if (events.isEmpty()) {
      return;
    }
    var json = gson.toJson(new GessieEventBatch(enrichEvents(events)));
    var request = post(issueEventClient, json);
    // Finish this attempt before the issue event worker picks up the next batch.
    try (var response = request.get()) {
      if (!response.isSuccessful()) {
        LOG.debug("Failed to upload issue telemetry to Gessie (HTTP {})", response.code());
      }
    } catch (InterruptedException e) {
      request.cancel(true);
      Thread.currentThread().interrupt();
    } catch (ExecutionException e) {
      LOG.debug("Failed to upload issue telemetry to Gessie");
    }
  }

  private CompletableFuture<HttpClient.Response> post(HttpClient httpClient, String json) {
    logGessiePayload(json);
    return httpClient.postAsync(endpoint + "/ide", HttpClient.JSON_CONTENT_TYPE, json);
  }

  private List<GessieEvent> enrichEvents(List<GessieEvent> events) {
    var enriched = new ArrayList<GessieEvent>(events.size());
    JsonObject identity = null;
    for (var event : events) {
      var payload = gson.toJsonTree(event.eventPayload());
      if (payload instanceof JsonObject object) {
        if (identity == null) {
          identity = resolveIdentity();
        }
        addIdentity(object, identity);
      }
      enriched.add(new GessieEvent(event.metadata(), payload));
    }
    return enriched;
  }

  private JsonObject resolveIdentity() {
    var identity = new GessieIdentity(machineIdProvider.getMachineId(), telemetryLocalStorageManager.ideInstallationId());
    return gson.toJsonTree(identity).getAsJsonObject();
  }

  private static void addIdentity(JsonObject payload, JsonObject identity) {
    for (var entry : identity.entrySet()) {
      if (!payload.has(entry.getKey())) {
        payload.add(entry.getKey(), entry.getValue());
      }
    }
  }

  private void logGessiePayload(String json) {
    if (isTelemetryLogEnabled()) {
      LOG.info("Sending Gessie payload.\n{}", json);
    }
  }

  private static Gson configureGson() {
    return new GsonBuilder()
      .setFieldNamingPolicy(FieldNamingPolicy.LOWER_CASE_WITH_UNDERSCORES)
      .serializeNulls()
      .create();
  }

  private static void handleGessieResponse(CompletableFuture<HttpClient.Response> responseCompletableFuture) {
    responseCompletableFuture.thenAccept(response -> {
      if (!response.isSuccessful() && InternalDebug.isEnabled()) {
        LOG.error("Failed to upload telemetry to Gessie: {} \n{}", response,
          response.bodyAsString());
      }
    }).exceptionally(exception -> {
      if (InternalDebug.isEnabled()) {
        LOG.error("Failed to upload telemetry to Gessie", exception);
      }
      return null;
    });
  }

  @VisibleForTesting
  boolean isTelemetryLogEnabled() {
    return Boolean.parseBoolean(System.getenv("SONARLINT_TELEMETRY_LOG"));
  }

  private record GessieEventBatch(List<GessieEvent> events) {
  }
}

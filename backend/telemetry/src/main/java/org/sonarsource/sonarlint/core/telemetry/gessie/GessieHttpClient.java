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
import com.google.common.base.Suppliers;
import com.google.gson.FieldNamingPolicy;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.stream.JsonWriter;
import java.io.IOException;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
import org.apache.commons.lang3.function.FailableConsumer;
import org.sonarsource.sonarlint.core.commons.log.SonarLintLogger;
import org.sonarsource.sonarlint.core.http.HttpClient;
import org.sonarsource.sonarlint.core.http.HttpClientProvider;
import org.sonarsource.sonarlint.core.telemetry.InternalDebug;
import org.sonarsource.sonarlint.core.telemetry.MachineIdProvider;
import org.sonarsource.sonarlint.core.telemetry.TelemetryLocalStorageManager;
import org.sonarsource.sonarlint.core.telemetry.gessie.event.GessieEvent;
import org.sonarsource.sonarlint.core.telemetry.gessie.event.GessieIdentity;
import org.sonarsource.sonarlint.core.telemetry.gessie.event.GessieMetadata;
import org.springframework.beans.factory.annotation.Qualifier;

public class GessieHttpClient {

  private static final SonarLintLogger LOG = SonarLintLogger.get();

  private final Gson gson = configureGson();
  private final HttpClient client;
  private final String endpoint;
  private final MachineIdProvider machineIdProvider;
  private final TelemetryLocalStorageManager telemetryLocalStorageManager;

  public GessieHttpClient(HttpClientProvider httpClientProvider,
    @Qualifier("gessieEndpoint") String gessieEndpoint,
    @Qualifier("gessieApiKey") String gessieApiKey,
    MachineIdProvider machineIdProvider,
    TelemetryLocalStorageManager telemetryLocalStorageManager) {
    this.client = httpClientProvider.getHttpClientWithXApiKeyAndRetries(gessieApiKey);
    this.endpoint = gessieEndpoint;
    this.machineIdProvider = machineIdProvider;
    this.telemetryLocalStorageManager = telemetryLocalStorageManager;
  }

  public void postEvent(GessieEvent event) {
    post(serialize(writer -> writeEvent(writer, event, this::resolveIdentity)));
  }

  public void postEvents(List<GessieEvent> events) {
    if (events.isEmpty()) {
      return;
    }
    post(serialize(writer -> {
      var identity = Suppliers.memoize(this::resolveIdentity);
      writer.beginObject().name("events").beginArray();
      for (var event : events) {
        writeEvent(writer, event, identity);
      }
      writer.endArray().endObject();
    }));
  }

  private void post(String json) {
    logGessiePayload(json);
    var futureResponse = client.postAsync(endpoint + "/ide", HttpClient.JSON_CONTENT_TYPE, json);
    handleGessieResponse(futureResponse);
  }

  private String serialize(FailableConsumer<JsonWriter, IOException> writeRequest) {
    var output = new StringWriter();
    try (var writer = gson.newJsonWriter(output)) {
      writeRequest.accept(writer);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    return output.toString();
  }

  private void writeEvent(JsonWriter writer, GessieEvent event, Supplier<JsonObject> identity) throws IOException {
    writer.beginObject().name("metadata");
    gson.toJson(event.metadata(), GessieMetadata.class, writer);
    writer.name("event_payload");
    var payload = gson.toJsonTree(event.eventPayload());
    if (payload.isJsonObject()) {
      addIdentity(payload.getAsJsonObject(), identity.get());
    }
    gson.toJson(payload, writer);
    writer.endObject();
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
  boolean isTelemetryLogEnabled(){
    return Boolean.parseBoolean(System.getenv("SONARLINT_TELEMETRY_LOG"));
  }

}

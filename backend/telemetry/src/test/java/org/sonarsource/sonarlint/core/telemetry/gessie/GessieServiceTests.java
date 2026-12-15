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

import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.mockito.ArgumentCaptor;
import org.sonarsource.sonarlint.core.commons.log.SonarLintLogTester;
import org.sonarsource.sonarlint.core.http.HttpClient;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.ai.AiAgent;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.ai.AiAgentDetectionSource;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.ai.AiIntegrationHost;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.ai.CliAuthenticationStatus;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.ai.McpConfigurationState;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.BackendCapability;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.InitializeParams;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.TelemetryClientConstantAttributesDto;
import org.sonarsource.sonarlint.core.rpc.protocol.client.telemetry.AiAgentIntegrationStateObservedParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.telemetry.AiIntegrationAction;
import org.sonarsource.sonarlint.core.rpc.protocol.client.telemetry.AiIntegrationActionParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.telemetry.AiIntegrationActionStatus;
import org.sonarsource.sonarlint.core.rpc.protocol.client.telemetry.AiIntegrationCliStateObservedParams;
import org.sonarsource.sonarlint.core.telemetry.common.TelemetryUserSetting;
import org.sonarsource.sonarlint.core.telemetry.gessie.IssueStatusChange.Resolution;
import org.sonarsource.sonarlint.core.telemetry.gessie.event.GessieEvent;
import org.sonarsource.sonarlint.core.telemetry.gessie.event.payload.BindingSourceObservedPayload;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.sonarsource.sonarlint.core.telemetry.gessie.event.payload.BindingSourceObservedPayload.BindingSource.IDE_SETTINGS;
import static org.sonarsource.sonarlint.core.telemetry.gessie.event.payload.BindingSourceObservedPayload.BindingSource.SONAR_CONFIG;

class GessieServiceTests {
  @RegisterExtension
  private static final SonarLintLogTester logTester = new SonarLintLogTester();

  private final GessieHttpClient client = mock(GessieHttpClient.class);
  private final TelemetryUserSetting setting = mock(TelemetryUserSetting.class);

  private GessieService service;

  @BeforeEach
  void setUp() {
    when(setting.isTelemetryEnabledByUser()).thenReturn(true);
    service = newService(true);
  }

  @AfterEach
  void tearDown() {
    service.shutdown();
  }

  @Test
  void should_emit_action_and_keep_optional_agent() {
    service.aiIntegrationAction(action(AiIntegrationActionStatus.STARTED));

    var event = sentEvent();
    assertThat(event.metadata().eventType()).isEqualTo("Analytics.Editor.IdeAiIntegrationActionObserved");
    var payload = (AiIntegrationActionParams) event.eventPayload();
    assertThat(payload.getAction()).isEqualTo(AiIntegrationAction.INSTALL_CLI);
    assertThat(payload.getStatus()).isEqualTo(AiIntegrationActionStatus.STARTED);
    assertThat(payload.getAgent()).isEqualTo(AiAgent.CODEX);
    assertThat(payload.getHost()).isEqualTo(AiIntegrationHost.VSCODE);
  }

  @Test
  void should_order_and_deduplicate_agent_sources() {
    service.aiAgentIntegrationStateObserved(new AiAgentIntegrationStateObservedParams(
      AiAgent.CURSOR, List.of(AiAgentDetectionSource.CLI, AiAgentDetectionSource.IDE, AiAgentDetectionSource.CLI),
      McpConfigurationState.UNKNOWN, AiIntegrationHost.VSCODE));

    var event = sentEvent();
    assertThat(event.metadata().eventType()).isEqualTo("Analytics.Editor.IdeAiAgentIntegrationStateObserved");
    var payload = (AiAgentIntegrationStateObservedParams) event.eventPayload();
    assertThat(payload.getDetectionSources()).containsExactly(AiAgentDetectionSource.IDE, AiAgentDetectionSource.CLI);
  }

  @Test
  void should_emit_one_binding_source_event_per_payload() {
    var payloads = List.of(
      new BindingSourceObservedPayload("snapshot", "repository", SONAR_CONFIG, 3),
      new BindingSourceObservedPayload("snapshot", null, IDE_SETTINGS, 1));

    service.bindingSourcesObserved(payloads);

    var events = sentEvents();
    assertThat(events).extracting(event -> event.metadata().eventType()).containsOnly("Analytics.Editor.IdeBindingSourceObserved");
    assertThat(events).extracting(GessieEvent::eventPayload).containsExactlyElementsOf(payloads);
  }

  @Test
  void should_skip_empty_issue_change_batches() {
    var onDelivered = mock(Runnable.class);

    service.issueStatusChanged(List.of(), onDelivered);

    verifyNoInteractions(client, onDelivered);
  }

  @Test
  void should_gate_issue_change_batches_on_capability_and_current_consent() {
    List<IssueStatusChange> changes = mock();
    when(changes.isEmpty()).thenReturn(false);
    var onDelivered = mock(Runnable.class);

    newService(false).issueStatusChanged(changes, onDelivered);
    verifyNoInteractions(setting, client, onDelivered);

    when(setting.isTelemetryEnabledByUser()).thenReturn(false);
    service.issueStatusChanged(changes, onDelivered);

    verify(changes, times(2)).isEmpty();
    verifyNoMoreInteractions(changes);
    verifyNoInteractions(client, onDelivered);
  }

  @Test
  void should_emit_one_ordered_issue_change_batch_with_the_plugin_version() {
    var raised = new IssueStatusChange(UUID.randomUUID(), "server-issue", "java:S1234", Resolution.RAISED);
    var fixed = new IssueStatusChange(UUID.randomUUID(), null, "java:S5678", Resolution.FIXED);
    var reintroduced = new IssueStatusChange(UUID.randomUUID(), null, "java:S1234", Resolution.REINTRODUCED);
    var accepted = new IssueStatusChange(UUID.randomUUID(), "another-server-issue", "java:S5678", Resolution.ACCEPTED);
    var falsePositive = new IssueStatusChange(UUID.randomUUID(), null, "java:S1234", Resolution.FALSE_POSITIVE);
    var response = mock(HttpClient.Response.class);
    when(response.isSuccessful()).thenReturn(true);
    when(client.postEvents(anyList(), any())).thenReturn(CompletableFuture.completedFuture(response));
    var onDelivered = mock(Runnable.class);

    service.issueStatusChanged(List.of(raised, fixed, reintroduced, accepted, falsePositive), onDelivered);
    service.shutdown();

    verify(onDelivered).run();

    var captor = ArgumentCaptor.<List<GessieEvent>>captor();
    verify(client).postEvents(captor.capture(), any());
    verifyNoMoreInteractions(client);
    var events = captor.getValue();
    assertThat(events).extracting(GessieEvent::eventPayload).containsExactly(
      new IssueStatusChangedPayload(raised.issueKeyFromIde(), "server-issue", "java:S1234", Resolution.RAISED, "version"),
      new IssueStatusChangedPayload(fixed.issueKeyFromIde(), null, "java:S5678", Resolution.FIXED, "version"),
      new IssueStatusChangedPayload(reintroduced.issueKeyFromIde(), null, "java:S1234", Resolution.REINTRODUCED, "version"),
      new IssueStatusChangedPayload(accepted.issueKeyFromIde(), "another-server-issue", "java:S5678", Resolution.ACCEPTED, "version"),
      new IssueStatusChangedPayload(falsePositive.issueKeyFromIde(), null, "java:S1234", Resolution.FALSE_POSITIVE, "version"));
    assertThat(events).extracting(event -> event.metadata().eventType()).containsOnly("Analytics.Editor.IdeIssueStatusChanged");
    assertThat(events).extracting(event -> event.metadata().eventId()).doesNotContainNull().doesNotHaveDuplicates();
    var timestamp = events.getFirst().metadata().eventTimestamp();
    assertThat(Long.parseLong(timestamp)).isPositive();
    assertThat(events).extracting(event -> event.metadata().eventTimestamp()).containsOnly(timestamp);
    verify(setting, times(2)).isTelemetryEnabledByUser();
  }

  @Test
  void should_isolate_issue_change_snapshot_failure() {
    var onDelivered = mock(Runnable.class);

    service.issueStatusChanged(Collections.singletonList(null), onDelivered);

    verifyNoInteractions(client, onDelivered);
  }

  @Test
  void should_drop_incomplete_reports() {
    service.aiIntegrationAction(null);
    service.aiIntegrationCliStateObserved(new AiIntegrationCliStateObservedParams(null, CliAuthenticationStatus.UNKNOWN, AiIntegrationHost.VSCODE));
    service.aiAgentIntegrationStateObserved(new AiAgentIntegrationStateObservedParams(
      AiAgent.CURSOR, List.of(), McpConfigurationState.UNKNOWN, AiIntegrationHost.VSCODE));

    verifyNoInteractions(client);
  }

  @Test
  void should_gate_on_capability_and_current_consent() {
    service = newService(false);
    service.onStartup();
    service.aiIntegrationAction(action(AiIntegrationActionStatus.FAILED));
    verifyNoInteractions(client);

    service = newService(true);
    when(setting.isTelemetryEnabledByUser()).thenReturn(false);
    service.aiIntegrationAction(action(AiIntegrationActionStatus.FAILED));
    verifyNoInteractions(client);

    when(setting.isTelemetryEnabledByUser()).thenReturn(true);
    service.aiIntegrationAction(action(AiIntegrationActionStatus.FAILED));
    verify(client).postEvent(any(GessieEvent.class));
  }

  @Test
  void should_be_enabled_only_with_the_capability_and_current_consent() {
    assertThat(newService(false).isEnabled()).isFalse();

    when(setting.isTelemetryEnabledByUser()).thenReturn(false);
    assertThat(newService(true).isEnabled()).isFalse();

    when(setting.isTelemetryEnabledByUser()).thenReturn(true);
    assertThat(newService(true).isEnabled()).isTrue();
  }

  @Test
  void should_isolate_synchronous_submission_failure() {
    doThrow(new IllegalStateException("private response")).when(client).postEvent(any(GessieEvent.class));
    assertThatCode(() -> service.aiIntegrationAction(action(AiIntegrationActionStatus.FAILED))).doesNotThrowAnyException();
  }

  private GessieService newService(boolean capable) {
    var params = mock(InitializeParams.class);
    when(params.getBackendCapabilities()).thenReturn(Set.of(capable ? BackendCapability.GESSIE_TELEMETRY : BackendCapability.TELEMETRY));
    when(params.getTelemetryConstantAttributes()).thenReturn(new TelemetryClientConstantAttributesDto("vscode", "name", "version", "ide-version", null));
    return new GessieService(params, client, setting);
  }

  private static AiIntegrationActionParams action(AiIntegrationActionStatus status) {
    return new AiIntegrationActionParams(AiIntegrationAction.INSTALL_CLI, status, AiAgent.CODEX, AiIntegrationHost.VSCODE);
  }

  private GessieEvent sentEvent() {
    var captor = ArgumentCaptor.forClass(GessieEvent.class);
    verify(client).postEvent(captor.capture());
    return captor.getValue();
  }

  private List<GessieEvent> sentEvents() {
    var captor = ArgumentCaptor.forClass(GessieEvent.class);
    verify(client, atLeastOnce()).postEvent(captor.capture());
    return captor.getAllValues();
  }
}

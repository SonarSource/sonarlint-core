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
import org.sonarsource.sonarlint.core.plugin.source.ArtifactState;
import org.sonarsource.sonarlint.core.plugin.source.ArtifactOrigin;

import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.sonarsource.sonarlint.core.commons.api.SonarLanguage;
import org.sonarsource.sonarlint.core.event.PluginStatusUpdateEvent;
import org.sonarsource.sonarlint.core.repository.config.BindingConfiguration;
import org.sonarsource.sonarlint.core.repository.config.ConfigurationRepository;
import org.sonarsource.sonarlint.core.repository.config.ConfigurationScope;
import org.sonarsource.sonarlint.core.rpc.protocol.SonarLintRpcClient;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.plugin.ArtifactSourceDto;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.plugin.PluginStateDto;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.plugin.PluginStatusDto;
import org.sonarsource.sonarlint.core.rpc.protocol.client.plugin.DidChangePluginStatusesParams;
import org.sonarsource.sonarlint.core.rpc.protocol.common.Language;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PluginStatusNotifierServiceTest {

  private static final String SCOPE_1 = "scope1";
  private static final String SCOPE_2 = "scope2";
  private static final String CONNECTION_1 = "conn1";

  private final SonarLintRpcClient client = mock(SonarLintRpcClient.class);
  private final PluginsService pluginsService = mock(PluginsService.class);
  private final ConfigurationRepository configurationRepository = new ConfigurationRepository();
  private final PluginStatusNotifierService underTest = new PluginStatusNotifierService(pluginsService, client, configurationRepository);

  private final PluginStatus standaloneStatus = PluginStatus.forLanguage(SonarLanguage.JAVA, ArtifactState.ACTIVE, ArtifactOrigin.EMBEDDED, null, null, null, null);
  private final PluginStatus connectedStatus = PluginStatus.forLanguage(SonarLanguage.JAVA, ArtifactState.ACTIVE, ArtifactOrigin.SONARQUBE_SERVER, null, null, null, "10.1");

  @BeforeEach
  void setUp() {
    when(pluginsService.getPluginStatuses(null)).thenReturn(List.of(standaloneStatus));
    when(pluginsService.getCachedPluginStatuses(null)).thenReturn(List.of(standaloneStatus));
    when(pluginsService.getPluginStatuses(CONNECTION_1)).thenReturn(List.of(connectedStatus));
  }

  @Test
  void should_notify_each_scope_with_its_effective_connection_statuses_in_standalone_mode() {
    configurationRepository.addOrReplace(new ConfigurationScope(SCOPE_1, null, true, "Scope 1"), BindingConfiguration.noBinding());
    configurationRepository.addOrReplace(new ConfigurationScope(SCOPE_2, null, true, "Scope 2"), new BindingConfiguration(CONNECTION_1, "project1", false));

    var expectedScope1Params = new DidChangePluginStatusesParams(SCOPE_1, List.of(standaloneStatusDto()));
    var expectedScope2Params = new DidChangePluginStatusesParams(SCOPE_2, List.of(connectedStatusDto()));
    var expectedStandaloneParams = new DidChangePluginStatusesParams(null, List.of(standaloneStatusDto()));

    underTest.onPluginStatusesChanged(new PluginStatusesChangedEvent(null, List.of()));

    var captor = ArgumentCaptor.forClass(DidChangePluginStatusesParams.class);
    verify(client, times(3)).didChangePluginStatuses(captor.capture());
    assertThat(captor.getAllValues())
      .usingRecursiveComparison()
      .ignoringCollectionOrder()
      .isEqualTo(List.of(expectedScope1Params, expectedScope2Params, expectedStandaloneParams));
  }

  @Test
  void should_notify_only_bound_scopes_in_connected_mode() {
    configurationRepository.addOrReplace(new ConfigurationScope(SCOPE_1, null, true, "Scope 1"), new BindingConfiguration(CONNECTION_1, "project1", false));
    configurationRepository.addOrReplace(new ConfigurationScope(SCOPE_2, null, true, "Scope 2"), new BindingConfiguration(CONNECTION_1, "project2", false));
    configurationRepository.addOrReplace(new ConfigurationScope("scope3", null, true, "Scope 3"), BindingConfiguration.noBinding());

    var expectedScope1Params = new DidChangePluginStatusesParams(SCOPE_1, List.of(connectedStatusDto()));
    var expectedScope2Params = new DidChangePluginStatusesParams(SCOPE_2, List.of(connectedStatusDto()));

    underTest.onPluginStatusesChanged(new PluginStatusesChangedEvent(CONNECTION_1, List.of(connectedStatus)));

    var captor = ArgumentCaptor.forClass(DidChangePluginStatusesParams.class);
    verify(client, times(2)).didChangePluginStatuses(captor.capture());
    assertThat(captor.getAllValues())
      .usingRecursiveComparison()
      .ignoringCollectionOrder()
      .isEqualTo(List.of(expectedScope1Params, expectedScope2Params));
  }

  @Test
  void should_not_apply_a_binaries_download_to_a_server_download() {
    configurationRepository.addOrReplace(new ConfigurationScope(SCOPE_1, null, true, "Scope 1"), new BindingConfiguration(CONNECTION_1, "project1", false));
    var serverDownload = PluginStatus.forLanguage(SonarLanguage.JAVA, ArtifactState.DOWNLOADING, ArtifactOrigin.SONARQUBE_SERVER, null, null, null, null);
    var binariesResult = PluginStatus.forLanguage(SonarLanguage.JAVA, ArtifactState.ACTIVE, ArtifactOrigin.ON_DEMAND, null, null, null, null);
    when(pluginsService.getPluginStatuses(CONNECTION_1)).thenReturn(List.of(serverDownload));

    underTest.onPluginStatusUpdate(new PluginStatusUpdateEvent(null, List.of(binariesResult)));

    var captor = ArgumentCaptor.forClass(DidChangePluginStatusesParams.class);
    verify(client, times(2)).didChangePluginStatuses(captor.capture());
    assertThat(notificationFor(captor, SCOPE_1).getPluginStatuses())
      .singleElement()
      .extracting(PluginStatusDto::getState, PluginStatusDto::getSource)
      .containsExactly(PluginStateDto.DOWNLOADING, ArtifactSourceDto.SONARQUBE_SERVER);
    assertThat(notificationFor(captor, null).getConfigScopeId()).isNull();
  }

  @Test
  void should_keep_an_earlier_binaries_result_when_a_server_download_finishes() {
    configurationRepository.addOrReplace(new ConfigurationScope(SCOPE_1, null, true, "Scope 1"), new BindingConfiguration(CONNECTION_1, "project1", false));
    when(pluginsService.getPluginStatuses(CONNECTION_1)).thenReturn(List.of(
      downloadingFromBinaries(SonarLanguage.CPP),
      downloading(SonarLanguage.JAVA)));

    underTest.onPluginStatusUpdate(new PluginStatusUpdateEvent(null, List.of(activeFromBinaries(SonarLanguage.CPP))));
    underTest.onPluginStatusUpdate(new PluginStatusUpdateEvent(CONNECTION_1, List.of(synced(SonarLanguage.JAVA))));

    var captor = ArgumentCaptor.forClass(DidChangePluginStatusesParams.class);
    verify(client, times(3)).didChangePluginStatuses(captor.capture());
    assertThat(notificationsFor(captor, SCOPE_1).get(1).getPluginStatuses())
      .extracting(PluginStatusDto::getLanguage, PluginStatusDto::getState)
      .containsExactlyInAnyOrder(
        tuple(Language.CPP, PluginStateDto.ACTIVE),
        tuple(Language.JAVA, PluginStateDto.SYNCED));
  }

  @Test
  void should_keep_an_earlier_server_result_when_a_binaries_download_finishes() {
    configurationRepository.addOrReplace(new ConfigurationScope(SCOPE_1, null, true, "Scope 1"), new BindingConfiguration(CONNECTION_1, "project1", false));
    when(pluginsService.getPluginStatuses(CONNECTION_1)).thenReturn(List.of(
      downloading(SonarLanguage.JAVA),
      downloadingFromBinaries(SonarLanguage.CPP)));

    underTest.onPluginStatusUpdate(new PluginStatusUpdateEvent(CONNECTION_1, List.of(synced(SonarLanguage.JAVA))));
    underTest.onPluginStatusUpdate(new PluginStatusUpdateEvent(null, List.of(activeFromBinaries(SonarLanguage.CPP))));

    var captor = ArgumentCaptor.forClass(DidChangePluginStatusesParams.class);
    verify(client, times(3)).didChangePluginStatuses(captor.capture());
    assertThat(notificationsFor(captor, SCOPE_1).get(1).getPluginStatuses())
      .extracting(PluginStatusDto::getLanguage, PluginStatusDto::getState)
      .containsExactlyInAnyOrder(
        tuple(Language.JAVA, PluginStateDto.SYNCED),
        tuple(Language.CPP, PluginStateDto.ACTIVE));
  }

  @Test
  void should_keep_an_earlier_download_result_when_a_later_download_finishes() {
    configurationRepository.addOrReplace(new ConfigurationScope(SCOPE_1, null, true, "Scope 1"), new BindingConfiguration(CONNECTION_1, "project1", false));
    var javaDownloading = downloading(SonarLanguage.JAVA);
    var pythonDownloading = downloading(SonarLanguage.PYTHON);
    when(pluginsService.getPluginStatuses(CONNECTION_1)).thenReturn(List.of(javaDownloading, pythonDownloading));

    underTest.onPluginStatusUpdate(new PluginStatusUpdateEvent(CONNECTION_1, List.of(synced(SonarLanguage.JAVA))));
    underTest.onPluginStatusUpdate(new PluginStatusUpdateEvent(CONNECTION_1, List.of(synced(SonarLanguage.PYTHON))));

    var captor = ArgumentCaptor.forClass(DidChangePluginStatusesParams.class);
    verify(client, times(2)).didChangePluginStatuses(captor.capture());
    assertThat(captor.getAllValues().get(1).getPluginStatuses())
      .extracting(PluginStatusDto::getLanguage, PluginStatusDto::getState)
      .containsExactlyInAnyOrder(
        tuple(Language.JAVA, PluginStateDto.SYNCED),
        tuple(Language.PYTHON, PluginStateDto.SYNCED));
  }

  @Test
  void should_keep_a_bound_scope_binaries_result_when_embedded_statuses_are_published() {
    configurationRepository.addOrReplace(new ConfigurationScope(SCOPE_1, null, true, "Scope 1"), new BindingConfiguration(CONNECTION_1, "project1", false));
    configurationRepository.addOrReplace(new ConfigurationScope(SCOPE_2, null, true, "Scope 2"), BindingConfiguration.noBinding());
    var javaDownloading = downloadingFromBinaries(SonarLanguage.JAVA);
    var pythonDownloading = downloadingFromBinaries(SonarLanguage.PYTHON);
    when(pluginsService.getPluginStatuses(CONNECTION_1)).thenReturn(List.of(javaDownloading, pythonDownloading));

    underTest.onPluginStatusUpdate(new PluginStatusUpdateEvent(null, List.of(activeFromBinaries(SonarLanguage.JAVA))));
    underTest.onPluginStatusesChanged(new PluginStatusesChangedEvent(null, List.of()));
    underTest.onPluginStatusUpdate(new PluginStatusUpdateEvent(null, List.of(activeFromBinaries(SonarLanguage.PYTHON))));

    var captor = ArgumentCaptor.forClass(DidChangePluginStatusesParams.class);
    verify(client, times(9)).didChangePluginStatuses(captor.capture());
    var boundNotifications = captor.getAllValues().stream()
      .filter(notification -> SCOPE_1.equals(notification.getConfigScopeId()))
      .toList();
    assertThat(boundNotifications).hasSize(3);
    assertThat(boundNotifications.get(2).getPluginStatuses())
      .extracting(PluginStatusDto::getLanguage, PluginStatusDto::getState)
      .containsExactlyInAnyOrder(
        tuple(Language.JAVA, PluginStateDto.ACTIVE),
        tuple(Language.PYTHON, PluginStateDto.ACTIVE));
  }

  @Test
  void should_drop_a_binaries_result_when_the_connection_publishes_a_new_snapshot() {
    configurationRepository.addOrReplace(new ConfigurationScope(SCOPE_1, null, true, "Scope 1"), new BindingConfiguration(CONNECTION_1, "project1", false));
    var javaDownloading = downloadingFromBinaries(SonarLanguage.JAVA);
    var pythonDownloading = downloadingFromBinaries(SonarLanguage.PYTHON);
    when(pluginsService.getPluginStatuses(CONNECTION_1)).thenReturn(List.of(javaDownloading, pythonDownloading));

    underTest.onPluginStatusUpdate(new PluginStatusUpdateEvent(null, List.of(PluginStatus.failed(SonarLanguage.JAVA))));
    underTest.onPluginStatusesChanged(new PluginStatusesChangedEvent(CONNECTION_1, List.of(javaDownloading, pythonDownloading)));
    underTest.onPluginStatusUpdate(new PluginStatusUpdateEvent(null, List.of(activeFromBinaries(SonarLanguage.PYTHON))));

    var captor = ArgumentCaptor.forClass(DidChangePluginStatusesParams.class);
    verify(client, times(5)).didChangePluginStatuses(captor.capture());
    var boundNotifications = notificationsFor(captor, SCOPE_1);
    assertThat(boundNotifications.get(0).getPluginStatuses())
      .filteredOn(status -> status.getLanguage() == Language.JAVA)
      .singleElement()
      .extracting(PluginStatusDto::getState, PluginStatusDto::getSource)
      .containsExactly(PluginStateDto.FAILED, ArtifactSourceDto.ON_DEMAND);
    assertThat(boundNotifications.get(2).getPluginStatuses())
      .extracting(PluginStatusDto::getLanguage, PluginStatusDto::getState)
      .containsExactlyInAnyOrder(
        tuple(Language.JAVA, PluginStateDto.DOWNLOADING),
        tuple(Language.PYTHON, PluginStateDto.ACTIVE));
  }

  @Test
  void should_keep_the_downloading_source_when_a_failure_update_has_none() {
    configurationRepository.addOrReplace(new ConfigurationScope(SCOPE_1, null, true, "Scope 1"), new BindingConfiguration(CONNECTION_1, "project1", false));
    when(pluginsService.getPluginStatuses(CONNECTION_1)).thenReturn(List.of(downloading(SonarLanguage.JAVA)));

    underTest.onPluginStatusUpdate(new PluginStatusUpdateEvent(CONNECTION_1, List.of(PluginStatus.failed(SonarLanguage.JAVA))));

    var captor = ArgumentCaptor.forClass(DidChangePluginStatusesParams.class);
    verify(client).didChangePluginStatuses(captor.capture());
    assertThat(captor.getValue().getPluginStatuses())
      .singleElement()
      .extracting(PluginStatusDto::getState, PluginStatusDto::getSource)
      .containsExactly(PluginStateDto.FAILED, ArtifactSourceDto.SONARQUBE_SERVER);
  }

  @Test
  void should_drop_remembered_download_results_when_a_new_status_snapshot_is_published() {
    configurationRepository.addOrReplace(new ConfigurationScope(SCOPE_1, null, true, "Scope 1"), new BindingConfiguration(CONNECTION_1, "project1", false));
    var javaDownloading = downloading(SonarLanguage.JAVA);
    var pythonDownloading = downloading(SonarLanguage.PYTHON);
    when(pluginsService.getPluginStatuses(CONNECTION_1)).thenReturn(List.of(javaDownloading, pythonDownloading));

    underTest.onPluginStatusUpdate(new PluginStatusUpdateEvent(CONNECTION_1, List.of(synced(SonarLanguage.JAVA))));
    underTest.onPluginStatusesChanged(new PluginStatusesChangedEvent(CONNECTION_1, List.of(javaDownloading, pythonDownloading)));
    underTest.onPluginStatusUpdate(new PluginStatusUpdateEvent(CONNECTION_1, List.of(synced(SonarLanguage.PYTHON))));

    var captor = ArgumentCaptor.forClass(DidChangePluginStatusesParams.class);
    verify(client, times(3)).didChangePluginStatuses(captor.capture());
    assertThat(captor.getAllValues().get(2).getPluginStatuses())
      .extracting(PluginStatusDto::getLanguage, PluginStatusDto::getState)
      .containsExactlyInAnyOrder(
        tuple(Language.JAVA, PluginStateDto.DOWNLOADING),
        tuple(Language.PYTHON, PluginStateDto.SYNCED));
  }

  @Test
  void should_ignore_companion_only_download_updates() {
    configurationRepository.addOrReplace(new ConfigurationScope(SCOPE_1, null, true, "Scope 1"), BindingConfiguration.noBinding());

    underTest.onPluginStatusUpdate(new PluginStatusUpdateEvent(null,
      List.of(PluginStatus.forCompanion("omnisharp", ArtifactState.FAILED, null, null, null))));

    verify(client, never()).didChangePluginStatuses(any());
  }

  @Test
  void should_notify_standalone_statuses_when_no_scope_is_open() {
    var active = activeFromBinaries(SonarLanguage.CPP);
    when(pluginsService.getCachedPluginStatuses(null)).thenReturn(List.of(active));

    underTest.onPluginStatusUpdate(new PluginStatusUpdateEvent(null, List.of(active)));

    var captor = ArgumentCaptor.forClass(DidChangePluginStatusesParams.class);
    verify(client).didChangePluginStatuses(captor.capture());
    assertThat(captor.getValue().getConfigScopeId()).isNull();
    assertThat(captor.getValue().getPluginStatuses())
      .singleElement()
      .extracting(PluginStatusDto::getLanguage, PluginStatusDto::getState)
      .containsExactly(Language.CPP, PluginStateDto.ACTIVE);
  }

  @Test
  void should_not_load_standalone_plugins_to_build_a_snapshot() {
    when(pluginsService.getCachedPluginStatuses(null)).thenReturn(null);

    underTest.onPluginStatusUpdate(new PluginStatusUpdateEvent(null, List.of(activeFromBinaries(SonarLanguage.CPP))));

    verify(client, never()).didChangePluginStatuses(any());
    verify(pluginsService, never()).getPluginStatuses(null);
  }

  private static DidChangePluginStatusesParams notificationFor(ArgumentCaptor<DidChangePluginStatusesParams> captor, String configScopeId) {
    return notificationsFor(captor, configScopeId).get(0);
  }

  private static List<DidChangePluginStatusesParams> notificationsFor(ArgumentCaptor<DidChangePluginStatusesParams> captor, String configScopeId) {
    return captor.getAllValues().stream()
      .filter(notification -> java.util.Objects.equals(configScopeId, notification.getConfigScopeId()))
      .toList();
  }

  private static PluginStatus downloading(SonarLanguage language) {
    return PluginStatus.forLanguage(language, ArtifactState.DOWNLOADING, ArtifactOrigin.SONARQUBE_SERVER, null, null, null, null);
  }

  private static PluginStatus downloadingFromBinaries(SonarLanguage language) {
    return PluginStatus.forLanguage(language, ArtifactState.DOWNLOADING, ArtifactOrigin.ON_DEMAND, null, null, null, null);
  }

  private static PluginStatus activeFromBinaries(SonarLanguage language) {
    return PluginStatus.forLanguage(language, ArtifactState.ACTIVE, ArtifactOrigin.ON_DEMAND, null, null, null, null);
  }

  private static PluginStatus synced(SonarLanguage language) {
    return PluginStatus.forLanguage(language, ArtifactState.SYNCED, ArtifactOrigin.SONARQUBE_SERVER, null, null, null, null);
  }

  private static PluginStatusDto standaloneStatusDto() {
    return new PluginStatusDto(Language.JAVA, "Java", PluginStateDto.ACTIVE, ArtifactSourceDto.EMBEDDED, null, null, null);
  }

  private static PluginStatusDto connectedStatusDto() {
    return new PluginStatusDto(Language.JAVA, "Java", PluginStateDto.ACTIVE, ArtifactSourceDto.SONARQUBE_SERVER, null, null, "10.1");
  }

}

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

import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Answers;
import org.sonarsource.sonarlint.core.SonarQubeClientManager;
import org.sonarsource.sonarlint.core.commons.Binding;
import org.sonarsource.sonarlint.core.commons.log.SonarLintLogTester;
import org.sonarsource.sonarlint.core.commons.progress.SonarLintCancelMonitor;
import org.sonarsource.sonarlint.core.event.HotspotsSynchronizedEvent;
import org.sonarsource.sonarlint.core.hotspot.HotspotsAvailabilityService;
import org.sonarsource.sonarlint.core.languages.LanguageSupportRepository;
import org.sonarsource.sonarlint.core.serverapi.ServerApi;
import org.sonarsource.sonarlint.core.serverapi.exception.NotFoundException;
import org.sonarsource.sonarlint.core.serverapi.exception.ServerErrorException;
import org.sonarsource.sonarlint.core.serverapi.exception.UnexpectedServerResponseException;
import org.sonarsource.sonarlint.core.serverapi.hotspot.HotspotApi;
import org.sonarsource.sonarlint.core.serverapi.proto.sonarqube.ws.Hotspots;
import org.sonarsource.sonarlint.core.serverconnection.ConnectionStorage;
import org.sonarsource.sonarlint.core.storage.StorageService;
import org.springframework.context.ApplicationEventPublisher;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class HotspotSynchronizationServiceTests {

  @RegisterExtension
  private static final SonarLintLogTester logTester = new SonarLintLogTester();

  private static final String CONNECTION_ID = "connectionId";
  private static final String PROJECT_KEY = "projectKey";
  private static final String BRANCH = "main";
  private static final Binding BINDING = new Binding(CONNECTION_ID, PROJECT_KEY);

  private final SonarLintCancelMonitor cancelMonitor = new SonarLintCancelMonitor();
  private final ServerApi serverApi = mock(ServerApi.class);
  private final HotspotApi hotspotApi = mock(HotspotApi.class);
  private final HotspotsAvailabilityService hotspotsAvailabilityService = mock(HotspotsAvailabilityService.class);
  private final ApplicationEventPublisher eventPublisher = mock(ApplicationEventPublisher.class);
  private final ConnectionStorage connectionStorage = mock(ConnectionStorage.class, Answers.RETURNS_DEEP_STUBS);
  private HotspotSynchronizationService underTest;

  @BeforeEach
  void prepare() {
    var storageService = mock(StorageService.class);
    when(storageService.connection(CONNECTION_ID)).thenReturn(connectionStorage);
    var languageSupportRepository = mock(LanguageSupportRepository.class);
    when(languageSupportRepository.getEnabledLanguagesInConnectedMode()).thenReturn(Set.of());
    var sonarQubeClientManager = mock(SonarQubeClientManager.class);
    doAnswer(invocation -> {
      invocation.<Consumer<ServerApi>>getArgument(1).accept(serverApi);
      return null;
    }).when(sonarQubeClientManager).withActiveClient(anyString(), any());
    when(serverApi.hotspot()).thenReturn(hotspotApi);
    underTest = new HotspotSynchronizationService(storageService, languageSupportRepository, sonarQubeClientManager, hotspotsAvailabilityService, eventPublisher);
  }

  static Stream<Arguments> toleratedErrors() {
    return Stream.of(
      Arguments.of(new NotFoundException("404")),
      Arguments.of(new UnexpectedServerResponseException("410", 410)));
  }

  static Stream<Arguments> propagatedErrors() {
    return Stream.of(
      Arguments.of(new UnexpectedServerResponseException("400", 400)),
      Arguments.of(new UnexpectedServerResponseException("unknown status")),
      Arguments.of(new ServerErrorException("500")));
  }

  @ParameterizedTest
  @MethodSource("toleratedErrors")
  void it_should_skip_incremental_hotspot_sync_when_the_hotspot_api_is_gone(RuntimeException error) {
    failIncrementalSync(error);

    assertThatCode(() -> underTest.syncServerHotspotsForProject(serverApi, CONNECTION_ID, PROJECT_KEY, BRANCH, cancelMonitor)).doesNotThrowAnyException();
    verify(hotspotsAvailabilityService).onHotspotApiMissing(CONNECTION_ID);
  }

  @Test
  void it_should_report_the_hotspot_api_as_found_after_a_successful_incremental_sync() {
    when(hotspotApi.supportHotspotsPull()).thenReturn(true);
    when(hotspotApi.pullHotspots(anyString(), anyString(), any(), any(), any()))
      .thenReturn(new HotspotApi.HotspotsPullResult(Hotspots.HotspotPullQueryTimestamp.newBuilder().setQueryTimestamp(1).build(), List.of()));

    underTest.syncServerHotspotsForProject(serverApi, CONNECTION_ID, PROJECT_KEY, BRANCH, cancelMonitor);

    verify(hotspotsAvailabilityService).onHotspotApiFound(CONNECTION_ID);
  }

  @Test
  void it_should_publish_an_event_after_a_successful_incremental_sync() {
    when(connectionStorage.project(PROJECT_KEY).findings().hasHotspots(BRANCH)).thenReturn(true);
    when(hotspotApi.supportHotspotsPull()).thenReturn(true);
    when(hotspotApi.pullHotspots(anyString(), anyString(), any(), any(), any()))
      .thenReturn(new HotspotApi.HotspotsPullResult(Hotspots.HotspotPullQueryTimestamp.newBuilder().setQueryTimestamp(1).build(), List.of()));

    underTest.syncServerHotspotsForProject(serverApi, CONNECTION_ID, PROJECT_KEY, BRANCH, cancelMonitor);

    var inOrder = inOrder(hotspotsAvailabilityService, eventPublisher);
    inOrder.verify(hotspotsAvailabilityService).onHotspotApiFound(CONNECTION_ID);
    inOrder.verify(eventPublisher).publishEvent(new HotspotsSynchronizedEvent(CONNECTION_ID, PROJECT_KEY, BRANCH, true));
  }

  @Test
  void it_should_publish_whether_the_branch_has_hotspots_after_a_successful_incremental_sync() {
    when(hotspotApi.supportHotspotsPull()).thenReturn(true);
    when(hotspotApi.pullHotspots(anyString(), anyString(), any(), any(), any()))
      .thenReturn(new HotspotApi.HotspotsPullResult(Hotspots.HotspotPullQueryTimestamp.newBuilder().setQueryTimestamp(1).build(), List.of()));
    when(connectionStorage.project(PROJECT_KEY).findings().hasHotspots(BRANCH)).thenReturn(false);

    underTest.syncServerHotspotsForProject(serverApi, CONNECTION_ID, PROJECT_KEY, BRANCH, cancelMonitor);

    verify(eventPublisher).publishEvent(new HotspotsSynchronizedEvent(CONNECTION_ID, PROJECT_KEY, BRANCH, false));
  }

  @Test
  void it_should_not_publish_an_event_when_the_server_does_not_support_the_incremental_sync() {
    when(hotspotApi.supportHotspotsPull()).thenReturn(false);

    underTest.syncServerHotspotsForProject(serverApi, CONNECTION_ID, PROJECT_KEY, BRANCH, cancelMonitor);

    verify(eventPublisher, never()).publishEvent(any(HotspotsSynchronizedEvent.class));
  }

  @ParameterizedTest
  @MethodSource("toleratedErrors")
  void it_should_not_publish_an_event_when_the_hotspot_api_is_gone(RuntimeException error) {
    failIncrementalSync(error);

    underTest.syncServerHotspotsForProject(serverApi, CONNECTION_ID, PROJECT_KEY, BRANCH, cancelMonitor);

    verify(eventPublisher, never()).publishEvent(any(HotspotsSynchronizedEvent.class));
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void it_should_publish_an_event_after_a_successful_project_fetch_only_on_sonarqube_server(boolean supportsPull) {
    when(hotspotApi.supportHotspotsPull()).thenReturn(supportsPull);
    when(connectionStorage.project(PROJECT_KEY).findings().hasHotspots(BRANCH)).thenReturn(true);

    underTest.fetchProjectHotspots(BINDING, BRANCH, cancelMonitor);

    verify(eventPublisher, supportsPull ? times(1) : never()).publishEvent(any(HotspotsSynchronizedEvent.class));
  }

  @ParameterizedTest
  @MethodSource("toleratedErrors")
  void it_should_not_publish_an_event_when_the_hotspot_api_is_gone_during_a_project_fetch(RuntimeException error) {
    failProjectFetch(error);
    when(hotspotApi.supportHotspotsPull()).thenReturn(true);

    underTest.fetchProjectHotspots(BINDING, BRANCH, cancelMonitor);

    verify(eventPublisher, never()).publishEvent(any(HotspotsSynchronizedEvent.class));
  }

  @Test
  void it_should_not_report_the_hotspot_api_as_found_when_the_client_of_the_connection_is_not_active() {
    var inactiveClientManager = mock(SonarQubeClientManager.class);
    var service = new HotspotSynchronizationService(mock(StorageService.class), mock(LanguageSupportRepository.class), inactiveClientManager, hotspotsAvailabilityService, mock(ApplicationEventPublisher.class));

    service.fetchProjectHotspots(BINDING, BRANCH, cancelMonitor);

    verify(hotspotsAvailabilityService, never()).onHotspotApiFound(CONNECTION_ID);
  }

  @Test
  void it_should_report_the_hotspot_api_as_found_after_a_successful_hotspots_fetch() {
    underTest.fetchProjectHotspots(BINDING, BRANCH, cancelMonitor);

    verify(hotspotsAvailabilityService).onHotspotApiFound(CONNECTION_ID);
    verify(hotspotsAvailabilityService, never()).onHotspotApiMissing(CONNECTION_ID);
  }

  @Test
  void it_should_report_the_hotspot_api_as_found_after_a_successful_file_hotspots_fetch() {
    underTest.fetchFileHotspots(BINDING, BRANCH, Path.of("file/path"), cancelMonitor);

    verify(hotspotsAvailabilityService).onHotspotApiFound(CONNECTION_ID);
    verify(hotspotsAvailabilityService, never()).onHotspotApiMissing(CONNECTION_ID);
  }

  @Test
  void it_should_not_report_the_hotspot_api_as_found_when_no_file_hotspots_are_requested_because_the_server_pulls_them() {
    when(hotspotApi.supportHotspotsPull()).thenReturn(true);

    underTest.fetchFileHotspots(BINDING, BRANCH, Path.of("file/path"), cancelMonitor);

    verify(hotspotApi, never()).getFromFile(anyString(), any(), anyString(), any());
    verify(hotspotsAvailabilityService, never()).onHotspotApiFound(CONNECTION_ID);
  }

  @ParameterizedTest
  @MethodSource("toleratedErrors")
  void it_should_skip_project_hotspots_fetch_when_the_hotspot_api_is_gone(RuntimeException error) {
    failProjectFetch(error);

    assertThatCode(() -> underTest.fetchProjectHotspots(BINDING, BRANCH, cancelMonitor)).doesNotThrowAnyException();
    verify(hotspotsAvailabilityService).onHotspotApiMissing(CONNECTION_ID);
  }

  @ParameterizedTest
  @MethodSource("toleratedErrors")
  void it_should_skip_file_hotspots_fetch_when_the_hotspot_api_is_gone(RuntimeException error) {
    failFileFetch(error);

    assertThatCode(() -> underTest.fetchFileHotspots(BINDING, BRANCH, Path.of("file/path"), cancelMonitor)).doesNotThrowAnyException();
    verify(hotspotsAvailabilityService).onHotspotApiMissing(CONNECTION_ID);
  }

  @ParameterizedTest
  @MethodSource("propagatedErrors")
  void it_should_propagate_other_errors_during_incremental_hotspot_sync(RuntimeException error) {
    failIncrementalSync(error);

    assertThatThrownBy(() -> underTest.syncServerHotspotsForProject(serverApi, CONNECTION_ID, PROJECT_KEY, BRANCH, cancelMonitor)).isSameAs(error);
  }

  @ParameterizedTest
  @MethodSource("propagatedErrors")
  void it_should_propagate_other_errors_when_fetching_project_hotspots(RuntimeException error) {
    failProjectFetch(error);

    assertThatThrownBy(() -> underTest.fetchProjectHotspots(BINDING, BRANCH, cancelMonitor)).isSameAs(error);
  }

  @ParameterizedTest
  @MethodSource("propagatedErrors")
  void it_should_propagate_other_errors_when_fetching_file_hotspots(RuntimeException error) {
    failFileFetch(error);

    assertThatThrownBy(() -> underTest.fetchFileHotspots(BINDING, BRANCH, Path.of("file/path"), cancelMonitor)).isSameAs(error);
  }

  private void failIncrementalSync(RuntimeException error) {
    when(hotspotApi.supportHotspotsPull()).thenReturn(true);
    when(hotspotApi.pullHotspots(anyString(), anyString(), any(), any(), any())).thenThrow(error);
  }

  private void failProjectFetch(RuntimeException error) {
    when(hotspotApi.getAll(anyString(), anyString(), any())).thenThrow(error);
  }

  private void failFileFetch(RuntimeException error) {
    when(hotspotApi.supportHotspotsPull()).thenReturn(false);
    when(hotspotApi.getFromFile(anyString(), any(), anyString(), any())).thenThrow(error);
  }
}

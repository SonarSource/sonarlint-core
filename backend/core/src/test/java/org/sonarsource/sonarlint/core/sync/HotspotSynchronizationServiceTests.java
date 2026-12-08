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
import org.mockito.Answers;
import org.sonarsource.sonarlint.core.SonarQubeClientManager;
import org.sonarsource.sonarlint.core.commons.Binding;
import org.sonarsource.sonarlint.core.commons.log.SonarLintLogTester;
import org.sonarsource.sonarlint.core.commons.progress.SonarLintCancelMonitor;
import org.sonarsource.sonarlint.core.languages.LanguageSupportRepository;
import org.sonarsource.sonarlint.core.serverapi.ServerApi;
import org.sonarsource.sonarlint.core.serverapi.exception.NotFoundException;
import org.sonarsource.sonarlint.core.serverapi.exception.ServerErrorException;
import org.sonarsource.sonarlint.core.serverapi.exception.UnexpectedServerResponseException;
import org.sonarsource.sonarlint.core.serverapi.hotspot.HotspotApi;
import org.sonarsource.sonarlint.core.serverapi.hotspot.HotspotApi.HotspotsPullResult;
import org.sonarsource.sonarlint.core.serverapi.proto.sonarqube.ws.Hotspots;
import org.sonarsource.sonarlint.core.serverconnection.ConnectionStorage;
import org.sonarsource.sonarlint.core.storage.StorageService;
import org.springframework.context.ApplicationEventPublisher;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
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
  private SonarQubeClientManager sonarQubeClientManager;
  private ApplicationEventPublisher eventPublisher;
  private HotspotSynchronizationService underTest;

  @BeforeEach
  void prepare() {
    var storageService = mock(StorageService.class);
    var connectionStorage = mock(ConnectionStorage.class, Answers.RETURNS_DEEP_STUBS);
    when(storageService.connection(CONNECTION_ID)).thenReturn(connectionStorage);
    var languageSupportRepository = mock(LanguageSupportRepository.class);
    when(languageSupportRepository.getEnabledLanguagesInConnectedMode()).thenReturn(Set.of());
    sonarQubeClientManager = mock(SonarQubeClientManager.class);
    doAnswer(invocation -> {
      invocation.<Consumer<ServerApi>>getArgument(1).accept(serverApi);
      return null;
    }).when(sonarQubeClientManager).withActiveClient(anyString(), any());
    when(serverApi.hotspot()).thenReturn(hotspotApi);
    eventPublisher = mock(ApplicationEventPublisher.class);
    underTest = new HotspotSynchronizationService(storageService, languageSupportRepository, sonarQubeClientManager, eventPublisher);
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
    verify(eventPublisher).publishEvent(new HotspotApiAvailabilityObservedEvent(CONNECTION_ID, false));
  }

  @ParameterizedTest
  @MethodSource("toleratedErrors")
  void it_should_skip_project_hotspots_fetch_when_the_hotspot_api_is_gone(RuntimeException error) {
    failProjectFetch(error);

    assertThatCode(() -> underTest.fetchProjectHotspots(BINDING, BRANCH, cancelMonitor)).doesNotThrowAnyException();
    verify(eventPublisher).publishEvent(new HotspotApiAvailabilityObservedEvent(CONNECTION_ID, false));
  }

  @ParameterizedTest
  @MethodSource("toleratedErrors")
  void it_should_skip_file_hotspots_fetch_when_the_hotspot_api_is_gone(RuntimeException error) {
    failFileFetch(error);

    assertThatCode(() -> underTest.fetchFileHotspots(BINDING, BRANCH, Path.of("file/path"), cancelMonitor)).doesNotThrowAnyException();
    verify(eventPublisher).publishEvent(new HotspotApiAvailabilityObservedEvent(CONNECTION_ID, false));
  }

  @ParameterizedTest
  @MethodSource("propagatedErrors")
  void it_should_propagate_other_errors_during_incremental_hotspot_sync(RuntimeException error) {
    failIncrementalSync(error);

    assertThatThrownBy(() -> underTest.syncServerHotspotsForProject(serverApi, CONNECTION_ID, PROJECT_KEY, BRANCH, cancelMonitor)).isSameAs(error);
    verifyNoInteractions(eventPublisher);
  }

  @ParameterizedTest
  @MethodSource("propagatedErrors")
  void it_should_propagate_other_errors_when_fetching_project_hotspots(RuntimeException error) {
    failProjectFetch(error);

    assertThatThrownBy(() -> underTest.fetchProjectHotspots(BINDING, BRANCH, cancelMonitor)).isSameAs(error);
    verifyNoInteractions(eventPublisher);
  }

  @ParameterizedTest
  @MethodSource("propagatedErrors")
  void it_should_propagate_other_errors_when_fetching_file_hotspots(RuntimeException error) {
    failFileFetch(error);

    assertThatThrownBy(() -> underTest.fetchFileHotspots(BINDING, BRANCH, Path.of("file/path"), cancelMonitor)).isSameAs(error);
    verifyNoInteractions(eventPublisher);
  }

  @Test
  void it_should_publish_available_on_successful_incremental_sync() {
    when(hotspotApi.supportHotspotsPull()).thenReturn(true);
    when(hotspotApi.pullHotspots(anyString(), anyString(), any(), any(), any()))
      .thenReturn(new HotspotsPullResult(Hotspots.HotspotPullQueryTimestamp.newBuilder().setQueryTimestamp(123L).build(), List.of()));

    underTest.syncServerHotspotsForProject(serverApi, CONNECTION_ID, PROJECT_KEY, BRANCH, cancelMonitor);

    verify(eventPublisher).publishEvent(new HotspotApiAvailabilityObservedEvent(CONNECTION_ID, true));
  }

  @Test
  void it_should_publish_available_on_successful_project_hotspots_fetch() {
    when(hotspotApi.getAll(anyString(), anyString(), any())).thenReturn(List.of());

    underTest.fetchProjectHotspots(BINDING, BRANCH, cancelMonitor);

    verify(eventPublisher).publishEvent(new HotspotApiAvailabilityObservedEvent(CONNECTION_ID, true));
  }

  @Test
  void it_should_publish_available_on_successful_file_hotspots_fetch_when_pull_not_supported() {
    when(hotspotApi.supportHotspotsPull()).thenReturn(false);
    when(hotspotApi.getFromFile(anyString(), any(), anyString(), any())).thenReturn(List.of());

    underTest.fetchFileHotspots(BINDING, BRANCH, Path.of("file/path"), cancelMonitor);

    verify(eventPublisher).publishEvent(new HotspotApiAvailabilityObservedEvent(CONNECTION_ID, true));
  }

  @Test
  void it_should_not_publish_event_on_file_hotspots_fetch_when_pull_is_supported() {
    when(hotspotApi.supportHotspotsPull()).thenReturn(true);

    underTest.fetchFileHotspots(BINDING, BRANCH, Path.of("file/path"), cancelMonitor);

    verifyNoInteractions(eventPublisher);
  }

  @Test
  void it_should_not_publish_event_when_client_is_inactive() {
    doAnswer(invocation -> null).when(sonarQubeClientManager).withActiveClient(anyString(), any());

    underTest.fetchProjectHotspots(BINDING, BRANCH, cancelMonitor);
    underTest.fetchFileHotspots(BINDING, BRANCH, Path.of("file/path"), cancelMonitor);

    verifyNoInteractions(eventPublisher);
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

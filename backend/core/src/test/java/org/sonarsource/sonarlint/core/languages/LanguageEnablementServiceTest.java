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
package org.sonarsource.sonarlint.core.languages;

import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.sonarsource.sonarlint.core.commons.api.SonarLanguage;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.InitializeParams;
import org.sonarsource.sonarlint.core.rpc.protocol.common.Language;
import org.springframework.context.ApplicationEventPublisher;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.after;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class LanguageEnablementServiceTest {

  private final ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
  private LanguageEnablementService service;

  @AfterEach
  void tearDown() {
    if (service != null) {
      service.shutdown();
    }
  }

  @Test
  void null_selection_enables_every_supported_language() {
    var repository = repository(Set.of());
    service = new LanguageEnablementService(repository, publisher);

    service.setStandaloneEnabledLanguages(null);

    assertThat(repository.getEnabledLanguagesInStandaloneMode()).containsExactly(SonarLanguage.JAVA);
    assertThat(repository.getEnabledLanguagesInConnectedMode()).containsExactlyInAnyOrder(SonarLanguage.JAVA, SonarLanguage.C);
    verify(publisher, timeout(5000)).publishEvent(new StandaloneEnabledLanguagesChangedEvent(Set.of(SonarLanguage.JAVA)));
    verifyNoMoreInteractions(publisher);
  }

  @Test
  void should_not_publish_when_the_selection_does_not_change() {
    service = new LanguageEnablementService(repository(null), publisher);

    service.setStandaloneEnabledLanguages(Set.of(Language.JAVA, Language.C));

    verify(publisher, after(200).never()).publishEvent(any(Object.class));
  }

  @Test
  void should_publish_off_the_calling_thread() throws Exception {
    var callingThread = Thread.currentThread();
    var publishingThread = new CompletableFuture<Thread>();
    doAnswer(invocation -> publishingThread.complete(Thread.currentThread())).when(publisher).publishEvent(any(Object.class));
    service = new LanguageEnablementService(repository(null), publisher);

    service.setStandaloneEnabledLanguages(Set.of());

    assertThat(publishingThread.get(5, TimeUnit.SECONDS)).isNotSameAs(callingThread);
    verify(publisher).publishEvent(new StandaloneEnabledLanguagesChangedEvent(Set.of()));
  }

  @Test
  void should_keep_publishing_after_a_listener_fails() {
    doAnswer(invocation -> {
      throw new IllegalStateException("listener failed");
    }).doNothing().when(publisher).publishEvent(any(Object.class));
    service = new LanguageEnablementService(repository(null), publisher);

    service.setStandaloneEnabledLanguages(Set.of());
    service.setStandaloneEnabledLanguages(null);

    verify(publisher, timeout(5000)).publishEvent(new StandaloneEnabledLanguagesChangedEvent(Set.of(SonarLanguage.JAVA)));
  }

  private static LanguageSupportRepository repository(Set<Language> enabled) {
    var params = mock(InitializeParams.class);
    when(params.getSupportedLanguagesInStandaloneMode()).thenReturn(Set.of(Language.JAVA));
    when(params.getExtraSupportedLanguagesInConnectedMode()).thenReturn(Set.of(Language.C));
    when(params.getStandaloneEnabledLanguages()).thenReturn(enabled);
    return new LanguageSupportRepository(params);
  }
}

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
import org.junit.jupiter.api.Test;
import org.sonarsource.sonarlint.core.commons.api.SonarLanguage;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.InitializeParams;
import org.sonarsource.sonarlint.core.rpc.protocol.common.Language;
import org.sonarsource.sonarlint.core.sync.PluginsSynchronizedEvent;
import org.springframework.context.ApplicationEventPublisher;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class LanguageEnablementServiceTest {

  @Test
  void null_selection_enables_every_supported_language() {
    var params = mock(InitializeParams.class);
    when(params.getSupportedLanguagesInStandaloneMode()).thenReturn(Set.of(Language.JAVA));
    when(params.getExtraSupportedLanguagesInConnectedMode()).thenReturn(Set.of(Language.C));
    when(params.getEnabledLanguages()).thenReturn(Set.of());
    var repository = new LanguageSupportRepository(params);
    var publisher = mock(ApplicationEventPublisher.class);
    var service = new LanguageEnablementService(repository, publisher);

    service.setEnabledLanguages(null);

    assertThat(repository.getEnabledLanguagesInStandaloneMode()).containsExactly(SonarLanguage.JAVA);
    assertThat(repository.getEnabledLanguagesInConnectedMode()).containsExactlyInAnyOrder(SonarLanguage.JAVA, SonarLanguage.C);
    verify(publisher).publishEvent(new PluginsSynchronizedEvent(null));
    verifyNoMoreInteractions(publisher);
  }
}

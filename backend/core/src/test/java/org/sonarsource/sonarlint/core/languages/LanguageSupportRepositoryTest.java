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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class LanguageSupportRepositoryTest {

  @Test
  void missing_selection_enables_the_whole_catalog() {
    var repository = repository(null);

    assertThat(repository.getEnabledLanguagesInStandaloneMode()).containsExactlyInAnyOrder(SonarLanguage.JAVA, SonarLanguage.PYTHON);
    assertThat(repository.getEnabledLanguagesInConnectedMode()).containsExactly(SonarLanguage.C, SonarLanguage.JAVA, SonarLanguage.PYTHON);
    assertThat(repository.isSupportedOnlyInConnectedMode(SonarLanguage.C)).isTrue();
    assertThat(repository.isSupportedOnlyInConnectedMode(SonarLanguage.JAVA)).isFalse();
  }

  @Test
  void selection_applies_to_standalone_mode_only() {
    var repository = repository(Set.of(Language.JAVA, Language.GO));

    assertThat(repository.getEnabledLanguagesInStandaloneMode()).containsExactly(SonarLanguage.JAVA);
    assertThat(repository.getEnabledLanguagesInConnectedMode()).containsExactly(SonarLanguage.C, SonarLanguage.JAVA, SonarLanguage.PYTHON);
    assertThat(repository.setStandaloneEnabledLanguages(Set.of(SonarLanguage.PYTHON, SonarLanguage.C, SonarLanguage.GO))).isTrue();
    assertThat(repository.setStandaloneEnabledLanguages(Set.of(SonarLanguage.PYTHON, SonarLanguage.C))).isFalse();
    assertThat(repository.getEnabledLanguagesInStandaloneMode()).containsExactly(SonarLanguage.PYTHON);
    assertThat(repository.getEnabledLanguagesInConnectedMode()).containsExactly(SonarLanguage.C, SonarLanguage.JAVA, SonarLanguage.PYTHON);
  }

  @Test
  void null_selection_enables_the_whole_standalone_catalog_again() {
    var repository = repository(Set.of());

    assertThat(repository.getEnabledLanguagesInStandaloneMode()).isEmpty();
    assertThat(repository.setStandaloneEnabledLanguages(null)).isTrue();
    assertThat(repository.getEnabledLanguagesInStandaloneMode()).containsExactly(SonarLanguage.JAVA, SonarLanguage.PYTHON);
    assertThat(repository.setStandaloneEnabledLanguages(null)).isFalse();
  }

  @Test
  void returned_sets_are_read_only_and_ordered() {
    var repository = repository(null);

    assertThat(repository.getSupportedLanguagesInStandaloneMode()).containsExactly(SonarLanguage.JAVA, SonarLanguage.PYTHON);
    var supported = repository.getSupportedLanguagesInStandaloneMode();
    var enabledInStandalone = repository.getEnabledLanguagesInStandaloneMode();
    var enabledInConnected = repository.getEnabledLanguagesInConnectedMode();
    assertThatThrownBy(() -> supported.add(SonarLanguage.GO)).isInstanceOf(UnsupportedOperationException.class);
    assertThatThrownBy(enabledInStandalone::clear).isInstanceOf(UnsupportedOperationException.class);
    assertThatThrownBy(enabledInConnected::clear).isInstanceOf(UnsupportedOperationException.class);
  }

  @Test
  void taint_vulnerabilities_follow_the_connected_catalog() {
    assertThat(repository(Set.of()).areTaintVulnerabilitiesSupported()).isTrue();
  }

  @Test
  void lists_the_standalone_languages_the_user_did_not_enable() {
    var repository = repository(Set.of(Language.JAVA));

    var notEnabled = repository.getStandaloneLanguagesNotEnabled();

    assertThat(notEnabled).containsExactly(SonarLanguage.PYTHON);
    notEnabled.clear();
    assertThat(repository.getStandaloneLanguagesNotEnabled()).containsExactly(SonarLanguage.PYTHON);
  }

  private static LanguageSupportRepository repository(Set<Language> enabled) {
    var params = mock(InitializeParams.class);
    when(params.getSupportedLanguagesInStandaloneMode()).thenReturn(Set.of(Language.JAVA, Language.PYTHON));
    when(params.getExtraSupportedLanguagesInConnectedMode()).thenReturn(Set.of(Language.C));
    when(params.getStandaloneEnabledLanguages()).thenReturn(enabled);
    return new LanguageSupportRepository(params);
  }
}

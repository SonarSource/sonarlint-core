/*
 * SonarLint Core - Commons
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
package org.sonarsource.sonarlint.core.commons.api;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class SonarLanguageTests {

  @Test
  void should_find_the_language_of_a_file_from_its_extension() {
    assertThat(SonarLanguage.forFileName("Foo.java")).contains(SonarLanguage.JAVA);
    assertThat(SonarLanguage.forFileName("src/main/Foo.JAVA")).contains(SonarLanguage.JAVA);
    assertThat(SonarLanguage.forFileName("index.php")).contains(SonarLanguage.PHP);
    assertThat(SonarLanguage.forFileName("lib.c++")).contains(SonarLanguage.CPP);
    assertThat(SonarLanguage.forFileName("config.yaml")).contains(SonarLanguage.YAML);
  }

  @Test
  void should_not_find_a_language_without_a_known_extension() {
    assertThat(SonarLanguage.forFileName("Dockerfile")).isEmpty();
    assertThat(SonarLanguage.forFileName("notes.unknown")).isEmpty();
    assertThat(SonarLanguage.forFileName("")).isEmpty();
  }

  @Test
  void every_default_suffix_maps_to_its_language() {
    for (var language : SonarLanguage.values()) {
      for (var suffix : language.getDefaultFileSuffixes()) {
        var extension = suffix.startsWith(".") ? suffix : ("." + suffix);
        assertThat(SonarLanguage.forFileName("file" + extension)).as(suffix).contains(language);
      }
    }
  }
}

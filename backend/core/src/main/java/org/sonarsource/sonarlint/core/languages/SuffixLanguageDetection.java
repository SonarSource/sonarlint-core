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

import java.util.Collection;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Set;
import org.sonarsource.sonarlint.core.commons.api.SonarLanguage;

/**
 * Matches file names against the default suffixes of each {@link SonarLanguage}.
 * This is enough to suggest a language before an analysis has detected it.
 */
public final class SuffixLanguageDetection {

  private SuffixLanguageDetection() {
  }

  public static Set<SonarLanguage> detect(Collection<String> fileNames) {
    var detected = EnumSet.noneOf(SonarLanguage.class);
    for (var fileName : fileNames) {
      if (fileName == null || fileName.isBlank()) {
        continue;
      }
      var lowerName = fileName.toLowerCase(Locale.ROOT);
      for (var language : SonarLanguage.values()) {
        if (matches(lowerName, language)) {
          detected.add(language);
        }
      }
    }
    return detected;
  }

  public static String fileName(String path) {
    var separator = Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\'));
    return separator < 0 ? path : path.substring(separator + 1);
  }

  private static boolean matches(String lowerFileName, SonarLanguage language) {
    for (var suffix : language.getDefaultFileSuffixes()) {
      if (suffix == null || suffix.isBlank()) {
        continue;
      }
      var normalized = suffix.startsWith(".") ? suffix.toLowerCase(Locale.ROOT) : ("." + suffix.toLowerCase(Locale.ROOT));
      if (lowerFileName.endsWith(normalized)) {
        return true;
      }
    }
    return false;
  }
}

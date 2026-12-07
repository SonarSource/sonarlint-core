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
import java.util.List;
import java.util.Set;
import org.sonarsource.sonarlint.core.commons.api.SonarLanguage;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.InitializeParams;
import org.sonarsource.sonarlint.core.rpc.protocol.common.Language;

/**
 * Distinguishes the IDE catalog from the user selection.
 * <p>
 * Supported languages are what the IDE can analyze. Enabled languages are the subset the user asked for in standalone
 * mode. Connected mode ignores that selection and keeps the whole catalog, so every supported analyzer is downloaded
 * from the server. A missing user selection enables every standalone language.
 */
public class LanguageSupportRepository {
  private static final EnumSet<SonarLanguage> LANGUAGES_RAISING_TAINT_VULNERABILITIES = EnumSet.of(SonarLanguage.CS, SonarLanguage.JAVA, SonarLanguage.JS, SonarLanguage.TS,
    SonarLanguage.PHP, SonarLanguage.PYTHON);
  private final EnumSet<SonarLanguage> supportedLanguagesInStandaloneMode;
  private final EnumSet<SonarLanguage> extraSupportedLanguagesInConnectedMode;
  private final EnumSet<SonarLanguage> supportedLanguagesInConnectedMode;
  private final EnumSet<SonarLanguage> enabledLanguages;

  public LanguageSupportRepository(InitializeParams params) {
    this.supportedLanguagesInStandaloneMode = toEnumSet(adaptLanguage(params.getSupportedLanguagesInStandaloneMode()), SonarLanguage.class);
    this.extraSupportedLanguagesInConnectedMode = toEnumSet(adaptLanguage(params.getExtraSupportedLanguagesInConnectedMode()), SonarLanguage.class);
    this.supportedLanguagesInConnectedMode = EnumSet.noneOf(SonarLanguage.class);
    this.supportedLanguagesInConnectedMode.addAll(supportedLanguagesInStandaloneMode);
    this.supportedLanguagesInConnectedMode.addAll(extraSupportedLanguagesInConnectedMode);
    this.enabledLanguages = EnumSet.noneOf(SonarLanguage.class);
    var requested = params.getEnabledLanguages();
    if (requested == null) {
      this.enabledLanguages.addAll(supportedLanguagesInStandaloneMode);
    } else {
      this.enabledLanguages.addAll(adaptLanguage(requested));
      this.enabledLanguages.retainAll(supportedLanguagesInStandaloneMode);
    }
  }

  private static List<SonarLanguage> adaptLanguage(Set<Language> languagesDto) {
    return languagesDto.stream().map(e -> SonarLanguage.valueOf(e.name())).toList();
  }

  private static <T extends Enum<T>> EnumSet<T> toEnumSet(Collection<T> collection, Class<T> clazz) {
    return collection.isEmpty() ? EnumSet.noneOf(clazz) : EnumSet.copyOf(collection);
  }

  public synchronized Set<SonarLanguage> getSupportedLanguagesInStandaloneMode() {
    return Set.copyOf(supportedLanguagesInStandaloneMode);
  }

  public synchronized Set<SonarLanguage> getSupportedLanguagesInConnectedMode() {
    return Set.copyOf(supportedLanguagesInConnectedMode);
  }

  /**
   * Languages the user enabled that this IDE can analyze in standalone mode.
   */
  public synchronized Set<SonarLanguage> getEnabledLanguagesInStandaloneMode() {
    return intersect(supportedLanguagesInStandaloneMode, enabledLanguages);
  }

  /**
   * Languages this IDE can analyze when a scope is bound. The user selection does not apply: connected mode downloads
   * every supported analyzer from the server.
   */
  public synchronized Set<SonarLanguage> getEnabledLanguagesInConnectedMode() {
    // EnumSet iteration order is the language declaration order. Server query strings are built from that order.
    var copy = EnumSet.noneOf(SonarLanguage.class);
    copy.addAll(supportedLanguagesInConnectedMode);
    return copy;
  }

  public synchronized boolean setEnabledLanguages(Set<SonarLanguage> requested) {
    var next = EnumSet.noneOf(SonarLanguage.class);
    next.addAll(requested);
    next.retainAll(supportedLanguagesInStandaloneMode);
    if (next.equals(enabledLanguages)) {
      return false;
    }
    enabledLanguages.clear();
    enabledLanguages.addAll(next);
    return true;
  }

  public synchronized boolean areTaintVulnerabilitiesSupported() {
    var intersection = EnumSet.copyOf(LANGUAGES_RAISING_TAINT_VULNERABILITIES);
    intersection.retainAll(supportedLanguagesInConnectedMode);
    return !intersection.isEmpty();
  }

  /**
   * The IDE can analyze this language only after a scope is bound.
   */
  public synchronized boolean isSupportedOnlyInConnectedMode(SonarLanguage language) {
    return extraSupportedLanguagesInConnectedMode.contains(language) && !supportedLanguagesInStandaloneMode.contains(language);
  }

  private static Set<SonarLanguage> intersect(Set<SonarLanguage> supported, Set<SonarLanguage> enabled) {
    var effective = EnumSet.noneOf(SonarLanguage.class);
    effective.addAll(supported);
    effective.retainAll(enabled);
    return effective;
  }
}

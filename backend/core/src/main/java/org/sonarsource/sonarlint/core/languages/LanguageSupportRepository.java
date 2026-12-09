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
import java.util.Collections;
import java.util.EnumSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import javax.annotation.Nullable;
import org.sonarsource.sonarlint.core.commons.api.SonarLanguage;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.initialize.InitializeParams;
import org.sonarsource.sonarlint.core.rpc.protocol.common.Language;

/**
 * Distinguishes the IDE catalog from the user selection.
 * <p>
 * Supported languages are what the IDE can analyze. Enabled languages are the subset the user asked for in standalone
 * mode. Connected mode ignores that selection and keeps the whole catalog, so every supported analyzer is downloaded
 * from the server. A missing user selection enables every standalone language.
 * <p>
 * Returned sets iterate in language declaration order. They are unmodifiable, except the new set built by
 * {@link #getStandaloneLanguagesNotEnabled()}. Reads do not lock: the supported sets never change, and the enabled set is
 * replaced as a whole.
 */
public class LanguageSupportRepository {
  private static final Set<SonarLanguage> LANGUAGES_RAISING_TAINT_VULNERABILITIES = EnumSet.of(SonarLanguage.CS, SonarLanguage.JAVA, SonarLanguage.JS, SonarLanguage.TS,
    SonarLanguage.PHP, SonarLanguage.PYTHON);
  private final Set<SonarLanguage> supportedLanguagesInStandaloneMode;
  private final Set<SonarLanguage> extraSupportedLanguagesInConnectedMode;
  private final Set<SonarLanguage> supportedLanguagesInConnectedMode;
  private final AtomicReference<Set<SonarLanguage>> enabledLanguages;

  public LanguageSupportRepository(InitializeParams params) {
    this.supportedLanguagesInStandaloneMode = Collections.unmodifiableSet(toSonarLanguages(params.getSupportedLanguagesInStandaloneMode()));
    this.extraSupportedLanguagesInConnectedMode = Collections.unmodifiableSet(toSonarLanguages(params.getExtraSupportedLanguagesInConnectedMode()));
    var connected = EnumSet.noneOf(SonarLanguage.class);
    connected.addAll(supportedLanguagesInStandaloneMode);
    connected.addAll(extraSupportedLanguagesInConnectedMode);
    this.supportedLanguagesInConnectedMode = Collections.unmodifiableSet(connected);
    var requested = params.getStandaloneEnabledLanguages();
    this.enabledLanguages = new AtomicReference<>(restrictToStandaloneCatalog(requested == null ? null : toSonarLanguages(requested)));
  }

  private static EnumSet<SonarLanguage> toSonarLanguages(Collection<Language> languagesDto) {
    var languages = EnumSet.noneOf(SonarLanguage.class);
    languagesDto.forEach(language -> languages.add(SonarLanguage.valueOf(language.name())));
    return languages;
  }

  public Set<SonarLanguage> getSupportedLanguagesInStandaloneMode() {
    return supportedLanguagesInStandaloneMode;
  }

  /**
   * Languages the user enabled that this IDE can analyze in standalone mode.
   */
  public Set<SonarLanguage> getEnabledLanguagesInStandaloneMode() {
    return enabledLanguages.get();
  }

  /**
   * Languages this IDE can analyze when a scope is bound. The user selection does not apply: connected mode downloads
   * every supported analyzer from the server.
   */
  public Set<SonarLanguage> getEnabledLanguagesInConnectedMode() {
    return supportedLanguagesInConnectedMode;
  }

  /**
   * Standalone languages the user has not enabled yet, in a new set that the caller may change.
   */
  public Set<SonarLanguage> getStandaloneLanguagesNotEnabled() {
    var notEnabled = EnumSet.noneOf(SonarLanguage.class);
    notEnabled.addAll(supportedLanguagesInStandaloneMode);
    notEnabled.removeAll(enabledLanguages.get());
    return notEnabled;
  }

  /**
   * Replaces the standalone selection. {@code null} enables every language of the standalone catalog. Languages outside
   * that catalog are ignored.
   *
   * @return whether the effective selection changed
   */
  public boolean setStandaloneEnabledLanguages(@Nullable Set<SonarLanguage> requested) {
    var next = restrictToStandaloneCatalog(requested);
    return !next.equals(enabledLanguages.getAndSet(next));
  }

  private Set<SonarLanguage> restrictToStandaloneCatalog(@Nullable Collection<SonarLanguage> requested) {
    if (requested == null) {
      return supportedLanguagesInStandaloneMode;
    }
    var effective = EnumSet.noneOf(SonarLanguage.class);
    effective.addAll(requested);
    effective.retainAll(supportedLanguagesInStandaloneMode);
    return Collections.unmodifiableSet(effective);
  }

  public boolean areTaintVulnerabilitiesSupported() {
    return !Collections.disjoint(LANGUAGES_RAISING_TAINT_VULNERABILITIES, supportedLanguagesInConnectedMode);
  }

  /**
   * The IDE can analyze this language only after a scope is bound.
   */
  public boolean isSupportedOnlyInConnectedMode(SonarLanguage language) {
    return extraSupportedLanguagesInConnectedMode.contains(language) && !supportedLanguagesInStandaloneMode.contains(language);
  }
}

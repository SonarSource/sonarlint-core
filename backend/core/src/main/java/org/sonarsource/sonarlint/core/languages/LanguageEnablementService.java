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

import java.util.EnumSet;
import java.util.Set;
import java.util.stream.Collectors;
import javax.annotation.Nullable;
import org.sonarsource.sonarlint.core.commons.api.SonarLanguage;
import org.sonarsource.sonarlint.core.rpc.protocol.common.Language;
import org.sonarsource.sonarlint.core.sync.PluginsSynchronizedEvent;
import org.springframework.context.ApplicationEventPublisher;

/**
 * Applies the user language selection in standalone mode.
 * Connected mode keeps the whole catalog.
 */
public class LanguageEnablementService {

  private final LanguageSupportRepository languageSupportRepository;
  private final ApplicationEventPublisher eventPublisher;

  public LanguageEnablementService(LanguageSupportRepository languageSupportRepository, ApplicationEventPublisher eventPublisher) {
    this.languageSupportRepository = languageSupportRepository;
    this.eventPublisher = eventPublisher;
  }

  public void setEnabledLanguages(@Nullable Set<Language> requested) {
    var sonarLanguages = requested == null ? EnumSet.allOf(SonarLanguage.class)
      : requested.stream().map(language -> SonarLanguage.valueOf(language.name())).collect(Collectors.toSet());
    if (languageSupportRepository.setEnabledLanguages(sonarLanguages)) {
      eventPublisher.publishEvent(new PluginsSynchronizedEvent(null));
    }
  }
}

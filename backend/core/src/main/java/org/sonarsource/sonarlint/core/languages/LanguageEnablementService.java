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

import com.google.common.util.concurrent.MoreExecutors;
import jakarta.annotation.PreDestroy;
import java.util.EnumSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import javax.annotation.Nullable;
import org.sonarsource.sonarlint.core.commons.api.SonarLanguage;
import org.sonarsource.sonarlint.core.commons.log.SonarLintLogger;
import org.sonarsource.sonarlint.core.commons.util.FailSafeExecutors;
import org.sonarsource.sonarlint.core.rpc.protocol.common.Language;
import org.springframework.context.ApplicationEventPublisher;

/**
 * Applies the user language selection in standalone mode.
 * Connected mode keeps the whole catalog.
 * <p>
 * The selection is stored at once. Listeners of {@link StandaloneEnabledLanguagesChangedEvent} reload plugins, so the event
 * is published on a dedicated thread and the RPC thread is not blocked by that reload.
 */
public class LanguageEnablementService {
  private static final SonarLintLogger LOG = SonarLintLogger.get();

  private final LanguageSupportRepository languageSupportRepository;
  private final ApplicationEventPublisher eventPublisher;
  private final ExecutorService executor = FailSafeExecutors.newSingleThreadExecutor("sonarlint-language-enablement");

  public LanguageEnablementService(LanguageSupportRepository languageSupportRepository, ApplicationEventPublisher eventPublisher) {
    this.languageSupportRepository = languageSupportRepository;
    this.eventPublisher = eventPublisher;
  }

  public void setStandaloneEnabledLanguages(@Nullable Set<Language> requested) {
    var sonarLanguages = requested == null ? null : toSonarLanguages(requested);
    if (languageSupportRepository.setStandaloneEnabledLanguages(sonarLanguages)) {
      var event = new StandaloneEnabledLanguagesChangedEvent(languageSupportRepository.getEnabledLanguagesInStandaloneMode());
      var logOutput = LOG.getTargetForCopy();
      // A single thread keeps successive changes in order.
      executor.execute(() -> {
        LOG.setTarget(logOutput);
        try {
          eventPublisher.publishEvent(event);
        } catch (RuntimeException error) {
          LOG.error("Could not apply the standalone language selection", error);
        } finally {
          LOG.setTarget(null);
        }
      });
    }
  }

  private static Set<SonarLanguage> toSonarLanguages(Set<Language> languages) {
    var sonarLanguages = EnumSet.noneOf(SonarLanguage.class);
    languages.forEach(language -> sonarLanguages.add(SonarLanguage.valueOf(language.name())));
    return sonarLanguages;
  }

  @PreDestroy
  public void shutdown() {
    if (!MoreExecutors.shutdownAndAwaitTermination(executor, 1, TimeUnit.SECONDS)) {
      LOG.warn("Unable to stop the language enablement executor in a timely manner");
    }
  }
}

/*
 * SonarLint Core - Integration Tests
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
package integrationtest.plugin;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import javax.annotation.Nullable;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.sonarsource.sonarlint.core.analysis.AnalysisSchedulerCache;
import org.sonarsource.sonarlint.core.commons.log.SonarLintLogTester;
import org.sonarsource.sonarlint.core.plugin.PluginsConfiguration;
import org.sonarsource.sonarlint.core.plugin.PluginsReloadedEvent;
import org.sonarsource.sonarlint.core.plugin.PluginsRepository;
import org.sonarsource.sonarlint.core.plugin.PluginsService;
import org.sonarsource.sonarlint.core.repository.config.ConfigurationRepository;
import org.sonarsource.sonarlint.core.sync.PluginsSynchronizedEvent;
import org.sonarsource.sonarlint.core.test.utils.SonarLintTestRpcServer;
import org.sonarsource.sonarlint.core.test.utils.junit5.SonarLintTest;
import org.sonarsource.sonarlint.core.test.utils.junit5.SonarLintTestHarness;
import org.springframework.context.ApplicationListener;
import org.springframework.context.PayloadApplicationEvent;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

class PluginsReloadedEventIntegrationTests {

  @RegisterExtension
  private static final SonarLintLogTester logTester = new SonarLintLogTester();

  private static final String CONNECTION_ID = "connectionId";
  private static final String SCOPE_ID = "scopeId";
  private static final String PROJECT_KEY = "projectKey";

  @SonarLintTest
  void should_publish_once_the_plugins_are_unloaded_when_no_analysis_scheduler_uses_them(SonarLintTestHarness harness) {
    var server = harness.newFakeSonarQubeServer().start();
    var backend = harness.newBackend()
      .withSonarQubeConnection(CONNECTION_ID, server)
      .start();
    assertThat(bean(backend, PluginsService.class).getPlugins(CONNECTION_ID)).isNotNull();
    var reloads = recordReloads(backend);

    backend.getApplicationContext().publishEvent(new PluginsSynchronizedEvent(CONNECTION_ID));

    // Without a scheduler the plugins are only unloaded, synchronously, before the event is published.
    assertThat(reloads).singleElement().satisfies(reload -> {
      assertThat(reload.thread()).isEqualTo(Thread.currentThread().getName());
      assertThat(reload.cachedPlugins()).isNull();
    });
  }

  @SonarLintTest
  void should_publish_once_the_asynchronous_reset_has_reloaded_the_plugins(SonarLintTestHarness harness) {
    var server = harness.newFakeSonarQubeServer().withProject(PROJECT_KEY).start();
    var backend = harness.newBackend()
      .withSonarQubeConnection(CONNECTION_ID, server)
      .withBoundConfigScope(SCOPE_ID, CONNECTION_ID, PROJECT_KEY)
      .start();
    // The scope is added by a notification, so the scheduler must only be created once the binding is known.
    await().atMost(10, SECONDS).until(() -> bean(backend, ConfigurationRepository.class).getEffectiveBinding(SCOPE_ID).isPresent());
    bean(backend, AnalysisSchedulerCache.class).getOrCreateAnalysisScheduler(SCOPE_ID);
    var previous = bean(backend, PluginsRepository.class).getPlugins(CONNECTION_ID);
    assertThat(previous).isNotNull();
    var reloads = recordReloads(backend);

    backend.getApplicationContext().publishEvent(new PluginsSynchronizedEvent(CONNECTION_ID));

    // The scheduler reloads the plugins on its own thread: the event must only come once that reload has replaced them.
    await().atMost(10, SECONDS).untilAsserted(() -> assertThat(reloads).hasSize(1));
    var reload = reloads.get(0);
    assertThat(reload.cachedPlugins()).isNotNull().isNotSameAs(previous);
    assertThat(reload.thread()).isEqualTo("sonarlint-analysis-scheduler");
  }

  private static List<Reload> recordReloads(SonarLintTestRpcServer backend) {
    var repository = bean(backend, PluginsRepository.class);
    var reloads = new CopyOnWriteArrayList<Reload>();
    backend.getApplicationContext().addApplicationListener((ApplicationListener<PayloadApplicationEvent<?>>) event -> {
      if (event.getPayload() instanceof PluginsReloadedEvent reloaded && CONNECTION_ID.equals(reloaded.connectionId())) {
        reloads.add(new Reload(Thread.currentThread().getName(), repository.getPlugins(CONNECTION_ID)));
      }
    });
    return reloads;
  }

  private static <T> T bean(SonarLintTestRpcServer backend, Class<T> type) {
    return backend.getApplicationContext().getBean(type);
  }

  private record Reload(String thread, @Nullable PluginsConfiguration cachedPlugins) {
  }

}

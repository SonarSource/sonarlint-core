/*
 * SonarLint Core - Analysis Engine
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
package org.sonarsource.sonarlint.core.analysis.command;

import java.net.URI;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.sonar.api.batch.rule.ActiveRule;
import org.sonar.api.rule.RuleKey;
import org.sonarsource.sonarlint.core.analysis.api.AnalysisConfiguration;
import org.sonarsource.sonarlint.core.analysis.api.TriggerType;
import org.sonarsource.sonarlint.core.analysis.container.global.ModuleRegistry;
import org.sonarsource.sonarlint.core.commons.log.SonarLintLogTester;
import org.sonarsource.sonarlint.core.commons.progress.SonarLintCancelMonitor;
import org.sonarsource.sonarlint.core.commons.progress.TaskManager;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AnalyzeCommandTest {
  @RegisterExtension
  private static final SonarLintLogTester logTester = new SonarLintLogTester();

  @Test
  void it_should_cancel_posting_command() throws Exception {
    var files = Set.of(new URI("file:///test1"));
    var props = Map.of("a", "b");
    var cmd1 = newAnalyzeCommand(files, props);
    var cmd2 = newAnalyzeCommand(files, props);

    assertThat(cmd1.shouldCancelPost(cmd2)).isTrue();
  }

  @Test
  void it_should_cancel_posting_command_if_canceled() throws Exception {
    var cmd1 = newAnalyzeCommand(Set.of(new URI("file:///test1")), Map.of());
    var cmd2 = newAnalyzeCommand(Set.of(new URI("file:///test2")), Map.of());
    cmd1.cancel();

    assertThat(cmd1.shouldCancelPost(cmd2)).isTrue();
  }

  @Test
  void it_should_not_cancel_when_files_are_different() throws Exception {
    var cmd1 = newAnalyzeCommand(Set.of(new URI("file:///test1")), Map.of());
    var cmd2 = newAnalyzeCommand(Set.of(new URI("file:///test2")), Map.of());

    assertThat(cmd1.shouldCancelPost(cmd2)).isFalse();
  }

  @Test
  void if_should_cancel_task_in_queue_when_canceled() {
    var cmd = newAnalyzeCommand(Set.of(), Map.of());
    cmd.cancel();

    assertThat(cmd.shouldCancelQueue()).isTrue();
  }

  @Test
  void it_should_not_cancel_task_in_queue_if_not_canceled() {
    var cmd = newAnalyzeCommand(Set.of(), Map.of());

    assertThat(cmd.shouldCancelQueue()).isFalse();
  }

  @Test
  void it_should_notify_analysis_started_with_the_configuration_of_the_analysis() {
    var configuration = configurationWithRules(activeRule("java:S1"));
    var notifiedConfiguration = new AtomicReference<AnalysisConfiguration>();
    var cmd = newAnalyzeCommand(() -> configuration, notifiedConfiguration::set);

    cmd.execute(mock(ModuleRegistry.class));

    assertThat(notifiedConfiguration).hasValue(configuration);
  }

  @Test
  void it_should_notify_analysis_started_with_the_merged_configuration_when_merging_commands() {
    var olderRule = activeRule("java:S1");
    var newerRule = activeRule("java:S2");
    var notifiedConfiguration = new AtomicReference<AnalysisConfiguration>();
    var olderCmd = newAnalyzeCommand(() -> configurationWithRules(olderRule), notifiedConfiguration::set);
    var newerCmd = newAnalyzeCommand(() -> configurationWithRules(newerRule), configuration -> {});

    olderCmd.mergeWith(newerCmd).execute(mock(ModuleRegistry.class));

    assertThat(notifiedConfiguration.get().activeRules()).containsExactly(newerRule);
  }

  private static ActiveRule activeRule(String ruleKey) {
    var rule = mock(ActiveRule.class);
    when(rule.ruleKey()).thenReturn(RuleKey.parse(ruleKey));
    return rule;
  }

  private static AnalysisConfiguration configurationWithRules(ActiveRule... rules) {
    return AnalysisConfiguration.builder().addActiveRules(rules).build();
  }

  private static AnalyzeCommand newAnalyzeCommand(Set<URI> files, Map<String, String> extraProps) {
    return newAnalyzeCommand(() -> AnalysisConfiguration.builder().addInputFiles().build(), configuration -> {}, files, extraProps);
  }

  private static AnalyzeCommand newAnalyzeCommand(Supplier<AnalysisConfiguration> configurationSupplier, Consumer<AnalysisConfiguration> analysisStarted) {
    return newAnalyzeCommand(configurationSupplier, analysisStarted, Set.of(), Map.of());
  }

  private static AnalyzeCommand newAnalyzeCommand(Supplier<AnalysisConfiguration> configurationSupplier, Consumer<AnalysisConfiguration> analysisStarted, Set<URI> files,
    Map<String, String> extraProps) {
    return new AnalyzeCommand(
      "moduleKey",
      UUID.randomUUID(),
      TriggerType.FORCED,
      configurationSupplier,
      issue -> {},
      null,
      new SonarLintCancelMonitor(),
      new TaskManager(),
      analysisStarted,
      () -> true,
      files,
      extraProps
    );
  }

}

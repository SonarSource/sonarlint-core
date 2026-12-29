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
package integrationtest.analysis;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import integrationtest.analysis.sensor.GlobalExtension;
import integrationtest.analysis.sensor.GlobalExtensionSensor;
import integrationtest.analysis.sensor.GlobalRulesDefinition;
import org.junit.jupiter.api.io.TempDir;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.rules.StandaloneRuleConfigDto;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.rules.UpdateStandaloneRulesConfigurationParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.issue.RaisedIssueDto;
import org.sonarsource.sonarlint.core.rpc.protocol.common.ClientFileDto;
import org.sonarsource.sonarlint.core.rpc.protocol.common.Language;
import org.sonarsource.sonarlint.core.test.utils.junit5.SonarLintTest;
import org.sonarsource.sonarlint.core.test.utils.junit5.SonarLintTestHarness;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.sonarsource.sonarlint.core.test.utils.plugins.SonarPluginBuilder.newSonarPlugin;
import static utils.AnalysisUtils.analyzeFileAndGetIssues;
import static utils.AnalysisUtils.createFile;

class GlobalExtensionIntegrationTests {
  private static final String CONFIG_SCOPE_ID = "configScopeId";

  @SonarLintTest
  void it_should_keep_the_state_of_a_global_extension_across_analyses_and_rules_configuration_updates(SonarLintTestHarness harness, @TempDir Path baseDir) {
    var filePath = createFile(baseDir, "foo.xml", "<foo/>");
    var fileUri = filePath.toUri();
    var client = harness.newFakeClient()
      .withInitialFs(CONFIG_SCOPE_ID, baseDir, List.of(new ClientFileDto(fileUri, baseDir.relativize(filePath), CONFIG_SCOPE_ID, false,
        null, filePath, null, null, true)))
      .build();
    var plugin = newSonarPlugin("xml")
      .withRulesDefinition(GlobalRulesDefinition.class)
      .withSensor(GlobalExtensionSensor.class)
      .withExtension(GlobalExtension.class)
      .generate(baseDir);
    var backend = harness.newBackend()
      .withUnboundConfigScope(CONFIG_SCOPE_ID)
      .withStandaloneEmbeddedPlugin(plugin)
      .withEnabledLanguageInStandaloneMode(Language.XML)
      .start(client);

    var issues = analyzeFileAndGetIssues(fileUri, client, backend, CONFIG_SCOPE_ID);

    assertThat(issues).extracting(RaisedIssueDto::getRuleKey, RaisedIssueDto::getPrimaryMessage)
      .containsExactly(tuple("global:inc", "Issue number 0"));
    client.cleanRaisedIssues();

    // unknown parameters are expected to be tolerated
    backend.getRulesService().updateStandaloneRulesConfiguration(new UpdateStandaloneRulesConfigurationParams(
      Map.of("global:inc", new StandaloneRuleConfigDto(true, Map.of("stringParam", "polop", "textParam", "", "multipleIntegersParam", "80,160", "unknown", "parameter")))));

    issues = analyzeFileAndGetIssues(fileUri, client, backend, CONFIG_SCOPE_ID);

    assertThat(issues).extracting(RaisedIssueDto::getRuleKey, RaisedIssueDto::getPrimaryMessage)
      .containsExactly(tuple("global:inc", "Issue number 1"));
  }
}

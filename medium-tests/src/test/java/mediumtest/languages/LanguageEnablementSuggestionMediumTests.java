/*
 * SonarLint Core - Medium Tests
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
package mediumtest.languages;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.io.TempDir;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.file.DidOpenFileParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.language.LanguageEnablementTrigger;
import org.sonarsource.sonarlint.core.rpc.protocol.common.ClientFileDto;
import org.sonarsource.sonarlint.core.rpc.protocol.common.Language;
import org.sonarsource.sonarlint.core.test.utils.junit5.SonarLintTest;
import org.sonarsource.sonarlint.core.test.utils.junit5.SonarLintTestHarness;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.after;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;

class LanguageEnablementSuggestionMediumTests {

  private static final String CONFIG_SCOPE_ID = "configScopeId";

  @SonarLintTest
  void should_suggest_a_disabled_language_found_in_the_project_files(SonarLintTestHarness harness, @TempDir Path baseDir) throws IOException {
    var javaFile = createFile(baseDir, "Foo.java");
    var pythonFile = createFile(baseDir, "bar.py");
    var fakeClient = harness.newFakeClient()
      .withInitialFs(CONFIG_SCOPE_ID, baseDir, List.of(clientFile(baseDir, javaFile), clientFile(baseDir, pythonFile)))
      .build();
    harness.newBackend()
      .withEnabledLanguageInStandaloneMode(Language.JAVA)
      .withEnabledLanguageInStandaloneMode(Language.PYTHON)
      .withStandaloneEnabledLanguages(Language.PYTHON)
      .withUnboundConfigScope(CONFIG_SCOPE_ID)
      .start(fakeClient);

    verify(fakeClient, timeout(5000)).suggestEnablingLanguages(CONFIG_SCOPE_ID, Set.of(Language.JAVA), LanguageEnablementTrigger.PROJECT_FILES);
  }

  @SonarLintTest
  void should_suggest_the_disabled_language_of_an_opened_file(SonarLintTestHarness harness, @TempDir Path baseDir) throws IOException {
    var javaFile = createFile(baseDir, "Foo.java");
    var fakeClient = harness.newFakeClient()
      .withInitialFs(CONFIG_SCOPE_ID, baseDir, List.of())
      .build();
    var backend = harness.newBackend()
      .withEnabledLanguageInStandaloneMode(Language.JAVA)
      .withStandaloneEnabledLanguages()
      .withUnboundConfigScope(CONFIG_SCOPE_ID)
      .start(fakeClient);

    backend.getFileService().didOpenFile(new DidOpenFileParams(CONFIG_SCOPE_ID, javaFile.toUri()));

    verify(fakeClient, timeout(5000)).suggestEnablingLanguages(CONFIG_SCOPE_ID, Set.of(Language.JAVA), LanguageEnablementTrigger.FILE_OPENED);
  }

  @SonarLintTest
  void should_not_suggest_languages_for_a_bound_scope(SonarLintTestHarness harness, @TempDir Path baseDir) throws IOException {
    var javaFile = createFile(baseDir, "Foo.java");
    var fakeClient = harness.newFakeClient()
      .withInitialFs(CONFIG_SCOPE_ID, baseDir, List.of(clientFile(baseDir, javaFile)))
      .build();
    var server = harness.newFakeSonarQubeServer().withProject("projectKey").start();
    var backend = harness.newBackend()
      .withEnabledLanguageInStandaloneMode(Language.JAVA)
      .withStandaloneEnabledLanguages()
      .withSonarQubeConnection("connectionId", server)
      .withBoundConfigScope(CONFIG_SCOPE_ID, "connectionId", "projectKey")
      .start(fakeClient);

    backend.getFileService().didOpenFile(new DidOpenFileParams(CONFIG_SCOPE_ID, javaFile.toUri()));

    verify(fakeClient, after(500).never()).suggestEnablingLanguages(eq(CONFIG_SCOPE_ID), anySet(), any());
  }

  private static Path createFile(Path baseDir, String name) throws IOException {
    return Files.createFile(baseDir.resolve(name));
  }

  private static ClientFileDto clientFile(Path baseDir, Path file) {
    return new ClientFileDto(file.toUri(), baseDir.relativize(file), CONFIG_SCOPE_ID, false, null, file, null, null, true);
  }
}

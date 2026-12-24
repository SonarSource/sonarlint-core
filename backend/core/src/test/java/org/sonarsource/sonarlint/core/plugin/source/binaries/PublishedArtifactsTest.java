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
package org.sonarsource.sonarlint.core.plugin.source.binaries;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.sonarsource.sonarlint.core.commons.log.SonarLintLogTester;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Checks what is bundled for the pinned versions against the published files: fails for instance after a bump to a version
 * signed with a key that is not bundled. It downloads hundreds of megabytes, so it only runs on demand, which the
 * "Verify published analyzers" workflow does:
 * <pre>mvn -pl backend/core -am test -Dtest=PublishedArtifactsTest -Dsurefire.failIfNoSpecifiedTests=false -DverifyPublishedArtifacts=true</pre>
 */
@EnabledIfSystemProperty(named = "verifyPublishedArtifacts", matches = "true")
class PublishedArtifactsTest {

  @RegisterExtension
  private static final SonarLintLogTester logTester = new SonarLintLogTester();

  @TempDir
  Path tempDir;

  @ParameterizedTest
  @EnumSource(BinariesArtifact.class)
  void should_accept_the_published_file_of_the_pinned_version(BinariesArtifact artifact) throws IOException {
    var file = tempDir.resolve("plugin.jar");
    var connection = URI.create(artifact.downloadUrl()).toURL().openConnection();
    connection.setConnectTimeout(30_000);
    connection.setReadTimeout(60_000);
    try (var published = connection.getInputStream()) {
      Files.copy(published, file);
    }

    assertThat(new BinariesSignatureVerifier().verify(file, artifact)).isTrue();
  }

}

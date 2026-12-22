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
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.jar.Attributes;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.sonarsource.sonarlint.core.commons.log.LogOutput;
import org.sonarsource.sonarlint.core.commons.log.SonarLintLogTester;

import static org.assertj.core.api.Assertions.assertThat;

class BinariesSignatureVerifierTest {

  @RegisterExtension
  private static final SonarLintLogTester logTester = new SonarLintLogTester();

  @TempDir
  Path tempDir;

  private final BinariesSignatureVerifier underTest = new BinariesSignatureVerifier();

  @Test
  void should_return_false_when_jar_signature_not_found() throws IOException {
    var jarPath = createMinimalPluginJar("nonexistent", "1.0.0");

    assertThat(underTest.verify(jarPath, "nonexistent")).isFalse();
  }

  @Test
  void should_return_false_when_jar_is_tampered() throws IOException {
    var tamperedJar = tempDir.resolve("sonar-cpp-plugin-tampered.jar");
    Files.write(tamperedJar, "tampered content".getBytes());

    Assertions.assertThat(underTest.verify(tamperedJar, BinariesArtifact.CFAMILY_PLUGIN)).isFalse();
  }

  @Test
  void should_return_false_when_the_jar_of_a_zip_plugin_does_not_match_its_bundled_hash() throws IOException {
    var jar = tempDir.resolve("sonar-javascript-plugin.jar");
    Files.write(jar, "tampered content".getBytes());

    assertThat(underTest.verify(jar, BinariesArtifact.JS)).isFalse();
    assertThat(logTester.logs()).anyMatch(log -> log.contains("Integrity check failed") && log.contains("javascript"));
  }

  @Test
  void should_return_false_when_the_jar_of_a_zip_plugin_is_missing() {
    assertThat(underTest.verify(tempDir.resolve("missing.jar"), BinariesArtifact.JS)).isFalse();
  }

  @ParameterizedTest
  @ValueSource(strings = {"cpp-unknownkey", "cpp-corrupt", "cpp-nosig"})
  void should_return_false_for_invalid_signatures(String pluginKey) throws IOException {
    var jarPath = createMinimalPluginJar(pluginKey, "1.0.0");

    // Verify it fails with a nonexistent signature path
    assertThat(underTest.verify(jarPath, "ondemand/sonar-cpp-plugin-nonexistent.jar.asc")).isFalse();
  }

  /**
   * The file is not the published one, so it is always rejected. It must be rejected for that reason only: a signed artifact
   * whose bundled signature or public key is missing logs another error, as happens after a bump to a version signed with a
   * key that is not bundled. A ZIP plugin is checked against its bundled hash, and reports the mismatch.
   */
  @ParameterizedTest
  @EnumSource(BinariesArtifact.class)
  void should_have_everything_bundled_to_check_the_integrity_of_every_artifact(BinariesArtifact artifact) throws IOException {
    var file = Files.writeString(tempDir.resolve("plugin.jar"), "not the published file");

    assertThat(underTest.verify(file, artifact)).isFalse();

    assertThat(logTester.logs(LogOutput.Level.ERROR)).allMatch(log -> log.startsWith("Integrity check failed"));
  }

  private Path createMinimalPluginJar(String pluginKey, String pluginVersion) throws IOException {
    var target = tempDir.resolve("sonar-" + pluginKey + "-plugin-test.jar");
    var manifest = new Manifest();
    manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
    manifest.getMainAttributes().putValue("Plugin-Key", pluginKey);
    manifest.getMainAttributes().putValue("Plugin-Version", pluginVersion);
    try (var jos = new JarOutputStream(Files.newOutputStream(target), manifest)) {
      // minimal JAR with only the manifest
    }
    return target;
  }
}

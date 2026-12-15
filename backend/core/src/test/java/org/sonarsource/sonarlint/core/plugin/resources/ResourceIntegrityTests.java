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
package org.sonarsource.sonarlint.core.plugin.resources;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import org.apache.commons.codec.digest.DigestUtils;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;
import org.sonarsource.sonarlint.core.commons.log.SonarLintLogTester;
import org.sonarsource.sonarlint.core.serverapi.plugins.StaticResource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ResourceIntegrityTests {

  @RegisterExtension
  private static final SonarLintLogTester logTester = new SonarLintLogTester();

  @TempDir
  Path directory;

  @Test
  void accepts_a_file_with_the_expected_hash_and_size() throws IOException {
    var file = file("content");
    var expected = new StaticResource("a", DigestUtils.sha256Hex("content"), 7);

    assertThat(ResourceIntegrity.matches(file, expected)).isTrue();
    assertThatCode(() -> ResourceIntegrity.verify(file, expected, "The file")).doesNotThrowAnyException();
  }

  @Test
  void ignores_the_case_of_the_expected_hash() throws IOException {
    var expected = new StaticResource("a", DigestUtils.sha256Hex("content").toUpperCase(), 7);

    assertThat(ResourceIntegrity.matches(file("content"), expected)).isTrue();
  }

  @Test
  void rejects_a_file_with_another_hash() throws IOException {
    var file = file("tampered");
    var expected = new StaticResource("a", DigestUtils.sha256Hex("content"), 8);

    assertThat(ResourceIntegrity.matches(file, expected)).isFalse();
    assertThatThrownBy(() -> ResourceIntegrity.verify(file, expected, "The file"))
      .isInstanceOf(IllegalStateException.class)
      .hasMessage("The file has SHA-256 " + DigestUtils.sha256Hex("tampered") + ", expected " + DigestUtils.sha256Hex("content"));
  }

  @Test
  void rejects_a_file_with_another_size() throws IOException {
    var file = file("content and more");
    var expected = new StaticResource("a", DigestUtils.sha256Hex("content"), 7);

    assertThat(ResourceIntegrity.matches(file, expected)).isFalse();
    assertThatThrownBy(() -> ResourceIntegrity.verify(file, expected, "The file"))
      .isInstanceOf(IllegalStateException.class)
      .hasMessage("The file has size 16, expected 7");
  }

  @Test
  void rejects_a_missing_file() {
    var expected = new StaticResource("a", DigestUtils.sha256Hex("content"), 7);

    assertThat(ResourceIntegrity.matches(directory.resolve("missing"), expected)).isFalse();
  }

  @Test
  void rejects_a_file_that_cannot_be_read() throws IOException {
    var file = file("content");
    var expected = new StaticResource("a", DigestUtils.sha256Hex("content"), 7);
    var permissions = PosixFilePermissions.fromString("---------");
    Assumptions.assumeTrue(directory.getFileSystem().supportedFileAttributeViews().contains("posix"));
    Files.setPosixFilePermissions(file, permissions);
    Assumptions.assumeFalse(Files.isReadable(file), "running as a user that ignores file permissions");

    assertThat(ResourceIntegrity.matches(file, expected)).isFalse();
    assertThat(logTester.logs()).anyMatch(log -> log.contains("Cannot read") && log.contains("to check its integrity"));
  }

  private Path file(String content) throws IOException {
    return Files.writeString(directory.resolve("file"), content);
  }
}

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

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ResourceArchivesTests {

  @TempDir
  Path directory;

  @Test
  void archive_is_readable_only_when_every_entry_can_be_read() throws IOException {
    var zipBytes = zip();
    var tarGzBytes = tarGz();
    var zip = Files.write(directory.resolve("good.zip"), zipBytes);
    var tarGz = Files.write(directory.resolve("good.tar.gz"), tarGzBytes);
    var truncatedZip = Files.write(directory.resolve("truncated.zip"), Arrays.copyOf(zipBytes, zipBytes.length / 2));
    var truncatedTarGz = Files.write(directory.resolve("truncated.tar.gz"), Arrays.copyOf(tarGzBytes, tarGzBytes.length / 2));
    var html = Files.writeString(directory.resolve("page.tar.gz"), "<html>proxy error</html>");

    assertThat(ResourceArchives.isReadable("good.zip", zip)).isTrue();
    assertThat(ResourceArchives.isReadable("good.tar.gz", tarGz)).isTrue();
    assertThat(ResourceArchives.isReadable("truncated.zip", truncatedZip)).isFalse();
    assertThat(ResourceArchives.isReadable("truncated.tar.gz", truncatedTarGz)).isFalse();
    assertThat(ResourceArchives.isReadable("page.tar.gz", html)).isFalse();
    assertThat(ResourceArchives.isReadable("missing.zip", directory.resolve("missing.zip"))).isFalse();
  }

  @Test
  void tgz_resources_are_extractable_like_tar_gz_ignoring_case() {
    assertThatCode(() -> ResourceArchives.requireExtractable("plugin", "tools/native.tgz")).doesNotThrowAnyException();
    assertThatCode(() -> ResourceArchives.requireExtractable("plugin", "tools/NATIVE.TGZ")).doesNotThrowAnyException();
    assertThatCode(() -> ResourceArchives.requireExtractable("plugin", "tools/native.tar.gz")).doesNotThrowAnyException();
    assertThatThrownBy(() -> ResourceArchives.requireExtractable("plugin", "tools/native.gz"))
      .isInstanceOf(IllegalArgumentException.class)
      .hasMessageContaining("only zip, tar.gz and tgz");
  }

  private static byte[] zip() {
    var bytes = new ByteArrayOutputStream();
    try (var zip = new ZipOutputStream(bytes)) {
      zip.putNextEntry(new ZipEntry("hello.txt"));
      zip.write("hello".getBytes(StandardCharsets.UTF_8));
      zip.closeEntry();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    return bytes.toByteArray();
  }

  private static byte[] tarGz() {
    var bytes = new ByteArrayOutputStream();
    try (var gzip = new GzipCompressorOutputStream(bytes);
      var tar = new TarArchiveOutputStream(gzip)) {
      var data = "hello".getBytes(StandardCharsets.UTF_8);
      var entry = new TarArchiveEntry("hello.txt");
      entry.setSize(data.length);
      tar.putArchiveEntry(entry);
      tar.write(data);
      tar.closeArchiveEntry();
      tar.finish();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    return bytes.toByteArray();
  }

}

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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ResourceArchiveTests {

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

    assertThat(ResourceArchive.ZIP.isReadable(zip)).isTrue();
    assertThat(ResourceArchive.TAR_GZ.isReadable(tarGz)).isTrue();
    assertThat(ResourceArchive.ZIP.isReadable(truncatedZip)).isFalse();
    assertThat(ResourceArchive.TAR_GZ.isReadable(truncatedTarGz)).isFalse();
    assertThat(ResourceArchive.TAR_GZ.isReadable(html)).isFalse();
    assertThat(ResourceArchive.ZIP.isReadable(directory.resolve("missing.zip"))).isFalse();
  }

  @ParameterizedTest
  @CsvSource({
    "tools/native.zip, ZIP",
    "tools/NATIVE.ZIP, ZIP",
    "tools/native.tar.gz, TAR_GZ",
    "tools/native.tgz, TAR_GZ",
    "tools/NATIVE.TGZ, TAR_GZ"
  })
  void format_is_picked_from_the_extension_ignoring_case(String resourcePath, ResourceArchive expected) {
    assertThat(ResourceArchive.of("plugin", resourcePath)).isEqualTo(expected);
  }

  @ParameterizedTest
  @ValueSource(strings = {"tools/native.gz", "tools/native.tar", "tools/file.txt", "tools/tgz"})
  void other_extensions_are_rejected(String resourcePath) {
    assertThatThrownBy(() -> ResourceArchive.of("plugin", resourcePath))
      .isInstanceOf(IllegalArgumentException.class)
      .hasMessage("Cannot extract '" + resourcePath + "' for plugin 'plugin' because only zip, tar.gz and tgz resources are supported");
  }

  @Test
  void tgz_is_extracted_like_tar_gz() throws IOException {
    var archive = Files.write(directory.resolve("native.tgz"), tarGz());
    var destination = Files.createDirectory(directory.resolve("destination"));

    ResourceArchive.of("plugin", "tools/native.tgz").extract(archive, destination);

    assertThat(destination.resolve("hello.txt")).hasContent("hello");
  }

  @Test
  void zip_is_extracted() throws IOException {
    var archive = Files.write(directory.resolve("native.zip"), zip());
    var destination = Files.createDirectory(directory.resolve("destination"));

    ResourceArchive.of("plugin", "tools/native.zip").extract(archive, destination);

    assertThat(destination.resolve("hello.txt")).hasContent("hello");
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

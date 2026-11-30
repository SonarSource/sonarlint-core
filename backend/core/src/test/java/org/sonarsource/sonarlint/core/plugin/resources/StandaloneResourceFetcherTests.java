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

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.sonarsource.sonarlint.core.http.HttpClient;
import org.sonarsource.sonarlint.core.http.HttpClientProvider;
import org.sonarsource.sonarlint.core.plugin.resources.StandaloneResourceFetcher.CatalogEntry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class StandaloneResourceFetcherTests {

  private static final String TEXT_URL_PATTERN =
    "https://binaries.sonarsource.com/Distribution/sonar-text-plugin/sonar-text-plugin-%s/plugin/sonar-text-plugin-%s.jar";
  private static final String TEXT_VERSION = "2.56.0.14025";
  private static final String TEXT_RESOURCE_URL =
    "https://binaries.sonarsource.com/Distribution/sonar-text-plugin/sonar-text-plugin-2.56.0.14025/resources/some/nested/file.txt";

  @TempDir
  Path work;

  @Test
  void fetch_downloads_from_the_resources_directory_of_the_exploded_zip() throws IOException {
    var calls = new ArrayList<String>();
    var fetcher = textFetcher(url -> {
      calls.add(url);
      return "hello".getBytes(StandardCharsets.UTF_8);
    });
    var before = resourceTemps();

    var first = fetcher.fetch("text", "some/nested/file.txt");
    var second = fetcher.fetch("text", "some/nested/file.txt");

    assertThat(calls).containsExactly(TEXT_RESOURCE_URL, TEXT_RESOURCE_URL);
    assertThat(second)
      .isEqualTo(first)
      .hasContent("hello")
      .startsWith(work.resolve("standalone-resources"));
    assertThat(resourceTemps()).isEqualTo(before);
  }

  @Test
  void fetch_downloads_without_authentication() {
    var response = mock(HttpClient.Response.class);
    when(response.isSuccessful()).thenReturn(true);
    when(response.bodyAsStream()).thenAnswer(invocation -> new ByteArrayInputStream("plugin".getBytes(StandardCharsets.UTF_8)));
    var client = mock(HttpClient.class);
    when(client.get(TEXT_RESOURCE_URL)).thenReturn(response);
    var provider = mock(HttpClientProvider.class);
    when(provider.getHttpClientWithoutAuth()).thenReturn(client);

    var path = textFetcher(url -> StandaloneResourceFetcher.download(provider, url)).fetch("text", "some/nested/file.txt");

    assertThat(path).hasContent("plugin");
  }

  @Test
  void fetch_fails_for_a_plugin_published_as_a_flat_jar() {
    var fetcher = new StandaloneResourceFetcher(work, mock(HttpClientProvider.class));

    assertThatThrownBy(() -> fetcher.fetch("cpp", "some/nested/file.txt"))
      .isInstanceOf(IllegalStateException.class)
      .hasMessage("Plugin 'cpp' is not published as an exploded ZIP on binaries.sonarsource.com");
  }

  @Test
  void fetch_fails_when_the_download_is_not_successful() throws IOException {
    var response = mock(HttpClient.Response.class);
    when(response.isSuccessful()).thenReturn(false);
    when(response.code()).thenReturn(404);
    var client = mock(HttpClient.class);
    when(client.get(TEXT_RESOURCE_URL)).thenReturn(response);
    var provider = mock(HttpClientProvider.class);
    when(provider.getHttpClientWithoutAuth()).thenReturn(client);

    var fetcher = textFetcher(url -> StandaloneResourceFetcher.download(provider, url));
    var before = resourceTemps();

    assertThatThrownBy(() -> fetcher.fetch("text", "some/nested/file.txt"))
      .isInstanceOf(IllegalStateException.class)
      .hasMessage("Failed to download static resource: HTTP 404");
    assertThat(resourceTemps()).isEqualTo(before);
    assertThat(regularFiles(work)).isEmpty();
  }

  @Test
  void fetch_fails_when_the_plugin_is_not_in_the_catalog() {
    var fetcher = new StandaloneResourceFetcher(work, mock(HttpClientProvider.class));

    assertThatThrownBy(() -> fetcher.fetch("javascript", "some/nested/file.txt"))
      .isInstanceOf(IllegalStateException.class)
      .hasMessage("Plugin 'javascript' is not available from binaries.sonarsource.com");
  }

  @Test
  void fetch_rejects_a_resource_path_that_leaves_the_resources_directory() {
    var fetcher = textFetcher(url -> "hello".getBytes(StandardCharsets.UTF_8));

    assertThatThrownBy(() -> fetcher.fetch("text", "some/../../file.txt"))
      .isInstanceOf(IllegalArgumentException.class)
      .hasMessage("Invalid static resource path: some/../../file.txt");
  }

  @Test
  void fetch_and_extract_unpacks_a_zip() throws IOException {
    var fetcher = textFetcher(url -> zip("hello.txt", "hello"));
    var before = resourceTemps();

    var extracted = fetcher.fetchAndExtract("text", "some/nested/native.zip");

    assertThat(extracted.resolve("hello.txt")).hasContent("hello");
    assertThat(extracted).startsWith(work.resolve("standalone-resources"));
    assertThat(resourceTemps()).isEqualTo(before);
  }

  @Test
  void fetch_and_extract_unpacks_a_tar_gz() {
    var fetcher = textFetcher(url -> tarGz("hello.txt", "hello"));

    var extracted = fetcher.fetchAndExtract("text", "some/nested/native.tar.gz");

    assertThat(extracted.resolve("hello.txt")).hasContent("hello");
  }

  @Test
  void fetch_and_extract_keeps_an_existing_extraction_directory() throws IOException {
    var destination = work.resolve("standalone-resources").resolve("text").resolve("some/nested/native.zip.extracted");
    Files.createDirectories(destination);
    Files.writeString(destination.resolve("hello.txt"), "shared");
    var before = resourceTemps();

    var extracted = textFetcher(url -> zip("hello.txt", "ours")).fetchAndExtract("text", "some/nested/native.zip");

    assertThat(extracted).isEqualTo(destination);
    assertThat(extracted.resolve("hello.txt")).hasContent("shared");
    assertThat(resourceTemps()).isEqualTo(before);
    try (var children = Files.list(destination.getParent())) {
      assertThat(children.map(path -> path.getFileName().toString()))
        .containsExactlyInAnyOrder("native.zip", "native.zip.extracted");
    }
  }

  @Test
  void fetch_and_extract_fails_when_the_archive_cannot_be_unpacked() throws IOException {
    var fetcher = textFetcher(url -> "not-a-zip".getBytes(StandardCharsets.UTF_8));
    var before = resourceTemps();

    assertThatThrownBy(() -> fetcher.fetchAndExtract("text", "some/nested/native.zip"))
      .isInstanceOf(UncheckedIOException.class)
      .hasMessage("Cannot extract 'some/nested/native.zip' for plugin 'text'");

    assertThat(resourceTemps()).isEqualTo(before);
    assertThat(regularFiles(work).stream().map(path -> path.getFileName().toString())).containsExactly("native.zip");
  }

  @Test
  void fetch_and_extract_rejects_a_file_that_is_not_an_archive() {
    var fetcher = textFetcher(url -> "hello".getBytes(StandardCharsets.UTF_8));

    assertThatThrownBy(() -> fetcher.fetchAndExtract("text", "some/nested/file.txt"))
      .isInstanceOf(IllegalArgumentException.class)
      .hasMessage("Cannot extract 'some/nested/file.txt' for plugin 'text' because only zip and tar.gz resources are supported");
  }

  private StandaloneResourceFetcher textFetcher(StandaloneResourceFetcher.Downloader downloader) {
    return new StandaloneResourceFetcher(work, downloader, key -> "text".equals(key)
      ? Optional.of(new CatalogEntry(TEXT_VERSION, TEXT_URL_PATTERN))
      : Optional.empty());
  }

  private static List<String> resourceTemps() throws IOException {
    try (var children = Files.list(Path.of(System.getProperty("java.io.tmpdir")))) {
      return children
        .map(path -> path.getFileName().toString())
        .filter(name -> name.startsWith("sonarlint-resource"))
        .sorted()
        .toList();
    }
  }

  private static List<Path> regularFiles(Path root) throws IOException {
    if (!Files.exists(root)) {
      return List.of();
    }
    try (var walk = Files.walk(root)) {
      return walk.filter(Files::isRegularFile).toList();
    }
  }

  private static byte[] zip(String name, String content) {
    var bytes = new ByteArrayOutputStream();
    try (var zip = new ZipOutputStream(bytes)) {
      zip.putNextEntry(new ZipEntry(name));
      zip.write(content.getBytes(StandardCharsets.UTF_8));
      zip.closeEntry();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    return bytes.toByteArray();
  }

  private static byte[] tarGz(String name, String content) {
    var bytes = new ByteArrayOutputStream();
    try (var gzip = new GzipCompressorOutputStream(bytes);
      var tar = new TarArchiveOutputStream(gzip)) {
      var data = content.getBytes(StandardCharsets.UTF_8);
      var entry = new TarArchiveEntry(name);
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

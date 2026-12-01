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
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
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
import org.sonarsource.sonarlint.core.serverconnection.storage.StaticResourceStorage;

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
  Path storage;

  @Test
  void fetch_downloads_from_the_resources_directory_of_the_exploded_zip() {
    var calls = new ArrayList<String>();
    var fetcher = textFetcher(url -> {
      calls.add(url);
      return "hello".getBytes(StandardCharsets.UTF_8);
    });

    var path = fetcher.fetch("text", "some/nested/file.txt");

    assertThat(calls).containsExactly(TEXT_RESOURCE_URL);
    assertThat(path)
      .hasContent("hello")
      .isEqualTo(cached("some/nested/file.txt"));
  }

  @Test
  void fetch_returns_a_cached_resource_without_downloading_again() {
    var calls = new AtomicInteger();
    var fetcher = textFetcher(url -> {
      calls.incrementAndGet();
      return "native".getBytes(StandardCharsets.UTF_8);
    });

    var first = fetcher.fetch("text", "some/nested/file.txt");
    var second = fetcher.fetch("text", "some/nested/file.txt");

    assertThat(second).isEqualTo(first);
    assertThat(first).hasContent("native");
    assertThat(calls).hasValue(1);
  }

  @Test
  void fetch_downloads_when_the_resource_is_not_cached() {
    var calls = new AtomicInteger();
    var fetcher = textFetcher(url -> {
      calls.incrementAndGet();
      return "native".getBytes(StandardCharsets.UTF_8);
    });
    assertThat(cached("some/nested/file.txt")).doesNotExist();

    var file = fetcher.fetch("text", "some/nested/file.txt");

    assertThat(file)
      .isEqualTo(cached("some/nested/file.txt"))
      .hasContent("native");
    assertThat(calls).hasValue(1);
  }

  @Test
  void failed_download_keeps_the_previous_file() throws IOException {
    var stored = textFetcher(url -> "previous".getBytes(StandardCharsets.UTF_8));
    var path = stored.fetch("text", "some/nested/file.txt");
    var failing = textFetcher(url -> {
      throw new IllegalStateException("Failed to download static resource: HTTP 500");
    });

    assertThatThrownBy(() -> failing.downloadTo(path, TEXT_RESOURCE_URL))
      .isInstanceOf(IllegalStateException.class)
      .hasMessage("Failed to download static resource: HTTP 500");

    assertThat(path).hasContent("previous");
    assertThat(failing.fetch("text", "some/nested/file.txt")).isEqualTo(path);
    try (var children = Files.list(path.getParent())) {
      assertThat(children).containsExactly(path);
    }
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
    var fetcher = new StandaloneResourceFetcher(storage, mock(HttpClientProvider.class));

    assertThatThrownBy(() -> fetcher.fetch("cpp", "some/nested/file.txt"))
      .isInstanceOf(IllegalStateException.class)
      .hasMessage("Plugin 'cpp' is not published as an exploded ZIP on binaries.sonarsource.com");
  }

  @Test
  void fetch_fails_when_the_download_is_not_successful() {
    var response = mock(HttpClient.Response.class);
    when(response.isSuccessful()).thenReturn(false);
    when(response.code()).thenReturn(404);
    var client = mock(HttpClient.class);
    when(client.get(TEXT_RESOURCE_URL)).thenReturn(response);
    var provider = mock(HttpClientProvider.class);
    when(provider.getHttpClientWithoutAuth()).thenReturn(client);

    var fetcher = textFetcher(url -> StandaloneResourceFetcher.download(provider, url));

    assertThatThrownBy(() -> fetcher.fetch("text", "some/nested/file.txt"))
      .isInstanceOf(IllegalStateException.class)
      .hasMessage("Failed to download static resource: HTTP 404");
  }

  @Test
  void fetch_fails_when_the_plugin_is_not_in_the_catalog() {
    var fetcher = new StandaloneResourceFetcher(storage, mock(HttpClientProvider.class));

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
  void fetch_and_extract_unpacks_a_zip() {
    var fetcher = textFetcher(url -> zip("hello.txt", "hello"));

    var extracted = fetcher.fetchAndExtract("text", "some/nested/native.zip");

    assertThat(extracted).isEqualTo(cached("some/nested/native.zip.extracted"));
    assertThat(extracted.resolve("hello.txt")).hasContent("hello");
    assertThat(extracted.resolve(StaticResourceStorage.EXTRACTION_COMPLETE)).isEmptyFile();
  }

  @Test
  void fetch_and_extract_reuses_a_completed_extraction() {
    var calls = new AtomicInteger();
    var fetcher = textFetcher(url -> {
      calls.incrementAndGet();
      return zip("hello.txt", "hello");
    });

    var extracted = fetcher.fetchAndExtract("text", "some/nested/native.zip");
    var again = fetcher.fetchAndExtract("text", "some/nested/native.zip");

    assertThat(again).isEqualTo(extracted);
    assertThat(again.resolve("hello.txt")).hasContent("hello");
    assertThat(again.resolve(StaticResourceStorage.EXTRACTION_COMPLETE)).isEmptyFile();
    assertThat(calls).hasValue(1);
    assertThat(cached("some/nested/native.zip")).isRegularFile();
  }

  @Test
  void fetch_and_extract_removes_stale_staging_leftovers_and_keeps_recent_ones() throws IOException {
    var destination = cached("some/nested/native.zip.extracted");
    Files.createDirectories(destination);
    Files.writeString(destination.resolve("hello.txt"), "hello");
    Files.writeString(destination.resolve(StaticResourceStorage.EXTRACTION_COMPLETE), "");
    var staleExtraction = destination.resolveSibling(".extracting-stale");
    var currentExtraction = destination.resolveSibling(".extracting-current");
    Files.createDirectories(staleExtraction);
    Files.writeString(staleExtraction.resolve("partial"), "partial");
    Files.setLastModifiedTime(staleExtraction, FileTime.from(Instant.now().minus(Duration.ofHours(2))));
    Files.createDirectories(currentExtraction);
    Files.writeString(currentExtraction.resolve("partial"), "partial");
    var staleDownload = destination.resolveSibling(".download-120.tmp");
    var currentDownload = destination.resolveSibling(".download-340.tmp");
    var namedDownload = destination.resolveSibling(".download-stale.tmp");
    var notes = destination.resolveSibling(".download-notes.txt");
    Files.writeString(staleDownload, "partial");
    Files.setLastModifiedTime(staleDownload, FileTime.from(Instant.now().minus(Duration.ofHours(2))));
    Files.writeString(currentDownload, "partial");
    Files.writeString(namedDownload, "keep");
    Files.setLastModifiedTime(namedDownload, FileTime.from(Instant.now().minus(Duration.ofHours(2))));
    Files.writeString(notes, "keep");

    var extracted = textFetcher(url -> {
      throw new AssertionError(url);
    }).fetchAndExtract("text", "some/nested/native.zip");

    assertThat(extracted).isEqualTo(destination);
    assertThat(extracted.resolve("hello.txt")).hasContent("hello");
    assertThat(staleExtraction).doesNotExist();
    assertThat(staleDownload).doesNotExist();
    assertThat(currentExtraction.resolve("partial")).hasContent("partial");
    assertThat(currentDownload).hasContent("partial");
    assertThat(namedDownload).hasContent("keep");
    assertThat(notes).hasContent("keep");
  }

  @Test
  void fetch_and_extract_unpacks_a_tar_gz() {
    var fetcher = textFetcher(url -> tarGz("hello.txt", "hello"));

    var extracted = fetcher.fetchAndExtract("text", "some/nested/native.tar.gz");

    assertThat(extracted).isEqualTo(cached("some/nested/native.tar.gz.extracted"));
    assertThat(extracted.resolve("hello.txt")).hasContent("hello");
    assertThat(extracted.resolve(StaticResourceStorage.EXTRACTION_COMPLETE)).isEmptyFile();
  }

  @Test
  void fetch_and_extract_fails_when_the_archive_cannot_be_unpacked() {
    var fetcher = textFetcher(url -> "not-a-zip".getBytes(StandardCharsets.UTF_8));

    assertThatThrownBy(() -> fetcher.fetchAndExtract("text", "some/nested/native.zip"))
      .isInstanceOf(UncheckedIOException.class)
      .hasMessage("Cannot extract 'some/nested/native.zip' for plugin 'text'");

    assertThat(cached("some/nested/native.zip")).doesNotExist();
    assertThat(cached("some/nested/native.zip.extracted")).doesNotExist();
  }

  @Test
  void fetch_and_extract_downloads_again_after_an_archive_could_not_be_unpacked() {
    var calls = new AtomicInteger();
    var fetcher = textFetcher(url -> calls.incrementAndGet() == 1 ? "not-a-zip".getBytes(StandardCharsets.UTF_8) : zip("hello.txt", "hello"));
    assertThatThrownBy(() -> fetcher.fetchAndExtract("text", "some/nested/native.zip"))
      .isInstanceOf(UncheckedIOException.class);

    var extracted = fetcher.fetchAndExtract("text", "some/nested/native.zip");

    assertThat(calls).hasValue(2);
    assertThat(extracted.resolve("hello.txt")).hasContent("hello");
    assertThat(extracted.resolve(StaticResourceStorage.EXTRACTION_COMPLETE)).isEmptyFile();
  }

  @Test
  void fetch_and_extract_keeps_a_readable_archive_when_extraction_fails() {
    var fetcher = textFetcher(url -> zip("../outside.txt", "escape"));

    assertThatThrownBy(() -> fetcher.fetchAndExtract("text", "some/nested/native.zip"))
      .isInstanceOf(IllegalStateException.class)
      .hasMessageContaining("outside the target directory");

    assertThat(cached("some/nested/native.zip")).isRegularFile();
    assertThat(cached("some/nested/native.zip.extracted")).doesNotExist();
  }

  @Test
  void archive_is_readable_only_when_every_entry_can_be_read() throws IOException {
    var zip = Files.write(storage.resolve("good.zip"), zip("hello.txt", "hello"));
    var tarGz = Files.write(storage.resolve("good.tar.gz"), tarGz("hello.txt", "hello"));
    var zipBytes = zip("hello.txt", "hello");
    var truncatedZip = Files.write(storage.resolve("truncated.zip"), Arrays.copyOf(zipBytes, zipBytes.length / 2));
    var tarGzBytes = tarGz("hello.txt", "hello");
    var truncatedTarGz = Files.write(storage.resolve("truncated.tar.gz"), Arrays.copyOf(tarGzBytes, tarGzBytes.length / 2));
    var html = Files.writeString(storage.resolve("page.tar.gz"), "<html>proxy error</html>");

    assertThat(StandaloneResourceFetcher.isReadable("good.zip", zip)).isTrue();
    assertThat(StandaloneResourceFetcher.isReadable("good.tar.gz", tarGz)).isTrue();
    assertThat(StandaloneResourceFetcher.isReadable("truncated.zip", truncatedZip)).isFalse();
    assertThat(StandaloneResourceFetcher.isReadable("truncated.tar.gz", truncatedTarGz)).isFalse();
    assertThat(StandaloneResourceFetcher.isReadable("page.tar.gz", html)).isFalse();
  }

  @Test
  void fetch_and_extract_keeps_each_archive_in_its_own_directory() {
    var fetcher = textFetcher(url -> {
      if (url.endsWith("/a.zip")) {
        return zip("from-a.txt", "a");
      }
      if (url.endsWith("/b.zip")) {
        return zip("from-b.txt", "b");
      }
      if (url.endsWith("/extracted")) {
        return "plain".getBytes(StandardCharsets.UTF_8);
      }
      throw new IllegalStateException(url);
    });

    var first = fetcher.fetchAndExtract("text", "some/nested/a.zip");
    var second = fetcher.fetchAndExtract("text", "some/nested/b.zip");
    var plain = fetcher.fetch("text", "some/nested/extracted");

    assertThat(first).isEqualTo(cached("some/nested/a.zip.extracted"));
    assertThat(second).isEqualTo(cached("some/nested/b.zip.extracted"));
    assertThat(first.resolve("from-a.txt")).hasContent("a");
    assertThat(second.resolve("from-b.txt")).hasContent("b");
    assertThat(first.resolve(StaticResourceStorage.EXTRACTION_COMPLETE)).isEmptyFile();
    assertThat(second.resolve(StaticResourceStorage.EXTRACTION_COMPLETE)).isEmptyFile();
    assertThat(plain)
      .isEqualTo(cached("some/nested/extracted"))
      .hasContent("plain");
  }

  @Test
  void fetch_and_extract_keeps_a_destination_that_another_process_completed_during_the_download() throws IOException {
    var destination = cached("some/nested/native.zip.extracted");
    var fetcher = textFetcher(url -> {
      try {
        Files.createDirectories(destination);
        Files.writeString(destination.resolve("hello.txt"), "shared");
        Files.writeString(destination.resolve(StaticResourceStorage.EXTRACTION_COMPLETE), "");
      } catch (IOException e) {
        throw new UncheckedIOException(e);
      }
      return zip("hello.txt", "ours");
    });

    var extracted = fetcher.fetchAndExtract("text", "some/nested/native.zip");

    assertThat(extracted).isEqualTo(destination);
    assertThat(extracted.resolve("hello.txt")).hasContent("shared");
    assertThat(extracted.resolve(StaticResourceStorage.EXTRACTION_COMPLETE)).isEmptyFile();
    assertThat(cached("some/nested/native.zip")).isRegularFile();
    try (var children = Files.list(destination.getParent())) {
      assertThat(children.map(path -> path.getFileName().toString()))
        .containsExactlyInAnyOrder("native.zip", "native.zip.extracted");
    }
  }

  @Test
  void publish_keeps_a_destination_that_is_already_complete() throws IOException {
    var destination = cached("some/nested/native.zip.extracted");
    var extracting = extractingDirectory(destination, "ours");
    Files.createDirectories(destination);
    Files.writeString(destination.resolve("hello.txt"), "shared");
    Files.writeString(destination.resolve(StaticResourceStorage.EXTRACTION_COMPLETE), "");

    StandaloneResourceFetcher.publishExtraction(extracting, destination);

    assertThat(destination.resolve("hello.txt")).hasContent("shared");
    assertThat(destination.resolve(StaticResourceStorage.EXTRACTION_COMPLETE)).isEmptyFile();
    assertThat(extracting).doesNotExist();
    try (var children = Files.list(destination.getParent())) {
      assertThat(children).containsExactlyInAnyOrder(destination);
    }
  }

  @Test
  void publish_replaces_an_incomplete_destination() throws IOException {
    var destination = cached("some/nested/native.zip.extracted");
    var extracting = extractingDirectory(destination, "ours");
    Files.createDirectories(destination);
    Files.writeString(destination.resolve("hello.txt"), "partial");

    StandaloneResourceFetcher.publishExtraction(extracting, destination);

    assertThat(destination.resolve("hello.txt")).hasContent("ours");
    assertThat(destination.resolve(StaticResourceStorage.EXTRACTION_COMPLETE)).isEmptyFile();
    assertThat(extracting).doesNotExist();
    try (var children = Files.list(destination.getParent())) {
      assertThat(children).containsExactlyInAnyOrder(destination);
    }
  }

  private static Path extractingDirectory(Path destination, String content) throws IOException {
    var extracting = destination.resolveSibling(".extracting-" + content);
    Files.createDirectories(extracting);
    Files.writeString(extracting.resolve("hello.txt"), content);
    Files.writeString(extracting.resolve(StaticResourceStorage.EXTRACTION_COMPLETE), "");
    return extracting;
  }

  @Test
  void fetch_and_extract_rejects_a_file_that_is_not_an_archive() {
    var fetcher = textFetcher(url -> "hello".getBytes(StandardCharsets.UTF_8));

    assertThatThrownBy(() -> fetcher.fetchAndExtract("text", "some/nested/file.txt"))
      .isInstanceOf(IllegalArgumentException.class)
      .hasMessage("Cannot extract 'some/nested/file.txt' for plugin 'text' because only zip and tar.gz resources are supported");
  }

  private StandaloneResourceFetcher textFetcher(StandaloneResourceFetcher.Downloader downloader) {
    return new StandaloneResourceFetcher(storage, downloader, key -> "text".equals(key)
      ? Optional.of(new CatalogEntry(TEXT_VERSION, TEXT_URL_PATTERN))
      : Optional.empty());
  }

  private Path cached(String resourcePath) {
    return storage.resolve(StandaloneResourceFetcher.ON_DEMAND_PLUGINS).resolve("text").resolve(TEXT_VERSION).resolve("resources").resolve(resourcePath);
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

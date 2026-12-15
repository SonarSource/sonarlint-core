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
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.apache.commons.codec.digest.DigestUtils;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.sonarsource.sonarlint.core.UserPaths;
import org.sonarsource.sonarlint.core.http.HttpClient;
import org.sonarsource.sonarlint.core.http.HttpClientProvider;
import org.sonarsource.sonarlint.core.plugin.resources.StandaloneResourceFetcher.CatalogEntry;
import org.sonarsource.sonarlint.core.plugin.source.binaries.BinariesArtifactSource;
import org.sonarsource.sonarlint.core.serverapi.plugins.StaticResource;
import org.sonarsource.sonarlint.core.serverconnection.storage.StaticResourceStorage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class StandaloneResourceFetcherTests {

  private static final String TEXT_JAR_URL =
    "https://binaries.sonarsource.com/Distribution/sonar-text-plugin/sonar-text-plugin-2.56.0.14025/plugin/sonar-text-plugin-2.56.0.14025.jar";
  private static final String TEXT_VERSION = "2.56.0.14025";
  private static final String RESOURCES_URL =
    "https://binaries.sonarsource.com/Distribution/sonar-text-plugin/sonar-text-plugin-2.56.0.14025/resources/";
  private static final String TEXT_RESOURCE_URL = RESOURCES_URL + "some/nested/file.txt";
  private static final String FILE = "some/nested/file.txt";
  private static final String ZIP = "some/nested/native.zip";

  @TempDir
  Path storage;

  private final List<String> requests = new ArrayList<>();

  @Test
  void fetch_downloads_from_the_resources_directory_of_the_exploded_zip() {
    var fetcher = serving(Map.of(FILE, bytes("hello")));

    var path = fetcher.fetch("text", FILE);

    assertThat(requests).containsExactly(TEXT_RESOURCE_URL);
    assertThat(path)
      .hasContent("hello")
      .isEqualTo(cached(FILE));
  }

  @Test
  void fetch_returns_a_cached_resource_without_downloading_again() {
    var fetcher = serving(Map.of(FILE, bytes("native")));

    var first = fetcher.fetch("text", FILE);
    var second = fetcher.fetch("text", FILE);

    assertThat(second).isEqualTo(first);
    assertThat(first).hasContent("native");
    assertThat(requests).hasSize(1);
  }

  @Test
  void fetch_downloads_when_the_resource_is_not_cached() {
    var fetcher = serving(Map.of(FILE, bytes("native")));
    assertThat(cached(FILE)).doesNotExist();

    var file = fetcher.fetch("text", FILE);

    assertThat(file)
      .isEqualTo(cached(FILE))
      .hasContent("native");
    assertThat(requests).hasSize(1);
  }

  @Test
  void fetch_encodes_spaces_in_the_resource_path() {
    var fetcher = serving(Map.of("some/my file.txt", bytes("hello")));

    fetcher.fetch("text", "some/my file.txt");

    assertThat(requests).containsExactly(RESOURCES_URL + "some/my%20file.txt");
  }

  @Test
  void fetch_keeps_each_plugin_version_apart() {
    var current = serving(TEXT_VERSION, Map.of(FILE, bytes("current")));
    var next = serving("2.57.0.14026", Map.of(FILE, bytes("next")));

    var currentFile = current.fetch("text", FILE);
    var nextFile = next.fetch("text", FILE);

    assertThat(currentFile).isEqualTo(cached(FILE)).hasContent("current");
    assertThat(nextFile)
      .isEqualTo(BinariesArtifactSource.versionDirectory(storage, "text", "2.57.0.14026").resolve("resources/some/nested/file.txt"))
      .hasContent("next");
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

    var path = fetcher(TEXT_VERSION, Map.of(FILE, bytes("plugin")), (url, target) -> StandaloneResourceFetcher.download(provider, url, target)).fetch("text", FILE);

    assertThat(path).hasContent("plugin");
  }

  @Test
  void fetch_fails_for_a_plugin_published_as_a_flat_jar() {
    var fetcher = catalogFetcher();

    assertThatThrownBy(() -> fetcher.fetch("cpp", FILE))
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

    var fetcher = fetcher(TEXT_VERSION, Map.of(FILE, bytes("plugin")), (url, target) -> StandaloneResourceFetcher.download(provider, url, target));

    assertThatThrownBy(() -> fetcher.fetch("text", FILE))
      .isInstanceOf(IllegalStateException.class)
      .hasMessage("Failed to download static resource: HTTP 404");
    assertThat(regularFiles(storage)).isEmpty();
  }

  @Test
  void fetch_fails_when_the_plugin_is_not_in_the_catalog() {
    var fetcher = catalogFetcher();

    assertThatThrownBy(() -> fetcher.fetch("java", FILE))
      .isInstanceOf(IllegalStateException.class)
      .hasMessage("Plugin 'java' is not available from binaries.sonarsource.com");
  }

  @Test
  void fetch_rejects_a_resource_path_that_leaves_the_resources_directory() {
    var fetcher = serving(Map.of(FILE, bytes("hello")));

    assertThatThrownBy(() -> fetcher.fetch("text", "some/../../file.txt"))
      .isInstanceOf(IllegalArgumentException.class)
      .hasMessage("Invalid static resource path: some/../../file.txt");
  }

  @Test
  void fetch_fails_without_any_request_for_a_resource_the_manifest_does_not_list() {
    var fetcher = serving(Map.of(FILE, bytes("hello")));

    assertThatThrownBy(() -> fetcher.fetch("text", "some/nested/other.txt"))
      .isInstanceOf(IllegalStateException.class)
      .hasMessage("Plugin 'text' has no static resource 'some/nested/other.txt'");
    assertThatThrownBy(() -> fetcher.fetchAndExtract("text", "some/nested/other.zip"))
      .isInstanceOf(IllegalStateException.class)
      .hasMessage("Plugin 'text' has no static resource 'some/nested/other.zip'");
    assertThat(requests).isEmpty();
  }

  @Test
  void fetch_fails_when_the_plugin_has_no_bundled_hashes() {
    var fetcher = new StandaloneResourceFetcher(storage, (url, target) -> write(target, bytes("hello")),
      key -> Optional.of(new CatalogEntry(TEXT_VERSION, TEXT_JAR_URL, null)));

    assertThatThrownBy(() -> fetcher.fetch("text", FILE))
      .isInstanceOf(IllegalStateException.class)
      .hasMessage("Plugin 'text' has no bundled hashes for its resources");
  }

  @Test
  void fetch_fails_and_stores_nothing_when_the_hash_does_not_match() throws IOException {
    var fetcher = fetcher(TEXT_VERSION, Map.of(FILE, bytes("expected")), (url, target) -> write(target, bytes("tampered")));

    assertThatThrownBy(() -> fetcher.fetch("text", FILE))
      .isInstanceOf(IllegalStateException.class)
      .hasMessageStartingWith("Static resource 'some/nested/file.txt' for plugin 'text' has SHA-256 " + DigestUtils.sha256Hex("tampered") + ", expected ");

    assertThat(cached(FILE)).doesNotExist();
    assertThat(regularFiles(storage)).isEmpty();
  }

  @Test
  void fetch_fails_and_stores_nothing_when_the_size_does_not_match() throws IOException {
    var fetcher = fetcher(TEXT_VERSION, Map.of(FILE, bytes("expected")), (url, target) -> write(target, bytes("expected and more")));

    assertThatThrownBy(() -> fetcher.fetch("text", FILE))
      .isInstanceOf(IllegalStateException.class)
      .hasMessage("Static resource 'some/nested/file.txt' for plugin 'text' has size 17, expected 8");

    assertThat(regularFiles(storage)).isEmpty();
  }

  @Test
  void fetch_downloads_again_a_cached_resource_that_does_not_match_the_hash() throws IOException {
    var fetcher = serving(Map.of(FILE, bytes("expected")));
    Files.createDirectories(cached(FILE).getParent());
    Files.writeString(cached(FILE), "corrupted");

    var file = fetcher.fetch("text", FILE);

    assertThat(file).hasContent("expected");
    assertThat(requests).hasSize(1);
  }

  @Test
  void fetch_and_extract_unpacks_a_zip() {
    var fetcher = serving(Map.of(ZIP, zip("hello.txt", "hello")));

    var extracted = fetcher.fetchAndExtract("text", ZIP);

    assertThat(extracted).isEqualTo(cached("some/nested/native.zip.extracted"));
    assertThat(extracted.resolve("hello.txt")).hasContent("hello");
    assertThat(extracted.resolve(StaticResourceStorage.EXTRACTION_COMPLETE)).isNotEmptyFile();
  }

  @Test
  void fetch_and_extract_reuses_a_completed_extraction() {
    var fetcher = serving(Map.of(ZIP, zip("hello.txt", "hello")));

    var extracted = fetcher.fetchAndExtract("text", ZIP);
    var again = fetcher.fetchAndExtract("text", ZIP);

    assertThat(again).isEqualTo(extracted);
    assertThat(again.resolve("hello.txt")).hasContent("hello");
    assertThat(again.resolve(StaticResourceStorage.EXTRACTION_COMPLETE)).hasContent(DigestUtils.sha256Hex(zip("hello.txt", "hello")));
    assertThat(requests).hasSize(1);
    assertThat(cached(ZIP)).isRegularFile();
  }

  @Test
  void fetch_and_extract_removes_stale_staging_leftovers_and_keeps_recent_ones() throws IOException {
    var destination = cached("some/nested/native.zip.extracted");
    Files.createDirectories(destination);
    Files.writeString(destination.resolve("hello.txt"), "hello");
    Files.writeString(destination.resolve(StaticResourceStorage.EXTRACTION_COMPLETE), DigestUtils.sha256Hex(zip("hello.txt", "hello")));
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

    var extracted = serving(Map.of(ZIP, zip("hello.txt", "hello"))).fetchAndExtract("text", ZIP);

    assertThat(extracted).isEqualTo(destination);
    assertThat(extracted.resolve("hello.txt")).hasContent("hello");
    assertThat(requests).isEmpty();
    assertThat(staleExtraction).doesNotExist();
    assertThat(staleDownload).doesNotExist();
    assertThat(currentExtraction.resolve("partial")).hasContent("partial");
    assertThat(currentDownload).hasContent("partial");
    assertThat(namedDownload).hasContent("keep");
    assertThat(notes).hasContent("keep");
  }

  @Test
  void fetch_and_extract_extracts_again_an_extraction_made_without_a_verified_archive() throws IOException {
    var destination = cached("some/nested/native.zip.extracted");
    Files.createDirectories(destination);
    Files.writeString(destination.resolve("hello.txt"), "unverified");
    // an empty marker is what extractions wrote before the archives were verified
    Files.writeString(destination.resolve(StaticResourceStorage.EXTRACTION_COMPLETE), "");
    var fetcher = serving(Map.of(ZIP, zip("hello.txt", "hello")));

    var extracted = fetcher.fetchAndExtract("text", ZIP);

    assertThat(extracted).isEqualTo(destination);
    assertThat(extracted.resolve("hello.txt")).hasContent("hello");
    assertThat(extracted.resolve(StaticResourceStorage.EXTRACTION_COMPLETE)).hasContent(DigestUtils.sha256Hex(zip("hello.txt", "hello")));
    assertThat(requests).hasSize(1);
  }

  @Test
  void fetch_and_extract_extracts_again_an_extraction_made_from_another_archive() throws IOException {
    var destination = cached("some/nested/native.zip.extracted");
    Files.createDirectories(destination);
    Files.writeString(destination.resolve("hello.txt"), "old");
    Files.writeString(destination.resolve(StaticResourceStorage.EXTRACTION_COMPLETE), DigestUtils.sha256Hex("another archive"));
    var fetcher = serving(Map.of(ZIP, zip("hello.txt", "hello")));

    var extracted = fetcher.fetchAndExtract("text", ZIP);

    assertThat(extracted.resolve("hello.txt")).hasContent("hello");
    assertThat(extracted.resolve(StaticResourceStorage.EXTRACTION_COMPLETE)).hasContent(DigestUtils.sha256Hex(zip("hello.txt", "hello")));
  }

  @ParameterizedTest
  @ValueSource(strings = {"some/nested/native.tar.gz", "some/nested/native.tgz"})
  void fetch_and_extract_unpacks_a_tar_gz(String resourcePath) {
    var fetcher = serving(Map.of(resourcePath, tarGz("hello.txt", "hello")));

    var extracted = fetcher.fetchAndExtract("text", resourcePath);

    assertThat(extracted).isEqualTo(cached(resourcePath + ".extracted"));
    assertThat(extracted.resolve("hello.txt")).hasContent("hello");
    assertThat(extracted.resolve(StaticResourceStorage.EXTRACTION_COMPLETE)).isNotEmptyFile();
  }

  @Test
  void fetch_and_extract_fails_when_the_archive_cannot_be_unpacked() throws IOException {
    var fetcher = serving(Map.of(ZIP, bytes("not-a-zip")));

    assertThatThrownBy(() -> fetcher.fetchAndExtract("text", ZIP))
      .isInstanceOf(UncheckedIOException.class)
      .hasMessage("Cannot extract 'some/nested/native.zip' for plugin 'text'");

    assertThat(cached(ZIP)).doesNotExist();
    assertThat(cached("some/nested/native.zip.extracted")).doesNotExist();
    assertThat(regularFiles(storage)).isEmpty();
  }

  @Test
  void fetch_and_extract_fails_and_stores_nothing_when_the_downloaded_archive_does_not_match_the_hash() throws IOException {
    var fetcher = fetcher(TEXT_VERSION, Map.of(ZIP, zip("hello.txt", "hello")), (url, target) -> write(target, zip("hello.txt", "tampered")));

    assertThatThrownBy(() -> fetcher.fetchAndExtract("text", ZIP))
      .isInstanceOf(IllegalStateException.class)
      .hasMessageStartingWith("Static resource 'some/nested/native.zip' for plugin 'text' has ");

    assertThat(cached(ZIP)).doesNotExist();
    assertThat(cached("some/nested/native.zip.extracted")).doesNotExist();
    assertThat(regularFiles(storage)).isEmpty();
  }

  @Test
  void fetch_and_extract_downloads_again_after_a_download_that_does_not_match_the_hash() {
    var valid = zip("hello.txt", "hello");
    var fetcher = fetcher(TEXT_VERSION, Map.of(ZIP, valid), (url, target) -> {
      requests.add(url);
      return write(target, requests.size() == 1 ? bytes("truncated") : valid);
    });
    assertThatThrownBy(() -> fetcher.fetchAndExtract("text", ZIP))
      .isInstanceOf(IllegalStateException.class);

    var extracted = fetcher.fetchAndExtract("text", ZIP);

    assertThat(requests).hasSize(2);
    assertThat(extracted.resolve("hello.txt")).hasContent("hello");
    assertThat(extracted.resolve(StaticResourceStorage.EXTRACTION_COMPLETE)).isNotEmptyFile();
  }

  @Test
  void fetch_and_extract_rejects_an_entry_outside_the_extraction() {
    var fetcher = serving(Map.of(ZIP, zip("../outside.txt", "escape")));

    assertThatThrownBy(() -> fetcher.fetchAndExtract("text", ZIP))
      .isInstanceOf(IllegalStateException.class)
      .hasMessageContaining("outside the target directory");

    assertThat(cached("some/nested/native.zip.extracted")).doesNotExist();
  }

  @Test
  void fetch_and_extract_caches_a_readable_download_when_writing_the_extraction_fails() {
    var fetcher = serving(Map.of(ZIP, unwritableZip()));

    assertThatThrownBy(() -> fetcher.fetchAndExtract("text", ZIP))
      .isInstanceOf(UncheckedIOException.class)
      .hasMessage("Cannot extract 'some/nested/native.zip' for plugin 'text'");
    assertThatThrownBy(() -> fetcher.fetchAndExtract("text", ZIP))
      .isInstanceOf(UncheckedIOException.class);

    assertThat(requests).hasSize(1);
    assertThat(cached(ZIP)).isRegularFile();
    assertThat(cached("some/nested/native.zip.extracted")).doesNotExist();
  }

  @Test
  void fetch_and_extract_keeps_a_readable_cached_archive_when_writing_the_extraction_fails() {
    var fetcher = serving(Map.of(ZIP, unwritableZip()));
    var archive = fetcher.fetch("text", ZIP);

    assertThatThrownBy(() -> fetcher.fetchAndExtract("text", ZIP))
      .isInstanceOf(UncheckedIOException.class)
      .hasMessage("Cannot extract 'some/nested/native.zip' for plugin 'text'");

    assertThat(requests).hasSize(1);
    assertThat(archive).isRegularFile();
    assertThat(cached("some/nested/native.zip.extracted")).doesNotExist();
  }

  @Test
  void fetch_and_extract_reuses_an_archive_cached_by_fetch() {
    var fetcher = serving(Map.of(ZIP, zip("hello.txt", "hello")));
    fetcher.fetch("text", ZIP);

    var extracted = fetcher.fetchAndExtract("text", ZIP);

    assertThat(requests).hasSize(1);
    assertThat(extracted.resolve("hello.txt")).hasContent("hello");
  }

  @Test
  void fetch_and_extract_downloads_again_when_the_cached_archive_does_not_match_the_hash() throws IOException {
    var fetcher = serving(Map.of(ZIP, zip("hello.txt", "hello")));
    Files.createDirectories(cached(ZIP).getParent());
    Files.writeString(cached(ZIP), "not-a-zip");

    var extracted = fetcher.fetchAndExtract("text", ZIP);

    assertThat(requests).hasSize(1);
    assertThat(extracted.resolve("hello.txt")).hasContent("hello");
    assertThat(cached(ZIP)).isRegularFile().isNotEmptyFile();
  }

  @Test
  void fetch_and_extract_keeps_each_archive_in_its_own_directory() {
    var fetcher = serving(Map.of(
      "some/nested/a.zip", zip("from-a.txt", "a"),
      "some/nested/b.zip", zip("from-b.txt", "b"),
      "some/nested/extracted", bytes("plain")));

    var first = fetcher.fetchAndExtract("text", "some/nested/a.zip");
    var second = fetcher.fetchAndExtract("text", "some/nested/b.zip");
    var plain = fetcher.fetch("text", "some/nested/extracted");

    assertThat(first).isEqualTo(cached("some/nested/a.zip.extracted"));
    assertThat(second).isEqualTo(cached("some/nested/b.zip.extracted"));
    assertThat(first.resolve("from-a.txt")).hasContent("a");
    assertThat(second.resolve("from-b.txt")).hasContent("b");
    assertThat(first.resolve(StaticResourceStorage.EXTRACTION_COMPLETE)).isNotEmptyFile();
    assertThat(second.resolve(StaticResourceStorage.EXTRACTION_COMPLETE)).isNotEmptyFile();
    assertThat(plain)
      .isEqualTo(cached("some/nested/extracted"))
      .hasContent("plain");
  }

  @Test
  void fetch_and_extract_keeps_a_destination_that_another_process_completed_during_the_download() throws IOException {
    var destination = cached("some/nested/native.zip.extracted");
    var content = zip("hello.txt", "ours");
    var fetcher = fetcher(TEXT_VERSION, Map.of(ZIP, content), (url, target) -> {
      try {
        Files.createDirectories(destination);
        Files.writeString(destination.resolve("hello.txt"), "shared");
        Files.writeString(destination.resolve(StaticResourceStorage.EXTRACTION_COMPLETE), "");
      } catch (IOException e) {
        throw new UncheckedIOException(e);
      }
      return write(target, content);
    });

    var extracted = fetcher.fetchAndExtract("text", ZIP);

    assertThat(extracted).isEqualTo(destination);
    assertThat(extracted.resolve("hello.txt")).hasContent("shared");
    assertThat(extracted.resolve(StaticResourceStorage.EXTRACTION_COMPLETE)).isEmptyFile();
    assertThat(cached(ZIP)).isRegularFile();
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
    var fetcher = serving(Map.of(FILE, bytes("hello")));

    assertThatThrownBy(() -> fetcher.fetchAndExtract("text", FILE))
      .isInstanceOf(IllegalArgumentException.class)
      .hasMessage("Cannot extract 'some/nested/file.txt' for plugin 'text' because only zip, tar.gz and tgz resources are supported");
  }

  /**
   * Serves the given files for the plugin version under test, recording every request in {@link #requests}. The manifest lists them.
   */
  private StandaloneResourceFetcher serving(Map<String, byte[]> files) {
    return serving(TEXT_VERSION, files);
  }

  private StandaloneResourceFetcher serving(String version, Map<String, byte[]> files) {
    return fetcher(version, files, (url, target) -> {
      requests.add(url);
      var path = URLDecoder.decode(url.substring(url.indexOf("/resources/") + "/resources/".length()), StandardCharsets.UTF_8);
      return write(target, files.get(path));
    });
  }

  private StandaloneResourceFetcher fetcher(String version, Map<String, byte[]> files, StandaloneResourceFetcher.Downloader downloader) {
    var jarUrl = TEXT_JAR_URL.replace(TEXT_VERSION, version);
    var manifest = new ResourcesManifest(version, new StaticResource("plugin/sonar-text-plugin-" + version + ".jar", DigestUtils.sha256Hex(""), 0),
      files.entrySet().stream().map(file -> new StaticResource(file.getKey(), DigestUtils.sha256Hex(file.getValue()), file.getValue().length)).toList());
    return new StandaloneResourceFetcher(storage, downloader, key -> "text".equals(key)
      ? Optional.of(new CatalogEntry(version, jarUrl, manifest))
      : Optional.empty());
  }

  private StandaloneResourceFetcher catalogFetcher() {
    var userPaths = mock(UserPaths.class);
    when(userPaths.getStorageRoot()).thenReturn(storage);
    return new StandaloneResourceFetcher(userPaths, mock(HttpClientProvider.class));
  }

  private Path cached(String resourcePath) {
    return BinariesArtifactSource.versionDirectory(storage, "text", TEXT_VERSION).resolve("resources").resolve(resourcePath);
  }

  private static byte[] bytes(String content) {
    return content.getBytes(StandardCharsets.UTF_8);
  }

  private static Path write(Path target, byte[] content) throws IOException {
    Files.createDirectories(target.getParent());
    var temporary = StaticResourceStorage.createDownloadTemporary(target.getParent());
    Files.write(temporary, content);
    return temporary;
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

  /**
   * A readable zip whose extraction fails on write: {@code a} is unpacked as a file, so {@code a/b} cannot be created.
   */
  private static byte[] unwritableZip() {
    var bytes = new ByteArrayOutputStream();
    try (var zip = new ZipOutputStream(bytes)) {
      zip.putNextEntry(new ZipEntry("a"));
      zip.write("file".getBytes(StandardCharsets.UTF_8));
      zip.closeEntry();
      zip.putNextEntry(new ZipEntry("a/b"));
      zip.write("nested".getBytes(StandardCharsets.UTF_8));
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

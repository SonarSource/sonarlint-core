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
      .isEqualTo(cached(FILE, bytes("hello")));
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
    assertThat(cached(FILE, bytes("native"))).doesNotExist();

    var file = fetcher.fetch("text", FILE);

    assertThat(file)
      .isEqualTo(cached(FILE, bytes("native")))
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

    assertThat(currentFile).isEqualTo(cached(FILE, bytes("current"))).hasContent("current");
    assertThat(nextFile)
      .isEqualTo(BinariesArtifactSource.versionDirectory(storage, "text", "2.57.0.14026").resolve("resources").resolve(DigestUtils.sha256Hex("next")).resolve("file.txt"))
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
    Files.createDirectories(cached(FILE, bytes("expected")).getParent());
    Files.writeString(cached(FILE, bytes("expected")), "corrupted");

    var file = fetcher.fetch("text", FILE);

    assertThat(file).hasContent("expected");
    assertThat(requests).hasSize(1);
  }

  @Test
  void fetch_and_extract_unpacks_a_zip_in_the_directory_named_after_its_hash() {
    var archive = zip("hello.txt", "hello");
    var fetcher = serving(Map.of(ZIP, archive));

    var extracted = fetcher.fetchAndExtract("text", ZIP);

    assertThat(extracted).isEqualTo(extracted(archive));
    assertThat(extracted.resolve("hello.txt")).hasContent("hello");
    assertThat(extracted.resolve(StaticResourceStorage.EXTRACTION_COMPLETE)).isEmptyFile();
    assertThat(cached(ZIP, archive)).isRegularFile();
  }

  @Test
  void fetch_and_extract_reuses_a_completed_extraction_without_any_request() {
    var fetcher = serving(Map.of(ZIP, zip("hello.txt", "hello")));

    var extracted = fetcher.fetchAndExtract("text", ZIP);
    var again = fetcher.fetchAndExtract("text", ZIP);

    assertThat(again).isEqualTo(extracted);
    assertThat(again.resolve("hello.txt")).hasContent("hello");
    assertThat(requests).hasSize(1);
  }

  @Test
  void fetch_and_extract_removes_stale_staging_leftovers_and_keeps_recent_ones() throws IOException {
    var archive = zip("hello.txt", "hello");
    var destination = extracted(archive);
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

    var result = serving(Map.of(ZIP, archive)).fetchAndExtract("text", ZIP);

    assertThat(result).isEqualTo(destination);
    assertThat(result.resolve("hello.txt")).hasContent("hello");
    assertThat(requests).isEmpty();
    assertThat(staleExtraction).doesNotExist();
    assertThat(staleDownload).doesNotExist();
    assertThat(currentExtraction.resolve("partial")).hasContent("partial");
    assertThat(currentDownload).hasContent("partial");
    assertThat(namedDownload).hasContent("keep");
    assertThat(notes).hasContent("keep");
  }

  @Test
  void an_extraction_made_before_the_resources_were_content_addressed_is_never_reused() throws IOException {
    var archive = zip("hello.txt", "hello");
    var legacy = BinariesArtifactSource.versionDirectory(storage, "text", TEXT_VERSION).resolve("resources").resolve(ZIP + ".extracted");
    Files.createDirectories(legacy);
    Files.writeString(legacy.resolve("hello.txt"), "unverified");
    Files.writeString(legacy.resolve(StaticResourceStorage.EXTRACTION_COMPLETE), "");

    var extracted = serving(Map.of(ZIP, archive)).fetchAndExtract("text", ZIP);

    assertThat(extracted).isEqualTo(extracted(archive));
    assertThat(extracted.resolve("hello.txt")).hasContent("hello");
    assertThat(legacy.resolve("hello.txt")).hasContent("unverified");
  }

  @ParameterizedTest
  @ValueSource(strings = {"some/nested/native.tar.gz", "some/nested/native.tgz"})
  void fetch_and_extract_unpacks_a_tar_gz(String resourcePath) {
    var archive = tarGz("hello.txt", "hello");
    var fetcher = serving(Map.of(resourcePath, archive));

    var extracted = fetcher.fetchAndExtract("text", resourcePath);

    assertThat(extracted).isEqualTo(extracted(archive));
    assertThat(extracted.resolve("hello.txt")).hasContent("hello");
    assertThat(extracted.resolve(StaticResourceStorage.EXTRACTION_COMPLETE)).isEmptyFile();
  }

  @Test
  void fetch_and_extract_fails_when_the_archive_cannot_be_unpacked() throws IOException {
    var invalid = bytes("not-a-zip");
    var fetcher = serving(Map.of(ZIP, invalid));

    assertThatThrownBy(() -> fetcher.fetchAndExtract("text", ZIP))
      .isInstanceOf(UncheckedIOException.class)
      .hasMessage("Cannot extract 'some/nested/native.zip' for plugin 'text'");

    assertThat(extracted(invalid)).doesNotExist();
    assertThat(regularFiles(extracted(invalid).getParent())).extracting(path -> path.getFileName().toString()).containsExactly("native.zip");
  }

  @Test
  void fetch_and_extract_fails_and_stores_nothing_when_the_downloaded_archive_does_not_match_the_hash() throws IOException {
    var fetcher = fetcher(TEXT_VERSION, Map.of(ZIP, zip("hello.txt", "hello")), (url, target) -> write(target, zip("hello.txt", "tampered")));

    assertThatThrownBy(() -> fetcher.fetchAndExtract("text", ZIP))
      .isInstanceOf(IllegalStateException.class)
      .hasMessageStartingWith("Static resource 'some/nested/native.zip' for plugin 'text' has ");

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
    assertThat(extracted.resolve(StaticResourceStorage.EXTRACTION_COMPLETE)).exists();
  }

  @Test
  void fetch_and_extract_rejects_an_entry_outside_the_extraction() {
    var archive = zip("../outside.txt", "escape");
    var fetcher = serving(Map.of(ZIP, archive));

    assertThatThrownBy(() -> fetcher.fetchAndExtract("text", ZIP))
      .isInstanceOf(IllegalStateException.class)
      .hasMessageContaining("outside the target directory");

    assertThat(extracted(archive)).doesNotExist();
  }

  @Test
  void fetch_and_extract_keeps_the_verified_archive_when_writing_the_extraction_fails() {
    var archive = unwritableZip();
    var fetcher = serving(Map.of(ZIP, archive));

    assertThatThrownBy(() -> fetcher.fetchAndExtract("text", ZIP))
      .isInstanceOf(UncheckedIOException.class)
      .hasMessage("Cannot extract 'some/nested/native.zip' for plugin 'text'");
    assertThatThrownBy(() -> fetcher.fetchAndExtract("text", ZIP))
      .isInstanceOf(UncheckedIOException.class);

    assertThat(requests).hasSize(1);
    assertThat(cached(ZIP, archive)).isRegularFile();
    assertThat(extracted(archive)).doesNotExist();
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
    var archive = zip("hello.txt", "hello");
    var fetcher = serving(Map.of(ZIP, archive));
    Files.createDirectories(cached(ZIP, archive).getParent());
    Files.writeString(cached(ZIP, archive), "not-a-zip");

    var extracted = fetcher.fetchAndExtract("text", ZIP);

    assertThat(requests).hasSize(1);
    assertThat(extracted.resolve("hello.txt")).hasContent("hello");
    assertThat(cached(ZIP, archive)).hasBinaryContent(archive);
  }

  @Test
  void fetch_and_extract_keeps_each_archive_in_its_own_directory() {
    var a = zip("from-a.txt", "a");
    var b = zip("from-b.txt", "b");
    var plain = bytes("plain");
    var fetcher = serving(Map.of("some/nested/a.zip", a, "some/nested/b.zip", b, "some/nested/extracted", plain));

    var first = fetcher.fetchAndExtract("text", "some/nested/a.zip");
    var second = fetcher.fetchAndExtract("text", "some/nested/b.zip");
    var file = fetcher.fetch("text", "some/nested/extracted");

    assertThat(first).isEqualTo(extracted(a));
    assertThat(second).isEqualTo(extracted(b));
    assertThat(first.resolve("from-a.txt")).hasContent("a");
    assertThat(second.resolve("from-b.txt")).hasContent("b");
    assertThat(file).isEqualTo(cached("some/nested/extracted", plain)).hasContent("plain");
  }

  @Test
  void a_marker_written_by_another_process_never_replaces_the_verified_content() throws IOException {
    // another process, such as an older IDE, left an empty marker in the directory of the old layout: it is not ours to trust
    var archive = zip("hello.txt", "ours");
    var other = BinariesArtifactSource.versionDirectory(storage, "text", TEXT_VERSION).resolve("resources").resolve(ZIP + ".extracted");
    var fetcher = fetcher(TEXT_VERSION, Map.of(ZIP, archive), (url, target) -> {
      try {
        Files.createDirectories(other);
        Files.writeString(other.resolve("hello.txt"), "shared");
        Files.writeString(other.resolve(StaticResourceStorage.EXTRACTION_COMPLETE), "");
      } catch (IOException e) {
        throw new UncheckedIOException(e);
      }
      return write(target, archive);
    });

    var extracted = fetcher.fetchAndExtract("text", ZIP);

    assertThat(extracted).isEqualTo(extracted(archive));
    assertThat(extracted.resolve("hello.txt")).hasContent("ours");
  }

  @Test
  void an_extraction_completed_by_another_process_during_the_download_is_kept_and_has_the_same_content() throws IOException {
    var archive = zip("hello.txt", "ours");
    var destination = extracted(archive);
    var fetcher = fetcher(TEXT_VERSION, Map.of(ZIP, archive), (url, target) -> {
      try {
        // the same archive extracted concurrently: the directory is named after its hash, so it has the same content
        Files.createDirectories(destination);
        Files.writeString(destination.resolve("hello.txt"), "ours");
        Files.writeString(destination.resolve(StaticResourceStorage.EXTRACTION_COMPLETE), "");
      } catch (IOException e) {
        throw new UncheckedIOException(e);
      }
      return write(target, archive);
    });

    var extracted = fetcher.fetchAndExtract("text", ZIP);

    assertThat(extracted).isEqualTo(destination);
    assertThat(extracted.resolve("hello.txt")).hasContent("ours");
    try (var children = Files.list(destination.getParent())) {
      assertThat(children.map(path -> path.getFileName().toString()))
        .containsExactlyInAnyOrder("native.zip", "extracted");
    }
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

  private Path cached(String resourcePath, byte[] content) {
    var filename = resourcePath.substring(resourcePath.lastIndexOf('/') + 1);
    return resources(content).resolve(filename);
  }

  private Path extracted(byte[] archive) {
    return resources(archive).resolve("extracted");
  }

  private Path resources(byte[] content) {
    return BinariesArtifactSource.versionDirectory(storage, "text", TEXT_VERSION).resolve("resources").resolve(DigestUtils.sha256Hex(content));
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

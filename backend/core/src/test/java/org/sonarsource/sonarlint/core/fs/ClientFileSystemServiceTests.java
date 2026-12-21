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
package org.sonarsource.sonarlint.core.fs;

import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.sonarsource.sonarlint.core.rpc.protocol.SonarLintRpcClient;
import org.sonarsource.sonarlint.core.rpc.protocol.backend.file.DidUpdateFileSystemParams;
import org.sonarsource.sonarlint.core.rpc.protocol.client.fs.ListFilesResponse;
import org.sonarsource.sonarlint.core.rpc.protocol.common.ClientFileDto;
import org.sonarsource.sonarlint.core.telemetry.TelemetryService;
import org.springframework.context.ApplicationEventPublisher;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ClientFileSystemServiceTests {

  private final List<ClientFileSystemService> services = new ArrayList<>();

  @AfterEach
  void tearDown() {
    services.forEach(ClientFileSystemService::shutdown);
  }

  @Test
  void should_prefer_an_exact_match_over_an_escaped_alias(@TempDir Path dir) {
    var requested = dir.resolve("@slot").toUri();
    var service = index(requested, URI.create(requested.toString().replace("@slot", "%40slot")));

    assertThat(service.groupFilesByConfigScope(Set.of(requested))).isEqualTo(Map.of("scope", Set.of(requested)));
  }

  @Test
  void should_keep_the_indexed_uri_and_ignore_unknown_files_in_a_batch(@TempDir Path dir) {
    var requested = dir.resolve("(group)").toUri();
    var escaped = URI.create(requested.toString().replace("(group)", "%28group%29"));
    var service = index(escaped, dir.resolve("unrelated").toUri());

    assertThat(service.groupFilesByConfigScope(Set.of(requested, dir.resolve("unknown").toUri())))
      .isEqualTo(Map.of("scope", Set.of(escaped)));
  }

  @ParameterizedTest
  @ValueSource(strings = {"untitled:/C:/probe", "file:probe", "file:///C:/bad%00path", "file://host/C:/probe", "file:///C:/probe?q", "file:///C:/probe#fragment"})
  void should_ignore_uris_that_do_not_identify_a_local_path(String value) {
    var other = URI.create(value);
    var local = URI.create("file:///C:/probe");

    assertThat(index(other).groupFilesByConfigScope(Set.of(local))).isEmpty();
    assertThat(index(local).groupFilesByConfigScope(Set.of(other))).isEmpty();
  }

  @Test
  @EnabledOnOs(OS.WINDOWS)
  void should_match_a_lowercase_drive_letter_in_an_escaped_client_uri() {
    var escaped = URI.create("file:///c:/%40slot/probe.ts");

    assertThat(index(escaped).groupFilesByConfigScope(Set.of(URI.create("file:///C:/@slot/probe.ts"))))
      .isEqualTo(Map.of("scope", Set.of(escaped)));
  }

  private ClientFileSystemService index(URI... uris) {
    var client = mock(SonarLintRpcClient.class);
    when(client.listFiles(any())).thenReturn(CompletableFuture.completedFuture(new ListFilesResponse(List.of())));
    var service = new ClientFileSystemService(client, mock(ApplicationEventPublisher.class), mock(OpenFilesRepository.class), mock(TelemetryService.class));
    services.add(service);
    var files = Arrays.stream(uris)
      .map(uri -> new ClientFileDto(uri, Path.of("probe"), "scope", false, null, null, null, null, true))
      .toList();
    service.didUpdateFileSystem(new DidUpdateFileSystemParams(files, List.of(), List.of()));
    return service;
  }
}

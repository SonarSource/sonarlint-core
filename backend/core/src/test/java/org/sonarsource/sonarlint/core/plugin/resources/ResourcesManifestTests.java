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

import java.util.List;
import org.junit.jupiter.api.Test;
import org.sonarsource.sonarlint.core.serverapi.plugins.StaticResource;

import static org.assertj.core.api.Assertions.assertThat;

class ResourcesManifestTests {

  @Test
  void loads_the_manifest_bundled_for_a_zip_plugin() {
    var manifest = ResourcesManifest.load("javascript").orElseThrow();

    assertThat(manifest.version()).isNotBlank();
    assertThat(manifest.jar().path()).startsWith("plugin/sonar-javascript-plugin-zip-").endsWith(".jar");
    assertThat(manifest.jar().hash()).hasSize(64);
    assertThat(manifest.jar().size()).isPositive();
    assertThat(manifest.resources()).isNotEmpty().allSatisfy(resource -> assertThat(resource.hash()).hasSize(64));
  }

  @Test
  void there_is_no_manifest_for_a_plugin_published_as_a_jar() {
    assertThat(ResourcesManifest.load("cpp")).isEmpty();
  }

  @Test
  void finds_a_resource_by_its_path_relative_to_the_resources_directory() {
    var resource = new StaticResource("linux-x64/bin/node.xz", "a".repeat(64), 12);
    var manifest = new ResourcesManifest("1.0", new StaticResource("plugin/p.jar", "b".repeat(64), 1), List.of(resource));

    assertThat(manifest.resource("linux-x64/bin/node.xz")).contains(resource);
    assertThat(manifest.resource("linux-x64/bin/other")).isEmpty();
    assertThat(manifest.resource("resources/linux-x64/bin/node.xz")).isEmpty();
  }
}

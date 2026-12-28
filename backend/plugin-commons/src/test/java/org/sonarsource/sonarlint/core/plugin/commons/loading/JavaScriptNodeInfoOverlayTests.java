/*
 * SonarLint Core - Plugin Commons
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
package org.sonarsource.sonarlint.core.plugin.commons.loading;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Properties;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class JavaScriptNodeInfoOverlayTests {

  private final PluginInstancesLoader loader = new PluginInstancesLoader(new PluginClassloaderFactory());

  @AfterEach
  void closeLoader() throws IOException {
    loader.close();
  }

  @Test
  void supplies_node_version_min_from_the_classloader_without_changing_the_stored_jar(@TempDir Path tmp) throws IOException {
    var jar = pluginJar(tmp, "node.min.version=20.12.0\nnode.recommended.versions=20.12.0,22.11.0\n");
    var original = Files.readAllBytes(jar);

    var defs = loader.defineClassloaders(Map.of("javascript", new PluginInfo("javascript").setJarFile(jar.toFile())));
    var files = defs.iterator().next().getFiles();

    assertThat(Files.readAllBytes(jar)).isEqualTo(original);
    assertThat(propertiesInJar(jar)).doesNotContainKey("node.version.min");
    assertThat(files).hasSize(2);
    assertThat(files.get(1)).isEqualTo(jar.toFile());
    assertThat(propertiesInJar(files.get(0).toPath()))
      .containsEntry("node.version.min", "20.12.0")
      .containsEntry("node.min.version", "20.12.0")
      .containsEntry("node.recommended.versions", "20.12.0,22.11.0");

    var classloaders = new PluginClassloaderFactory().create(getClass().getClassLoader(), defs);
    var classLoader = classloaders.values().iterator().next();
    try (var in = classLoader.getResourceAsStream("node-info.properties")) {
      assertThat(load(in)).containsEntry("node.version.min", "20.12.0");
    } finally {
      if (classLoader instanceof Closeable closeable) {
        closeable.close();
      }
    }
  }

  @Test
  void deletes_the_overlay_when_the_loader_closes(@TempDir Path tmp) throws IOException {
    var jar = pluginJar(tmp, "node.min.version=20.12.0\n");
    var overlay = loader.defineClassloaders(Map.of("javascript", new PluginInfo("javascript").setJarFile(jar.toFile())))
      .iterator().next().getFiles().get(0).toPath();

    loader.close();

    assertThat(overlay).doesNotExist();
    assertThat(jar).exists();
  }

  @Test
  void leaves_a_plugin_that_already_declares_node_version_min(@TempDir Path tmp) throws IOException {
    var jar = pluginJar(tmp, "node.min.version=20.12.0\nnode.version.min=18.0.0\n");

    var files = loader.defineClassloaders(Map.of("javascript", new PluginInfo("javascript").setJarFile(jar.toFile())))
      .iterator().next().getFiles();

    assertThat(files).containsExactly(jar.toFile());
  }

  @Test
  void leaves_a_javascript_plugin_that_does_not_declare_node_min_version(@TempDir Path tmp) throws IOException {
    var jar = pluginJar(tmp, "node.supported.versions=>=20\n");

    var files = loader.defineClassloaders(Map.of("javascript", new PluginInfo("javascript").setJarFile(jar.toFile())))
      .iterator().next().getFiles();

    assertThat(files).containsExactly(jar.toFile());
  }

  @Test
  void leaves_plugins_other_than_javascript(@TempDir Path tmp) throws IOException {
    var jar = pluginJar(tmp, "node.min.version=20.12.0\n");

    var files = loader.defineClassloaders(Map.of("java", new PluginInfo("java").setJarFile(jar.toFile())))
      .iterator().next().getFiles();

    assertThat(files).containsExactly(jar.toFile());
  }

  private static Path pluginJar(Path directory, String nodeInfo) throws IOException {
    var jar = directory.resolve("plugin.jar");
    try (var out = new JarOutputStream(Files.newOutputStream(jar))) {
      out.putNextEntry(new JarEntry("node-info.properties"));
      out.write(nodeInfo.getBytes(StandardCharsets.ISO_8859_1));
      out.closeEntry();
    }
    return jar;
  }

  private static Properties propertiesInJar(Path jar) throws IOException {
    try (var zip = new JarFile(jar.toFile());
      var in = zip.getInputStream(zip.getJarEntry("node-info.properties"))) {
      return load(in);
    }
  }

  private static Properties load(InputStream in) throws IOException {
    var properties = new Properties();
    properties.load(in);
    return properties;
  }
}

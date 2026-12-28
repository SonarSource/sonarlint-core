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
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import static org.assertj.core.api.Assertions.assertThat;

class JavaScriptNodeInfoOverlayTests {

  private static final String BRIDGE_NODE_INFO = "org/sonar/plugins/javascript/bridge/node-info.properties";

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
    var def = defs.iterator().next();

    assertThat(Files.readAllBytes(jar)).isEqualTo(original);
    assertThat(propertiesInJar(jar)).doesNotContainKey("node.version.min");
    assertThat(def.getFiles()).containsExactly(jar.toFile());
    assertThat(def.getResourceOverlay()).isNotNull();

    var classloaders = new PluginClassloaderFactory().create(getClass().getClassLoader(), defs);
    var classLoader = classloaders.values().iterator().next();
    try (var in = classLoader.getResourceAsStream("node-info.properties")) {
      assertThat(load(in))
        .containsEntry("node.version.min", "20.12.0")
        .containsEntry("node.min.version", "20.12.0")
        .containsEntry("node.recommended.versions", "20.12.0,22.11.0");
    } finally {
      if (classLoader instanceof Closeable closeable) {
        closeable.close();
      }
    }
  }

  @Test
  void keeps_the_package_node_info_of_a_fixed_javascript_plugin(@TempDir Path tmp) throws IOException {
    var packageNodeInfo = "node.supported.versions=20.12.0,22.11.0,24.0.0\n";
    var jar = pluginJar(tmp, "node.min.version=20.12.0\n", BRIDGE_NODE_INFO, packageNodeInfo);

    var defs = loader.defineClassloaders(Map.of("javascript", new PluginInfo("javascript").setJarFile(jar.toFile())));

    assertThat(defs.iterator().next().getResourceOverlay()).isNotNull();
    assertThat(propertiesInJar(jar, BRIDGE_NODE_INFO))
      .containsEntry("node.supported.versions", "20.12.0,22.11.0,24.0.0")
      .doesNotContainKey("node.version.min");

    var classloaders = new PluginClassloaderFactory().create(getClass().getClassLoader(), defs);
    var classLoader = classloaders.values().iterator().next();
    try {
      var rootResource = classLoader.getResource("node-info.properties");
      assertThat(rootResource).isNotNull();
      assertThat(rootResource.getProtocol()).isEqualTo("sonarlint");
      var packageResource = classLoader.getResource(BRIDGE_NODE_INFO);
      assertThat(packageResource).isNotNull();
      assertThat(packageResource.getProtocol()).isEqualTo("jar");
      assertThat(packageResource.getPath())
        .contains(jar.getFileName().toString())
        .endsWith("!/" + BRIDGE_NODE_INFO);
      try (var in = packageResource.openStream()) {
        assertThat(load(in))
          .containsEntry("node.supported.versions", "20.12.0,22.11.0,24.0.0")
          .doesNotContainKey("node.version.min");
      }
    } finally {
      if (classLoader instanceof Closeable closeable) {
        closeable.close();
      }
    }
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("pluginsThatDoNotNeedAnOverlay")
  void leaves_plugins_that_do_not_need_an_overlay(String caseName, String pluginKey, String nodeInfo, @TempDir Path tmp) throws IOException {
    var jar = pluginJar(tmp, nodeInfo);

    var def = loader.defineClassloaders(Map.of(pluginKey, new PluginInfo(pluginKey).setJarFile(jar.toFile())))
      .iterator().next();

    assertThat(def.getFiles()).as(caseName).containsExactly(jar.toFile());
    assertThat(def.getResourceOverlay()).as(caseName).isNull();
  }

  static Stream<Arguments> pluginsThatDoNotNeedAnOverlay() {
    return Stream.of(
      Arguments.of("javascript plugin that already declares node.version.min", "javascript", "node.min.version=20.12.0\nnode.version.min=18.0.0\n"),
      Arguments.of("javascript plugin that does not declare node.min.version", "javascript", "node.supported.versions=>=20\n"),
      Arguments.of("plugin other than javascript", "java", "node.min.version=20.12.0\n"));
  }

  private static Path pluginJar(Path directory, String nodeInfo) throws IOException {
    return pluginJar(directory, nodeInfo, null, null);
  }

  private static Path pluginJar(Path directory, String nodeInfo, String extraEntry, String extraContent) throws IOException {
    var jar = directory.resolve("plugin.jar");
    try (var out = new JarOutputStream(Files.newOutputStream(jar))) {
      writeEntry(out, "node-info.properties", nodeInfo);
      if (extraEntry != null) {
        writeEntry(out, extraEntry, extraContent);
      }
    }
    return jar;
  }

  private static void writeEntry(JarOutputStream out, String name, String content) throws IOException {
    out.putNextEntry(new JarEntry(name));
    out.write(content.getBytes(StandardCharsets.ISO_8859_1));
    out.closeEntry();
  }

  private static Properties propertiesInJar(Path jar) throws IOException {
    return propertiesInJar(jar, "node-info.properties");
  }

  private static Properties propertiesInJar(Path jar, String entryName) throws IOException {
    try (var zip = new JarFile(jar.toFile());
      var in = zip.getInputStream(zip.getJarEntry(entryName))) {
      return load(in);
    }
  }

  private static Properties load(InputStream in) throws IOException {
    var properties = new Properties();
    properties.load(in);
    return properties;
  }
}

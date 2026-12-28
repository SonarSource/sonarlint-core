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

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.Properties;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;
import java.util.zip.ZipException;

/**
 * SonarJS 11.1 through 12.4 reads {@code node.version.min} from the root {@code node-info.properties}, but that file
 * only defines {@code node.min.version}. {@code Version.parse(null)} then fails on plugin API 13.7 and later, so the
 * JavaScript analyzer does not start.
 * <p>
 * This builds a load-time copy of that file which adds {@code node.version.min} with the same value as
 * {@code node.min.version}. The copy is placed ahead of the stored plugin jar on the classloader. The stored jar is
 * left unchanged, because the synchronizer checks its hash against the server.
 * <p>
 * Remove this workaround once SonarQube Server 2026.5 LTA is no longer an active version. That LTA is the last active
 * line that still ships a broken plugin (SonarJS 12.3). Server 26.6 and later ship SonarJS 12.5 or newer and do not
 * need the overlay. 2026.1 LTA is also affected and stops being active on 2027-03-29, which is before 2026.5 drops out
 * (six months after the next LTA).
 */
final class JavaScriptNodeInfoOverlay {

  static final String JAVASCRIPT_PLUGIN_KEY = "javascript";
  private static final String NODE_INFO_ENTRY = "node-info.properties";
  private static final String DECLARED_MIN_VERSION = "node.min.version";
  private static final String READ_MIN_VERSION = "node.version.min";

  private JavaScriptNodeInfoOverlay() {
  }

  static Optional<Path> create(PluginInfo plugin) throws IOException {
    if (!JAVASCRIPT_PLUGIN_KEY.equals(plugin.getKey())) {
      return Optional.empty();
    }
    var patched = patchedProperties(plugin.getJarFile().toPath());
    if (patched.isEmpty()) {
      return Optional.empty();
    }
    var overlay = Files.createTempFile("sonarlint-javascript-node-info-", ".jar");
    try {
      writeOverlay(overlay, patched.get());
      return Optional.of(overlay);
    } catch (IOException e) {
      Files.deleteIfExists(overlay);
      throw e;
    }
  }

  private static Optional<byte[]> patchedProperties(Path jar) throws IOException {
    try (var zip = new JarFile(jar.toFile())) {
      var entry = zip.getJarEntry(NODE_INFO_ENTRY);
      if (entry == null) {
        return Optional.empty();
      }
      var properties = new Properties();
      try (var in = zip.getInputStream(entry)) {
        properties.load(in);
      }
      if (properties.getProperty(READ_MIN_VERSION) != null) {
        return Optional.empty();
      }
      var declared = properties.getProperty(DECLARED_MIN_VERSION);
      if (declared == null || declared.isBlank()) {
        return Optional.empty();
      }
      properties.setProperty(READ_MIN_VERSION, declared.strip());
      var out = new ByteArrayOutputStream();
      properties.store(out, "SLCORE-2915");
      return Optional.of(out.toByteArray());
    } catch (ZipException e) {
      return Optional.empty();
    }
  }

  private static void writeOverlay(Path overlay, byte[] properties) throws IOException {
    try (var out = new JarOutputStream(Files.newOutputStream(overlay))) {
      out.putNextEntry(new JarEntry(NODE_INFO_ENTRY));
      out.write(properties);
      out.closeEntry();
    }
  }
}

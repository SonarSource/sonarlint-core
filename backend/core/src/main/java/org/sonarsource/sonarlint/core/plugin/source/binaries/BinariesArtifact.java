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
package org.sonarsource.sonarlint.core.plugin.source.binaries;

import java.io.IOException;
import java.util.List;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import javax.annotation.Nullable;
import org.sonarsource.sonarlint.core.commons.api.SonarLanguage;
import org.sonarsource.sonarlint.core.commons.plugins.SonarArtifact;
import org.sonarsource.sonarlint.core.commons.plugins.SonarPlugin;
import org.sonarsource.sonarlint.core.commons.plugins.SonarPluginDependency;

@SuppressWarnings("java:S1192")
public final class BinariesArtifact {

  public static final BinariesArtifact CFAMILY_PLUGIN = new BinariesArtifact(SonarPlugin.C_FAMILY, "cfamily.version",
    "/CommercialDistribution/sonar-cfamily-plugin/sonar-cfamily-plugin-%s.jar", "ondemand/sonar-cpp-plugin.jar.asc");
  public static final BinariesArtifact CSHARP_OSS = new BinariesArtifact(SonarPlugin.CS_OSS, "cs.version",
    "/Distribution/sonar-csharp-plugin/sonar-csharp-plugin-%s.jar", "ondemand/sonar-cs-plugin.jar.asc");
  public static final BinariesArtifact OMNISHARP_MONO = new BinariesArtifact(SonarPluginDependency.OMNISHARP_MONO, "omnisharp.version",
    "/OmniSharp-Roslyn/%s/omnisharp-mono.tar.gz", "ondemand/omnisharp-mono.tar.gz.asc");
  public static final BinariesArtifact OMNISHARP_NET472 = new BinariesArtifact(SonarPluginDependency.OMNISHARP_NET472, "omnisharp.version",
    "/OmniSharp-Roslyn/%s/omnisharp-net472.tar.gz", "ondemand/omnisharp-net472.tar.gz.asc");
  public static final BinariesArtifact OMNISHARP_NET6 = new BinariesArtifact(SonarPluginDependency.OMNISHARP_NET6, "omnisharp.version",
    "/OmniSharp-Roslyn/%s/omnisharp-net6.0.tar.gz", "ondemand/omnisharp-net6.0.tar.gz.asc");

  private static final List<BinariesArtifact> CATALOG = List.of(CFAMILY_PLUGIN, CSHARP_OSS, OMNISHARP_MONO, OMNISHARP_NET472, OMNISHARP_NET6);

  /** System property to override the download URL pattern for all artifacts, e.g. for testing with a mock server. */
  public static final String PROPERTY_URL_PATTERN = "sonarlint.ondemand.url";
  public static final String MANIFEST_FILE_NAME = "manifest.json";

  private static final String PROPERTIES_FILE = "ondemand/plugins.properties";
  private static final String BINARIES_URL = "https://binaries.sonarsource.com";
  private static final Properties VERSIONS = loadVersions();
  private static final String TAR_GZ_EXTENSION = ".tar.gz";

  private final SonarArtifact artifact;
  private final String versionKey;
  private final String urlPattern;
  private final String signatureResourcePath;
  private final boolean exploded;
  @Nullable
  private final String fixedVersion;

  private BinariesArtifact(SonarArtifact artifact, String versionKey, String urlPattern, String signatureResourcePath) {
    this(artifact, versionKey, urlPattern, signatureResourcePath, false, null);
  }

  private BinariesArtifact(SonarArtifact artifact, String versionKey, String urlPattern, String signatureResourcePath, boolean exploded,
    @Nullable String fixedVersion) {
    this.artifact = artifact;
    this.versionKey = versionKey;
    this.urlPattern = urlPattern;
    this.signatureResourcePath = signatureResourcePath;
    this.exploded = exploded;
    this.fixedVersion = fixedVersion;
  }

  /**
   * Exploded plugin used by tests. It is absent from {@link #catalog()} and {@link #findByKey(String)}.
   */
  static BinariesArtifact explodedForTests(String key, String version, String urlPattern) {
    return new BinariesArtifact(testArtifact(key), key + ".version", urlPattern, "ondemand/unused.asc", true, version);
  }

  public static List<BinariesArtifact> catalog() {
    return CATALOG;
  }

  public static Optional<BinariesArtifact> findByKey(@Nullable String key) {
    return CATALOG.stream().filter(a -> a.artifactKey().equals(key)).findFirst();
  }

  public String version() {
    if (fixedVersion != null) {
      return fixedVersion;
    }
    if (!VERSIONS.containsKey(versionKey)) {
      throw new IllegalStateException("Version is not set in properties for " + artifactKey());
    }
    return VERSIONS.getProperty(versionKey);
  }

  public String urlPattern() {
    var base = System.getProperty(PROPERTY_URL_PATTERN, BINARIES_URL);
    return base + urlPattern;
  }

  public String artifactKey() {
    return artifact.getKey();
  }

  public String signatureResourcePath() {
    return signatureResourcePath;
  }

  public Set<SonarLanguage> getLanguages() {
    return artifact.getLanguages();
  }

  public boolean isArchive() {
    return urlPattern.endsWith(TAR_GZ_EXTENSION);
  }

  /**
   * ZIP plugins are published as an exploded tree: {@code plugin/<artifact>-<version>.jar} plus {@code manifest.json}.
   */
  public boolean isExploded() {
    return exploded;
  }

  public String downloadUrl() {
    return String.format(urlPattern(), version());
  }

  /**
   * URL of {@code manifest.json} beside the {@code plugin/} directory. Only exploded plugins have one.
   */
  public String manifestUrl() {
    if (!exploded) {
      throw new IllegalStateException("No manifest for " + artifactKey());
    }
    var jarUrl = urlPattern();
    var pluginSegment = "/plugin/";
    var index = jarUrl.lastIndexOf(pluginSegment);
    if (index < 0) {
      throw new IllegalStateException("Exploded plugin URL has no plugin directory: " + jarUrl);
    }
    return String.format(jarUrl.substring(0, index), version()) + "/" + MANIFEST_FILE_NAME;
  }

  public String jarFileName() {
    return "sonar-" + artifactKey() + "-plugin-" + version() + ".jar";
  }

  private static SonarArtifact testArtifact(String key) {
    return new SonarArtifact() {
      @Override
      public String getKey() {
        return key;
      }

      @Override
      public Set<SonarLanguage> getLanguages() {
        return Set.of(SonarLanguage.PHP);
      }
    };
  }

  private static Properties loadVersions() {
    try (var input = BinariesArtifact.class.getClassLoader().getResourceAsStream(PROPERTIES_FILE)) {
      if (input == null) {
        throw new IllegalStateException("Unable to find " + PROPERTIES_FILE + " on classpath");
      }
      var properties = new Properties();
      properties.load(input);
      return properties;
    } catch (IOException e) {
      throw new IllegalStateException("Error loading plugin versions from " + PROPERTIES_FILE, e);
    }
  }
}

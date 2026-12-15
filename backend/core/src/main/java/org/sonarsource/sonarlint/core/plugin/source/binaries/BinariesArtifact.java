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
import java.util.Arrays;
import java.util.EnumSet;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import javax.annotation.CheckForNull;
import javax.annotation.Nullable;
import org.sonarsource.sonarlint.core.commons.api.SonarLanguage;
import org.sonarsource.sonarlint.core.commons.plugins.SonarArtifact;
import org.sonarsource.sonarlint.core.commons.plugins.SonarPlugin;
import org.sonarsource.sonarlint.core.plugin.resources.ResourcesManifest;

/**
 * Analyzers published on binaries.sonarsource.com for languages at least one IDE enables in standalone mode.
 * Connected-only languages are provided by the server and are not listed here.
 * The Java analyzer is embedded by the IDEs and passed at startup. It is not downloaded from here.
 */
@SuppressWarnings("java:S1192")
public enum BinariesArtifact {

  CFAMILY_PLUGIN(SonarPlugin.C_FAMILY, "cfamily.plugin.version", "/CommercialDistribution/sonar-cfamily-plugin/sonar-cfamily-plugin-%s.jar",
    "ondemand/sonar-cpp-plugin.jar.asc"),
  CSHARP_OSS(SonarPlugin.CS_OSS, "csharp.plugin.version", "/Distribution/sonar-csharp-plugin/sonar-csharp-plugin-%s.jar",
    "ondemand/sonar-cs-plugin.jar.asc"),
  JS(SonarPlugin.JS, "javascript.plugin.version",
    "/Distribution/sonar-javascript-plugin-zip/sonar-javascript-plugin-zip-%s/plugin/sonar-javascript-plugin-zip-%s.jar"),
  PHP(SonarPlugin.PHP),
  PYTHON(SonarPlugin.PYTHON),
  KOTLIN(SonarPlugin.KOTLIN),
  RUBY(SonarPlugin.RUBY),
  GO(SonarPlugin.GO),
  WEB(SonarPlugin.WEB, "html"),
  XML(SonarPlugin.XML),
  TEXT(SonarPlugin.TEXT),
  IAC(SonarPlugin.IAC),
  VBNET_OSS(SonarPlugin.VBNET_OSS),
  // Published as an exploded ZIP: the plugin JAR next to the OmniSharp distributions it fetches as resources. Only downloaded for clients using OmniSharp.
  OMNISHARP(SonarPlugin.SONARLINT_OMNISHARP, "omnisharp.plugin.version",
    "/Distribution/sonarlint-omnisharp-plugin-zip/sonarlint-omnisharp-plugin-zip-%s/plugin/sonarlint-omnisharp-plugin-zip-%s.jar");

  /**
   * System property to override the base URL of every artifact, e.g. for testing with a mock server. An empty value
   * disables on-demand downloads: binaries then offers no artifact.
   */
  public static final String PROPERTY_URL_PATTERN = "sonarlint.ondemand.url";

  private static final String PROPERTIES_FILE = "ondemand/plugins.properties";
  private static final String BINARIES_URL = "https://binaries.sonarsource.com";
  private static final Properties VERSIONS = loadVersions();

  private final SonarArtifact artifact;
  private final String versionKey;
  private final String urlPattern;
  @Nullable
  private final String signatureResourcePath;

  /**
   * A plugin published under {@code /Distribution/sonar-<plugin key>-plugin/}.
   */
  BinariesArtifact(SonarPlugin plugin) {
    this(plugin, plugin.getKey());
  }

  /**
   * A plugin published under {@code /Distribution/sonar-<distributionName>-plugin/}, whose version is the
   * {@code <distributionName>.plugin.version} build property.
   */
  BinariesArtifact(SonarPlugin plugin, String distributionName) {
    this(plugin, distributionName + ".plugin.version",
      "/Distribution/sonar-" + distributionName + "-plugin/sonar-" + distributionName + "-plugin-%s.jar",
      "ondemand/sonar-" + distributionName + "-plugin.jar.asc");
  }

  /**
   * A plugin published as an exploded ZIP. Its JAR is checked against the hash listed in {@code ondemand/<plugin key>.resources.json}
   * instead of a bundled signature.
   */
  BinariesArtifact(SonarArtifact artifact, String versionKey, String urlPattern) {
    this(artifact, versionKey, urlPattern, null);
  }

  BinariesArtifact(SonarArtifact artifact, String versionKey, String urlPattern, @Nullable String signatureResourcePath) {
    this.artifact = artifact;
    this.versionKey = versionKey;
    this.urlPattern = urlPattern;
    this.signatureResourcePath = signatureResourcePath;
  }

  public static Optional<BinariesArtifact> findByKey(@Nullable String key) {
    return Arrays.stream(values()).filter(a -> a.artifactKey().equals(key)).findFirst();
  }

  public static boolean areDownloadsDisabled() {
    var baseUrl = System.getProperty(PROPERTY_URL_PATTERN);
    return baseUrl != null && baseUrl.isBlank();
  }

  public String version() {
    if (!VERSIONS.containsKey(versionKey)) {
      throw new IllegalStateException("Version is not set in properties for " + artifactKey());
    }
    return VERSIONS.getProperty(versionKey);
  }

  public String urlPattern() {
    var base = System.getProperty(PROPERTY_URL_PATTERN, BINARIES_URL);
    return base + urlPattern;
  }

  /**
   * Download URL with the catalog version filled into every {@code %s} of {@link #urlPattern()}.
   */
  public String downloadUrl() {
    return formatUrl(urlPattern(), version());
  }

  static String formatUrl(String pattern, String version) {
    return String.format(pattern, version, version);
  }

  public String artifactKey() {
    return artifact.getKey();
  }

  /**
   * The bundled integrity manifest of a plugin published as an exploded ZIP, whose JAR is checked against it. Empty for a plugin
   * checked against a bundled PGP signature: the way an artifact is verified is declared once, by its constructor, never inferred
   * from the files that happen to be bundled.
   */
  public Optional<ResourcesManifest> manifest() {
    if (signatureResourcePath != null) {
      return Optional.empty();
    }
    return Optional.of(ResourcesManifest.load(artifactKey())
      .orElseThrow(() -> new IllegalStateException("No bundled resources manifest for the ZIP plugin " + artifactKey())));
  }

  /**
   * The bundled PGP signature of a plugin that is not a ZIP plugin.
   */
  @CheckForNull
  public String signatureResourcePath() {
    return signatureResourcePath;
  }

  /**
   * The languages this artifact is offered for: its own, or for a plugin with none, those of the plugins it depends on
   * (the OmniSharp plugin analyzes the languages of the C# plugins).
   */
  public Set<SonarLanguage> getLanguages() {
    if (hasOwnLanguageStatus()) {
      return artifact.getLanguages();
    }
    var languages = EnumSet.noneOf(SonarLanguage.class);
    if (artifact instanceof SonarPlugin plugin) {
      plugin.getDependencies().stream()
        .flatMap(dependency -> dependency.anyRequiredArtifacts().stream())
        .forEach(required -> languages.addAll(required.getLanguages()));
    }
    return languages;
  }

  /**
   * Whether this artifact owns languages, and so reports a status for each of them. A plugin without any only extends the
   * plugins it depends on, and reports no language status.
   */
  public boolean hasOwnLanguageStatus() {
    return !artifact.getLanguages().isEmpty();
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

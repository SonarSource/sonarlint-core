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
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import javax.annotation.Nullable;
import org.sonarsource.sonarlint.core.commons.api.SonarLanguage;
import org.sonarsource.sonarlint.core.commons.plugins.SonarArtifact;
import org.sonarsource.sonarlint.core.commons.plugins.SonarPlugin;
import org.sonarsource.sonarlint.core.commons.plugins.SonarPluginDependency;

@SuppressWarnings("java:S1192")
public enum BinariesArtifact {

  CFAMILY_PLUGIN(SonarPlugin.C_FAMILY, "cfamily.version", "/CommercialDistribution/sonar-cfamily-plugin/sonar-cfamily-plugin-%s.jar",
    "ondemand/sonar-cpp-plugin.jar.asc"),
  CSHARP_OSS(SonarPlugin.CS_OSS, "cs.version", "/Distribution/sonar-csharp-plugin/sonar-csharp-plugin-%s.jar",
    "ondemand/sonar-cs-plugin.jar.asc"),
  JAVA(SonarPlugin.JAVA, "java.version", "/Distribution/sonar-java-plugin/sonar-java-plugin-%s.jar",
    "ondemand/sonar-java-plugin.jar.asc"),
  JS(SonarPlugin.JS, "javascript.version", "/Distribution/sonar-javascript-plugin/sonar-javascript-plugin-%s.jar",
    "ondemand/sonar-javascript-plugin.jar.asc"),
  PHP(SonarPlugin.PHP, "php.version", "/Distribution/sonar-php-plugin/sonar-php-plugin-%s.jar",
    "ondemand/sonar-php-plugin.jar.asc"),
  PYTHON(SonarPlugin.PYTHON, "python.version", "/Distribution/sonar-python-plugin/sonar-python-plugin-%s.jar",
    "ondemand/sonar-python-plugin.jar.asc"),
  KOTLIN(SonarPlugin.KOTLIN, "kotlin.version", "/Distribution/sonar-kotlin-plugin/sonar-kotlin-plugin-%s.jar",
    "ondemand/sonar-kotlin-plugin.jar.asc"),
  RUBY(SonarPlugin.RUBY, "ruby.version", "/Distribution/sonar-ruby-plugin/sonar-ruby-plugin-%s.jar",
    "ondemand/sonar-ruby-plugin.jar.asc"),
  GO(SonarPlugin.GO, "go.version", "/Distribution/sonar-go-plugin/sonar-go-plugin-%s.jar",
    "ondemand/sonar-go-plugin.jar.asc"),
  WEB(SonarPlugin.WEB, "html.version", "/Distribution/sonar-html-plugin/sonar-html-plugin-%s.jar",
    "ondemand/sonar-html-plugin.jar.asc"),
  XML(SonarPlugin.XML, "xml.version", "/Distribution/sonar-xml-plugin/sonar-xml-plugin-%s.jar",
    "ondemand/sonar-xml-plugin.jar.asc"),
  TEXT(SonarPlugin.TEXT, "text.version", "/Distribution/sonar-text-plugin/sonar-text-plugin-%s.jar",
    "ondemand/sonar-text-plugin.jar.asc"),
  IAC(SonarPlugin.IAC, "iac.version", "/Distribution/sonar-iac-plugin/sonar-iac-plugin-%s.jar",
    "ondemand/sonar-iac-plugin.jar.asc"),
  SCALA(SonarPlugin.SCALA, "scala.version", "/Distribution/sonar-scala-plugin/sonar-scala-plugin-%s.jar",
    "ondemand/sonar-scala-plugin.jar.asc"),
  VBNET_OSS(SonarPlugin.VBNET_OSS, "vbnet.version", "/Distribution/sonar-vbnet-plugin/sonar-vbnet-plugin-%s.jar",
    "ondemand/sonar-vbnet-plugin.jar.asc"),
  ABAP(SonarPlugin.ABAP, "abap.version", "/CommercialDistribution/sonar-abap-plugin/sonar-abap-plugin-%s.jar",
    "ondemand/sonar-abap-plugin.jar.asc"),
  APEX(SonarPlugin.APEX, "apex.version", "/CommercialDistribution/sonar-apex-plugin/sonar-apex-plugin-%s.jar",
    "ondemand/sonar-apex-plugin.jar.asc"),
  COBOL(SonarPlugin.COBOL, "cobol.version", "/CommercialDistribution/sonar-cobol-plugin/sonar-cobol-plugin-%s.jar",
    "ondemand/sonar-cobol-plugin.jar.asc"),
  JCL(SonarPlugin.JCL, "jcl.version", "/CommercialDistribution/sonar-jcl-plugin/sonar-jcl-plugin-%s.jar",
    "ondemand/sonar-jcl-plugin.jar.asc"),
  PLI(SonarPlugin.PLI, "pli.version", "/CommercialDistribution/sonar-pli-plugin/sonar-pli-plugin-%s.jar",
    "ondemand/sonar-pli-plugin.jar.asc"),
  PLSQL(SonarPlugin.PLSQL, "plsql.version", "/CommercialDistribution/sonar-plsql-plugin/sonar-plsql-plugin-%s.jar",
    "ondemand/sonar-plsql-plugin.jar.asc"),
  RPG(SonarPlugin.RPG, "rpg.version", "/CommercialDistribution/sonar-rpg-plugin/sonar-rpg-plugin-%s.jar",
    "ondemand/sonar-rpg-plugin.jar.asc"),
  SWIFT(SonarPlugin.SWIFT, "swift.version", "/CommercialDistribution/sonar-swift-plugin/sonar-swift-plugin-%s.jar",
    "ondemand/sonar-swift-plugin.jar.asc"),
  TSQL(SonarPlugin.TSQL, "tsql.version", "/CommercialDistribution/sonar-tsql-plugin/sonar-tsql-plugin-%s.jar",
    "ondemand/sonar-tsql-plugin.jar.asc"),
  OMNISHARP_MONO(SonarPluginDependency.OMNISHARP_MONO, "omnisharp.version", "/OmniSharp-Roslyn/%s/omnisharp-mono.tar.gz",
    "ondemand/omnisharp-mono.tar.gz.asc"),
  OMNISHARP_NET472(SonarPluginDependency.OMNISHARP_NET472, "omnisharp.version", "/OmniSharp-Roslyn/%s/omnisharp-net472.tar.gz",
    "ondemand/omnisharp-net472.tar.gz.asc"),
  OMNISHARP_NET6(SonarPluginDependency.OMNISHARP_NET6, "omnisharp.version", "/OmniSharp-Roslyn/%s/omnisharp-net6.0.tar.gz",
    "ondemand/omnisharp-net6.0.tar.gz.asc");

  /** System property to override the download URL pattern for all artifacts, e.g. for testing with a mock server. */
  public static final String PROPERTY_URL_PATTERN = "sonarlint.ondemand.url";

  private static final String PROPERTIES_FILE = "ondemand/plugins.properties";
  private static final String BINARIES_URL = "https://binaries.sonarsource.com";
  private static final Properties VERSIONS = loadVersions();
  private static final String TAR_GZ_EXTENSION = ".tar.gz";

  private final SonarArtifact artifact;
  private final String versionKey;
  private final String urlPattern;
  private final String signatureResourcePath;

  BinariesArtifact(SonarArtifact artifact, String versionKey, String urlPattern, String signatureResourcePath) {
    this.artifact = artifact;
    this.versionKey = versionKey;
    this.urlPattern = urlPattern;
    this.signatureResourcePath = signatureResourcePath;
  }

  public static Optional<BinariesArtifact> findByKey(@Nullable String key) {
    return Arrays.stream(values()).filter(a -> a.artifactKey().equals(key)).findFirst();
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

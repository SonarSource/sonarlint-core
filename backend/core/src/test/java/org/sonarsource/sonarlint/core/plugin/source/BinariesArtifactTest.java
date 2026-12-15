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
package org.sonarsource.sonarlint.core.plugin.source;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.sonarsource.sonarlint.core.plugin.resources.ResourcesManifest;
import org.sonarsource.sonarlint.core.plugin.source.binaries.BinariesArtifact;
import uk.org.webcompere.systemstubs.jupiter.SystemStub;
import uk.org.webcompere.systemstubs.jupiter.SystemStubsExtension;
import uk.org.webcompere.systemstubs.properties.SystemProperties;

import static org.assertj.core.api.Assertions.assertThat;

@ExtendWith(SystemStubsExtension.class)
class BinariesArtifactTest {

  @SystemStub
  SystemProperties systemProperties;

  @Test
  void should_find_artifact_by_key() {
    var actual = BinariesArtifact.findByKey("cpp");

    assertThat(actual).contains(BinariesArtifact.CFAMILY_PLUGIN);
  }

  @Test
  void should_return_empty_for_unknown_key() {
    var actual = BinariesArtifact.findByKey("unknown");

    assertThat(actual).isEmpty();
  }

  @Test
  void should_return_empty_for_null_key() {
    var actual = BinariesArtifact.findByKey(null);

    assertThat(actual).isEmpty();
  }

  @Test
  void should_return_versions_from_properties() {
    assertThat(BinariesArtifact.CFAMILY_PLUGIN.version()).isEqualTo("6.87.0.114102");
    assertThat(BinariesArtifact.CSHARP_OSS.version()).isEqualTo("10.38.0.16364");
    assertThat(BinariesArtifact.PHP.version()).isEqualTo("4.3.0.27406");
    assertThat(BinariesArtifact.WEB.version()).isEqualTo("3.33.0.9779");
    assertThat(BinariesArtifact.VBNET_OSS.version()).isEqualTo("10.38.0.16364");
  }

  @Test
  void should_use_default_base_url() {
    var actual = BinariesArtifact.CFAMILY_PLUGIN.urlPattern();

    assertThat(actual).isEqualTo("https://binaries.sonarsource.com/CommercialDistribution/sonar-cfamily-plugin/sonar-cfamily-plugin-%s.jar");
  }

  @Test
  void should_use_overridden_base_url_when_system_property_set() {
    systemProperties.set(BinariesArtifact.PROPERTY_URL_PATTERN, "http://mock-server");

    var actual = BinariesArtifact.CFAMILY_PLUGIN.urlPattern();

    assertThat(actual).isEqualTo("http://mock-server/CommercialDistribution/sonar-cfamily-plugin/sonar-cfamily-plugin-%s.jar");
  }

  @Test
  void should_disable_downloads_only_for_an_empty_base_url() {
    assertThat(BinariesArtifact.areDownloadsDisabled()).isFalse();
    systemProperties.set(BinariesArtifact.PROPERTY_URL_PATTERN, "http://mock-server");
    assertThat(BinariesArtifact.areDownloadsDisabled()).isFalse();
    systemProperties.set(BinariesArtifact.PROPERTY_URL_PATTERN, "");
    assertThat(BinariesArtifact.areDownloadsDisabled()).isTrue();
  }

  @Test
  void should_return_artifact_key() {
    assertThat(BinariesArtifact.CFAMILY_PLUGIN.artifactKey()).isEqualTo("cpp");
  }

  @Test
  void should_return_correct_signature_resource_paths() {
    assertThat(BinariesArtifact.CFAMILY_PLUGIN.signatureResourcePath()).isEqualTo("ondemand/sonar-cpp-plugin.jar.asc");
    assertThat(BinariesArtifact.CSHARP_OSS.signatureResourcePath()).isEqualTo("ondemand/sonar-cs-plugin.jar.asc");
    assertThat(BinariesArtifact.OMNISHARP_MONO.signatureResourcePath()).isEqualTo("ondemand/omnisharp-mono.tar.gz.asc");
    assertThat(BinariesArtifact.OMNISHARP_NET472.signatureResourcePath()).isEqualTo("ondemand/omnisharp-net472.tar.gz.asc");
    assertThat(BinariesArtifact.OMNISHARP_NET6.signatureResourcePath()).isEqualTo("ondemand/omnisharp-net6.0.tar.gz.asc");
  }

  @Test
  void a_zip_plugin_is_checked_by_its_manifest_and_any_other_plugin_by_its_signature() {
    assertThat(BinariesArtifact.JS.manifest()).isPresent();
    assertThat(BinariesArtifact.CFAMILY_PLUGIN.manifest()).isEmpty();
  }

  @Test
  void a_plugin_checked_by_a_signature_has_no_bundled_manifest() {
    for (var artifact : BinariesArtifact.values()) {
      if (artifact.signatureResourcePath() != null) {
        assertThat(ResourcesManifest.load(artifact.artifactKey())).as(artifact.name()).isEmpty();
      }
    }
  }

  @Test
  void should_return_omnisharp_version_from_properties() {
    assertThat(BinariesArtifact.OMNISHARP_MONO.version()).isEqualTo("1.39.15.2-sonar");
    assertThat(BinariesArtifact.OMNISHARP_NET472.version()).isEqualTo("1.39.15.2-sonar");
    assertThat(BinariesArtifact.OMNISHARP_NET6.version()).isEqualTo("1.39.15.2-sonar");
  }

  @Test
  void should_fill_the_version_into_the_download_url() {
    assertThat(BinariesArtifact.CFAMILY_PLUGIN.downloadUrl())
      .isEqualTo("https://binaries.sonarsource.com/CommercialDistribution/sonar-cfamily-plugin/sonar-cfamily-plugin-6.87.0.114102.jar");
  }

  @Test
  void should_fill_the_version_when_the_base_url_is_overridden() {
    systemProperties.set(BinariesArtifact.PROPERTY_URL_PATTERN, "http://mock-server");

    assertThat(BinariesArtifact.CSHARP_OSS.downloadUrl())
      .isEqualTo("http://mock-server/Distribution/sonar-csharp-plugin/sonar-csharp-plugin-10.38.0.16364.jar");
  }

  @Test
  void should_derive_the_distribution_paths_from_the_plugin_key() {
    assertThat(BinariesArtifact.PYTHON.urlPattern())
      .isEqualTo("https://binaries.sonarsource.com/Distribution/sonar-python-plugin/sonar-python-plugin-%s.jar");
    assertThat(BinariesArtifact.PYTHON.signatureResourcePath()).isEqualTo("ondemand/sonar-python-plugin.jar.asc");
    assertThat(BinariesArtifact.WEB.urlPattern())
      .isEqualTo("https://binaries.sonarsource.com/Distribution/sonar-html-plugin/sonar-html-plugin-%s.jar");
    assertThat(BinariesArtifact.WEB.signatureResourcePath()).isEqualTo("ondemand/sonar-html-plugin.jar.asc");
  }

  /**
   * The build downloads one signature per artifact. Each artifact needs an execution with its URL, versioned by a property
   * that plugins.properties exposes, and its signature file name, or the signature check fails at runtime. The exception is a
   * ZIP plugin, whose JAR is checked against the hash bundled in its resources manifest instead.
   */
  @Test
  void every_artifact_has_its_signature_downloaded_by_the_build() throws IOException {
    var pom = Files.readString(Path.of("pom.xml"));
    var catalog = Files.readString(Path.of("src/main/resources/ondemand/plugins.properties"));
    for (var artifact : BinariesArtifact.values()) {
      if (artifact.signatureResourcePath() == null) {
        assertThat(ResourcesManifest.load(artifact.artifactKey())).as(artifact.name()).isPresent();
        continue;
      }
      var signatureFileName = Path.of(artifact.signatureResourcePath()).getFileName().toString();
      assertThat(pom).as(artifact.name()).contains("<outputFileName>" + signatureFileName + "</outputFileName>");
      var signatureUrl = Pattern.compile(Pattern.quote("<url>" + artifact.urlPattern()).replace("%s", "\\E\\$\\{([a-z.]+)\\}\\Q") + Pattern.quote(".asc</url>"));
      var matcher = signatureUrl.matcher(pom);
      assertThat(matcher.find()).as(artifact.name()).isTrue();
      assertThat(catalog).as(artifact.name()).contains("=${" + matcher.group(1) + "}");
    }
  }

  /**
   * Bumping the version of a ZIP plugin without regenerating its hashes with scripts/update-ondemand-resources.sh would make
   * every download fail its integrity check.
   */
  @Test
  void every_resources_manifest_is_generated_for_the_version_of_its_plugin() throws IOException {
    var manifests = new ArrayList<String>();
    try (var files = Files.list(Path.of("src/main/resources/ondemand"))) {
      files.map(file -> file.getFileName().toString()).filter(name -> name.endsWith(".resources.json")).forEach(manifests::add);
    }
    assertThat(manifests).isNotEmpty();
    for (var name : manifests) {
      var pluginKey = name.substring(0, name.length() - ".resources.json".length());
      var artifact = BinariesArtifact.findByKey(pluginKey);
      assertThat(artifact).as(name + " has a plugin").isPresent();
      var manifest = ResourcesManifest.load(pluginKey).orElseThrow();
      assertThat(manifest.version()).as(name).isEqualTo(artifact.get().version());
      assertThat(manifest.jar().path()).as(name).startsWith("plugin/").endsWith(manifest.version() + ".jar");
      assertThat(manifest.jar().hash()).as(name).matches("[0-9a-f]{64}");
      assertThat(manifest.jar().size()).as(name).isPositive();
      assertThat(artifact.get().downloadUrl()).as(name).endsWith("/" + manifest.jar().path());
      assertThat(artifact.get().signatureResourcePath()).as(name + " is checked by its hashes, not by a signature").isNull();
      assertThat(manifest.resources()).as(name).isNotEmpty().allSatisfy(resource -> {
        assertThat(resource.hash()).matches("[0-9a-f]{64}");
        assertThat(resource.size()).isNotNegative();
      });
    }
  }

  @Test
  void should_return_correct_omnisharp_url_patterns() {
    assertThat(BinariesArtifact.OMNISHARP_MONO.urlPattern())
      .isEqualTo("https://binaries.sonarsource.com/OmniSharp-Roslyn/%s/omnisharp-mono.tar.gz");
    assertThat(BinariesArtifact.OMNISHARP_NET472.urlPattern())
      .isEqualTo("https://binaries.sonarsource.com/OmniSharp-Roslyn/%s/omnisharp-net472.tar.gz");
    assertThat(BinariesArtifact.OMNISHARP_NET6.urlPattern())
      .isEqualTo("https://binaries.sonarsource.com/OmniSharp-Roslyn/%s/omnisharp-net6.0.tar.gz");
  }

}

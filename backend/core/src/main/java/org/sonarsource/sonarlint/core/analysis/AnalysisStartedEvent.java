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
package org.sonarsource.sonarlint.core.analysis;

import java.io.IOException;
import java.nio.charset.Charset;
import java.net.URI;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import org.sonarsource.sonarlint.core.analysis.api.ClientInputFile;
import org.sonarsource.sonarlint.core.commons.util.git.EditorContent;

import static java.util.Optional.ofNullable;
import static java.util.stream.Collectors.toMap;
import static java.util.stream.Collectors.toSet;

public class AnalysisStartedEvent {
  private final String configurationScopeId;
  private final UUID analysisId;
  private final List<ClientInputFile> files;
  private final Set<String> activeRuleKeys;

  public AnalysisStartedEvent(String configurationScopeId, UUID analysisId, List<ClientInputFile> files, Set<String> activeRuleKeys) {
    this.configurationScopeId = configurationScopeId;
    this.analysisId = analysisId;
    this.files = List.copyOf(files);
    this.activeRuleKeys = Set.copyOf(activeRuleKeys);
  }

  public Set<String> getActiveRuleKeys() {
    return activeRuleKeys;
  }

  public UUID getAnalysisId() {
    return analysisId;
  }

  public String getConfigurationScopeId() {
    return configurationScopeId;
  }

  public Map<Path, URI> getFileUrisByRelativePath() {
    return files.stream().collect(toMap(file -> Path.of(file.relativePath()), ClientInputFile::uri, (first, ignored) -> first));
  }

  public Set<URI> getFileUris() {
    return files.stream().map(ClientInputFile::uri).collect(toSet());
  }

  public Function<String, EditorContent> getEditorContentProvider() {
    // indexed once, as the content of each file of the analysis is looked up
    var dirtyFiles = files.stream()
      .filter(ClientInputFile::isDirty)
      .collect(toMap(ClientInputFile::relativePath, Function.identity(), (first, ignored) -> first));
    return path -> ofNullable(dirtyFiles.get(path))
      .map(file -> new EditorContent(getClientInputFileContent(file), ofNullable(file.getCharset()).orElseGet(Charset::defaultCharset)))
      .orElse(null);
  }

  private static String getClientInputFileContent(ClientInputFile clientInputFile) {
    try {
      return clientInputFile.contents();
    } catch (IOException e) {
      return "";
    }
  }
}

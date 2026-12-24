/*
 * SonarLint Core - Commons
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
package org.sonarsource.sonarlint.core.commons;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import javax.annotation.Nullable;
import org.eclipse.jgit.ignore.IgnoreNode;
import org.sonarsource.sonarlint.core.commons.log.SonarLintLogger;

import static org.eclipse.jgit.lib.Constants.GITIGNORE_FILENAME;

/**
 * The ignore rules applying to the files of a directory, which can be a sub folder of a Git repository. Not thread safe.
 */
public class SonarLintGitIgnore {
  private static final SonarLintLogger LOG = SonarLintLogger.get();

  private final IgnoreNode rootIgnoreNode;
  @Nullable
  private final Path workTree;
  private final String baseDirPrefix;
  private final Map<String, IgnoreNode> nestedIgnoreNodes = new HashMap<>();

  public SonarLintGitIgnore(IgnoreNode rootIgnoreNode) {
    this(rootIgnoreNode, null, "");
  }

  /**
   * @param rootIgnoreNode the rules of the root of the repository
   * @param workTree where to look for the nested ignore files, or {@code null} if there is none to read
   * @param baseDirPrefix the path of the directory relative to the root of the repository, with '/' separators and a
   * trailing one, or an empty string if it is the root
   */
  public SonarLintGitIgnore(IgnoreNode rootIgnoreNode, @Nullable Path workTree, String baseDirPrefix) {
    this.rootIgnoreNode = rootIgnoreNode;
    this.workTree = workTree;
    this.baseDirPrefix = baseDirPrefix;
  }

  public boolean isIgnored(Path clientRelativeFilePath) {
    var path = baseDirPrefix + clientRelativeFilePath.toString().replace("\\", "/");
    // As in Git, nothing can be included again below an ignored directory. The base directory and its parents are not
    // checked: when a user opens a folder, its files are expected to be analyzed even if the folder itself is ignored.
    for (var separator = path.indexOf('/', baseDirPrefix.length()); separator >= 0; separator = path.indexOf('/', separator + 1)) {
      if (matches(path.substring(0, separator), true)) {
        return true;
      }
    }
    return matches(path, false);
  }

  public boolean isFileIgnored(Path clientFileRelativePath) {
    return isIgnored(clientFileRelativePath);
  }

  /**
   * The closest ignore file having a matching rule wins.
   */
  private boolean matches(String path, boolean isDirectory) {
    var separator = path.lastIndexOf('/');
    while (separator >= 0) {
      var directory = path.substring(0, separator);
      var result = nestedIgnoreNodes.computeIfAbsent(directory, this::readIgnoreNode).checkIgnored(path.substring(separator + 1), isDirectory);
      if (result != null) {
        return result;
      }
      separator = path.lastIndexOf('/', separator - 1);
    }
    return Optional.ofNullable(rootIgnoreNode.checkIgnored(path, isDirectory)).orElse(false);
  }

  private IgnoreNode readIgnoreNode(String directory) {
    var ignoreNode = new IgnoreNode();
    if (workTree != null) {
      var ignoreFile = workTree.resolve(directory).resolve(GITIGNORE_FILENAME);
      if (Files.isRegularFile(ignoreFile)) {
        try (var inputStream = Files.newInputStream(ignoreFile)) {
          ignoreNode.parse(inputStream);
        } catch (IOException e) {
          LOG.warn("Unable to read {}", ignoreFile, e);
        }
      }
    }
    return ignoreNode;
  }

}

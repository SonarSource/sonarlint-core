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
package org.sonarsource.sonarlint.core.commons.util.git;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import javax.annotation.CheckForNull;
import javax.annotation.Nullable;
import org.apache.commons.io.FilenameUtils;
import org.apache.commons.lang3.StringUtils;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.eclipse.jgit.api.errors.JGitInternalException;
import org.eclipse.jgit.api.errors.NoHeadException;
import org.eclipse.jgit.diff.RawTextComparator;
import org.eclipse.jgit.ignore.IgnoreNode;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.lib.RepositoryBuilder;
import org.eclipse.jgit.revwalk.RevTree;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.transport.URIish;
import org.eclipse.jgit.treewalk.TreeWalk;
import org.sonar.scm.git.blame.RepositoryBlameCommand;
import org.sonarsource.sonarlint.core.commons.MultiFileBlameResult;
import org.sonarsource.sonarlint.core.commons.SonarLintGitIgnore;
import org.sonarsource.sonarlint.core.commons.log.SonarLintLogger;
import org.sonarsource.sonarlint.core.commons.util.git.exceptions.GitException;
import org.sonarsource.sonarlint.core.commons.util.git.exceptions.GitRepoNotFoundException;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.Optional.ofNullable;
import static org.eclipse.jgit.lib.Constants.GITIGNORE_FILENAME;

public class GitService {
  private static final SonarLintLogger LOG = SonarLintLogger.get();
  private static final int FILES_GIT_BLAME_TRIGGER_THRESHOLD = 10;
  private static final String GITHUB_HOST = "github.com";
  private static final String GITHUB_REPOSITORY_OWNER_ENV_VAR = "GITHUB_REPOSITORY_OWNER";
  private static final String GITHUB_SERVER_URL_ENV_VAR = "GITHUB_SERVER_URL";

  private final NativeGitLocator nativeGitLocator;

  GitService(NativeGitLocator nativeGitLocator) {
    this.nativeGitLocator = nativeGitLocator;
  }

  public static GitService create() {
    return new GitService(new NativeGitLocator());
  }

  public MultiFileBlameResult getBlameResult(Path projectBaseDir, Set<Path> projectBaseRelativeFilePaths, Set<URI> fileUris,
    @Nullable Function<String, EditorContent> editorContentProvider, Instant thresholdDate) {

    var nativeGitExecutable = nativeGitLocator.getNativeGitExecutable();
    if (nativeGitExecutable.isEmpty() || fileUris.size() >= FILES_GIT_BLAME_TRIGGER_THRESHOLD) {
      return blameEditorContentWithGitFilesBlameLibrary(projectBaseDir, projectBaseRelativeFilePaths, editorContentProvider);
    }
    return nativeGitExecutable.get().blame(projectBaseDir, fileUris, editorContentProvider, thresholdDate);
  }

  /**
   * The blame library only takes text, which it encodes in UTF-8. Content which cannot be given that way, because of the
   * encoding of its file, is compared afterwards with what was blamed on disk.
   */
  private static MultiFileBlameResult blameEditorContentWithGitFilesBlameLibrary(Path projectBaseDir, Set<Path> projectBaseRelativeFilePaths,
    @Nullable Function<String, EditorContent> editorContentProvider) {
    var utf8Contents = new HashMap<String, String>();
    var otherContents = new HashMap<Path, byte[]>();
    if (editorContentProvider != null) {
      for (var relativePath : projectBaseRelativeFilePaths) {
        var content = editorContentProvider.apply(relativePath.toString());
        if (content == null) {
          continue;
        }
        var bytes = content.toBytesMatching(projectBaseDir.resolve(relativePath));
        var utf8Text = new String(bytes, UTF_8);
        if (Arrays.equals(bytes, utf8Text.getBytes(UTF_8))) {
          utf8Contents.put(relativePath.toString(), utf8Text);
        } else {
          otherContents.put(relativePath, bytes);
        }
      }
    }
    var blameResult = blameWithGitFilesBlameLibrary(projectBaseDir, projectBaseRelativeFilePaths, utf8Contents::get);
    for (var entry : otherContents.entrySet()) {
      try {
        var contentOnDisk = Files.readAllBytes(projectBaseDir.resolve(entry.getKey()));
        blameResult = blameResult.withFileResult(entry.getKey(), result -> result.mappedTo(contentOnDisk, entry.getValue()));
      } catch (IOException e) {
        LOG.debug("Unable to read {}", entry.getKey(), e);
      }
    }
    return blameResult;
  }

  /**
   * The root of the work tree containing the given directory, as a real path, or {@code null} outside a non-bare
   * repository. A linked worktree is a work tree of its own.
   */
  @CheckForNull
  public static Path findWorkTreeRoot(Path dir) {
    var builder = new RepositoryBuilder().findGitDir(dir.toFile());
    if (builder.getGitDir() == null) {
      return null;
    }
    try {
      builder.setup();
      return builder.getWorkTree() == null ? null : builder.getWorkTree().toPath().toRealPath();
    } catch (IOException | IllegalArgumentException e) {
      LOG.debug("Unable to resolve the work tree of {}: {}", dir, e.getMessage());
      return null;
    }
  }

  @CheckForNull
  public static String getCommittedBlobId(Path file) {
    return getCommittedBlobIds(List.of(file)).get(file);
  }

  public static Map<Path, String> getCommittedBlobIds(Collection<Path> files) {
    var gitDirsByParent = new HashMap<Path, Optional<File>>();
    var filesByGitDir = new HashMap<File, List<Path>>();
    for (var file : files) {
      var parent = file.toAbsolutePath().normalize().getParent();
      if (parent != null) {
        gitDirsByParent.computeIfAbsent(parent, GitService::findGitDirectory)
          .ifPresent(gitDir -> filesByGitDir.computeIfAbsent(gitDir, ignored -> new ArrayList<>()).add(file));
      }
    }

    var blobIds = new HashMap<Path, String>();
    filesByGitDir.forEach((gitDir, paths) -> readCommittedBlobIds(gitDir, paths, blobIds));
    return blobIds;
  }

  private static Optional<File> findGitDirectory(Path parent) {
    try {
      return ofNullable(new RepositoryBuilder().findGitDir(parent.toFile()).getGitDir())
        .map(gitDir -> gitDir.toPath().toAbsolutePath().normalize().toFile());
    } catch (RuntimeException e) {
      LOG.debug("Unable to locate the Git repository for {}", parent, e);
      return Optional.empty();
    }
  }

  private static void readCommittedBlobIds(File gitDir, List<Path> files, Map<Path, String> blobIds) {
    try (var repository = new RepositoryBuilder().setGitDir(gitDir).setMustExist(true).build();
         var revWalk = new RevWalk(repository)) {
      if (repository.isBare()) {
        return;
      }
      var headId = repository.resolve(Constants.HEAD);
      if (headId == null) {
        return;
      }
      var tree = revWalk.parseCommit(headId).getTree();
      var workTree = repository.getWorkTree().toPath().toRealPath();
      for (var file : files) {
        readCommittedBlobId(repository, tree, workTree, file, blobIds);
      }
    } catch (IOException | RuntimeException e) {
      LOG.debug("Unable to read committed blobs from {}", gitDir, e);
    }
  }

  private static void readCommittedBlobId(Repository repository, RevTree tree, Path workTree, Path file, Map<Path, String> blobIds) {
    try {
      var absoluteFile = resolveCommittedFilePath(file);
      if (absoluteFile.startsWith(workTree) && !absoluteFile.equals(workTree)) {
        var relativePath = FilenameUtils.separatorsToUnix(workTree.relativize(absoluteFile).toString());
        ofNullable(findCommittedBlobId(repository, tree, relativePath)).ifPresent(blobId -> blobIds.put(file, blobId.name()));
      }
    } catch (IOException | RuntimeException e) {
      LOG.debug("Unable to read the committed blob for {}", file, e);
    }
  }

  private static Path resolveCommittedFilePath(Path file) throws IOException {
    var absoluteFile = file.toAbsolutePath();
    try {
      return absoluteFile.getParent().toRealPath().resolve(absoluteFile.getFileName());
    } catch (NoSuchFileException e) {
      return absoluteFile.normalize();
    }
  }

  // Could be optimized to only fetch VCS changed files matching the base dir
  // Currently, it finds all the files of the git repo, even when called against a subfolder
  public static Set<URI> getVCSChangedFiles(@Nullable Path baseDir) {
    if (baseDir == null) {
      return Set.of();
    }
    try (var repo = buildGitRepository(baseDir);
         var git = new Git(repo)) {
      var workTreePath = repo.getWorkTree().toPath();
      var status = git.status().call();
      var uncommitted = status.getUncommittedChanges().stream();
      var untracked = status.getUntracked().stream().filter(f -> !f.equals(GITIGNORE_FILENAME));
      return Stream.concat(uncommitted, untracked)
        .map(workTreePath::resolve)
        .filter(path -> path.normalize().startsWith(baseDir.normalize()))
        .map(Path::toUri)
        .collect(Collectors.toSet());
    } catch (GitAPIException | GitException | JGitInternalException e) {
      LOG.debug("Git repository access error: ", e);
      return Set.of();
    }
  }

  /**
   * Retrieves the Git remote URL for the origin remote from the repository.
   *
   * @param baseDir the base directory of the project
   * @return Optional containing the remote URL if found, empty otherwise
   */
  @CheckForNull
  public static String getRemoteUrl(@Nullable Path baseDir) {
    if (baseDir == null) {
      return null;
    }

    try (var gitRepo = buildGitRepository(baseDir)) {
      var config = gitRepo.getConfig();
      return config.getString("remote", "origin", "url");
    } catch (GitRepoNotFoundException e) {
      LOG.info("Git repository not found for {}", baseDir);
      return null;
    } catch (Exception e) {
      LOG.debug("Error retrieving remote URL for {}: {}", baseDir, e.getMessage());
      return null;
    }
  }

  /**
   * Resolves the GitHub organization owning the analyzed repository, following the same semantics as
   * SonarQube Server/Cloud, in order:
   * <ol>
   *   <li>by parsing the {@code remote.origin.url} of {@code baseDir}, if a remote is configured. If that remote
   *   does not point to {@code github.com}, no organization applies and the env var below is not consulted;</li>
   *   <li>otherwise, from the {@code GITHUB_REPOSITORY_OWNER} environment variable (set by GitHub Actions), but
   *   only when {@code GITHUB_SERVER_URL} is unset or points to public GitHub.</li>
   * </ol>
   */
  @CheckForNull
  public static String resolveGithubOrganization(@Nullable Path baseDir) {
    return resolveGithubOrganization(baseDir, System.getenv());
  }

  @CheckForNull
  static String resolveGithubOrganization(@Nullable Path baseDir, Map<String, String> env) {
    var remoteUrl = getRemoteUrl(baseDir);
    if (StringUtils.isNotBlank(remoteUrl)) {
      return extractGithubOrganization(remoteUrl);
    }
    var owner = env.get(GITHUB_REPOSITORY_OWNER_ENV_VAR);
    var serverUrl = env.get(GITHUB_SERVER_URL_ENV_VAR);
    if (StringUtils.isNotBlank(owner) && (StringUtils.isBlank(serverUrl) || isPublicGithubServer(serverUrl))) {
      return owner;
    }
    return null;
  }

  @CheckForNull
  private static String extractGithubOrganization(String remoteUrl) {
    try {
      var uri = new URIish(remoteUrl);
      var host = uri.getHost();
      var path = uri.getPath();
      if (host == null || path == null || !isGithubHost(host)) {
        return null;
      }
      var relativePath = StringUtils.stripStart(path, "/");
      var slashIndex = relativePath.indexOf('/');
      var organization = slashIndex == -1 ? relativePath : relativePath.substring(0, slashIndex);
      return organization.isEmpty() ? null : organization;
    } catch (URISyntaxException e) {
      return null;
    }
  }

  private static boolean isPublicGithubServer(String serverUrl) {
    try {
      var host = new URI(serverUrl.trim()).getHost();
      return host != null && isGithubHost(host);
    } catch (URISyntaxException e) {
      return false;
    }
  }

  private static boolean isGithubHost(String host) {
    return GITHUB_HOST.equalsIgnoreCase(host);
  }

  public static MultiFileBlameResult blameWithGitFilesBlameLibrary(Path projectBaseDir, Set<Path> projectBaseRelativeFilePaths,
    @Nullable UnaryOperator<String> fileContentProvider) {
    LOG.debug("Falling back to JGit");
    var startTime = System.currentTimeMillis();
    try (var gitRepo = buildGitRepository(projectBaseDir)) {
      var gitRepoRelativeProjectBaseDir = getRelativePath(gitRepo, projectBaseDir);

      var gitRepoRelativeFilePaths = projectBaseRelativeFilePaths.stream()
        .map(gitRepoRelativeProjectBaseDir::resolve)
        .map(Path::toString)
        .map(FilenameUtils::separatorsToUnix)
        .collect(Collectors.toSet());

      var blameCommand = new RepositoryBlameCommand(gitRepo)
        .setTextComparator(RawTextComparator.WS_IGNORE_ALL)
        .setMultithreading(true)
        .setFilePaths(gitRepoRelativeFilePaths);
      ofNullable(fileContentProvider)
        .ifPresent(provider -> blameCommand.setFileContentProvider(adaptToProjectBasedPath(provider, gitRepoRelativeProjectBaseDir)));

      try {
        var blameResult = blameCommand.call();
        var multiFileBlameResult = new MultiFileBlameResult(
          blameResult.getFileBlameByPath().entrySet().stream().collect(Collectors.toMap(Map.Entry::getKey, e -> new BlameResult(Arrays.asList(e.getValue().getCommitDates())))),
          gitRepoRelativeProjectBaseDir);
        LOG.debug("Blamed {} files in {}ms", projectBaseRelativeFilePaths.size(), System.currentTimeMillis() - startTime);
        return multiFileBlameResult;
      } catch (NoHeadException e) {
        // it means that the repository has no commits, so we can't get any blame information
        return MultiFileBlameResult.empty(gitRepoRelativeProjectBaseDir);
      } catch (GitAPIException e) {
        throw new IllegalStateException("Failed to blame repository files", e);
      }
    }
  }

  private static Path getRelativePath(Repository gitRepo, Path projectBaseDir) {
    var repoDir = gitRepo.isBare() ? gitRepo.getDirectory() : gitRepo.getWorkTree();
    return repoDir.toPath().relativize(projectBaseDir);
  }

  private static Repository buildGitRepository(Path basedir) {
    try {
      var repositoryBuilder = new RepositoryBuilder()
        .findGitDir(basedir.toFile());
      if (ofNullable(repositoryBuilder.getGitDir()).isEmpty()) {
        throw new GitRepoNotFoundException(basedir.toString());
      }

      var repository = repositoryBuilder.build();
      try (var objReader = repository.getObjectDatabase().newReader()) {
        // SONARSCGIT-2 Force initialization of shallow commits to avoid later concurrent modification issue
        objReader.getShallowCommits();
        return repository;
      }
    } catch (IOException e) {
      throw new IllegalStateException("Unable to open Git repository", e);
    }
  }

  /**
   * Assumes the supplied {@param baseDir} or some of its parents is a git repository.
   * If error occurs during parsing .gitignore file then an ignore node with no rules is created -> Files checked against this node will be considered as not ignored.
   */
  public static SonarLintGitIgnore createSonarLintGitIgnore(@Nullable Path baseDir) {
    if (baseDir == null) {
      return new SonarLintGitIgnore(new IgnoreNode());
    }
    try (var gitRepo = buildGitRepository(baseDir)) {
      return buildGitIgnore(gitRepo, baseDir);
    } catch (GitRepoNotFoundException e) {
      LOG.info("Git Repository not found for {}. The path {} is not in a Git repository", baseDir, e.getPath());
    } catch (Exception e) {
      LOG.warn("Error occurred while reading .gitignore file: ", e);
      LOG.warn("Building empty ignore node with no rules. Files checked against this node will be considered as not ignored.");
    }
    return new SonarLintGitIgnore(new IgnoreNode());
  }

  private static SonarLintGitIgnore buildGitIgnore(Repository repository, Path baseDir) throws IOException {
    var rootIgnoreNode = new IgnoreNode();
    if (repository.isBare()) {
      readGitIgnoreFileFromBareRepo(repository, rootIgnoreNode);
      return new SonarLintGitIgnore(rootIgnoreNode);
    }
    var workTree = repository.getWorkTree().toPath().toRealPath();
    try {
      readIgnoreFileFromNonBareRepo(repository, rootIgnoreNode);
    } catch (FileNotFoundException e) {
      LOG.info(".gitignore file was not found for {}", baseDir);
    }
    var realBaseDir = baseDir.toRealPath();
    if (!realBaseDir.startsWith(workTree) || realBaseDir.equals(workTree)) {
      return new SonarLintGitIgnore(rootIgnoreNode, workTree, "");
    }
    var baseDirPrefix = FilenameUtils.separatorsToUnix(workTree.relativize(realBaseDir).toString()) + "/";
    return new SonarLintGitIgnore(rootIgnoreNode, workTree, baseDirPrefix);
  }

  private static void readGitIgnoreFileFromBareRepo(Repository repository, IgnoreNode ignoreNode) throws IOException {
    var blobId = findCommittedBlobId(repository, GITIGNORE_FILENAME);
    if (blobId != null) {
      try (InputStream inputStream = repository.open(blobId).openStream()) {
        ignoreNode.parse(inputStream);
      }
    }
  }

  private static void readIgnoreFileFromNonBareRepo(Repository repository, IgnoreNode ignoreNode) throws IOException {
    var rootDir = repository.getWorkTree();
    var gitIgnoreFile = new File(rootDir, GITIGNORE_FILENAME);
    try (var inputStream = new FileInputStream(gitIgnoreFile)) {
      ignoreNode.parse(inputStream);
    }
  }

  /**
   * The blame command asks for files with paths relative to the repository, while the provider expects platform-based paths
   * relative to the project.
   */
  private static UnaryOperator<String> adaptToProjectBasedPath(UnaryOperator<String> provider, Path gitRepoRelativeProjectBaseDir) {
    return unixPath -> provider.apply(gitRepoRelativeProjectBaseDir.relativize(Path.of(unixPath)).toString());
  }

  @CheckForNull
  private static ObjectId findCommittedBlobId(Repository repository, String fileName) throws IOException {
    var headId = repository.resolve(Constants.HEAD);
    if (headId == null) {
      return null;
    }

    try (var revWalk = new RevWalk(repository)) {
      return findCommittedBlobId(repository, revWalk.parseCommit(headId).getTree(), fileName);
    }
  }

  @CheckForNull
  private static ObjectId findCommittedBlobId(Repository repository, RevTree tree, String fileName) throws IOException {
    try (var treeWalk = TreeWalk.forPath(repository, fileName, tree)) {
      return treeWalk == null || treeWalk.getFileMode(0).getObjectType() != Constants.OBJ_BLOB ? null : treeWalk.getObjectId(0);
    }
  }

}

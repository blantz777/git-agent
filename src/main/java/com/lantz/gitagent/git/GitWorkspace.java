package com.lantz.gitagent.git;

import com.lantz.gitagent.config.GitAgentProperties;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Manages the bare clone cache and the per-run working clones under {@code git-agent.workspace/}.
 *
 * <p>Layout:
 *
 * <pre>
 * {workspace}/
 *   repos/{repo}.git/          ← bare mirror of origin's branches; fetched before every run
 *   work/{repo}/{label}/       ← per-run clone of the cache; deleted by remove() afterwards
 * </pre>
 *
 * <p>Each run gets its own {@code git clone --local} of the cache. Local clones hard-link the
 * cache's object files, so they are nearly as cheap as worktrees, but are fully independent: any
 * number of runs can check out the same branch at once, and cleanup is just deleting the directory.
 * The clone's {@code origin} is re-pointed at the real server, so write-back tools create their
 * proposal branch inside the clone and push it straight to the server — nothing is left behind in
 * the cache.
 */
@Component
public class GitWorkspace {

  private static final Logger log = LoggerFactory.getLogger(GitWorkspace.class);
  private static final DateTimeFormatter TIMESTAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");
  private static final SecureRandom RANDOM = new SecureRandom();

  /** Maps every origin branch onto the same local branch name in the bare cache. */
  static final String FETCH_REFSPEC = "+refs/heads/*:refs/heads/*";

  private final File reposDir;
  private final File workDir;
  private final GitAgentProperties props;
  private final GitRunner git;
  private final Map<String, Object> repoLocks = new ConcurrentHashMap<>();

  /**
   * Creates the workspace manager, creating the {@code repos/} and {@code work/} subdirectories
   * under the configured workspace root.
   *
   * @param props git-agent configuration providing the workspace root and repo URL mappings
   * @param git wraps git command execution for clone/fetch operations
   * @throws IllegalStateException if the workspace is not configured or not writable
   */
  public GitWorkspace(GitAgentProperties props, GitRunner git) {
    this.props = props;
    this.git = git;
    if (props.getWorkspace() == null || props.getWorkspace().isBlank()) {
      throw new IllegalStateException("git-agent.workspace is not set");
    }
    this.reposDir = new File(props.getWorkspace(), "repos");
    this.workDir = new File(props.getWorkspace(), "work");
    ensureWritableDir(reposDir);
    ensureWritableDir(workDir);
  }

  /**
   * Returns a run id unique across concurrent calls: a timestamp plus a random suffix, e.g. {@code
   * 20250620-143022-3fa9}. Used in working-tree labels and proposal branch names.
   *
   * @return a new run id
   */
  public static String newRunId() {
    return LocalDateTime.now().format(TIMESTAMP)
        + "-"
        + String.format("%04x", RANDOM.nextInt(1 << 16));
  }

  /**
   * Refreshes the cache and creates a fresh working clone of {@code branch} under {@code
   * work/{repo}/{label}/}.
   *
   * @param repoName short repo name
   * @param branch branch to check out
   * @param label unique label for this run (e.g. {@code review-file/} + {@link #newRunId()})
   * @return the working clone root directory
   * @throws IllegalArgumentException if the repo is not configured or the branch does not exist
   */
  public File checkout(String repoName, String branch, String label) {
    String url = remoteUrl(repoName);
    File treeDir = GitRef.resolveInside(workDir, repoName + "/" + label);
    synchronized (lockFor(repoName)) {
      File bareDir = refreshCache(repoName, url);
      if (!git.test(bareDir, "rev-parse", "--verify", "--quiet", "refs/heads/" + branch)) {
        throw new IllegalArgumentException(
            "Unknown branch '" + branch + "' in repo " + repoName + " (after fetching origin)");
      }
      treeDir.getParentFile().mkdirs();
      log.info("GitWorkspace.checkout: {}:{} → {}", repoName, branch, treeDir);
      git.run(
          treeDir.getParentFile(),
          "clone",
          "--local",
          "--quiet",
          "--branch=" + branch,
          bareDir.getAbsolutePath(),
          treeDir.getAbsolutePath());
    }
    try {
      git.run(treeDir, "remote", "set-url", "origin", url);
    } catch (RuntimeException e) {
      remove(treeDir);
      throw e;
    }
    return treeDir;
  }

  /**
   * Creates and switches to the proposal branch inside a working clone, starting from the branch
   * that was checked out.
   *
   * @param treeDir working clone returned by {@link #checkout}
   * @param proposalBranch name of the new proposal branch
   */
  public void startProposalBranch(File treeDir, String proposalBranch) {
    log.info("GitWorkspace.startProposalBranch: {}", proposalBranch);
    git.run(treeDir, "checkout", "--quiet", "-b", proposalBranch);
  }

  /**
   * Pushes the proposal branch from the working clone to origin (the git server).
   *
   * @param treeDir working clone directory (its origin points at the real server)
   * @param proposalBranch branch to push
   */
  public void pushProposalBranch(File treeDir, String proposalBranch) {
    log.info("GitWorkspace.pushProposalBranch: pushing {}", proposalBranch);
    git.run(treeDir, "push", "origin", "refs/heads/" + proposalBranch);
  }

  /**
   * Deletes a working clone created by {@link #checkout}. Always call this in a {@code finally}
   * block. Failures are logged, never thrown, so cleanup cannot mask the tool's own result.
   *
   * @param treeDir working clone root, or {@code null} if checkout failed
   */
  public void remove(File treeDir) {
    if (treeDir == null || !treeDir.exists()) return;
    log.info("GitWorkspace.remove: deleting {}", treeDir);
    deleteTree(treeDir.toPath());
  }

  private String remoteUrl(String repoName) {
    String url = props.getRepos().get(repoName);
    if (url == null) {
      throw new IllegalArgumentException(
          "Unknown repo: " + repoName + ". Configured: " + props.getRepos().keySet());
    }
    return url;
  }

  private Object lockFor(String repoName) {
    return repoLocks.computeIfAbsent(repoName, k -> new Object());
  }

  /** Clones the cache if missing, then fetches. Caller must hold the repo's lock. */
  private File refreshCache(String repoName, String url) {
    File bareDir = new File(reposDir, repoName + ".git");
    if (!bareDir.exists()) {
      log.info("GitWorkspace: cloning {} → {}", url, bareDir);
      git.run(reposDir, "clone", "--bare", "--quiet", url, bareDir.getName());
    }
    // A plain `clone --bare` configures no fetch refspec, so `git fetch` alone would only update
    // FETCH_HEAD and the cached branches would never move. Set it on every call so caches created
    // before this fix are repaired too.
    git.run(bareDir, "config", "remote.origin.fetch", FETCH_REFSPEC);
    log.debug("GitWorkspace: fetching {}", repoName);
    git.run(bareDir, "fetch", "--prune", "--quiet", "origin");
    return bareDir;
  }

  private static void ensureWritableDir(File dir) {
    if (!dir.isDirectory() && !dir.mkdirs()) {
      throw new IllegalStateException("Cannot create git-agent workspace directory " + dir);
    }
    if (!Files.isWritable(dir.toPath())) {
      throw new IllegalStateException("git-agent workspace directory is not writable: " + dir);
    }
  }

  /**
   * Recursively deletes {@code root}, logging (not throwing) on failure.
   *
   * @param root directory to delete
   */
  public static void deleteTree(Path root) {
    try (Stream<Path> paths = Files.walk(root)) {
      paths.sorted(Comparator.reverseOrder()).map(Path::toFile).forEach(File::delete);
    } catch (IOException | RuntimeException e) {
      log.warn("GitWorkspace.deleteTree: failed to delete {}: {}", root, e.getMessage());
    }
  }
}

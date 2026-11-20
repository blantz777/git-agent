package com.lantz.gitagent.git;

import com.lantz.gitagent.config.GitAgentProperties;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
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
  private final File includedDir;
  private final Map<String, Long> includedRefreshNanos = new ConcurrentHashMap<>();
  private final Map<String, String> includedBranches = new ConcurrentHashMap<>();

  /** An included build's shared clone is reset to its branch at most this often. */
  static final long INCLUDED_FRESH_NANOS = TimeUnit.SECONDS.toNanos(60);

  private final GitAgentProperties props;
  private final GitRunner git;
  private final Map<String, Object> repoLocks = new ConcurrentHashMap<>();
  private final Map<String, Long> lastFetchNanos = new ConcurrentHashMap<>();
  private LongSupplier nanoClock = System::nanoTime;

  /** Reads reuse a fetch this recent instead of fetching again (the picker reads many files). */
  static final long READ_FRESH_NANOS = TimeUnit.SECONDS.toNanos(15);

  /** Largest file {@link #readFile} returns. */
  static final long MAX_READ_BYTES = 1_000_000;

  /** Most paths {@link #listFiles} returns. */
  static final int MAX_LIST = 5_000;

  /**
   * A file read from a branch.
   *
   * @param path the file's path in the repo
   * @param blob the blob id ({@code git hash-object}), the base an apply checks against
   * @param content the file's text
   */
  public record FileAt(String path, String blob, String content) {}

  /**
   * Paths under a directory of a branch.
   *
   * @param paths the file paths, sorted (at most {@link #MAX_LIST})
   * @param truncated whether more paths exist than were returned
   */
  public record Listing(List<String> paths, boolean truncated) {}

  /**
   * One of git-agent's proposal branches on the server.
   *
   * @param branch the branch, {@code git-agent/<tool>/<source>/<run>}
   * @param source the branch it was made from, or {@code null} if the name has another shape
   * @param sourceExists whether {@code source} is still on the server
   * @param ahead commits on the branch that {@code source} doesn't have; {@code -1} without a
   *     source
   * @param commit the tip's short id
   * @param date the tip's committer date (ISO 8601)
   * @param subject the tip's commit subject
   */
  public record ProposalBranch(
      String branch,
      String source,
      boolean sourceExists,
      int ahead,
      String commit,
      String date,
      String subject) {

    /**
     * Whether everything on the branch is already in its source (the nightly prune deletes it).
     *
     * @return {@code true} when the source exists and the branch is not ahead of it
     */
    public boolean merged() {
      return sourceExists && ahead == 0;
    }
  }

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
    this.includedDir = new File(props.getWorkspace(), "included");
    ensureWritableDir(reposDir);
    ensureWritableDir(workDir);
    ensureWritableDir(includedDir);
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
   * Clones a branch of git-agent's fork of a repo, to change a pull request: {@code origin} is the
   * fork (where the branch is pushed back), {@code upstream} the repo itself (its base branches).
   * Not cached: the branch exists only in the fork.
   *
   * @param repoName short repo name ({@code git-agent.repos} key)
   * @param branch the fork's branch
   * @param label unique label for this run
   * @return the working clone root directory
   */
  public File checkoutFork(String repoName, String branch, String label) {
    String url = remoteUrl(repoName);
    String fork = forkUrl(url, props.getForgejo().getForkOwner());
    File treeDir = GitRef.resolveInside(workDir, repoName + "/" + label);
    treeDir.getParentFile().mkdirs();
    log.info("GitWorkspace.checkoutFork: {} {} → {}", fork, branch, treeDir);
    git.run(
        treeDir.getParentFile(),
        "clone",
        "--quiet",
        "--branch=" + branch,
        fork,
        treeDir.getAbsolutePath());
    git.run(treeDir, "remote", "add", "upstream", url);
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
   * Pushes the proposal branch from the working clone: to origin (the git server), or, with the
   * pull-request flow on ({@code git-agent.pulls.enabled}), to git-agent's fork of it, from which a
   * pull request is opened.
   *
   * @param treeDir working clone directory (its origin points at the real server)
   * @param proposalBranch branch to push
   */
  public void pushProposalBranch(File treeDir, String proposalBranch) {
    String target = "origin";
    if (props.getPulls().isEnabled()) {
      target =
          forkUrl(
              git.run(treeDir, "remote", "get-url", "origin").strip(),
              props.getForgejo().getForkOwner());
    }
    log.info("GitWorkspace.pushProposalBranch: pushing {} to {}", proposalBranch, target);
    git.run(treeDir, "push", target, "refs/heads/" + proposalBranch);
  }

  /**
   * Pushes the proposal branch to origin whatever the pull-request flow says: Spock's Apply, whose
   * branches Spock lists and deletes on origin until it moves to pull requests (phase D).
   *
   * @param treeDir working clone directory
   * @param proposalBranch branch to push
   */
  public void pushToOrigin(File treeDir, String proposalBranch) {
    log.info("GitWorkspace.pushToOrigin: pushing {}", proposalBranch);
    git.run(treeDir, "push", "origin", "refs/heads/" + proposalBranch);
  }

  private static final Pattern OWNER_AND_REPO = Pattern.compile("/[^/]+/([^/]+)$");

  /**
   * The URL of a fork: the same server and repo name under another owner.
   *
   * @param url the repo's URL, such as {@code ssh://host:2222/ai/spock.git}
   * @param owner the fork's owner
   * @return the fork's URL, such as {@code ssh://host:2222/git-agent/spock.git}
   * @throws IllegalArgumentException if the URL has no owner folder
   */
  public static String forkUrl(String url, String owner) {
    Matcher m = OWNER_AND_REPO.matcher(url);
    if (!m.find()) {
      throw new IllegalArgumentException("No owner/repo in the repo URL " + url);
    }
    return url.substring(0, m.start()) + "/" + owner + "/" + m.group(1);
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

  /**
   * Lists the files of a branch (from the bare cache, no working clone), optionally under a
   * directory. Fetches first unless the cache was fetched in the last {@link #READ_FRESH_NANOS}.
   *
   * @param ref repo, branch and an optional directory path
   * @return the paths, sorted, at most {@link #MAX_LIST}
   * @throws IllegalArgumentException if the repo or branch is unknown, or the path is unsafe
   */
  public Listing listFiles(GitRef ref) {
    String dir = safeRepoPath(ref.path());
    File bareDir = freshCacheForRead(ref);
    String out =
        dir.isEmpty()
            ? git.run(bareDir, "ls-tree", "-r", "--name-only", "refs/heads/" + ref.branch())
            : git.run(
                bareDir, "ls-tree", "-r", "--name-only", "refs/heads/" + ref.branch(), "--", dir);
    List<String> all = out.lines().filter(l -> !l.isBlank()).sorted().toList();
    return new Listing(
        all.size() > MAX_LIST ? all.subList(0, MAX_LIST) : all, all.size() > MAX_LIST);
  }

  /**
   * Reads one file of a branch (from the bare cache, no working clone). Fetches first unless the
   * cache was fetched in the last {@link #READ_FRESH_NANOS}.
   *
   * @param ref repo, branch and file path
   * @return the file's path, blob id and text
   * @throws IllegalArgumentException if the repo, branch or file is unknown, the path is unsafe, or
   *     the file is too large or binary
   */
  public FileAt readFile(GitRef ref) {
    String path = safeRepoPath(ref.path());
    if (path.isEmpty()) throw new IllegalArgumentException("A file path is required");
    File bareDir = freshCacheForRead(ref);
    String spec = "refs/heads/" + ref.branch() + ":" + path;
    if (!git.test(bareDir, "cat-file", "-e", spec)) {
      throw new IllegalArgumentException(
          "No file " + path + " on " + ref.repo() + ":" + ref.branch());
    }
    if (!"blob".equals(git.run(bareDir, "cat-file", "-t", spec).strip())) {
      throw new IllegalArgumentException(path + " is a directory, not a file");
    }
    long size = Long.parseLong(git.run(bareDir, "cat-file", "-s", spec).strip());
    if (size > MAX_READ_BYTES) {
      throw new IllegalArgumentException(
          path + " is too large to read (" + size + " bytes; the limit is " + MAX_READ_BYTES + ")");
    }
    String content = git.run(bareDir, "cat-file", "blob", spec);
    if (content.indexOf('\0') >= 0) {
      throw new IllegalArgumentException(path + " is a binary file");
    }
    String blob = git.run(bareDir, "rev-parse", spec).strip();
    return new FileAt(path, blob, content);
  }

  /**
   * The configured repo names, sorted.
   *
   * @return the keys of {@code git-agent.repos}
   */
  public List<String> repoNames() {
    return props.getRepos().keySet().stream().sorted(String.CASE_INSENSITIVE_ORDER).toList();
  }

  /**
   * A working clone of a repo that other repos include as a Gradle build ({@code includeBuild
   * '../build-logic'}), shared by every build check under {@code included/<name>} and reset to
   * {@code branch} on the server at most every {@link #INCLUDED_FRESH_NANOS}.
   *
   * @param name the registered repo name
   * @param branch the branch to check out
   * @return the clone's root
   * @throws IllegalArgumentException if the repo or branch is unknown
   */
  public File includedBuild(String name, String branch) {
    String url = remoteUrl(name);
    File dir = GitRef.resolveInside(includedDir, name);
    synchronized (lockFor(name)) {
      Long last = includedRefreshNanos.get(name);
      long now = nanoClock.getAsLong();
      if (last != null
          && now - last <= INCLUDED_FRESH_NANOS
          && branch.equals(includedBranches.get(name))
          && dir.isDirectory()) {
        return dir;
      }
      File bareDir = refreshCache(name, url);
      if (!git.test(bareDir, "rev-parse", "--verify", "--quiet", "refs/heads/" + branch)) {
        throw new IllegalArgumentException("Unknown branch '" + branch + "' in repo " + name);
      }
      if (dir.isDirectory()) {
        git.run(dir, "fetch", "--quiet", "origin");
        // --force: tracked files are always the server's; untracked build output is kept.
        git.run(dir, "checkout", "--quiet", "--force", "-B", branch, "origin/" + branch);
      } else {
        log.info("GitWorkspace: cloning included build {} → {}", name, dir);
        git.run(
            includedDir,
            "clone",
            "--local",
            "--quiet",
            "--branch=" + branch,
            bareDir.getAbsolutePath(),
            dir.getAbsolutePath());
      }
      includedRefreshNanos.put(name, nanoClock.getAsLong());
      includedBranches.put(name, branch);
      return dir;
    }
  }

  /** Every branch git-agent pushes starts with this; only these can be deleted. */
  public static final String PROPOSAL_PREFIX = "git-agent/";

  /**
   * Deletes a proposal branch ({@code git-agent/…}) from the git server and the cache.
   *
   * @param repoName the registered repo
   * @param branch the branch, which must start with {@link #PROPOSAL_PREFIX}
   * @return {@code true} if it existed and was deleted, {@code false} if it was already gone
   * @throws IllegalArgumentException for an unknown repo, an invalid name, or a branch that isn't a
   *     proposal branch
   */
  public boolean deleteProposalBranch(String repoName, String branch) {
    GitRef.parse(repoName + ":" + branch); // validates both names
    if (!branch.startsWith(PROPOSAL_PREFIX) || branch.length() == PROPOSAL_PREFIX.length()) {
      throw new IllegalArgumentException(
          "Only git-agent's own branches (" + PROPOSAL_PREFIX + "…) can be deleted: " + branch);
    }
    String url = remoteUrl(repoName);
    synchronized (lockFor(repoName)) {
      File bareDir = refreshCache(repoName, url);
      if (!git.test(bareDir, "rev-parse", "--verify", "--quiet", "refs/heads/" + branch)) {
        return false;
      }
      log.info("GitWorkspace: deleting {} from {}", branch, repoName);
      git.run(bareDir, "push", "--quiet", "origin", "--delete", "refs/heads/" + branch);
      git.run(bareDir, "update-ref", "-d", "refs/heads/" + branch);
      return true;
    }
  }

  /**
   * The proposal branches of a repo already merged into the branch they were made from. The source
   * branch is read from the name, {@code git-agent/<tool>/<source>/<run>}; a branch whose source no
   * longer exists, or whose name has another shape, is left out.
   *
   * @param repoName the registered repo
   * @return the merged proposal branches, sorted
   * @throws IllegalArgumentException for an unknown repo
   */
  public List<String> mergedProposalBranches(String repoName) {
    String url = remoteUrl(repoName);
    synchronized (lockFor(repoName)) {
      File bareDir = refreshCache(repoName, url);
      String refs =
          git.run(
              bareDir,
              "for-each-ref",
              "--format=%(refname:short)",
              "refs/heads/" + PROPOSAL_PREFIX);
      return refs.lines()
          .map(String::strip)
          .filter(b -> !b.isEmpty())
          .filter(b -> isMerged(bareDir, b))
          .sorted()
          .toList();
    }
  }

  /**
   * A repo's proposal branches with their source, how far ahead they are and their tip, oldest
   * first (Spock's branch list).
   *
   * @param repoName the registered repo
   * @return the branches, oldest tip first
   * @throws IllegalArgumentException for an unknown repo
   */
  public List<ProposalBranch> proposalBranches(String repoName) {
    String url = remoteUrl(repoName);
    synchronized (lockFor(repoName)) {
      File bareDir = refreshCache(repoName, url);
      String refs =
          git.run(
              bareDir,
              "for-each-ref",
              "--sort=committerdate",
              "--format=%(refname:short)%09%(objectname:short)%09%(committerdate:iso-strict)%09"
                  + "%(subject)",
              "refs/heads/" + PROPOSAL_PREFIX);
      List<ProposalBranch> out = new ArrayList<>();
      for (String line : refs.lines().toList()) {
        String[] f = line.split("\t", 4);
        if (f.length < 3) {
          continue;
        }
        String branch = f[0].strip();
        String source = sourceOf(branch);
        boolean exists =
            source != null
                && git.test(bareDir, "rev-parse", "--verify", "--quiet", "refs/heads/" + source);
        int ahead =
            exists
                ? Integer.parseInt(
                    git.run(
                            bareDir,
                            "rev-list",
                            "--count",
                            "refs/heads/" + source + "..refs/heads/" + branch)
                        .strip())
                : -1;
        out.add(
            new ProposalBranch(
                branch, source, exists, ahead, f[1], f[2], f.length > 3 ? f[3] : ""));
      }
      return out;
    }
  }

  private boolean isMerged(File bareDir, String branch) {
    String source = sourceOf(branch);
    return source != null
        && git.test(bareDir, "rev-parse", "--verify", "--quiet", "refs/heads/" + source)
        && git.test(
            bareDir, "merge-base", "--is-ancestor", "refs/heads/" + branch, "refs/heads/" + source);
  }

  /** {@code git-agent/<tool>/<source>/<run>} → {@code <source>} (which may contain slashes). */
  static String sourceOf(String branch) {
    String[] parts = branch.split("/");
    if (parts.length < 4 || !PROPOSAL_PREFIX.equals(parts[0] + "/")) return null;
    return String.join("/", Arrays.copyOfRange(parts, 2, parts.length - 1));
  }

  /** Replaces the clock {@link #listFiles}/{@link #readFile} use to judge freshness (tests). */
  void useNanoClock(LongSupplier clock) {
    this.nanoClock = clock;
  }

  /** The repo's bare cache, fetched unless fresh enough for a read; the branch must exist. */
  private File freshCacheForRead(GitRef ref) {
    String url = remoteUrl(ref.repo());
    synchronized (lockFor(ref.repo())) {
      Long last = lastFetchNanos.get(ref.repo());
      long now = nanoClock.getAsLong();
      File bareDir = new File(reposDir, ref.repo() + ".git");
      if (last == null || now - last > READ_FRESH_NANOS || !bareDir.exists()) {
        bareDir = refreshCache(ref.repo(), url);
      }
      if (!git.test(bareDir, "rev-parse", "--verify", "--quiet", "refs/heads/" + ref.branch())) {
        throw new IllegalArgumentException(
            "Unknown branch '" + ref.branch() + "' in repo " + ref.repo());
      }
      return bareDir;
    }
  }

  /** A repo-relative path for git: no absolute path, no {@code ..} segment, no leading dash. */
  private static String safeRepoPath(String path) {
    String p = path == null ? "" : path.replaceAll("/+$", "");
    if (p.startsWith("/") || p.startsWith("-") || ("/" + p + "/").contains("/../")) {
      throw new IllegalArgumentException("Invalid path: " + path);
    }
    return p;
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
    lastFetchNanos.put(repoName, nanoClock.getAsLong());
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

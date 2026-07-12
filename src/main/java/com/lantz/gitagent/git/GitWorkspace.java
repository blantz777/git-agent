package com.lantz.gitagent.git;

import com.lantz.gitagent.config.GitAgentProperties;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Manages the bare clone cache and ephemeral working trees under {@code git-agent.workspace/}.
 *
 * <p>Layout:
 *
 * <pre>
 * {workspace}/
 *   repos/{repo}.git/          ← bare clone cache; updated on every bareRepo() call
 *   work/{repo}/{label}/       ← ephemeral working tree; created by checkoutWorkingTree(),
 *                                 deleted by removeWorkingTree() after the tool completes
 * </pre>
 *
 * <p>All tools check out the target branch into an ephemeral working tree via {@link
 * #checkoutWorkingTree}. Write-back tools also create a proposal branch before checking out.
 * Read-only tools (e.g. {@code review_file}) check out, read/write files for diff purposes, then
 * call {@link #removeWorkingTree} — no commit, no push, no branch left on the server.
 */
@Component
public class GitWorkspace {

  private static final Logger log = LoggerFactory.getLogger(GitWorkspace.class);

  private final File reposDir;
  private final File workDir;
  private final GitAgentProperties props;
  private final GitRunner git;

  /**
   * Creates the workspace manager, resolving the {@code repos/} and {@code work/} subdirectories
   * under the configured workspace root and creating them if they do not already exist.
   *
   * @param props git-agent configuration providing the workspace root and repo URL mappings
   * @param git wraps git command execution for clone/fetch/worktree operations
   */
  public GitWorkspace(GitAgentProperties props, GitRunner git) {
    this.props = props;
    this.git = git;
    this.reposDir = new File(props.getWorkspace(), "repos");
    this.workDir = new File(props.getWorkspace(), "work");
    reposDir.mkdirs();
    workDir.mkdirs();
  }

  /**
   * Returns the local bare-clone directory for the named repo, cloning it first if needed, then
   * running {@code git fetch origin} to ensure the cache is current.
   *
   * @param repoName short repo name (key in {@code git-agent.repos.*})
   * @return the bare clone directory (e.g. {@code /opt/git-agent/repos/Ai-router.git})
   * @throws IllegalArgumentException if the repo name is not configured
   */
  public File bareRepo(String repoName) {
    String sshUrl = props.getRepos().get(repoName);
    if (sshUrl == null) {
      throw new IllegalArgumentException(
          "Unknown repo: " + repoName + ". Configured: " + props.getRepos().keySet());
    }

    File bareDir = new File(reposDir, repoName + ".git");

    if (!bareDir.exists()) {
      log.info("GitWorkspace.bareRepo: cloning {} → {}", sshUrl, bareDir);
      git.run(reposDir, "clone", "--bare", sshUrl, bareDir.getName());
    }

    log.debug("GitWorkspace.bareRepo: fetching {}", repoName);
    git.run(bareDir, "fetch", "origin");

    return bareDir;
  }

  /**
   * Creates a proposal branch in the bare clone from the given source branch.
   *
   * <p>The branch is created locally in the bare repo. It will be pushed to origin by {@link
   * #pushProposalBranch} after the tool has committed its changes.
   *
   * @param bareDir bare clone directory
   * @param sourceBranch branch to base the proposal on (e.g. {@code main})
   * @param proposalBranch name of the new proposal branch
   */
  public void createProposalBranch(File bareDir, String sourceBranch, String proposalBranch) {
    log.info("GitWorkspace.createProposalBranch: {} → {}", sourceBranch, proposalBranch);
    git.run(bareDir, "branch", proposalBranch, sourceBranch);
  }

  /**
   * Pushes the proposal branch from the working tree to origin (the git server).
   *
   * @param treeDir working tree directory (has origin set to the actual git server)
   * @param proposalBranch branch to push
   */
  public void pushProposalBranch(File treeDir, String proposalBranch) {
    log.info("GitWorkspace.pushProposalBranch: pushing {}", proposalBranch);
    git.run(treeDir, "push", "origin", proposalBranch);
  }

  /**
   * Creates an ephemeral working tree for the given branch under {@code work/{repo}/{label}/}.
   *
   * <p>Uses {@code git worktree add} from the bare clone so the checkout shares object storage with
   * the cache — no redundant object download.
   *
   * <p>The {@code label} should be unique per call (e.g. {@code review-file/20240612-143022}) to
   * avoid collisions when concurrent tool calls target the same repo and branch.
   *
   * @param bareDir bare clone directory returned by {@link #bareRepo}
   * @param repoName short repo name (used to scope the work subdirectory)
   * @param branch branch to check out
   * @param label unique label for this working tree (e.g. tool name + timestamp)
   * @return the working tree root directory
   */
  public File checkoutWorkingTree(File bareDir, String repoName, String branch, String label) {
    File treeDir = new File(workDir, repoName + "/" + label);
    treeDir.getParentFile().mkdirs();

    log.info("GitWorkspace.checkoutWorkingTree: {} → {}", branch, treeDir);
    git.run(bareDir, "worktree", "add", treeDir.getAbsolutePath(), branch);

    return treeDir;
  }

  /**
   * Removes the ephemeral working tree created by {@link #checkoutWorkingTree}, deleting all local
   * files and pruning the worktree registration from the bare clone.
   *
   * <p>Always call this in a {@code finally} block to avoid leaving stale directories on disk.
   *
   * @param bareDir bare clone directory the worktree was added to
   * @param treeDir working tree root returned by {@link #checkoutWorkingTree}
   */
  public void removeWorkingTree(File bareDir, File treeDir) {
    if (treeDir == null || !treeDir.exists()) return;
    try {
      log.info("GitWorkspace.removeWorkingTree: removing {}", treeDir);
      git.run(bareDir, "worktree", "remove", "--force", treeDir.getAbsolutePath());
    } catch (GitRunner.GitException e) {
      // worktree remove failed — fall back to manual deletion so we don't leave disk debris
      log.warn(
          "GitWorkspace.removeWorkingTree: git worktree remove failed, deleting manually: {}",
          e.getMessage());
      deleteTree(treeDir.toPath());
    }
    // prune stale worktree registrations from the bare repo
    try {
      git.run(bareDir, "worktree", "prune");
    } catch (GitRunner.GitException e) {
      log.warn("GitWorkspace.removeWorkingTree: git worktree prune failed: {}", e.getMessage());
    }
  }

  private static void deleteTree(Path root) {
    try {
      Files.walk(root).sorted(Comparator.reverseOrder()).map(Path::toFile).forEach(File::delete);
    } catch (IOException e) {
      log.warn("GitWorkspace.deleteTree: failed to delete {}: {}", root, e.getMessage());
    }
  }
}

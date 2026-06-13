package com.lantz.gitagent.git;

import com.lantz.gitagent.config.GitAgentProperties;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Manages the bare clone cache under {@code git-agent.workspace/repos/}.
 *
 * <p>Exposes {@link #bareRepo(String)} which ensures the repo is cloned and freshly fetched before
 * any tool call reads from it.
 */
@Component
public class GitWorkspace {

  private static final Logger log = LoggerFactory.getLogger(GitWorkspace.class);

  private final File reposDir;
  private final GitAgentProperties props;
  private final GitRunner git;

  public GitWorkspace(GitAgentProperties props, GitRunner git) {
    this.props = props;
    this.git = git;
    this.reposDir = new File(props.getWorkspace(), "repos");
    reposDir.mkdirs();
  }

  /**
   * Returns the local bare-clone directory for the named repo, cloning it first if needed, then
   * running {@code git fetch origin} to ensure the cache is current.
   *
   * @param repoName short repo name (key in {@code git-agent.repos.*})
   * @return the bare clone directory (e.g. {@code /opt/git-agent/repos/Ai-router.git})
   * @throws IllegalArgumentException if the repo name is not in the configured map
   * @throws GitRunner.GitException if clone or fetch fails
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

  /** Creates a temporary directory for scratch files; caller must delete it when done. */
  public File createTempDir(String prefix) {
    try {
      return Files.createTempDirectory(prefix).toFile();
    } catch (IOException e) {
      throw new RuntimeException("Failed to create temp directory", e);
    }
  }
}

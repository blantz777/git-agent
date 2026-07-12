package com.lantz.gitagent.config;

import java.util.HashMap;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/** Binds {@code git-agent.*} properties, including the {@code repos} name→URL map. */
@Component
@ConfigurationProperties(prefix = "git-agent")
public class GitAgentProperties {

  /**
   * Creates the properties bean; Spring binds {@code git-agent.*} values onto it after
   * construction.
   */
  public GitAgentProperties() {}

  private String workspace;
  private String sshKey;
  private Map<String, String> repos = new HashMap<>();
  private String commitName = "git-agent";
  private String commitEmail = "git-agent@local";

  /**
   * Returns the git-agent workspace root directory. {@code repos/} (bare clone cache) and {@code
   * work/} (ephemeral working trees) subdirectories are created under it.
   *
   * @return the configured workspace root, e.g. {@code /opt/git-agent}
   */
  public String getWorkspace() {
    return workspace;
  }

  /**
   * Sets the git-agent workspace root directory.
   *
   * @param workspace the workspace root path
   */
  public void setWorkspace(String workspace) {
    this.workspace = workspace;
  }

  /**
   * Returns the path to the SSH private key injected via {@code GIT_SSH_COMMAND} on every git
   * invocation.
   *
   * @return the configured SSH key path
   */
  public String getSshKey() {
    return sshKey;
  }

  /**
   * Sets the path to the SSH private key used for git operations.
   *
   * @param sshKey the SSH key path
   */
  public void setSshKey(String sshKey) {
    this.sshKey = sshKey;
  }

  /**
   * Returns the short-name to SSH URL map for repos git-agent is allowed to operate on, bound from
   * {@code git-agent.repos.<name>}.
   *
   * @return the repo name → SSH URL map
   */
  public Map<String, String> getRepos() {
    return repos;
  }

  /**
   * Sets the short-name to SSH URL map for configured repos.
   *
   * @param repos the repo name → SSH URL map
   */
  public void setRepos(Map<String, String> repos) {
    this.repos = repos;
  }

  /**
   * Returns the git author/committer name used on all proposal commits.
   *
   * @return the configured commit name
   */
  public String getCommitName() {
    return commitName;
  }

  /**
   * Sets the git author/committer name used on proposal commits.
   *
   * @param commitName the commit name
   */
  public void setCommitName(String commitName) {
    this.commitName = commitName;
  }

  /**
   * Returns the git author/committer email used on all proposal commits.
   *
   * @return the configured commit email
   */
  public String getCommitEmail() {
    return commitEmail;
  }

  /**
   * Sets the git author/committer email used on proposal commits.
   *
   * @param commitEmail the commit email
   */
  public void setCommitEmail(String commitEmail) {
    this.commitEmail = commitEmail;
  }
}

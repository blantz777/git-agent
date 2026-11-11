package com.lantz.gitagent.config;

import java.time.Duration;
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
  private Duration gitTimeout = Duration.ofMinutes(10);
  private int deepReviewMaxFiles = 25;
  private int reportMaxDiffLines = 300;
  private String newRepoUrlTemplate = "ssh://brian@synology.blantz.net:29418/{name}.git";
  private Verify verify = new Verify();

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

  /**
   * Returns the maximum run time of a single git command before it is killed.
   *
   * @return the git command timeout
   */
  public Duration getGitTimeout() {
    return gitTimeout;
  }

  /**
   * Sets the maximum run time of a single git command.
   *
   * @param gitTimeout the git command timeout
   */
  public void setGitTimeout(Duration gitTimeout) {
    this.gitTimeout = gitTimeout;
  }

  /**
   * Returns the maximum number of files {@code deep_code_review} reviews in one call; files beyond
   * the cap are listed in the report but not reviewed.
   *
   * @return the per-call file cap
   */
  public int getDeepReviewMaxFiles() {
    return deepReviewMaxFiles;
  }

  /**
   * Sets the maximum number of files {@code deep_code_review} reviews in one call.
   *
   * @param deepReviewMaxFiles the per-call file cap
   */
  public void setDeepReviewMaxFiles(int deepReviewMaxFiles) {
    this.deepReviewMaxFiles = deepReviewMaxFiles;
  }

  /**
   * Returns the maximum number of diff (or generated-code) lines included in a tool report; longer
   * diffs are truncated with a note pointing at the proposal branch.
   *
   * @return the per-diff line cap
   */
  public int getReportMaxDiffLines() {
    return reportMaxDiffLines;
  }

  /**
   * Sets the maximum number of diff lines included in a tool report.
   *
   * @param reportMaxDiffLines the per-diff line cap
   */
  public void setReportMaxDiffLines(int reportMaxDiffLines) {
    this.reportMaxDiffLines = reportMaxDiffLines;
  }

  /**
   * Returns the remote URL template shown in {@code create_app} push instructions; {@code {name}}
   * is replaced with the new repo name.
   *
   * @return the remote URL template
   */
  public String getNewRepoUrlTemplate() {
    return newRepoUrlTemplate;
  }

  /**
   * Sets the remote URL template shown in {@code create_app} push instructions.
   *
   * @param newRepoUrlTemplate the remote URL template, containing {@code {name}}
   */
  public void setNewRepoUrlTemplate(String newRepoUrlTemplate) {
    this.newRepoUrlTemplate = newRepoUrlTemplate;
  }

  /**
   * Returns the build-verification settings ({@code git-agent.verify.*}).
   *
   * @return the verification settings
   */
  public Verify getVerify() {
    return verify;
  }

  /**
   * Sets the build-verification settings.
   *
   * @param verify the verification settings
   */
  public void setVerify(Verify verify) {
    this.verify = verify;
  }

  /**
   * Binds {@code git-agent.verify.*}: the compile check write-back tools run in the working tree
   * before committing generated code.
   */
  public static class Verify {

    /** Creates the settings with defaults; Spring binds overrides after construction. */
    public Verify() {}

    private boolean enabled = true;
    private String command =
        "./gradlew compileJava compileTestJava -PskipFrontend --console=plain -q";
    private Duration timeout = Duration.ofMinutes(15);
    private String includedBranch = "master";

    /**
     * Returns whether build verification runs at all.
     *
     * @return {@code true} if enabled
     */
    public boolean isEnabled() {
      return enabled;
    }

    /**
     * Enables or disables build verification.
     *
     * @param enabled {@code true} to verify
     */
    public void setEnabled(boolean enabled) {
      this.enabled = enabled;
    }

    /**
     * Returns the shell command run in the working tree root. If it starts with {@code ./} and that
     * file does not exist in the repo, verification is skipped for that repo.
     *
     * @return the verification command
     */
    public String getCommand() {
      return command;
    }

    /**
     * Sets the shell command run in the working tree root.
     *
     * @param command the verification command
     */
    public void setCommand(String command) {
      this.command = command;
    }

    /**
     * Returns the maximum run time of the verification command.
     *
     * @return the verification timeout
     */
    public Duration getTimeout() {
      return timeout;
    }

    /**
     * Sets the maximum run time of the verification command.
     *
     * @param timeout the verification timeout
     */
    public void setTimeout(Duration timeout) {
      this.timeout = timeout;
    }

    /**
     * Returns the branch checked out for an included build (e.g. {@code ../build-logic}).
     *
     * @return the branch name
     */
    public String getIncludedBranch() {
      return includedBranch;
    }

    /**
     * Sets the branch checked out for an included build.
     *
     * @param includedBranch the branch name
     */
    public void setIncludedBranch(String includedBranch) {
      this.includedBranch = includedBranch;
    }
  }
}

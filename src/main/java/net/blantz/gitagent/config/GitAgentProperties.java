/*
 * Copyright (C) 2026 Brian Lantz
 *
 * This program is free software: you can redistribute it and/or modify it under
 * the terms of the GNU General Public License as published by the Free Software
 * Foundation, either version 3 of the License, or (at your option) any later
 * version.
 *
 * This program is distributed in the hope that it will be useful, but WITHOUT ANY
 * WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A
 * PARTICULAR PURPOSE. See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License along with
 * this program. If not, see <https://www.gnu.org/licenses/>.
 */
package net.blantz.gitagent.config;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/** Binds {@code git-agent.*} properties, including the {@code repos} name→URL map. */
@Component
@ConfigurationProperties(prefix = "git-agent")
// One field per settings group or top-level setting, each with a getter and setter; a settings
// class is meant to have many.
@SuppressWarnings({"PMD.TooManyFields", "PMD.ExcessivePublicCount"})
public class GitAgentProperties {

  /**
   * Creates the properties bean; Spring binds {@code git-agent.*} values onto it after
   * construction.
   */
  public GitAgentProperties() {}

  private @Nullable String workspace;
  private @Nullable String sshKey;
  private Map<String, String> repos = new HashMap<>();
  private String commitName = "git-agent";
  private String commitEmail = "git-agent@blantz.net";
  private String logFile = "logs/git-agent.log";
  private Duration gitTimeout = Duration.ofMinutes(10);
  private int deepReviewMaxFiles = 25;
  private int reportMaxDiffLines = 300;
  private boolean criticsGate;
  private int editMinLines = 300;
  private String newRepoUrlTemplate = "ssh://git@synology.blantz.net:2222/brian/{name}.git";
  private Verify verify = new Verify();
  private ApiCompat apiCompat = new ApiCompat();
  private Context context = new Context();
  private CreateApp createApp = new CreateApp();
  private Queue queue = new Queue();
  private Forgejo forgejo = new Forgejo();
  private Pulls pulls = new Pulls();
  private AppRequestSettings apps = new AppRequestSettings();
  private Prune prune = new Prune();
  private SandboxSettings sandbox = new SandboxSettings();
  private ProtectedPathSettings protectedPaths = new ProtectedPathSettings();
  private Map<String, List<String>> toolSkills = new HashMap<>();

  /**
   * Returns the git-agent workspace root directory. {@code repos/} (bare clone cache) and {@code
   * work/} (ephemeral working trees) subdirectories are created under it.
   *
   * @return the configured workspace root, e.g. {@code /opt/git-agent}
   */
  public @Nullable String getWorkspace() {
    return workspace;
  }

  /**
   * Sets the git-agent workspace root directory.
   *
   * @param workspace the workspace root path
   */
  public void setWorkspace(@Nullable String workspace) {
    this.workspace = workspace;
  }

  /**
   * Returns the path to the SSH private key injected via {@code GIT_SSH_COMMAND} on every git
   * invocation.
   *
   * @return the configured SSH key path
   */
  public @Nullable String getSshKey() {
    return sshKey;
  }

  /**
   * Sets the path to the SSH private key used for git operations.
   *
   * @param sshKey the SSH key path
   */
  public void setSshKey(@Nullable String sshKey) {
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
   * Returns the length from which fix_issue, generate_with_plan and PR revisions change an existing
   * file with search/replace edit blocks instead of rewriting it whole (git-agent#16).
   *
   * @return the line count ({@code git-agent.edit-min-lines})
   */
  public int getEditMinLines() {
    return editMinLines;
  }

  /**
   * Sets the length from which existing files are changed with edit blocks.
   *
   * @param editMinLines the line count; 0 or less: always whole files
   */
  public void setEditMinLines(int editMinLines) {
    this.editMinLines = editMinLines;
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
   * Returns git-agent's own log file, which the status page shows ({@code GET /api/status/log}). A
   * relative path is against the working directory (the launchd plist's {@code WorkingDirectory};
   * its {@code StandardOutPath} is this file).
   *
   * @return the log file path
   */
  public String getLogFile() {
    return logFile;
  }

  /**
   * Sets git-agent's own log file.
   *
   * @param logFile the log file path
   */
  public void setLogFile(String logFile) {
    this.logFile = logFile;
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
   * Whether the critics gate {@code generate_with_plan} (git-agent#35): when true, a REWORK verdict
   * sends the coder round again; when false (the default) it is advice in the report and the build
   * and tests are the gate. The critics find the planted bug in 13 to 53% of the nightly evals, so
   * they gate again only once they score above the bar.
   *
   * @return whether the critics' verdict gates
   */
  public boolean isCriticsGate() {
    return criticsGate;
  }

  /**
   * Sets whether the critics gate {@code generate_with_plan}.
   *
   * @param criticsGate true to let a REWORK verdict send the coder round again
   */
  public void setCriticsGate(boolean criticsGate) {
    this.criticsGate = criticsGate;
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
   * Returns the repo context settings (git-agent#21).
   *
   * @return the settings
   */
  public Context getContext() {
    return context;
  }

  /**
   * Sets the repo context settings.
   *
   * @param context the settings
   */
  public void setContext(Context context) {
    this.context = context;
  }

  /**
   * Repo context for the planner and coder (git-agent#21): a map of the repo's files and their
   * declarations, and the related code the router's code search finds ({@code
   * git-agent.context.*}).
   */
  public static class Context {
    private boolean enabled = true;
    private String routerUrl = "http://localhost:8080";
    private int mapChars = 8000;
    private int relatedChars = 8000;
    private int relatedLimit = 6;
    private Duration timeout = Duration.ofSeconds(20);
    private int lookupRounds = 2;
    private int lookupChars = 12000;

    /**
     * Whether prompts get the repo map and related code.
     *
     * @return {@code true} by default
     */
    public boolean isEnabled() {
      return enabled;
    }

    /**
     * Turns the repo context on or off.
     *
     * @param enabled on or off
     */
    public void setEnabled(boolean enabled) {
      this.enabled = enabled;
    }

    /**
     * The router whose {@code /api/code/search} finds related code (it answers this host only).
     *
     * @return its base URL
     */
    public String getRouterUrl() {
      return routerUrl;
    }

    /**
     * Sets the router's base URL.
     *
     * @param routerUrl the URL
     */
    public void setRouterUrl(String routerUrl) {
      this.routerUrl = routerUrl;
    }

    /**
     * The repo map's size limit.
     *
     * @return characters
     */
    public int getMapChars() {
      return mapChars;
    }

    /**
     * Sets the repo map's size limit.
     *
     * @param mapChars characters
     */
    public void setMapChars(int mapChars) {
      this.mapChars = mapChars;
    }

    /**
     * The related code's size limit.
     *
     * @return characters
     */
    public int getRelatedChars() {
      return relatedChars;
    }

    /**
     * Sets the related code's size limit.
     *
     * @param relatedChars characters
     */
    public void setRelatedChars(int relatedChars) {
      this.relatedChars = relatedChars;
    }

    /**
     * How many code search hits to ask for.
     *
     * @return hits
     */
    public int getRelatedLimit() {
      return relatedLimit;
    }

    /**
     * Sets how many code search hits to ask for.
     *
     * @param relatedLimit hits
     */
    public void setRelatedLimit(int relatedLimit) {
      this.relatedLimit = relatedLimit;
    }

    /**
     * The code search's timeout.
     *
     * @return the timeout
     */
    public Duration getTimeout() {
      return timeout;
    }

    /**
     * Sets the code search's timeout.
     *
     * @param timeout the timeout
     */
    public void setTimeout(Duration timeout) {
      this.timeout = timeout;
    }

    /**
     * How many times the planner may ask for files or searches before it plans (git-agent#22).
     *
     * @return rounds; {@code 0} turns the lookups off
     */
    public int getLookupRounds() {
      return lookupRounds;
    }

    /**
     * Sets how many lookup rounds the planner gets.
     *
     * @param lookupRounds rounds
     */
    public void setLookupRounds(int lookupRounds) {
      this.lookupRounds = lookupRounds;
    }

    /**
     * The size limit of everything the lookups add, all rounds together.
     *
     * @return characters
     */
    public int getLookupChars() {
      return lookupChars;
    }

    /**
     * Sets the lookups' size limit.
     *
     * @param lookupChars characters
     */
    public void setLookupChars(int lookupChars) {
      this.lookupChars = lookupChars;
    }
  }

  /**
   * Returns the API compatibility check's settings ({@code git-agent.api-compat.*}).
   *
   * @return the settings
   */
  public ApiCompat getApiCompat() {
    return apiCompat;
  }

  /**
   * Sets the API compatibility check's settings.
   *
   * @param apiCompat the settings
   */
  public void setApiCompat(ApiCompat apiCompat) {
    this.apiCompat = apiCompat;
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
    private String checkCommand = "./gradlew check -PskipFrontend --console=plain -q";

    /**
     * Returns the command run after {@link #getCommand()} passes: the repo's tests, PMD and
     * coverage gate, as CI runs them (git-agent#14). Blank: only the compile check runs.
     *
     * @return the command, or blank
     */
    public String getCheckCommand() {
      return checkCommand;
    }

    /**
     * Sets the command run after the compile check passes.
     *
     * @param checkCommand the command, or blank for none
     */
    public void setCheckCommand(String checkCommand) {
      this.checkCommand = checkCommand;
    }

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

  /**
   * Returns the settings of {@code create_app} and {@code enhance_app} ({@code
   * git-agent.create-app.*}).
   *
   * @return the app-generation settings
   */
  public CreateApp getCreateApp() {
    return createApp;
  }

  /**
   * Sets the app-generation settings.
   *
   * @param createApp the app-generation settings
   */
  public void setCreateApp(CreateApp createApp) {
    this.createApp = createApp;
  }

  /**
   * Returns the run queue's settings ({@code git-agent.queue.*}).
   *
   * @return the queue settings
   */
  public Queue getQueue() {
    return queue;
  }

  /**
   * Sets the run queue's settings.
   *
   * @param queue the queue settings
   */
  public void setQueue(Queue queue) {
    this.queue = queue;
  }

  /**
   * Binds {@code git-agent.queue.*}: the lanes tool runs wait in ({@code
   * git-agent.queue.lanes.<name>.tools}, {@code .slots}). A tool in no lane runs at once.
   */
  public static class Queue {
    private Map<String, QueueLane> lanes = new LinkedHashMap<>();

    /**
     * Returns the lanes by name.
     *
     * @return name → lane
     */
    public Map<String, QueueLane> getLanes() {
      return lanes;
    }

    /**
     * Sets the lanes.
     *
     * @param lanes name → lane
     */
    public void setLanes(Map<String, QueueLane> lanes) {
      this.lanes = lanes;
    }
  }

  /**
   * Returns the Forgejo API settings ({@code git-agent.forgejo.*}).
   *
   * @return the settings
   */
  public Forgejo getForgejo() {
    return forgejo;
  }

  /**
   * Sets the Forgejo API settings.
   *
   * @param forgejo the settings
   */
  public void setForgejo(Forgejo forgejo) {
    this.forgejo = forgejo;
  }

  /**
   * Returns the app requests' settings ({@code git-agent.apps.*}).
   *
   * @return the settings
   */
  public AppRequestSettings getApps() {
    return apps;
  }

  /**
   * Sets the app requests' settings.
   *
   * @param apps the settings
   */
  public void setApps(AppRequestSettings apps) {
    this.apps = apps;
  }

  /**
   * Returns the disk prune's settings ({@code git-agent.prune.*}).
   *
   * @return the settings
   */
  public Prune getPrune() {
    return prune;
  }

  /**
   * Sets the disk prune's settings.
   *
   * @param prune the settings
   */
  public void setPrune(Prune prune) {
    this.prune = prune;
  }

  /**
   * Returns the build sandbox's settings ({@code git-agent.sandbox.*}, git-agent#12).
   *
   * @return the settings
   */
  public SandboxSettings getSandbox() {
    return sandbox;
  }

  /**
   * Sets the build sandbox's settings.
   *
   * @param sandbox the settings
   */
  public void setSandbox(SandboxSettings sandbox) {
    this.sandbox = sandbox;
  }

  /**
   * Returns the paths the planner may not change ({@code git-agent.protected-paths.*},
   * git-agent#12).
   *
   * @return the settings
   */
  public ProtectedPathSettings getProtectedPaths() {
    return protectedPaths;
  }

  /**
   * Sets the protected-path settings.
   *
   * @param protectedPaths the settings
   */
  public void setProtectedPaths(ProtectedPathSettings protectedPaths) {
    this.protectedPaths = protectedPaths;
  }

  /**
   * The disk prune (git-agent#19): old create_app runs kept by the run kit, and per-run clones a
   * crash or restart left in the workspace's {@code work/}.
   */
  public static class Prune {
    private boolean enabled = true;
    private String runsDir = "";
    private int keepRuns = 3;
    private Duration workMaxAge = Duration.ofDays(7);

    /**
     * Returns whether the prune runs.
     *
     * @return whether it does
     */
    public boolean isEnabled() {
      return enabled;
    }

    /**
     * Sets whether the prune runs.
     *
     * @param enabled whether it does
     */
    public void setEnabled(boolean enabled) {
      this.enabled = enabled;
    }

    /**
     * Returns the run kit's folder ({@code RUNS_DIR}), whose {@code apps/<run>/<app>} folders are
     * pruned; blank leaves it alone.
     *
     * @return the folder
     */
    public String getRunsDir() {
      return runsDir;
    }

    /**
     * Sets the run kit's folder.
     *
     * @param runsDir the folder, or blank
     */
    public void setRunsDir(String runsDir) {
      this.runsDir = runsDir;
    }

    /**
     * Returns how many runs of each app are kept, the newest.
     *
     * @return the count
     */
    public int getKeepRuns() {
      return keepRuns;
    }

    /**
     * Sets how many runs of each app are kept.
     *
     * @param keepRuns the count
     */
    public void setKeepRuns(int keepRuns) {
      this.keepRuns = keepRuns;
    }

    /**
     * Returns the age after which a per-run clone left in {@code work/} is removed.
     *
     * @return the age
     */
    public Duration getWorkMaxAge() {
      return workMaxAge;
    }

    /**
     * Sets the age after which a per-run clone left in {@code work/} is removed.
     *
     * @param workMaxAge the age
     */
    public void setWorkMaxAge(Duration workMaxAge) {
      this.workMaxAge = workMaxAge;
    }
  }

  /**
   * App requests (git-agent#8): an issue in the request repo asks git-agent for a new app;
   * git-agent creates its repos in the apps organization and opens a pull request into each.
   */
  public static class AppRequestSettings {
    private boolean enabled;
    private String org = "apps";
    private String requestRepo = "app-requests";
    private String repoUrlTemplate = "ssh://git@synology.blantz.net:2222/apps/{name}.git";
    private String branch = "master";

    /**
     * Returns whether git-agent works app requests (with the pull-request flow on).
     *
     * @return whether it does
     */
    public boolean isEnabled() {
      return enabled;
    }

    /**
     * Sets whether git-agent works app requests.
     *
     * @param enabled whether it does
     */
    public void setEnabled(boolean enabled) {
      this.enabled = enabled;
    }

    /**
     * Returns the organization the apps' repos are created in, which holds the request repo.
     *
     * @return the organization
     */
    public String getOrg() {
      return org;
    }

    /**
     * Sets the apps' organization.
     *
     * @param org the organization
     */
    public void setOrg(String org) {
      this.org = org;
    }

    /**
     * Returns the repo whose labelled issues are app requests.
     *
     * @return the repo's name in the organization
     */
    public String getRequestRepo() {
      return requestRepo;
    }

    /**
     * Sets the request repo.
     *
     * @param requestRepo the repo's name in the organization
     */
    public void setRequestRepo(String requestRepo) {
      this.requestRepo = requestRepo;
    }

    /**
     * Returns where an app's repo is pushed, {@code {name}} its name.
     *
     * @return the URL template
     */
    public String getRepoUrlTemplate() {
      return repoUrlTemplate;
    }

    /**
     * Sets where an app's repo is pushed.
     *
     * @param repoUrlTemplate the URL template
     */
    public void setRepoUrlTemplate(String repoUrlTemplate) {
      this.repoUrlTemplate = repoUrlTemplate;
    }

    /**
     * Returns each app repo's default branch: the generated app is pushed to it, and changes to the
     * app come as pull requests into it (git-agent#11).
     *
     * @return the branch, {@code master} by default
     */
    public String getBranch() {
      return branch;
    }

    /**
     * Sets the apps' default branch.
     *
     * @param branch the branch
     */
    public void setBranch(String branch) {
      this.branch = branch;
    }
  }

  /**
   * Returns the pull-request flow's settings ({@code git-agent.pulls.*}).
   *
   * @return the settings
   */
  public Pulls getPulls() {
    return pulls;
  }

  /**
   * Sets the pull-request flow's settings.
   *
   * @param pulls the settings
   */
  public void setPulls(Pulls pulls) {
    this.pulls = pulls;
  }

  /** Where git-agent reaches Forgejo's API, as which user, and where its forks are. */
  public static class Forgejo {
    private String url = "http://synology.blantz.net:3000";
    private String tokenFile = "";
    private String org = "ai";
    private String forkOwner = "git-agent";

    /**
     * Returns Forgejo's base URL.
     *
     * @return the URL
     */
    public String getUrl() {
      return url;
    }

    /**
     * Sets Forgejo's base URL.
     *
     * @param url the URL
     */
    public void setUrl(String url) {
      this.url = url;
    }

    /**
     * Returns the file holding git-agent's API token ({@code ~/} allowed; blank for none).
     *
     * @return the path
     */
    public String getTokenFile() {
      return tokenFile;
    }

    /**
     * Sets the token file.
     *
     * @param tokenFile the path
     */
    public void setTokenFile(String tokenFile) {
      this.tokenFile = tokenFile;
    }

    /**
     * Returns the organization that owns the repos.
     *
     * @return the organization
     */
    public String getOrg() {
      return org;
    }

    /**
     * Sets the organization.
     *
     * @param org the organization
     */
    public void setOrg(String org) {
      this.org = org;
    }

    /**
     * Returns the user that owns git-agent's forks.
     *
     * @return the user
     */
    public String getForkOwner() {
      return forkOwner;
    }

    /**
     * Sets the fork owner.
     *
     * @param forkOwner the user
     */
    public void setForkOwner(String forkOwner) {
      this.forkOwner = forkOwner;
    }
  }

  /**
   * The pull-request flow: write-back tools file an issue; git-agent works the labelled issues one
   * at a time, pushes to its fork and opens a pull request.
   */
  public static class Pulls {
    private boolean enabled;
    private Duration pollInterval = Duration.ofMinutes(1);
    private String label = "git-agent";
    private List<String> reviewers = new ArrayList<>(List.of("brian"));
    private List<String> allowedUsers = new ArrayList<>(List.of("brian"));
    private int maxRounds = 5;
    private String trigger = "/git-agent";
    private String ciLogs = "";
    private boolean reviewIssues = true;
    private String reviewLabel = "git-agent-review";

    /**
     * Returns whether {@code review_file} and {@code deep_code_review} file their report as a
     * review issue whose findings can be picked for fixing (git-agent#9).
     *
     * @return whether they do
     */
    public boolean isReviewIssues() {
      return reviewIssues;
    }

    /**
     * Sets whether reviews are filed as review issues.
     *
     * @param reviewIssues whether they are
     */
    public void setReviewIssues(boolean reviewIssues) {
      this.reviewIssues = reviewIssues;
    }

    /**
     * Returns the label of review issues, which the worker reads for picked findings.
     *
     * @return the label
     */
    public String getReviewLabel() {
      return reviewLabel;
    }

    /**
     * Sets the label of review issues.
     *
     * @param reviewLabel the label
     */
    public void setReviewLabel(String reviewLabel) {
      this.reviewLabel = reviewLabel;
    }

    /**
     * Returns how many times git-agent answers on one pull request (CI repairs plus revisions)
     * before it stops until asked again.
     *
     * @return the rounds
     */
    public int getMaxRounds() {
      return maxRounds;
    }

    /**
     * Sets the rounds per pull request.
     *
     * @param maxRounds the rounds
     */
    public void setMaxRounds(int maxRounds) {
      this.maxRounds = maxRounds;
    }

    /**
     * Returns the comment prefix that asks git-agent to revise a pull request.
     *
     * @return the prefix
     */
    public String getTrigger() {
      return trigger;
    }

    /**
     * Sets the comment prefix.
     *
     * @param trigger the prefix
     */
    public void setTrigger(String trigger) {
      this.trigger = trigger;
    }

    /**
     * Returns the folder where CI saves each check's output as {@code <repo>-<commit>.log}.
     *
     * @return the folder, or blank for none
     */
    public String getCiLogs() {
      return ciLogs;
    }

    /**
     * Sets the CI log folder.
     *
     * @param ciLogs the folder
     */
    public void setCiLogs(String ciLogs) {
      this.ciLogs = ciLogs;
    }

    /**
     * Returns whose requests git-agent acts on, besides its own (git-agent#13).
     *
     * @return user names
     */
    public List<String> getAllowedUsers() {
      return allowedUsers;
    }

    /**
     * Sets whose requests git-agent acts on.
     *
     * @param allowedUsers user names
     */
    public void setAllowedUsers(List<String> allowedUsers) {
      this.allowedUsers = allowedUsers;
    }

    /**
     * Returns who is asked to review each pull request git-agent opens.
     *
     * @return user names
     */
    public List<String> getReviewers() {
      return reviewers;
    }

    /**
     * Sets who is asked to review each pull request.
     *
     * @param reviewers user names
     */
    public void setReviewers(List<String> reviewers) {
      this.reviewers = reviewers;
    }

    /**
     * Returns whether the flow is on (off: write-back tools push a proposal branch as before).
     *
     * @return whether it is on
     */
    public boolean isEnabled() {
      return enabled;
    }

    /**
     * Turns the flow on or off.
     *
     * @param enabled whether it is on
     */
    public void setEnabled(boolean enabled) {
      this.enabled = enabled;
    }

    /**
     * Returns how often the labelled issues are read.
     *
     * @return the interval
     */
    public Duration getPollInterval() {
      return pollInterval;
    }

    /**
     * Sets how often the labelled issues are read.
     *
     * @param pollInterval the interval
     */
    public void setPollInterval(Duration pollInterval) {
      this.pollInterval = pollInterval;
    }

    /**
     * Returns the label that puts an issue in git-agent's queue (and marks its pull requests).
     *
     * @return the label
     */
    public String getLabel() {
      return label;
    }

    /**
     * Sets the queue label.
     *
     * @param label the label
     */
    public void setLabel(String label) {
      this.label = label;
    }
  }

  /** One lane: the tools that wait in it and how many of their runs may run at once. */
  public static class QueueLane {
    private List<String> tools = new ArrayList<>();
    private int slots = 1;

    /**
     * Returns the MCP tool names that wait in this lane.
     *
     * @return the tool names
     */
    public List<String> getTools() {
      return tools;
    }

    /**
     * Sets the tool names.
     *
     * @param tools the MCP tool names
     */
    public void setTools(List<String> tools) {
      this.tools = tools;
    }

    /**
     * Returns how many runs may run at once.
     *
     * @return the slots (default 1)
     */
    public int getSlots() {
      return slots;
    }

    /**
     * Sets how many runs may run at once.
     *
     * @param slots the slots
     */
    public void setSlots(int slots) {
      this.slots = slots;
    }
  }

  /**
   * Returns the skills attached to each tool's coder prompt ({@code
   * git-agent.tool-skills[<tool>]=<skill>,…}); see {@code SkillLibrary}.
   *
   * @return tool name → skill names
   */
  public Map<String, List<String>> getToolSkills() {
    return toolSkills;
  }

  /**
   * Sets the skills attached to each tool.
   *
   * @param toolSkills tool name → skill names
   */
  public void setToolSkills(Map<String, List<String>> toolSkills) {
    this.toolSkills = toolSkills;
  }

  /**
   * Binds {@code git-agent.create-app.*}: the stack, port and build check of the apps {@code
   * create_app} scaffolds and {@code enhance_app} changes. A settings holder: one field per
   * property, hence the many fields.
   */
  @SuppressWarnings({"PMD.TooManyFields", "PMD.ExcessivePublicCount"})
  public static class CreateApp {

    /** Creates the settings with defaults; Spring binds overrides after construction. */
    public CreateApp() {}

    private int defaultPort = 8180;
    private int javaVersion = 21;
    private String springBootVersion = "4.2.0";
    private String dependencyManagementVersion = "1.1.7";
    private boolean buildEnabled = true;
    private String backendBuildCommand = "./gradlew build --console=plain -q";
    private String webBuildCommand =
        "npm install --no-audit --no-fund --ignore-scripts --legacy-peer-deps --loglevel=error && npx --no-install tsc --noEmit -p . && npx --no-install vite build --logLevel error && npx --no-install vitest run --passWithNoTests";
    private boolean coreCheck = true;
    private String mobileLayerCheckCommand =
        "npm install --no-audit --no-fund --ignore-scripts --legacy-peer-deps --loglevel=error"
            + " && npx --no-install tsc --noEmit -p .";
    private String mobileBuildCommand =
        "npm install --no-audit --no-fund --ignore-scripts --legacy-peer-deps --loglevel=error && npx --no-install tsc --noEmit -p .";
    private Duration buildTimeout = Duration.ofMinutes(20);
    private int repairRounds = 5;
    private int stallRounds = 2;
    private int repairMinutes = 60;
    private boolean crudTemplates = true;
    private String npmAllowlist = DEFAULT_NPM_ALLOWLIST;
    private double coverageMinimum;
    private double webCoverageMinimum;
    private boolean editRepairs = true;
    private boolean escalate = true;
    private boolean bestOfTwo = true;
    private boolean dropFailingTests = true;
    private boolean parallelTypes = true;
    private int editMinLines = 40;
    private boolean layerChecks = true;
    private int layerCheckAttempts = 2;
    private String webLayerCheckCommand =
        "npm install --no-audit --no-fund --ignore-scripts --legacy-peer-deps --loglevel=error"
            + " && npx --no-install tsc --noEmit -p .";
    private String backendLayerCheckCommand =
        "./gradlew compileJava compileTestJava --console=plain -q";
    private String extraPath = "/usr/local/bin:/opt/homebrew/bin";

    /**
     * Returns the backend port a generated app uses when the request names none (8080 is the
     * router's on defiant).
     *
     * @return the value
     */
    public int getDefaultPort() {
      return defaultPort;
    }

    /**
     * Sets the backend port a generated app uses when the request names none (8080 is the router's
     * on defiant).
     *
     * @param defaultPort the value
     */
    public void setDefaultPort(int defaultPort) {
      this.defaultPort = defaultPort;
    }

    /**
     * Returns the Java toolchain version generated backends target.
     *
     * @return the value
     */
    public int getJavaVersion() {
      return javaVersion;
    }

    /**
     * Sets the Java toolchain version generated backends target.
     *
     * @param javaVersion the value
     */
    public void setJavaVersion(int javaVersion) {
      this.javaVersion = javaVersion;
    }

    /**
     * Returns the Spring Boot Gradle plugin version generated backends use.
     *
     * @return the value
     */
    public String getSpringBootVersion() {
      return springBootVersion;
    }

    /**
     * Sets the Spring Boot Gradle plugin version generated backends use.
     *
     * @param springBootVersion the value
     */
    public void setSpringBootVersion(String springBootVersion) {
      this.springBootVersion = springBootVersion;
    }

    /**
     * Returns the {@code io.spring.dependency-management} plugin version generated backends use.
     *
     * @return the value
     */
    public String getDependencyManagementVersion() {
      return dependencyManagementVersion;
    }

    /**
     * Sets the {@code io.spring.dependency-management} plugin version generated backends use.
     *
     * @param dependencyManagementVersion the value
     */
    public void setDependencyManagementVersion(String dependencyManagementVersion) {
      this.dependencyManagementVersion = dependencyManagementVersion;
    }

    /**
     * Returns whether generated apps are built and repaired before they are committed.
     *
     * @return the value
     */
    public boolean isBuildEnabled() {
      return buildEnabled;
    }

    /**
     * Sets whether generated apps are built and repaired before they are committed.
     *
     * @param buildEnabled the value
     */
    public void setBuildEnabled(boolean buildEnabled) {
      this.buildEnabled = buildEnabled;
    }

    /**
     * Returns the shell command that builds and tests a generated backend.
     *
     * @return the value
     */
    public String getBackendBuildCommand() {
      return backendBuildCommand;
    }

    /**
     * Sets the shell command that builds and tests a generated backend.
     *
     * @param backendBuildCommand the value
     */
    public void setBackendBuildCommand(String backendBuildCommand) {
      this.backendBuildCommand = backendBuildCommand;
    }

    /**
     * Returns the shell command that installs, type-checks and builds a generated React app.
     *
     * @return the value
     */
    public String getWebBuildCommand() {
      return webBuildCommand;
    }

    /**
     * Sets the shell command that installs, type-checks and builds a generated React app.
     *
     * @param webBuildCommand the value
     */
    public void setWebBuildCommand(String webBuildCommand) {
      this.webBuildCommand = webBuildCommand;
    }

    /**
     * Returns whether a frontend in a workspace (git-agent#5) has the shared core checked (its
     * types and tests) before its own build.
     *
     * @return whether it does (default true)
     */
    public boolean isCoreCheck() {
      return coreCheck;
    }

    /**
     * Sets whether the core is checked first.
     *
     * @param coreCheck whether it is
     */
    public void setCoreCheck(boolean coreCheck) {
      this.coreCheck = coreCheck;
    }

    /**
     * Returns the mobile app's compile between layers (a type check).
     *
     * @return the command
     */
    public String getMobileLayerCheckCommand() {
      return mobileLayerCheckCommand;
    }

    /**
     * Sets the mobile app's layer check.
     *
     * @param mobileLayerCheckCommand the command
     */
    public void setMobileLayerCheckCommand(String mobileLayerCheckCommand) {
      this.mobileLayerCheckCommand = mobileLayerCheckCommand;
    }

    /**
     * Returns the shell command that installs and type-checks a generated React Native app.
     *
     * @return the value
     */
    public String getMobileBuildCommand() {
      return mobileBuildCommand;
    }

    /**
     * Sets the shell command that installs and type-checks a generated React Native app.
     *
     * @param mobileBuildCommand the value
     */
    public void setMobileBuildCommand(String mobileBuildCommand) {
      this.mobileBuildCommand = mobileBuildCommand;
    }

    /**
     * Returns the maximum run time of one build of a generated app.
     *
     * @return the value
     */
    public Duration getBuildTimeout() {
      return buildTimeout;
    }

    /**
     * Sets the maximum run time of one build of a generated app.
     *
     * @param buildTimeout the value
     */
    public void setBuildTimeout(Duration buildTimeout) {
      this.buildTimeout = buildTimeout;
    }

    /**
     * Returns whether create_app repairs long files by edit blocks rather than whole rewrites.
     *
     * @return the value
     */
    public boolean isEditRepairs() {
      return editRepairs;
    }

    /**
     * Sets whether create_app repairs long files by edit blocks rather than whole rewrites.
     *
     * @param editRepairs the value
     */
    public void setEditRepairs(boolean editRepairs) {
      this.editRepairs = editRepairs;
    }

    /**
     * Returns the number of lines from which a repaired file is edited rather than rewritten.
     *
     * @return the value
     */
    public int getEditMinLines() {
      return editMinLines;
    }

    /**
     * Sets the number of lines from which a repaired file is edited rather than rewritten.
     *
     * @param editMinLines the value
     */
    public void setEditMinLines(int editMinLines) {
      this.editMinLines = editMinLines;
    }

    /**
     * Returns whether create_app compiles and repairs each layer of files before writing the next.
     *
     * @return the value
     */
    public boolean isLayerChecks() {
      return layerChecks;
    }

    /**
     * Sets whether create_app compiles and repairs each layer of files before writing the next.
     *
     * @param layerChecks the value
     */
    public void setLayerChecks(boolean layerChecks) {
      this.layerChecks = layerChecks;
    }

    /**
     * Returns how many repair attempts a layer check makes.
     *
     * @return the value
     */
    public int getLayerCheckAttempts() {
      return layerCheckAttempts;
    }

    /**
     * Sets how many repair attempts a layer check makes.
     *
     * @param layerCheckAttempts the value
     */
    public void setLayerCheckAttempts(int layerCheckAttempts) {
      this.layerCheckAttempts = layerCheckAttempts;
    }

    /**
     * Returns the command that compiles a web app between layers.
     *
     * @return the value
     */
    public String getWebLayerCheckCommand() {
      return webLayerCheckCommand;
    }

    /**
     * Sets the command that compiles a web app between layers.
     *
     * @param webLayerCheckCommand the value
     */
    public void setWebLayerCheckCommand(String webLayerCheckCommand) {
      this.webLayerCheckCommand = webLayerCheckCommand;
    }

    /**
     * Returns the command that compiles a backend between layers.
     *
     * @return the value
     */
    public String getBackendLayerCheckCommand() {
      return backendLayerCheckCommand;
    }

    /**
     * Sets the command that compiles a backend between layers.
     *
     * @param backendLayerCheckCommand the value
     */
    public void setBackendLayerCheckCommand(String backendLayerCheckCommand) {
      this.backendLayerCheckCommand = backendLayerCheckCommand;
    }

    /**
     * Returns whether a repair round after one that made the build worse is diagnosed by the
     * escalation model.
     *
     * @return the value
     */
    public boolean isEscalate() {
      return escalate;
    }

    /**
     * Sets whether a repair round after one that made the build worse is diagnosed by the
     * escalation model.
     *
     * @param escalate the value
     */
    public void setEscalate(boolean escalate) {
      this.escalate = escalate;
    }

    /**
     * Returns whether a repair round after one that made the build worse tries two repairs and
     * keeps the better.
     *
     * @return the value
     */
    public boolean isBestOfTwo() {
      return bestOfTwo;
    }

    /**
     * Sets whether a repair round after one that made the build worse tries two repairs and keeps
     * the better.
     *
     * @param bestOfTwo the value
     */
    public void setBestOfTwo(boolean bestOfTwo) {
      this.bestOfTwo = bestOfTwo;
    }

    /**
     * Returns whether, once the repair rounds stop with only test cases failing, those cases are
     * dropped when the build then passes.
     *
     * @return the value
     */
    public boolean isDropFailingTests() {
      return dropFailingTests;
    }

    /**
     * Sets whether, once the repair rounds stop with only test cases failing, those cases are
     * dropped when the build then passes.
     *
     * @param dropFailingTests the value
     */
    public void setDropFailingTests(boolean dropFailingTests) {
      this.dropFailingTests = dropFailingTests;
    }

    /**
     * Returns whether create_app scaffolds the repos of a multi-type app at the same time.
     *
     * @return the value
     */
    public boolean isParallelTypes() {
      return parallelTypes;
    }

    /**
     * Sets whether create_app scaffolds the repos of a multi-type app at the same time.
     *
     * @param parallelTypes the value
     */
    public void setParallelTypes(boolean parallelTypes) {
      this.parallelTypes = parallelTypes;
    }

    /**
     * Returns the line-coverage share a generated backend's build must reach (a JaCoCo gate in its
     * {@code build.gradle.kts}), or 0 for no gate.
     *
     * @return the minimum, 0 to 1
     */
    public double getCoverageMinimum() {
      return coverageMinimum;
    }

    /**
     * Sets the line-coverage share a generated backend's build must reach, 0 for no gate.
     *
     * @param coverageMinimum the minimum, 0 to 1
     */
    public void setCoverageMinimum(double coverageMinimum) {
      this.coverageMinimum = coverageMinimum;
    }

    /**
     * Returns the line-coverage share a generated React app's build must reach (a Vitest gate in
     * its {@code vite.config.ts}), or 0 for no gate.
     *
     * @return the minimum, 0 to 1
     */
    public double getWebCoverageMinimum() {
      return webCoverageMinimum;
    }

    /**
     * Sets the line-coverage share a generated React app's build must reach, 0 for no gate.
     *
     * @param webCoverageMinimum the minimum, 0 to 1
     */
    public void setWebCoverageMinimum(double webCoverageMinimum) {
      this.webCoverageMinimum = webCoverageMinimum;
    }

    /**
     * Returns how many build-fix rounds run after a failed build of a generated app.
     *
     * @return the value
     */
    public int getRepairRounds() {
      return repairRounds;
    }

    /**
     * Sets how many build-fix rounds run after a failed build of a generated app.
     *
     * @param repairRounds the value
     */
    public void setRepairRounds(int repairRounds) {
      this.repairRounds = repairRounds;
    }

    /**
     * Repair rounds in a row that may end without improving the build before the repairs stop; 0
     * never stops early.
     *
     * @return the rounds
     */
    public int getStallRounds() {
      return stallRounds;
    }

    /**
     * Sets {@link #getStallRounds()}.
     *
     * @param stallRounds the value
     */
    public void setStallRounds(int stallRounds) {
      this.stallRounds = stallRounds;
    }

    /**
     * Minutes an app's repairs may take, from its first build; no round starts after that (run 36's
     * API repairs took 2.5 hours). 0 never stops early.
     *
     * @return the minutes
     */
    public int getRepairMinutes() {
      return repairMinutes;
    }

    /**
     * The npm packages a repair may add to a generated app's {@code package.json}, each at a pinned
     * version (git-agent#12): {@code name@version}, comma-separated.
     */
    public static final String DEFAULT_NPM_ALLOWLIST =
        "react-router@8.5.2,axios@1.7.9,@tanstack/react-query@5.62.0,date-fns@4.1.0,"
            + "react-icons@5.4.0,lucide-react@0.468.0,clsx@2.1.1,uuid@11.0.3,"
            + "@vitejs/plugin-react@6.3.0,@testing-library/dom@10.4.2,"
            + "@testing-library/jest-dom@8.0.0,@testing-library/react@16.3.3,"
            + "@testing-library/user-event@14.6.13,@types/node@22.20.7,@vitest/ui@5.1.2,"
            + "@vitest/coverage-v8@5.1.2";

    /**
     * Returns the npm allowlist as written: {@code name@version} entries, comma-separated.
     *
     * @return the allowlist
     */
    public String getNpmAllowlist() {
      return npmAllowlist;
    }

    /**
     * Sets the npm allowlist.
     *
     * @param npmAllowlist {@code name@version} entries, comma-separated
     */
    public void setNpmAllowlist(String npmAllowlist) {
      this.npmAllowlist = npmAllowlist;
    }

    /**
     * Returns the npm allowlist as package name → pinned version. An entry without a version is
     * left out: a repair only adds a package at a version named here.
     *
     * @return the allowlist
     */
    public Map<String, String> npmAllowlistMap() {
      return parseNpmAllowlist(npmAllowlist);
    }

    /**
     * Parses {@code name@version} entries, comma-separated ({@code @scope/name@version} too).
     *
     * @param text the entries, or {@code null}
     * @return name → version, in order
     */
    public static Map<String, String> parseNpmAllowlist(String text) {
      Map<String, String> map = new java.util.LinkedHashMap<>();
      if (text == null) {
        return map;
      }
      for (String entry : text.split(",")) {
        String e = entry.strip();
        int at = e.lastIndexOf('@');
        if (at > 0 && at < e.length() - 1) {
          map.put(e.substring(0, at), e.substring(at + 1));
        }
      }
      return map;
    }

    /**
     * Whether git-agent writes each entity's CRUD code and tests from templates ({@code
     * DomainModel}, {@code CrudBackend}, {@code CrudWeb}), leaving the coder only the app's own
     * rules and pages; off, or when the description's entities can't be read, the coder writes
     * every file.
     *
     * @return whether CRUD templates are used
     */
    public boolean isCrudTemplates() {
      return crudTemplates;
    }

    /**
     * Sets {@link #isCrudTemplates()}.
     *
     * @param crudTemplates the value
     */
    public void setCrudTemplates(boolean crudTemplates) {
      this.crudTemplates = crudTemplates;
    }

    /**
     * Sets {@link #getRepairMinutes()}.
     *
     * @param repairMinutes the value
     */
    public void setRepairMinutes(int repairMinutes) {
      this.repairMinutes = repairMinutes;
    }

    /**
     * Returns directories put in front of {@code PATH} for app builds (where {@code node} and
     * {@code npm} live; the launchd service's PATH has neither).
     *
     * @return the value
     */
    public String getExtraPath() {
      return extraPath;
    }

    /**
     * Sets directories put in front of {@code PATH} for app builds (where {@code node} and {@code
     * npm} live; the launchd service's PATH has neither).
     *
     * @param extraPath the value
     */
    public void setExtraPath(String extraPath) {
      this.extraPath = extraPath;
    }
  }

  /**
   * Binds {@code git-agent.api-compat.*}: before a pull request into a shared library is opened,
   * the proposal's public API is compared with the base branch's by the api-compat-mcp server
   * (cluster-build#81) and the result is noted in the pull request.
   */
  public static class ApiCompat {

    /** Creates the settings with defaults; Spring binds overrides after construction. */
    public ApiCompat() {}

    private boolean enabled;
    private String jar = "";
    private List<String> libraries = new ArrayList<>();
    private String workspace = "";
    private String command = "./gradlew classes -PskipFrontend --console=plain -q";
    private Duration timeout = Duration.ofMinutes(10);

    /**
     * Returns whether pull requests into the listed libraries get a compatibility note.
     *
     * @return {@code true} if on
     */
    public boolean isEnabled() {
      return enabled;
    }

    /**
     * Turns the compatibility note on or off.
     *
     * @param enabled {@code true} to check
     */
    public void setEnabled(boolean enabled) {
      this.enabled = enabled;
    }

    /**
     * Returns the api-compat-mcp jar git-agent starts for a comparison.
     *
     * @return the jar's path, or blank when none is set
     */
    public String getJar() {
      return jar;
    }

    /**
     * Sets the api-compat-mcp jar.
     *
     * @param jar the jar's path
     */
    public void setJar(String jar) {
      this.jar = jar;
    }

    /**
     * Returns the repos whose pull requests are checked: the shared libraries.
     *
     * @return the repo names, as in {@code git-agent.repos}
     */
    public List<String> getLibraries() {
      return libraries;
    }

    /**
     * Sets the repos whose pull requests are checked.
     *
     * @param libraries the repo names
     */
    public void setLibraries(List<String> libraries) {
      this.libraries = libraries;
    }

    /**
     * Returns the folder of checkouts whose sources are searched for uses of what breaks; its
     * {@code cluster-build/check-all.sh} names each library's dependents.
     *
     * @return the folder, or blank to search nothing
     */
    public String getWorkspace() {
      return workspace;
    }

    /**
     * Sets the folder of checkouts searched for uses.
     *
     * @param workspace the folder, or blank
     */
    public void setWorkspace(String workspace) {
      this.workspace = workspace;
    }

    /**
     * Returns the command that compiles a library's main classes, run like every build check (in
     * the sandbox when that is on).
     *
     * @return the shell command
     */
    public String getCommand() {
      return command;
    }

    /**
     * Sets the command that compiles a library's main classes.
     *
     * @param command the shell command
     */
    public void setCommand(String command) {
      this.command = command;
    }

    /**
     * Returns how long each build, and the comparison itself, may take.
     *
     * @return the limit
     */
    public Duration getTimeout() {
      return timeout;
    }

    /**
     * Sets how long each build and the comparison may take.
     *
     * @param timeout the limit
     */
    public void setTimeout(Duration timeout) {
      this.timeout = timeout;
    }
  }
}

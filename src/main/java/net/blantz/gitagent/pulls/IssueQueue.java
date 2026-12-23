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
package net.blantz.gitagent.pulls;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import net.blantz.gitagent.config.GitAgentProperties;
import net.blantz.gitagent.forgejo.ForgejoClient;
import net.blantz.gitagent.forgejo.ForgejoClient.Issue;
import net.blantz.gitagent.forgejo.ForgejoClient.Pull;
import net.blantz.gitagent.forgejo.ForgejoException;
import net.blantz.gitagent.forgejo.RepoNames;
import net.blantz.gitagent.git.GitRef;
import net.blantz.gitagent.status.ToolRunTracker;
import net.blantz.gitagent.tools.ApiCompatNote;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * git-agent's job queue: the open issues labelled {@code git-agent} ({@code git-agent.pulls.label})
 * in the repos it works on. A write-back tool call files one ({@link #file}); you can file one in
 * Forgejo yourself and add the label when it's ready. One at a time, oldest first, git-agent claims
 * an issue ({@code in-progress} and a comment), runs its tool, pushes the proposal branch to its
 * fork and opens a pull request that closes the issue when merged ({@code pr-open} and a comment).
 * An issue it can't run, or whose run proposes nothing, goes back to you ({@code needs-you}, the
 * queue label removed, and a comment saying why). Nothing is kept on git-agent's disk: after a
 * restart the issue it had claimed is worked again from the start.
 */
@Component
public class IssueQueue {

  static final String IN_PROGRESS = "in-progress";
  static final String PR_OPEN = "pr-open";
  static final String NEEDS_YOU = "needs-you";

  /**
   * An issue, app request, review issue or pull request labelled this is left alone until the label
   * is taken off: not started, not revised, not repaired.
   */
  static final String ON_HOLD = "on-hold";

  /** How the comment claiming an issue starts ({@link Attempts}). */
  static final String CLAIM = "git-agent is working on this";

  private static final Logger log = LoggerFactory.getLogger(IssueQueue.class);

  private final GitAgentProperties props;
  private final ForgejoClient forgejo;
  private final ToolRunTracker tracker;
  private final JobRunner runner;
  private final net.blantz.gitagent.forgejo.PullRequests pullRequests;
  private final QueueView view;
  private final @Nullable ApiCompatNote apiCompat;

  /**
   * Creates the queue.
   *
   * @param props the repos and the {@code git-agent.pulls.*} settings
   * @param forgejo the Forgejo API, as git-agent
   * @param tracker records each run for the status page
   * @param runner runs a job's write-back tool
   * @param view keeps the waiting issues for the status page
   */
  public IssueQueue(
      GitAgentProperties props,
      ForgejoClient forgejo,
      ToolRunTracker tracker,
      JobRunner runner,
      QueueView view) {
    this(props, forgejo, tracker, runner, view, null);
  }

  /**
   * Creates the queue.
   *
   * @param props the repos and the {@code git-agent.pulls.*} settings
   * @param forgejo the Forgejo API, as git-agent
   * @param tracker records each run for the status page
   * @param runner runs a job's write-back tool
   * @param view keeps the waiting issues for the status page
   * @param apiCompat writes a library pull request's compatibility section, or {@code null}
   */
  @Autowired
  public IssueQueue(
      GitAgentProperties props,
      ForgejoClient forgejo,
      ToolRunTracker tracker,
      JobRunner runner,
      QueueView view,
      @Nullable ApiCompatNote apiCompat) {
    this.props = props;
    this.forgejo = forgejo;
    this.tracker = tracker;
    this.runner = runner;
    this.view = view;
    this.apiCompat = apiCompat;
    this.pullRequests = new net.blantz.gitagent.forgejo.PullRequests(props, forgejo);
  }

  /**
   * Whether write-back tools go through the queue: {@code git-agent.pulls.enabled} and a token.
   *
   * @return whether it is on
   */
  public boolean enabled() {
    return props.getPulls().isEnabled() && forgejo.configured();
  }

  /**
   * Files a job as an issue in the repo the ref names, labelled for the queue.
   *
   * @param tool the write-back tool
   * @param ref {@code repo:branch[:path]}
   * @param description what to do, or {@code ""}
   * @return where the issue is and how many jobs are ahead of it
   * @throws IllegalArgumentException if the tool or repo isn't one the queue runs
   */
  public String file(String tool, String ref, String description) {
    if (!IssueForm.TOOLS.contains(tool)) {
      throw new IllegalArgumentException("Not a write-back tool: " + tool);
    }
    String repo = GitRef.parse(ref).repo();
    String forgejoRepo = RepoNames.of(props.getRepos()).forgejoName(repo);
    IssueForm.Job job = new IssueForm.Job(tool, ref, description == null ? "" : description);
    int ahead = waiting().size();
    Issue issue =
        forgejo.createIssue(
            forgejoRepo, IssueForm.title(job), IssueForm.body(job), List.of(label()));
    log.info("IssueQueue: filed {} as {}#{}", tool, forgejoRepo, issue.number());
    return "Queued as issue #"
        + issue.number()
        + " in "
        + forgejoRepo
        + ", "
        + ahead
        + " ahead of it: "
        + issue.url()
        + "\n\ngit-agent opens a pull request when it's done and links it on the issue; edit the"
        + " issue to change the job, or close it to drop it.";
  }

  /**
   * The issues waiting for git-agent, in the order it works them: one it had claimed before a
   * restart first, then oldest first. Issues with a pull request open are done.
   *
   * @return the issues
   */
  public List<Issue> waiting() {
    List<Issue> issues = new ArrayList<>();
    for (String repo : RepoNames.of(props.getRepos()).byForgejoName().keySet()) {
      try {
        forgejo.openIssues(repo, label()).stream()
            .filter(i -> !i.has(PR_OPEN) && !i.has(ON_HOLD))
            .forEach(issues::add);
      } catch (ForgejoException e) {
        log.warn("IssueQueue: can't list {}'s issues: {}", repo, e.getMessage());
      }
    }
    issues.sort(
        Comparator.comparing((Issue i) -> !i.has(IN_PROGRESS))
            .thenComparingInt(Issue::number)
            .thenComparing(Issue::repo));
    view.issues(issues, RepoNames.of(props.getRepos())::key);
    return issues;
  }

  /**
   * Works the first waiting issue, if the queue is on.
   *
   * @return whether there was one
   */
  public boolean workNext() {
    if (!enabled()) {
      return false;
    }
    List<Issue> waiting = waiting();
    if (waiting.isEmpty()) {
      return false;
    }
    work(waiting.get(0));
    return true;
  }

  private void work(Issue issue) {
    // waiting() lists the issues of the registered repos only.
    String repo =
        Objects.requireNonNull(RepoNames.of(props.getRepos()).key(issue.repo()), "registered");
    if (!Allowed.users(props).test(issue.author())) {
      giveBack(issue, Allowed.refusal(issue.author()));
      return;
    }
    IssueForm.Job job;
    try {
      job = IssueForm.parse(issue, repo);
    } catch (IllegalArgumentException e) {
      giveBack(issue, "git-agent can't run this issue as written. " + e.getMessage());
      return;
    }
    String exhausted = Attempts.exhausted(forgejo, issue, props.getForgejo().getForkOwner(), CLAIM);
    if (exhausted != null) {
      giveBack(issue, exhausted);
      return;
    }
    try {
      boolean again = issue.has(IN_PROGRESS);
      forgejo.setLabels(issue.repo(), issue.number(), plus(issue.labels(), IN_PROGRESS));
      forgejo.comment(
          issue.repo(),
          issue.number(),
          CLAIM
              + (again ? " again (it restarted while working on it)" : "")
              + ": `"
              + job.tool()
              + "` on `"
              + job.ref()
              + "`.");
      String report = tracker.track(job.tool(), args(job, issue), () -> runner.run(job));
      String branch = ToolRunTracker.proposalBranch(report);
      if (branch == null) {
        giveBack(issue, "git-agent finished without a change to propose:\n\n" + report);
        return;
      }
      String base = GitRef.parse(job.ref()).branch();
      // For a shared library: what the change does to the apps built on it (cluster-build#81).
      String compat = apiCompat == null ? "" : apiCompat.note(repo, branch, base);
      Pull pull =
          pullRequests.open(
              repo,
              branch,
              base,
              issue.title(),
              pullBody(report)
                  + compat
                  + "\n\nCloses #"
                  + issue.number()
                  + "\n\n<!-- git-agent issue="
                  + issue.number()
                  + " tool="
                  + job.tool()
                  + " -->");
      List<String> done = plus(minus(issue.labels(), IN_PROGRESS), PR_OPEN);
      forgejo.setLabels(issue.repo(), issue.number(), done);
      forgejo.comment(issue.repo(), issue.number(), "Pull request opened: " + pull.url());
      log.info("IssueQueue: {}#{} → pull request #{}", issue.repo(), issue.number(), pull.number());
    } catch (Exception e) {
      log.warn("IssueQueue: {}#{} failed", issue.repo(), issue.number(), e);
      giveBack(issue, "git-agent's run failed: " + e.getMessage());
    }
  }

  // Back to you: why in a comment, needs-you, out of the queue until you label it again.
  private void giveBack(Issue issue, String why) {
    try {
      forgejo.comment(
          issue.repo(),
          issue.number(),
          why + "\n\nAdd the `" + label() + "` label again when it's ready for another try.");
      List<String> labels = minus(minus(minus(issue.labels(), label()), IN_PROGRESS), PR_OPEN);
      forgejo.setLabels(issue.repo(), issue.number(), plus(labels, NEEDS_YOU));
    } catch (ForgejoException e) {
      log.warn(
          "IssueQueue: can't hand {}#{} back: {}", issue.repo(), issue.number(), e.getMessage());
    }
  }

  private static final java.util.regex.Pattern ACCEPT_DISCARD =
      java.util.regex.Pattern.compile("To accept:\n```\n[^`]*```\nTo discard:\n```\n[^`]*```\n?");

  /**
   * A report as a pull request's description: without the commands to merge or delete the proposal
   * branch by hand, which in a pull request are its Merge and Close buttons.
   *
   * @param report the tool's report
   * @return the description
   */
  static String pullBody(String report) {
    return ACCEPT_DISCARD.matcher(report).replaceAll("");
  }

  private String label() {
    return props.getPulls().getLabel();
  }

  private static ObjectNode args(IssueForm.Job job, Issue issue) {
    return JsonNodeFactory.instance
        .objectNode()
        .put("ref", job.ref())
        .put("description", job.description())
        .put("issue", issue.url());
  }

  private static List<String> plus(List<String> labels, String label) {
    List<String> out = new ArrayList<>(labels);
    if (!out.contains(label)) {
      out.add(label);
    }
    return out;
  }

  private static List<String> minus(List<String> labels, String label) {
    List<String> out = new ArrayList<>(labels);
    out.remove(label);
    return out;
  }
}

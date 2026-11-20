package com.lantz.gitagent.pulls;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.lantz.gitagent.config.GitAgentProperties;
import com.lantz.gitagent.forgejo.ForgejoClient;
import com.lantz.gitagent.forgejo.ForgejoClient.Issue;
import com.lantz.gitagent.forgejo.ForgejoClient.Pull;
import com.lantz.gitagent.forgejo.ForgejoException;
import com.lantz.gitagent.git.GitRef;
import com.lantz.gitagent.status.ToolRunTracker;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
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

  private static final Logger log = LoggerFactory.getLogger(IssueQueue.class);

  private final GitAgentProperties props;
  private final ForgejoClient forgejo;
  private final ToolRunTracker tracker;
  private final JobRunner runner;

  /**
   * Creates the queue.
   *
   * @param props the repos and the {@code git-agent.pulls.*} settings
   * @param forgejo the Forgejo API, as git-agent
   * @param tracker records each run for the status page
   * @param runner runs a job's write-back tool
   */
  public IssueQueue(
      GitAgentProperties props, ForgejoClient forgejo, ToolRunTracker tracker, JobRunner runner) {
    this.props = props;
    this.forgejo = forgejo;
    this.tracker = tracker;
    this.runner = runner;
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
    String forgejoRepo = forgejoNames().inverse(repo);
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
    for (String repo : forgejoNames().names.keySet()) {
      try {
        forgejo.openIssues(repo, label()).stream()
            .filter(i -> !i.has(PR_OPEN))
            .forEach(issues::add);
      } catch (ForgejoException e) {
        log.warn("IssueQueue: can't list {}'s issues: {}", repo, e.getMessage());
      }
    }
    issues.sort(
        Comparator.comparing((Issue i) -> !i.has(IN_PROGRESS))
            .thenComparingInt(Issue::number)
            .thenComparing(Issue::repo));
    return issues;
  }

  /** Works the first waiting issue, if the queue is on; the next poll takes the one after. */
  @Scheduled(
      fixedDelayString = "${git-agent.pulls.poll-interval:PT1M}",
      initialDelayString = "${git-agent.pulls.poll-interval:PT1M}")
  public void poll() {
    if (!enabled()) {
      return;
    }
    List<Issue> waiting = waiting();
    if (!waiting.isEmpty()) {
      work(waiting.get(0));
    }
  }

  private void work(Issue issue) {
    String repo = forgejoNames().names.get(issue.repo());
    IssueForm.Job job;
    try {
      job = IssueForm.parse(issue, repo);
    } catch (IllegalArgumentException e) {
      giveBack(issue, "git-agent can't run this issue as written. " + e.getMessage());
      return;
    }
    try {
      boolean again = issue.has(IN_PROGRESS);
      forgejo.setLabels(issue.repo(), issue.number(), plus(issue.labels(), IN_PROGRESS));
      forgejo.comment(
          issue.repo(),
          issue.number(),
          "git-agent is working on this"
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
      Pull pull =
          forgejo.createPull(
              issue.repo(),
              branch,
              GitRef.parse(job.ref()).branch(),
              issue.title(),
              pullBody(report)
                  + "\n\nCloses #"
                  + issue.number()
                  + "\n\n<!-- git-agent issue="
                  + issue.number()
                  + " tool="
                  + job.tool()
                  + " -->");
      forgejo.setLabels(issue.repo(), pull.number(), List.of(label()));
      forgejo.requestReview(issue.repo(), pull.number(), props.getPulls().getReviewers());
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

  // Forgejo's repo name (the URL's last part) ↔ git-agent's name for it (git-agent.repos key).
  private Names forgejoNames() {
    Map<String, String> names = new LinkedHashMap<>();
    props
        .getRepos()
        .forEach(
            (key, url) ->
                names.put(
                    url.replaceAll("/+$", "").replaceAll(".*/", "").replaceAll("\\.git$", ""),
                    key));
    return new Names(names);
  }

  private record Names(Map<String, String> names) {
    String inverse(String key) {
      return names.entrySet().stream()
          .filter(e -> e.getValue().equals(key))
          .map(Map.Entry::getKey)
          .findFirst()
          .orElseThrow(() -> new IllegalArgumentException("Unknown repo: " + key));
    }
  }
}

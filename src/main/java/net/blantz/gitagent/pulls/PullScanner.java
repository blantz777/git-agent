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
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import net.blantz.gitagent.config.GitAgentProperties;
import net.blantz.gitagent.forgejo.ForgejoClient;
import net.blantz.gitagent.forgejo.ForgejoClient.PullInfo;
import net.blantz.gitagent.forgejo.ForgejoException;
import net.blantz.gitagent.forgejo.RepoNames;
import net.blantz.gitagent.status.AgentMeters;
import net.blantz.gitagent.status.ToolRunTracker;
import net.blantz.gitagent.tools.PullReviser;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Looks after git-agent's open pull requests: deletes the fork branches of closed ones, keeps each
 * open one's labels in step with its state ({@code ci-failing}, {@code needs-you}), and does the
 * first task one of them needs ({@link PullTriage}): a revision for a {@code /git-agent} comment or
 * a "Request changes" review, a repair for a failed check (from the output CI saved), or a last
 * comment when a pull request has had its rounds. Every reply carries the marker of what it
 * answered.
 */
@Component
public class PullScanner {

  /** Lines of a CI log's end given to the repair. */
  static final int CI_LOG_LINES = 150;

  private static final Logger log = LoggerFactory.getLogger(PullScanner.class);

  private final GitAgentProperties props;
  private final ForgejoClient forgejo;
  private final ToolRunTracker tracker;
  private final PullReviser reviser;
  private final QueueView view;

  /**
   * Creates the scanner.
   *
   * @param props the repos and {@code git-agent.pulls.*}
   * @param forgejo the Forgejo API, as git-agent
   * @param tracker records each revision for the status page
   * @param reviser changes a pull request
   * @param view keeps the open pull requests for the status page
   */
  public PullScanner(
      GitAgentProperties props,
      ForgejoClient forgejo,
      ToolRunTracker tracker,
      PullReviser reviser,
      QueueView view) {
    this.props = props;
    this.forgejo = forgejo;
    this.tracker = tracker;
    this.reviser = reviser;
    this.view = view;
  }

  /** Where each run is recorded; none until Spring sets it (tests). */
  private net.blantz.gitagent.status.RunRecords records;

  // A pull request's description as it should read after a revision: as it is, unless set.
  private java.util.function.BiFunction<String, PullInfo, String> described =
      (key, pr) -> pr.body();

  /**
   * Sets what keeps a library pull request's "API compatibility" section in step with its revisions
   * (cluster-build#81).
   *
   * @param apiCompat the note writer
   */
  @org.springframework.beans.factory.annotation.Autowired(required = false)
  public void setApiCompat(net.blantz.gitagent.tools.ApiCompatNote apiCompat) {
    this.described = (key, pr) -> apiCompat.refreshed(key, pr.branch(), pr.base(), pr.body());
  }

  /**
   * Records how each pull request ended in the run that made it (git-agent#18).
   *
   * @param records the run records
   */
  @org.springframework.beans.factory.annotation.Autowired(required = false)
  public void setRunRecords(net.blantz.gitagent.status.RunRecords records) {
    this.records = records;
  }

  /**
   * One pass: clean up and label every repo's pull requests, then do the first task found.
   *
   * @return whether there was a task
   */
  public boolean workNext() {
    GitAgentProperties.Pulls cfg = props.getPulls();
    String self = props.getForgejo().getForkOwner();
    PullInfo chosen = null;
    PullTriage.Task task = null;
    List<QueueView.OpenPull> seen = new java.util.ArrayList<>();
    for (String repo : RepoNames.of(props.getRepos()).byForgejoName().keySet()) {
      try {
        for (ForgejoClient.ClosedPull closed : forgejo.closedPulls(repo)) {
          String branch = closed.branch();
          if (forgejo.deleteForkBranch(repo, branch)) {
            log.info(
                "PullScanner: deleted {}'s fork branch {} (pull request closed)", repo, branch);
            // The run that made it learns how it ended (git-agent#18).
            if (records != null) records.pullEnded(branch, closed.merged() ? "merged" : "closed");
          }
        }
        for (PullInfo pr : forgejo.openPulls(repo)) {
          String checks = forgejo.checks(repo, pr.sha());
          PullTriage.Decision d =
              PullTriage.decide(
                  pr,
                  checks,
                  forgejo.reviews(repo, pr.number()),
                  id -> forgejo.reviewComments(repo, pr.number(), id),
                  forgejo.comments(repo, pr.number()),
                  self,
                  Allowed.users(props),
                  cfg.getTrigger(),
                  cfg.getLabel(),
                  cfg.getMaxRounds());
          if (!new HashSet<>(d.labels()).equals(new HashSet<>(pr.labels()))) {
            forgejo.setLabels(repo, pr.number(), d.labels());
          }
          seen.add(
              new QueueView.OpenPull(
                  repo,
                  pr.number(),
                  pr.title(),
                  checks,
                  d.labels(),
                  QueueView.words(d.task()),
                  pr.url()));
          if (chosen == null && d.task() != null) {
            chosen = pr;
            task = d.task();
          }
        }
      } catch (ForgejoException e) {
        log.warn("PullScanner: can't read {}'s pull requests: {}", repo, e.getMessage());
      }
    }
    view.pulls(seen);
    AgentMeters.openPulls(
        seen.stream().map(p -> AgentMeters.pullState(p.labels(), p.checks())).toList());
    if (chosen == null) {
      return false;
    }
    act(chosen, Objects.requireNonNull(task, "chosen with its task"));
    return true;
  }

  /**
   * Asks git-agent to revise one of its open pull requests, as a {@code /git-agent} comment the
   * scanner then answers like yours ({@code revise_pr}).
   *
   * @param repo git-agent's name for the repo
   * @param number the pull request
   * @param instructions what to change
   * @return where the request is
   * @throws IllegalArgumentException if the repo is unknown, the pull request isn't an open one of
   *     git-agent's, or there are no instructions
   */
  public String request(String repo, int number, String instructions) {
    if (instructions == null || instructions.isBlank()) {
      throw new IllegalArgumentException("Say what to change: the instructions are empty");
    }
    String forgejoRepo = RepoNames.of(props.getRepos()).forgejoName(repo);
    PullInfo pr =
        forgejo.openPulls(forgejoRepo).stream()
            .filter(p -> p.number() == number)
            .findFirst()
            .orElseThrow(
                () ->
                    new IllegalArgumentException(
                        repo + " has no open git-agent pull request #" + number));
    forgejo.comment(
        forgejoRepo, number, props.getPulls().getTrigger() + " " + instructions.strip());
    return "Asked for a revision of pull request #"
        + number
        + " ("
        + pr.url()
        + "). git-agent answers on the pull request when it gets to it, after any waiting issues.";
  }

  private void act(PullInfo pr, PullTriage.Task task) {
    String repo = pr.repo();
    if (task.kind() == PullTriage.Kind.IGNORE) {
      forgejo.comment(
          repo,
          pr.number(),
          Allowed.refusal(task.instructions()) + "\n\n" + PullTriage.ignoredMarker(task.answers()));
      AgentMeters.answer("ai", task.kind().name(), "declined");
      return;
    }
    if (task.kind() == PullTriage.Kind.CAP) {
      forgejo.comment(
          repo,
          pr.number(),
          "git-agent has answered on this pull request "
              + props.getPulls().getMaxRounds()
              + " times and stops here. Comment `"
              + props.getPulls().getTrigger()
              + " <what to do>` to have it try again.\n\n"
              + PullTriage.CAP_MARKER);
      AgentMeters.answer("ai", task.kind().name(), "declined");
      return;
    }
    String what =
        task.kind() == PullTriage.Kind.CI_REPAIR
            ? "the failed check on " + pr.sha().substring(0, Math.min(7, pr.sha().length()))
            : task.answers().replace(':', ' ');
    String request = task.instructions();
    if (task.kind() == PullTriage.Kind.CI_REPAIR) {
      String output = ciLog(repo, pr.sha());
      if (output == null) {
        reply(
            pr,
            task,
            "The check failed on `"
                + pr.sha()
                + "`, but git-agent can't read its output (no CI log for it), so it changed"
                + " nothing.");
        AgentMeters.answer("ai", task.kind().name(), "no-log");
        return;
      }
      request =
          "The pull request's CI check failed. Fix the code so the check passes. The end of the"
              + " check's output:\n\n```\n"
              + output
              + "\n```";
    }
    // The scan lists the pulls of the registered repos only.
    String key = Objects.requireNonNull(RepoNames.of(props.getRepos()).key(repo), "registered");
    PullReviser.Outcome[] outcome = new PullReviser.Outcome[1];
    String revision = request;
    try {
      tracker.track(
          "revise_pr",
          JsonNodeFactory.instance.objectNode().put("pr", pr.url()).put("for", what),
          () -> {
            outcome[0] = reviser.revise(key, pr, revision, what, task.answers());
            return outcome[0].summary();
          });
      reply(
          pr,
          task,
          (outcome[0].pushed()
                  ? "git-agent revised this pull request for " + what + ".\n\n"
                  : "git-agent looked at " + what + " and changed nothing.\n\n")
              + outcome[0].summary());
      AgentMeters.answer("ai", task.kind().name(), outcome[0].pushed() ? "revised" : "unchanged");
      if (outcome[0].pushed()) {
        refreshApiCompat(key, pr);
      }
      if (outcome[0].needsYou()) {
        // A change git-agent won't make (a protected path): yours now, whatever the checks say.
        List<String> labels = new ArrayList<>(pr.labels());
        if (!labels.contains(props.getPulls().getLabel())) {
          labels.add(0, props.getPulls().getLabel());
        }
        if (!labels.contains(PullTriage.NEEDS_YOU)) {
          labels.add(PullTriage.NEEDS_YOU);
        }
        forgejo.setLabels(repo, pr.number(), labels);
      }
    } catch (Exception e) {
      log.warn("PullScanner: revising {}#{} failed", repo, pr.number(), e);
      reply(pr, task, "git-agent's revision for " + what + " failed: " + e.getMessage());
      AgentMeters.answer("ai", task.kind().name(), "failed");
    }
  }

  // After a revision the description's "API compatibility" section must describe the branch as
  // it is now. A note only: a refresh that fails leaves the revision as it is.
  private void refreshApiCompat(String key, PullInfo pr) {
    try {
      String body = described.apply(key, pr);
      if (!body.equals(pr.body())) {
        forgejo.editIssueBody(pr.repo(), pr.number(), body);
      }
    } catch (RuntimeException e) {
      log.warn(
          "PullScanner: {}#{}: the API compatibility note was not refreshed",
          pr.repo(),
          pr.number(),
          e);
    }
  }

  private void reply(PullInfo pr, PullTriage.Task task, String text) {
    forgejo.comment(pr.repo(), pr.number(), text + "\n\n" + PullTriage.marker(task.answers()));
  }

  // The end of the output CI saved for this commit, or null.
  private @Nullable String ciLog(String repo, String sha) {
    String dir = props.getPulls().getCiLogs();
    if (dir == null) {
      return null;
    }
    Path file = Path.of(dir).resolve(repo + "-" + sha + ".log");
    try {
      if (!Files.isRegularFile(file)) {
        return null;
      }
      List<String> lines = Files.readAllLines(file);
      return String.join(
          "\n", lines.subList(Math.max(0, lines.size() - CI_LOG_LINES), lines.size()));
    } catch (IOException e) {
      log.warn("PullScanner: can't read {}: {}", file, e.getMessage());
      return null;
    }
  }
}

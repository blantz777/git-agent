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
import java.io.File;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.LongConsumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.blantz.gitagent.config.GitAgentProperties;
import net.blantz.gitagent.forgejo.ForgejoClient;
import net.blantz.gitagent.forgejo.ForgejoClient.Issue;
import net.blantz.gitagent.forgejo.ForgejoClient.Pull;
import net.blantz.gitagent.forgejo.ForgejoClient.PullInfo;
import net.blantz.gitagent.forgejo.ForgejoException;
import net.blantz.gitagent.git.GitRunner;
import net.blantz.gitagent.git.GitWorkspace;
import net.blantz.gitagent.status.AgentMeters;
import net.blantz.gitagent.status.ToolRunTracker;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

/**
 * Changes to the apps in the apps organization (git-agent#11), as the issue queue and the pull
 * request scanner do for the {@code ai} repos:
 *
 * <ul>
 *   <li><b>Issues:</b> an issue labelled {@code git-agent} in an app's repo says what to change
 *       (its {@code ### Description} section, else its title and text). git-agent clones every repo
 *       of the app ({@code x-api} with {@code x}, {@code x-app}, …) from its default branch onto a
 *       work branch, runs {@code enhance_app} on them as one app (the API first, the contract
 *       shared), and opens a pull request in each repo that changed, with you as reviewer. The
 *       issue gets the links and {@code pr-open}; one that can't be done goes back to you ({@code
 *       needs-you}).
 *   <li><b>Pull requests:</b> git-agent's open pull requests in the apps' repos are labelled and
 *       answered like those in the {@code ai} repos ({@link PullTriage}): a {@code /git-agent}
 *       comment or a "Request changes" review is a change {@code enhance_app} makes on the pull
 *       request's branch, in that repo. The apps have no CI, so there are no check repairs. The
 *       branch of a closed one is deleted.
 * </ul>
 */
@Component
public class AppIssues {

  /** How the comment claiming an issue starts ({@link Attempts}). */
  static final String CLAIM = "git-agent is changing this app";

  /** How often a pull request is tried while Forgejo registers the pushed branch. */
  static final int PULL_ATTEMPTS = 6;

  /** The wait before the next try, times the try's number, in milliseconds. */
  static final long PULL_WAIT_MS = 2000;

  /** The longest title a pull request gets from its issue. */
  static final int MAX_TITLE = 72;

  private static final Logger log = LoggerFactory.getLogger(AppIssues.class);
  private static final Pattern DESCRIPTION =
      Pattern.compile("(?ms)^###\\s+Description\\s*$(.*?)(?=^###\\s|\\z)");
  private static final List<String> SUFFIXES = List.of("-api", "-app", "-web", "-mobile");

  /** Runs enhance_app on an app's repos; answers its report. */
  @FunctionalInterface
  public interface AppEnhancer {

    /**
     * Changes the repos as one app, committing on each one's current branch.
     *
     * @param name the app's name for the report
     * @param repos the repos' folders, each named after its repo
     * @param change what to change
     * @return enhance_app's report
     * @throws Exception when it fails
     */
    String enhance(String name, List<File> repos, String change) throws Exception;
  }

  private final GitAgentProperties props;
  private final ForgejoClient forgejo;
  private final ToolRunTracker tracker;
  private final AppEnhancer enhancer;
  private final GitRunner git;
  private final GitWorkspace workspace;

  private LongConsumer pause =
      ms -> {
        try {
          Thread.sleep(ms);
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          throw new IllegalStateException("Interrupted while waiting for Forgejo", e);
        }
      };

  /**
   * Creates the worker.
   *
   * @param props {@code git-agent.apps.*} and {@code git-agent.pulls.*}
   * @param forgejo the Forgejo API for the apps organization, as git-agent
   * @param tracker records each run for the status page
   * @param enhancer runs enhance_app
   * @param git clones and pushes the apps' repos
   * @param workspace where the clones go, and removes them
   */
  public AppIssues(
      GitAgentProperties props,
      @Qualifier("appsForgejoClient") ForgejoClient forgejo,
      ToolRunTracker tracker,
      AppEnhancer enhancer,
      GitRunner git,
      GitWorkspace workspace) {
    this.props = props;
    this.forgejo = forgejo;
    this.tracker = tracker;
    this.enhancer = enhancer;
    this.git = git;
    this.workspace = workspace;
  }

  /**
   * Replaces how the worker waits between tries (tests don't wait).
   *
   * @param pause takes the wait in milliseconds
   */
  void setPause(LongConsumer pause) {
    this.pause = pause;
  }

  /**
   * Whether app issues are worked: as app requests are (the pull-request flow and {@code
   * git-agent.apps.enabled} on, and a token).
   *
   * @return whether they are
   */
  public boolean enabled() {
    return props.getPulls().isEnabled() && props.getApps().isEnabled() && forgejo.configured();
  }

  /**
   * Works the first waiting issue in the apps' repos: one claimed before a restart first, then by
   * repo and number.
   *
   * @return whether there was one
   */
  public boolean workNext() {
    if (!enabled()) {
      return false;
    }
    List<String> repos = appRepos();
    List<Issue> waiting = new ArrayList<>();
    for (String repo : repos) {
      try {
        forgejo.openIssues(repo, label()).stream()
            .filter(i -> !i.has(IssueQueue.PR_OPEN) && !i.has(IssueQueue.ON_HOLD))
            .forEach(waiting::add);
      } catch (ForgejoException e) {
        log.warn("AppIssues: can't list {}'s issues: {}", repo, e.getMessage());
      }
    }
    AgentMeters.queued("app-issues", waiting.size());
    if (waiting.isEmpty()) {
      return false;
    }
    waiting.sort(
        Comparator.comparing((Issue i) -> !i.has(IssueQueue.IN_PROGRESS))
            .thenComparing(Issue::repo)
            .thenComparingInt(Issue::number));
    work(waiting.get(0), repos);
    return true;
  }

  /**
   * Labels git-agent's pull requests in the apps' repos, deletes the branches of closed ones, and
   * does the first task one needs.
   *
   * @return whether there was a task
   */
  public boolean reviseNext() {
    if (!enabled()) {
      return false;
    }
    GitAgentProperties.Pulls cfg = props.getPulls();
    String self = props.getForgejo().getForkOwner();
    PullInfo chosen = null;
    PullTriage.Task task = null;
    for (String repo : appRepos()) {
      try {
        for (ForgejoClient.ClosedPull closed : forgejo.closedPulls(repo)) {
          if (forgejo.deleteBranch(repo, closed.branch())) {
            log.info("AppIssues: deleted {}'s branch {} (pull request closed)", repo, closed);
          }
        }
        for (PullInfo pr : forgejo.openPulls(repo)) {
          PullTriage.Decision d =
              PullTriage.decide(
                  pr,
                  "", // the apps have no CI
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
          if (chosen == null && d.task() != null) {
            chosen = pr;
            task = d.task();
          }
        }
      } catch (ForgejoException e) {
        log.warn("AppIssues: can't read {}'s pull requests: {}", repo, e.getMessage());
      }
    }
    if (chosen == null) {
      return false;
    }
    act(chosen, Objects.requireNonNull(task, "chosen with its task"));
    return true;
  }

  // The apps' repos: the organization's, the request repo left out; none when it can't be read.
  private List<String> appRepos() {
    try {
      List<String> repos = new ArrayList<>(forgejo.orgRepos());
      repos.remove(props.getApps().getRequestRepo());
      return repos;
    } catch (ForgejoException e) {
      log.warn("AppIssues: can't list the apps' repos: {}", e.getMessage());
      return List.of();
    }
  }

  private void work(Issue issue, List<String> repos) {
    if (!Allowed.users(props).test(issue.author())) {
      giveBack(issue, Allowed.refusal(issue.author()));
      return;
    }
    String change = change(issue);
    String exhausted = Attempts.exhausted(forgejo, issue, props.getForgejo().getForkOwner(), CLAIM);
    if (exhausted != null) {
      giveBack(issue, exhausted);
      return;
    }
    List<String> set = siblings(issue.repo(), repos);
    String branch = "git-agent/enhance/" + issue.repo() + "-" + issue.number();
    File dir = new File(props.getWorkspace(), "work/apps/" + GitWorkspace.newRunId());
    try {
      forgejo.setLabels(issue.repo(), issue.number(), plus(issue.labels(), IssueQueue.IN_PROGRESS));
      forgejo.comment(
          issue.repo(),
          issue.number(),
          CLAIM
              + " (`"
              + String.join("`, `", set)
              + "`). It takes a while: building and testing each app can take an hour.");
      Map<String, File> clones = new LinkedHashMap<>();
      Map<String, String> starts = new LinkedHashMap<>();
      for (String name : set) {
        File clone = clone(name, props.getApps().getBranch(), dir);
        git.run(clone, "checkout", "--quiet", "-b", branch);
        clones.put(name, clone);
        starts.put(name, head(clone));
      }
      String report =
          tracker.track(
              "enhance_app",
              JsonNodeFactory.instance
                  .objectNode()
                  .put("name", appName(issue.repo()))
                  .put("description", change)
                  .put("issue", issue.url()),
              () -> enhancer.enhance(appName(issue.repo()), List.copyOf(clones.values()), change));
      List<String> links = new ArrayList<>();
      for (Map.Entry<String, File> e : clones.entrySet()) {
        String name = e.getKey();
        if (head(e.getValue()).equals(starts.get(name))) {
          continue;
        }
        git.run(e.getValue(), "push", "--quiet", url(name), "HEAD:refs/heads/" + branch);
        Pull pull =
            openPull(
                name,
                branch,
                title(issue),
                "git-agent's change for "
                    + props.getApps().getOrg()
                    + "/"
                    + issue.repo()
                    + "#"
                    + issue.number()
                    + (name.equals(issue.repo()) ? " (Closes #" + issue.number() + ")" : "")
                    + ". Comment `"
                    + props.getPulls().getTrigger()
                    + " <what to change>` for a revision.\n\n"
                    + AppRequests.pullBody(report));
        forgejo.setLabels(name, pull.number(), List.of(label()));
        forgejo.requestReview(name, pull.number(), props.getPulls().getReviewers());
        links.add("- `" + name + "`: " + pull.url());
      }
      if (links.isEmpty()) {
        giveBack(issue, "enhance_app changed nothing.\n\n" + folded(report));
        return;
      }
      forgejo.setLabels(
          issue.repo(),
          issue.number(),
          plus(minus(issue.labels(), IssueQueue.IN_PROGRESS), IssueQueue.PR_OPEN));
      forgejo.comment(
          issue.repo(),
          issue.number(),
          "Ready for review, one pull request per repo that changed:\n\n"
              + String.join("\n", links));
      log.info("AppIssues: {}#{} → {}", issue.repo(), issue.number(), links);
    } catch (Exception e) {
      log.warn("AppIssues: {}#{} failed", issue.repo(), issue.number(), e);
      giveBack(issue, "git-agent couldn't change the app: " + e.getMessage());
    } finally {
      workspace.remove(dir);
    }
  }

  private void act(PullInfo pr, PullTriage.Task task) {
    String repo = pr.repo();
    if (task.kind() == PullTriage.Kind.IGNORE) {
      forgejo.comment(
          repo,
          pr.number(),
          Allowed.refusal(task.instructions()) + "\n\n" + PullTriage.ignoredMarker(task.answers()));
      AgentMeters.answer("apps", task.kind().name(), "declined");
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
      AgentMeters.answer("apps", task.kind().name(), "declined");
      return;
    }
    String what = task.answers().replace(':', ' ');
    File dir = new File(props.getWorkspace(), "work/apps/" + GitWorkspace.newRunId());
    try {
      File clone = clone(repo, pr.branch(), dir);
      String start = head(clone);
      String report =
          tracker.track(
              "enhance_app",
              JsonNodeFactory.instance.objectNode().put("pr", pr.url()).put("for", what),
              () -> enhancer.enhance(repo, List.of(clone), task.instructions()));
      if (head(clone).equals(start)) {
        reply(
            pr, task, "git-agent looked at " + what + " and changed nothing.\n\n" + folded(report));
        AgentMeters.answer("apps", task.kind().name(), "unchanged");
        return;
      }
      git.run(clone, "push", "--quiet", url(repo), "HEAD:refs/heads/" + pr.branch());
      reply(pr, task, "git-agent revised this pull request for " + what + ".\n\n" + folded(report));
      AgentMeters.answer("apps", task.kind().name(), "revised");
    } catch (Exception e) {
      log.warn("AppIssues: revising {}#{} failed", repo, pr.number(), e);
      reply(pr, task, "git-agent's revision for " + what + " failed: " + e.getMessage());
      AgentMeters.answer("apps", task.kind().name(), "failed");
    } finally {
      workspace.remove(dir);
    }
  }

  private void reply(PullInfo pr, PullTriage.Task task, String text) {
    forgejo.comment(pr.repo(), pr.number(), text + "\n\n" + PullTriage.marker(task.answers()));
  }

  // A clone of the repo's branch, in a folder named after the repo.
  private File clone(String repo, String branch, File dir) {
    if (!dir.isDirectory() && !dir.mkdirs()) {
      throw new IllegalStateException("Can't create " + dir);
    }
    git.run(dir, "clone", "--quiet", "--branch", branch, url(repo), repo);
    return new File(dir, repo);
  }

  private String head(File clone) {
    return git.run(clone, "rev-parse", "HEAD").strip();
  }

  private String url(String repo) {
    return props.getApps().getRepoUrlTemplate().replace("{name}", repo);
  }

  /**
   * Opens the pull request, waiting for Forgejo to know the pushed branch (it registers a push in
   * the background; git-agent#8 got a 404 a second after one).
   */
  private Pull openPull(String repo, String branch, String title, String body) {
    for (int attempt = 1; ; attempt++) {
      try {
        return forgejo.createPullInRepo(repo, branch, props.getApps().getBranch(), title, body);
      } catch (ForgejoException e) {
        if (e.status() != 404 || attempt >= PULL_ATTEMPTS) {
          throw e;
        }
        log.info("AppIssues: {} doesn't know {} yet (try {})", repo, branch, attempt);
        pause.accept(PULL_WAIT_MS * attempt);
      }
    }
  }

  /**
   * What an issue asks to change: its {@code ### Description} section when it has one, else its
   * title and text.
   *
   * @param issue the issue
   * @return the change
   */
  static String change(Issue issue) {
    Matcher m = DESCRIPTION.matcher(issue.body());
    if (m.find() && !m.group(1).isBlank() && !IssueForm.NO_RESPONSE.equals(m.group(1).strip())) {
      return m.group(1).strip();
    }
    return (issue.title().strip() + "\n\n" + issue.body().strip()).strip();
  }

  /**
   * The repos of the app a repo belongs to, that repo first: {@code x-api} goes with {@code x},
   * {@code x-app}, {@code x-web} and {@code x-mobile}; any other repo {@code y} with {@code y-api},
   * and, when {@code y} ends in {@code -app}, {@code -web} or {@code -mobile}, with that base's
   * {@code -api} (create_app names a set {@code x-api} and {@code x-app}, or {@code x-app-api} and
   * {@code x-app} when the name already ends in {@code -app}).
   *
   * @param repo the issue's repo
   * @param repos the organization's repos
   * @return the app's repos that exist
   */
  static List<String> siblings(String repo, List<String> repos) {
    Set<String> candidates = new LinkedHashSet<>();
    candidates.add(repo);
    if (repo.endsWith("-api")) {
      String base = repo.substring(0, repo.length() - "-api".length());
      candidates.add(base);
      SUFFIXES.forEach(s -> candidates.add(base + s));
    } else {
      candidates.add(repo + "-api");
      for (String s : SUFFIXES) {
        if (repo.endsWith(s)) {
          candidates.add(repo.substring(0, repo.length() - s.length()) + "-api");
        }
      }
    }
    return candidates.stream().filter(r -> r.equals(repo) || repos.contains(r)).toList();
  }

  /**
   * The app's name for a repo: without {@code -api}.
   *
   * @param repo the repo
   * @return the name
   */
  static String appName(String repo) {
    return repo.endsWith("-api") ? repo.substring(0, repo.length() - "-api".length()) : repo;
  }

  // The pull request's title: the issue's, cut.
  private static String title(Issue issue) {
    String t = "enhance_app: " + issue.title().strip();
    return t.length() > MAX_TITLE ? t.substring(0, MAX_TITLE - 1) + "…" : t;
  }

  // A report under a fold, so a comment stays short.
  private static String folded(String report) {
    return "<details><summary>enhance_app's report</summary>\n\n"
        + AppRequests.pullBody(report)
        + "\n\n</details>";
  }

  private void giveBack(Issue issue, String why) {
    try {
      forgejo.comment(
          issue.repo(),
          issue.number(),
          why + "\n\nAdd the `" + label() + "` label again when it's ready for another try.");
      List<String> labels =
          minus(minus(minus(issue.labels(), label()), IssueQueue.IN_PROGRESS), IssueQueue.PR_OPEN);
      forgejo.setLabels(issue.repo(), issue.number(), plus(labels, IssueQueue.NEEDS_YOU));
    } catch (ForgejoException e) {
      log.warn(
          "AppIssues: can't hand {}#{} back: {}", issue.repo(), issue.number(), e.getMessage());
    }
  }

  private String label() {
    return props.getPulls().getLabel();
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

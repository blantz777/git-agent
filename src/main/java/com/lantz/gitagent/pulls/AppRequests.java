package com.lantz.gitagent.pulls;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.lantz.gitagent.config.GitAgentProperties;
import com.lantz.gitagent.forgejo.ForgejoClient;
import com.lantz.gitagent.forgejo.ForgejoClient.Issue;
import com.lantz.gitagent.forgejo.ForgejoClient.Pull;
import com.lantz.gitagent.forgejo.ForgejoException;
import com.lantz.gitagent.git.GitRunner;
import com.lantz.gitagent.status.ToolRunTracker;
import java.io.File;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

/**
 * App requests (git-agent#8): an issue in the request repo ({@code apps/app-requests}, labelled
 * {@code git-agent}, from its "New app" form) asks for a new app. git-agent claims it, runs {@code
 * create_app}, and for each repo it made creates the repo in the apps organization, pushes an empty
 * first commit as {@code main} and the app on {@code git-agent.apps.branch}, and opens a pull
 * request into {@code main} with you as reviewer. The request gets the links and {@code pr-open};
 * one that can't be done goes back to you ({@code needs-you}). As with the issue queue, the labels
 * are the only state.
 */
@Component
public class AppRequests {

  /** Git's empty tree, the first commit of every app's {@code main}. */
  static final String EMPTY_TREE = "4b825dc642cb6eb9a060e54bf8d69288fbee4904";

  /** How the comment claiming a request starts ({@link Attempts}). */
  static final String CLAIM = "git-agent is creating this app";

  /** The longest report a pull request carries, in characters. */
  static final int MAX_BODY = 50_000;

  private static final Logger log = LoggerFactory.getLogger(AppRequests.class);
  private static final Pattern HEADING = Pattern.compile("(?m)^###\\s+(.+?)\\s*$");
  private static final Pattern LOCAL_PATH = Pattern.compile("\\*\\*Local path:\\*\\* `([^`]+)`");
  private static final Pattern PUSH_BLOCK =
      Pattern.compile("Push to a new remote:\n```bash\n[^`]*```\n?");

  /**
   * What a request asks for.
   *
   * @param type the app types, as create_app takes them ({@code react+backend})
   * @param baseName the repo name to use, or {@code ""} to have one chosen
   * @param port the backend's port, or null for the default
   * @param description what the app does
   */
  record Request(String type, String baseName, Integer port, String description) {}

  /** Runs create_app for a request; answers its report. */
  @FunctionalInterface
  interface AppCreator {

    /**
     * Creates the app's local repos.
     *
     * @param request the request
     * @return create_app's report, naming each repo's local path
     * @throws Exception when it fails
     */
    String create(Request request) throws Exception;
  }

  private final GitAgentProperties props;
  private final ForgejoClient forgejo;
  private final ToolRunTracker tracker;
  private final AppCreator creator;
  private final GitRunner git;

  /**
   * Creates the request worker.
   *
   * @param props {@code git-agent.apps.*} and {@code git-agent.pulls.*}
   * @param forgejo the Forgejo API for the apps organization, as git-agent
   * @param tracker records each run for the status page
   * @param creator runs create_app
   * @param git pushes the apps' repos
   */
  public AppRequests(
      GitAgentProperties props,
      @Qualifier("appsForgejoClient") ForgejoClient forgejo,
      ToolRunTracker tracker,
      AppCreator creator,
      GitRunner git) {
    this.props = props;
    this.forgejo = forgejo;
    this.tracker = tracker;
    this.creator = creator;
    this.git = git;
  }

  /**
   * Whether app requests are worked: the pull-request flow and {@code git-agent.apps.enabled} on,
   * and a token.
   *
   * @return whether they are
   */
  public boolean enabled() {
    return props.getPulls().isEnabled() && props.getApps().isEnabled() && forgejo.configured();
  }

  /**
   * Works the first waiting request, if they're on: one claimed before a restart first, then the
   * oldest.
   *
   * @return whether there was one
   */
  public boolean workNext() {
    if (!enabled()) {
      return false;
    }
    List<Issue> waiting;
    try {
      waiting =
          new ArrayList<>(
              forgejo.openIssues(props.getApps().getRequestRepo(), label()).stream()
                  .filter(i -> !i.has(IssueQueue.PR_OPEN) && !i.has(IssueQueue.ON_HOLD))
                  .toList());
    } catch (ForgejoException e) {
      log.warn("AppRequests: can't list the requests: {}", e.getMessage());
      return false;
    }
    if (waiting.isEmpty()) {
      return false;
    }
    waiting.sort(
        Comparator.comparing((Issue i) -> !i.has(IssueQueue.IN_PROGRESS))
            .thenComparingInt(Issue::number));
    work(waiting.get(0));
    return true;
  }

  private void work(Issue issue) {
    if (!Allowed.users(props).test(issue.author())) {
      giveBack(issue, Allowed.refusal(issue.author()));
      return;
    }
    Request request;
    try {
      request = parse(issue);
    } catch (IllegalArgumentException e) {
      giveBack(issue, "git-agent can't create this app as written. " + e.getMessage());
      return;
    }
    String exhausted = Attempts.exhausted(forgejo, issue, props.getForgejo().getForkOwner(), CLAIM);
    if (exhausted != null) {
      giveBack(issue, exhausted);
      return;
    }
    try {
      forgejo.setLabels(issue.repo(), issue.number(), plus(issue.labels(), IssueQueue.IN_PROGRESS));
      forgejo.comment(
          issue.repo(),
          issue.number(),
          CLAIM
              + " (`"
              + request.type()
              + "`). It takes a while: an hour or more for an API with a web or mobile app.");
      String report =
          tracker.track(
              "create_app",
              JsonNodeFactory.instance
                  .objectNode()
                  .put("type", request.type())
                  .put("baseName", request.baseName())
                  .put("description", request.description())
                  .put("issue", issue.url()),
              () -> creator.create(request));
      List<String> paths = localPaths(report);
      if (paths.isEmpty()) {
        giveBack(issue, "create_app finished without an app:\n\n" + report);
        return;
      }
      List<String> links = new ArrayList<>();
      for (String path : paths) {
        File dir = new File(path);
        Pull pull = publish(dir, dir.getName(), issue, report);
        links.add("- `" + dir.getName() + "`: " + pull.url());
      }
      forgejo.setLabels(
          issue.repo(),
          issue.number(),
          plus(minus(issue.labels(), IssueQueue.IN_PROGRESS), IssueQueue.PR_OPEN));
      forgejo.comment(
          issue.repo(),
          issue.number(),
          "The app is ready for review, one pull request per repo:\n\n"
              + String.join("\n", links)
              + "\n\nMerging one makes it that repo's `main`. Close this request when you're done"
              + " with it.");
      log.info("AppRequests: {}#{} → {}", issue.repo(), issue.number(), links);
    } catch (Exception e) {
      log.warn("AppRequests: {}#{} failed", issue.repo(), issue.number(), e);
      giveBack(issue, "git-agent couldn't create the app: " + e.getMessage());
    }
  }

  // The app's repo in the organization: an empty first commit as main, the app on its branch.
  private Pull publish(File dir, String name, Issue issue, String report) {
    String from = props.getApps().getOrg() + "/" + issue.repo() + "#" + issue.number();
    forgejo.createRepo(name, "Created by git-agent from " + from);
    String url = props.getApps().getRepoUrlTemplate().replace("{name}", name);
    String message = git.run(dir, "log", "-1", "--format=%B").strip();
    String tree = git.run(dir, "rev-parse", "HEAD^{tree}").strip();
    String root =
        git.run(
                dir,
                "commit-tree",
                EMPTY_TREE,
                "-m",
                "Start " + name + " (git-agent create_app, " + from + ")")
            .strip();
    String app = git.run(dir, "commit-tree", tree, "-p", root, "-m", message).strip();
    String branch = props.getApps().getBranch();
    git.run(dir, "push", url, root + ":refs/heads/main", app + ":refs/heads/" + branch);
    Pull pull =
        openPull(
            name,
            branch,
            "create_app: " + name,
            "The first version of `"
                + name
                + "`, created by git-agent for "
                + from
                + ". Merging it makes it the repo's `main`.\n\n"
                + pullBody(ownSections(report, name)));
    forgejo.setLabels(name, pull.number(), List.of(label()));
    forgejo.requestReview(name, pull.number(), props.getPulls().getReviewers());
    return pull;
  }

  /**
   * Opens the pull request, waiting for Forgejo to know the branches: a push into a new, empty repo
   * is registered in the background, and a pull request asked for right after it got a 404 (the
   * first live request, 2026-11-21).
   */
  private Pull openPull(String name, String branch, String title, String body) {
    for (int attempt = 1; ; attempt++) {
      try {
        return forgejo.createPullInRepo(name, branch, "main", title, body);
      } catch (ForgejoException e) {
        if (e.status() != 404 || attempt >= PULL_ATTEMPTS) {
          throw e;
        }
        log.info("AppRequests: {} isn't ready for a pull request yet (try {})", name, attempt);
        pause.accept(PULL_WAIT_MS * attempt);
      }
    }
  }

  /** How often a pull request into a new repo is tried. */
  static final int PULL_ATTEMPTS = 6;

  /** The wait before the next try, times the try's number, in milliseconds. */
  static final long PULL_WAIT_MS = 2000;

  private java.util.function.LongConsumer pause =
      ms -> {
        try {
          Thread.sleep(ms);
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          throw new IllegalStateException("Interrupted while waiting for Forgejo", e);
        }
      };

  /**
   * Replaces how the worker waits between tries (tests don't wait).
   *
   * @param pause takes the wait in milliseconds
   */
  void setPause(java.util.function.LongConsumer pause) {
    this.pause = pause;
  }

  /**
   * What a request issue asks for, from its {@code ### Type}, {@code ### Base name}, {@code ###
   * Port} and {@code ### Description} sections (the "New app" form).
   *
   * @param issue the request
   * @return the request
   * @throws IllegalArgumentException with what to change, when it can't be run
   */
  static Request parse(Issue issue) {
    Map<String, String> sections = new LinkedHashMap<>();
    String body = issue.body();
    Matcher m = HEADING.matcher(body);
    String name = null;
    int start = 0;
    while (m.find()) {
      if (name != null) {
        sections.put(name, value(body.substring(start, m.start())));
      }
      name = m.group(1).toLowerCase(Locale.ROOT);
      start = m.end();
    }
    if (name != null) {
      sections.put(name, value(body.substring(start)));
    }
    String type = sections.getOrDefault("type", "").replace(" ", "");
    if (type.isEmpty()) {
      throw new IllegalArgumentException(
          "Say which apps to create in a `### Type` section, such as `react+backend`.");
    }
    String description = sections.getOrDefault("description", "");
    if (description.isEmpty()) {
      throw new IllegalArgumentException("Say what the app does in a `### Description` section.");
    }
    String port = sections.getOrDefault("port", "");
    Integer number = null;
    if (!port.isEmpty()) {
      try {
        number = Integer.valueOf(port);
      } catch (NumberFormatException e) {
        throw new IllegalArgumentException("The port isn't a number: " + port, e);
      }
    }
    return new Request(type, sections.getOrDefault("base name", ""), number, description);
  }

  // A section's text; an empty form field ("_No response_") is empty.
  private static String value(String section) {
    String text = section.strip();
    return IssueForm.NO_RESPONSE.equals(text) ? "" : text;
  }

  /**
   * The local repos create_app made, from its report, each once.
   *
   * @param report create_app's report
   * @return their paths, in order
   */
  static List<String> localPaths(String report) {
    Set<String> paths = new LinkedHashSet<>();
    Matcher m = LOCAL_PATH.matcher(report);
    while (m.find()) {
      paths.add(m.group(1));
    }
    return List.copyOf(paths);
  }

  /**
   * The report as one repo's pull request should carry it (git-agent#11): the summary before the
   * first {@code ## } section, then only that repo's sections ({@code ## <repo> (…)}; a workspace
   * repo has one per app, web and mobile). A report without such sections is left whole.
   *
   * @param report create_app's report
   * @param repo the repo's name
   * @return the summary and the repo's own sections
   */
  static String ownSections(String report, String repo) {
    String[] parts = report.split("(?m)^(?=## )");
    if (parts.length < 2) {
      return report;
    }
    StringBuilder out = new StringBuilder(parts[0]);
    boolean any = false;
    for (int i = 1; i < parts.length; i++) {
      if (parts[i].startsWith("## " + repo + " (") || parts[i].startsWith("## " + repo + "\n")) {
        out.append(parts[i]);
        any = true;
      }
    }
    return any ? out.toString() : report;
  }

  /**
   * create_app's report as a pull request's description: without the instructions to push it
   * somewhere by hand, cut to {@link #MAX_BODY}.
   *
   * @param report the report
   * @return the description
   */
  static String pullBody(String report) {
    String body = PUSH_BLOCK.matcher(report).replaceAll("");
    return body.length() > MAX_BODY
        ? body.substring(0, MAX_BODY) + "\n\n_(Cut here: the report is longer.)_"
        : body;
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
          "AppRequests: can't hand {}#{} back: {}", issue.repo(), issue.number(), e.getMessage());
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

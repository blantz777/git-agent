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

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import net.blantz.gitagent.config.GitAgentProperties;
import net.blantz.gitagent.forgejo.ForgejoClient;
import net.blantz.gitagent.forgejo.ForgejoClient.Comment;
import net.blantz.gitagent.forgejo.ForgejoClient.Issue;
import net.blantz.gitagent.forgejo.ForgejoClient.IssueState;
import net.blantz.gitagent.forgejo.ForgejoException;
import net.blantz.gitagent.forgejo.RepoNames;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Review issues (git-agent#9): {@code review_file} and {@code deep_code_review} file their findings
 * as an issue ({@link ReviewIssue}), and you pick what to fix, by ticking items or commenting
 * {@code /git-agent fix 1, 4}. On each turn of the worker ({@link #sync}) the picked findings
 * become {@code fix_issue} jobs in the queue, one per file ({@link IssueQueue} works them into pull
 * requests), and each item shows its job's state. The issues' text and markers are the only state.
 */
@Component
public class ReviewIssues {

  private static final Logger log = LoggerFactory.getLogger(ReviewIssues.class);
  private static final Pattern ANSWERED = Pattern.compile("<!-- git-agent answered=comment:(\\d+)");
  private static final Pattern PULL_OPENED = Pattern.compile("Pull request opened: (\\S+)");

  private final GitAgentProperties props;
  private final ForgejoClient forgejo;

  /**
   * Creates the review issues.
   *
   * @param props the repos and {@code git-agent.pulls.*}
   * @param forgejo the Forgejo API, as git-agent
   */
  public ReviewIssues(GitAgentProperties props, ForgejoClient forgejo) {
    this.props = props;
    this.forgejo = forgejo;
  }

  /**
   * Whether reviews are filed as issues: the pull-request flow on, review issues on, and a token.
   *
   * @return whether they are
   */
  public boolean enabled() {
    GitAgentProperties.Pulls cfg = props.getPulls();
    return cfg.isEnabled() && cfg.isReviewIssues() && forgejo.configured();
  }

  /**
   * Files a review as an issue in the reviewed repo.
   *
   * @param tool the review tool
   * @param ref what was reviewed, {@code repo:branch[:path]}
   * @param repo git-agent's name for the repo
   * @param branch the branch reviewed
   * @param files each reviewed file's findings in its current version
   * @param report the full report
   * @return the issue's page
   */
  public String file(
      String tool,
      String ref,
      String repo,
      String branch,
      List<ReviewIssue.FileFindings> files,
      String report) {
    String forgejoRepo = RepoNames.of(props.getRepos()).forgejoName(repo);
    int count = files.stream().mapToInt(f -> f.correctness().size() + f.design().size()).sum();
    String title =
        "Review of "
            + ref.substring(ref.indexOf(':') + 1)
            + ": "
            + count
            + (count == 1 ? " finding" : " findings");
    Issue issue =
        forgejo.createIssue(
            forgejoRepo,
            title,
            ReviewIssue.body(
                tool,
                ref,
                new ReviewIssue.Target(repo, branch),
                files,
                report,
                props.getPulls().getTrigger()),
            List.of(props.getPulls().getReviewLabel()));
    log.info("ReviewIssues: filed {}'s review as {}#{}", tool, forgejoRepo, issue.number());
    return issue.url();
  }

  /** One pass over every repo's open review issues: file picked findings' jobs, show states. */
  public void sync() {
    if (!enabled()) {
      return;
    }
    for (String repo : RepoNames.of(props.getRepos()).byForgejoName().keySet()) {
      try {
        for (Issue issue : forgejo.openIssues(repo, props.getPulls().getReviewLabel())) {
          if (!issue.has(IssueQueue.ON_HOLD)) {
            sync(issue);
          }
        }
      } catch (ForgejoException e) {
        log.warn("ReviewIssues: can't read {}'s review issues: {}", repo, e.getMessage());
      }
    }
  }

  private void sync(Issue issue) {
    ReviewIssue.Target target = ReviewIssue.target(issue.body());
    if (target == null) {
      return;
    }
    String body = issue.body();
    List<ReviewIssue.Item> items = ReviewIssue.items(body);
    Map<Integer, ReviewIssue.Item> byNumber = new LinkedHashMap<>();
    items.forEach(i -> byNumber.put(i.number(), i));

    // What's picked: ticked items, and the numbers in comments not yet answered.
    Set<Integer> picked = new TreeSet<>();
    items.stream().filter(i -> i.ticked() && i.job() == 0).forEach(i -> picked.add(i.number()));
    List<Comment> asks = new ArrayList<>();
    Map<Long, List<Integer>> asked = new LinkedHashMap<>();
    List<Comment> comments = forgejo.comments(issue.repo(), issue.number());
    Set<Long> answered = new java.util.HashSet<>();
    String self = props.getForgejo().getForkOwner();
    java.util.function.Predicate<String> allowed = Allowed.users(props);
    List<Comment> refused = new ArrayList<>();
    for (Comment c : comments) {
      if (self.equals(c.author())) {
        Matcher m = ANSWERED.matcher(c.body());
        while (m.find()) {
          answered.add(Long.parseLong(m.group(1)));
        }
      }
    }
    for (Comment c : comments) {
      List<Integer> numbers = ReviewIssue.picked(c.body(), props.getPulls().getTrigger());
      if (self.equals(c.author()) || numbers.isEmpty() || answered.contains(c.id())) {
        continue;
      }
      if (!allowed.test(c.author())) {
        refused.add(c);
      } else {
        asks.add(c);
        asked.put(c.id(), numbers);
        numbers.stream()
            .filter(n -> byNumber.containsKey(n) && byNumber.get(n).job() == 0)
            .forEach(picked::add);
      }
    }

    // One job per file for what's picked.
    Map<String, List<ReviewIssue.Item>> byFile = new LinkedHashMap<>();
    picked.forEach(
        n ->
            byFile
                .computeIfAbsent(item(byNumber, n).path(), p -> new ArrayList<>())
                .add(item(byNumber, n)));
    Map<Integer, Integer> jobOf = new LinkedHashMap<>();
    for (Map.Entry<String, List<ReviewIssue.Item>> e : byFile.entrySet()) {
      int job = fileJob(issue, target, e.getKey(), e.getValue());
      e.getValue().forEach(i -> jobOf.put(i.number(), job));
      for (ReviewIssue.Item i : e.getValue()) {
        body = ReviewIssue.withState(body, i.number(), job, "queued: #" + job);
      }
    }

    // The state of jobs filed before.
    for (ReviewIssue.Item i : items) {
      if (i.job() != 0 && !i.state().startsWith("closed")) {
        String state = state(issue.repo(), i.job());
        if (!state.equals(i.state())) {
          body = ReviewIssue.withState(body, i.number(), i.job(), state);
        }
      }
    }
    if (!body.equals(issue.body())) {
      forgejo.editIssueBody(issue.repo(), issue.number(), body);
    }
    for (Comment c : asks) {
      forgejo.comment(
          issue.repo(),
          issue.number(),
          answer(c, Objects.requireNonNull(asked.get(c.id())), byNumber, jobOf));
    }
    for (Comment c : refused) {
      forgejo.comment(
          issue.repo(),
          issue.number(),
          Allowed.refusal(c.author()) + "\n\n<!-- git-agent answered=comment:" + c.id() + " -->");
    }
  }

  // Files a fix_issue job for one file's picked findings; answers its issue number.
  private int fileJob(
      Issue review, ReviewIssue.Target target, String path, List<ReviewIssue.Item> findings) {
    StringBuilder description =
        new StringBuilder("Fix ")
            .append(findings.size() == 1 ? "this finding" : "these findings")
            .append(" from git-agent's review (")
            .append(review.url())
            .append(") in `")
            .append(path)
            .append("`:\n\n");
    findings.forEach(
        f ->
            description
                .append("- **")
                .append(f.number())
                .append("** · ")
                .append(f.what())
                .append('\n'));
    description.append("\nChange only what they need; leave the rest of the file as it is.");
    IssueForm.Job job =
        new IssueForm.Job(
            "fix_issue",
            target.repo() + ":" + target.branch() + ":" + path,
            description.toString());
    Issue filed =
        forgejo.createIssue(
            review.repo(),
            "fix_issue: review #"
                + review.number()
                + " finding"
                + (findings.size() == 1 ? " " : "s ")
                + findings.stream()
                    .map(f -> String.valueOf(f.number()))
                    .collect(Collectors.joining(", "))
                + " in "
                + path.substring(path.lastIndexOf('/') + 1),
            IssueForm.body(job),
            List.of(props.getPulls().getLabel()));
    log.info(
        "ReviewIssues: {}#{} findings {} → job #{}",
        review.repo(),
        review.number(),
        findings.stream().map(ReviewIssue.Item::number).toList(),
        filed.number());
    return filed.number();
  }

  // What a job is doing, from its issue's state and labels.
  private String state(String repo, int job) {
    IssueState s = forgejo.issueState(repo, job);
    if (!s.open()) {
      return "closed: #" + job;
    }
    if (s.labels().contains(IssueQueue.NEEDS_YOU)) {
      return "needs you: #" + job;
    }
    if (s.labels().contains(IssueQueue.PR_OPEN)) {
      String self = props.getForgejo().getForkOwner();
      String url = null;
      for (Comment c : forgejo.comments(repo, job)) {
        Matcher m = PULL_OPENED.matcher(c.body());
        if (self.equals(c.author()) && m.find()) {
          url = m.group(1);
        }
      }
      return "pull request open: " + (url == null ? "#" + job : url);
    }
    if (s.labels().contains(IssueQueue.IN_PROGRESS)) {
      return "being worked on: #" + job;
    }
    return "queued: #" + job;
  }

  private static ReviewIssue.Item item(final Map<Integer, ReviewIssue.Item> items, final int n) {
    return Objects.requireNonNull(items.get(n), "an item of this issue");
  }

  private static String answer(
      Comment c,
      List<Integer> numbers,
      Map<Integer, ReviewIssue.Item> items,
      Map<Integer, Integer> jobOf) {
    List<String> lines = new ArrayList<>();
    Map<Integer, List<Integer>> byJob = new LinkedHashMap<>();
    List<Integer> before = new ArrayList<>();
    List<Integer> unknown = new ArrayList<>();
    for (int n : numbers) {
      if (!items.containsKey(n)) {
        unknown.add(n);
      } else if (jobOf.containsKey(n)) {
        byJob.computeIfAbsent(jobOf.get(n), j -> new ArrayList<>()).add(n);
      } else {
        before.add(n);
      }
    }
    byJob.forEach(
        (job, ns) ->
            lines.add(
                "- Queued as #"
                    + job
                    + ": "
                    + list(ns)
                    + " (`"
                    + item(items, ns.get(0)).path()
                    + "`)"));
    if (!before.isEmpty()) {
      lines.add("- Already picked before: " + list(before));
    }
    if (!unknown.isEmpty()) {
      lines.add("- No such finding here: " + list(unknown));
    }
    return String.join("\n", lines) + "\n\n<!-- git-agent answered=comment:" + c.id() + " -->";
  }

  private static String list(List<Integer> numbers) {
    return numbers.stream().map(String::valueOf).collect(Collectors.joining(", "));
  }
}

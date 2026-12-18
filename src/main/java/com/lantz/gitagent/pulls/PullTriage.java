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
package com.lantz.gitagent.pulls;

import com.lantz.gitagent.forgejo.ForgejoClient.Comment;
import com.lantz.gitagent.forgejo.ForgejoClient.LineComment;
import com.lantz.gitagent.forgejo.ForgejoClient.PullInfo;
import com.lantz.gitagent.forgejo.ForgejoClient.Review;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.LongFunction;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/**
 * What a pull request of git-agent's needs next, read only from the pull request itself: every
 * git-agent reply carries a hidden marker naming what it answered ({@code ci:<sha>}, {@code
 * review:<id>}, {@code comment:<id>}), so nothing is kept on git-agent's disk and a restart repeats
 * nothing.
 *
 * <p>In order: a {@code /git-agent …} comment not answered yet, then a "Request changes" review not
 * answered yet (both revise the pull request), then a failed check on its newest commit not
 * answered yet (repair it). After {@code maxRounds} answers git-agent stops once, with a comment
 * carrying {@link #CAP_MARKER}, until a new {@code /git-agent} comment starts the count again.
 */
final class PullTriage {

  static final String CAP_MARKER = "<!-- git-agent cap -->";
  static final String CI_FAILING = "ci-failing";
  static final String NEEDS_YOU = "needs-you";

  private static final Pattern ANSWERED = Pattern.compile("<!-- git-agent answered=(\\S+) -->");
  private static final Pattern IGNORED = Pattern.compile("<!-- git-agent ignored=(\\S+) -->");

  /** What git-agent does. */
  enum Kind {
    /** Change the code as a comment or review asks. */
    REVISE,
    /** Fix what made the newest commit's check fail. */
    CI_REPAIR,
    /** Say it has stopped: the pull request had its rounds. */
    CAP,
    /** Say a comment or review was ignored: its author isn't allowed (git-agent#13). */
    IGNORE
  }

  /**
   * One task.
   *
   * @param kind what to do
   * @param answers the marker key the reply carries, {@code ""} for {@link Kind#CAP}
   * @param instructions what was asked, {@code ""} for a repair or the cap; for {@link
   *     Kind#IGNORE}, who asked
   */
  record Task(Kind kind, String answers, String instructions) {}

  /**
   * The next task, if any, and the labels the pull request should have.
   *
   * @param task the task, or null when there is nothing to do
   * @param labels its labels
   */
  record Decision(@Nullable Task task, List<String> labels) {}

  private PullTriage() {}

  /**
   * The hidden marker a reply carries for what it answered.
   *
   * @param key {@code ci:<sha>}, {@code review:<id>} or {@code comment:<id>}
   * @return the marker
   */
  static String marker(String key) {
    return "<!-- git-agent answered=" + key + " -->";
  }

  /**
   * The hidden marker a reply carries for a request it ignored; it doesn't count as a round.
   *
   * @param key {@code review:<id>} or {@code comment:<id>}
   * @return the marker
   */
  static String ignoredMarker(String key) {
    return "<!-- git-agent ignored=" + key + " -->";
  }

  /**
   * Decides what a pull request needs.
   *
   * @param pr the pull request
   * @param checks its newest commit's combined check state ({@code ""} for none)
   * @param reviews its reviews, oldest first
   * @param lineComments a review's comments on lines, by review id
   * @param comments its comments, oldest first
   * @param self git-agent's user name
   * @param allowed whose comments and reviews are acted on
   * @param trigger the comment prefix that asks for a revision
   * @param label the label that marks git-agent's pull requests
   * @param maxRounds answers before git-agent stops
   * @return the decision
   */
  static Decision decide(
      PullInfo pr,
      String checks,
      List<Review> reviews,
      LongFunction<List<LineComment>> lineComments,
      List<Comment> comments,
      String self,
      Predicate<String> allowed,
      String trigger,
      String label,
      int maxRounds) {
    if (pr.labels().contains(IssueQueue.ON_HOLD)) {
      // On hold: no revision, no repair, labels as they are. Comments made meanwhile are
      // answered once the label is taken off.
      return new Decision(null, List.copyOf(pr.labels()));
    }
    Set<String> answered = new HashSet<>();
    int rounds = 0;
    boolean capped = false;
    for (Comment c : comments) {
      if (c.body().strip().startsWith(trigger) && capped && allowed.test(c.author())) {
        rounds = 0;
        capped = false;
      }
      if (!self.equals(c.author())) {
        continue;
      }
      Matcher m = ANSWERED.matcher(c.body());
      while (m.find()) {
        answered.add(m.group(1));
        rounds++;
      }
      Matcher ignored = IGNORED.matcher(c.body());
      while (ignored.find()) {
        answered.add(ignored.group(1));
      }
      if (c.body().contains(CAP_MARKER)) {
        capped = true;
      }
    }

    Task task = null;
    for (Comment c : comments) {
      String body = c.body().strip();
      if (body.startsWith(trigger) && !answered.contains("comment:" + c.id())) {
        task =
            allowed.test(c.author())
                ? new Task(
                    Kind.REVISE, "comment:" + c.id(), body.substring(trigger.length()).strip())
                : new Task(Kind.IGNORE, "comment:" + c.id(), c.author());
        break;
      }
    }
    if (task == null) {
      for (Review r : reviews) {
        if ("REQUEST_CHANGES".equals(r.state())
            && !r.dismissed()
            && !self.equals(r.author())
            && !answered.contains("review:" + r.id())) {
          task =
              allowed.test(r.author())
                  ? new Task(
                      Kind.REVISE, "review:" + r.id(), reviewText(r, lineComments.apply(r.id())))
                  : new Task(Kind.IGNORE, "review:" + r.id(), r.author());
          break;
        }
      }
    }
    boolean failing = "failure".equals(checks) || "error".equals(checks);
    if (task == null && failing && !answered.contains("ci:" + pr.sha())) {
      task = new Task(Kind.CI_REPAIR, "ci:" + pr.sha(), "");
    }
    if (task == null || task.kind() != Kind.IGNORE) {
      task = withinRounds(task, capped, rounds, maxRounds);
    }

    List<String> labels = new ArrayList<>(pr.labels());
    labels.remove(CI_FAILING);
    labels.remove(NEEDS_YOU);
    if (!labels.contains(label)) {
      labels.add(0, label);
    }
    if (failing) {
      labels.add(CI_FAILING);
    }
    boolean waitsOnYou =
        task == null || task.kind() == Kind.IGNORE
            ? !"pending".equals(checks)
            : task.kind() == Kind.CAP;
    if (waitsOnYou) {
      labels.add(NEEDS_YOU);
    }
    return new Decision(task, List.copyOf(labels));
  }

  // Stopped: nothing until asked again. At the limit: say so once instead.
  private static @Nullable Task withinRounds(
      @Nullable Task task, boolean capped, int rounds, int maxRounds) {
    if (task == null || capped) {
      return capped ? null : task;
    }
    return rounds >= maxRounds ? new Task(Kind.CAP, "", "") : task;
  }

  // The review's text, then each line comment: "- path line N: text".
  private static String reviewText(Review review, List<LineComment> lines) {
    String each =
        lines.stream()
            .map(l -> "- " + l.path() + " line " + l.line() + ": " + l.body().strip())
            .collect(Collectors.joining("\n"));
    String body = review.body().strip();
    return (body + (body.isEmpty() || each.isEmpty() ? "" : "\n\n") + each).strip();
  }
}

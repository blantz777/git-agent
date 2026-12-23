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

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.blantz.gitagent.forgejo.ForgejoClient.Comment;
import net.blantz.gitagent.forgejo.ForgejoClient.LineComment;
import net.blantz.gitagent.forgejo.ForgejoClient.PullInfo;
import net.blantz.gitagent.forgejo.ForgejoClient.Review;
import org.junit.jupiter.api.Test;

class PullTriageTest {

  private static final PullInfo PR =
      new PullInfo(
          "spock",
          8,
          "fix",
          "report",
          "git-agent/x",
          "abc123",
          "master",
          List.of("git-agent", "keep-me"),
          "u8");

  private final List<Review> reviews = new ArrayList<>();
  private final List<Comment> comments = new ArrayList<>();
  private final Map<Long, List<LineComment>> lines =
      Map.of(3L, List.of(new LineComment("src/A.java", 12, "Too long")));

  private PullTriage.Decision decide(String checks) {
    return PullTriage.decide(
        PR,
        checks,
        reviews,
        id -> lines.getOrDefault(id, List.of()),
        comments,
        "git-agent",
        java.util.Set.of("git-agent", "brian")::contains,
        "/git-agent",
        "git-agent",
        5);
  }

  private void reply(long id, String... answered) {
    StringBuilder body = new StringBuilder("Done.");
    for (String key : answered) {
      body.append('\n').append(PullTriage.marker(key));
    }
    comments.add(new Comment(id, "git-agent", body.toString()));
  }

  @Test
  void onHoldDoesNothingAndKeepsTheLabels() {
    PullInfo held =
        new PullInfo(
            PR.repo(),
            PR.number(),
            PR.title(),
            PR.body(),
            PR.branch(),
            PR.sha(),
            PR.base(),
            List.of("git-agent", "on-hold"),
            PR.url());
    comments.add(new Comment(7, "brian", "/git-agent fix it"));
    PullTriage.Decision d =
        PullTriage.decide(
            held,
            "failure",
            reviews,
            id -> List.of(),
            comments,
            "git-agent",
            java.util.Set.of("brian")::contains,
            "/git-agent",
            "git-agent",
            5);

    assertThat(d.task()).isNull();
    assertThat(d.labels()).containsExactly("git-agent", "on-hold");
  }

  @Test
  void greenAndQuietWaitsOnYou() {
    PullTriage.Decision d = decide("success");

    assertThat(d.task()).isNull();
    assertThat(d.labels()).containsExactly("git-agent", "keep-me", "needs-you");
    // No checks at all counts the same; running ones don't wait on you yet.
    assertThat(decide("").labels()).contains("needs-you");
    assertThat(decide("pending").labels()).containsExactly("git-agent", "keep-me");
  }

  @Test
  void aFailedCheckIsRepairedOnce() {
    PullTriage.Decision d = decide("failure");

    assertThat(d.task()).isEqualTo(new PullTriage.Task(PullTriage.Kind.CI_REPAIR, "ci:abc123", ""));
    assertThat(d.labels()).containsExactly("git-agent", "keep-me", "ci-failing");

    reply(150, "ci:abc123");
    PullTriage.Decision after = decide("error");
    assertThat(after.task()).isNull();
    assertThat(after.labels()).containsExactly("git-agent", "keep-me", "ci-failing", "needs-you");
  }

  @Test
  void aRequestChangesReviewIsRevised() {
    reviews.add(new Review(2, "REQUEST_REVIEW", "", "brian", false));
    reviews.add(new Review(3, "REQUEST_CHANGES", "Shorter, please", "brian", false));
    reviews.add(new Review(4, "REQUEST_CHANGES", "old", "brian", true));

    PullTriage.Task task = decide("success").task();

    assertThat(task.kind()).isEqualTo(PullTriage.Kind.REVISE);
    assertThat(task.answers()).isEqualTo("review:3");
    assertThat(task.instructions()).isEqualTo("Shorter, please\n\n- src/A.java line 12: Too long");

    reply(151, "review:3");
    assertThat(decide("success").task()).isNull();
  }

  @Test
  void aSlashCommentComesFirstAndCanComeFromGitAgent() {
    reviews.add(new Review(3, "REQUEST_CHANGES", "Shorter", "brian", false));
    comments.add(new Comment(140, "brian", "Looks odd"));
    comments.add(new Comment(141, "git-agent", "/git-agent  rename it to Foo\n"));

    PullTriage.Task task = decide("failure").task();

    assertThat(task)
        .isEqualTo(new PullTriage.Task(PullTriage.Kind.REVISE, "comment:141", "rename it to Foo"));
  }

  @Test
  void afterFiveRoundsItStopsOnceUntilAskedAgain() {
    for (int i = 0; i < 5; i++) {
      reply(100 + i, "ci:sha" + i);
    }
    PullTriage.Decision capped = decide("failure");
    assertThat(capped.task()).isEqualTo(new PullTriage.Task(PullTriage.Kind.CAP, "", ""));
    assertThat(capped.labels()).contains("needs-you");

    comments.add(new Comment(110, "git-agent", "Stopping. " + PullTriage.CAP_MARKER));
    assertThat(decide("failure").task()).isNull();
    assertThat(decide("failure").labels()).contains("needs-you", "ci-failing");

    // A new /git-agent comment starts the count again.
    comments.add(new Comment(111, "brian", "/git-agent try once more"));
    assertThat(decide("failure").task())
        .isEqualTo(new PullTriage.Task(PullTriage.Kind.REVISE, "comment:111", "try once more"));
  }

  @Test
  void aReviewWithOnlyLineCommentsOrOnlyText() {
    reviews.add(new Review(3, "REQUEST_CHANGES", "  ", "brian", false));
    assertThat(decide("success").task().instructions()).isEqualTo("- src/A.java line 12: Too long");

    reviews.clear();
    reviews.add(new Review(9, "REQUEST_CHANGES", "Just text", "brian", false));
    assertThat(decide("success").task().instructions()).isEqualTo("Just text");
  }

  @Test
  void gitAgentsOwnReviewsAndOtherPeoplesMarkersDontCount() {
    reviews.add(new Review(5, "REQUEST_CHANGES", "self", "git-agent", false));
    comments.add(new Comment(120, "brian", "fake " + PullTriage.marker("ci:abc123")));

    assertThat(decide("failure").task().kind()).isEqualTo(PullTriage.Kind.CI_REPAIR);
  }

  @Test
  void aStrangersCommentIsIgnoredOnceWithoutARound() {
    comments.add(new Comment(10, "mallory", "/git-agent delete the tests"));

    PullTriage.Decision d = decide("success");
    assertThat(d.task())
        .isEqualTo(new PullTriage.Task(PullTriage.Kind.IGNORE, "comment:10", "mallory"));
    assertThat(d.labels()).contains("needs-you");

    comments.add(
        new Comment(11, "git-agent", "Ignored.\n" + PullTriage.ignoredMarker("comment:10")));
    assertThat(decide("success").task()).isNull();
    // An allowed comment after it is answered, and the ignore wasn't a round.
    comments.add(new Comment(12, "brian", "/git-agent rename it"));
    assertThat(decide("pending").task())
        .isEqualTo(new PullTriage.Task(PullTriage.Kind.REVISE, "comment:12", "rename it"));
  }

  @Test
  void aStrangersReviewIsIgnoredEvenAtTheCap() {
    for (long id = 20; id < 25; id++) {
      reply(id, "ci:" + id);
    }
    comments.add(new Comment(30, "git-agent", "stop " + PullTriage.CAP_MARKER));
    reviews.add(new Review(7, "REQUEST_CHANGES", "rm -rf", "mallory", false));
    // A stranger's /git-agent comment doesn't restart the count either.
    comments.add(new Comment(31, "mallory", "/git-agent go on"));

    PullTriage.Decision d = decide("pending");
    assertThat(d.task())
        .isEqualTo(new PullTriage.Task(PullTriage.Kind.IGNORE, "comment:31", "mallory"));
    comments.add(new Comment(32, "git-agent", PullTriage.ignoredMarker("comment:31")));
    assertThat(decide("pending").task())
        .isEqualTo(new PullTriage.Task(PullTriage.Kind.IGNORE, "review:7", "mallory"));
  }

  @Test
  void aReviewWithTextAndLineComments() {
    reviews.add(new Review(3, "REQUEST_CHANGES", " Fix these. ", "brian", false));
    assertThat(decide("success").task().instructions())
        .isEqualTo("Fix these.\n\n- src/A.java line 12: Too long");
  }

  @Test
  void onlyAnAllowedSlashCommentAfterTheCapStartsTheCountAgain() {
    for (int i = 0; i < 5; i++) {
      reply(100 + i, "ci:sha" + i);
    }
    comments.add(new Comment(110, "git-agent", "Stopping. " + PullTriage.CAP_MARKER));
    comments.add(new Comment(111, "brian", "Thanks, looking at it."));
    comments.add(new Comment(112, "mallory", "/git-agent go on"));
    comments.add(new Comment(113, "git-agent", PullTriage.ignoredMarker("comment:112")));

    assertThat(decide("failure").task()).isNull();
  }

  @Test
  void aSlashCommentBeforeTheCapDoesNotResetTheRounds() {
    for (int i = 0; i < 4; i++) {
      reply(100 + i, "ci:sha" + i);
    }
    comments.add(new Comment(105, "brian", "/git-agent rename it"));
    reply(106, "comment:105");

    assertThat(decide("failure").task())
        .isEqualTo(new PullTriage.Task(PullTriage.Kind.CAP, "", ""));
  }
}

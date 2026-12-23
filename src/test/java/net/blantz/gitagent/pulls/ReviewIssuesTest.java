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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.blantz.gitagent.config.GitAgentProperties;
import net.blantz.gitagent.forgejo.ForgejoClient;
import net.blantz.gitagent.forgejo.ForgejoClient.Comment;
import net.blantz.gitagent.forgejo.ForgejoClient.Issue;
import net.blantz.gitagent.forgejo.ForgejoClient.IssueState;
import net.blantz.gitagent.forgejo.ForgejoException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class ReviewIssuesTest {

  private final GitAgentProperties props = new GitAgentProperties();
  private final ForgejoClient forgejo = mock(ForgejoClient.class);
  private ReviewIssues reviews;
  private int nextIssue = 20;

  private static final List<ReviewIssue.FileFindings> FINDINGS =
      List.of(
          new ReviewIssue.FileFindings(
              "src/A.java", List.of("Null name on line 12.", "Off by one."), List.of("Leaks.")),
          new ReviewIssue.FileFindings("src/B.java", List.of("Unclosed stream."), List.of()));

  @BeforeEach
  void setUp() {
    props.setRepos(new java.util.LinkedHashMap<>(Map.of("spock", "ssh://git@h:2222/ai/spock.git")));
    props.getPulls().setEnabled(true);
    when(forgejo.configured()).thenReturn(true);
    when(forgejo.createIssue(anyString(), anyString(), anyString(), any()))
        .thenAnswer(
            inv -> {
              int n = nextIssue++;
              return new Issue(
                  inv.getArgument(0),
                  n,
                  inv.getArgument(1),
                  inv.getArgument(2),
                  inv.getArgument(3),
                  "https://f/ai/spock/issues/" + n);
            });
    reviews = new ReviewIssues(props, forgejo);
  }

  private static String reviewBody() {
    return ReviewIssue.body(
        "deep_code_review",
        "spock:master",
        new ReviewIssue.Target("spock", "master"),
        FINDINGS,
        "report",
        "/git-agent");
  }

  private static Issue review(String body) {
    return new Issue(
        "spock", 9, "Review", body, List.of("git-agent-review"), "https://f/ai/spock/issues/9");
  }

  private void openReviews(Issue... issues) {
    when(forgejo.openIssues("spock", "git-agent-review")).thenReturn(List.of(issues));
  }

  @Test
  void onlyWithTheFlowReviewIssuesAndAToken() {
    assertThat(reviews.enabled()).isTrue();
    props.getPulls().setReviewIssues(false);
    assertThat(reviews.enabled()).isFalse();
    props.getPulls().setReviewIssues(true);
    props.getPulls().setEnabled(false);
    assertThat(reviews.enabled()).isFalse();
    props.getPulls().setEnabled(true);
    when(forgejo.configured()).thenReturn(false);
    assertThat(reviews.enabled()).isFalse();

    reviews.sync();

    verify(forgejo, never()).openIssues(anyString(), anyString());
  }

  @Test
  void aReviewIsFiledInTheReviewedRepo() {
    String url = reviews.file("deep_code_review", "spock:master", "spock", "master", FINDINGS, "r");

    assertThat(url).isEqualTo("https://f/ai/spock/issues/20");
    ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
    verify(forgejo)
        .createIssue(
            eq("spock"),
            eq("Review of master: 4 findings"),
            body.capture(),
            eq(List.of("git-agent-review")));
    assertThat(body.getValue()).contains("- [ ] **4** · correctness · Unclosed stream.");

    reviews.file(
        "review_file", "spock:master:src/B.java", "spock", "master", List.of(FINDINGS.get(1)), "r");
    verify(forgejo)
        .createIssue(eq("spock"), eq("Review of master:src/B.java: 1 finding"), any(), any());
  }

  @Test
  void aReviewOnHoldIsLeftAlone() {
    String body = reviewBody().replace("- [ ] **1**", "- [x] **1**");
    openReviews(
        new Issue(
            "spock",
            9,
            "Review",
            body,
            List.of("git-agent-review", "on-hold"),
            "https://f/ai/spock/issues/9"));

    reviews.sync();

    verify(forgejo, never()).createIssue(anyString(), anyString(), anyString(), any());
    verify(forgejo, never()).editIssueBody(anyString(), anyInt(), anyString());
  }

  @Test
  void tickedFindingsBecomeOneJobPerFile() {
    String body =
        reviewBody()
            .replace("- [ ] **1**", "- [x] **1**")
            .replace("- [ ] **3**", "- [x] **3**")
            .replace("- [ ] **4**", "- [x] **4**");
    openReviews(review(body));

    reviews.sync();

    ArgumentCaptor<String> jobBody = ArgumentCaptor.forClass(String.class);
    verify(forgejo)
        .createIssue(
            eq("spock"),
            eq("fix_issue: review #9 findings 1, 3 in A.java"),
            jobBody.capture(),
            eq(List.of("git-agent")));
    assertThat(jobBody.getValue())
        .contains("### Tool\n\nfix_issue")
        .contains("### Ref\n\nspock:master:src/A.java")
        .contains("from git-agent's review (https://f/ai/spock/issues/9) in `src/A.java`")
        .contains("- **1** · correctness · Null name on line 12.")
        .contains("- **3** · design · Leaks.");
    verify(forgejo)
        .createIssue(
            eq("spock"),
            eq("fix_issue: review #9 finding 4 in B.java"),
            any(),
            eq(List.of("git-agent")));
    ArgumentCaptor<String> edited = ArgumentCaptor.forClass(String.class);
    verify(forgejo).editIssueBody(eq("spock"), eq(9), edited.capture());
    List<ReviewIssue.Item> items = ReviewIssue.items(edited.getValue());
    assertThat(items).extracting(ReviewIssue.Item::job).containsExactly(20, 0, 20, 21);
    assertThat(items.get(0).state()).isEqualTo("queued: #20");
    verify(forgejo, never()).comment(anyString(), anyInt(), anyString());
  }

  @Test
  void aCommentPicksFindingsAndIsAnsweredOnce() {
    String body = ReviewIssue.withState(reviewBody(), 2, 15, "queued: #15");
    openReviews(review(body));
    when(forgejo.issueState("spock", 15)).thenReturn(new IssueState(true, List.of("git-agent")));
    List<Comment> comments =
        List.of(
            new Comment(100, "brian", "/git-agent fix 1, 2, 9"),
            new Comment(101, "git-agent", "/git-agent fix 4"),
            new Comment(102, "brian", "Looks right"));
    when(forgejo.comments("spock", 9)).thenReturn(comments);

    reviews.sync();

    verify(forgejo, times(1)).createIssue(anyString(), anyString(), anyString(), any());
    ArgumentCaptor<String> reply = ArgumentCaptor.forClass(String.class);
    verify(forgejo).comment(eq("spock"), eq(9), reply.capture());
    assertThat(reply.getValue())
        .contains("- Queued as #20: 1 (`src/A.java`)")
        .contains("- Already picked before: 2")
        .contains("- No such finding here: 9")
        .endsWith("<!-- git-agent answered=comment:100 -->");

    // Answered: the next pass leaves the comment alone.
    List<Comment> withAnswer = new ArrayList<>(comments);
    withAnswer.add(new Comment(103, "git-agent", reply.getValue()));
    when(forgejo.comments("spock", 9)).thenReturn(withAnswer);
    openReviews(review(ReviewIssue.withState(body, 1, 20, "queued: #20")));
    when(forgejo.issueState("spock", 20)).thenReturn(new IssueState(true, List.of("git-agent")));

    reviews.sync();

    verify(forgejo, times(1)).createIssue(anyString(), anyString(), anyString(), any());
    verify(forgejo, times(1)).comment(anyString(), anyInt(), anyString());
  }

  @Test
  void aStrangersPicksAreIgnoredAndAnsweredOnce() {
    openReviews(review(reviewBody()));
    when(forgejo.comments("spock", 9))
        .thenReturn(List.of(new Comment(110, "mallory", "/git-agent fix 1")));

    reviews.sync();

    verify(forgejo, never()).createIssue(anyString(), anyString(), anyString(), any());
    ArgumentCaptor<String> reply = ArgumentCaptor.forClass(String.class);
    verify(forgejo).comment(eq("spock"), eq(9), reply.capture());
    assertThat(reply.getValue())
        .contains("`mallory` isn't one of them")
        .endsWith("<!-- git-agent answered=comment:110 -->");

    when(forgejo.comments("spock", 9))
        .thenReturn(
            List.of(
                new Comment(110, "mallory", "/git-agent fix 1"),
                new Comment(111, "git-agent", reply.getValue())));
    reviews.sync();
    verify(forgejo, times(1)).comment(anyString(), anyInt(), anyString());
  }

  @Test
  void eachJobsStateShowsByItsFindings() {
    String body = reviewBody();
    body = ReviewIssue.withState(body, 1, 31, "queued: #31");
    body = ReviewIssue.withState(body, 2, 32, "queued: #32");
    body = ReviewIssue.withState(body, 3, 33, "queued: #33");
    body = ReviewIssue.withState(body, 4, 34, "queued: #34");
    openReviews(review(body));
    when(forgejo.issueState("spock", 31))
        .thenReturn(new IssueState(true, List.of("git-agent", "in-progress")));
    when(forgejo.issueState("spock", 32))
        .thenReturn(new IssueState(true, List.of("git-agent", "pr-open")));
    when(forgejo.comments("spock", 32))
        .thenReturn(
            List.of(
                new Comment(1, "git-agent", "git-agent is working on this"),
                new Comment(2, "brian", "Pull request opened: https://elsewhere"),
                new Comment(3, "git-agent", "Pull request opened: https://f/ai/spock/pulls/40")));
    when(forgejo.issueState("spock", 33)).thenReturn(new IssueState(true, List.of("needs-you")));
    when(forgejo.issueState("spock", 34)).thenReturn(new IssueState(false, List.of()));

    reviews.sync();

    ArgumentCaptor<String> edited = ArgumentCaptor.forClass(String.class);
    verify(forgejo).editIssueBody(eq("spock"), eq(9), edited.capture());
    assertThat(ReviewIssue.items(edited.getValue()))
        .extracting(ReviewIssue.Item::state)
        .containsExactly(
            "being worked on: #31",
            "pull request open: https://f/ai/spock/pulls/40",
            "needs you: #33",
            "closed: #34");

    // A closed job isn't looked up again; nothing changed, so the text isn't written.
    openReviews(review(edited.getValue()));

    reviews.sync();

    verify(forgejo, times(1)).issueState("spock", 34);
    verify(forgejo, times(1)).editIssueBody(eq("spock"), eq(9), anyString());
  }

  @Test
  void aStateWithNoChangeWritesNothing() {
    openReviews(review(ReviewIssue.withState(reviewBody(), 1, 31, "queued: #31")));
    when(forgejo.issueState("spock", 31)).thenReturn(new IssueState(true, List.of("git-agent")));

    reviews.sync();

    verify(forgejo, never()).editIssueBody(anyString(), anyInt(), anyString());
  }

  @Test
  void aStateWithNoChangeLeavesTheTextOfTheIssueAsItIs() {
    // Rewriting the line would drop its trailing spaces; no change means no rewrite.
    String body = ReviewIssue.withState(reviewBody(), 1, 31, "queued: #31");
    assertThat(body).contains("job=31 -->");
    openReviews(review(body.replace("job=31 -->", "job=31 -->   ")));
    when(forgejo.issueState("spock", 31)).thenReturn(new IssueState(true, List.of("git-agent")));

    reviews.sync();

    verify(forgejo, never()).editIssueBody(anyString(), anyInt(), anyString());
  }

  @Test
  void anAnswerOnlyMentionsWhatItHasToSay() {
    openReviews(review(reviewBody()));
    when(forgejo.comments("spock", 9))
        .thenReturn(List.of(new Comment(100, "brian", "/git-agent fix 1")));

    reviews.sync();

    ArgumentCaptor<String> reply = ArgumentCaptor.forClass(String.class);
    verify(forgejo).comment(eq("spock"), eq(9), reply.capture());
    assertThat(reply.getValue())
        .isEqualTo("- Queued as #20: 1 (`src/A.java`)\n\n<!-- git-agent answered=comment:100 -->");
  }

  @Test
  void issuesItDidNotWriteAndUnreadableReposAreSkipped() {
    openReviews(review("Someone's own review notes, with the label."));

    reviews.sync();

    verify(forgejo, never()).comments(anyString(), anyInt());
    when(forgejo.openIssues("spock", "git-agent-review"))
        .thenThrow(new ForgejoException("down", 502, null));

    reviews.sync();

    verify(forgejo, never()).editIssueBody(anyString(), anyInt(), anyString());
  }

  @Test
  void aTickedFindingWithAJobIsNotFiledAgain_oneFindingIsThisFinding() {
    String body =
        ReviewIssue.withState(
            reviewBody()
                .replace("- [ ] **1**", "- [x] **1**")
                .replace("- [ ] **4**", "- [x] **4**"),
            1,
            31,
            "queued: #31");
    openReviews(review(body));
    when(forgejo.issueState("spock", 31)).thenReturn(new IssueState(true, List.of("git-agent")));

    reviews.sync();

    verify(forgejo, times(1)).createIssue(anyString(), anyString(), anyString(), any());
    ArgumentCaptor<String> jobBody = ArgumentCaptor.forClass(String.class);
    verify(forgejo, times(1))
        .createIssue(
            eq("spock"), eq("fix_issue: review #9 finding 4 in B.java"), jobBody.capture(), any());
    assertThat(jobBody.getValue())
        .contains("### Description\n\nFix this finding from git-agent's review (");
  }

  @Test
  void twoFindingsAreTheseFindings() {
    openReviews(
        review(
            reviewBody()
                .replace("- [ ] **1**", "- [x] **1**")
                .replace("- [ ] **2**", "- [x] **2**")));

    reviews.sync();

    ArgumentCaptor<String> jobBody = ArgumentCaptor.forClass(String.class);
    verify(forgejo).createIssue(eq("spock"), anyString(), jobBody.capture(), any());
    assertThat(jobBody.getValue())
        .contains("### Description\n\nFix these findings from git-agent's review (");
  }

  @Test
  void onlyItsOwnAnswerMarksACommentAnswered() {
    openReviews(review(reviewBody()));
    when(forgejo.comments("spock", 9))
        .thenReturn(
            List.of(
                new Comment(100, "brian", "/git-agent fix 9"),
                new Comment(101, "brian", "<!-- git-agent answered=comment:100 -->")));

    reviews.sync();

    ArgumentCaptor<String> reply = ArgumentCaptor.forClass(String.class);
    verify(forgejo).comment(eq("spock"), eq(9), reply.capture());
    assertThat(reply.getValue())
        .isEqualTo("- No such finding here: 9\n\n<!-- git-agent answered=comment:100 -->");
  }

  @Test
  void anOpenPullRequestFromSomeoneElseOrWithoutALinkShowsTheJob() {
    String body = ReviewIssue.withState(reviewBody(), 1, 31, "queued: #31");
    body = ReviewIssue.withState(body, 2, 32, "queued: #32");
    openReviews(review(body));
    when(forgejo.issueState(eq("spock"), anyInt()))
        .thenReturn(new IssueState(true, List.of("git-agent", "pr-open")));
    when(forgejo.comments("spock", 31))
        .thenReturn(List.of(new Comment(1, "brian", "Pull request opened: https://elsewhere")));
    when(forgejo.comments("spock", 32)).thenReturn(List.of());

    reviews.sync();

    ArgumentCaptor<String> edited = ArgumentCaptor.forClass(String.class);
    verify(forgejo).editIssueBody(eq("spock"), eq(9), edited.capture());
    assertThat(ReviewIssue.items(edited.getValue()))
        .extracting(ReviewIssue.Item::state)
        .startsWith("pull request open: #31", "pull request open: #32");
  }
}

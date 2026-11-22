package com.lantz.gitagent.pulls;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.lantz.gitagent.config.GitAgentProperties;
import com.lantz.gitagent.forgejo.ForgejoClient;
import com.lantz.gitagent.forgejo.ForgejoClient.Comment;
import com.lantz.gitagent.forgejo.ForgejoClient.PullInfo;
import com.lantz.gitagent.forgejo.ForgejoClient.Review;
import com.lantz.gitagent.forgejo.ForgejoException;
import com.lantz.gitagent.status.ToolRunTracker;
import com.lantz.gitagent.tools.PullReviser;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PullScannerTest {

  @TempDir Path logs;
  private final GitAgentProperties props = new GitAgentProperties();
  private final ForgejoClient forgejo = mock(ForgejoClient.class);
  private final PullReviser reviser = mock(PullReviser.class);
  private final ToolRunTracker tracker = new ToolRunTracker();
  private final List<Comment> comments = new ArrayList<>();
  private PullScanner scanner;
  private final QueueView view = new QueueView();

  private static final PullInfo PR =
      new PullInfo(
          "spock",
          8,
          "fix",
          "report",
          "git-agent/x",
          "abc1234",
          "master",
          List.of("git-agent"),
          "u8");

  @BeforeEach
  void setUp() {
    props.setRepos(new LinkedHashMap<>(java.util.Map.of("spock", "ssh://h/ai/spock.git")));
    props.getPulls().setCiLogs(logs.toString());
    when(forgejo.openPulls("spock")).thenReturn(List.of(PR));
    when(forgejo.closedPulls("spock")).thenReturn(List.of());
    when(forgejo.comments("spock", 8)).thenReturn(comments);
    when(forgejo.reviews("spock", 8)).thenReturn(List.of());
    when(forgejo.checks("spock", "abc1234")).thenReturn("success");
    scanner = new PullScanner(props, forgejo, tracker, reviser, view);
  }

  @Test
  void aQuietGreenPullRequestOnlyGetsItsLabels() {
    assertThat(scanner.workNext()).isFalse();

    verify(forgejo).setLabels("spock", 8, List.of("git-agent", "needs-you"));
    verify(reviser, never()).revise(any(), any(), any(), any(), any());
  }

  @Test
  void labelsThatAlreadyMatchAreLeftAlone() {
    when(forgejo.openPulls("spock"))
        .thenReturn(
            List.of(
                new PullInfo(
                    "spock",
                    8,
                    "fix",
                    "report",
                    "git-agent/x",
                    "abc1234",
                    "master",
                    List.of("needs-you", "git-agent"),
                    "u8")));

    scanner.workNext();

    verify(forgejo, never()).setLabels(anyString(), anyInt(), any());
  }

  @Test
  void aSlashCommentIsRevisedAndAnswered() {
    comments.add(new Comment(140, "brian", "/git-agent rename it to Foo"));
    when(reviser.revise("spock", PR, "rename it to Foo", "comment 140", "comment:140"))
        .thenReturn(new PullReviser.Outcome(true, "**Changed:** `A.java`"));

    assertThat(scanner.workNext()).isTrue();

    verify(forgejo).comment(eq("spock"), eq(8), contains("**Changed:** `A.java`"));
    verify(forgejo).comment(eq("spock"), eq(8), contains(PullTriage.marker("comment:140")));
    assertThat(tracker.recent()).extracting(r -> r.tool()).containsExactly("revise_pr");
    // git-agent#6: the status page sees the pull request as the scanner read it.
    @SuppressWarnings("unchecked")
    List<QueueView.OpenPull> seen = (List<QueueView.OpenPull>) view.view().get("pulls");
    assertThat(seen).hasSize(1);
    assertThat(seen.get(0).number()).isEqualTo(8);
    assertThat(seen.get(0).task()).isEqualTo("revision asked (comment 140)");
    assertThat(view.view().get("pullsRead")).isNotNull();
  }

  @Test
  void aFailedCheckIsRepairedFromItsLog() throws Exception {
    when(forgejo.checks("spock", "abc1234")).thenReturn("failure");
    Files.writeString(logs.resolve("spock-abc1234.log"), "BUILD\nFooTest > bar() FAILED\n");
    when(reviser.revise(
            eq("spock"), eq(PR), anyString(), eq("the failed check on abc1234"), anyString()))
        .thenReturn(new PullReviser.Outcome(true, "fixed"));

    scanner.workNext();

    org.mockito.ArgumentCaptor<String> request = org.mockito.ArgumentCaptor.forClass(String.class);
    verify(reviser).revise(eq("spock"), eq(PR), request.capture(), anyString(), anyString());
    assertThat(request.getValue()).contains("check failed").contains("FooTest > bar() FAILED");
    verify(forgejo).comment(eq("spock"), eq(8), contains(PullTriage.marker("ci:abc1234")));
  }

  @Test
  void aFailedCheckWithoutALogIsAnsweredWithoutAChange() {
    when(forgejo.checks("spock", "abc1234")).thenReturn("failure");

    scanner.workNext();

    verify(reviser, never()).revise(any(), any(), any(), any(), any());
    verify(forgejo).comment(eq("spock"), eq(8), contains("can't read"));
    verify(forgejo).comment(eq("spock"), eq(8), contains(PullTriage.marker("ci:abc1234")));
  }

  @Test
  void aProtectedPathRefusalWaitsOnYou() {
    comments.add(new Comment(140, "brian", "/git-agent bump the plugin"));
    when(reviser.revise(any(), any(), any(), any(), any()))
        .thenReturn(new PullReviser.Outcome(false, "would change `build.gradle`", true));

    scanner.workNext();

    verify(forgejo).comment(eq("spock"), eq(8), contains("would change `build.gradle`"));
    verify(forgejo).setLabels("spock", 8, List.of("git-agent", "needs-you"));

    PullInfo bare =
        new PullInfo(
            "spock",
            8,
            "fix",
            "report",
            "git-agent/x",
            "abc1234",
            "master",
            List.of("needs-you"),
            "u8");
    when(forgejo.openPulls("spock")).thenReturn(List.of(bare));
    comments.add(new Comment(141, "brian", "/git-agent again"));
    comments.add(0, new Comment(139, "git-agent", PullTriage.marker("comment:140")));
    org.mockito.Mockito.clearInvocations(forgejo);

    scanner.workNext();

    verify(forgejo, org.mockito.Mockito.atLeastOnce())
        .setLabels("spock", 8, List.of("git-agent", "needs-you"));
  }

  @Test
  void aRevisionThatChangesNothingOrFailsIsStillAnswered() {
    comments.add(new Comment(140, "brian", "/git-agent x"));
    when(reviser.revise(any(), any(), any(), any(), any()))
        .thenReturn(new PullReviser.Outcome(false, "conflicts with master"));

    scanner.workNext();

    verify(forgejo).comment(eq("spock"), eq(8), contains("changed nothing"));

    when(reviser.revise(any(), any(), any(), any(), any()))
        .thenThrow(new IllegalStateException("boom"));
    comments.add(new Comment(141, "brian", "/git-agent y"));
    comments.add(0, new Comment(139, "git-agent", PullTriage.marker("comment:140")));

    scanner.workNext();

    verify(forgejo).comment(eq("spock"), eq(8), contains("boom"));
  }

  @Test
  void theCapIsSaidOnce() {
    for (int i = 0; i < 5; i++) {
      comments.add(new Comment(100 + i, "git-agent", PullTriage.marker("ci:s" + i)));
    }
    when(forgejo.checks("spock", "abc1234")).thenReturn("failure");

    scanner.workNext();

    verify(forgejo).comment(eq("spock"), eq(8), contains(PullTriage.CAP_MARKER));
    verify(reviser, never()).revise(any(), any(), any(), any(), any());
  }

  @Test
  void aReviewIsRevisedWithItsLineComments() {
    when(forgejo.reviews("spock", 8))
        .thenReturn(List.of(new Review(3, "REQUEST_CHANGES", "Shorter", "brian", false)));
    when(forgejo.reviewComments("spock", 8, 3))
        .thenReturn(List.of(new ForgejoClient.LineComment("A.java", 4, "here")));
    when(reviser.revise(any(), any(), any(), any(), any()))
        .thenReturn(new PullReviser.Outcome(true, "ok"));

    scanner.workNext();

    verify(reviser).revise("spock", PR, "Shorter\n\n- A.java line 4: here", "review 3", "review:3");
  }

  @Test
  void closedPullRequestsLoseTheirForkBranch() {
    when(forgejo.closedPulls("spock"))
        .thenReturn(List.of(new ForgejoClient.ClosedPull("git-agent/old", true)));
    when(forgejo.deleteForkBranch("spock", "git-agent/old")).thenReturn(true);

    scanner.workNext();

    verify(forgejo).deleteForkBranch("spock", "git-agent/old");
  }

  @Test
  void reviseAsksThroughACommentOnGitAgentsPullRequest() {
    String answer = scanner.request("spock", 8, "  Call it Foo. ");

    verify(forgejo).comment("spock", 8, "/git-agent Call it Foo.");
    assertThat(answer).contains("u8").contains("pull request #8");
    org.assertj.core.api.Assertions.assertThatThrownBy(() -> scanner.request("spock", 9, "x"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("#9");
    org.assertj.core.api.Assertions.assertThatThrownBy(() -> scanner.request("spock", 8, " "))
        .hasMessageContaining("instructions");
    org.assertj.core.api.Assertions.assertThatThrownBy(() -> scanner.request("nope", 8, "x"))
        .hasMessageContaining("Unknown repo");
  }

  @Test
  void aForkBranchAlreadyGoneAndNoCiLogFolder() {
    when(forgejo.closedPulls("spock"))
        .thenReturn(List.of(new ForgejoClient.ClosedPull("git-agent/gone", false)));
    when(forgejo.checks("spock", "abc1234")).thenReturn("failure");
    props.getPulls().setCiLogs("");

    scanner.workNext();

    verify(forgejo).deleteForkBranch("spock", "git-agent/gone");
    verify(forgejo).comment(eq("spock"), eq(8), contains("can't read"));
  }

  @Test
  void aRepoForgejoCantReadIsSkipped() {
    when(forgejo.openPulls("spock")).thenThrow(new ForgejoException("down", 0, null));

    assertThat(scanner.workNext()).isFalse();
  }
}

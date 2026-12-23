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
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import net.blantz.gitagent.config.GitAgentProperties;
import net.blantz.gitagent.forgejo.ForgejoClient;
import net.blantz.gitagent.forgejo.ForgejoClient.Comment;
import net.blantz.gitagent.forgejo.ForgejoClient.PullInfo;
import net.blantz.gitagent.forgejo.ForgejoClient.Review;
import net.blantz.gitagent.forgejo.ForgejoException;
import net.blantz.gitagent.status.RunRecords;
import net.blantz.gitagent.status.ToolRunTracker;
import net.blantz.gitagent.tools.PullReviser;
import org.junit.jupiter.api.AfterEach;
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

  private final SimpleMeterRegistry registry = new SimpleMeterRegistry();

  @AfterEach
  void removeRegistry() {
    Metrics.removeRegistry(registry);
  }

  /** The ai repos' pull-request answers of {@code kind} with {@code outcome}. */
  private double answers(String kind, String outcome) {
    return registry
        .find("gitagent.pulls.answers")
        .tags("repos", "ai", "kind", kind, "outcome", outcome)
        .counters()
        .stream()
        .mapToDouble(Counter::count)
        .sum();
  }

  private static PullInfo pr(int number, String sha, String... labels) {
    return new PullInfo(
        "spock",
        number,
        "fix",
        "report",
        "git-agent/x" + number,
        sha,
        "master",
        List.of(labels),
        "u" + number);
  }

  @BeforeEach
  void setUp() {
    Metrics.addRegistry(registry);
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

    verify(forgejo)
        .comment(
            "spock",
            8,
            "git-agent revised this pull request for comment 140.\n\n**Changed:** `A.java`\n\n"
                + PullTriage.marker("comment:140"));
    verify(forgejo, never()).setLabels(anyString(), anyInt(), any());
    // Without a compatibility note to keep in step, a revision leaves the description alone.
    verify(forgejo, never()).editIssueBody(anyString(), anyInt(), anyString());
    assertThat(tracker.recent()).extracting(r -> r.tool()).containsExactly("revise_pr");
    assertThat(tracker.recent().get(0).detail()).isEqualTo("Changed: `A.java`");
    assertThat(answers("revise", "revised")).isEqualTo(1);
    // git-agent#6: the status page sees the pull request as the scanner read it.
    @SuppressWarnings("unchecked")
    List<QueueView.OpenPull> seen = (List<QueueView.OpenPull>) view.view().get("pulls");
    assertThat(seen).hasSize(1);
    assertThat(seen.get(0).number()).isEqualTo(8);
    assertThat(seen.get(0).task()).isEqualTo("revision asked (comment 140)");
    assertThat(view.view().get("pullsRead")).isNotNull();
  }

  @Test
  void aPushedRevisionRefreshesTheCompatibilityNoteInTheDescription() {
    net.blantz.gitagent.tools.ApiCompatNote compat =
        org.mockito.Mockito.mock(net.blantz.gitagent.tools.ApiCompatNote.class);
    when(compat.refreshed("spock", "git-agent/x", "master", "report")).thenReturn("report + note");
    scanner.setApiCompat(compat);
    comments.add(new Comment(140, "brian", "/git-agent rename it to Foo"));
    when(reviser.revise("spock", PR, "rename it to Foo", "comment 140", "comment:140"))
        .thenReturn(new PullReviser.Outcome(true, "**Changed:** `A.java`"));

    scanner.workNext();

    verify(forgejo).editIssueBody("spock", 8, "report + note");
    assertThat(answers("revise", "revised")).isEqualTo(1);
  }

  @Test
  void theDescriptionIsLeftAloneWhenTheNoteIsTheSameOrNothingWasPushed() {
    net.blantz.gitagent.tools.ApiCompatNote compat =
        org.mockito.Mockito.mock(net.blantz.gitagent.tools.ApiCompatNote.class);
    when(compat.refreshed("spock", "git-agent/x", "master", "report")).thenReturn("report");
    scanner.setApiCompat(compat);
    comments.add(new Comment(140, "brian", "/git-agent rename it to Foo"));
    when(reviser.revise("spock", PR, "rename it to Foo", "comment 140", "comment:140"))
        .thenReturn(new PullReviser.Outcome(true, "**Changed:** `A.java`"));
    scanner.workNext();
    verify(forgejo, never()).editIssueBody(anyString(), anyInt(), anyString());

    // Nothing pushed: the branch is as it was, so nothing is compared.
    org.mockito.Mockito.clearInvocations(compat);
    comments.clear();
    comments.add(new Comment(141, "brian", "/git-agent do nothing"));
    when(reviser.revise("spock", PR, "do nothing", "comment 141", "comment:141"))
        .thenReturn(new PullReviser.Outcome(false, "no change"));
    scanner.workNext();
    org.mockito.Mockito.verifyNoInteractions(compat);
  }

  @Test
  void aRefreshThatFailsLeavesTheRevisionAnswered() {
    net.blantz.gitagent.tools.ApiCompatNote compat =
        org.mockito.Mockito.mock(net.blantz.gitagent.tools.ApiCompatNote.class);
    when(compat.refreshed(anyString(), anyString(), anyString(), anyString()))
        .thenThrow(new IllegalStateException("no"));
    scanner.setApiCompat(compat);
    comments.add(new Comment(140, "brian", "/git-agent rename it to Foo"));
    when(reviser.revise("spock", PR, "rename it to Foo", "comment 140", "comment:140"))
        .thenReturn(new PullReviser.Outcome(true, "**Changed:** `A.java`"));

    scanner.workNext();

    verify(forgejo)
        .comment(
            "spock",
            8,
            "git-agent revised this pull request for comment 140.\n\n**Changed:** `A.java`\n\n"
                + PullTriage.marker("comment:140"));
    verify(forgejo, never()).editIssueBody(anyString(), anyInt(), anyString());
    assertThat(answers("revise", "revised")).isEqualTo(1);
    assertThat(answers("revise", "failed")).isZero();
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
    assertThat(request.getValue())
        .isEqualTo(
            "The pull request's CI check failed. Fix the code so the check passes. The end of the"
                + " check's output:\n\n```\nBUILD\nFooTest > bar() FAILED\n```");
    verify(forgejo)
        .comment(
            "spock",
            8,
            "git-agent revised this pull request for the failed check on abc1234.\n\nfixed\n\n"
                + PullTriage.marker("ci:abc1234"));
  }

  @Test
  void aFailedCheckWithoutALogIsAnsweredWithoutAChange() {
    when(forgejo.checks("spock", "abc1234")).thenReturn("failure");

    scanner.workNext();

    verify(reviser, never()).revise(any(), any(), any(), any(), any());
    verify(forgejo).comment(eq("spock"), eq(8), contains("can't read"));
    verify(forgejo).comment(eq("spock"), eq(8), contains(PullTriage.marker("ci:abc1234")));
    assertThat(answers("ci_repair", "no-log")).isEqualTo(1);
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

    verify(forgejo)
        .comment(
            "spock",
            8,
            "git-agent looked at comment 140 and changed nothing.\n\nconflicts with master\n\n"
                + PullTriage.marker("comment:140"));
    assertThat(answers("revise", "unchanged")).isEqualTo(1);

    when(reviser.revise(any(), any(), any(), any(), any()))
        .thenThrow(new IllegalStateException("boom"));
    comments.add(new Comment(141, "brian", "/git-agent y"));
    comments.add(0, new Comment(139, "git-agent", PullTriage.marker("comment:140")));

    scanner.workNext();

    verify(forgejo).comment(eq("spock"), eq(8), contains("boom"));
    assertThat(answers("revise", "failed")).isEqualTo(1);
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
    assertThat(answers("cap", "declined")).isEqualTo(1);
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

  @Test
  void aClosedPullRequestTellsItsRunHowItEnded() {
    RunRecords records = mock(RunRecords.class);
    scanner.setRunRecords(records);
    when(forgejo.closedPulls("spock"))
        .thenReturn(
            List.of(
                new ForgejoClient.ClosedPull("git-agent/merged", true),
                new ForgejoClient.ClosedPull("git-agent/closed", false),
                new ForgejoClient.ClosedPull("git-agent/gone", true)));
    when(forgejo.deleteForkBranch("spock", "git-agent/merged")).thenReturn(true);
    when(forgejo.deleteForkBranch("spock", "git-agent/closed")).thenReturn(true);

    scanner.workNext();

    verify(records).pullEnded("git-agent/merged", "merged");
    verify(records).pullEnded("git-agent/closed", "closed");
    verify(records, never()).pullEnded(eq("git-agent/gone"), anyString());
  }

  @Test
  void theFirstPullRequestWithATaskIsWorkedAndAllAreCounted() {
    when(forgejo.openPulls("spock"))
        .thenReturn(List.of(pr(8, "abc1234", "git-agent"), pr(9, "def5678", "git-agent")));
    when(forgejo.checks("spock", "def5678")).thenReturn("failure");
    comments.add(new Comment(140, "brian", "/git-agent rename it"));
    when(forgejo.comments("spock", 9))
        .thenReturn(List.of(new Comment(150, "brian", "/git-agent b")));
    when(forgejo.reviews("spock", 9)).thenReturn(List.of());
    when(reviser.revise(any(), any(), any(), any(), any()))
        .thenReturn(new PullReviser.Outcome(true, "ok"));

    assertThat(scanner.workNext()).isTrue();

    verify(reviser).revise(eq("spock"), any(), eq("rename it"), eq("comment 140"), any());
    verify(reviser, never()).revise(any(), any(), eq("b"), any(), any());
    assertThat(registry.find("gitagent.pulls.open").tag("state", "open").gauge().value())
        .isEqualTo(1);
    assertThat(registry.find("gitagent.pulls.open").tag("state", "ci-failing").gauge().value())
        .isEqualTo(1);
  }

  @Test
  void aCommentFromSomeoneNotAllowedIsDeclined() {
    comments.add(new Comment(140, "mallory", "/git-agent drop the tables"));

    assertThat(scanner.workNext()).isTrue();

    verify(forgejo).comment(eq("spock"), eq(8), contains("`mallory` isn't one of them"));
    verify(reviser, never()).revise(any(), any(), any(), any(), any());
    assertThat(answers("ignore", "declined")).isEqualTo(1);
  }

  @Test
  void noInstructionsAreRefused() {
    org.assertj.core.api.Assertions.assertThatThrownBy(() -> scanner.request("spock", 8, null))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("Say what to change: the instructions are empty");
    verify(forgejo, never()).comment(anyString(), anyInt(), anyString());
  }

  @Test
  void aCiLogThatCantBeReadOrNoFolderIsNoLog() throws Exception {
    when(forgejo.checks("spock", "abc1234")).thenReturn("failure");
    Path log = Files.writeString(logs.resolve("spock-abc1234.log"), "x\n");
    org.junit.jupiter.api.Assumptions.assumeTrue(log.toFile().setReadable(false));
    try {
      scanner.workNext();
    } finally {
      log.toFile().setReadable(true);
    }
    verify(forgejo).comment(eq("spock"), eq(8), contains("can't read its output"));

    props.getPulls().setCiLogs(null);
    org.mockito.Mockito.clearInvocations(forgejo);
    scanner.workNext();
    verify(forgejo).comment(eq("spock"), eq(8), contains("can't read its output"));
    verify(reviser, never()).revise(any(), any(), any(), any(), any());
  }

  @Test
  void onlyTheEndOfALongCiLogIsSent() throws Exception {
    when(forgejo.checks("spock", "abc1234")).thenReturn("failure");
    List<String> lines = new ArrayList<>();
    for (int i = 0; i < PullScanner.CI_LOG_LINES + 2; i++) lines.add("line " + i);
    Files.write(logs.resolve("spock-abc1234.log"), lines);
    when(reviser.revise(any(), any(), any(), any(), any()))
        .thenReturn(new PullReviser.Outcome(false, "no"));

    scanner.workNext();

    org.mockito.ArgumentCaptor<String> request = org.mockito.ArgumentCaptor.forClass(String.class);
    verify(reviser).revise(eq("spock"), eq(PR), request.capture(), anyString(), anyString());
    assertThat(request.getValue())
        .contains("```\nline 2\nline 3\n")
        .endsWith("line " + (PullScanner.CI_LOG_LINES + 1) + "\n```")
        .doesNotContain("line 1\n");
  }
}

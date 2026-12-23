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
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.blantz.gitagent.config.GitAgentProperties;
import net.blantz.gitagent.forgejo.ForgejoClient;
import net.blantz.gitagent.forgejo.ForgejoClient.Issue;
import net.blantz.gitagent.forgejo.ForgejoException;
import net.blantz.gitagent.status.ToolRunTracker;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

class IssueQueueTest {

  private final GitAgentProperties props = new GitAgentProperties();
  private final ForgejoClient forgejo = mock(ForgejoClient.class);
  private final ToolRunTracker tracker = new ToolRunTracker();
  private final List<IssueForm.Job> ran = new ArrayList<>();
  private String report =
      "## Fix applied\n\n**Proposal branch:** `git-agent/fix-issue/master/20261120-1`\n";
  private IssueQueue queue;
  private final QueueView view = new QueueView();

  @BeforeEach
  void setUp() {
    props.setRepos(
        new java.util.LinkedHashMap<>(
            Map.of(
                "spock", "ssh://git@h:2222/ai/spock.git",
                "Ai-router", "ssh://git@h:2222/ai/Ai-router.git")));
    props.getPulls().setEnabled(true);
    when(forgejo.configured()).thenReturn(true);
    queue =
        new IssueQueue(
            props,
            forgejo,
            tracker,
            job -> {
              ran.add(job);
              if (report == null) {
                throw new IllegalStateException("the build broke");
              }
              return report;
            },
            view);
  }

  private static Issue issue(String repo, int number, String body, String... labels) {
    List<String> all = new ArrayList<>(List.of("git-agent"));
    all.addAll(List.of(labels));
    return new Issue(
        repo,
        number,
        "Fix the null",
        body,
        all,
        "https://f/ai/" + repo + "/issues/" + number,
        "brian");
  }

  private static final String FORM = "### Tool\n\nfix_issue\n\n### Ref\n\nmaster:src/A.java\n";

  // ── Filing ────────────────────────────────────────────────────────────────

  @Test
  void aToolCallFilesAnIssue() {
    when(forgejo.openIssues(anyString(), eq("git-agent")))
        .thenReturn(List.of(issue("spock", 3, FORM)))
        .thenReturn(List.of());
    when(forgejo.createIssue(eq("spock"), anyString(), anyString(), any()))
        .thenReturn(issue("spock", 9, FORM));

    String answer = queue.file("fix_issue", "spock:master:src/A.java", "The null check");

    verify(forgejo)
        .createIssue(
            eq("spock"),
            eq("fix_issue: The null check"),
            contains("### Ref\n\nspock:master:src/A.java"),
            eq(List.of("git-agent")));
    assertThat(answer)
        .contains("https://f/ai/spock/issues/9")
        .contains("1 ahead of it")
        .contains("pull request");
    assertThat(ran).isEmpty();
  }

  @Test
  void filingChecksTheJobFirst() {
    assertThatThrownBy(() -> queue.file("review_file", "spock:master:A.java", ""))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> queue.file("fix_issue", "nowhere:master:A.java", "x"))
        .hasMessageContaining("Unknown repo: nowhere");
    verify(forgejo, never()).createIssue(anyString(), anyString(), anyString(), any());
  }

  @Test
  void enabledOnlyWithATokenAndTheSwitch() {
    assertThat(queue.enabled()).isTrue();
    when(forgejo.configured()).thenReturn(false);
    assertThat(queue.enabled()).isFalse();
    when(forgejo.configured()).thenReturn(true);
    props.getPulls().setEnabled(false);
    assertThat(queue.enabled()).isFalse();
  }

  // ── Working the queue ─────────────────────────────────────────────────────

  @Test
  void anIssueBecomesAPullRequest() {
    when(forgejo.openIssues("spock", "git-agent")).thenReturn(List.of(issue("spock", 7, FORM)));
    when(forgejo.openIssues("Ai-router", "git-agent")).thenReturn(List.of());
    when(forgejo.createPull(anyString(), anyString(), anyString(), anyString(), anyString()))
        .thenReturn(new ForgejoClient.Pull(4, "https://f/ai/spock/pulls/4"));

    assertThat(queue.workNext()).isTrue();

    assertThat(ran)
        .containsExactly(new IssueForm.Job("fix_issue", "spock:master:src/A.java", "Fix the null"));
    InOrder order = inOrder(forgejo);
    order.verify(forgejo).setLabels("spock", 7, List.of("git-agent", "in-progress"));
    order.verify(forgejo).comment(eq("spock"), eq(7), contains("working on this"));
    order
        .verify(forgejo)
        .createPull(
            eq("spock"),
            eq("git-agent/fix-issue/master/20261120-1"),
            eq("master"),
            eq("Fix the null"),
            contains("Closes #7"));
    order.verify(forgejo).setLabels("spock", 4, List.of("git-agent"));
    order.verify(forgejo).requestReview("spock", 4, List.of("brian"));
    order.verify(forgejo).setLabels("spock", 7, List.of("git-agent", "pr-open"));
    order.verify(forgejo).comment(eq("spock"), eq(7), contains("https://f/ai/spock/pulls/4"));
    // The run is on the status page like a tool call, with the arguments it was given.
    assertThat(tracker.recent()).extracting(r -> r.tool()).containsExactly("fix_issue");
    assertThat(tracker.recent().get(0).fullArgs())
        .containsEntry("ref", "spock:master:src/A.java")
        .containsEntry("description", "Fix the null")
        .containsEntry("issue", "https://f/ai/spock/issues/7");
    // A first start is not "again".
    verify(forgejo, never()).comment(eq("spock"), eq(7), contains("again"));
  }

  @Test
  void theOldestWaitingIssueGoesFirstAndARestartFinishesTheClaimedOne() {
    when(forgejo.openIssues("spock", "git-agent"))
        .thenReturn(
            List.of(
                issue("spock", 9, FORM),
                issue("spock", 5, FORM),
                issue("spock", 2, FORM, "pr-open"),
                issue("spock", 3, FORM, "on-hold"),
                issue("spock", 8, FORM, "in-progress")));
    when(forgejo.openIssues("Ai-router", "git-agent")).thenReturn(List.of());

    assertThat(queue.waiting()).extracting(Issue::number).containsExactly(8, 5, 9);
    // git-agent#6: the status page sees them in the same order, with their tool and ref.
    @SuppressWarnings("unchecked")
    List<QueueView.WaitingIssue> seen = (List<QueueView.WaitingIssue>) view.view().get("issues");
    assertThat(seen).extracting(QueueView.WaitingIssue::number).containsExactly(8, 5, 9);
    assertThat(seen.get(0))
        .isEqualTo(
            new QueueView.WaitingIssue(
                "spock",
                8,
                "Fix the null",
                "fix_issue",
                "spock:master:src/A.java",
                true,
                "https://f/ai/spock/issues/8"));
  }

  @Test
  void aRepoForgejoCantListIsSkipped() {
    when(forgejo.openIssues("spock", "git-agent")).thenThrow(new ForgejoException("down", 0, null));
    when(forgejo.openIssues("Ai-router", "git-agent"))
        .thenReturn(List.of(issue("Ai-router", 1, FORM)));

    assertThat(queue.waiting()).extracting(Issue::repo).containsExactly("Ai-router");
  }

  @Test
  void anIssueThatCantBeRunGoesBackToYou() {
    when(forgejo.openIssues("spock", "git-agent"))
        .thenReturn(List.of(issue("spock", 7, "Please fix it")));
    when(forgejo.openIssues("Ai-router", "git-agent")).thenReturn(List.of());

    queue.workNext();

    assertThat(ran).isEmpty();
    verify(forgejo).comment(eq("spock"), eq(7), contains("### Tool"));
    verify(forgejo).setLabels("spock", 7, List.of("needs-you"));
  }

  @Test
  void anIssueFromSomeoneNotAllowedGoesBackUnrun() {
    Issue stranger =
        new Issue("spock", 7, "Fix", FORM, List.of("git-agent"), "https://f/7", "mallory");
    when(forgejo.openIssues("spock", "git-agent")).thenReturn(List.of(stranger));
    when(forgejo.openIssues("Ai-router", "git-agent")).thenReturn(List.of());

    queue.workNext();

    assertThat(ran).isEmpty();
    verify(forgejo).comment(eq("spock"), eq(7), contains("`mallory` isn't one of them"));
    verify(forgejo).setLabels("spock", 7, List.of("needs-you"));
  }

  @Test
  void aLibrarysPullRequestCarriesTheCompatibilityNoteBeforeItsClosingLine() {
    net.blantz.gitagent.tools.ApiCompatNote compat =
        mock(net.blantz.gitagent.tools.ApiCompatNote.class);
    when(compat.note("spock", "git-agent/fix-issue/master/20261120-1", "master"))
        .thenReturn("\n\n## API compatibility\n\nNot checked: why");
    queue = new IssueQueue(props, forgejo, tracker, job -> report, view, compat);
    when(forgejo.openIssues("spock", "git-agent")).thenReturn(List.of(issue("spock", 7, FORM)));
    when(forgejo.openIssues("Ai-router", "git-agent")).thenReturn(List.of());
    when(forgejo.createPull(anyString(), anyString(), anyString(), anyString(), anyString()))
        .thenReturn(new ForgejoClient.Pull(4, "https://f/ai/spock/pulls/4"));

    queue.workNext();

    verify(forgejo)
        .createPull(
            eq("spock"),
            eq("git-agent/fix-issue/master/20261120-1"),
            eq("master"),
            eq("Fix the null"),
            eq(
                "## Fix applied\n\n**Proposal branch:** `git-agent/fix-issue/master/20261120-1`\n"
                    + "\n\n## API compatibility\n\nNot checked: why"
                    + "\n\nCloses #7\n\n<!-- git-agent issue=7 tool=fix_issue -->"));
  }

  @Test
  void aFailedRunGoesBackToYou() {
    report = null;
    when(forgejo.openIssues("spock", "git-agent")).thenReturn(List.of(issue("spock", 7, FORM)));
    when(forgejo.openIssues("Ai-router", "git-agent")).thenReturn(List.of());

    queue.workNext();

    verify(forgejo).comment(eq("spock"), eq(7), contains("the build broke"));
    verify(forgejo).setLabels("spock", 7, List.of("needs-you"));
    verify(forgejo, never())
        .createPull(anyString(), anyString(), anyString(), anyString(), anyString());
  }

  @Test
  void aRunWithNothingToProposeSaysSo() {
    report = "No changes — Coder produced identical content.";
    when(forgejo.openIssues("spock", "git-agent")).thenReturn(List.of(issue("spock", 7, FORM)));
    when(forgejo.openIssues("Ai-router", "git-agent")).thenReturn(List.of());

    queue.workNext();

    verify(forgejo).comment(eq("spock"), eq(7), contains("identical content"));
    verify(forgejo).setLabels("spock", 7, List.of("needs-you"));
  }

  @Test
  void aForgejoFailureMidRunIsLoggedNotThrown() {
    when(forgejo.openIssues("spock", "git-agent")).thenReturn(List.of(issue("spock", 7, FORM)));
    when(forgejo.openIssues("Ai-router", "git-agent")).thenReturn(List.of());
    when(forgejo.createPull(anyString(), anyString(), anyString(), anyString(), anyString()))
        .thenThrow(new ForgejoException("POST /pulls → 409", 409, null));

    queue.workNext();

    verify(forgejo).comment(eq("spock"), eq(7), contains("409"));
    verify(forgejo).setLabels("spock", 7, List.of("needs-you"));
  }

  @Test
  void aClaimedIssueIsWorkedAgainAfterARestart() {
    when(forgejo.openIssues("spock", "git-agent"))
        .thenReturn(List.of(issue("spock", 7, FORM, "in-progress")));
    when(forgejo.openIssues("Ai-router", "git-agent")).thenReturn(List.of());
    when(forgejo.createPull(anyString(), anyString(), anyString(), anyString(), anyString()))
        .thenReturn(new ForgejoClient.Pull(4, "u4"));

    queue.workNext();

    verify(forgejo).setLabels("spock", 7, List.of("git-agent", "in-progress"));
    verify(forgejo).comment(eq("spock"), eq(7), contains("again (it restarted"));
    verify(forgejo).setLabels("spock", 7, List.of("git-agent", "pr-open"));
  }

  @Test
  void anIssueStartedThreeTimesWithoutFinishingGoesBack() {
    when(forgejo.openIssues("spock", "git-agent"))
        .thenReturn(List.of(issue("spock", 7, FORM, "in-progress")));
    when(forgejo.openIssues("Ai-router", "git-agent")).thenReturn(List.of());
    String claim = IssueQueue.CLAIM + ": `fix_issue` on `spock:master:src/A.java`.";
    when(forgejo.comments("spock", 7))
        .thenReturn(
            List.of(
                new ForgejoClient.Comment(1, "git-agent", claim),
                new ForgejoClient.Comment(2, "brian", "go on"),
                new ForgejoClient.Comment(3, "git-agent", claim),
                new ForgejoClient.Comment(4, "git-agent", claim)));

    queue.workNext();

    assertThat(ran).isEmpty();
    verify(forgejo).comment(eq("spock"), eq(7), contains("started this 3 times"));
    verify(forgejo).setLabels("spock", 7, List.of("needs-you"));
  }

  @Test
  void anEmptyQueueDoesNothing() {
    when(forgejo.openIssues(anyString(), eq("git-agent"))).thenReturn(List.of());

    assertThat(queue.workNext()).isFalse();

    assertThat(ran).isEmpty();
    verify(forgejo, never()).setLabels(anyString(), anyInt(), any());
  }

  @Test
  void aToolCallWithoutADescription() {
    when(forgejo.openIssues(anyString(), eq("git-agent"))).thenReturn(List.of());
    when(forgejo.createIssue(eq("spock"), anyString(), anyString(), any()))
        .thenReturn(issue("spock", 9, FORM));

    assertThat(queue.file("document_file", "spock:master:src/A.java", null)).contains("0 ahead");
    verify(forgejo)
        .createIssue(eq("spock"), eq("document_file: spock:master:src/A.java"), anyString(), any());
  }

  @Test
  void aPullRequestsDescriptionLeavesOutTheMergeCommands() {
    String report =
        "## Javadoc added\n\n**Proposal branch:** `b`\n\n"
            + "To accept:\n```\ngit fetch origin && git merge origin/b\n```\n"
            + "To discard:\n```\ngit push origin --delete b\n```\n"
            + "\n---\n\n### Changes\n";

    assertThat(IssueQueue.pullBody(report))
        .isEqualTo("## Javadoc added\n\n**Proposal branch:** `b`\n\n\n---\n\n### Changes\n");
  }

  @Test
  void nothingHappensWhenOff() {
    props.getPulls().setEnabled(false);

    assertThat(queue.workNext()).isFalse();

    verify(forgejo, never()).openIssues(anyString(), anyString());
    verify(forgejo, never()).comment(anyString(), anyInt(), anyString());
  }
}

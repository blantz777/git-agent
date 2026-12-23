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
package net.blantz.gitagent.review;

import static net.blantz.gitagent.GitFixture.FOO;
import static net.blantz.gitagent.GitFixture.FOO_PATH;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.ollama.OllamaChatModel;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import net.blantz.gitagent.GitFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ReviewFileToolTest {

  @TempDir Path tmp;
  GitFixture fx;
  final List<String> criticPrompts = new CopyOnWriteArrayList<>();
  OllamaChatModel critic1;
  OllamaChatModel critic2;

  @BeforeEach
  void setUp() {
    fx = GitFixture.create(tmp);
    critic1 =
        GitFixture.model(
            p -> {
              criticPrompts.add(p);
              return "<think>hmm</think>1. Correctness finding";
            });
    critic2 = GitFixture.model("No issues found.");
  }

  private net.blantz.gitagent.pulls.ReviewIssues issues;

  private ReviewFileTool tool(OllamaChatModel coder) {
    return new ReviewFileTool(
        fx.workspace, new ReviewPipeline(fx.git, coder, critic1, critic2), fx.props, issues);
  }

  @Test
  void review_changedFile_reportsDiffAndCritics_restoresOriginal_removesClone() {
    String revised = FOO.replace("return 1;", "return 42;");
    String report =
        tool(GitFixture.model("```java\n" + revised + "```")).reviewFile("demo:main:" + FOO_PATH);

    assertThat(report)
        .startsWith("## Review: `" + FOO_PATH + "` @ `main`")
        .contains("```diff")
        .contains("-    return 1;")
        .contains("+    return 42;")
        // Critics that don't answer in two parts are shown as reviewing the rewrite (git-agent#2).
        .contains("### Review of the proposed rewrite")
        .contains("**Correctness (critic 1):**\n\n1. Correctness finding")
        .contains("**Design and security (critic 2):**\n\nNo issues found.")
        .contains("### Proposed rewrite (not applied)");
    assertThat(criticPrompts).hasSize(1);
    assertThat(criticPrompts.get(0))
        .contains("=== Original file ===\n" + FOO)
        .contains("=== Proposed diff ===");
    assertThat(fx.leftoverClones("review-file")).isZero();
  }

  @Test
  void review_noChange_skipsCritics() {
    String report = tool(GitFixture.model(FOO)).reviewFile("demo:main:" + FOO_PATH);
    assertThat(report).contains("proposed no changes");
    verify(critic1, never()).chat(any(UserMessage.class));
    verify(critic2, never()).chat(any(UserMessage.class));
  }

  @Test
  void review_missingFile_throws_andRemovesClone() {
    ReviewFileTool t = tool(GitFixture.model(FOO));
    assertThatThrownBy(() -> t.reviewFile("demo:main:src/Nope.java"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("File not found in branch");
    assertThat(fx.leftoverClones("review-file")).isZero();
  }

  @Test
  void review_requiresPath() {
    ReviewFileTool t = tool(GitFixture.model(FOO));
    assertThatThrownBy(() -> t.reviewFile("demo:main"))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void formatReport_truncatesDiff() {
    String report =
        ReviewFileTool.formatReport(
            "a.java", "main", new ReviewPipeline.FileReview("+1\n+2\n+3\n", "c1", "c2"), 1);
    assertThat(report).contains("+1\n… (2 more lines — see a local review of the file)");
  }

  @Test
  void withReviewIssuesTheReportLinksTheIssue() {
    issues = org.mockito.Mockito.mock(net.blantz.gitagent.pulls.ReviewIssues.class);
    org.mockito.Mockito.when(issues.enabled()).thenReturn(true);
    org.mockito.Mockito.when(issues.file(any(), any(), any(), any(), any(), any()))
        .thenReturn("https://f/ai/demo/issues/5");
    String revised = FOO.replace("return 1;", "return 42;");

    String report =
        tool(GitFixture.model("```java\n" + revised + "```")).reviewFile("demo:main:" + FOO_PATH);

    assertThat(report)
        .startsWith(
            "**Review issue:** https://f/ai/demo/issues/5 (tick findings there, or comment"
                + " `/git-agent fix 1, 4`")
        .contains("## Review: `" + FOO_PATH + "`");
    verify(issues)
        .file(
            org.mockito.ArgumentMatchers.eq("review_file"),
            org.mockito.ArgumentMatchers.eq("demo:main:" + FOO_PATH),
            org.mockito.ArgumentMatchers.eq("demo"),
            org.mockito.ArgumentMatchers.eq("main"),
            any(),
            any());
  }

  @Test
  void aReviewIssueThatCantBeFiledIsSaidAndTheReportStillComes() {
    issues = org.mockito.Mockito.mock(net.blantz.gitagent.pulls.ReviewIssues.class);
    org.mockito.Mockito.when(issues.enabled()).thenReturn(true);
    org.mockito.Mockito.when(issues.file(any(), any(), any(), any(), any(), any()))
        .thenThrow(new IllegalStateException("Forgejo is down"));
    String revised = FOO.replace("return 1;", "return 42;");

    String report =
        tool(GitFixture.model("```java\n" + revised + "```")).reviewFile("demo:main:" + FOO_PATH);

    assertThat(report)
        .startsWith("_The review issue couldn't be filed: Forgejo is down_")
        .contains("## Review: `" + FOO_PATH + "`");
  }

  @Test
  void noIssueWhenTheyAreOffOrNothingChanged() {
    issues = org.mockito.Mockito.mock(net.blantz.gitagent.pulls.ReviewIssues.class);

    String report =
        tool(GitFixture.model("```java\n" + FOO.replace("return 1;", "return 7;") + "```"))
            .reviewFile("demo:main:" + FOO_PATH);
    org.mockito.Mockito.when(issues.enabled()).thenReturn(true);
    String unchanged = tool(GitFixture.model(FOO)).reviewFile("demo:main:" + FOO_PATH);

    assertThat(report).startsWith("## Review:");
    assertThat(unchanged).startsWith("## Review:");
    verify(issues, never()).file(any(), any(), any(), any(), any(), any());
  }

  @Test
  void withoutReviewIssuesTheReportIsUnchanged() {
    assertThat(
            ReviewFileTool.withIssue(
                null,
                "review_file",
                new net.blantz.gitagent.git.GitRef("r", "main", ""),
                List.of(
                    new net.blantz.gitagent.pulls.ReviewIssue.FileFindings(
                        "A.java", List.of("x"), List.of())),
                "report",
                "trigger"))
        .isEqualTo("report");
  }

  @Test
  void issuesOffOrNoFindingsLeaveTheReportUnchanged() {
    net.blantz.gitagent.git.GitRef ref = new net.blantz.gitagent.git.GitRef("r", "main", "");
    net.blantz.gitagent.pulls.ReviewIssues off =
        org.mockito.Mockito.mock(net.blantz.gitagent.pulls.ReviewIssues.class);
    org.mockito.Mockito.when(off.enabled()).thenReturn(false);
    List<net.blantz.gitagent.pulls.ReviewIssue.FileFindings> one =
        List.of(
            new net.blantz.gitagent.pulls.ReviewIssue.FileFindings(
                "A.java", List.of("x"), List.of()));
    assertThat(ReviewFileTool.withIssue(off, "review_file", ref, one, "report", "t"))
        .isEqualTo("report");
    net.blantz.gitagent.pulls.ReviewIssues on =
        org.mockito.Mockito.mock(net.blantz.gitagent.pulls.ReviewIssues.class);
    org.mockito.Mockito.when(on.enabled()).thenReturn(true);
    assertThat(ReviewFileTool.withIssue(on, "review_file", ref, List.of(), "report", "t"))
        .isEqualTo("report");
    verify(on, never()).file(any(), any(), any(), any(), any(), any());
  }
}

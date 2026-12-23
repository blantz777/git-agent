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
package net.blantz.gitagent.tools;

import static net.blantz.gitagent.GitFixture.FOO;
import static net.blantz.gitagent.GitFixture.FOO_PATH;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.File;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import net.blantz.gitagent.GitFixture;
import net.blantz.gitagent.tools.BuildVerifier.Result;
import net.blantz.gitagent.tools.BuildVerifier.Status;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FixIssueToolTest {

  static final Result PASSED = new Result(Status.PASSED, "ok");
  static final Result FAILED = new Result(Status.FAILED, "Foo.java:5: error: boom");

  @TempDir Path tmp;
  GitFixture fx;
  BuildVerifier verifier;
  final List<String> prompts = new CopyOnWriteArrayList<>();

  @BeforeEach
  void setUp() {
    fx = GitFixture.create(tmp);
    verifier = mock(BuildVerifier.class);
  }

  private FixIssueTool tool(Function<String, String> coder) {
    return new FixIssueTool(
        fx.workspace,
        fx.git,
        GitFixture.model(
            p -> {
              prompts.add(p);
              return coder.apply(p);
            }),
        verifier,
        fx.props);
  }

  @Test
  void theCoderSeesTheRepoContextBeforeTheFile() {
    when(verifier.verify(any(File.class))).thenReturn(PASSED);
    FixIssueTool t = tool(p -> FOO.replace("return 1;", "return 0;"));
    t.setRepoContext(
        new RepoContext(fx.git, fx.props) {
          @Override
          public String section(
              java.io.File tree, String repo, String query, java.util.Set<String> changing) {
            return "\n\nREPO-CONTEXT for " + repo + " / " + changing;
          }
        });
    t.fixIssue("demo:main:" + FOO_PATH, "one() should return 0");
    assertThat(prompts.get(0))
        .contains("REPO-CONTEXT for demo / [" + FOO_PATH + "]")
        .contains("File to change: " + FOO_PATH);
    assertThat(prompts.get(0).indexOf("REPO-CONTEXT"))
        .isLessThan(prompts.get(0).indexOf("File to change:"));
  }

  /** Regression: write-back pushes a git-agent/ proposal branch; main untouched; clone deleted. */
  @Test
  void fixIssue_pushesProposalBranch_mainUnchanged_cloneDeleted() {
    when(verifier.verify(any(File.class))).thenReturn(PASSED);
    String mainBefore = fx.serverMain();
    String fixed = FOO.replace("return 1;", "return 0;");

    String report = tool(p -> fixed).fixIssue("demo:main:" + FOO_PATH, "one() should return 0");

    String branch = GitFixture.proposalBranch(report);
    assertThat(branch).startsWith("git-agent/fix-issue/main/");
    assertThat(fx.serverGit("ls-remote", "--heads", fx.server.getAbsolutePath()))
        .contains("refs/heads/" + branch);
    assertThat(fx.serverBranches()).contains(branch);
    assertThat(fx.serverFile(branch, FOO_PATH)).isEqualTo(fixed);
    assertThat(fx.serverSubject(branch)).isEqualTo("Fix: one() should return 0 [git-agent]");
    assertThat(fx.serverMain()).isEqualTo(mainBefore);
    assertThat(fx.serverFile("main", FOO_PATH)).isEqualTo(FOO);
    assertThat(fx.leftoverClones("fix-issue")).isZero();
    assertThat(report)
        .contains("**Issue:** one() should return 0")
        .contains("**Build check:** passed")
        .contains("+    return 0;")
        .doesNotContain("### Build output");
    verify(verifier, times(1)).verify(any(File.class));
  }

  @Test
  void buildFails_retrySucceeds() {
    when(verifier.verify(any(File.class))).thenReturn(FAILED, PASSED);
    String report =
        tool(p ->
                p.contains("is your previous revision")
                    ? FOO.replace("1;", "3;")
                    : FOO.replace("1;", "2;"))
            .fixIssue("demo:main:" + FOO_PATH, "fix it");
    String branch = GitFixture.proposalBranch(report);
    assertThat(fx.serverFile(branch, FOO_PATH)).contains("return 3;");
    assertThat(fx.serverSubject(branch)).isEqualTo("Fix: fix it [git-agent]");
    assertThat(prompts).hasSize(2);
    assertThat(prompts.get(1))
        .contains("failed to compile")
        .contains("Foo.java:5: error: boom")
        .contains(FOO.replace("1;", "2;") + "\n\nThe file above is your previous revision.");
  }

  @Test
  void buildFailsTwice_taggedDoesNotCompile() {
    when(verifier.verify(any(File.class))).thenReturn(FAILED);
    String report = tool(p -> FOO.replace("1;", "2;")).fixIssue("demo:main:" + FOO_PATH, "fix it");
    String branch = GitFixture.proposalBranch(report);
    assertThat(fx.serverSubject(branch)).isEqualTo("Fix: fix it [git-agent] [does-not-compile]");
    assertThat(report).contains("FAILED").contains("### Build output").contains("error: boom");
  }

  @Test
  void identicalOutput_noCommit_noBuild() {
    String report = tool(p -> FOO).fixIssue("demo:main:" + FOO_PATH, "fix it");
    assertThat(report).startsWith("No changes");
    verify(verifier, never()).verify(any(File.class));
    assertThat(fx.serverBranches().strip()).isEqualTo("main");
  }

  @Test
  void retryRevertsToOriginal_noCommit() {
    when(verifier.verify(any(File.class))).thenReturn(FAILED);
    String report =
        tool(p -> p.contains("is your previous revision") ? FOO : "broken {")
            .fixIssue("demo:main:" + FOO_PATH, "x");
    assertThat(report).startsWith("No changes");
    assertThat(fx.serverBranches().strip()).isEqualTo("main");
    assertThat(fx.leftoverClones("fix-issue")).isZero();
  }

  @Test
  void cutOffAnswer_refused_nothingPushed() {
    FixIssueTool t =
        new FixIssueTool(
            fx.workspace, fx.git, GitFixture.truncatedModel("class Foo {"), verifier, fx.props);
    assertThatThrownBy(() -> t.fixIssue("demo:main:" + FOO_PATH, "fix it"))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("cut off");
    assertThat(fx.serverBranches().strip()).isEqualTo("main");
    assertThat(fx.leftoverClones("fix-issue")).isZero();
    verify(verifier, never()).verify(any(File.class));
  }

  @Test
  void blankDescription_throws() {
    FixIssueTool t = tool(p -> FOO);
    assertThatThrownBy(() -> t.fixIssue("demo:main:" + FOO_PATH, " "))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("description is required");
    assertThatThrownBy(() -> t.fixIssue("demo:main:" + FOO_PATH, null))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void protectedPath_refused() {
    FixIssueTool t = tool(p -> FOO);
    assertThatThrownBy(() -> t.fixIssue("demo:main:build.gradle", "add a plugin"))
        .isInstanceOf(ProtectedPaths.RefusedException.class)
        .hasMessageStartingWith("fix_issue would change `build.gradle`");
    assertThat(fx.leftoverClones("fix-issue")).isZero();
  }

  @Test
  void missingFile_throws_cloneDeleted() {
    FixIssueTool t = tool(p -> FOO);
    assertThatThrownBy(() -> t.fixIssue("demo:main:src/Nope.java", "x"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("File not found");
    assertThat(fx.leftoverClones("fix-issue")).isZero();
  }

  @Test
  void fixIssue_blankCoderOutput_commitsNothing() {
    String report = tool(p -> "```java\n```").fixIssue("demo:main:" + FOO_PATH, "anything");

    assertThat(report).startsWith("No changes — the Coder returned no content");
    assertThat(fx.serverBranches()).doesNotContain("git-agent/");
    verify(verifier, never()).verify(any(File.class));
  }

  @Test
  void fixIssue_blankRetryOutput_keepsFirstRevisionAndTagsDoesNotCompile() {
    when(verifier.verify(any(File.class))).thenReturn(FAILED);
    String fixed = FOO.replace("return 1;", "return 0;");

    String report =
        tool(p -> p.contains("is your previous revision") ? "" : fixed)
            .fixIssue("demo:main:" + FOO_PATH, "return 0");

    String branch = GitFixture.proposalBranch(report);
    assertThat(fx.serverFile(branch, FOO_PATH)).isEqualTo(fixed);
    assertThat(fx.serverSubject(branch)).endsWith("[does-not-compile]");
    verify(verifier, times(1)).verify(any(File.class));
  }
}

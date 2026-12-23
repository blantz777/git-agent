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

import static net.blantz.gitagent.GitFixture.BAR_PATH;
import static net.blantz.gitagent.GitFixture.FOO;
import static net.blantz.gitagent.GitFixture.FOO_PATH;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.langchain4j.model.ollama.OllamaChatModel;
import java.nio.file.Path;
import net.blantz.gitagent.GitFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DeepCodeReviewToolTest {

  @TempDir Path tmp;
  GitFixture fx;

  @BeforeEach
  void setUp() {
    fx = GitFixture.create(tmp);
  }

  private net.blantz.gitagent.pulls.ReviewIssues issues;

  private DeepCodeReviewTool tool(OllamaChatModel coder) {
    return new DeepCodeReviewTool(
        fx.workspace,
        new ReviewPipeline(
            fx.git, coder, GitFixture.model("c1 finding"), GitFixture.model("c2 finding")),
        fx.props,
        issues);
  }

  /** Bar fails (e.g. context overflow), Foo gets a change; src/test is excluded. */
  @Test
  void wholeRepo_perFileFailureReported_runContinues() {
    OllamaChatModel coder =
        GitFixture.model(
            p -> {
              if (p.contains("File: " + BAR_PATH)) {
                throw new IllegalStateException("prompt too long");
              }
              return FOO.replace("return 1;", "return 2;");
            });
    String report = tool(coder).deepCodeReview("demo:main");

    assertThat(report)
        .startsWith("# Deep Code Review @ `main`")
        .contains("**Files reviewed:** 2\n")
        .contains("### `" + BAR_PATH + "`\n\n_Review failed: prompt too long_")
        .contains("### `" + FOO_PATH + "`\n\n#### Findings in the current file")
        .contains("+    return 2;")
        .contains("c1 finding")
        .contains("c2 finding")
        .doesNotContain("BarTest")
        .doesNotContain("Not reviewed");
    assertThat(fx.leftoverClones("deep-code-review")).isZero();
  }

  @Test
  void capLimitsFiles_restListed_noChangeReported() {
    fx.props.setDeepReviewMaxFiles(0); // clamped to 1
    String report =
        tool(GitFixture.model(p -> p.substring(p.indexOf("package com.example;"))))
            .deepCodeReview("demo:main:src/main/java");
    assertThat(report)
        .contains("**Files reviewed:** 1 of 2")
        .contains("### `" + BAR_PATH + "`\n\nCoder produced no suggested changes.")
        .contains("## Not reviewed (over the 1-file limit)")
        .contains("- `" + FOO_PATH + "`");
  }

  @Test
  void noJavaFiles_throws() {
    DeepCodeReviewTool t = tool(GitFixture.model(FOO));
    assertThatThrownBy(() -> t.deepCodeReview("demo:main:src/test"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("No .java source files");
    assertThat(fx.leftoverClones("deep-code-review")).isZero();
  }

  @Test
  void withReviewIssuesTheWholeReviewIsOneIssue() {
    issues = org.mockito.Mockito.mock(net.blantz.gitagent.pulls.ReviewIssues.class);
    org.mockito.Mockito.when(issues.enabled()).thenReturn(true);
    org.mockito.Mockito.when(
            issues.file(
                org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any()))
        .thenReturn("https://f/ai/demo/issues/6");

    String report =
        tool(GitFixture.model(p -> FOO.replace("return 1;", "return 2;")))
            .deepCodeReview("demo:main");

    assertThat(report)
        .startsWith("**Review issue:** https://f/ai/demo/issues/6")
        .contains("# Deep Code Review @ `main`");
    @SuppressWarnings("unchecked")
    org.mockito.ArgumentCaptor<java.util.List<net.blantz.gitagent.pulls.ReviewIssue.FileFindings>>
        files = org.mockito.ArgumentCaptor.forClass(java.util.List.class);
    org.mockito.Mockito.verify(issues)
        .file(
            org.mockito.ArgumentMatchers.eq("deep_code_review"),
            org.mockito.ArgumentMatchers.eq("demo:main"),
            org.mockito.ArgumentMatchers.eq("demo"),
            org.mockito.ArgumentMatchers.eq("main"),
            files.capture(),
            org.mockito.ArgumentMatchers.startsWith("# Deep Code Review"));
    assertThat(files.getValue())
        .extracting(net.blantz.gitagent.pulls.ReviewIssue.FileFindings::path)
        .contains(FOO_PATH);
  }
}

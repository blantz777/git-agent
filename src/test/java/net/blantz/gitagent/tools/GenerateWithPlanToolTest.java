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
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.ollama.OllamaChatModel;
import java.io.File;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import net.blantz.gitagent.GitFixture;
import net.blantz.gitagent.tools.BuildVerifier.Result;
import net.blantz.gitagent.tools.BuildVerifier.Status;
import net.blantz.gitagent.tools.GenerateWithPlanTool.AcceptanceResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GenerateWithPlanToolTest {

  static final String NEW_PATH = "src/main/java/com/example/NewThing.java";
  static final String PLAN = "1. Create NewThing\n2. Add method";

  @TempDir Path tmp;

  // ── isApproved ──────────────────────────────────────────────────────────────

  @Test
  void isApproved_exactApproved_returnsTrue() {
    assertThat(GenerateWithPlanTool.isApproved("APPROVED")).isTrue();
  }

  @Test
  void isApproved_approvedLowercase_returnsTrue() {
    assertThat(GenerateWithPlanTool.isApproved("approved")).isTrue();
  }

  @Test
  void isApproved_approvedWithTrailingText_returnsTrue() {
    // Model might add a period or a space
    assertThat(GenerateWithPlanTool.isApproved("Approved.")).isTrue();
  }

  @Test
  void isApproved_approvedWithLeadingWhitespace_returnsTrue() {
    assertThat(GenerateWithPlanTool.isApproved("  APPROVED  ")).isTrue();
  }

  @Test
  void isApproved_gapsFound_returnsFalse() {
    assertThat(GenerateWithPlanTool.isApproved("- Missing error handling in step 3")).isFalse();
  }

  @Test
  void isApproved_emptyResponse_returnsFalse() {
    assertThat(GenerateWithPlanTool.isApproved("")).isFalse();
  }

  @Test
  void isApproved_blankResponse_returnsFalse() {
    assertThat(GenerateWithPlanTool.isApproved("   ")).isFalse();
  }

  @Test
  void isApproved_nullResponse_returnsFalse() {
    assertThat(GenerateWithPlanTool.isApproved(null)).isFalse();
  }

  // ── parseAcceptanceResponse ──────────────────────────────────────────────────

  @Test
  void parseAcceptanceResponse_acceptVerdict_returnsAccepted() {
    String response =
        """
        1. PLAN COVERAGE: The diff implements all plan steps.
        2. CRITIC FINDINGS: None
        3. VERDICT: ACCEPT
        """;
    AcceptanceResult result = GenerateWithPlanTool.parseAcceptanceResponse(response);
    assertThat(result.accepted()).isTrue();
    assertThat(result.blockers()).isEmpty();
    assertThat(result.suggestions()).isEmpty();
    assertThat(result.feedback()).isEmpty();
  }

  @Test
  void parseAcceptanceResponse_reworkVerdict_returnsNotAccepted() {
    String response =
        """
        1. PLAN COVERAGE: Step 2 (input validation) is missing from the diff.
        2. CRITIC FINDINGS:
           - Null check missing on parameter: BLOCKER
        3. VERDICT: REWORK
        4. REQUIRED CHANGES:
           1. Add null check for the `input` parameter in the constructor.
        """;
    AcceptanceResult result = GenerateWithPlanTool.parseAcceptanceResponse(response);
    assertThat(result.accepted()).isFalse();
    assertThat(result.blockers()).hasSize(1);
    assertThat(result.feedback()).contains("null check");
  }

  @Test
  void parseAcceptanceResponse_classifiesBlockersAndSuggestions() {
    String response =
        """
        2. CRITIC FINDINGS:
           - No null guard on input: BLOCKER
           - Consider Optional instead of null: SUGGESTION
           - Unused import: SUGGESTION
        3. VERDICT: REWORK
        4. REQUIRED CHANGES:
           1. Add null guard.
        """;
    AcceptanceResult result = GenerateWithPlanTool.parseAcceptanceResponse(response);
    assertThat(result.blockers()).hasSize(1).allMatch(b -> b.contains("BLOCKER"));
    assertThat(result.suggestions()).hasSize(2).allMatch(s -> s.contains("SUGGESTION"));
  }

  @Test
  void parseAcceptanceResponse_reworkTakesPrecedenceOverAccept() {
    // Malformed model output — REWORK wins
    String response = "VERDICT: ACCEPT VERDICT: REWORK";
    AcceptanceResult result = GenerateWithPlanTool.parseAcceptanceResponse(response);
    assertThat(result.accepted()).isFalse();
  }

  @Test
  void parseAcceptanceResponse_nullInput_returnsNotAccepted() {
    AcceptanceResult result = GenerateWithPlanTool.parseAcceptanceResponse(null);
    assertThat(result.accepted()).isFalse();
    assertThat(result.blockers()).isEmpty();
    assertThat(result.feedback()).isEmpty();
  }

  @Test
  void parseAcceptanceResponse_extractsFeedbackSection() {
    String response =
        """
        3. VERDICT: REWORK
        4. REQUIRED CHANGES:
           1. Add input validation.
           2. Handle empty string case.
        """;
    AcceptanceResult result = GenerateWithPlanTool.parseAcceptanceResponse(response);
    assertThat(result.feedback()).contains("Add input validation").contains("Handle empty string");
  }

  @Test
  void isApproved_afterThinkStripping_viaChatProse() {
    OllamaChatModel m = GitFixture.model("<think>let me check the plan..</think>\nAPPROVED");
    assertThat(GenerateWithPlanTool.isApproved(ToolSupport.chatProse(m, "p"))).isTrue();
    // The raw text would not be approved.
    assertThat(GenerateWithPlanTool.isApproved(ToolSupport.chat(m, "p"))).isFalse();
  }

  @Test
  void asAdvice_keepsAnAcceptanceAsIs_andAcceptsARework() {
    AcceptanceResult accepted = new AcceptanceResult(true, List.of("b"), List.of("s"), "");
    assertThat(accepted.asAdvice()).isSameAs(accepted);
    assertThat(accepted.asAdvice().advisory()).isFalse();
    AcceptanceResult rework = new AcceptanceResult(false, List.of("b"), List.of("s"), "fix it");
    AcceptanceResult advice = rework.asAdvice();
    assertThat(advice.accepted()).isTrue();
    assertThat(advice.advisory()).isTrue();
    assertThat(advice.feedback()).isEmpty();
    assertThat(advice.blockers()).containsExactly("b");
    assertThat(advice.suggestions()).containsExactly("s");
  }

  @Test
  void parseAcceptanceResponse_blank_returnsNotAccepted() {
    assertThat(GenerateWithPlanTool.parseAcceptanceResponse("  ").accepted()).isFalse();
  }

  // ── End-to-end pipeline ──────────────────────────────────────────────────────

  final List<String> plannerPrompts = new CopyOnWriteArrayList<>();
  final List<String> coderPrompts = new CopyOnWriteArrayList<>();
  final BuildVerifier verifier = mock(BuildVerifier.class);
  OllamaChatModel critic1 = GitFixture.model("No issues found.");
  OllamaChatModel critic2 = GitFixture.model("1. Minor naming nit");
  GitFixture fx;

  private final List<String> lookupPrompts = new java.util.ArrayList<>();
  private final List<String> lookupAnswers = new java.util.ArrayList<>();

  private GenerateWithPlanTool tool(
      String sanity, Function<Integer, String> acceptance, Function<Integer, String> coder) {
    fx = GitFixture.create(tmp);
    OllamaChatModel planner =
        GitFixture.model(
            p -> {
              if (p.contains("Don't plan yet")) {
                lookupPrompts.add(p);
                return lookupAnswers.isEmpty() ? "NONE" : lookupAnswers.remove(0);
              }
              plannerPrompts.add(p);
              if (p.contains("completeness check")) {
                return sanity;
              }
              if (p.contains("You are an acceptance agent")) {
                return acceptance.apply(
                    (int)
                        plannerPrompts.stream()
                            .filter(x -> x.contains("acceptance agent"))
                            .count());
              }
              if (p.contains("Revise the plan")) {
                return "<think>revising</think>1. Revised plan step";
              }
              return "<think>planning</think>" + PLAN;
            });
    OllamaChatModel coderModel =
        GitFixture.model(
            p -> {
              coderPrompts.add(p);
              return coder.apply(coderPrompts.size());
            });
    fx.props.setCriticsGate(true); // these tests are about the rework loop
    return new GenerateWithPlanTool(
        fx.workspace, fx.git, planner, coderModel, critic1, critic2, verifier, fx.props);
  }

  private static String newThing(int attempt) {
    return "```java\npackage com.example;\n\npublic class NewThing { int v = "
        + attempt
        + "; }\n```";
  }

  @Test
  void pipeline_approvedAfterThink_accepted_committedWithoutTags() {
    when(verifier.verify(any(File.class))).thenReturn(new Result(Status.PASSED, ""));
    GenerateWithPlanTool t =
        tool(
            "<think>The plan looks complete..</think>\nAPPROVED",
            n ->
                "1. PLAN COVERAGE: yes\n2. CRITIC FINDINGS:\n   - naming: SUGGESTION\n3. VERDICT: ACCEPT",
            GenerateWithPlanToolTest::newThing);
    String report = t.generateWithPlan("demo:main:" + NEW_PATH, "Add NewThing");
    String serverMain = fx.serverMain();

    String branch = GitFixture.proposalBranch(report);
    assertThat(branch).startsWith("git-agent/generate-with-plan/main/");
    assertThat(fx.serverSubject(branch)).isEqualTo("Implement: Add NewThing [git-agent]");
    assertThat(fx.serverFile(branch, NEW_PATH))
        .isEqualTo("package com.example;\n\npublic class NewThing { int v = 1; }\n");
    assertThat(fx.serverFile("main", "README.md")).isEqualTo("demo\n");
    // main on the server is untouched: the new file exists only on the proposal branch.
    assertThat(fx.git.test(fx.server, "cat-file", "-e", serverMain + ":" + NEW_PATH)).isFalse();
    assertThat(fx.serverGit("rev-list", "--count", "main").strip()).isEqualTo("1");
    assertThat(report)
        .contains("**Verdict:** ACCEPT")
        .contains("**Coder attempts:** 1 / 3")
        .contains("### Implementation Plan\n\n" + PLAN)
        .contains("### Suggestions")
        .doesNotContain("### Blockers")
        .doesNotContain("max coder retries");
    // Approved: no revision call; plan, sanity, acceptance only.
    assertThat(plannerPrompts).hasSize(3);
    assertThat(plannerPrompts).noneMatch(p -> p.contains("Revise the plan"));
    assertThat(coderPrompts.get(0)).doesNotContain("Previous attempt was rejected");
    assertThat(fx.leftoverClones("generate-with-plan")).isZero();
  }

  @Test
  void pipeline_buildFailureBecomesFeedback_skipsCritics_taggedMaxRetriesAndDoesNotCompile() {
    when(verifier.verify(any(File.class)))
        .thenReturn(new Result(Status.FAILED, "NewThing.java:1: error: ';' expected"));
    GenerateWithPlanTool t =
        tool("- Missing tests", n -> "VERDICT: ACCEPT", GenerateWithPlanToolTest::newThing);

    String report = t.generateWithPlan("demo:main:" + NEW_PATH, "Add NewThing");

    String branch = GitFixture.proposalBranch(report);
    assertThat(fx.serverSubject(branch))
        .isEqualTo("Implement: Add NewThing [git-agent] [max-retries] [does-not-compile]");
    assertThat(fx.serverFile(branch, NEW_PATH)).contains("int v = 3;");
    assertThat(coderPrompts).hasSize(3);
    assertThat(coderPrompts.get(0)).contains("1. Revised plan step");
    assertThat(coderPrompts.get(1))
        .contains("Previous attempt was rejected")
        .contains("failed to compile")
        .contains("';' expected");
    verify(critic1, never()).chat(any(UserMessage.class));
    verify(critic2, never()).chat(any(UserMessage.class));
    assertThat(plannerPrompts).noneMatch(p -> p.contains("acceptance agent"));
    assertThat(plannerPrompts.get(2)).contains("Gaps identified:\n- Missing tests");
    assertThat(report)
        .contains("**Verdict:** REWORK")
        .contains("**Coder attempts:** 3 / 3")
        .contains("max coder retries reached")
        .contains("### Build output");
  }

  @Test
  void pipeline_reworkEveryTime_taggedMaxRetries_blockersReported() {
    when(verifier.verify(any(File.class))).thenReturn(new Result(Status.PASSED, ""));
    GenerateWithPlanTool t =
        tool(
            "APPROVED",
            n ->
                n == 1
                    ? "2. CRITIC FINDINGS:\n   - null deref: BLOCKER\n3. VERDICT: REWORK"
                    : "   - null deref: BLOCKER\n3. VERDICT: REWORK\n4. REQUIRED CHANGES:\n1. Fix null",
            GenerateWithPlanToolTest::newThing);

    String report = t.generateWithPlan("demo:main:" + NEW_PATH, "Add NewThing");

    String branch = GitFixture.proposalBranch(report);
    assertThat(fx.serverSubject(branch))
        .isEqualTo("Implement: Add NewThing [git-agent] [max-retries]");
    assertThat(coderPrompts).hasSize(3);
    // First REWORK had no REQUIRED CHANGES section → no feedback block.
    assertThat(coderPrompts.get(1)).doesNotContain("Previous attempt was rejected");
    assertThat(coderPrompts.get(2))
        .contains("Previous attempt was rejected. Required changes:\n1. Fix null");
    assertThat(report)
        .contains("### Blockers\n\n- - null deref: BLOCKER")
        .contains("**Build check:** passed");
  }

  @Test
  void pipeline_criticsAreAdviceWhenTheyDoNotGate_theBuildAndTestsAreTheGate() {
    when(verifier.verify(any(File.class))).thenReturn(new Result(Status.PASSED, ""));
    GenerateWithPlanTool t =
        tool(
            "APPROVED",
            n -> "2. CRITIC FINDINGS:\n   - null deref: BLOCKER\n3. VERDICT: REWORK",
            GenerateWithPlanToolTest::newThing);
    fx.props.setCriticsGate(false); // the shipped default

    String report = t.generateWithPlan("demo:main:" + NEW_PATH, "Add NewThing");

    String branch = GitFixture.proposalBranch(report);
    assertThat(coderPrompts).hasSize(1);
    assertThat(fx.serverSubject(branch)).isEqualTo("Implement: Add NewThing [git-agent]");
    assertThat(report)
        .contains("**Verdict:** ACCEPT (build and tests pass; the critics asked for rework")
        .contains("### Blockers the critics raised (advice, not a gate)")
        .contains("null deref: BLOCKER")
        .doesNotContain("max coder retries");
  }

  @Test
  void pipeline_aFailingBuildStillSendsTheCoderBackWhenTheCriticsDoNotGate() {
    when(verifier.verify(any(File.class)))
        .thenReturn(new Result(Status.FAILED, "compile error"))
        .thenReturn(new Result(Status.PASSED, ""));
    GenerateWithPlanTool t =
        tool("APPROVED", n -> "3. VERDICT: ACCEPT", GenerateWithPlanToolTest::newThing);
    fx.props.setCriticsGate(false);

    t.generateWithPlan("demo:main:" + NEW_PATH, "Add NewThing");

    assertThat(coderPrompts).hasSize(2);
  }

  @Test
  void pipeline_reworkThenAccept_existingFileContext() {
    when(verifier.verify(any(File.class))).thenReturn(new Result(Status.PASSED, ""));
    GenerateWithPlanTool t =
        tool(
            "approved.",
            n -> n == 1 ? "VERDICT: REWORK\nREQUIRED CHANGES:\n1. more" : "VERDICT: ACCEPT",
            n -> FOO.replace("return 1;", "return " + (10 + n) + ";"));
    String report = t.generateWithPlan("demo:main:" + FOO_PATH, "Change one()");
    String branch = GitFixture.proposalBranch(report);
    assertThat(fx.serverFile(branch, FOO_PATH)).contains("return 12;");
    assertThat(fx.serverSubject(branch)).isEqualTo("Implement: Change one() [git-agent]");
    assertThat(coderPrompts.get(0))
        .contains("Existing file (modify rather than replace if appropriate):\n" + FOO);
    assertThat(report).contains("**Coder attempts:** 2 / 3");
  }

  @Test
  void pipeline_bestAttemptIsCommitted_reworkSeesItsAttempt() {
    // 1 builds (REWORK, 2 blockers), 2 doesn't compile, 3 builds (REWORK, 3 blockers): 1 is best.
    when(verifier.verify(any(File.class)))
        .thenReturn(
            new Result(Status.PASSED, ""),
            new Result(Status.FAILED, "error: ';' expected"),
            new Result(Status.PASSED, ""));
    GenerateWithPlanTool t =
        tool(
            "APPROVED",
            n ->
                n == 1
                    ? "- a: BLOCKER\n- b: BLOCKER\nVERDICT: REWORK\nREQUIRED CHANGES:\n1. fix a"
                    : "- a: BLOCKER\n- b: BLOCKER\n- c: BLOCKER\nVERDICT: REWORK\n"
                        + "REQUIRED CHANGES:\n1. fix c",
            GenerateWithPlanToolTest::newThing);
    String report = t.generateWithPlan("demo:main:" + NEW_PATH, "Add NewThing");
    String branch = GitFixture.proposalBranch(report);
    assertThat(fx.serverFile(branch, NEW_PATH)).contains("int v = 1;");
    assertThat(fx.serverSubject(branch))
        .isEqualTo("Implement: Add NewThing [git-agent] [max-retries]");
    assertThat(report)
        .contains("**Coder attempts:** 3 / 3 (committed attempt 1, the best of them)")
        .contains("**Build check:** passed")
        .contains("```java\n");
    assertThat(coderPrompts.get(1))
        .contains("Your rejected attempt (start from it, changing what is required):\n")
        .contains("int v = 1;");
    assertThat(coderPrompts.get(0)).doesNotContain("Your rejected attempt");
  }

  @Test
  void fenceLanguage_byExtension() {
    assertThat(GenerateWithPlanTool.fenceLanguage("a/B.java")).isEqualTo("java");
    assertThat(GenerateWithPlanTool.fenceLanguage("x.kts")).isEqualTo("kotlin");
    assertThat(GenerateWithPlanTool.fenceLanguage("x.tsx")).isEqualTo("ts");
    assertThat(GenerateWithPlanTool.fenceLanguage("x.mjs")).isEqualTo("js");
    assertThat(GenerateWithPlanTool.fenceLanguage("x.py")).isEqualTo("python");
    assertThat(GenerateWithPlanTool.fenceLanguage("README.md")).isEqualTo("markdown");
    assertThat(GenerateWithPlanTool.fenceLanguage("x.json")).isEqualTo("json");
    assertThat(GenerateWithPlanTool.fenceLanguage("x.yml")).isEqualTo("yaml");
    assertThat(GenerateWithPlanTool.fenceLanguage("x.sh")).isEqualTo("sh");
    assertThat(GenerateWithPlanTool.fenceLanguage("build.gradle")).isEqualTo("groovy");
    assertThat(GenerateWithPlanTool.fenceLanguage("Makefile")).isEmpty();
  }

  @Test
  void attemptRanking() {
    GenerateWithPlanTool.AcceptanceResult rework =
        new GenerateWithPlanTool.AcceptanceResult(false, List.of(), List.of(), "");
    GenerateWithPlanTool.Attempt compiles =
        new GenerateWithPlanTool.Attempt(
            1, "", "", new Result(Status.FAILED, "", true), rework, "");
    GenerateWithPlanTool.Attempt broken =
        new GenerateWithPlanTool.Attempt(2, "", "", new Result(Status.FAILED, ""), rework, "");
    assertThat(compiles.atLeastAsGoodAs(broken)).isTrue();
    assertThat(broken.atLeastAsGoodAs(compiles)).isFalse();
  }

  @Test
  void pipeline_plannerSanityAndCoderSeeTheTargetAndRepoContext() {
    when(verifier.verify(any(File.class))).thenReturn(new Result(Status.PASSED, ""));
    GenerateWithPlanTool t =
        tool("APPROVED", n -> "VERDICT: ACCEPT", GenerateWithPlanToolTest::newThing);
    t.setRepoContext(
        new RepoContext(fx.git, fx.props) {
          @Override
          public String section(
              java.io.File tree, String repo, String query, java.util.Set<String> changing) {
            return "\n\nREPO-CONTEXT for " + repo + " / " + changing;
          }
        });
    t.generateWithPlan("demo:main:" + NEW_PATH, "Add NewThing");
    assertThat(plannerPrompts.get(0))
        .contains("Target file: " + NEW_PATH)
        .contains("REPO-CONTEXT for demo / [" + NEW_PATH + "]");
    assertThat(plannerPrompts.get(1)).contains("REPO-CONTEXT");
    assertThat(coderPrompts.get(0)).contains("REPO-CONTEXT");
  }

  @Test
  void pipeline_plannerAsksForAFileBeforePlanning() {
    when(verifier.verify(any(File.class))).thenReturn(new Result(Status.PASSED, ""));
    lookupAnswers.add("READ " + FOO_PATH);
    GenerateWithPlanTool t =
        tool("APPROVED", n -> "VERDICT: ACCEPT", GenerateWithPlanToolTest::newThing);
    fx.props.getContext().setRouterUrl("http://127.0.0.1:1"); // no code search
    t.setRepoContext(new RepoContext(fx.git, fx.props));
    t.generateWithPlan("demo:main:" + NEW_PATH, "Add NewThing like Foo");
    // Asked once, answered with Foo.java, then NONE.
    assertThat(lookupPrompts).hasSize(2);
    assertThat(lookupPrompts.get(0)).contains("Add NewThing like Foo").contains(NEW_PATH);
    assertThat(lookupPrompts.get(1)).contains("### " + FOO_PATH);
    assertThat(plannerPrompts.get(0))
        .contains("Files and code search results the planner asked for")
        .contains("### " + FOO_PATH);
    assertThat(coderPrompts.get(0)).contains("### " + FOO_PATH);
  }

  @Test
  void pipeline_noChange_returnsWithoutCommitting() {
    when(verifier.verify(any(File.class))).thenReturn(new Result(Status.PASSED, ""));
    GenerateWithPlanTool t = tool("APPROVED", n -> "VERDICT: ACCEPT", n -> FOO);
    String report = t.generateWithPlan("demo:main:" + FOO_PATH, "Nothing to do");
    assertThat(report)
        .startsWith("## Implementation: Nothing to do")
        .contains("nothing was committed")
        .contains(PLAN);
    assertThat(fx.serverBranches().strip()).isEqualTo("main");
    assertThat(fx.leftoverClones("generate-with-plan")).isZero();
  }

  @Test
  void pipeline_targetIsDirectory_throws() {
    GenerateWithPlanTool t = tool("APPROVED", n -> "", n -> "");
    assertThatThrownBy(() -> t.generateWithPlan("demo:main:src/main", "x"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("Target is a directory");
    assertThat(fx.leftoverClones("generate-with-plan")).isZero();
  }

  @Test
  void protectedPath_refused() {
    GenerateWithPlanTool t = tool("APPROVED", n -> "", n -> "");
    assertThatThrownBy(() -> t.generateWithPlan("demo:main:.forgejo/workflows/check.yml", "x"))
        .isInstanceOf(ProtectedPaths.RefusedException.class)
        .hasMessageStartingWith("generate_with_plan would change `.forgejo/workflows/check.yml`");
  }

  @Test
  void pipeline_blankDescription_throws() {
    GenerateWithPlanTool t = tool("APPROVED", n -> "", n -> "");
    assertThatThrownBy(() -> t.generateWithPlan("demo:main:" + FOO_PATH, ""))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("description is required");
    assertThatThrownBy(() -> t.generateWithPlan("demo:main:" + FOO_PATH, null))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void fenceLanguage_edgeCases() {
    assertThat(GenerateWithPlanTool.fenceLanguage("src/A.JAVA")).isEqualTo("java");
    assertThat(GenerateWithPlanTool.fenceLanguage(".java")).isEqualTo("java");
    assertThat(GenerateWithPlanTool.fenceLanguage("Makefile")).isEmpty();
    assertThat(GenerateWithPlanTool.fenceLanguage("build.gradle")).isEqualTo("groovy");
  }

  @Test
  void parseAcceptanceResponse_requiredChangesAtTheStart() {
    assertThat(GenerateWithPlanTool.parseAcceptanceResponse("REQUIRED CHANGES: fix x").feedback())
        .isEqualTo("fix x");
    assertThat(
            GenerateWithPlanTool.parseAcceptanceResponse("VERDICT: ACCEPT\nVERDICT: REWORK")
                .accepted())
        .isFalse();
  }

  @Test
  void attempt_sameRankAndBlockersCountsAsGoodAs() {
    BuildVerifier.Result passed = new BuildVerifier.Result(BuildVerifier.Status.PASSED, "", false);
    BuildVerifier.Result failed = new BuildVerifier.Result(BuildVerifier.Status.FAILED, "", false);
    BuildVerifier.Result checkFailed =
        new BuildVerifier.Result(BuildVerifier.Status.FAILED, "", true);
    AcceptanceResult one = new AcceptanceResult(false, List.of("b"), List.of(), "");
    AcceptanceResult two = new AcceptanceResult(false, List.of("b", "c"), List.of(), "");
    AcceptanceResult ok = new AcceptanceResult(true, List.of(), List.of(), "");
    var a = new GenerateWithPlanTool.Attempt(1, "", "", passed, one, "");
    var b = new GenerateWithPlanTool.Attempt(2, "", "", passed, one, "");
    var worse = new GenerateWithPlanTool.Attempt(3, "", "", passed, two, "");
    assertThat(b.atLeastAsGoodAs(a)).isTrue();
    assertThat(worse.atLeastAsGoodAs(a)).isFalse();
    assertThat(a.atLeastAsGoodAs(worse)).isTrue();
    assertThat(new GenerateWithPlanTool.Attempt(4, "", "", failed, ok, "").rank()).isEqualTo(3);
    assertThat(a.rank()).isEqualTo(2);
    assertThat(new GenerateWithPlanTool.Attempt(5, "", "", checkFailed, one, "").rank())
        .isEqualTo(1);
    assertThat(new GenerateWithPlanTool.Attempt(6, "", "", failed, one, "").rank()).isZero();
  }
}

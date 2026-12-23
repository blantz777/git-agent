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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import dev.langchain4j.model.ollama.OllamaChatModel;
import java.io.File;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.IntFunction;
import net.blantz.gitagent.GitFixture;
import net.blantz.gitagent.tools.BuildVerifier.Result;
import net.blantz.gitagent.tools.BuildVerifier.Status;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;

class GenerateWithPlanToolEdgeTest {

  static final String NEW_PATH = "src/main/java/com/example/NewThing.java";

  @TempDir Path tmp;

  final List<String> coderPrompts = new CopyOnWriteArrayList<>();
  final BuildVerifier verifier = mock(BuildVerifier.class);
  GitFixture fx;
  int acceptances;

  private GenerateWithPlanTool tool(IntFunction<String> acceptance, IntFunction<String> coder) {
    fx = GitFixture.create(tmp);
    when(verifier.verify(any(File.class))).thenReturn(new Result(Status.PASSED, ""));
    OllamaChatModel planner =
        GitFixture.model(
            p -> {
              if (p.contains("Don't plan yet")) {
                return "NONE";
              }
              if (p.contains("completeness check")) {
                return "APPROVED";
              }
              if (p.contains("You are an acceptance agent")) {
                acceptances++;
                return acceptance.apply(acceptances);
              }
              return "1. Do it";
            });
    OllamaChatModel coderModel =
        GitFixture.model(
            p -> {
              coderPrompts.add(p);
              return coder.apply(coderPrompts.size());
            });
    fx.props.setCriticsGate(true); // these tests are about the rework loop
    return new GenerateWithPlanTool(
        fx.workspace,
        fx.git,
        planner,
        coderModel,
        GitFixture.model("ok"),
        GitFixture.model("ok"),
        verifier,
        fx.props);
  }

  @Test
  void fenceLanguage_aFileNamedLikeAnExtensionHasNone() {
    assertThat(GenerateWithPlanTool.fenceLanguage("java")).isEmpty();
    assertThat(GenerateWithPlanTool.fenceLanguage("src/json")).isEmpty();
  }

  @Test
  void parseAcceptanceResponse_noVerdictIsNotAccepted() {
    assertThat(GenerateWithPlanTool.parseAcceptanceResponse("1. PLAN COVERAGE: fine").accepted())
        .isFalse();
    assertThat(GenerateWithPlanTool.parseAcceptanceResponse("verdict: accept").accepted()).isTrue();
  }

  @Test
  void acceptedFirstTime_noBestNoteNoSuggestionsNoBlockers() {
    GenerateWithPlanTool t =
        tool(
            n -> "VERDICT: ACCEPT",
            n -> "```java\npackage com.example;\n\npublic class NewThing {}\n```");
    String report = t.generateWithPlan("demo:main:" + NEW_PATH, "Add NewThing");
    assertThat(report)
        .contains("**Coder attempts:** 1 / 3\n")
        .doesNotContain("committed attempt")
        .doesNotContain("### Suggestions")
        .doesNotContain("### Blockers");
  }

  private static String sized(int length) {
    String head = "package com.example;\n\npublic class NewThing {}\n// ";
    return head + "x".repeat(length - head.length() - 1) + "\n";
  }

  private String reworkPromptFor(String firstAttempt) {
    GenerateWithPlanTool t =
        tool(
            n -> n == 1 ? "VERDICT: REWORK\nREQUIRED CHANGES:\n1. more" : "VERDICT: ACCEPT",
            n ->
                "```java\n"
                    + (n == 1
                        ? firstAttempt
                        : "package com.example;\n\npublic class NewThing { int v; }\n")
                    + "```");
    t.generateWithPlan("demo:main:" + NEW_PATH, "Add NewThing");
    assertThat(coderPrompts).hasSize(2);
    return coderPrompts.get(1);
  }

  @Test
  void rework_previousAttemptOfTheLimitIsShownWhole() {
    String first = sized(GenerateWithPlanTool.MAX_PREVIOUS_CHARS);
    assertThat(first).hasSize(GenerateWithPlanTool.MAX_PREVIOUS_CHARS);
    String prompt = reworkPromptFor(first);
    assertThat(prompt).contains(first).doesNotContain("[… cut]");
  }

  @Test
  void rework_longerPreviousAttemptIsCut() {
    String first = sized(GenerateWithPlanTool.MAX_PREVIOUS_CHARS + 1);
    String prompt = reworkPromptFor(first);
    assertThat(prompt)
        .contains(first.substring(0, GenerateWithPlanTool.MAX_PREVIOUS_CHARS) + "\n[… cut]");
  }

  private static String edit(String from, String to) {
    return "<<<<<<< SEARCH\n    return "
        + from
        + ";\n=======\n    return "
        + to
        + ";\n>>>>>>> REPLACE\n";
  }

  @Test
  void editBlocks_reworkWithRequiredChangesEditsTheRejectedAttempt() {
    GenerateWithPlanTool t =
        tool(
            n -> n == 1 ? "VERDICT: REWORK\nREQUIRED CHANGES:\n1. twelve" : "VERDICT: ACCEPT",
            n -> n == 1 ? edit("1", "11") : edit("11", "12"));
    fx.props.setEditMinLines(1);
    String report = t.generateWithPlan("demo:main:" + FOO_PATH, "Change one()");
    String branch = GitFixture.proposalBranch(report);
    assertThat(fx.serverFile(branch, FOO_PATH)).isEqualTo(FOO.replace("return 1;", "return 12;"));
  }

  @Test
  void editBlocks_reworkWithoutRequiredChangesEditsTheExistingFile() {
    GenerateWithPlanTool t =
        tool(
            n -> n == 1 ? "- x: BLOCKER\nVERDICT: REWORK" : "VERDICT: ACCEPT",
            n -> n == 1 ? edit("1", "11") : edit("1", "13"));
    fx.props.setEditMinLines(1);
    String report = t.generateWithPlan("demo:main:" + FOO_PATH, "Change one()");
    String branch = GitFixture.proposalBranch(report);
    assertThat(fx.serverFile(branch, FOO_PATH)).isEqualTo(FOO.replace("return 1;", "return 13;"));
    assertThat(coderPrompts.get(1)).doesNotContain("Your rejected attempt");
  }

  @Test
  void rework_blankPreviousAttemptIsNotShown() {
    String prompt = reworkPromptFor("");
    assertThat(prompt)
        .doesNotContain("Your rejected attempt")
        .contains("Previous attempt was rejected. Required changes:\n1. more");
  }

  @Test
  void rework_aFileTheBuildRemovedIsShownAsTheCoderWroteIt() {
    GenerateWithPlanTool t =
        tool(
            n -> n == 1 ? "VERDICT: REWORK\nREQUIRED CHANGES:\n1. more" : "VERDICT: ACCEPT",
            n -> "```java\npackage com.example;\n\npublic class Foo { int marker" + n + "; }\n```");
    when(verifier.verify(any(File.class)))
        .thenAnswer(
            inv -> {
              java.nio.file.Files.delete(new File(inv.<File>getArgument(0), FOO_PATH).toPath());
              return new Result(Status.PASSED, "");
            });
    t.generateWithPlan("demo:main:" + FOO_PATH, "Change Foo");
    assertThat(coderPrompts).hasSize(2);
    assertThat(coderPrompts.get(1))
        .contains("Your rejected attempt")
        .contains("public class Foo { int marker1; }");
  }

  @Test
  void theLastAttemptCommittedIsNotAnnouncedAsTheBestOfSeveral() {
    Logger logger = (Logger) LoggerFactory.getLogger(GenerateWithPlanTool.class);
    ListAppender<ILoggingEvent> appender = new ListAppender<>();
    appender.start();
    logger.addAppender(appender);
    try {
      GenerateWithPlanTool t =
          tool(
              n -> n == 1 ? "VERDICT: REWORK\nREQUIRED CHANGES:\n1. more" : "VERDICT: ACCEPT",
              n ->
                  "```java\npackage com.example;\n\npublic class NewThing { int v"
                      + n
                      + "; }\n```");
      t.generateWithPlan("demo:main:" + NEW_PATH, "Add NewThing");
    } finally {
      logger.detachAppender(appender);
    }
    assertThat(appender.list)
        .noneMatch(e -> e.getFormattedMessage().startsWith("GenerateWithPlanTool: committing"));
  }
}

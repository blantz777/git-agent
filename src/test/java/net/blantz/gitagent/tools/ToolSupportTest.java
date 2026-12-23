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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.ollama.OllamaChatModel;
import dev.langchain4j.model.output.FinishReason;
import java.io.File;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import net.blantz.gitagent.GitFixture;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ToolSupportTest {

  @TempDir Path tmp;

  @Test
  void chat_nullText_returnsEmpty() {
    OllamaChatModel model = mock(OllamaChatModel.class);
    ChatResponse resp = mock(ChatResponse.class);
    AiMessage ai = mock(AiMessage.class);
    when(resp.aiMessage()).thenReturn(ai);
    when(ai.text()).thenReturn(null);
    when(model.chat(any(UserMessage.class))).thenReturn(resp);
    assertThat(ToolSupport.chat(model, "p")).isEmpty();
  }

  @Test
  void aCutOffAnswerIsContinuedAndTheHalvesJoined() {
    OllamaChatModel model = mock(OllamaChatModel.class);
    when(model.chat(any(UserMessage.class)))
        .thenReturn(
            ChatResponse.builder()
                .aiMessage(AiMessage.from("The plan: step one, "))
                .finishReason(FinishReason.LENGTH)
                .build());
    when(model.chat(any(UserMessage.class), any(AiMessage.class), any(UserMessage.class)))
        .thenReturn(
            ChatResponse.builder()
                .aiMessage(AiMessage.from("step two."))
                .finishReason(FinishReason.STOP)
                .build());

    assertThat(ToolSupport.chat(model, "make a plan")).isEqualTo("The plan: step one, step two.");

    org.mockito.ArgumentCaptor<dev.langchain4j.data.message.ChatMessage> sent =
        org.mockito.ArgumentCaptor.forClass(dev.langchain4j.data.message.ChatMessage.class);
    org.mockito.Mockito.verify(model).chat(sent.capture(), sent.capture(), sent.capture());
    assertThat(sent.getAllValues().get(0)).isEqualTo(UserMessage.from("make a plan"));
    assertThat(sent.getAllValues().get(1)).isEqualTo(AiMessage.from("The plan: step one, "));
    assertThat(((UserMessage) sent.getAllValues().get(2)).singleText()).contains("cut off");
  }

  @Test
  void anAnswerStillCutOffAfterTheContinuationsIsNotUsed() {
    OllamaChatModel model = mock(OllamaChatModel.class);
    ChatResponse cut =
        ChatResponse.builder()
            .aiMessage(AiMessage.from("more "))
            .finishReason(FinishReason.LENGTH)
            .build();
    when(model.chat(any(UserMessage.class))).thenReturn(cut);
    when(model.chat(any(UserMessage.class), any(AiMessage.class), any(UserMessage.class)))
        .thenReturn(cut);

    assertThatThrownBy(() -> ToolSupport.chatProse(model, "p"))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("still cut off")
        .hasMessageContaining(ToolSupport.MAX_CONTINUATIONS + " continuations");
    org.mockito.Mockito.verify(model, org.mockito.Mockito.times(ToolSupport.MAX_CONTINUATIONS))
        .chat(any(UserMessage.class), any(AiMessage.class), any(UserMessage.class));
  }

  @Test
  void chatProseAndCode_clean() {
    OllamaChatModel model = GitFixture.model("<think>r</think>\n```java\nclass A {}\n```\n");
    assertThat(ToolSupport.chat(model, "p")).startsWith("<think>");
    assertThat(ToolSupport.chatProse(model, "p")).isEqualTo("```java\nclass A {}\n```");
    assertThat(ToolSupport.chatCode(model, "p")).isEqualTo("class A {}\n");
  }

  @Test
  void chatFile_completeAnswer_cleaned() {
    OllamaChatModel model = GitFixture.model("<think>r</think>\n```java\nclass A {}\n```\n");
    assertThat(ToolSupport.chatFile(model, "p", "A.java")).isEqualTo("class A {}\n");
  }

  @Test
  void chatFile_nullText_empty() {
    OllamaChatModel model = mock(OllamaChatModel.class);
    ChatResponse resp = mock(ChatResponse.class);
    AiMessage ai = mock(AiMessage.class);
    when(resp.aiMessage()).thenReturn(ai);
    when(model.chat(any(UserMessage.class))).thenReturn(resp);
    assertThat(ToolSupport.chatFile(model, "p", "A.java")).isEmpty();
  }

  @Test
  void chatFile_cutOff_refused() {
    OllamaChatModel model = GitFixture.truncatedModel("class A {\n  void half(");
    assertThatThrownBy(() -> ToolSupport.chatFile(model, "p", "src/A.java"))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("src/A.java")
        .hasMessageContaining("cut off")
        .hasMessageContaining("nothing was written");
  }

  @Test
  void commitArgs_shortOneLine_subjectOnly() {
    assertThat(ToolSupport.commitArgs("Fix: ", " fix it \n", " [git-agent]"))
        .containsExactly("commit", "-m", "Fix: fix it [git-agent]");
  }

  @Test
  void commitArgs_longOrManyLines_firstLineCutAndBody() {
    String many = "Fix the null\n\nIt happens when the list is empty.";
    assertThat(ToolSupport.commitArgs("Fix: ", many, " [git-agent]"))
        .containsExactly("commit", "-m", "Fix: Fix the null [git-agent]", "-m", many);
    String longLine = "word ".repeat(30).strip();
    String[] args = ToolSupport.commitArgs("Implement: ", longLine, " [git-agent]");
    assertThat(args[2])
        .startsWith("Implement: word")
        .endsWith("… [git-agent]")
        .hasSize("Implement: ".length() + ToolSupport.SUBJECT_MAX + " [git-agent]".length());
    assertThat(args[4]).isEqualTo(longLine);
  }

  @Test
  void critics_runBoth() {
    String[] r =
        ToolSupport.critics(
            GitFixture.model(p -> "one:" + p), "a", GitFixture.model(p -> "two:" + p), "b");
    assertThat(r).containsExactly("one:a", "two:b");
  }

  @Test
  void critics_failure_wrapped() {
    OllamaChatModel bad = mock(OllamaChatModel.class);
    when(bad.chat(any(UserMessage.class))).thenThrow(new RuntimeException("context too long"));
    assertThatThrownBy(() -> ToolSupport.critics(GitFixture.model("ok"), "a", bad, "b"))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("Critic review failed")
        .hasMessageContaining("context too long");
  }

  @Test
  void critics_interrupted() {
    OllamaChatModel slow =
        GitFixture.model(
            p -> {
              try {
                Thread.sleep(2000);
              } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
              }
              return "late";
            });
    Thread.currentThread().interrupt();
    try {
      assertThatThrownBy(() -> ToolSupport.critics(slow, "a", slow, "b"))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("interrupted");
      assertThat(Thread.currentThread().isInterrupted()).isTrue();
    } finally {
      Thread.interrupted();
    }
  }

  @Test
  void readWrite_roundTrip_createsParents() {
    File f = tmp.resolve("a/b/c.txt").toFile();
    ToolSupport.write(f, "hello", "a/b/c.txt");
    assertThat(ToolSupport.read(f, "a/b/c.txt")).isEqualTo("hello");
  }

  @Test
  void read_missing_throws() {
    assertThatThrownBy(() -> ToolSupport.read(tmp.resolve("nope").toFile(), "nope"))
        .isInstanceOf(UncheckedIOException.class)
        .hasMessage("Failed to read nope");
  }

  @Test
  void write_parentIsFile_throws() throws Exception {
    Files.writeString(tmp.resolve("file"), "x");
    assertThatThrownBy(
            () -> ToolSupport.write(tmp.resolve("file/x.txt").toFile(), "y", "file/x.txt"))
        .isInstanceOf(UncheckedIOException.class)
        .hasMessage("Failed to write file/x.txt");
  }

  @Test
  void acceptDiscard_andDiffBlock() {
    assertThat(ToolSupport.acceptDiscard("git-agent/x"))
        .contains("git merge origin/git-agent/x")
        .contains("git push origin --delete git-agent/x");
    assertThat(ToolSupport.diffBlock("\n+a\n+b\n+c\n", 2, "here"))
        .isEqualTo("```diff\n+a\n+b\n… (1 more lines — see here)\n```");
  }

  // ── changeFile (git-agent#16) ─────────────────────────────────────────────

  private static final String LONG =
      "class A {\n" + "  int x = 0;\n".repeat(10) + "  int target = 1;\n" + "}\n";

  @Test
  void changeFile_shortOrNewFile_wholeRewrite() {
    OllamaChatModel model = GitFixture.model("class A { int y; }\n");
    assertThat(ToolSupport.changeFile(model, "p", "A.java", "class A {}\n", 5))
        .isEqualTo("class A { int y; }\n");
    assertThat(ToolSupport.changeFile(model, "p", "A.java", null, 5))
        .isEqualTo("class A { int y; }\n");
    assertThat(ToolSupport.changeFile(model, "p", "A.java", LONG, 0))
        .isEqualTo("class A { int y; }\n");
  }

  @Test
  void changeFile_longFile_editBlocksApplied() {
    java.util.List<String> prompts = new java.util.ArrayList<>();
    OllamaChatModel model =
        GitFixture.model(
            p -> {
              prompts.add(p);
              return "<think>x</think>\n<<<<<<< SEARCH\n  int target = 1;\n=======\n"
                  + "  int target = 2;\n>>>>>>> REPLACE\n";
            });
    String out = ToolSupport.changeFile(model, "fix it", "A.java", LONG, 5);
    assertThat(out).contains("int target = 2;").doesNotContain("int target = 1;");
    assertThat(prompts.get(0))
        .startsWith("fix it")
        .contains("A.java has 13 lines, too long to write out whole")
        .contains("<<<<<<< SEARCH");
  }

  @Test
  void changeFile_someEditsSkipped_keepsTheRest() {
    OllamaChatModel model =
        GitFixture.model(
            "<<<<<<< SEARCH\n  int target = 1;\n=======\n  int target = 3;\n>>>>>>> REPLACE\n"
                + "<<<<<<< SEARCH\n  not in the file\n=======\n  x\n>>>>>>> REPLACE\n");
    assertThat(ToolSupport.changeFile(model, "p", "A.java", LONG, 5)).contains("int target = 3;");
  }

  @Test
  void changeFile_noUsableEdits_refused() {
    assertThatThrownBy(
            () -> ToolSupport.changeFile(GitFixture.model("class A {}"), "p", "A.java", LONG, 5))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("no edit blocks for A.java (13 lines)");
    OllamaChatModel wrong =
        GitFixture.model("<<<<<<< SEARCH\n  nowhere\n=======\n  x\n>>>>>>> REPLACE\n");
    assertThatThrownBy(() -> ToolSupport.changeFile(wrong, "p", "A.java", LONG, 5))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("None of the coder's edits to A.java could be applied");
    assertThatThrownBy(
            () -> ToolSupport.changeFile(GitFixture.truncatedModel("<<<"), "p", "A.java", LONG, 5))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("cut off");
    OllamaChatModel nullText = mock(OllamaChatModel.class);
    ChatResponse resp = mock(ChatResponse.class);
    when(resp.aiMessage()).thenReturn(mock(AiMessage.class));
    when(nullText.chat(any(UserMessage.class))).thenReturn(resp);
    assertThatThrownBy(() -> ToolSupport.changeFile(nullText, "p", "A.java", LONG, 5))
        .hasMessageContaining("no edit blocks");
  }

  @Test
  void commitArgs_aSubjectOfExactlyTheLimitIsKept() {
    String exact = "x".repeat(ToolSupport.SUBJECT_MAX);
    assertThat(ToolSupport.commitArgs("", exact, "")).containsExactly("commit", "-m", exact);
  }

  private static final String RETARGET =
      "<<<<<<< SEARCH\n  int target = 1;\n=======\n  int target = 2;\n>>>>>>> REPLACE\n";

  @Test
  void changeFile_aFileOfExactlyTheMinimumLinesIsEditedNotRewritten() {
    // LONG has 13 lines: at the minimum it takes edit blocks, one line under it a whole rewrite.
    String edited = ToolSupport.changeFile(GitFixture.model(RETARGET), "p", "A.java", LONG, 13);
    assertThat(edited).isEqualTo(LONG.replace("target = 1", "target = 2"));
    assertThat(ToolSupport.changeFile(GitFixture.model("class B {}\n"), "p", "A.java", LONG, 14))
        .isEqualTo("class B {}\n");
  }

  @Test
  void changeFile_editsThatChangeNothingAreAppliedNotRefused() {
    String same =
        "<<<<<<< SEARCH\n  int target = 1;\n=======\n  int target = 1;\n>>>>>>> REPLACE\n";
    assertThat(ToolSupport.changeFile(GitFixture.model(same), "p", "A.java", LONG, 5))
        .isEqualTo(LONG);
  }

  @Test
  void chatFile_noTextIsAnEmptyFile() {
    OllamaChatModel model = mock(OllamaChatModel.class);
    ChatResponse resp = mock(ChatResponse.class);
    when(resp.aiMessage()).thenReturn(mock(AiMessage.class));
    when(model.chat(any(UserMessage.class))).thenReturn(resp);
    assertThat(ToolSupport.chatFile(model, "p", "A.java")).isEmpty();
  }
}

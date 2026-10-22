package com.lantz.gitagent.util;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class LlmTextTest {

  // ── prose: think-block stripping ─────────────────────────────────────────

  @Test
  void prose_null_returnsEmpty() {
    assertThat(LlmText.prose(null)).isEmpty();
  }

  @Test
  void prose_closedThinkBlock_isRemoved() {
    assertThat(LlmText.prose("<think>reasoning\nmore</think>\n\nAPPROVED  ")).isEqualTo("APPROVED");
  }

  @Test
  void prose_closedThinkBlock_caseInsensitive() {
    assertThat(LlmText.prose("<THINK>x</THINK>answer")).isEqualTo("answer");
  }

  @Test
  void prose_missingOpeningTag_dropsEverythingBeforeClose() {
    assertThat(LlmText.prose("reasoning without open tag</think>\nanswer")).isEqualTo("answer");
  }

  @Test
  void prose_unterminatedBlock_dropsEverythingAfterOpen() {
    assertThat(LlmText.prose("answer first\n<think>truncated reasoning")).isEqualTo("answer first");
  }

  @Test
  void prose_noThinkBlock_isStripped() {
    assertThat(LlmText.prose("  plain text \n")).isEqualTo("plain text");
  }

  // ── code: fence unwrapping ──────────────────────────────────────────────

  @Test
  void code_null_returnsEmpty() {
    assertThat(LlmText.code(null)).isEmpty();
  }

  @Test
  void code_blankAfterCleaning_returnsEmpty() {
    assertThat(LlmText.code("<think>only reasoning</think>   ")).isEmpty();
  }

  @Test
  void code_noFences_returnsBodyWithSingleTrailingNewline() {
    assertThat(LlmText.code("class A {}\n\n\n")).isEqualTo("class A {}\n");
  }

  @Test
  void code_singleFencedBlockWithProseAround_returnsBlockBody() {
    String raw =
        "<think>plan</think>Here is the file:\n```java\nclass A {\n}\n```\nHope this helps!";
    assertThat(LlmText.code(raw)).isEqualTo("class A {\n}\n");
  }

  @Test
  void code_multipleBlocks_picksLargest() {
    String raw = "```\nsmall\n```\ntext\n```java\nline1\nline2\nline3\n```\n```sh\nx\ny\n```\n";
    assertThat(LlmText.code(raw)).isEqualTo("line1\nline2\nline3\n");
  }

  @Test
  void code_multipleBlocks_firstLargestWinsTies() {
    assertThat(LlmText.code("```\na\n```\n```\nb\n```")).isEqualTo("a\n");
  }

  @Test
  void code_unclosedOpeningFence_dropsFenceLine() {
    assertThat(LlmText.code("```java\nclass A {}\n// truncated"))
        .isEqualTo("class A {}\n// truncated\n");
  }

  @Test
  void code_unclosedFenceNotOnFirstLine_isKept() {
    assertThat(LlmText.code("class A {}\n```")).isEqualTo("class A {}\n```\n");
  }

  @Test
  void code_fenceWithLanguageAndIndent_isRecognised() {
    assertThat(LlmText.code("  ```c++  \nint x;\n  ```")).isEqualTo("int x;\n");
  }

  // ── truncateLines ───────────────────────────────────────────────────────

  @Test
  void truncateLines_disabledWhenMaxNotPositive() {
    assertThat(LlmText.truncateLines("a\nb\nc", 0, "x")).isEqualTo("a\nb\nc");
    assertThat(LlmText.truncateLines("a\nb\nc", -1, "x")).isEqualTo("a\nb\nc");
  }

  @Test
  void truncateLines_underLimit_unchanged() {
    assertThat(LlmText.truncateLines("a\nb", 2, "x")).isEqualTo("a\nb");
  }

  @Test
  void truncateLines_overLimit_addsNote() {
    assertThat(LlmText.truncateLines("a\nb\nc\nd", 2, "the branch"))
        .isEqualTo("a\nb\n… (2 more lines — see the branch)");
  }
}

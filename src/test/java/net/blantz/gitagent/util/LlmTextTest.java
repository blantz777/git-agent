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
package net.blantz.gitagent.util;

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

  @Test
  void codeJoined_joinsSameLanguageBlocks_dropsOthers_fallsBackForOne() {
    String split =
        "Here:\n```ts\nimport { useState } from 'react';\n```\nand the rest:\n```ts\n"
            + "export function f() {\n  return useState(0);\n}\n```\n```bash\nnpm test\n```\n";
    assertThat(LlmText.codeJoined(split))
        .isEqualTo(
            "import { useState } from 'react';\n\nexport function f() {\n  return useState(0);\n}\n");
    assertThat(LlmText.codeJoined("```java\nclass A {}\n```")).isEqualTo("class A {}\n");
    assertThat(LlmText.codeJoined("plain text")).isEqualTo("plain text\n");
    assertThat(LlmText.codeJoined("```\na\n```\n```\nbb\nbb\n```")).isEqualTo("a\n\nbb\nbb\n");
    assertThat(LlmText.codeJoined("```ts\n```\n```ts\n```")).isEmpty();
  }

  @Test
  void codeJoined_putsImportOnlyBlocksFirst() {
    String run5 =
        "```java\npackage p;\n\nclass A { BigDecimal b; }\n```\nAdd:\n"
            + "```java\nimport java.math.BigDecimal;\n\n```\n";
    assertThat(LlmText.codeJoined(run5))
        .isEqualTo("package p;\n\nimport java.math.BigDecimal;\n\nclass A { BigDecimal b; }\n");
    String py = "```python\nx = 1\n```\n```python\nfrom os import path\n```";
    assertThat(LlmText.codeJoined(py)).isEqualTo("from os import path\n\nx = 1\n");
  }

  @Test
  void code_toolCallMarkup_isRemoved() {
    String raw =
        "<invoke name=\"write\">\n<parameter name=\"content\">{\n  \"a\": 1\n}\n</parameter>\n"
            + "</invoke>\n";
    assertThat(LlmText.code(raw)).isEqualTo("{\n  \"a\": 1\n}\n");
    assertThat(LlmText.code("{\"a\": 1}\n  </parameter>  \n</function_calls>"))
        .isEqualTo("{\"a\": 1}\n");
    assertThat(LlmText.code("<div>parameter</div>\n")).isEqualTo("<div>parameter</div>\n");
  }

  @Test
  void prose_tagsAtTheVeryStart() {
    assertThat(LlmText.prose("</think>answer")).isEqualTo("answer");
    assertThat(LlmText.prose("<think>truncated")).isEmpty();
  }

  @Test
  void code_aLaterLargerBlockWins() {
    assertThat(LlmText.code("text\ntext\ntext\ntext\n```\na\n```\n```\nb\nc\nd\n```"))
        .isEqualTo("b\nc\nd\n");
  }

  @Test
  void codeJoined_bodiesOnlyKeepTheirLayout() {
    assertThat(
            LlmText.codeJoined("```java\npackage p;\n\nclass A {}\n```\n```java\nclass B {}\n```"))
        .isEqualTo("package p;\n\nclass A {}\n\nclass B {}\n");
    // An empty block is no import block.
    assertThat(LlmText.codeJoined("```java\npackage p;\n\nclass A {}\n```\n```java\n\n```"))
        .isEqualTo("package p;\n\nclass A {}\n");
    // Blank lines around a block's code go.
    assertThat(LlmText.codeJoined("```ts\nconst a = 1;\n```\n```ts\n\n\nconst b = 2;\n```"))
        .isEqualTo("const a = 1;\n\nconst b = 2;\n");
  }

  @Test
  void codeJoined_importsAfterALonePackageLine() {
    assertThat(LlmText.codeJoined("```java\npackage p;\n```\n```java\nimport a.B;\n```"))
        .isEqualTo("package p;\n\nimport a.B;\n");
    // An import block with a blank line inside is still imports only.
    assertThat(LlmText.codeJoined("```java\nclass A {}\n```\n```java\nimport a;\n\nimport b;\n```"))
        .isEqualTo("import a;\n\nimport b;\n\nclass A {}\n");
  }

  @Test
  void codeJoined_languageIgnoresCase() {
    assertThat(
            LlmText.codeJoined("```ts\nconst a = 1;\nconst c = 3;\n```\n```TS\nconst b = 2;\n```"))
        .isEqualTo("const a = 1;\nconst c = 3;\n\nconst b = 2;\n");
  }

  @Test
  void codeJoined_onlyImportBlocks_joinedWithOneBlankLine() {
    assertThat(LlmText.codeJoined("```java\nimport a;\n```\n```java\nimport b;\n```"))
        .isEqualTo("import a;\n\nimport b;\n");
  }
}

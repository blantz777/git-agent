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

import java.util.Arrays;
import java.util.List;
import net.blantz.gitagent.tools.EditBlocks.Edit;
import net.blantz.gitagent.tools.EditBlocks.Result;
import org.junit.jupiter.api.Test;

class EditBlocksTest {

  private static String block(String search, String replace) {
    return "<<<<<<< SEARCH\n" + search + "\n=======\n" + replace + "\n>>>>>>> REPLACE\n";
  }

  // --- parse ---

  @Test
  void parsesSingleBlock() {
    assertThat(EditBlocks.parse(block("a\nb", "c"))).containsExactly(new Edit("a\nb", "c"));
  }

  @Test
  void parsesMultipleBlocksWithFencesAndProse() {
    String answer =
        "Here is the fix:\n```java\n"
            + block("x", "y")
            + "```\nAnd another one:\n```\n"
            + block("p\nq", "r\ns")
            + "```\nDone.";
    assertThat(EditBlocks.parse(answer))
        .containsExactly(new Edit("x", "y"), new Edit("p\nq", "r\ns"));
  }

  @Test
  void parsesCrlfAndMarkerVariants() {
    String answer =
        "  <<<<< SEARCH  \r\nold\r\n=========\r\nnew\r\n\t>>>>>>>>> REPLACE\r\n"
            + "<<<<<<<<<SEARCH\r\na\r\n  =====  \r\nb\r\n>>>>>REPLACE";
    assertThat(EditBlocks.parse(answer))
        .containsExactly(new Edit("old", "new"), new Edit("a", "b"));
  }

  @Test
  void parsesMarkersWithSpacesBetweenTheCharacters() {
    // Run 95: the repair coder spaced its markers out, and no block was read.
    String answer = "< < < < < < SEARCH\nold\n= = = = = = =\nnew\n> > > > > > > REPLACE\n";
    assertThat(EditBlocks.parse(answer)).containsExactly(new Edit("old", "new"));
    assertThat(EditBlocks.parse("< < < < SEARCH\na\n=======\nb\n>>>>>>> REPLACE")).isEmpty();
  }

  @Test
  void ignoresMarkersWithTooFewOrTooManyCharacters() {
    assertThat(EditBlocks.parse("<<<< SEARCH\na\n=======\nb\n>>>>>>> REPLACE")).isEmpty();
    assertThat(EditBlocks.parse("<<<<<<<<<< SEARCH\na\n=======\nb\n>>>>>>> REPLACE")).isEmpty();
  }

  @Test
  void ignoresIncompleteBlocks() {
    assertThat(EditBlocks.parse("<<<<<<< SEARCH\na\nb\n")).isEmpty();
    assertThat(EditBlocks.parse("<<<<<<< SEARCH\na\n=======\nb\n")).isEmpty();
    // A block restarted before it was finished: only the complete one counts.
    assertThat(EditBlocks.parse("<<<<<<< SEARCH\na\n" + block("c", "d")))
        .containsExactly(new Edit("c", "d"));
    assertThat(EditBlocks.parse("<<<<<<< SEARCH\na\n=======\nb\n" + block("c", "d")))
        .containsExactly(new Edit("c", "d"));
  }

  @Test
  void strayMarkersOutsideBlocksAreProse() {
    assertThat(EditBlocks.parse("=======\n>>>>>>> REPLACE\n" + block("a", "b")))
        .containsExactly(new Edit("a", "b"));
  }

  @Test
  void parsesEmptySearchAndEmptyReplace() {
    assertThat(EditBlocks.parse("<<<<<<< SEARCH\n=======\nadded\n>>>>>>> REPLACE"))
        .containsExactly(new Edit("", "added"));
    assertThat(EditBlocks.parse("<<<<<<< SEARCH\ngone\n=======\n>>>>>>> REPLACE"))
        .containsExactly(new Edit("gone", ""));
  }

  @Test
  void parseOfNullBlankOrNoBlocksIsEmpty() {
    assertThat(EditBlocks.parse(null)).isEmpty();
    assertThat(EditBlocks.parse("  \n ")).isEmpty();
    assertThat(EditBlocks.parse("just some prose")).isEmpty();
  }

  @Test
  void editNormalizesNulls() {
    assertThat(new Edit(null, null)).isEqualTo(new Edit("", ""));
  }

  // --- apply ---

  @Test
  void appliesExactMatch() {
    Result r = EditBlocks.apply("a\nb\nc\n", List.of(new Edit("b", "B1\nB2")));
    assertThat(r.ok()).isTrue();
    assertThat(r.content()).isEqualTo("a\nB1\nB2\nc\n");
  }

  @Test
  void appliesEditsInOrderToEvolvingContent() {
    Result r =
        EditBlocks.apply("one\ntwo\n", List.of(new Edit("one", "uno"), new Edit("uno", "1")));
    assertThat(r.ok()).isTrue();
    assertThat(r.content()).isEqualTo("1\ntwo\n");
  }

  @Test
  void exactDeleteRemovesTheLine() {
    Result r = EditBlocks.apply("a\nb\nc\n", List.of(new Edit("b", "")));
    assertThat(r.content()).isEqualTo("a\nc\n");
    Result last = EditBlocks.apply("a\nb", List.of(new Edit("b", "")));
    // The file had no final newline, so it doesn't gain one.
    assertThat(last.content()).isEqualTo("a");
  }

  @Test
  void matchesIgnoringIndentationAndReindents() {
    String content = "class A {\n    void f() {\n        x();\n    }\n}\n";
    // The model wrote the method unindented; the replacement is re-indented to match the file.
    Edit edit = new Edit("void f() {\n    x();\n}", "void f() {\n    y();\n\n    z();\n}");
    Result r = EditBlocks.apply(content, List.of(edit));
    assertThat(r.problems()).isEmpty();
    assertThat(r.content())
        .isEqualTo("class A {\n    void f() {\n        y();\n\n        z();\n    }\n}\n");
  }

  @Test
  void reindentsOutwardWhenSearchIsIndentedMoreThanFile() {
    String content = "if (a) {\n  b();\n}\n";
    Edit edit =
        new Edit("      if (a) {\n        b();\n      }", "      if (a) {\n  c();\n      }");
    Result r = EditBlocks.apply(content, List.of(edit));
    assertThat(r.problems()).isEmpty();
    // Lines shallower than the shift lose only the indentation they have.
    assertThat(r.content()).isEqualTo("if (a) {\nc();\n}\n");
  }

  @Test
  void usesFirstNonBlankLineForIndentation() {
    String content = "x\n\n    foo();\n";
    Edit edit = new Edit("\nfoo();", "\nbar();");
    Result r = EditBlocks.apply(content, List.of(edit));
    assertThat(r.problems()).isEmpty();
    assertThat(r.content()).isEqualTo("x\n\n    bar();\n");
  }

  @Test
  void matchesIgnoringTrailingWhitespace() {
    String content = "a();   \nb();\t\nc();\n";
    Result r = EditBlocks.apply(content, List.of(new Edit("a();\nb();", "ab();")));
    assertThat(r.problems()).isEmpty();
    assertThat(r.content()).isEqualTo("ab();\nc();\n");
  }

  @Test
  void looseDeleteRemovesTheLines() {
    Result r = EditBlocks.apply("  a();\nb();\n", List.of(new Edit("a(); ", "")));
    assertThat(r.problems()).isEmpty();
    assertThat(r.content()).isEqualTo("b();\n");
  }

  @Test
  void ambiguousExactMatchIsAProblemAndSkipped() {
    Result r =
        EditBlocks.apply(
            "x();\nx();\ny();\n", List.of(new Edit("x();", "z();"), new Edit("y();", "w();")));
    assertThat(r.ok()).isFalse();
    assertThat(r.problems()).hasSize(1);
    assertThat(r.problems().get(0)).contains("ambiguous").contains("x();");
    assertThat(r.content()).isEqualTo("x();\nx();\nw();\n");
  }

  @Test
  void ambiguousLooseMatchIsAProblem() {
    Result r = EditBlocks.apply("  x();\n    x();\n", List.of(new Edit("x(); ", "z();")));
    assertThat(r.problems()).singleElement().asString().contains("ambiguous");
    assertThat(r.content()).isEqualTo("  x();\n    x();\n");
  }

  @Test
  void notFoundIsAProblemNamingTheFirstSearchLine() {
    Result r = EditBlocks.apply("a\nb\n", List.of(new Edit("\n  missing();\nmore", "x")));
    assertThat(r.problems())
        .singleElement()
        .asString()
        .contains("not found")
        .contains("missing();");
    assertThat(r.content()).isEqualTo("a\nb\n");
  }

  @Test
  void searchLongerThanFileIsNotFound() {
    Result r = EditBlocks.apply("a", List.of(new Edit("a\nb\nc", "x")));
    assertThat(r.problems()).singleElement().asString().contains("not found");
  }

  @Test
  void emptySearchAppends() {
    assertThat(EditBlocks.apply("a\n", List.of(new Edit("", "b"))).content()).isEqualTo("a\nb\n");
    assertThat(EditBlocks.apply("a", List.of(new Edit("", "b"))).content()).isEqualTo("a\nb");
    assertThat(EditBlocks.apply("", List.of(new Edit("", "b"))).content()).isEqualTo("b");
    assertThat(EditBlocks.apply("a\n", List.of(new Edit(" \n ", "b"))).content())
        .isEqualTo("a\nb\n");
  }

  @Test
  void keepsTrailingNewlineState() {
    // The edit drops the final newline; it is put back.
    assertThat(EditBlocks.apply("a\nb\n", List.of(new Edit("b\n", "c"))).content())
        .isEqualTo("a\nc\n");
    // The edit adds a final newline the file didn't have; it is taken off.
    assertThat(EditBlocks.apply("a\nb", List.of(new Edit("b", "c\n"))).content()).isEqualTo("a\nc");
    // A file emptied by an edit stays empty.
    assertThat(EditBlocks.apply("a\n", List.of(new Edit("a\n", ""))).content()).isEmpty();
  }

  @Test
  void keepsCrlfLineEndings() {
    Result r = EditBlocks.apply("a\r\n  b\r\nc\r\n", List.of(new Edit("b", "B\nB2")));
    assertThat(r.problems()).isEmpty();
    assertThat(r.content()).isEqualTo("a\r\n  B\r\nB2\r\nc\r\n");
  }

  @Test
  void toleratesNullInputs() {
    assertThat(EditBlocks.apply(null, null)).isEqualTo(new Result("", List.of()));
    Result r = EditBlocks.apply("a", Arrays.asList(null, new Edit("a", "b")));
    assertThat(r.content()).isEqualTo("b");
    assertThat(r.ok()).isTrue();
  }

  @Test
  void promptFormatDescribesTheMarkers() {
    assertThat(EditBlocks.PROMPT_FORMAT)
        .contains("<<<<<<< SEARCH")
        .contains("=======")
        .contains(">>>>>>> REPLACE");
  }

  @Test
  void exactMatchAtTheStartOfTheFile() {
    Result r = EditBlocks.apply("abc def", List.of(new Edit("abc", "x")));
    assertThat(r.content()).isEqualTo("x def");
    assertThat(r.problems()).isEmpty();
  }

  @Test
  void looseMatchOnTheLastLine() {
    Result r = EditBlocks.apply("a\n  b", List.of(new Edit("b  ", "c")));
    assertThat(r.content()).isEqualTo("a\n  c");
    assertThat(r.problems()).isEmpty();
  }
}

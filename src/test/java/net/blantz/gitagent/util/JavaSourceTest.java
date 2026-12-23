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

class JavaSourceTest {

  @Test
  void sameCode_commentOnlyChanges_true() {
    String a = "class A {\n  int x = 1;\n}\n";
    String b =
        "/** Doc for A. */\nclass A {\n  /** the x. */\n  int x = 1; // trailing\n  /* block */\n}\n";
    assertThat(JavaSource.sameCode(a, b)).isTrue();
  }

  @Test
  void sameCode_whitespaceOnlyChanges_true() {
    assertThat(JavaSource.sameCode("class A{int x=1;}", "class A{int   x=1;}\n\n")).isTrue();
  }

  @Test
  void sameCode_codeChange_false() {
    assertThat(JavaSource.sameCode("class A { int x = 1; }", "/** d */ class A { int x = 2; }"))
        .isFalse();
  }

  @Test
  void sameCode_commentMarkerInsideStringLiteral_isCode() {
    String a = "String s = \"http://example.com\";";
    String b = "String s = \"http:\";";
    // If "//" inside the string were treated as a comment start, these would compare equal.
    assertThat(JavaSource.sameCode(a, b)).isFalse();
    assertThat(JavaSource.stripComments(a)).isEqualTo(a);
  }

  @Test
  void sameCode_blockCommentMarkerInsideString_isCode() {
    String a = "String s = \"/* not a comment */\";";
    assertThat(JavaSource.stripComments(a)).isEqualTo(a);
    assertThat(JavaSource.sameCode(a, "String s = \"\";")).isFalse();
  }

  @Test
  void sameCode_charLiterals_areCode() {
    String a = "char c = '/'; char d = '/'; int x = 1;";
    assertThat(JavaSource.stripComments(a)).isEqualTo(a);
    String quote = "char q = '\\''; // c\nint y;";
    assertThat(JavaSource.stripComments(quote)).isEqualTo("char q = '\\'';  \nint y;");
  }

  @Test
  void sameCode_textBlock_commentMarkersAreCode() {
    String a = "String t = \"\"\"\n  // keep me\n  /* and me */\n  \"\"\";\n";
    assertThat(JavaSource.stripComments(a)).isEqualTo(a);
    String b = "String t = \"\"\"\n  \"\"\";\n";
    assertThat(JavaSource.sameCode(a, b)).isFalse();
  }

  @Test
  void stripComments_unterminatedTextBlock_keptToEnd() {
    String a = "String t = \"\"\"\n // x";
    assertThat(JavaSource.stripComments(a)).isEqualTo(a);
  }

  @Test
  void sameCode_escapedQuoteInString_doesNotEndLiteral() {
    String a = "String s = \"a\\\"//b\"; int x;";
    assertThat(JavaSource.stripComments(a)).isEqualTo(a);
    assertThat(JavaSource.sameCode(a, "String s = \"a\\\"\"; int x;")).isFalse();
  }

  @Test
  void stripComments_unterminatedLiteralStopsAtNewline() {
    String a = "String s = \"open\n// comment\nint x;";
    assertThat(JavaSource.stripComments(a)).isEqualTo("String s = \"open\n \nint x;");
  }

  @Test
  void stripComments_unterminatedLiteralAtEof() {
    assertThat(JavaSource.stripComments("x = \"abc")).isEqualTo("x = \"abc");
    assertThat(JavaSource.stripComments("x = \"ab\\")).isEqualTo("x = \"ab\\");
  }

  @Test
  void stripComments_unterminatedBlockComment_removedToEnd() {
    assertThat(JavaSource.stripComments("int x; /* never closed")).isEqualTo("int x;  ");
  }

  @Test
  void stripComments_lineCommentAtEof() {
    assertThat(JavaSource.stripComments("int x; // end")).isEqualTo("int x;  ");
  }

  @Test
  void stripComments_singleSlashAtEnd_kept() {
    assertThat(JavaSource.stripComments("a / b /")).isEqualTo("a / b /");
  }

  @Test
  void stripComments_edges() {
    assertThat(JavaSource.stripComments("int x = a / b;")).isEqualTo("int x = a / b;");
    assertThat(JavaSource.stripComments("/*/ x */y")).isEqualTo(" y");
    assertThat(JavaSource.stripComments("a /* never closed")).isEqualTo("a  ");
    assertThat(JavaSource.stripComments("a // to the end")).isEqualTo("a  ");
    assertThat(JavaSource.stripComments("String t = \"\"\"\n  x\n  \"\"\"; // c\n"))
        .isEqualTo("String t = \"\"\"\n  x\n  \"\"\";  \n");
    assertThat(JavaSource.stripComments("String t = \"\"\"\n  // kept, never closed"))
        .isEqualTo("String t = \"\"\"\n  // kept, never closed");
    assertThat(JavaSource.stripComments("char q = '\"'; // c\nint y;"))
        .isEqualTo("char q = '\"';  \nint y;");
  }

  @Test
  void stripComments_starAfterAnotherCharacterIsNotAComment() {
    assertThat(JavaSource.stripComments("int x = a * b; int y = 2*3;"))
        .isEqualTo("int x = a * b; int y = 2*3;");
  }
}

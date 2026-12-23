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

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class FailingCasesTest {

  @Test
  @DisplayName("failing names come from Vitest, Jest and JUnit output")
  void failing() {
    String output =
        String.join(
            "\n",
            " ✓ passes 3ms",
            "   × shows Copied! after a successful clipboard write 1015ms",
            "   ✕ jest verbose (12 ms)",
            " FAIL  src/pages/A.test.tsx > Suite > nested title",
            "  ● TailorScreen › shows error when API throws",
            "  ● Console",
            "FooTest.badMethod(): java.lang.AssertionError",
            "BarTest > other() FAILED",
            "nothing here");
    assertThat(FailingCases.failing(output))
        .containsExactly(
            "shows Copied! after a successful clipboard write",
            "jest verbose",
            "nested title",
            "shows error when API throws",
            "FooTest#badMethod",
            "BarTest#other");
    assertThat(FailingCases.failing(null)).isEmpty();
  }

  @Test
  @DisplayName("JS/TS cases are dropped by title, whatever their quotes and bodies hold")
  void dropScript() {
    String test =
        String.join(
            "\n",
            "describe('Page', () => {",
            "  it('keeps', () => { expect(1).toBe(1); });",
            "",
            "  test(\"goes \\\"quoted\\\"\", async () => {",
            "    // a comment with ) and }",
            "    /* block ( */",
            "    expect(`tpl ${x} )`).toBe(']');",
            "  });",
            "  it.only(`goes too`, () => {})",
            "  it(`kept ${dynamic}`, () => {});",
            "  it(name, () => {});",
            "});",
            "");
    String out = FailingCases.drop("a.test.tsx", test, Set.of("goes \"quoted\"", "goes too"));
    assertThat(out)
        .contains("it('keeps'")
        .contains("it(`kept ${dynamic}`")
        .contains("it(name")
        .doesNotContain("goes")
        .doesNotContain("block");
    assertThat(FailingCases.hasTests("a.test.tsx", out)).isTrue();
    assertThat(FailingCases.hasTests("a.test.tsx", "const x = 1;")).isFalse();
  }

  @Test
  @DisplayName("an unbalanced or unterminated case is left as it is")
  void dropScript_unbalanced() {
    assertThat(FailingCases.drop("a.test.ts", "it('x', () => {", Set.of("x")))
        .isEqualTo("it('x', () => {");
    assertThat(FailingCases.drop("a.test.ts", "it('x", Set.of("x"))).isEqualTo("it('x");
    assertThat(FailingCases.drop("a.test.ts", "it(", Set.of("x"))).isEqualTo("it(");
    assertThat(FailingCases.matching("( // open", 0)).isEqualTo(-1);
    assertThat(FailingCases.matching("( /* open", 0)).isEqualTo(-1);
    assertThat(FailingCases.matching("( \"open", 0)).isEqualTo(-1);
    assertThat(FailingCases.matching("( \"a\\\"b\" )", 0)).isEqualTo(9);
    assertThat(FailingCases.matching("{ \"\"\"\n text } \"\"\" }", 0)).isEqualTo(18);
    assertThat(FailingCases.matching("{ \"\"\" open", 0)).isEqualTo(-1);
    assertThat(FailingCases.literal("'a\\'b'", 0)).isEqualTo("a'b");
    assertThat(FailingCases.literal("x", 5)).isNull();
  }

  @Test
  @DisplayName("Java test methods are dropped with their annotations, only from their class")
  void dropJava() {
    String test =
        String.join(
            "\n",
            "class FooTest {",
            "  @Test",
            "  void keeps() {}",
            "",
            "  @Test",
            "  @DisplayName(\"goes }\")",
            "  void goes() {",
            "    String s = \"}\";",
            "  }",
            "",
            "  void broken(",
            "}",
            "");
    String out =
        FailingCases.drop(
            "src/test/java/FooTest.java",
            test,
            List.of("FooTest#goes", "BarTest#keeps", "FooTest#absent", "FooTest#broken", "plain"));
    assertThat(out).contains("void keeps()").doesNotContain("goes").contains("void broken(");
    assertThat(FailingCases.hasTests("FooTest.java", out)).isTrue();
    assertThat(FailingCases.hasTests("FooTest.java", "class FooTest {}")).isFalse();
  }

  @Test
  @DisplayName("a file left with no test is left out; a deletion stays")
  void withoutFailing() {
    Map<String, String> tests = new LinkedHashMap<>();
    tests.put("a.test.ts", "it('only', () => {});\n");
    tests.put("b.test.ts", "it('stays', () => {});\nit('only', () => {});\n");
    tests.put("c.test.ts", null);
    Map<String, String> out = FailingCases.withoutFailing(tests, Set.of("only"));
    assertThat(out).containsOnlyKeys("b.test.ts", "c.test.ts");
    assertThat(out.get("b.test.ts")).isEqualTo("it('stays', () => {});\n");
  }

  @Test
  @DisplayName("text a test can't find is matched with the closest text in the app")
  void missingTextHint() {
    Map<String, String> files = new LinkedHashMap<>();
    files.put(
        "src/components/TailorInput.tsx",
        "const e = `Résumé text exceeds ${MAX} characters.`;\n"
            + "return <Text>Paste your résumé here</Text>;\nconst q = \"Unrelated words only\";");
    files.put("src/components/TailorInput.test.tsx", "'Résumé exceeds 20000 characters.'");
    files.put("README.md", "Résumé exceeds 20000 characters.");
    files.put("src/empty.ts", null);
    String output =
        "Unable to find an element with text: Résumé exceeds 20000 characters.\n"
            + "Unable to find an element with text: Résumé exceeds 20000 characters.\n"
            + "Unable to find an element with the text: Totally different. This could be because"
            + " the text is broken up\n";
    assertThat(FailingCases.missingTextHint(output, files))
        .contains(
            "The test looks for the text \"Résumé exceeds 20000 characters.\", which the app never"
                + " shows; the closest text in the app is \"Résumé text exceeds ${MAX}"
                + " characters.\" (src/components/TailorInput.tsx).")
        .doesNotContain("Totally different")
        .containsOnlyOnce("The test looks for");
    assertThat(FailingCases.missingTextHint("all good", files)).isEmpty();
    assertThat(FailingCases.missingTextHint(null, files)).isEmpty();
  }

  @Test
  @DisplayName("edge cases: a case at the very end or mid-line, a method at the top")
  void edges() {
    assertThat(FailingCases.drop("a.test.ts", "it('goes', () => {})", Set.of("goes"))).isEmpty();
    assertThat(FailingCases.drop("a.test.ts", "x; it('goes', () => {}); y", Set.of("goes")))
        .isEqualTo("x;  y");
    assertThat(FailingCases.literal("'a\\", 0)).isNull();
    assertThat(
            FailingCases.drop(
                "FooTest.java", "void goes() {}\nvoid keeps() {}", Set.of("FooTest#goes")))
        .isEqualTo("void keeps() {}");
    Map<String, String> files = Map.of("src/a.tsx", "const t = 'Exact words here';");
    assertThat(
            FailingCases.missingTextHint(
                "Unable to find an element with text: Exact words here", files))
        .isEmpty();
    StringBuilder many = new StringBuilder();
    for (int i = 0; i < 7; i++) {
      many.append("Unable to find an element with text: Exact words ").append(i).append('\n');
    }
    assertThat(FailingCases.missingTextHint(many.toString(), files).split("The test looks for", -1))
        .hasSize(6);
    assertThat(FailingCases.missingTextHint("Unable to find an element with text: !!!", files))
        .isEmpty();
  }

  @Test
  @DisplayName("a JS/TS case goes with its indentation, semicolon and line, nothing more")
  void dropScript_exactCuts() {
    assertThat(FailingCases.drop("a.test.ts", "x;\n  it('goes', () => {});\ny", Set.of("goes")))
        .isEqualTo("x;\ny");
    assertThat(FailingCases.drop("a.test.ts", "it('goes', () => {}) // c\nx", Set.of("goes")))
        .isEqualTo(" // c\nx");
    assertThat(FailingCases.drop("a.test.ts", "x; it('goes', () => {}); y\nz", Set.of("goes")))
        .isEqualTo("x;  y\nz");
    // A title with a bracket in it: the call's own bracket is the one matched.
    assertThat(
            FailingCases.drop(
                "a.test.ts",
                "it('(x) goes', () => {});\nit('keeps', () => {});\n",
                Set.of("(x) goes")))
        .isEqualTo("it('keeps', () => {});\n");
  }

  @Test
  @DisplayName("string literals: each quote opens one, a template with ${} is none")
  void literals() {
    assertThat(FailingCases.literal("x", 0)).isNull();
    assertThat(FailingCases.literal("x y x", 0)).isNull();
    assertThat(FailingCases.literal("'a'", 0)).isEqualTo("a");
    assertThat(FailingCases.literal("\"a\"", 0)).isEqualTo("a");
    assertThat(FailingCases.literal("`a`", 0)).isEqualTo("a");
    assertThat(FailingCases.literal("'a${b}'", 0)).isEqualTo("a${b}");
    assertThat(FailingCases.literal("\"a${b}\"", 0)).isEqualTo("a${b}");
    assertThat(FailingCases.literal("`a${b}`", 0)).isNull();
    assertThat(FailingCases.literal("`a\\${b}`", 0)).isEqualTo("a${b}");
  }

  @Test
  @DisplayName("brackets in any string, comment or text block don't count")
  void matching_skipsStringsAndComments() {
    assertThat(FailingCases.matching("('a)' )", 0)).isEqualTo(6);
    assertThat(FailingCases.matching("(\"a)\" )", 0)).isEqualTo(6);
    assertThat(FailingCases.matching("(`a)` )", 0)).isEqualTo(6);
    assertThat(FailingCases.matching("('a\\')' )", 0)).isEqualTo(8);
    assertThat(FailingCases.matching("x ('\\\\' )", 2)).isEqualTo(8);
    assertThat(FailingCases.matching("( */* ) */)", 0)).isEqualTo(10);
    assertThat(FailingCases.matching("{ \"\"\"\n a\"} \"\"\" }", 0)).isEqualTo(15);
    assertThat(FailingCases.matching("( '''a''' )", 0)).isEqualTo(10);
  }

  @Test
  @DisplayName("a Java method goes with the blank line before it, and only that")
  void dropJava_exact() {
    String test =
        "class FooTest {\n  @Test\n  void keeps() {}\n\n  @Test\n  void goes() {\n  }\n}\n";
    assertThat(FailingCases.drop("FooTest.java", test, Set.of("FooTest#goes")))
        .isEqualTo("class FooTest {\n  @Test\n  void keeps() {}\n}\n");
    assertThat(FailingCases.drop("FooTest.java", "\n\nvoid goes() {}\nx", Set.of("FooTest#goes")))
        .isEqualTo("\nx");
    assertThat(FailingCases.drop("FooTest.java", "a\nvoid goes() {}\nb", Set.of("FooTest#goes")))
        .isEqualTo("a\nb");
    assertThat(FailingCases.drop("FooTest.java", "a\n\nvoid goes() {}\nb", Set.of("FooTest#goes")))
        .isEqualTo("a\nb");
    String unbalanced = "class FooTest {\n  void goes() {\n";
    assertThat(FailingCases.drop("FooTest.java", unbalanced, Set.of("FooTest#goes")))
        .isEqualTo(unbalanced);
    String abstractOnly = "interface FooTest {\n  void goes();\n}\n";
    assertThat(FailingCases.drop("FooTest.java", abstractOnly, Set.of("FooTest#goes")))
        .isEqualTo(abstractOnly);
  }

  @Test
  @DisplayName("the closest text: app scripts only, by shared words over all words")
  void missingTextHint_scoring() {
    String output = "Unable to find an element with text: Save changes now";
    Map<String, String> files = new LinkedHashMap<>();
    files.put("src/a.test.tsx", "'Save changes now please'");
    files.put("docs/a.md", "'Save changes now please'");
    files.put("src/__tests__/b.tsx", "'Save changes now please'");
    assertThat(FailingCases.missingTextHint(output, files)).isEmpty();

    files.put("src/A.tsx", "<p>Save changes now please</p>");
    files.put(
        "src/B.tsx",
        "'Save changes and a lot of other unrelated words appear here'\n"
            + "'Save changes now later'");
    assertThat(FailingCases.missingTextHint(output, files))
        .isEqualTo(
            "\n\nText the tests look for:\n- The test looks for the text \"Save changes now\","
                + " which the app never shows; the closest text in the app is \"Save changes now"
                + " please\" (src/A.tsx).\nAssert the text the app shows (a template's ${…} is the"
                + " value it renders), unless the description asks for the test's wording.");
  }

  @Test
  @DisplayName("a text sharing exactly 40% of the words is not close enough")
  void missingTextHint_threshold() {
    Map<String, String> files = Map.of("src/A.tsx", "'alpha beta delta epsilon'");
    assertThat(
            FailingCases.missingTextHint(
                "Unable to find an element with text: alpha beta gamma", files))
        .isEmpty();
  }
}

package com.lantz.gitagent.tools;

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
}

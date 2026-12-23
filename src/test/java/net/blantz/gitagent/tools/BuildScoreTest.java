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

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class BuildScoreTest {

  private static final Map<String, String> FILES =
      Map.of(
          "src/main/java/p/Foo.java", "x",
          "src/test/java/p/FooTest.java", "x",
          "src/pages/A.tsx", "x");

  private static BuildScore failed(String output) {
    return BuildScore.of(new BuildVerifier.Result(BuildVerifier.Status.FAILED, output), FILES);
  }

  @Test
  void passedAndSkipped() {
    assertThat(BuildScore.of(new BuildVerifier.Result(BuildVerifier.Status.PASSED, "ok"), FILES))
        .isEqualTo(new BuildScore(BuildScore.PASSED, 0, List.of()));
    assertThat(
            BuildScore.of(new BuildVerifier.Result(BuildVerifier.Status.SKIPPED, "off"), FILES)
                .stage())
        .isEqualTo(BuildScore.PASSED);
    assertThat(new BuildScore(BuildScore.PASSED, 0, List.of()).describe()).isEqualTo("passes");
  }

  @Test
  void codeErrors_distinctAndPathsCut() {
    String out =
        "/abs/repo/src/main/java/p/Foo.java:3: error: cannot find symbol\n"
            + "/abs/repo/src/test/java/p/FooTest.java:9: error: x\n"
            + "  /abs/repo/src/main/java/p/Foo.java:3: error: cannot find symbol\n"
            + "2 errors\n";
    BuildScore s = failed(out);
    assertThat(s.stage()).isEqualTo(BuildScore.CODE);
    assertThat(s.errors()).isEqualTo(2);
    assertThat(s.firstErrors())
        .containsExactly(
            "src/main/java/p/Foo.java:3: error: cannot find symbol",
            "src/test/java/p/FooTest.java:9: error: x");
    assertThat(s.describe()).isEqualTo("the app's code doesn't compile, 2 error lines");
  }

  @Test
  void testErrorsOnly() {
    BuildScore s = failed("/abs/src/test/java/p/FooTest.java:9: error: x\n");
    assertThat(s.stage()).isEqualTo(BuildScore.TESTS);
    assertThat(s.describe()).isEqualTo("only tests don't compile, 1 error line");
  }

  @Test
  void typeScriptErrors_atMostThreeShown() {
    BuildScore s =
        failed(
            "src/pages/A.tsx(1,1): error TS1: a\nsrc/pages/A.tsx(2,1): error TS1: b\n"
                + "src/pages/A.tsx(3,1): error TS1: c\nsrc/pages/A.tsx(4,1): error TS1: d\n");
    assertThat(s.stage()).isEqualTo(BuildScore.CODE);
    assertThat(s.errors()).isEqualTo(4);
    assertThat(s.firstErrors()).hasSize(BuildScore.SHOWN);
  }

  @Test
  void setupErrors() {
    BuildScore s = failed("npm error code ETARGET\nnpm error notarget No matching version\n");
    assertThat(s.stage()).isEqualTo(BuildScore.SETUP);
    assertThat(s.errors()).isEqualTo(2);
    assertThat(s.describe()).startsWith("dependencies or build setup fail");
  }

  @Test
  void testsRanMeansSetupWorks() {
    // Run 23: Hibernate's "Could not resolve attribute" in a failed context isn't a setup error.
    BuildScore s =
        failed(
            "AppTests > contextLoads() FAILED\n"
                + "root cause: PathElementException: Could not resolve attribute 'departmentId'\n"
                + "35 tests completed, 1 failed\n");
    assertThat(s.stage()).isEqualTo(BuildScore.LATER);
    assertThat(s.errors()).isEqualTo(1);
    assertThat(failed("PathElementException: Could not resolve attribute 'x' of 'E'\n").stage())
        .isEqualTo(BuildScore.BUNDLE);
    assertThat(failed("Could not resolve all files for configuration\n").stage())
        .isEqualTo(BuildScore.SETUP);
    // Run 24: Vite's missing stylesheet comes after tsc passed.
    assertThat(failed("Could not resolve \"./A.module.css\" from \"src/A.tsx\"\n").stage())
        .isEqualTo(BuildScore.BUNDLE);
    String bad = "ATest.java:219: error: illegal character: '`'";
    assertThat(new BuildScore(BuildScore.TESTS, 8, List.of(bad, bad, bad)).syntaxOnly()).isTrue();
    assertThat(
            new BuildScore(
                    BuildScore.TESTS,
                    8,
                    List.of(bad, bad, "ATest.java:220: error: illegal character: '`'"))
                .syntaxOnly())
        .isFalse();
    assertThat(new BuildScore(BuildScore.TESTS, 8, List.of(bad, bad)).syntaxOnly()).isFalse();
  }

  @Test
  void laterErrors_andUnknown() {
    BuildScore s = failed("FooTest > bar() FAILED\n");
    assertThat(s.stage()).isEqualTo(BuildScore.LATER);
    assertThat(s.errors()).isEqualTo(1);
    BuildScore unknown = failed(null);
    assertThat(unknown.stage()).isEqualTo(BuildScore.BUNDLE);
    assertThat(unknown.describe()).isEqualTo("compiles; a build step fails");
  }

  @Test
  void bundlingFailsBeforeTestsRun() {
    // Run 36: fixing a stylesheet's "Unclosed block" let 104 failing tests run; scored against the
    // bundler's 3 error lines, that was undone as worse twice, and the repairs stopped there.
    BuildScore css =
        failed(
            "error during build:\n"
                + "[vite:css] [postcss] src/components/A.module.css:1:1: Unclosed block\n"
                + "    at Input.error (node_modules/postcss/lib/input.js:135:16)\n");
    assertThat(css.stage()).isEqualTo(BuildScore.BUNDLE);
    assertThat(css.describe()).isEqualTo("compiles; a build step fails, 2 error lines");
    BuildScore tests = failed("   × A > b 7ms\n      Tests  104 failed | 3 passed (107)\n");
    assertThat(tests.stage()).isEqualTo(BuildScore.LATER);
    assertThat(tests.worseThan(css)).isFalse();
    assertThat(tests.progressedFrom(css)).isTrue();
    assertThat(css.worseThan(tests)).isTrue();
    // Gradle and vitest name failing tests without a summary too: those ran.
    assertThat(failed(" FAIL  src/a.test.tsx > A > b\n").stage()).isEqualTo(BuildScore.LATER);
    assertThat(failed("FAILURE: Build failed with an exception.\nBUILD FAILED in 6s\n").stage())
        .isEqualTo(BuildScore.BUNDLE);
  }

  @Test
  void codeAfterTheClassIsASyntaxError() {
    // Run 102: a method repeated after the class's closing brace; fixing it showed ten errors in
    // another file, and both rounds were undone as worse.
    BuildScore unnamed =
        new BuildScore(
            BuildScore.CODE,
            3,
            List.of(
                "src/main/java/p/A.java:66: error: unnamed classes are a preview feature and are"
                    + " disabled by default.",
                "src/main/java/p/A.java:91: error: class, interface, enum, or record expected",
                "src/main/java/p/A.java:1: error: unnamed class should not have package"
                    + " declaration"));
    assertThat(unnamed.syntaxOnly()).isTrue();
    BuildScore hidden =
        new BuildScore(
            BuildScore.CODE,
            10,
            List.of("src/main/java/p/B.java:9: error: package x does not exist"));
    assertThat(hidden.worseThan(unnamed)).isFalse();
  }

  @Test
  void syntaxErrorsHideOthers() {
    BuildScore syntax =
        new BuildScore(
            BuildScore.TESTS,
            1,
            List.of(
                "src/test/java/p/ATest.java:188: error: class, interface, enum, or record expected"));
    BuildScore real =
        new BuildScore(
            BuildScore.TESTS,
            10,
            List.of("src/test/java/p/BTest.java:9: error: cannot find symbol"));
    assertThat(syntax.syntaxOnly()).isTrue();
    assertThat(real.syntaxOnly()).isFalse();
    assertThat(real.worseThan(syntax)).isFalse();
    assertThat(syntax.worseThan(real)).isFalse();
    assertThat(new BuildScore(BuildScore.CODE, 10, real.firstErrors()).worseThan(syntax)).isTrue();
    assertThat(new BuildScore(BuildScore.TESTS, 4, syntax.firstErrors()).syntaxOnly()).isFalse();
    assertThat(new BuildScore(BuildScore.LATER, 1, syntax.firstErrors()).syntaxOnly()).isFalse();
    assertThat(new BuildScore(BuildScore.TESTS, 0, List.of()).syntaxOnly()).isFalse();
    assertThat(
            new BuildScore(BuildScore.CODE, 1, List.of("A.java:1: error: ';' expected"))
                .syntaxOnly())
        .isTrue();
    // Run 19: a missing ")" in a test, then 11 errors it hid, judged worse three times.
    assertThat(
            new BuildScore(
                    BuildScore.TESTS, 1, List.of("ATest.java:125: error: ')' or ',' expected"))
                .syntaxOnly())
        .isTrue();
  }

  @Test
  void tscSyntaxErrorsHideTypeErrors() {
    BuildScore syntax =
        new BuildScore(
            BuildScore.CODE, 1, List.of("src/main.tsx(23,1): error TS1005: '}' expected."));
    BuildScore types =
        new BuildScore(
            BuildScore.CODE,
            15,
            List.of("src/pages/A.tsx(16,30): error TS2304: Cannot find name 'useEmployees'."));
    assertThat(syntax.syntaxOnly()).isTrue();
    assertThat(types.syntaxOnly()).isFalse();
    assertThat(types.worseThan(syntax)).isFalse();
    assertThat(
            new BuildScore(
                    BuildScore.CODE,
                    1,
                    List.of(
                        "src/A.tsx(5,3): error TS17002: Expected corresponding JSX closing tag"))
                .syntaxOnly())
        .isTrue();
    assertThat(
            new BuildScore(
                    BuildScore.CODE,
                    1,
                    List.of("src/A.tsx(1,8): error TS1192: Module has no default export."))
                .syntaxOnly())
        .isFalse();
  }

  @Test
  void manyTscSyntaxErrorsHideTypeErrors() {
    // Run 38: five parse errors on different lines in one page; fixing them showed six type errors
    // in tests, and both rounds that did it were undone as "worse".
    BuildScore syntax =
        failed(
            """
            src/pages/E.tsx(32,7): error TS1005: 'try' expected.
            src/pages/E.tsx(40,3): error TS1128: Declaration or statement expected.
            src/pages/E.tsx(40,4): error TS1128: Declaration or statement expected.
            src/pages/E.tsx(40,8): error TS1005: ';' expected.
            src/pages/E.tsx(160,1): error TS1128: Declaration or statement expected.
            """);
    BuildScore types =
        failed(
            """
            src/pages/A.tsx(27,8): error TS2304: Cannot find name 'Routes'.
            src/pages/A.tsx(28,10): error TS2304: Cannot find name 'Route'.
            src/pages/A.tsx(29,10): error TS2304: Cannot find name 'Route'.
            src/pages/A.tsx(30,10): error TS2304: Cannot find name 'X'.
            src/pages/A.tsx(31,10): error TS2304: Cannot find name 'Y'.
            src/pages/A.tsx(32,10): error TS2304: Cannot find name 'Z'.
            """);
    assertThat(syntax.errors()).isEqualTo(5);
    assertThat(syntax.syntaxOnly()).isTrue();
    assertThat(types.worseThan(syntax)).isFalse();
    assertThat(types.progressedFrom(syntax)).isTrue();
    // One type error among the parse errors: not syntax only.
    BuildScore mixed =
        failed(
            """
            src/pages/E.tsx(32,7): error TS1005: 'try' expected.
            src/pages/E.tsx(40,3): error TS1128: Declaration or statement expected.
            src/pages/E.tsx(40,4): error TS1128: Declaration or statement expected.
            src/pages/A.tsx(27,8): error TS2304: Cannot find name 'Routes'.
            """);
    assertThat(mixed.syntaxOnly()).isFalse();
  }

  @Test
  void javacImportErrorsHideTheRest() {
    // Run 92: javac stops at an import it can't resolve; fixing it showed eight hidden errors.
    BuildScore imports =
        failed(
            """
            /w/src/main/java/a/StreakService.java:10: error: cannot find symbol
            import java.time.temporal.IsoWeeks;
                                     ^
              symbol:   class IsoWeeks
            1 error
            """);
    BuildScore hidden =
        failed(
            """
            /w/src/main/java/a/StreakService.java:44: error: cannot find symbol
                List<CheckIn> checkIns = repo.findAllByHabitId(habitId);
            /w/src/main/java/a/StreakService.java:97: error: cannot find symbol
                ci -> IsoWeeks.weekOfYear(ci.getDateValue())
            /w/src/main/java/a/CheckInRules.java:52: error: cannot find symbol
                boolean exists = repo.existsByHabitIdAndDateValue(habitId, date);
            3 errors
            """);
    assertThat(imports.syntaxOnly()).isTrue();
    assertThat(hidden.syntaxOnly()).isFalse();
    assertThat(hidden.worseThan(imports)).isFalse();
    assertThat(hidden.progressedFrom(imports)).isTrue();
    // tsc keeps type checking past an unresolved import: not hiding anything.
    assertThat(
            BuildScore.hidesRest(
                "src/a.ts(1,1): error TS2307: Cannot find module 'x'.\nimport x from 'x';"))
        .isFalse();
    assertThat(BuildScore.hidesRest("no errors")).isFalse();
  }

  @Test
  void betterThan() {
    BuildScore code3 = new BuildScore(BuildScore.CODE, 3, List.of());
    assertThat(new BuildScore(BuildScore.CODE, 1, List.of()).betterThan(code3)).isTrue();
    assertThat(new BuildScore(BuildScore.PASSED, 0, List.of()).betterThan(code3)).isTrue();
    assertThat(code3.betterThan(code3)).isFalse();
    assertThat(new BuildScore(BuildScore.SETUP, 1, List.of()).betterThan(code3)).isFalse();
  }

  @Test
  void worseThan() {
    BuildScore code3 = new BuildScore(BuildScore.CODE, 3, List.of());
    assertThat(new BuildScore(BuildScore.SETUP, 1, List.of()).worseThan(code3)).isTrue();
    assertThat(new BuildScore(BuildScore.CODE, 4, List.of()).worseThan(code3)).isTrue();
    assertThat(new BuildScore(BuildScore.CODE, 3, List.of()).worseThan(code3)).isFalse();
    assertThat(new BuildScore(BuildScore.CODE, 1, List.of()).worseThan(code3)).isFalse();
    assertThat(new BuildScore(BuildScore.TESTS, 9, List.of()).worseThan(code3)).isFalse();
  }

  @Test
  void coverageShort_betweenFailingTestsAndPassing() {
    BuildScore jacoco =
        failed(
            "> Task :jacocoTestCoverageVerification FAILED\n"
                + "> Rule violated for bundle shop-api: lines covered ratio is 0.72, but expected"
                + " minimum is 0.80\n"
                + "BUILD FAILED in 40s\n");
    assertThat(jacoco.stage()).isEqualTo(BuildScore.COVERAGE);
    assertThat(jacoco.errors()).isEqualTo(8);
    assertThat(jacoco.describe()).isEqualTo("all tests pass; coverage is 8 points short");
    BuildScore vitest =
        failed(
            " Test Files  9 passed (9)\n"
                + "ERROR: Coverage for lines (59.5%) does not meet global threshold (60%)\n");
    assertThat(vitest.stage()).isEqualTo(BuildScore.COVERAGE);
    assertThat(vitest.describe()).isEqualTo("all tests pass; coverage is 1 point short");
    // Closer is better; failing tests are worse than any shortfall; passing beats both.
    assertThat(vitest.betterThan(jacoco)).isTrue();
    assertThat(failed("84 tests completed, 1 failed\n").worseThan(jacoco)).isTrue();
    assertThat(new BuildScore(BuildScore.PASSED, 0, List.of()).betterThan(vitest)).isTrue();
    // A failing test with the gate's message is still a failing test.
    assertThat(
            failed(
                    " FAIL  src/a.test.tsx > A > b\n"
                        + "ERROR: Coverage for lines (50%) does not meet global threshold (60%)\n")
                .stage())
        .isEqualTo(BuildScore.LATER);
  }

  @Test
  void vitest_scoredByFailedTests() {
    String out =
        " ❯ src/pages/A.test.tsx (12 tests | 11 failed) 11292ms\n"
            + "   × A > renders the name 1090ms\n"
            + "     → Unable to find an element with the text: Test Product.\n"
            + "   × A > shows stock 10ms\n"
            + "   × A > shows cost 10ms\n"
            + "   × A > shows supplier 10ms\n"
            + " Test Files  1 failed | 3 passed (4)\n"
            + "      Tests  11 failed | 40 passed (51)\n";
    BuildScore s = failed(out);
    assertThat(s.stage()).isEqualTo(BuildScore.LATER);
    assertThat(s.errors()).isEqualTo(11);
    assertThat(s.firstErrors())
        .containsExactly(
            "× A > renders the name 1090ms", "× A > shows stock 10ms", "× A > shows cost 10ms");
    assertThat(s.describe()).isEqualTo("compiles; a later step fails, 11 failed tests");
    // Run 35: 42 failing tests and 10 both scored "11 error lines", so no round counted as
    // progress.
    BuildScore fewer = failed(out.replace("Tests  11 failed", "Tests  3 failed"));
    assertThat(fewer.betterThan(s)).isTrue();
    assertThat(failed(out.replace("Tests  11 failed", "Tests  1 failed")).describe())
        .isEqualTo("compiles; a later step fails, 1 failed test");
  }

  @Test
  void progress() {
    BuildScore three = new BuildScore(BuildScore.LATER, 3, List.of("× a"));
    BuildScore five = new BuildScore(BuildScore.LATER, 5, List.of("× a"));
    assertThat(three.progressedFrom(five)).isTrue();
    assertThat(five.progressedFrom(three)).isFalse();
    assertThat(three.progressedFrom(three)).isFalse();
    // Fixing a syntax error shows the errors it hid: more lines, but progress.
    BuildScore syntax =
        new BuildScore(
            BuildScore.CODE,
            1,
            List.of("src/A.java:3: error: class, interface, enum, or record expected"));
    BuildScore hidden =
        new BuildScore(BuildScore.CODE, 9, List.of("src/A.java:9: error: cannot find symbol"));
    assertThat(hidden.progressedFrom(syntax)).isTrue();
    assertThat(syntax.progressedFrom(hidden)).isFalse();
  }

  @Test
  void gradleTestsAloneMeanSetupWorks() {
    BuildScore s = failed("5 tests completed, 2 failed\nCould not find x.y:z:1.0\n");
    assertThat(s.stage()).isEqualTo(BuildScore.LATER);
    assertThat(s.errors()).isEqualTo(2);
  }

  @Test
  void failingTestsBeforeAShortCoverage() {
    String gate =
        "Rule violated for bundle a: lines covered ratio is 0.5, but expected minimum is 0.8\n";
    BuildScore gradle = failed("3 tests completed, 1 failed\n" + gate);
    assertThat(gradle.stage()).isEqualTo(BuildScore.LATER);
    assertThat(gradle.errors()).isEqualTo(1);
    BuildScore vitest =
        failed(
            "FAIL src/a.test.tsx > A\n"
                + "ERROR: Coverage for lines (50%) does not meet global threshold (80%)\n");
    assertThat(vitest.stage()).isEqualTo(BuildScore.LATER);
    BuildScore coverage = failed(gate);
    assertThat(coverage.stage()).isEqualTo(BuildScore.COVERAGE);
    assertThat(coverage.errors()).isEqualTo(30);
  }

  private static final BuildScore SYNTAX =
      new BuildScore(BuildScore.CODE, 1, List.of("A.java:1: error: ';' expected"), true);

  private static BuildScore real(int stage, int errors) {
    return new BuildScore(stage, errors, List.of("A.java:1: error: cannot find symbol"), false);
  }

  @Test
  void theSyntaxExceptionNeedsTheSameStepAndHiddenErrorsShown() {
    BuildScore setup = real(BuildScore.SETUP, 1);
    assertThat(setup.worseThan(SYNTAX)).isTrue();
    assertThat(setup.progressedFrom(SYNTAX)).isFalse();
    BuildScore code5 = real(BuildScore.CODE, 5);
    assertThat(code5.worseThan(real(BuildScore.CODE, 1))).isTrue();
    assertThat(code5.progressedFrom(real(BuildScore.CODE, 1))).isFalse();
    BuildScore syntax3 =
        new BuildScore(BuildScore.CODE, 3, List.of("A.java:1: error: ';' expected"), true);
    assertThat(syntax3.worseThan(SYNTAX)).isTrue();
    assertThat(syntax3.progressedFrom(SYNTAX)).isFalse();
    assertThat(code5.worseThan(SYNTAX)).isFalse();
    assertThat(code5.progressedFrom(SYNTAX)).isTrue();
    assertThat(real(BuildScore.CODE, 2).betterThan(real(BuildScore.CODE, 2))).isFalse();
  }

  @Test
  void describe_everyStepAndUnit() {
    assertThat(new BuildScore(BuildScore.PASSED, 3, List.of()).describe()).isEqualTo("passes");
    assertThat(new BuildScore(BuildScore.LATER, 0, List.of()).describe())
        .isEqualTo("compiles; a later step fails");
    assertThat(new BuildScore(BuildScore.COVERAGE, 1, List.of()).describe())
        .isEqualTo("all tests pass; coverage is 1 point short");
    assertThat(new BuildScore(BuildScore.COVERAGE, 4, List.of()).describe())
        .isEqualTo("all tests pass; coverage is 4 points short");
    assertThat(new BuildScore(BuildScore.LATER, 1, List.of("× renders")).describe())
        .isEqualTo("compiles; a later step fails, 1 failed test");
    assertThat(new BuildScore(BuildScore.LATER, 2, List.of("x", "FAILED a.B B.c")).describe())
        .isEqualTo("compiles; a later step fails, 2 failed tests");
    assertThat(new BuildScore(BuildScore.LATER, 2, List.of("Error: boom")).describe())
        .isEqualTo("compiles; a later step fails, 2 error lines");
    assertThat(new BuildScore(BuildScore.BUNDLE, 1, List.of("FAILED a.B B.c")).describe())
        .isEqualTo("compiles; a build step fails, 1 error line");
    assertThat(new BuildScore(BuildScore.SETUP, 2, List.of("npm error x")).describe())
        .isEqualTo("dependencies or build setup fail, 2 error lines");
  }
}

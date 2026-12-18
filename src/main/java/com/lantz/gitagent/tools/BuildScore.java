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
package com.lantz.gitagent.tools;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * How far a generated app's build got, so a repair round that makes it worse can be undone. A build
 * that stops at an earlier step is worse; at the same step, more errors is worse. In run 7 the web
 * app's third repair round rewrote {@code package.json} into invalid JSON, so a build with 7 type
 * errors became one that couldn't install.
 *
 * @param stage {@link #SETUP} … {@link #PASSED}
 * @param errors error lines at that step (distinct)
 * @param firstErrors the first few error lines, paths cut to the repo, for the report
 * @param allSyntax every error line, shown or not, is a parse error or javac's error on an import
 *     ({@link #hidesRest}, {@link #syntaxOnly})
 */
record BuildScore(int stage, int errors, List<String> firstErrors, boolean allSyntax) {

  /**
   * A score that knows only the error lines it shows.
   *
   * @param stage the step
   * @param errors error lines at that step
   * @param firstErrors the first few error lines
   */
  BuildScore(int stage, int errors, List<String> firstErrors) {
    this(stage, errors, firstErrors, false);
  }

  /** Dependencies or the build setup failed: npm install, Gradle resolution, a build script. */
  static final int SETUP = 0;

  /** The app's own code doesn't compile. */
  static final int CODE = 1;

  /** The app's code compiles; only tests don't. */
  static final int TESTS = 2;

  /**
   * Everything compiles, but a step before the tests fails (bundling, a stylesheet) or the cause is
   * unknown. Below {@link #LATER}: in run 36 fixing a stylesheet let 104 failing tests run, and
   * scored as one stage that was "worse" than the bundler's 3 error lines.
   */
  static final int BUNDLE = 3;

  /** Everything compiles and the tests ran; some fail, or a step after them does. */
  static final int LATER = 4;

  /**
   * Every test passes, but the tests cover less than the coverage gate's minimum; errors are the
   * percentage points short ({@link CoverageGate#shortfall}).
   */
  static final int COVERAGE = 5;

  /** The build passed. */
  static final int PASSED = 6;

  /** Error lines shown per round in the report. */
  static final int SHOWN = 3;

  private static final Pattern COMPILE_ERROR =
      Pattern.compile(
          "\\.(java|kt):\\d+: error:|\\berror TS\\d+|\\.(tsx?|jsx?)\\(\\d+,\\d+\\): error");

  private static final Pattern SETUP_ERROR =
      Pattern.compile(
          "npm (error|ERR!)|EJSONPARSE|Could not resolve(?! attribute| \")|Could not find"
              + "|Script compilation error"
              + "|Plugin \\[id|does not contain a Gradle build|Could not run build");

  private static final Pattern LATER_ERROR =
      Pattern.compile("\\bFAILED\\b|^\\s*FAIL\\b|\\berror\\b|\\bError\\b|Timed out");

  private static final Pattern TESTS_FAILED =
      Pattern.compile("\\d+ tests? completed, (\\d+) failed");

  private static final Pattern FAILED_TEST = Pattern.compile("^FAILED \\S+ \\S+");

  // Gradle names a failed test "FooTest > bar() FAILED", or "FAILED path Test.method()".
  private static final Pattern FAILED = Pattern.compile("(?<!BUILD )\\bFAILED\\b");

  // vitest's summary: "      Tests  11 failed | 40 passed (51)" (not "Test Files  1 failed").
  private static final Pattern VITEST_FAILED = Pattern.compile("(?m)^\\s*Tests\\s+(\\d+) failed");

  // vitest names each failed test: "   × A > renders the name 1090ms".
  private static final Pattern VITEST_FAILED_TEST = Pattern.compile("^× ");

  // vitest: " FAIL  src/a.test.tsx > A > b", or "Tests  1 failed | 134 passed".
  private static final Pattern FAILING_TEST_FILE =
      Pattern.compile("^FAIL\\s|^×|Tests\\s+\\d+ failed");

  private static final Pattern ABSOLUTE_PREFIX = Pattern.compile("^.*?/(?=(src|app|test)/)");

  /**
   * Scores a build.
   *
   * @param result the build's result
   * @param files the project's files, to tell test files from code
   * @return the score
   */
  static BuildScore of(BuildVerifier.Result result, Map<String, String> files) {
    if (result.status() != BuildVerifier.Status.FAILED) {
      return new BuildScore(PASSED, 0, List.of());
    }
    String output = result.output() == null ? "" : result.output();
    List<String> compile = distinct(output, COMPILE_ERROR);
    if (!compile.isEmpty()) {
      Set<String> failing = AppGenerator.errorFiles(output, files);
      boolean testsOnly = !failing.isEmpty() && failing.stream().allMatch(AppGenerator::isTestFile);
      // Run 38: five parse errors on five lines; only three are shown, so check them all here.
      boolean allSyntax = hidesRest(output);
      return new BuildScore(testsOnly ? TESTS : CODE, compile.size(), first(compile), allSyntax);
    }
    Matcher tests = TESTS_FAILED.matcher(output);
    // Vite's 'Could not resolve "./A.module.css" from "src/A.tsx"' comes after tsc passed: not
    // setup
    // either (run 24: three rounds that made tsc pass were undone for it).
    // Tests that ran mean the setup works, whatever their messages say (run 23: Hibernate's "Could
    // not resolve attribute" in a failed context was scored as setup, so three rounds that made the
    // tests compile were undone).
    Matcher vitest = VITEST_FAILED.matcher(output);
    boolean testsRan = tests.find() | vitest.find();
    List<String> setup = testsRan ? List.of() : distinct(output, SETUP_ERROR);
    if (!setup.isEmpty()) {
      return new BuildScore(SETUP, setup.size(), first(setup));
    }
    tests.reset();
    int shortfall = CoverageGate.shortfall(output);
    if (shortfall > 0 && !tests.find() && distinct(output, FAILING_TEST_FILE).isEmpty()) {
      return new BuildScore(COVERAGE, shortfall, first(distinct(output, CoverageGate.GATE_LINE)));
    }
    tests.reset();
    if (tests.find()) {
      // Run 8: "84 tests completed, 25 failed" — score by failed tests, show the named ones.
      List<String> named = distinct(output, FAILED_TEST);
      return new BuildScore(LATER, Integer.parseInt(tests.group(1)), first(named));
    }
    if (vitest.find(0)) {
      // Run 35: 42 failing tests and 10 both made "11 error lines", so no round counted as
      // progress or as worse. Score by failed tests, show the named ones.
      return new BuildScore(
          LATER, Integer.parseInt(vitest.group(1)), first(distinct(output, VITEST_FAILED_TEST)));
    }
    List<String> later = distinct(output, LATER_ERROR);
    boolean namedTests =
        !distinct(output, FAILING_TEST_FILE).isEmpty() || !distinct(output, FAILED).isEmpty();
    return new BuildScore(namedTests ? LATER : BUNDLE, later.size(), first(later));
  }

  /**
   * Whether this build is better than {@code other}: {@code other} is worse than it, and it isn't
   * worse than {@code other}.
   *
   * @param other the build to compare with
   * @return {@code true} if this one is better
   */
  boolean betterThan(BuildScore other) {
    return other.worseThan(this) && !worseThan(other);
  }

  /**
   * Whether a repair round that led from {@code before} to this build got anywhere: it is better,
   * or it fixed the syntax errors that hid the rest ({@link #worseThan}).
   *
   * @param before the build before the round
   * @return {@code true} if the round made progress
   */
  boolean progressedFrom(BuildScore before) {
    return betterThan(before) || (stage == before.stage && before.syntaxOnly() && !syntaxOnly());
  }

  /**
   * Whether this build is worse than {@code before}: it stops at an earlier step, or has more
   * errors at the same step.
   *
   * @param before the build before the round
   * @return {@code true} if the round made it worse
   */
  boolean worseThan(BuildScore before) {
    if (stage == before.stage && before.syntaxOnly() && !syntaxOnly()) {
      // javac stops at syntax errors: fixing them shows the errors they hid (run 9: one stray
      // "</thinking>" line, then ten real errors in another test). That's progress, not worse.
      return false;
    }
    return stage < before.stage || (stage == before.stage && errors > before.errors);
  }

  // javac's parse errors, after which it reports nothing else (run 102: code after a class's
  // closing brace reads as an unnamed class, and javac stops there too); tsc's likewise (TS1xxx
  // parse codes
  // and JSX's 17xxx): with any of them tsc skips type checking. Run 15: fixing main.tsx's missing
  // "}" showed 15 type errors, judged worse three times.
  private static final Pattern SYNTAX_ERROR =
      Pattern.compile(
          "error: (class, interface, enum, or record expected|'[^']+'(?: or '[^']+')* expected|<identifier>"
              + " expected|illegal start of|illegal character|reached end of file while parsing|unclosed"
              + " |not a"
              + " statement|(?:unnamed|implicitly declared) classes are a preview feature|(?:unnamed|"
              + "implicitly declared) class should not have package declaration)|error TS(1002|1003|1005|1009|1010|1011|1109|1110|1126|1127|1128|1135"
              + "|1136|1138|1141|1144|1160|1161|1381|1382|1434|17002|17008|17014|17015):");

  /**
   * Whether every error shown is a syntax error (javac reports those alone).
   *
   * @return {@code true} if there are errors and all are syntax errors
   */
  boolean syntaxOnly() {
    return (stage == CODE || stage == TESTS)
        && !firstErrors.isEmpty()
        && (allSyntax
            || ((errors <= firstErrors.size() || oneLine())
                && firstErrors.stream().allMatch(e -> SYNTAX_ERROR.matcher(e).find())));
  }

  private static final Pattern JAVA_ERROR = Pattern.compile("\\.java:\\d+: error:");

  /**
   * Whether every compile error is one after which the compiler reports nothing else: a parse
   * error, or javac's error on an {@code import} line. Run 92: {@code import
   * java.time.temporal.IsoWeeks} (no such class) was the only error; a round that fixed it showed
   * the eight errors javac hadn't reached, and both rounds that did were undone as "worse".
   *
   * @param output the build's output
   * @return {@code true} if there are compile errors and all of them hide the rest
   */
  static boolean hidesRest(String output) {
    List<String> lines = output.lines().map(String::strip).toList();
    boolean any = false;
    for (int i = 0; i < lines.size(); i++) {
      String line = lines.get(i);
      if (!COMPILE_ERROR.matcher(line).find()) {
        continue;
      }
      any = true;
      boolean onImport =
          JAVA_ERROR.matcher(line).find()
              && i + 1 < lines.size()
              && lines.get(i + 1).startsWith("import ");
      if (!onImport && !SYNTAX_ERROR.matcher(line).find()) {
        return false;
      }
    }
    return any;
  }

  // Whether every error shown is on one file and line: javac's cascade from one bad line (run 24:
  // a prose bullet in a test gave eight "illegal character" errors, all on line 219).
  private boolean oneLine() {
    return firstErrors.size() == SHOWN
        && firstErrors.stream().map(e -> e.replaceFirst(": error.*", "")).distinct().count() == 1;
  }

  /**
   * One line for the report, such as {@code "tests don't compile, 7 errors"}.
   *
   * @return the description
   */
  String describe() {
    String step =
        switch (stage) {
          case SETUP -> "dependencies or build setup fail";
          case CODE -> "the app's code doesn't compile";
          case TESTS -> "only tests don't compile";
          case BUNDLE -> "compiles; a build step fails";
          case LATER -> "compiles; a later step fails";
          case COVERAGE -> "all tests pass; coverage is";
          default -> "passes";
        };
    if (stage == PASSED || errors == 0) {
      return step;
    }
    if (stage == COVERAGE) {
      return step + " " + errors + (errors == 1 ? " point" : " points") + " short";
    }
    boolean tests =
        stage == LATER
            && firstErrors.stream().anyMatch(e -> e.startsWith("FAILED ") || e.startsWith("× "));
    String unit = tests ? " failed test" : " error line";
    return step + ", " + errors + unit + (errors == 1 ? "" : "s");
  }

  // Gradle's failure summary repeats javac's lines, indented: compare stripped lines.
  private static List<String> distinct(String output, Pattern pattern) {
    Set<String> lines = new LinkedHashSet<>();
    output
        .lines()
        .map(String::strip)
        .filter(l -> pattern.matcher(l).find())
        .forEach(l -> lines.add(ABSOLUTE_PREFIX.matcher(l).replaceFirst("")));
    return new ArrayList<>(lines);
  }

  private static List<String> first(List<String> lines) {
    return List.copyOf(lines.subList(0, Math.min(SHOWN, lines.size())));
  }
}

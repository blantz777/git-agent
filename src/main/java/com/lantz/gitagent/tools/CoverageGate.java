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
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * A generated app's coverage gate, from the repair loop's side: whether a build failed only on it,
 * and which tests to write when it did. The gate itself is in the scaffold ({@link Scaffolds}: a
 * JaCoCo rule for the backend, Vitest thresholds for the web app); this reads what it prints and
 * finds the files no test covers, so a round writes their tests instead of rewriting code that
 * works.
 */
final class CoverageGate {

  /** New tests one repair round writes at most (each is one coder call). */
  static final int MAX_NEW_TESTS = 5;

  /** The gate's own failure lines, for the report. */
  static final Pattern GATE_LINE =
      Pattern.compile("Rule violated for bundle|Coverage for \\w+ \\([\\d.]+%\\) does not meet");

  // JaCoCo: "Rule violated for bundle shop-api: lines covered ratio is 0.72, but expected minimum
  // is 0.80".
  private static final Pattern JACOCO =
      Pattern.compile("covered ratio is ([\\d.]+), but expected minimum is ([\\d.]+)");

  // Vitest: "ERROR: Coverage for lines (26.48%) does not meet global threshold (60%)".
  private static final Pattern VITEST =
      Pattern.compile(
          "Coverage for \\w+ \\(([\\d.]+)%\\) does not meet [\\w ]*threshold \\(([\\d.]+)%\\)");

  // TypeScript that runs (not only types): a function, class, variable or arrow.
  private static final Pattern TS_CODE =
      Pattern.compile("\\b(?:function|class|const|let|var)\\b|=>");

  // A Java class (not an interface, record or enum).
  private static final Pattern JAVA_CLASS = Pattern.compile("\\bclass\\s+\\w+");

  // Packages of data and wiring, which tests of the services and controllers cover in passing.
  private static final Set<String> JAVA_DATA_PACKAGES =
      Set.of(
          "model",
          "models",
          "entity",
          "entities",
          "domain",
          "dto",
          "dtos",
          "repository",
          "repositories",
          "config",
          "configuration");

  private static final Set<String> TS_ENTRY_FILES =
      Set.of("src/main.tsx", "src/main.ts", "src/setupTests.ts", "src/setupTests.tsx");

  private CoverageGate() {}

  /**
   * How far below its minimum the coverage gate found the tests, in whole percentage points
   * (rounded up), the largest gap if several metrics fall short.
   *
   * @param buildOutput the build's output
   * @return the points short, or 0 if the gate didn't fail
   */
  static int shortfall(String buildOutput) {
    if (buildOutput == null) {
      return 0;
    }
    double gap = 0;
    Matcher j = JACOCO.matcher(buildOutput);
    while (j.find()) {
      gap = Math.max(gap, 100 * (Double.parseDouble(j.group(2)) - Double.parseDouble(j.group(1))));
    }
    Matcher v = VITEST.matcher(buildOutput);
    while (v.find()) {
      gap = Math.max(gap, Double.parseDouble(v.group(2)) - Double.parseDouble(v.group(1)));
    }
    // 1e-9: 0.80 - 0.72 is 0.0800000000000001 in doubles (and a gap of 0 stays 0).
    return (int) Math.ceil(gap - 1e-9);
  }

  /**
   * The app's files with code worth testing that no test names, largest first (each covers the most
   * lines). A test names a file by its stem as a whole word: {@code DataTable} in an import, {@code
   * RoleServiceImpl} in an {@code @InjectMocks} field.
   *
   * @param files the project's files
   * @return the untested files
   */
  static List<String> untested(Map<String, String> files) {
    List<String> tests =
        files.entrySet().stream()
            .filter(e -> AppGenerator.isTestFile(e.getKey()) && e.getValue() != null)
            .map(Map.Entry::getValue)
            .toList();
    return files.entrySet().stream()
        .filter(e -> e.getValue() != null && testable(e.getKey(), e.getValue()))
        .filter(e -> tests.stream().noneMatch(t -> names(t, stem(e.getKey()))))
        .sorted(
            Comparator.comparingInt((Map.Entry<String, String> e) -> e.getValue().length())
                .reversed())
        .map(Map.Entry::getKey)
        .toList();
  }

  /**
   * Where the test of a file goes, following the app's own layout: under {@code src/__tests__/}
   * mirroring {@code src/} when the app keeps its tests there, else beside the file; a Java class's
   * test is {@code src/test/java/…/XTest.java}.
   *
   * @param source the file to test
   * @param files the project's files
   * @return the test's path
   */
  static String testPath(String source, Map<String, String> files) {
    if (source.startsWith("src/main/java/")) {
      return "src/test/java/"
          + source.substring("src/main/java/".length()).replaceFirst("\\.java$", "Test.java");
    }
    int dot = source.lastIndexOf('.');
    String withSuffix = source.substring(0, dot) + ".test" + source.substring(dot);
    boolean mirrored = files.keySet().stream().anyMatch(p -> p.startsWith("src/__tests__/"));
    return mirrored && source.startsWith("src/")
        ? "src/__tests__/" + withSuffix.substring("src/".length())
        : withSuffix;
  }

  /**
   * The tests a round writes for the gate: up to {@link #MAX_NEW_TESTS} untested files, largest
   * first, each mapped from its new test's path.
   *
   * @param files the project's files
   * @return test path → the file it tests
   */
  static Map<String, String> newTests(Map<String, String> files) {
    return newTests(files, "");
  }

  /**
   * The tests a round writes or extends for the gate: up to {@link #MAX_NEW_TESTS}, first new tests
   * of the untested files, then the existing tests of the files the build reports least covered
   * ({@link #underCovered}).
   *
   * @param files the project's files
   * @param buildOutput the build's output
   * @return test path → the file it tests
   */
  static Map<String, String> newTests(Map<String, String> files, String buildOutput) {
    Map<String, String> tests = new LinkedHashMap<>();
    List<String> sources = new ArrayList<>(untested(files));
    sources.addAll(underCovered(buildOutput, files));
    for (String source : sources) {
      if (tests.size() == MAX_NEW_TESTS) {
        break;
      }
      tests.putIfAbsent(existingTest(source, files), source);
    }
    return tests;
  }

  // JaCoCo, as the scaffold's report task prints it: "COVERAGE src/main/java/p/A.java missed 12 of
  // 40 lines".
  private static final Pattern JACOCO_CLASS =
      Pattern.compile("(?m)^COVERAGE (\\S+) missed (\\d+) of (\\d+) lines");

  // Vitest's text table: "  AthletesPage.tsx |   40.00 |   30.00 |   50.00 |   40.00 | 12-40".
  private static final Pattern VITEST_ROW =
      Pattern.compile(
          "(?m)^\\s*([\\w.-]+\\.tsx?)\\s*\\|\\s*[\\d.]+\\s*\\|\\s*[\\d.]+\\s*\\|\\s*[\\d.]+"
              + "\\s*\\|\\s*([\\d.]+)\\s*\\|");

  /**
   * The tested files the build reports missing lines in, most lines missed first: JaCoCo's lines
   * from the scaffold's report task, or Vitest's coverage table (lines missed estimated from the
   * file's length). Run 38: every class had a test, so a round looking only for untested files
   * found nothing to do at 70% of an 80% gate.
   *
   * @param buildOutput the build's output
   * @param files the project's files
   * @return the files, worst first; none that no test covers ({@link #untested})
   */
  static List<String> underCovered(String buildOutput, Map<String, String> files) {
    Map<String, Double> missed = new LinkedHashMap<>();
    String output = buildOutput == null ? "" : buildOutput;
    Matcher j = JACOCO_CLASS.matcher(output);
    while (j.find()) {
      // A class that isn't one of the files is left out below, where it has no content to test.
      missed.merge(j.group(1), Double.parseDouble(j.group(2)), Double::sum);
    }
    Matcher v = VITEST_ROW.matcher(output);
    while (v.find()) {
      double share = 1 - Double.parseDouble(v.group(2)) / 100;
      String path = byName(v.group(1), files);
      if (share > 0 && path != null) {
        missed.merge(
            path, share * Objects.requireNonNull(files.get(path)).lines().count(), Double::sum);
      }
    }
    List<String> untested = untested(files);
    return missed.entrySet().stream()
        .filter(e -> testable(e.getKey(), Objects.requireNonNullElse(files.get(e.getKey()), "")))
        .filter(e -> !untested.contains(e.getKey()))
        .sorted(Map.Entry.<String, Double>comparingByValue().reversed())
        .map(Map.Entry::getKey)
        .toList();
  }

  // What the build says about a file's coverage, for the plan line.
  private static String coverageOf(String source, String buildOutput) {
    String output = buildOutput == null ? "" : buildOutput;
    Matcher j = JACOCO_CLASS.matcher(output);
    while (j.find()) {
      if (j.group(1).equals(source)) {
        return "missed " + j.group(2) + " of " + j.group(3) + " lines";
      }
    }
    String name = source.substring(source.lastIndexOf('/') + 1);
    Matcher v = VITEST_ROW.matcher(output);
    while (v.find()) {
      if (v.group(1).equals(name)) {
        return new java.math.BigDecimal(v.group(2)).stripTrailingZeros().toPlainString()
            + "% of its lines run";
      }
    }
    return "some lines no test runs";
  }

  // The app's file with this name, if only one has it (Vitest's table shows names under folders).
  private static @Nullable String byName(String name, Map<String, String> files) {
    List<String> matches = files.keySet().stream().filter(p -> p.endsWith("/" + name)).toList();
    return matches.size() == 1 ? matches.get(0) : null;
  }

  // The test a file already has, by the usual path or a test file named after it; else where its
  // new test goes.
  private static String existingTest(String source, Map<String, String> files) {
    String usual = testPath(source, files);
    if (files.containsKey(usual)) {
      return usual;
    }
    String stem = stem(source);
    return files.keySet().stream()
        .filter(AppGenerator::isTestFile)
        .filter(t -> stem(t).equals(stem) || stem(t).equals(stem + "Test"))
        .sorted()
        .findFirst()
        .orElse(usual);
  }

  /**
   * The round's plan lines for the report: one per new test.
   *
   * @param files the project's files
   * @return the numbered lines, each starting on a new line; empty if every file is tested
   */
  static String repairLines(Map<String, String> files) {
    return repairLines(files, "");
  }

  /**
   * The round's plan lines: one per test to write ({@link #untested}) or extend ({@link
   * #underCovered}).
   *
   * @param files the project's files
   * @param buildOutput the build's output
   * @return the numbered lines, each starting on a new line; empty if there is nothing to do
   */
  static String repairLines(Map<String, String> files, String buildOutput) {
    StringBuilder sb = new StringBuilder();
    List<Map.Entry<String, String>> tests =
        new ArrayList<>(newTests(files, buildOutput).entrySet());
    for (int i = 0; i < tests.size(); i++) {
      String test = tests.get(i).getKey();
      String source = tests.get(i).getValue();
      sb.append('\n').append(i + 1).append(". ").append(test);
      if (files.containsKey(test)) {
        sb.append(" — add tests for the lines of ")
            .append(source)
            .append(" that no test runs yet (")
            .append(coverageOf(source, buildOutput))
            .append("); keep the tests it has");
      } else {
        sb.append(" — write the test for ")
            .append(source)
            .append(", which no test covers (the build's coverage minimum is not met)");
      }
    }
    return sb.toString();
  }

  // A line reporting a failure: vitest's "FAIL"/"×", Gradle's "FAILED", an error or exception.
  private static final Pattern FAILURE_LINE = Pattern.compile("FAIL|×|[Ee]rror|Exception");

  /**
   * The new tests the build reports failing: a test whose file name ({@code RolesPage.test.tsx},
   * {@code RoleControllerTest.java}, or the class name Gradle prints) is on a failure line.
   *
   * @param buildOutput the build's output
   * @param tests the new tests' paths
   * @return those that failed
   */
  static Set<String> failing(String buildOutput, Collection<String> tests) {
    Set<String> failed = new LinkedHashSet<>();
    List<String> lines =
        (buildOutput == null ? "" : buildOutput)
            .lines()
            .filter(l -> FAILURE_LINE.matcher(l).find())
            .toList();
    for (String test : tests) {
      String name = test.substring(test.lastIndexOf('/') + 1);
      String className = name.endsWith(".java") ? stem(test) : name;
      if (lines.stream().anyMatch(l -> names(l, className))) {
        failed.add(test);
      }
    }
    return failed;
  }

  // ── Helpers ───────────────────────────────────────────────────────────────

  private static boolean testable(String path, String content) {
    if (AppGenerator.isTestFile(path)) {
      return false;
    }
    if (path.startsWith("src/main/java/") && path.endsWith(".java")) {
      String dir = path.substring(0, path.lastIndexOf('/'));
      String pkg = dir.substring(dir.lastIndexOf('/') + 1);
      return JAVA_CLASS.matcher(content).find()
          && !JAVA_DATA_PACKAGES.contains(pkg)
          && !stem(path).endsWith("Application");
    }
    return path.matches("src/.*\\.tsx?")
        && !path.endsWith(".d.ts")
        && !TS_ENTRY_FILES.contains(path)
        && TS_CODE.matcher(content).find();
  }

  private static boolean names(String test, String stem) {
    return Pattern.compile("\\b" + Pattern.quote(stem) + "\\b").matcher(test).find();
  }

  private static String stem(String path) {
    String base = path.substring(path.lastIndexOf('/') + 1);
    int dot = base.indexOf('.');
    return dot > 0 ? base.substring(0, dot) : base;
  }
}

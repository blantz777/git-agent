package com.lantz.gitagent.tools;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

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
    // 1e-9: 0.80 - 0.72 is 0.0800000000000001 in doubles.
    return gap <= 0 ? 0 : (int) Math.ceil(gap - 1e-9);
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
    Map<String, String> tests = new LinkedHashMap<>();
    for (String source : untested(files)) {
      if (tests.size() == MAX_NEW_TESTS) {
        break;
      }
      tests.putIfAbsent(testPath(source, files), source);
    }
    return tests;
  }

  /**
   * The round's plan lines for the report: one per new test.
   *
   * @param files the project's files
   * @return the numbered lines, each starting on a new line; empty if every file is tested
   */
  static String repairLines(Map<String, String> files) {
    StringBuilder sb = new StringBuilder();
    List<Map.Entry<String, String>> tests = new ArrayList<>(newTests(files).entrySet());
    for (int i = 0; i < tests.size(); i++) {
      sb.append('\n')
          .append(i + 1)
          .append(". ")
          .append(tests.get(i).getKey())
          .append(" — write the test for ")
          .append(tests.get(i).getValue())
          .append(", which no test covers (the build's coverage minimum is not met)");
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

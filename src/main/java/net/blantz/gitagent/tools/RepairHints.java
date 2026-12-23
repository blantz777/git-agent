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

import java.util.ArrayList;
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
 * What git-agent reads out of a failed build for the repair rounds: the files the output names,
 * repair lines of its own (a missing class or method, a wrong return type), which files are tests,
 * and the task a test is written or repaired from. Model-free; split from {@link AppGenerator}
 * (git-agent#38).
 */
final class RepairHints {

  private RepairHints() {}

  private static final String TEST_TASK =
      Prompts.text(
          "app-generator/test-task.txt",
          java.util.Map.of("MAX_TESTS_PER_FILE", String.valueOf(AppGenerator.MAX_TESTS_PER_FILE)));

  /** Files a repair round may rewrite; more are dropped, keeping new files and named ones first. */
  static final int MAX_REPAIR_FILES = 10;

  private static final Pattern MISSING_CLASS =
      Pattern.compile("symbol:\\s+class\\s+(\\w+)\\s*\\n\\s*location:\\s+package\\s+([\\w.]+)");

  // javac, for a class used unqualified in the same package: "symbol: class X / location: class
  // T".
  private static final Pattern MISSING_CLASS_IN_CLASS =
      Pattern.compile(
          "symbol:\\s+class\\s+(\\w+)\\s*\\n\\s*location:\\s+(?:class|interface|enum|record)\\s+"
              + "([\\w.]+)");

  // Names an app's own classes have; a test's invented helper (TestData, Fixtures) has none.
  private static final Pattern MAIN_CLASS_NAME =
      Pattern.compile(
          "(Impl|Service|Controller|Repository|Entity|Dto|DTO|Request|Response|Exception|Mapper"
              + "|Config|Configuration|Handler|Advice|Validator)$");

  private static final Pattern PACKAGE_DECL = Pattern.compile("(?m)^package\\s+([\\w.]+)\\s*;");

  /** The package of class {@code name} (simple or qualified), from its file, or {@code null}. */
  static @Nullable String packageOf(String name, Map<String, String> files) {
    String simple = name.substring(name.lastIndexOf('.') + 1);
    for (Map.Entry<String, String> f : files.entrySet()) {
      if (f.getKey().endsWith("/" + simple + ".java") && f.getValue() != null) {
        Matcher p = PACKAGE_DECL.matcher(f.getValue());
        return p.find() ? p.group(1) : null;
      }
    }
    return null;
  }

  /** Whether a Java file is named after, or declares, class {@code name}. */
  static boolean definesClass(Map<String, String> files, String name) {
    Pattern decl =
        Pattern.compile("\\b(?:class|interface|enum|record)\\s+" + Pattern.quote(name) + "\\b");
    for (Map.Entry<String, String> f : files.entrySet()) {
      if (f.getKey().endsWith(".java")
          && (f.getKey().endsWith("/" + name + ".java")
              || (f.getValue() != null && decl.matcher(f.getValue()).find()))) {
        return true;
      }
    }
    return false;
  }

  /**
   * Plan lines creating each class javac reports missing from one of the app's own packages
   * ("symbol: class X / location: package P"). The planner kept missing them: in run 4 three rounds
   * never created {@code ConflictException} and {@code ValidationException}.
   *
   * @param buildOutput the failed build's output
   * @param javaPackage the app's base package, or {@code null} for a frontend
   * @param files the project's files, to skip classes that already exist
   * @return lines {@code "N. path — create class X: used but missing"}, each on a new line, or
   *     {@code ""}
   */
  static String missingClassLines(
      String buildOutput, @Nullable String javaPackage, Map<String, String> files) {
    if (javaPackage == null || buildOutput == null) {
      return "";
    }
    Set<String> paths = new LinkedHashSet<>();
    Matcher in = MISSING_CLASS_IN_CLASS.matcher(buildOutput);
    while (in.find()) {
      String name = in.group(1);
      String pkg = packageOf(in.group(2), files);
      if (pkg != null
          && MAIN_CLASS_NAME.matcher(name).find()
          && (pkg.equals(javaPackage) || pkg.startsWith(javaPackage + "."))
          && !definesClass(files, name)) {
        String path = "src/main/java/" + pkg.replace('.', '/') + "/" + name + ".java";
        paths.add(
            path
                + " — create class "
                + name
                + " in package "
                + pkg
                + ": the build uses it but no file defines it");
      }
    }
    Matcher m = MISSING_CLASS.matcher(buildOutput);
    while (m.find()) {
      String pkg = m.group(2);
      if (pkg.equals(javaPackage) || pkg.startsWith(javaPackage + ".")) {
        String path = "src/main/java/" + pkg.replace('.', '/') + "/" + m.group(1) + ".java";
        if (!files.containsKey(path)) {
          paths.add(
              path
                  + " — create class "
                  + m.group(1)
                  + " in package "
                  + pkg
                  + ": the build uses it but no file defines it");
        }
      }
    }
    StringBuilder sb = new StringBuilder();
    int n = 900;
    for (String p : paths) {
      sb.append('\n').append(n++).append(". ").append(p);
    }
    return sb.toString();
  }

  // javac: "symbol:   method getErrors()" then "location: variable ex of type Foo" (or "class
  // Foo").
  private static final Pattern MISSING_METHOD =
      Pattern.compile(
          "symbol:\\s+method\\s+(\\w+)\\(([^)]*)\\)\\s*\\R\\s*location:\\s+(?:variable \\w+ of type"
              + "|class|interface|enum|record)\\s+([\\w.]+)");

  /**
   * Plan lines for each method javac reports missing on one of the app's own classes ("symbol:
   * method m() / location: variable x of type T"): a line on {@code T}'s file to add it. In run 10
   * the exception handler called {@code getErrors()} on an exception class without it, and three
   * rounds left that one error.
   *
   * @param buildOutput the failed build's output
   * @param files the project's files, to find the class's source
   * @return lines {@code "N. path — add method m(...)"}, each on a new line, or {@code ""}
   */
  static String missingMethodLines(String buildOutput, Map<String, String> files) {
    if (buildOutput == null) {
      return "";
    }
    Map<String, Set<String>> byFile = new LinkedHashMap<>();
    Matcher m = MISSING_METHOD.matcher(buildOutput);
    while (m.find()) {
      String type = m.group(3).replaceAll("<.*", "");
      String simple = type.substring(type.lastIndexOf('.') + 1);
      for (String path : files.keySet()) {
        if (path.endsWith("/" + simple + ".java") && !isTestFile(path)) {
          byFile
              .computeIfAbsent(path, k -> new LinkedHashSet<>())
              .add(m.group(1) + "(" + m.group(2).strip() + ")");
        }
      }
    }
    StringBuilder sb = new StringBuilder();
    int n = 980;
    for (Map.Entry<String, Set<String>> e : byFile.entrySet()) {
      sb.append('\n')
          .append(n++)
          .append(". ")
          .append(e.getKey())
          .append(" — add the method(s) the build calls on this class but it lacks: ")
          .append(String.join(", ", e.getValue()))
          .append(" (or, if one doesn't belong here, the caller must change)");
    }
    return sb.toString();
  }

  // tsc: "src/App.tsx(123,8): error TS2559: Type '{ children: Element; }' has no properties in
  // common with type 'IntrinsicAttributes'."
  private static final Pattern CHILDREN_REJECTED =
      Pattern.compile(
          "([\\w./-]+\\.[jt]sx)\\((\\d+),(\\d+)\\): error TS2559: Type '\\{ children: [^']*\\}' has no"
              + " properties in common with type 'IntrinsicAttributes'");

  /**
   * Plan lines for a component rendered with children it doesn't take (TS2559 on {@code children}
   * at a JSX tag): the error names the file that renders it, but the fix is the component's own
   * file, found through the renderer's import. In run 14 five repair rounds rewrote {@code App.tsx}
   * around {@code <MainLayout>}, whose {@code MainLayout()} took no props.
   *
   * @param buildOutput the failed build's output
   * @param files the project's files
   * @return lines {@code "N. path — accept and render children"}, each on a new line, or {@code ""}
   */
  static String childrenPropLines(String buildOutput, Map<String, String> files) {
    if (buildOutput == null) {
      return "";
    }
    Map<String, String> components = new LinkedHashMap<>();
    Matcher m = CHILDREN_REJECTED.matcher(buildOutput);
    while (m.find()) {
      String renderer = m.group(1);
      String content = files.get(renderer);
      if (content == null) {
        continue;
      }
      List<String> lines = content.lines().toList();
      int row = Integer.parseInt(m.group(2)) - 1;
      int col = Integer.parseInt(m.group(3)) - 1;
      if (row >= lines.size() || col >= lines.get(row).length()) {
        continue;
      }
      Matcher tag = Pattern.compile("<?([A-Z][\\w$]*)").matcher(lines.get(row).substring(col));
      if (!tag.lookingAt()) {
        continue;
      }
      String name = tag.group(1);
      String file = importedFile(renderer, content, name, files);
      if (file != null) {
        components.putIfAbsent(file, name + " (rendered with children in " + renderer + ")");
      }
    }
    StringBuilder sb = new StringBuilder();
    int n = 990;
    for (Map.Entry<String, String> e : components.entrySet()) {
      sb.append('\n')
          .append(n++)
          .append(". ")
          .append(e.getKey())
          .append(" — ")
          .append(e.getValue())
          .append(": add a children: React.ReactNode prop and render {children} in it");
    }
    return sb.toString();
  }

  // tsc: "src/pages/P.tsx(56,20): error TS2345: Argument of type 'A[]' is not assignable to
  // parameter of type 'SetStateAction<B[]>'." (or TS2322 "Type 'A' is not assignable to type 'B'").
  private static final Pattern NOT_ASSIGNABLE =
      Pattern.compile(
          "([\\w./-]+\\.[jt]sx?)\\((\\d+),\\d+\\): error TS(?:2345|2322): (?:Argument of type|Type)"
              + " '([^']+)' is not assignable to (?:parameter of )?type '([^']+)'");

  private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z_$][\\w$]*");

  /**
   * Plan lines for a function whose declared return type is the one a caller can't use: tsc reports
   * the caller, where a value from {@code const x = await f(…)} doesn't fit, but when the imported
   * {@code f} is declared to return exactly that type the fix is likely {@code f}'s file. In run 16
   * four repair rounds rewrote {@code DepartmentDetailPage.tsx} while {@code
   * getEmployeesByDepartment} in {@code departmentService.ts} was declared to return {@code
   * DepartmentResponse[]}.
   *
   * @param buildOutput the failed build's output
   * @param files the project's files
   * @return lines {@code "N. path — check f's return type"}, each on a new line, or {@code ""}
   */
  static String returnTypeLines(String buildOutput, Map<String, String> files) {
    if (buildOutput == null) {
      return "";
    }
    Map<String, String> callees = new LinkedHashMap<>();
    Matcher m = NOT_ASSIGNABLE.matcher(buildOutput);
    while (m.find()) {
      String caller = m.group(1);
      String content = Objects.requireNonNullElse(files.get(caller), "");
      List<String> lines = content.lines().toList();
      int row = Integer.parseInt(m.group(2)) - 1;
      if (row >= lines.size()) {
        continue;
      }
      String actual = m.group(3);
      String wanted = m.group(4).replaceFirst("^SetStateAction<(.*)>$", "$1");
      Matcher id = IDENTIFIER.matcher(lines.get(row));
      while (id.find()) {
        Matcher def =
            Pattern.compile(
                    "(?:const|let|var)\\s+"
                        + Pattern.quote(id.group())
                        + "\\s*=\\s*(?:await\\s+)?([A-Za-z_$][\\w$]*)\\s*\\(")
                .matcher(content);
        if (!def.find()) {
          continue;
        }
        String fn = def.group(1);
        String file = importedFile(caller, content, fn, files);
        String hookFile = "void".equals(actual) ? hookFile(caller, content, fn, files) : null;
        if (hookFile != null) {
          // Run 21: a hook's fetchRecord set state and returned nothing; the page awaited it.
          callees.putIfAbsent(
              hookFile,
              fn
                  + " returns nothing (void), but "
                  + caller
                  + " line "
                  + (row + 1)
                  + " uses its result as "
                  + wanted
                  + ": make "
                  + fn
                  + " also return the value it loads (keep setting its state)");
        } else if (file != null && declaresReturn(files.get(file), fn, actual)) {
          callees.putIfAbsent(
              file,
              fn
                  + " is declared to return "
                  + actual
                  + ", but "
                  + caller
                  + " line "
                  + (row + 1)
                  + " needs "
                  + wanted
                  + ": if its name or URL means "
                  + wanted
                  + ", fix its return type here");
        }
      }
    }
    StringBuilder sb = new StringBuilder();
    int n = 980;
    for (Map.Entry<String, String> e : callees.entrySet()) {
      sb.append('\n')
          .append(n++)
          .append(". ")
          .append(e.getKey())
          .append(" — ")
          .append(e.getValue());
    }
    return sb.toString();
  }

  /**
   * The file of the hook {@code fn} is destructured from in {@code content} ({@code const { fn } =
   * useThing(…)}), or {@code null}.
   */
  static @Nullable String hookFile(
      String caller, String content, String fn, Map<String, String> files) {
    Matcher m =
        Pattern.compile(
                "(?:const|let)\\s*\\{[^}]*\\b"
                    + Pattern.quote(fn)
                    + "\\b[^}]*\\}\\s*=\\s*(use[A-Z][\\w$]*)\\s*\\(")
            .matcher(content);
    return m.find() ? importedFile(caller, content, m.group(1), files) : null;
  }

  /** Whether {@code fn}'s declaration in {@code content} names {@code type} as its return. */
  static boolean declaresReturn(@Nullable String content, String fn, String type) {
    if (content == null) {
      return false;
    }
    Matcher decl =
        Pattern.compile(
                "(?:function\\s+"
                    + Pattern.quote(fn)
                    + "\\s*(?:<[^>]*>)?\\(|(?:const|let)\\s+"
                    + Pattern.quote(fn)
                    + "\\s*=\\s*(?:async\\s*)?\\()[^{]*?\\)\\s*:\\s*([^{=]+?)\\s*(?:\\{|=>)")
            .matcher(content);
    if (!decl.find()) {
      return false;
    }
    String declared = decl.group(1).replaceAll("\\s+", "");
    String bare = type.replaceAll("\\s+", "");
    return declared.equals(bare) || declared.equals("Promise<" + bare + ">");
  }

  /** The project file {@code renderer} imports {@code name} from, or {@code null}. */
  static @Nullable String importedFile(
      String renderer, String content, String name, Map<String, String> files) {
    Matcher imp =
        Pattern.compile(
                "import\\s+(?:[\\w$]+\\s*,\\s*)?(?:\\{[^}]*\\b"
                    + Pattern.quote(name)
                    + "\\b[^}]*\\}|"
                    + Pattern.quote(name)
                    + ")\\s+from\\s+['\"]([^'\"]+)['\"]")
            .matcher(content);
    if (!imp.find()) {
      return null;
    }
    String spec = imp.group(1);
    String base;
    if (spec.startsWith("@/")) {
      base = "src/" + spec.substring(2);
    } else if (spec.startsWith(".")) {
      String dir = renderer.contains("/") ? renderer.substring(0, renderer.lastIndexOf('/')) : "";
      base = java.nio.file.Path.of(dir, spec).normalize().toString();
    } else {
      return null;
    }
    for (String ext : List.of("", ".tsx", ".ts", ".jsx", ".js", "/index.tsx", "/index.ts")) {
      if (files.containsKey(base + ext)) {
        return base + ext;
      }
    }
    return null;
  }

  /**
   * Plan lines for every project file the build output names, so a file with errors is repaired
   * even when the planner leaves it out. In run 5 the web planner's answer named no file it could
   * parse, the round was skipped, and tsc's errors in {@code EmployeeDetailPage.tsx} stayed. {@link
   * #parseActions} keeps the planner's own line for a file it also listed.
   *
   * @param buildOutput the failed build's output
   * @param files the project's files (repo-relative paths)
   * @return lines {@code "N. path — fix the errors the build output reports in this file"}, each on
   *     a new line, or {@code ""}
   */
  static String namedFileLines(String buildOutput, Map<String, String> files) {
    if (buildOutput == null) {
      return "";
    }
    StringBuilder sb = new StringBuilder();
    int n = 950;
    for (String path : files.keySet()) {
      // A bare name like package.json turns up in npm's own output: a top-level file counts only
      // as a compiler location (names()).
      if (buildOutput.lines().anyMatch(l -> names(l, path))) {
        sb.append('\n')
            .append(n++)
            .append(". ")
            .append(path)
            .append(" — fix the errors the build output reports in this file");
      }
    }
    return sb.toString();
  }

  /**
   * The project files an error line of the build output names (a line with the word {@code error},
   * such as javac's {@code Foo.java:12: error:} or tsc's {@code foo.ts(3,4): error TS2345}).
   * Warning lines don't count.
   *
   * @param buildOutput the failed build's output
   * @param files the project's files (repo-relative paths)
   * @return the paths, in project order
   */
  static Set<String> errorFiles(String buildOutput, Map<String, String> files) {
    Set<String> found = new LinkedHashSet<>();
    if (buildOutput == null) {
      return found;
    }
    List<String> lines = buildOutput.lines().toList();
    for (String path : files.keySet()) {
      if (lines.stream()
          .anyMatch(
              l ->
                  names(l, path)
                      && (ERROR_WORD.matcher(l.replace(path, "")).find()
                          || VITEST_FAILING_FILE.matcher(l).find()
                          || failedTest(l)))) {
        found.add(path);
      }
    }
    return found;
  }

  /**
   * Whether a build-output line names a project file: a path with a folder anywhere in it, or a
   * top-level file (no folder) only as a compiler location, {@code tsconfig.json(25,18):} or {@code
   * build.gradle.kts:12:}. Run 8's web build stopped at one error in {@code tsconfig.json}, which
   * no repair line named, so the planner rewrote an unrelated page twice.
   *
   * @param line one line of build output
   * @param path a repo-relative path
   * @return {@code true} if the line names the file
   */
  static boolean names(String line, String path) {
    if (path.indexOf('/') > 0) {
      return line.contains(path);
    }
    return Pattern.compile("(^|[\\s/'\"])" + Pattern.quote(path) + "[(:]\\d").matcher(line).find();
  }

  /**
   * Whether a line is one of Gradle's failed tests ({@code BuildRepairs.withTestFailures}) the test
   * itself can fix: not a context that failed to load, which the app's code causes. Run 41: these
   * say {@code AssertionError}, never "error" as a word, so a round of only failing tests asked the
   * planner, which rewrote five templated files.
   */
  private static boolean failedTest(String line) {
    return line.startsWith("FAILED ") && !line.contains("ApplicationContext");
  }

  /** "error" as a word outside the path (a file named ErrorAlert.tsx doesn't make a line one). */
  private static final Pattern ERROR_WORD = Pattern.compile("\\berror\\b");

  // Vitest names a failing test file without the word "error": " FAIL  src/a.test.tsx > A > b"
  // or " ❯ src/a.test.tsx (6 tests | 2 failed)" (run 37: five rounds fixed one or two of six).
  private static final Pattern VITEST_FAILING_FILE =
      Pattern.compile("^\\s*FAIL\\s|\\(\\d+ tests? \\| \\d+ failed\\)");

  /**
   * Whether a path is a test: under {@code src/test/}, in a {@code __tests__} folder, or named
   * {@code *.test.*} / {@code *.spec.*}.
   *
   * @param path a repo-relative path
   * @return {@code true} for a test file
   */
  static boolean isTestFile(String path) {
    String name = path.substring(path.lastIndexOf('/') + 1);
    return path.startsWith("src/test/")
        || path.contains("/src/test/")
        || path.startsWith("__tests__/")
        || path.contains("/__tests__/")
        || name.contains(".test.")
        || name.contains(".spec.");
  }

  /**
   * Plan lines repairing only the failing tests, used instead of the planner when every error is in
   * a test. In run 6 both apps' code compiled but their tests called {@code findAll()} on a service
   * with {@code listAll()} and {@code new ApiException(404, …)} on a constructor taking the message
   * first; three planner rounds rewrote the code and never the tests.
   *
   * @param tests the test files with errors
   * @return lines {@code "N. path — fix this test to match the code"}, each on a new line
   */
  // A failed test's first app frame, as BuildRepairs.testFailures writes it:
  // "(at com.example.x.service.FooService.tailor(FooService.java:144))".
  private static final Pattern APP_FRAME =
      Pattern.compile("\\(at ([\\w$.]+)\\.[\\w$<>]+\\((\\w+)\\.java:(\\d+)\\)\\)");

  /**
   * Repair lines for the app's main source files the failed tests stop in (their first app frame),
   * numbered after the test lines. A tests-only round may change the tests alone; after one that
   * didn't help, the fault may be in the code the tests run, which the tests may be right about
   * (run 86: three rounds rewrote the tests of a service that read its fields from the response
   * envelope instead of the answer).
   *
   * @param output the failed build's output
   * @param files the project's files
   * @param numbered how many repair lines come before these
   * @return the lines, or empty when no frame is in a main source file
   */
  static String codeFrameLines(String output, Map<String, String> files, int numbered) {
    Map<String, String> frames = new LinkedHashMap<>();
    Matcher m = APP_FRAME.matcher(output);
    while (m.find()) {
      String type = m.group(1).replaceFirst("\\$.*$", "");
      String path = "src/main/java/" + type.replace('.', '/') + ".java";
      if (files.containsKey(path) && path.endsWith("/" + m.group(2) + ".java")) {
        frames.putIfAbsent(path, m.group(2) + ".java:" + m.group(3));
      }
    }
    StringBuilder sb = new StringBuilder();
    int n = numbered + 1;
    for (Map.Entry<String, String> e : frames.entrySet()) {
      sb.append('\n')
          .append(n++)
          .append(". ")
          .append(e.getKey())
          .append(" — the failing tests stop in this code (")
          .append(e.getValue())
          .append(
              "); if what they expect is what the app should do, fix this code, else leave it"
                  + " as it is");
    }
    return sb.toString();
  }

  /**
   * A hint for a test repair whose output has Mockito's strict-stubbing mismatch: the stub's
   * arguments don't match the call (run 86: an overloaded method stubbed with a bare {@code
   * any()}), and a catch-all in the code may have rewrapped the test's own exception.
   *
   * @param output the failed build's output
   * @return the hint, or empty
   */
  static String stubbingHint(String output) {
    return (output.contains("Strict stubbing argument mismatch")
            ? "\n\nMockito's \"Strict stubbing argument mismatch\" means a stub's arguments don't"
                + " match the call the code makes: compare them with the invocation Mockito shows. For"
                + " an overloaded method stub with a typed matcher (any(Object.class), any(Foo.class)),"
                + " never a bare any(). A catch-all in the code may have rewrapped this as another"
                + " error (a 502, \"service unavailable\"): the stub is still the cause."
            : "")
        + (output.contains("TurboModuleRegistry.getEnforcing")
                || output.contains("mockResolvedValue is not a function")
            ? "\n\n" + RN_MOCK_HINT
            : "");
  }

  /**
   * Runs 87 and 90: a mobile test mocked all of react-native to stub Share; the spread of {@code
   * requireActual('react-native')} loaded DevMenu, which Jest lacks, or the mock wasn't a jest.fn.
   */
  static final String RN_MOCK_HINT =
      "Never jest.mock('react-native', ...): spreading jest.requireActual('react-native') loads"
          + " native modules Jest doesn't have (\"TurboModuleRegistry.getEnforcing(...): 'DevMenu'"
          + " could not be found\"). To stub one React Native API, spy on it in the test: `import"
          + " { Share } from 'react-native'; jest.spyOn(Share, 'share').mockResolvedValue({"
          + " action: Share.sharedAction });`, and restore it with jest.restoreAllMocks() in"
          + " afterEach.";

  static String testRepairLines(Set<String> tests) {
    StringBuilder sb = new StringBuilder();
    int n = 1;
    for (String t : tests) {
      sb.append('\n')
          .append(n++)
          .append(". ")
          .append(t)
          .append(" — fix this test to call the code as it is declared");
    }
    return sb.toString();
  }

  /** Characters of code-under-test text one test repair gets. */
  static final int CODE_UNDER_TEST_CHARS = 24_000;

  /**
   * The full text of the app's (non-test) files a test refers to, by file stem as a whole word
   * ({@code DepartmentServiceImpl}, {@code models}), so the coder sees every method and
   * constructor, including those an outline leaves out (a repository interface's methods, a
   * TypeScript constructor). Files that don't fit {@link #CODE_UNDER_TEST_CHARS} are left out.
   *
   * @param testPath the test being repaired
   * @param files the project's files
   * @return the file blocks, or a note that none was found
   */
  static String codeUnderTest(String testPath, Map<String, String> files) {
    String test = files.getOrDefault(testPath, "");
    StringBuilder sb = new StringBuilder();
    for (Map.Entry<String, String> e : files.entrySet()) {
      String path = e.getKey();
      if (isTestFile(path) || !refersTo(test, path)) {
        continue;
      }
      String block =
          AppGenerator.FILE_MARKER
              + path
              + " ===\n"
              + e.getValue().strip()
              + "\n"
              + AppGenerator.END_MARKER
              + "\n\n";
      if (sb.length() + block.length() <= CODE_UNDER_TEST_CHARS) {
        sb.append(block);
      }
    }
    return sb.isEmpty()
        ? "(no app file found by name; see the declarations above)\n"
        : sb.toString();
  }

  /**
   * The coder's task for a new test, written after the app's code compiles: the full text of the
   * class the test is named for ({@code DepartmentServiceTest} → {@code DepartmentService}, {@code
   * DepartmentServiceImpl}) and of the app files that code refers to, so the test calls what
   * exists. Until run 24 tests were written from the plan and invented methods ({@code
   * getStatus()}, {@code isList()}, {@code findByTitleIgnoreCase}).
   *
   * @param testPath the test to write
   * @param files the app's files so far
   * @return the task
   */
  static String testTask(String testPath, Map<String, String> files) {
    String subject = testSubject(testPath);
    StringBuilder seed = new StringBuilder(subject);
    files.forEach(
        (path, content) -> {
          if (!isTestFile(path) && stemOf(path).startsWith(subject) && content != null) {
            seed.append('\n').append(content);
          }
        });
    Map<String, String> withSeed = new LinkedHashMap<>(files);
    withSeed.put(testPath, seed.toString());
    return String.format(TEST_TASK, codeUnderTest(testPath, withSeed), testPath);
  }

  /**
   * The name of what a test covers: its file stem without {@code Test}, {@code Tests}, {@code
   * .test} or {@code .spec}.
   *
   * @param testPath the test
   * @return the subject's name
   */
  static String testSubject(String testPath) {
    return stemOf(testPath).replaceAll("(\\.test|\\.spec|Tests?)$", "");
  }

  private static String stemOf(String path) {
    String base = path.substring(path.lastIndexOf('/') + 1);
    return base.replaceAll("\\.[^.]+$", "");
  }

  /**
   * The generation layer a file belongs to ({@link PlanText#generationOrder}), by name: files of
   * one layer are compiled together before the next is written ({@link LayerCheck}).
   *
   * @param path the file
   * @return the layer's name
   */
  static String layerName(String path) {
    return LAYER_NAMES.get(PlanText.generationRank(path));
  }

  private static final List<String> LAYER_NAMES =
      List.of(
          "config",
          "types",
          "repositories, clients and utilities",
          "services and hooks",
          "controllers and components",
          "pages and other code",
          "seeders",
          "app",
          "entry point",
          "tests");

  private static boolean refersTo(String text, String path) {
    String base = path.substring(path.lastIndexOf('/') + 1);
    int dot = base.lastIndexOf('.');
    String stem = dot > 0 ? base.substring(0, dot) : base;
    return stem.length() > 2
        && Pattern.compile("\\b" + Pattern.quote(stem) + "\\b").matcher(text).find();
  }

  /**
   * Drops the actions on templated files, unless the build names the file in an error.
   *
   * @param actions the planned actions
   * @param templated the templated files
   * @param failing the files the build output names in errors
   * @return the actions to keep; {@code actions} itself when none is dropped
   */
  static List<AppGenerator.Action> withoutTemplated(
      List<AppGenerator.Action> actions, Set<String> templated, Set<String> failing) {
    List<AppGenerator.Action> kept =
        actions.stream()
            .filter(a -> !templated.contains(a.path()) || failing.contains(a.path()))
            .toList();
    return kept.size() == actions.size() ? actions : kept;
  }

  /**
   * Keeps a repair round small: at most {@link #MAX_REPAIR_FILES} actions, new files and files the
   * build output names first, in plan order. Run 4's third round rewrote 31 files and fixed
   * nothing.
   *
   * @param actions the planned actions
   * @param buildOutput the failed build's output
   * @param files the project's files
   * @return the actions to carry out
   */
  static List<AppGenerator.Action> focus(
      List<AppGenerator.Action> actions, String buildOutput, Map<String, String> files) {
    if (actions.size() <= MAX_REPAIR_FILES) {
      return actions;
    }
    String output = buildOutput == null ? "" : buildOutput;
    List<AppGenerator.Action> first = new ArrayList<>();
    List<AppGenerator.Action> rest = new ArrayList<>();
    for (AppGenerator.Action a : actions) {
      boolean named = !files.containsKey(a.path()) || output.contains(a.path());
      (named ? first : rest).add(a);
    }
    first.addAll(rest);
    return List.copyOf(first.subList(0, MAX_REPAIR_FILES));
  }
}

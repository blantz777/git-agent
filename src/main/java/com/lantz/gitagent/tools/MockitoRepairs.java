package com.lantz.gitagent.tools;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Model-free fixes for the Mockito mistakes generated Java tests keep making. In run 17 they were
 * 18 of the API's 36 failing tests: stubs no test path uses ({@code UnnecessaryStubbingException}),
 * a raw value next to a matcher ({@code InvalidUseOfMatchersException}), and a {@code MockMvc} test
 * stubbing with its request object, which the controller only sees as a copy read from JSON, so the
 * stub never matched and the response was empty.
 */
final class MockitoRepairs {

  private MockitoRepairs() {}

  // Mockito's argument matchers.
  private static final Pattern MATCHER =
      Pattern.compile(
          "^(?:(?:org\\.mockito\\.)?(?:ArgumentMatchers|Mockito)\\.)?(?:any\\w*|eq|isA|isNull|isNotNull|notNull|argThat"
              + "|same|refEq|nullable|startsWith|endsWith|contains|matches|\\w+That)\\s*\\(");

  // A mocked call's argument list starts at the last "(": "when(mock.m(", "given(mock.m(",
  // "verify(mock).m(", "verify(mock, times(2)).m(", and a void method's "doThrow(e).when(mock).m(".
  private static final Pattern MOCK_CALL =
      Pattern.compile(
          "\\b(?:when|given)\\(\\s*\\w+\\.\\w+\\(|\\bverify\\(\\s*\\w+\\s*(?:,[^;]*?)?\\)\\s*\\.\\w+\\("
              + "|\\.(?:when|given)\\(\\s*\\w+\\s*\\)\\s*\\.\\w+\\(");

  private static final Pattern IDENTIFIER = Pattern.compile("[a-z]\\w*");

  /**
   * Fixes a mocked call's arguments in the Java tests: in a {@code MockMvc} test, a request object
   * whose class has no {@code equals} becomes {@code any(Type.class)}; then, if any argument is a
   * matcher, the plain ones are wrapped in {@code eq(…)}.
   *
   * @param files the project's files; changed files are updated here
   * @return the changed tests and a note per test
   */
  static ImportFixer.Fixes argumentMatchers(Map<String, String> files) {
    Map<String, String> changed = new LinkedHashMap<>();
    List<String> notes = new ArrayList<>();
    for (Map.Entry<String, String> e : files.entrySet()) {
      String content = e.getValue();
      if (!AppGenerator.isTestFile(e.getKey())
          || !e.getKey().endsWith(".java")
          || content == null
          || !content.contains("org.mockito")) {
        continue;
      }
      boolean mvc = content.contains("MockMvc");
      List<int[]> calls = new ArrayList<>();
      Matcher m = MOCK_CALL.matcher(content);
      while (m.find()) {
        int open = m.end() - 1;
        int close = matchingParen(content, open);
        if (close > open) {
          calls.add(new int[] {open, close});
        }
      }
      String fixed = content;
      boolean usedAny = false;
      boolean usedEq = false;
      boolean unwrapped = false;
      for (int i = calls.size() - 1; i >= 0; i--) {
        int open = calls.get(i)[0];
        int close = calls.get(i)[1];
        String text = fixed.substring(open + 1, close);
        // Generics' commas aren't argument separators: leave such calls alone.
        List<String> args = text.contains("<") ? List.of() : splitArgs(text);
        if (args.isEmpty()) {
          continue;
        }
        List<String> out = new ArrayList<>();
        boolean anyMatcher = false;
        for (String arg : args) {
          String type = mvc ? requestType(arg, fixed.substring(0, open), files) : null;
          if (type != null) {
            out.add("any(" + type + ".class)");
            usedAny = true;
            anyMatcher = true;
          } else {
            String bare = withoutEqAround(arg);
            unwrapped |= !bare.equals(arg);
            out.add(bare);
            anyMatcher |= MATCHER.matcher(bare).find();
          }
        }
        if (anyMatcher) {
          for (int a = 0; a < out.size(); a++) {
            if (!MATCHER.matcher(out.get(a)).find()) {
              out.set(a, "eq(" + out.get(a) + ")");
              usedEq = true;
            }
          }
        }
        if (!out.equals(args)) {
          fixed = fixed.substring(0, open + 1) + String.join(", ", out) + fixed.substring(close);
        }
      }
      if (fixed.equals(content)) {
        continue;
      }
      if (usedAny) {
        fixed = withStaticImport(fixed, "org.mockito.ArgumentMatchers", "any");
      }
      if (usedEq) {
        fixed = withStaticImport(fixed, "org.mockito.ArgumentMatchers", "eq");
      }
      changed.put(e.getKey(), fixed);
      notes.add(
          e.getKey()
              + ": mocked calls' arguments"
              + (usedAny ? " (any(…) for request objects read from JSON)" : "")
              + (usedEq ? " (eq(…) beside matchers)" : "")
              + (unwrapped ? " (matchers taken out of eq(…))" : ""));
    }
    files.putAll(changed);
    return new ImportFixer.Fixes(changed, notes);
  }

  private static final Pattern EQ_START =
      Pattern.compile("^(?:(?:org\\.mockito\\.)?ArgumentMatchers\\.)?eq\\(");

  // "eq(any(A.class))" or "eq(eq(2L))" → the inner matcher: eq() of a matcher records two.
  private static String withoutEqAround(String arg) {
    String current = arg;
    Matcher eq = EQ_START.matcher(current);
    while (eq.find() && matchingParen(current, eq.end() - 1) == current.length() - 1) {
      String inner = current.substring(eq.end(), current.length() - 1).strip();
      if (!MATCHER.matcher(inner).find()) {
        break;
      }
      current = inner;
      eq = EQ_START.matcher(current);
    }
    return current;
  }

  /**
   * The class of a local variable passed as {@code arg}, if it's one of the app's classes without
   * {@code equals}: a copy read from JSON never equals it.
   */
  static String requestType(String arg, String before, Map<String, String> files) {
    if (!IDENTIFIER.matcher(arg).matches()) {
      return null;
    }
    Matcher d =
        Pattern.compile(
                "\\b(?:([A-Z]\\w*)|var)\\s+"
                    + Pattern.quote(arg)
                    + "\\s*=\\s*(?:new\\s+([A-Z]\\w*))?")
            .matcher(before);
    String type = null;
    while (d.find()) {
      type = d.group(1) != null ? d.group(1) : d.group(2);
    }
    if (type == null) {
      return null;
    }
    for (Map.Entry<String, String> f : files.entrySet()) {
      String body = f.getValue();
      if (f.getKey().endsWith("/" + type + ".java")
          && !AppGenerator.isTestFile(f.getKey())
          && body != null) {
        boolean plainClass =
            Pattern.compile("\\bclass\\s+" + type + "\\b").matcher(body).find()
                && !body.contains("boolean equals(")
                && !body.contains("@Data")
                && !body.contains("@Value")
                && !body.contains("@EqualsAndHashCode");
        return plainClass ? type : null;
      }
    }
    return null;
  }

  // "unnecessary stubbing at com.x.FooTest.method(FooTest.java:42)", added by
  // BuildRepairs.testFailures from Mockito's message.
  private static final Pattern UNNECESSARY =
      Pattern.compile(
          "unnecessary stubbing at ([\\w.$]+)\\.([\\w$]+)\\(([\\w$]+\\.java):(\\d+)\\)");

  private static final Pattern STUB_START =
      Pattern.compile("^(\\s*)(Mockito\\.|BDDMockito\\.)?(when|given|do\\w+)\\(");

  /** Lines a stubbing statement may span, at most. */
  static final int MAX_STUB_LINES = 15;

  /**
   * Removes the stubs Mockito reports as unnecessary: a stub in the test method itself is deleted
   * (that test never needed it); one in shared setup is marked {@code lenient()}, since other tests
   * use it.
   *
   * @param buildOutput the failed build's output, with its "Failed tests" section
   * @param files the project's files; changed files are updated here
   * @return the changed tests and a note per test
   */
  static ImportFixer.Fixes unnecessaryStubs(String buildOutput, Map<String, String> files) {
    Map<String, String> changed = new LinkedHashMap<>();
    List<String> notes = new ArrayList<>();
    Map<String, Map<Integer, String>> byFile = new TreeMap<>();
    Matcher m = UNNECESSARY.matcher(buildOutput == null ? "" : buildOutput);
    while (m.find()) {
      String fqcn = m.group(1);
      String pkg = fqcn.contains(".") ? fqcn.substring(0, fqcn.lastIndexOf('.')) : "";
      String path = "src/test/java/" + pkg.replace('.', '/') + "/" + m.group(3);
      byFile
          .computeIfAbsent(path, k -> new TreeMap<>())
          .put(Integer.parseInt(m.group(4)), m.group(2));
    }
    for (Map.Entry<String, Map<Integer, String>> f : byFile.entrySet()) {
      String content = files.get(f.getKey());
      if (content == null) {
        continue;
      }
      List<String> lines = new ArrayList<>(Arrays.asList(content.split("\n", -1)));
      int deleted = 0;
      int lenient = 0;
      boolean bare = false;
      for (int line : new TreeSet<>(f.getValue().keySet()).descendingSet()) {
        int idx = line - 1;
        Matcher s = idx < lines.size() ? STUB_START.matcher(lines.get(idx)) : null;
        if (s == null || !s.find()) {
          continue;
        }
        if (isTestMethod(content, f.getValue().get(line))) {
          int end = statementEnd(lines, idx);
          if (end >= 0) {
            lines.subList(idx, end + 1).clear();
            deleted++;
          }
        } else if (!"given".equals(s.group(3))) {
          String prefix = s.group(2) == null ? "" : s.group(2);
          lines.set(
              idx,
              s.group(1)
                  + prefix
                  + "lenient()."
                  + lines.get(idx).substring(s.end(1) + prefix.length()));
          lenient++;
          bare |= prefix.isEmpty();
        }
      }
      if (deleted + lenient == 0) {
        continue;
      }
      String fixed = String.join("\n", lines);
      if (bare) {
        fixed = withStaticImport(fixed, "org.mockito.Mockito", "lenient");
      }
      files.put(f.getKey(), fixed);
      changed.put(f.getKey(), fixed);
      notes.add(
          f.getKey()
              + ": unnecessary stubs ("
              + (deleted > 0 ? deleted + " removed" : "")
              + (deleted > 0 && lenient > 0 ? ", " : "")
              + (lenient > 0 ? lenient + " in shared setup marked lenient()" : "")
              + ")");
    }
    return new ImportFixer.Fixes(changed, notes);
  }

  // "@InjectMocks private FooService service = new FooServiceImpl(repo, other);": the initializer
  // runs before Mockito creates the mocks, so it gets nulls, and Mockito leaves a set field alone.
  private static final Pattern INJECT_MOCKS_INIT =
      Pattern.compile(
          "(@InjectMocks\\s+(?:(?:private|protected|public)\\s+)?)[\\w.<>]+(\\s+\\w+)\\s*=\\s*new\\s+"
              + "([\\w.]+)\\s*\\([^;]*\\)\\s*;");

  /**
   * Drops the initializer of an {@code @InjectMocks} field and declares it as the class it
   * constructed, so Mockito builds it with the mocks (run 20: all ten of {@code
   * EmployeeServiceTest}'s tests failed on a null repository).
   *
   * @param files the project's files; changed files are updated here
   * @return the changed tests and a note per test
   */
  static ImportFixer.Fixes injectMocksInitializers(Map<String, String> files) {
    Map<String, String> changed = new LinkedHashMap<>();
    List<String> notes = new ArrayList<>();
    for (Map.Entry<String, String> f : new ArrayList<>(files.entrySet())) {
      if (!f.getKey().startsWith("src/test/") || f.getValue() == null) {
        continue;
      }
      Matcher m = INJECT_MOCKS_INIT.matcher(f.getValue());
      if (!m.find()) {
        continue;
      }
      String fixed = m.replaceAll("$1$3$2;");
      files.put(f.getKey(), fixed);
      changed.put(f.getKey(), fixed);
      notes.add(f.getKey() + ": @InjectMocks field built by Mockito, not by an initializer");
    }
    return new ImportFixer.Fixes(changed, notes);
  }

  // " — verify at com.x.FooTest.m(FooTest.java:9) wants repo.deleteById(…) but the code called
  // repo.findById(1 arg), repo.delete(1 arg)", added by BuildRepairs.unwantedCalls.
  private static final Pattern UNWANTED =
      Pattern.compile(
          "verify at [\\w.$]+\\.[\\w$]+\\(([\\w$]+\\.java):(\\d+)\\) wants (\\w+)\\.(\\w+)\\(…\\)"
              + " but the code called ((?:\\w+\\.\\w+\\(\\d+ args?\\)(?:, )?)+)");

  private static final Pattern CALLED = Pattern.compile("(\\w+)\\.(\\w+)\\((\\d+) args?\\)");

  /** Lines after Mockito's frame to look for the verified call in. */
  static final int VERIFY_LINES = 3;

  /**
   * Where a test verifies a call the code never made but it made a near namesake ({@code
   * deleteById} for {@code delete}, {@code save} for {@code saveAll}), verifies the namesake with
   * {@code any()} arguments and drops the test's {@code doNothing()} stub of the unwanted one (run
   * 20).
   *
   * @param buildOutput the failed build's output, with its "Failed tests" section
   * @param files the project's files; changed files are updated here
   * @return the changed tests and a note per change
   */
  static ImportFixer.Fixes unwantedVerifies(String buildOutput, Map<String, String> files) {
    // Per test, by frame line, last first: an edit then never moves a line still to be fixed.
    Map<String, TreeMap<Integer, String[]>> byFile = new TreeMap<>();
    Matcher m = UNWANTED.matcher(buildOutput == null ? "" : buildOutput);
    while (m.find()) {
      String mock = m.group(3);
      String wanted = m.group(4);
      Map<String, Integer> near = new LinkedHashMap<>();
      Matcher c = CALLED.matcher(m.group(5));
      while (c.find()) {
        String name = c.group(2);
        if (c.group(1).equals(mock)
            && !name.equals(wanted)
            && (name.startsWith(wanted) || wanted.startsWith(name))) {
          near.put(name, Integer.parseInt(c.group(3)));
        }
      }
      String path = testPath(m.group(1), files);
      if (near.size() == 1 && path != null) {
        Map.Entry<String, Integer> to = near.entrySet().iterator().next();
        byFile
            .computeIfAbsent(path, k -> new TreeMap<>())
            .put(
                Integer.parseInt(m.group(2)),
                new String[] {mock, wanted, to.getKey(), String.valueOf(to.getValue())});
      }
    }
    Map<String, String> changed = new LinkedHashMap<>();
    List<String> notes = new ArrayList<>();
    for (Map.Entry<String, TreeMap<Integer, String[]>> f : byFile.entrySet()) {
      List<String> lines = new ArrayList<>(Arrays.asList(files.get(f.getKey()).split("\n", -1)));
      boolean matchers = false;
      int fixedCalls = 0;
      for (Map.Entry<Integer, String[]> e : f.getValue().descendingMap().entrySet()) {
        String[] v = e.getValue();
        int args = Integer.parseInt(v[3]);
        if (verifyNamesake(lines, e.getKey() - 1, v[0], v[1], v[2], args)) {
          fixedCalls++;
          matchers |= args > 0;
        }
      }
      if (fixedCalls == 0) {
        continue;
      }
      String fixed = String.join("\n", lines);
      if (matchers) {
        fixed = withStaticImport(fixed, "org.mockito.ArgumentMatchers", "any");
      }
      files.put(f.getKey(), fixed);
      changed.put(f.getKey(), fixed);
      notes.add(f.getKey() + ": verifies the calls the code makes (" + fixedCalls + ")");
    }
    return new ImportFixer.Fixes(changed, notes);
  }

  // Rewrites ".wanted(…)" at or just after frame to ".name(any(), …)" and drops the method's
  // doNothing() stub of wanted; false if the call isn't there.
  private static boolean verifyNamesake(
      List<String> lines, int frame, String mock, String wanted, String name, int args) {
    String call = "." + wanted + "(";
    int at = -1;
    for (int i = frame; i >= 0 && i < Math.min(lines.size(), frame + VERIFY_LINES); i++) {
      if (lines.get(i).contains(call)) {
        at = i;
        break;
      }
    }
    if (at < 0) {
      return false;
    }
    String line = lines.get(at);
    int start = line.indexOf(call);
    int close = matchingParen(line, start + call.length() - 1);
    if (close < 0) {
      return false;
    }
    String matchers = String.join(", ", Collections.nCopies(args, "any()"));
    lines.set(at, line.substring(0, start) + "." + name + "(" + matchers + line.substring(close));
    String stub = "doNothing().when(" + mock + ")" + call;
    for (int i = at - 1; i >= 0 && !lines.get(i).strip().startsWith("@"); i--) {
      if (lines.get(i).strip().startsWith(stub)) {
        int end = statementEnd(lines, i);
        if (end >= 0) {
          lines.subList(i, end + 1).clear();
        }
        break;
      }
    }
    return true;
  }

  // The test file named, under src/test/java, or null.
  private static String testPath(String fileName, Map<String, String> files) {
    return files.keySet().stream()
        .filter(p -> p.startsWith("src/test/") && p.endsWith("/" + fileName))
        .filter(p -> files.get(p) != null)
        .findFirst()
        .orElse(null);
  }

  // javac: "FooTest.java:146: error: 'void' type not allowed here" (when(mock.voidMethod(…))).
  private static final Pattern VOID_STUB =
      Pattern.compile("(\\S+\\.java):(\\d+): error: 'void' type not allowed here");

  private static final Pattern MOCK_METHOD_CALL =
      Pattern.compile("\\s*(\\w+)\\.(\\w+)\\((.*)\\)\\s*", Pattern.DOTALL);

  private static final Pattern THEN =
      Pattern.compile(
          "\\s*\\.(thenThrow|thenReturn|thenAnswer|willThrow|willReturn|willAnswer)\\((.*)\\)\\s*;\\s*",
          Pattern.DOTALL);

  /**
   * Rewrites a stub of a void method, {@code when(mock.m(a)).thenThrow(e);}, which javac rejects,
   * as {@code doThrow(e).when(mock).m(a);} ({@code doNothing()} for {@code thenReturn}) (run 21: a
   * controller test stubbed the service's void delete).
   *
   * @param buildOutput the failed build's output
   * @param files the project's files; changed files are updated here
   * @return the changed tests and a note per test
   */
  static ImportFixer.Fixes voidStubs(String buildOutput, Map<String, String> files) {
    Map<String, TreeSet<Integer>> byFile = new TreeMap<>();
    Matcher m = VOID_STUB.matcher(buildOutput == null ? "" : buildOutput);
    while (m.find()) {
      for (String path : files.keySet()) {
        if ((m.group(1).equals(path) || m.group(1).endsWith("/" + path))
            && files.get(path) != null) {
          byFile.computeIfAbsent(path, k -> new TreeSet<>()).add(Integer.parseInt(m.group(2)));
        }
      }
    }
    Map<String, String> changed = new LinkedHashMap<>();
    List<String> notes = new ArrayList<>();
    for (Map.Entry<String, TreeSet<Integer>> f : byFile.entrySet()) {
      List<String> lines = new ArrayList<>(Arrays.asList(files.get(f.getKey()).split("\n", -1)));
      Set<String> used = new TreeSet<>();
      for (int line : f.getValue().descendingSet()) {
        String verb = rewriteVoidStub(lines, line - 1);
        if (verb != null) {
          used.add(verb);
        }
      }
      if (used.isEmpty()) {
        continue;
      }
      String fixed = String.join("\n", lines);
      for (String verb : used) {
        fixed =
            withStaticImport(
                fixed,
                verb.startsWith("will") ? "org.mockito.BDDMockito" : "org.mockito.Mockito",
                verb);
      }
      files.put(f.getKey(), fixed);
      changed.put(f.getKey(), fixed);
      notes.add(f.getKey() + ": void methods stubbed with " + String.join("/", used) + "()");
    }
    return new ImportFixer.Fixes(changed, notes);
  }

  // Rewrites the when(…) statement at idx; the do… verb used, or null.
  private static String rewriteVoidStub(List<String> lines, int idx) {
    if (idx < 0 || idx >= lines.size()) {
      return null;
    }
    int end = statementEnd(lines, idx);
    String line = lines.get(idx);
    // Run 24: BDD style too, "given(mock.delete(1L)).willThrow(ex);".
    boolean bdd = line.strip().startsWith("given(");
    String keyword = bdd ? "given(" : "when(";
    int when = line.indexOf(keyword);
    if (end < 0 || when < 0 || !line.substring(0, when).isBlank()) {
      return null;
    }
    String text = String.join("\n", lines.subList(idx, end + 1));
    int close = matchingParen(text, when + keyword.length() - 1);
    if (close < 0) {
      return null;
    }
    Matcher call = MOCK_METHOD_CALL.matcher(text.substring(when + keyword.length(), close));
    Matcher then = THEN.matcher(text.substring(close + 1));
    if (!call.matches() || !then.matches() || bdd != then.group(1).startsWith("will")) {
      return null;
    }
    boolean throwing = then.group(1).endsWith("Throw");
    String verb =
        bdd ? (throwing ? "willThrow" : "willDoNothing") : (throwing ? "doThrow" : "doNothing");
    String stub =
        line.substring(0, when)
            + verb
            + "("
            + (throwing ? then.group(2) : "")
            + (bdd ? ").given(" : ").when(")
            + call.group(1)
            + ")."
            + call.group(2)
            + "("
            + call.group(3)
            + ");";
    lines.subList(idx, end + 1).clear();
    lines.add(idx, stub);
    return verb;
  }

  // Whether the method named is a test (annotated @Test, @ParameterizedTest, @RepeatedTest …).
  static boolean isTestMethod(String content, String method) {
    Matcher d = Pattern.compile("\\bvoid\\s+" + Pattern.quote(method) + "\\s*\\(").matcher(content);
    if (!d.find()) {
      return false;
    }
    int lineStart = content.lastIndexOf('\n', d.start()) + 1;
    int from = BuildRepairs.annotationsStart(content, lineStart);
    return Pattern.compile("@\\w*Test\\b").matcher(content.substring(from, lineStart)).find();
  }

  // The last line of the statement starting at idx, or -1.
  static int statementEnd(List<String> lines, int idx) {
    int depth = 0;
    for (int j = idx; j < Math.min(lines.size(), idx + MAX_STUB_LINES); j++) {
      depth += BuildRepairs.parenDelta(lines.get(j));
      if (depth <= 0 && lines.get(j).strip().endsWith(";")) {
        return j;
      }
    }
    return -1;
  }

  /** {@code import static owner.name;}, unless a static import of that name is already there. */
  static String withStaticImport(String content, String owner, String name) {
    if (Pattern.compile("(?m)^import static [\\w.]+\\." + name + ";").matcher(content).find()) {
      return content;
    }
    String line = "import static " + owner + "." + name + ";\n";
    Matcher last = Pattern.compile("(?m)^import .*;\\n").matcher(content);
    int at = -1;
    while (last.find()) {
      at = last.end();
    }
    if (at < 0) {
      Matcher pkg = Pattern.compile("(?m)^package .*;\\n").matcher(content);
      return pkg.find()
          ? content.substring(0, pkg.end()) + "\n" + line + content.substring(pkg.end())
          : line + content;
    }
    return content.substring(0, at) + line + content.substring(at);
  }

  /** The index of the {@code ')'} closing the paren at {@code open}, or -1; skips strings. */
  static int matchingParen(String content, int open) {
    int depth = 0;
    char quote = 0;
    boolean escaped = false;
    for (int i = open; i < content.length(); i++) {
      char c = content.charAt(i);
      if (escaped) {
        escaped = false;
      } else if (quote != 0) {
        if (c == '\\') {
          escaped = true;
        } else if (c == quote) {
          quote = 0;
        }
      } else if (c == '"' || c == '\'') {
        quote = c;
      } else if (c == '(') {
        depth++;
      } else if (c == ')' && --depth == 0) {
        return i;
      }
    }
    return -1;
  }

  /** Arguments split at top-level commas, stripped; empty for no arguments. */
  static List<String> splitArgs(String text) {
    List<String> out = new ArrayList<>();
    if (text.isBlank()) {
      return out;
    }
    int depth = 0;
    char quote = 0;
    boolean escaped = false;
    int from = 0;
    for (int i = 0; i < text.length(); i++) {
      char c = text.charAt(i);
      if (escaped) {
        escaped = false;
      } else if (quote != 0) {
        if (c == '\\') {
          escaped = true;
        } else if (c == quote) {
          quote = 0;
        }
      } else if (c == '"' || c == '\'') {
        quote = c;
      } else if (c == '(' || c == '[' || c == '{') {
        depth++;
      } else if (c == ')' || c == ']' || c == '}') {
        depth--;
      } else if (c == ',' && depth == 0) {
        out.add(text.substring(from, i).strip());
        from = i + 1;
      }
    }
    out.add(text.substring(from).strip());
    return out;
  }

  // A service test failing on a 404 thrown from an orElseThrow lambda in the app's code: "FAILED
  // path Test.method(): org.springframework.web.server.ResponseStatusException: 404 NOT_FOUND
  // \"…\" (at pkg.FooServiceImpl.lambda$update$6(FooServiceImpl.java:111))".
  private static final Pattern NOT_FOUND_IN_LAMBDA =
      Pattern.compile(
          "(?m)^FAILED (\\S+\\.java) \\w+\\.(\\w+)\\(\\):"
              + " \\S*(?:ResponseStatusException: 404 |NotFound\\w*Exception: ).*?\\(at"
              + " [\\w.$]+\\.lambda\\$\\w+\\$\\d+\\(([\\w$]+\\.java):(\\d+)\\)\\)");

  // The lookup an orElseThrow follows: "repo.findById(x)\n    .orElseThrow(".
  private static final Pattern LOOKUP =
      Pattern.compile("(\\w+)\\.(\\w+)\\(([^;]*?)\\)\\s*\\.orElseThrow\\(");

  private static final Pattern HELD_OPTIONAL =
      Pattern.compile("(?m)^[^\\n]*?\\b([a-z]\\w*)\\.orElseThrow\\([^\\n]*\\z");

  /** Lines above an {@code orElseThrow} lambda searched for its lookup. */
  static final int LOOKUP_LINES = 6;

  /**
   * Plan lines for unit tests that fail on a 404 because a mocked lookup returns nothing: Mockito's
   * default for an unstubbed {@code Optional} is empty, so the service's {@code orElseThrow}
   * throws. The test, not the service, is what to fix. In run 17 seven service tests failed this
   * way and the round that rewrote the services broke them.
   *
   * @param buildOutput the failed build's output, with its "Failed tests" section
   * @param files the project's files
   * @return lines {@code "N. test path — …"}, each on a new line, or {@code ""}
   */
  static String unstubbedLookupLines(String buildOutput, Map<String, String> files) {
    Map<String, List<String>> byTest = new LinkedHashMap<>();
    Matcher m = NOT_FOUND_IN_LAMBDA.matcher(buildOutput == null ? "" : buildOutput);
    while (m.find()) {
      String test = files.get(m.group(1)) != null ? m.group(1) : null;
      String main = mainFile(m.group(3), files);
      if (test == null || main == null || !files.get(test).contains("@Mock")) {
        continue;
      }
      List<String> lines = files.get(main).lines().toList();
      int row = Integer.parseInt(m.group(4));
      if (row > lines.size()) {
        continue;
      }
      String text = String.join("\n", lines.subList(Math.max(0, row - LOOKUP_LINES), row));
      Matcher l = LOOKUP.matcher(text);
      String call = null;
      while (l.find()) {
        call = l.group(1) + "." + l.group(2) + "(" + l.group(3).strip() + ")";
      }
      Matcher held = HELD_OPTIONAL.matcher(text);
      if (held.find()) {
        // "roleOpt.orElseThrow(" after "Optional<Role> roleOpt = roleRepository.findById(…);"
        Matcher assigned =
            Pattern.compile(
                    "\\b" + Pattern.quote(held.group(1)) + "\\s*=\\s*(\\w+)\\.(\\w+)\\((.*?)\\);")
                .matcher(text);
        if (assigned.find()) {
          call =
              assigned.group(1) + "." + assigned.group(2) + "(" + assigned.group(3).strip() + ")";
        }
      }
      if (call != null && files.get(test).contains(call.substring(0, call.indexOf('.')))) {
        String note = m.group(2) + " (" + call + ", " + m.group(3) + ":" + row + ")";
        List<String> notes = byTest.computeIfAbsent(test, k -> new ArrayList<>());
        if (!notes.contains(note)) {
          notes.add(note);
        }
      }
    }
    StringBuilder sb = new StringBuilder();
    int n = 960;
    for (Map.Entry<String, List<String>> e : byTest.entrySet()) {
      sb.append('\n')
          .append(n++)
          .append(". ")
          .append(e.getKey())
          .append(
              " — these tests get a 404 because a lookup the service makes isn't stubbed, so the"
                  + " mock returns an empty Optional: ")
          .append(String.join("; ", e.getValue()))
          .append(
              ". Stub exactly that call with the argument the service passes (when(…)"
                  + ".thenReturn(Optional.of(…))) unless the test expects the 404; fix the test, not"
                  + " the service");
    }
    return sb.toString();
  }

  // A service test failing on a 404 thrown in a service method itself (not a lambda): "FAILED
  // path Test.method(): …ResponseStatusException: 404 … (at
  // pkg.FooServiceImpl.bars(Foo….java:94))".
  private static final Pattern NOT_FOUND_IN_METHOD =
      Pattern.compile(
          "(?m)^FAILED (\\S+\\.java) \\w+\\.(\\w+)\\(\\): \\S*ResponseStatusException: 404 .*?\\(at"
              + " [\\w.$]+\\.\\w+\\(([\\w$]+\\.java):(\\d+)\\)\\)");

  // The guard a 404 follows: "if (!repo.existsById(id)) {".
  private static final Pattern EXISTENCE_GUARD =
      Pattern.compile("if\\s*\\(\\s*!\\s*(\\w+)\\.(exists\\w*)\\(");

  /**
   * Stubs an existence check a service test leaves out. A service that guards with {@code if
   * (!repo.existsById(id)) throw 404} gets {@code false} from an unstubbed mock, so a test that
   * stubbed only {@code findById} fails on the 404. The test gets {@code
   * when(repo.existsById(any())).thenReturn(true)} as its first line (run 25's last failing test).
   *
   * @param buildOutput the failed build's output, with its "Failed tests" section
   * @param files the project's files; changed files are updated here
   * @return the changed tests and a note per test file
   */
  static ImportFixer.Fixes existenceStubs(String buildOutput, Map<String, String> files) {
    Map<String, Integer> counts = new LinkedHashMap<>();
    Matcher m = NOT_FOUND_IN_METHOD.matcher(buildOutput == null ? "" : buildOutput);
    while (m.find()) {
      String test = m.group(1);
      String main = mainFile(m.group(3), files);
      if (files.get(test) == null || main == null) {
        continue;
      }
      List<String> lines = files.get(main).lines().toList();
      int row = Integer.parseInt(m.group(4));
      if (row > lines.size()) {
        continue;
      }
      Matcher g =
          EXISTENCE_GUARD.matcher(
              String.join("\n", lines.subList(Math.max(0, row - LOOKUP_LINES), row)));
      String guard = null;
      while (g.find()) {
        guard = g.group(1) + "." + g.group(2);
      }
      String fixed = guard == null ? null : withExistenceStub(files.get(test), m.group(2), guard);
      if (fixed != null) {
        files.put(test, fixed);
        counts.merge(test, 1, Integer::sum);
      }
    }
    Map<String, String> changed = new LinkedHashMap<>();
    List<String> notes = new ArrayList<>();
    counts.forEach(
        (test, n) -> {
          String content =
              withStaticImport(
                  withStaticImport(files.get(test), "org.mockito.Mockito", "when"),
                  "org.mockito.ArgumentMatchers",
                  "any");
          files.put(test, content);
          changed.put(test, content);
          notes.add(test + ": stubs the existence checks the code makes (" + n + ")");
        });
    return new ImportFixer.Fixes(changed, notes);
  }

  // The test with "when(guard(any())).thenReturn(true);" first in the method, or null when the
  // mock isn't the test's, the method isn't there, or it already stubs the check.
  private static String withExistenceStub(String content, String method, String guard) {
    String mock = guard.substring(0, guard.indexOf('.'));
    Matcher decl =
        Pattern.compile(
                "(?m)^([ \\t]*)void " + Pattern.quote(method) + "\\(\\)[^{\\n]*\\{[ \\t]*\\n")
            .matcher(content);
    if (!Pattern.compile("\\b" + Pattern.quote(mock) + "\\s*;").matcher(content).find()
        || !decl.find()) {
      return null;
    }
    int bodyEnd = matchingBrace(content, content.lastIndexOf('{', decl.end()));
    if (bodyEnd < 0 || content.substring(decl.end(), bodyEnd).contains(guard + "(")) {
      return null;
    }
    String stub = decl.group(1) + "  when(" + guard + "(any())).thenReturn(true);\n";
    return content.substring(0, decl.end()) + stub + content.substring(decl.end());
  }

  // A failed test method: "FAILED path FooTest.method(): …".
  private static final Pattern FAILED_TEST_METHOD =
      Pattern.compile("(?m)^FAILED (\\S+\\.java) [\\w$]+\\.(\\w+)\\(\\):");

  // The class under test: "@InjectMocks private FooService fooService;".
  private static final Pattern INJECT_MOCKS_FIELD =
      Pattern.compile("@InjectMocks\\s+(?:private\\s+|protected\\s+)?(\\w+)\\s+(\\w+)\\s*;");

  // A repository the code asks whether a row exists: "repo.existsById(".
  private static final Pattern EXISTS_BY_ID = Pattern.compile("\\b(\\w+)\\.existsById\\(");

  /**
   * Where a failing test calls a service method that checks {@code repo.existsById(id)} and never
   * {@code repo.findById}, makes the test stub and verify the check the code makes: {@code
   * when(repo.findById(id)).thenReturn(Optional.of(x))} becomes {@code
   * when(repo.existsById(id)).thenReturn(true)} ({@code Optional.empty()}: {@code false}), {@code
   * verify(repo).findById(id)} verifies {@code existsById}, and where the method deletes with
   * {@code deleteById} and never {@code delete}, {@code verify(repo).delete(x)} verifies {@code
   * deleteById} (run 39: two delete tests failed through all three repair rounds).
   *
   * @param buildOutput the failed build's output, with its "Failed tests" section
   * @param files the project's files; changed files are updated here
   * @return the changed tests and a note per test file
   */
  static ImportFixer.Fixes existenceLookups(String buildOutput, Map<String, String> files) {
    Map<String, Integer> counts = new LinkedHashMap<>();
    Matcher m = FAILED_TEST_METHOD.matcher(buildOutput == null ? "" : buildOutput);
    while (m.find()) {
      String test = m.group(1);
      String content = files.get(test);
      Matcher inject = INJECT_MOCKS_FIELD.matcher(content == null ? "" : content);
      String main = inject.find() ? mainFile(inject.group(1) + ".java", files) : null;
      if (main == null) {
        continue;
      }
      String fixed = withExistenceLookups(content, m.group(2), inject.group(2), files.get(main));
      if (fixed != null) {
        files.put(test, fixed);
        counts.merge(test, 1, Integer::sum);
      }
    }
    Map<String, String> changed = new LinkedHashMap<>();
    List<String> notes = new ArrayList<>();
    counts.forEach(
        (test, n) -> {
          changed.put(test, files.get(test));
          notes.add(test + ": stubs and verifies the existence checks the code makes (" + n + ")");
        });
    return new ImportFixer.Fixes(changed, notes);
  }

  // The test with its method's findById stubs and verifies turned into the existsById check the
  // service method it calls makes, or null when there is nothing to change.
  private static String withExistenceLookups(
      String content, String method, String service, String main) {
    Matcher decl =
        Pattern.compile("(?m)^[ \\t]*void " + Pattern.quote(method) + "\\(\\)[^{\\n]*\\{")
            .matcher(content);
    int close = decl.find() ? matchingBrace(content, decl.end() - 1) : -1;
    if (close < 0) {
      return null;
    }
    String body = content.substring(decl.end(), close);
    Matcher call = Pattern.compile("\\b" + Pattern.quote(service) + "\\.(\\w+)\\(").matcher(body);
    String code = call.find() ? methodBody(main, call.group(1)) : null;
    if (code == null) {
      return null;
    }
    String fixed = body;
    Matcher guard = EXISTS_BY_ID.matcher(code);
    while (guard.find()) {
      String repo = guard.group(1);
      if (!code.contains(repo + ".findById(")) {
        boolean byId = code.contains(repo + ".deleteById(") && !code.contains(repo + ".delete(");
        fixed = existenceChecked(fixed, repo, byId);
      }
    }
    return fixed.equals(body)
        ? null
        : content.substring(0, decl.end()) + fixed + content.substring(close);
  }

  // One test body's findById stubs and verifies for repo as existsById, and its delete(x)
  // verifies and stubs as deleteById when the code deletes by id.
  private static String existenceChecked(String body, String repo, boolean deletesById) {
    String r = Pattern.quote(repo);
    Matcher stub =
        Pattern.compile(
                "when\\("
                    + r
                    + "\\.findById\\(([^()]*)\\)\\)\\.thenReturn\\(Optional\\.(\\w+)\\(.*?\\)\\);")
            .matcher(body);
    StringBuilder sb = new StringBuilder();
    String id = null;
    while (stub.find()) {
      id = stub.group(1);
      boolean present = !"empty".equals(stub.group(2));
      stub.appendReplacement(
          sb,
          Matcher.quoteReplacement(
              "when(" + repo + ".existsById(" + id + ")).thenReturn(" + present + ");"));
    }
    stub.appendTail(sb);
    String fixed =
        sb.toString()
            .replaceAll(
                "verify\\(" + r + "((?:\\s*,[^;]*?)?)\\)\\.findById\\(",
                Matcher.quoteReplacement("verify(" + repo) + "$1).existsById(");
    if (!deletesById) {
      return fixed;
    }
    Matcher delete =
        Pattern.compile(
                "((?:verify\\("
                    + r
                    + "(?:\\s*,[^;]*?)?\\)|doNothing\\(\\)\\.when\\("
                    + r
                    + "\\))\\.)delete\\((.*?)\\);")
            .matcher(fixed);
    sb = new StringBuilder();
    while (delete.find()) {
      String arg = delete.group(2).contains("any(") ? "any()" : id;
      delete.appendReplacement(
          sb,
          Matcher.quoteReplacement(
              arg == null ? delete.group() : delete.group(1) + "deleteById(" + arg + ");"));
    }
    delete.appendTail(sb);
    return sb.toString();
  }

  // The body of the first method of that name in a class's source, or null.
  private static String methodBody(String source, String name) {
    Matcher m =
        Pattern.compile(
                "[\\w<>\\[\\]]+\\s+"
                    + Pattern.quote(name)
                    + "\\s*\\([^)]*\\)\\s*(?:throws [\\w., ]+)?\\{")
            .matcher(source);
    int close = m.find() ? matchingBrace(source, m.end() - 1) : -1;
    return close < 0 ? null : source.substring(m.end(), close);
  }

  // "FAILED path FooTest.m(): org.mockito.exceptions.verification.TooFewActualInvocations:
  // repo.findById(1L); Wanted 2 times: But was 1 time:".
  private static final Pattern WRONG_COUNT =
      Pattern.compile(
          "(?m)^FAILED (\\S+\\.java) \\w+\\.(\\w+)\\(\\): \\S*Too(?:Many|Few)ActualInvocations:"
              + " (\\w+)\\.(\\w+)\\(.*?\\); Wanted (\\d+) times?:? But was (\\d+) times?");

  /**
   * Verifies as many calls as the code makes. Mockito's "Wanted 2 times: But was 1 time" names the
   * count the code really makes; the failing test's {@code verify(mock, times(2)).method(} (or a
   * bare {@code verify(mock)} for one call) becomes that count. Run 34's last rounds rewrote the
   * test and the service in turn, each time trading "wanted 1, was 2" for "wanted 2, was 1".
   *
   * @param buildOutput the failed build's output, with its "Failed tests" section
   * @param files the project's files; changed tests are updated here
   * @return the changed tests and a note each
   */
  static ImportFixer.Fixes invocationCounts(String buildOutput, Map<String, String> files) {
    Map<String, Integer> counts = new LinkedHashMap<>();
    Matcher m = WRONG_COUNT.matcher(buildOutput == null ? "" : buildOutput);
    while (m.find()) {
      String path = m.group(1);
      String content = files.get(path);
      if (content == null) {
        continue;
      }
      Matcher decl =
          Pattern.compile("(?m)^[ \\t]*void " + Pattern.quote(m.group(2)) + "\\(\\)[^{\\n]*\\{")
              .matcher(content);
      if (!decl.find()) {
        continue;
      }
      int open = decl.end() - 1;
      int close = matchingBrace(content, open);
      int wanted = Integer.parseInt(m.group(5));
      int actual = Integer.parseInt(m.group(6));
      Matcher v =
          Pattern.compile(
                  "verify\\(\\s*"
                      + Pattern.quote(m.group(3))
                      + "\\s*(?:,\\s*times\\(\\s*(\\d+)\\s*\\))?\\s*\\)(\\s*\\.\\s*"
                      + Pattern.quote(m.group(4))
                      + "\\()")
              .matcher(content.substring(open, close));
      StringBuilder body = new StringBuilder();
      int n = 0;
      while (v.find()) {
        int current = v.group(1) == null ? 1 : Integer.parseInt(v.group(1));
        String replacement =
            current != wanted
                ? v.group()
                : "verify("
                    + m.group(3)
                    + (actual == 1 ? "" : ", times(" + actual + ")")
                    + ")"
                    + v.group(2);
        n += replacement.equals(v.group()) ? 0 : 1;
        v.appendReplacement(body, Matcher.quoteReplacement(replacement));
      }
      v.appendTail(body);
      if (n > 0) {
        files.put(path, content.substring(0, open) + body + content.substring(close));
        counts.merge(path, n, Integer::sum);
      }
    }
    Map<String, String> changed = new LinkedHashMap<>();
    List<String> notes = new ArrayList<>();
    counts.forEach(
        (path, n) -> {
          changed.put(path, files.get(path));
          notes.add(path + ": verifies as many calls as the code makes (" + n + ")");
        });
    return new ImportFixer.Fixes(changed, notes);
  }

  // A failed test's file: "FAILED src/test/java/p/FooServiceTest.java FooServiceTest.m(): …".
  private static final Pattern FAILED_TEST_FILE =
      Pattern.compile("(?m)^FAILED (\\S+/(\\w+)Test\\.java) ");

  // A save the test stubs: "when(fooRepository.save(any(Foo.class))).thenReturn(saved)".
  private static final Pattern STUBBED_SAVE =
      Pattern.compile("when\\(\\s*(\\w+)\\.(?:save|saveAndFlush)\\(");

  /**
   * Keeps what a repository's {@code save} returns in the service a failing test covers. A service
   * that calls {@code repo.save(entity);} and maps {@code entity} works against JPA, which sets the
   * id on the same object, but a test stubbing {@code save} with {@code thenReturn(saved)} sees the
   * unsaved entity (run 32: "expected: &lt;1&gt; but was: &lt;null&gt;" on the id). The statement
   * becomes {@code entity = repo.save(entity);}, the usual Spring Data idiom.
   *
   * @param buildOutput the failed build's output, with its "Failed tests" section
   * @param files the project's files; changed files are updated here
   * @return the changed services and a note each
   */
  static ImportFixer.Fixes discardedSaves(String buildOutput, Map<String, String> files) {
    Map<String, String> changed = new LinkedHashMap<>();
    List<String> notes = new ArrayList<>();
    Matcher m = FAILED_TEST_FILE.matcher(buildOutput == null ? "" : buildOutput);
    while (m.find()) {
      String test = files.get(m.group(1));
      if (test == null) {
        continue;
      }
      Set<String> repos = new LinkedHashSet<>();
      Matcher s = STUBBED_SAVE.matcher(test);
      while (s.find()) {
        repos.add(s.group(1));
      }
      for (String name : List.of(m.group(2) + ".java", m.group(2) + "Impl.java")) {
        String main = mainFile(name, files);
        if (main == null || repos.isEmpty()) {
          continue;
        }
        Matcher d =
            Pattern.compile(
                    "(?m)^([ \\t]*)("
                        + String.join("|", repos)
                        + ")\\.(save|saveAndFlush)\\((\\w+)\\);")
                .matcher(files.get(main));
        int n = 0;
        StringBuilder sb = new StringBuilder();
        while (d.find()) {
          d.appendReplacement(sb, "$1$4 = $2.$3($4);");
          n++;
        }
        if (n > 0) {
          d.appendTail(sb);
          files.put(main, sb.toString());
          changed.put(main, sb.toString());
          notes.add(main + ": keeps what the repository's save returns (" + n + ")");
        }
      }
    }
    return new ImportFixer.Fixes(changed, notes);
  }

  private static int matchingBrace(String content, int open) {
    int depth = 0;
    for (int i = open; i < content.length(); i++) {
      char c = content.charAt(i);
      if (c == '{') {
        depth++;
      } else if (c == '}' && --depth == 0) {
        return i;
      }
    }
    return -1;
  }

  private static String mainFile(String name, Map<String, String> files) {
    for (Map.Entry<String, String> f : files.entrySet()) {
      if (f.getKey().endsWith("/" + name)
          && !AppGenerator.isTestFile(f.getKey())
          && f.getValue() != null) {
        return f.getKey();
      }
    }
    return null;
  }
}

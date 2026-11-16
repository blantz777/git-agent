package com.lantz.gitagent.tools;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
          "^(?:(?:ArgumentMatchers|Mockito)\\.)?(?:any\\w*|eq|isA|isNull|isNotNull|notNull|argThat"
              + "|same|refEq|nullable|startsWith|endsWith|contains|matches|\\w+That)\\s*\\(");

  // A mocked call's argument list starts at the last "(": "when(mock.m(", "given(mock.m(",
  // "verify(mock).m(", "verify(mock, times(2)).m(".
  private static final Pattern MOCK_CALL =
      Pattern.compile(
          "\\b(?:when|given)\\(\\s*\\w+\\.\\w+\\(|\\bverify\\(\\s*\\w+\\s*(?:,[^;]*?)?\\)\\s*\\.\\w+\\(");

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
            out.add(arg);
            anyMatcher |= MATCHER.matcher(arg).find();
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
              + (usedEq ? " (eq(…) beside matchers)" : ""));
    }
    files.putAll(changed);
    return new ImportFixer.Fixes(changed, notes);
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
          "(?m)^FAILED (\\S+\\.java) \\w+\\.(\\w+)\\(\\): \\S*ResponseStatusException: 404 .*?\\(at"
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

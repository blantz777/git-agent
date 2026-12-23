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

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Single test cases in a build's output and in test files: which ones failed, and a test file
 * without them. A coverage round's new tests are extras the app doesn't need, so one that fails is
 * dropped while the others are kept (run 87: a round's one new test file had 4 failing cases out of
 * many, and the whole file was undone, twice).
 */
final class FailingCases {

  private FailingCases() {}

  // Vitest's "× name 1015ms", Jest's "✕ name (12 ms)".
  private static final Pattern CROSS =
      Pattern.compile("^\\s*[×✕]\\s+(.+?)(?:\\s+\\(?\\d+(?:\\.\\d+)?\\s?m?s\\)?)?\\s*$");

  // Vitest's "FAIL  src/a.test.tsx > Suite > name".
  private static final Pattern VITEST_FAIL = Pattern.compile("^\\s*FAIL\\s+\\S+\\s+>\\s+(.+)$");

  // Jest's "● Suite › name".
  private static final Pattern JEST_BULLET = Pattern.compile("^\\s*●\\s+(.+›.+)$");

  // git-agent's JUnit line "FooTest.method(): ..." and Gradle's "FooTest > method() FAILED".
  private static final Pattern JUNIT =
      Pattern.compile("\\b(\\w+)(?:\\.|\\s>\\s)(\\w+)\\(\\)(?::|\\s+FAILED)");

  // A JS/TS test call and its title's opening quote: it('…', test("…", it.only(`…`.
  private static final Pattern JS_TEST = Pattern.compile("\\b(?:it|test)(?:\\.\\w+)?\\s*\\(\\s*");

  /**
   * The names of the test cases the build reports failing: the leaf title of a Vitest or Jest test
   * and the method of a JUnit test, prefixed with its class ({@code FooTest#method}).
   *
   * @param output the build's output
   * @return the names, in the order they appear
   */
  static Set<String> failing(String output) {
    Set<String> names = new LinkedHashSet<>();
    for (String line : (output == null ? "" : output).lines().toList()) {
      Matcher m = CROSS.matcher(line);
      if (m.find()) {
        names.add(m.group(1).trim());
        continue;
      }
      m = VITEST_FAIL.matcher(line);
      if (m.find()) {
        names.add(last(m.group(1), " > "));
        continue;
      }
      m = JEST_BULLET.matcher(line);
      if (m.find()) {
        names.add(last(m.group(1), " › "));
        continue;
      }
      m = JUNIT.matcher(line);
      if (m.find()) {
        names.add(m.group(1) + "#" + m.group(2));
      }
    }
    return names;
  }

  /**
   * The test files without their failing cases; a file left with no test is left out.
   *
   * @param tests path → content of the round's test files
   * @param failing the failing names ({@link #failing})
   * @return path → content without them; equal to {@code tests} when none was found
   */
  static Map<String, String> withoutFailing(Map<String, String> tests, Set<String> failing) {
    Map<String, String> kept = new LinkedHashMap<>();
    for (Map.Entry<String, String> e : tests.entrySet()) {
      String path = e.getKey();
      String content = e.getValue();
      String pruned = content == null ? null : drop(path, content, failing);
      if (pruned == null || hasTests(path, pruned)) {
        kept.put(path, pruned);
      }
    }
    return kept;
  }

  /**
   * The test file without the cases named.
   *
   * @param path the file's path ({@code .java} or a JS/TS test)
   * @param content its content
   * @param failing the failing names ({@link #failing})
   * @return the content without them
   */
  static String drop(String path, String content, Collection<String> failing) {
    return path.endsWith(".java")
        ? dropJava(path, content, failing)
        : dropScript(content, Set.copyOf(failing));
  }

  /**
   * Whether the file still has a test.
   *
   * @param path the file's path
   * @param content its content
   * @return {@code true} if a test call or {@code @Test} is left
   */
  static boolean hasTests(String path, String content) {
    return path.endsWith(".java") ? content.contains("@Test") : JS_TEST.matcher(content).find();
  }

  private static String last(String text, String separator) {
    // The patterns that call this have matched the separator.
    return text.substring(text.lastIndexOf(separator) + separator.length()).trim();
  }

  // ── JS/TS ─────────────────────────────────────────────────────────────────

  private static String dropScript(String content, Set<String> failing) {
    StringBuilder out = new StringBuilder(content);
    Matcher m = JS_TEST.matcher(content);
    // Cut from the end so earlier offsets stay valid.
    java.util.Deque<int[]> cuts = new java.util.ArrayDeque<>();
    int from = 0;
    while (m.find(from)) {
      int open = content.lastIndexOf('(', m.end() - 1);
      String title = literal(content, m.end());
      int close = title == null ? -1 : matching(content, open);
      if (close < 0) {
        from = m.end();
        continue;
      }
      if (failing.contains(title)) {
        int start = lineStart(content, m.start());
        int end = close + 1;
        if (end < content.length() && content.charAt(end) == ';') {
          end++;
        }
        cuts.push(new int[] {start, lineEnd(content, end)});
      }
      from = close + 1;
    }
    while (!cuts.isEmpty()) {
      int[] cut = cuts.pop();
      out.delete(cut[0], cut[1]);
    }
    return out.toString();
  }

  /** The string literal starting at {@code at}, unescaped, or null if none (or a template). */
  static @Nullable String literal(String s, int at) {
    if (at >= s.length()) {
      return null;
    }
    char q = s.charAt(at);
    if (q != '\'' && q != '"' && q != '`') {
      return null;
    }
    StringBuilder sb = new StringBuilder();
    int i = at + 1;
    while (i < s.length()) {
      char c = s.charAt(i);
      if (c == q) {
        return sb.toString();
      }
      if (q == '`' && s.startsWith("${", i)) {
        return null;
      }
      boolean escape = c == '\\' && i + 1 < s.length();
      sb.append(escape ? s.charAt(i + 1) : c);
      i += escape ? 2 : 1;
    }
    return null;
  }

  /**
   * The index of the bracket closing the one at {@code open}, skipping strings, template literals
   * and comments; -1 if unbalanced.
   */
  static int matching(String s, int open) {
    int depth = 0;
    int i = open;
    while (i >= 0 && i < s.length()) {
      char c = s.charAt(i);
      int next = i + 1;
      if (c == '\'' || c == '"' || c == '`') {
        next = stringEnd(s, i) + 1;
      } else if (s.startsWith("//", i)) {
        next = s.indexOf('\n', i);
      } else if (s.startsWith("/*", i)) {
        int end = s.indexOf("*/", i + 2);
        next = end < 0 ? -1 : end + 2;
      } else if ("({[".indexOf(c) >= 0) {
        depth++;
      } else if (")}]".indexOf(c) >= 0) {
        depth--;
        if (depth == 0) {
          return i;
        }
      }
      i = next;
    }
    return -1;
  }

  // The index of the quote closing the string at i (the end of the text if none); Java text
  // blocks ("""…""") too.
  private static int stringEnd(String s, int i) {
    if (s.startsWith("\"\"\"", i)) {
      int end = s.indexOf("\"\"\"", i + 3);
      return end < 0 ? s.length() : end + 2;
    }
    char q = s.charAt(i);
    int j = i + 1;
    while (j < s.length()) {
      char c = s.charAt(j);
      if (c == q) {
        return j;
      }
      j += c == '\\' ? 2 : 1;
    }
    return s.length();
  }

  private static int lineStart(String s, int i) {
    int start = s.lastIndexOf('\n', i - 1) + 1;
    return s.substring(start, i).isBlank() ? start : i;
  }

  private static int lineEnd(String s, int i) {
    int nl = s.indexOf('\n', i);
    return nl >= 0 && s.substring(i, nl).isBlank() ? nl + 1 : i;
  }

  // ── Java ──────────────────────────────────────────────────────────────────

  private static String dropJava(String path, String content, Collection<String> failing) {
    String className = path.substring(path.lastIndexOf('/') + 1).replace(".java", "");
    String out = content;
    for (String name : failing) {
      int hash = name.indexOf('#');
      if (hash > 0 && name.substring(0, hash).equals(className)) {
        out = dropMethod(out, name.substring(hash + 1));
      }
    }
    return out;
  }

  private static String dropMethod(String content, String method) {
    Matcher m = Pattern.compile("\\bvoid\\s+" + Pattern.quote(method) + "\\s*\\(").matcher(content);
    if (!m.find()) {
      return content;
    }
    int open = content.indexOf('{', m.end());
    int close = matching(content, open);
    if (close < 0) {
      return content;
    }
    // Back over the method's modifiers and the annotation lines above it.
    int start = content.lastIndexOf('\n', m.start()) + 1;
    while (start > 0) {
      int prev = content.lastIndexOf('\n', start - 2) + 1;
      String line = content.substring(prev, start).trim();
      if (!line.startsWith("@")) {
        break;
      }
      start = prev;
    }
    int end = lineEnd(content, close + 1);
    // And the blank line that separated it from the method before (start follows a newline).
    if (start >= 2 && content.charAt(start - 2) == '\n') {
      start--;
    }
    return content.substring(0, start) + content.substring(end);
  }

  // ── Text a test looks for ─────────────────────────────────────────────────

  // Testing Library's "Unable to find an element with the text: Foo. This could be…" (React) and
  // "Unable to find an element with text: Foo" (React Native).
  private static final Pattern MISSING_TEXT =
      Pattern.compile(
          "Unable to find an element with (?:the )?text: (.+?)(?:\\. This could be.*)?$",
          Pattern.MULTILINE);

  // A string or template literal, or JSX text between tags.
  private static final Pattern APP_TEXT =
      Pattern.compile("'([^'\\n]{4,})'|\"([^\"\\n]{4,})\"|`([^`]{4,})`|>([^<>{}\\n]{4,})<");

  private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{N}]+");

  /**
   * A hint for a test repair whose test looks for text the app never shows (run 87: the test wanted
   * "Résumé exceeds 20000 characters.", the component says "Résumé text exceeds ${MAX_RESUME}
   * characters."): the closest text in the app's own files.
   *
   * @param output the failed build's output
   * @param files the project's files
   * @return the hint, or empty
   */
  static String missingTextHint(String output, Map<String, String> files) {
    StringBuilder sb = new StringBuilder();
    Set<String> seen = new LinkedHashSet<>();
    Matcher m = MISSING_TEXT.matcher(output == null ? "" : output);
    while (m.find() && seen.size() < 5) {
      String wanted = m.group(1).trim();
      if (!seen.add(wanted)) {
        continue;
      }
      List<String> best = closest(wanted, files);
      if (!best.isEmpty()) {
        sb.append("\n- The test looks for the text \"")
            .append(wanted)
            .append("\", which the app never shows; the closest text in the app is \"")
            .append(best.get(0))
            .append("\" (")
            .append(best.get(1))
            .append(").");
      }
    }
    return sb.isEmpty()
        ? ""
        : "\n\nText the tests look for:"
            + sb
            + "\nAssert the text the app shows (a template's ${…} is the value it renders), unless"
            + " the description asks for the test's wording.";
  }

  private static List<String> closest(String wanted, Map<String, String> files) {
    Set<String> want = words(wanted);
    List<String> best = List.of();
    double bestScore = 0.4;
    for (Map.Entry<String, String> e : files.entrySet()) {
      String path = e.getKey();
      if (e.getValue() == null || !path.matches(".*\\.(?:tsx?|jsx?)$") || path.matches(TEST_FILE)) {
        continue;
      }
      Matcher t = APP_TEXT.matcher(e.getValue());
      while (t.find()) {
        String text = firstGroup(t).trim();
        Set<String> have = words(text.replaceAll("\\$\\{[^}]*}", " "));
        Set<String> union = new LinkedHashSet<>(want);
        union.addAll(have);
        long common = want.stream().filter(have::contains).count();
        double score = (double) common / Math.max(1, union.size());
        if (score > bestScore && !text.equals(wanted)) {
          bestScore = score;
          best = List.of(text, path);
        }
      }
    }
    return best;
  }

  private static final String TEST_FILE = ".*(?:\\.test\\.|\\.spec\\.|/test/|/__tests__/).*";

  private static String firstGroup(Matcher m) {
    for (int g = 1; g <= m.groupCount(); g++) {
      String group = m.group(g);
      if (group != null) {
        return group;
      }
    }
    // APP_TEXT matched, so one of its groups did.
    return "";
  }

  private static Set<String> words(String text) {
    Set<String> words = new LinkedHashSet<>();
    Matcher m = WORD.matcher(text.toLowerCase(java.util.Locale.ROOT));
    while (m.find()) {
      words.add(m.group());
    }
    return words;
  }
}

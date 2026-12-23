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
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Model-free fixes for the Mockito mistakes generated Java tests keep making. In run 17 they were
 * 18 of the API's 36 failing tests: stubs no test path uses ({@code UnnecessaryStubbingException}),
 * a raw value next to a matcher ({@code InvalidUseOfMatchersException}), and a {@code MockMvc} test
 * stubbing with its request object, which the controller only sees as a copy read from JSON, so the
 * stub never matched and the response was empty.
 */
final class MockitoRepairs {

  private MockitoRepairs() {}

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
      String test = m.group(1);
      String testContent = files.get(test);
      String main = mainFile(m.group(3), files);
      String mainContent = files.get(main);
      if (testContent == null || mainContent == null || !testContent.contains("@Mock")) {
        continue;
      }
      List<String> lines = mainContent.lines().toList();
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
      if (call != null && testContent.contains(call.substring(0, call.indexOf('.')))) {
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

  private static @Nullable String mainFile(String name, Map<String, String> files) {
    for (Map.Entry<String, String> f : files.entrySet()) {
      if (f.getKey().endsWith("/" + name)
          && !RepairHints.isTestFile(f.getKey())
          && f.getValue() != null) {
        return f.getKey();
      }
    }
    return null;
  }
}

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

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.json.JsonReadFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.lantz.gitagent.config.GitAgentProperties;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import org.xml.sax.SAXException;

/**
 * Model-free help for the repair rounds of generated apps: a {@code tsconfig} reference to a file
 * that doesn't exist is dropped, and the failed tests of a Gradle build are read from its JUnit XML
 * reports so the planner sees which tests failed and why.
 */
final class BuildRepairs {

  private static final Logger log = LoggerFactory.getLogger(BuildRepairs.class);

  private BuildRepairs() {}

  private static final ObjectMapper JSONC =
      JsonMapper.builder()
          .enable(JsonReadFeature.ALLOW_JAVA_COMMENTS)
          .enable(JsonReadFeature.ALLOW_TRAILING_COMMA)
          .build();

  /**
   * Drops the notes a coder left after the code in each Java and script file ({@link
   * AppGenerator#withoutTrailingProse}), before a Java file's package line ({@link
   * AppGenerator#withoutLeadingProse}), and a method a Java file repeats after its class closed
   * ({@link AppGenerator#withoutRepeatedMembers}).
   *
   * @param files the project's files; changed files are updated here
   * @return the changed files and a note each
   */
  static ImportFixer.Fixes trailingProse(Map<String, String> files) {
    Map<String, String> changed = new LinkedHashMap<>();
    List<String> notes = new ArrayList<>();
    for (Map.Entry<String, String> e : files.entrySet()) {
      String path = e.getKey();
      boolean java = path.endsWith(".java");
      if (e.getValue() == null || !(java || path.matches(".*\\.(ts|tsx|js|jsx|mjs)$"))) {
        continue;
      }
      List<String> lines = e.getValue().lines().toList();
      List<String> kept =
          AppGenerator.withoutTrailingProse(
              java
                  ? AppGenerator.withoutRepeatedMembers(AppGenerator.withoutLeadingProse(lines))
                  : lines,
              java);
      if (kept.size() < lines.size()) {
        changed.put(path, String.join("\n", kept) + "\n");
        notes.add(path + ": dropped the notes around its code");
      }
    }
    files.putAll(changed);
    return new ImportFixer.Fixes(changed, notes);
  }

  // A script's stylesheet import: "import styles from './A.module.css';", "import './a.css';".
  // A default import of a plain stylesheet: "import styles from './Header.css';".
  private static final Pattern PLAIN_CSS_DEFAULT_IMPORT =
      Pattern.compile(
          "(?m)^(import\\s+[\\w$]+\\s+from\\s+(['\"]))(\\.{1,2}/[^'\"]+?)(?<!\\.module)\\.css\\2");

  /**
   * Turns a stylesheet a script imports as an object into a CSS module. Vite gives a plain {@code
   * .css} file no default export, so {@code import styles from './Header.css'} fails {@code vite
   * build} after {@code tsc} passes (run 33: 18 files, the web app's only error after five rounds).
   * The import names {@code Header.module.css}, and the file is renamed, or copied when another
   * file still imports the plain one for its side effects. A missing file is left to {@link
   * #missingStylesheets}.
   *
   * @param files the project's files; changed files are updated here (a rename maps the old path to
   *     null)
   * @return the changed files and a note each
   */
  static ImportFixer.Fixes cssModuleImports(Map<String, String> files) {
    Map<String, String> changed = new LinkedHashMap<>();
    List<String> notes = new ArrayList<>();
    Set<String> stylesheets = new LinkedHashSet<>();
    for (Map.Entry<String, String> e : List.copyOf(files.entrySet())) {
      String path = e.getKey();
      if (e.getValue() == null || !path.matches(".*\\.(ts|tsx|js|jsx|mjs)$")) {
        continue;
      }
      String dir = path.substring(0, path.lastIndexOf('/') + 1);
      Matcher m = PLAIN_CSS_DEFAULT_IMPORT.matcher(e.getValue());
      StringBuilder sb = new StringBuilder();
      List<String> modules = new ArrayList<>();
      while (m.find()) {
        stylesheets.add(java.nio.file.Path.of(dir + m.group(3) + ".css").normalize().toString());
        modules.add(m.group(3).substring(m.group(3).lastIndexOf('/') + 1) + ".module.css");
        m.appendReplacement(
            sb, Matcher.quoteReplacement(m.group(1) + m.group(3) + ".module.css" + m.group(2)));
      }
      if (!modules.isEmpty()) {
        m.appendTail(sb);
        files.put(path, sb.toString());
        changed.put(path, sb.toString());
        notes.add(
            path + ": imports its styles as a CSS module (" + String.join(", ", modules) + ")");
      }
    }
    for (String css : stylesheets) {
      String content = files.get(css);
      if (content == null) {
        continue;
      }
      String module = css.substring(0, css.length() - ".css".length()) + ".module.css";
      String name = css.substring(css.lastIndexOf('/') + 1);
      boolean stillImported =
          files.values().stream()
              .anyMatch(
                  v ->
                      v != null && (v.contains("/" + name + "'") || v.contains("/" + name + "\"")));
      files.put(module, content);
      changed.put(module, content);
      if (stillImported) {
        notes.add(css + ": copied to " + module);
      } else {
        files.remove(css);
        changed.put(css, null);
        notes.add(css + ": renamed to " + module);
      }
    }
    return new ImportFixer.Fixes(changed, notes);
  }

  // A relative stylesheet import: "import styles from './A.module.css';", "import '../a.css';".
  private static final Pattern STYLESHEET_IMPORT =
      Pattern.compile(
          "(?m)^(import\\s+(?:[\\w$]+\\s+from\\s+)?(['\"]))(\\.{1,2}/[^'\"]+\\.css)\\2");

  /**
   * Stylesheets a script imports that don't exist. When the app has exactly one stylesheet of that
   * name elsewhere, the import points to it (run 95: the coder wrote {@code
   * src/CoursesSeatsPage.module.css} for {@code src/pages/CoursesSeatsPage.tsx}, and a repair round
   * went on it); otherwise the stylesheet is written empty, so the bundler gets past it.
   *
   * @param files the project's files; changed files are updated here
   * @return the changed files and a note each
   */
  static ImportFixer.Fixes missingStylesheets(Map<String, String> files) {
    Map<String, String> changed = new LinkedHashMap<>();
    List<String> notes = new ArrayList<>();
    for (Map.Entry<String, String> e : List.copyOf(files.entrySet())) {
      String path = e.getKey();
      if (e.getValue() == null || !path.matches(".*\\.(ts|tsx|js|jsx|mjs)$")) {
        continue;
      }
      String dir = path.substring(0, path.lastIndexOf('/') + 1);
      Matcher m = STYLESHEET_IMPORT.matcher(e.getValue());
      StringBuilder sb = new StringBuilder();
      boolean repointed = false;
      while (m.find()) {
        String target = java.nio.file.Path.of(dir + m.group(3)).normalize().toString();
        String replacement = m.group();
        if (!target.startsWith("..") && files.get(target) == null) {
          String name = target.substring(target.lastIndexOf('/') + 1);
          List<String> namesakes =
              files.entrySet().stream()
                  .filter(f -> f.getValue() != null && f.getKey().endsWith("/" + name))
                  .map(Map.Entry::getKey)
                  .filter(k -> !k.contains("node_modules/"))
                  .toList();
          if (namesakes.size() == 1) {
            String rel =
                java.nio.file.Path.of(dir)
                    .relativize(java.nio.file.Path.of(namesakes.get(0)))
                    .toString();
            rel = rel.startsWith("..") ? rel : "./" + rel;
            replacement = m.group(1) + rel + m.group(2);
            repointed = true;
            notes.add(
                path + ": imports " + namesakes.get(0) + " (" + m.group(3) + " didn't exist)");
          } else {
            String empty = "/* Styles for " + path.substring(dir.length()) + ". */\n";
            files.put(target, empty);
            changed.put(target, empty);
            notes.add(target + ": written empty (imported by " + path + ")");
          }
        }
        m.appendReplacement(sb, Matcher.quoteReplacement(replacement));
      }
      if (repointed) {
        m.appendTail(sb);
        files.put(path, sb.toString());
        changed.put(path, sb.toString());
      }
    }
    return new ImportFixer.Fixes(changed, notes);
  }

  // A top-level "void name;" line, which coders add to mark names used.
  private static final Pattern VOID_LINE = Pattern.compile("(?m)^void [\\w$.]+;[ \\t]*\\R?");

  /**
   * A script without its top-level {@code void name;} lines. Coders pile them after the component
   * to mark imports and locals used (run 23: 90 lines in four pages); a local or a type named there
   * is an error (TS2304, TS2693), 40 of the web app's errors.
   *
   * @param path the file's path
   * @param content its content
   * @return the content without those lines
   */
  static String withoutVoidLines(String path, String content) {
    if (content == null || !path.matches(".*\\.(ts|tsx|js|jsx|mjs)$")) {
      return content;
    }
    return VOID_LINE.matcher(content).replaceAll("");
  }

  private static final Pattern CONFLICT_START = Pattern.compile("<{7}(\\s.*)?");
  private static final Pattern CONFLICT_MIDDLE = Pattern.compile("={7}");
  private static final Pattern CONFLICT_END = Pattern.compile(">{7}(\\s.*)?");

  /**
   * A Java or script file without merge-conflict marker lines. A coder answer that mixes in
   * search/replace edit syntax leaves {@code =======} in the code (run 32: one in a hook, which tsc
   * stopped at, and which every repair round's edits tripped over). In a {@code <<<<<<<} … {@code
   * =======} … {@code >>>>>>>} block the part after the middle marker is kept, as in an edit block;
   * a lone marker line is dropped.
   *
   * @param path the file's path
   * @param content its content
   * @return the content without those lines
   */
  static String withoutConflictMarkers(String path, String content) {
    if (content == null || !path.matches(".*\\.(java|kt|ts|tsx|js|jsx|mjs|css)$")) {
      return content;
    }
    StringBuilder out = new StringBuilder();
    boolean skipping = false;
    for (String line : content.split("\n", -1)) {
      String bare = line.stripTrailing();
      if (CONFLICT_START.matcher(bare).matches()) {
        skipping = true;
      } else if (CONFLICT_MIDDLE.matcher(bare).matches() || CONFLICT_END.matcher(bare).matches()) {
        skipping = false;
      } else if (!skipping) {
        out.append(line).append('\n');
      }
    }
    return out.substring(0, Math.max(0, out.length() - 1));
  }

  private static String stem(String path) {
    String name = path.substring(path.lastIndexOf('/') + 1);
    return name.substring(0, name.indexOf('.'));
  }

  // tsc's syntax errors in a file: "src/a.ts(15,29): error TS1005: '>' expected."
  private static final Pattern TS_SYNTAX_ERROR =
      Pattern.compile("(?m)^([\\w./@-]+\\.ts)\\(\\d+,\\d+\\): error TS1\\d{3}:");

  // A JSX element: "<List />", "<a>…</a>".
  private static final Pattern JSX =
      Pattern.compile("<([A-Za-z][\\w.]*)(?:\\s[^<>]*)?/>|</[A-Za-z][\\w.]*>");

  /**
   * Renames a {@code .ts} file with JSX in it, which tsc fails to parse ("'>' expected"), to {@code
   * .tsx}; imports without an extension find it there (run 28: a route table, 14 errors five rounds
   * never fixed). The old path maps to {@code null} in the changes, so it is deleted.
   *
   * @param buildOutput the failed build's output (tsc's)
   * @param files the project's files; renamed here
   * @return the old path (null) and the new one, with a note each
   */
  static ImportFixer.Fixes jsxInTs(String buildOutput, Map<String, String> files) {
    Map<String, String> changed = new LinkedHashMap<>();
    List<String> notes = new ArrayList<>();
    Set<String> paths = new LinkedHashSet<>();
    Matcher m = TS_SYNTAX_ERROR.matcher(buildOutput == null ? "" : buildOutput);
    while (m.find()) {
      paths.add(m.group(1));
    }
    for (String path : paths) {
      String content = files.get(path);
      if (path.endsWith(".d.ts") || content == null || !JSX.matcher(content).find()) {
        continue;
      }
      String tsx = path + "x";
      files.remove(path);
      files.put(tsx, content);
      changed.put(path, null);
      changed.put(tsx, content);
      notes.add(path + ": renamed to " + tsx + " (it has JSX)");
    }
    return new ImportFixer.Fixes(changed, notes);
  }

  // A route with a parameter: <Route path="/departments/:id" element={<DepartmentDetailPage />}.
  private static final Pattern ROUTE_JSX =
      Pattern.compile(
          "<Route\\s+path=[\"']([^\"']*:[^\"']*)[\"']\\s+element=\\{\\s*<([A-Z][\\w$]*)");

  // The same in a route table: { path: '/roles/:id/edit', element: <RoleEditPage /> }.
  private static final Pattern ROUTE_OBJECT =
      Pattern.compile("path:\\s*['\"]([^'\"]*:[^'\"]*)['\"]\\s*,\\s*element:\\s*<([A-Z][\\w$]*)");

  // A test rendering one component inside a MemoryRouter: <MemoryRouter …><Page /></MemoryRouter>.
  private static final Pattern ROUTERLESS_RENDER =
      Pattern.compile(
          "<MemoryRouter\\b([^>]*)>(\\s*)<([A-Z][\\w$]*)\\b([^<>]*?)/>(\\s*)</MemoryRouter>");

  /**
   * Renders a page that reads {@code useParams} on its own route in a test. A test that puts the
   * bare page in a {@code MemoryRouter} at {@code /departments/42} gives it no route, so {@code
   * useParams()} is empty and the page shows its "invalid id" state (run 29: seven tests). The
   * route comes from the app's own route declarations.
   *
   * @param files the project's files; changed tests are updated here
   * @return the changed tests and a note each
   */
  static ImportFixer.Fixes routeParamsInTests(Map<String, String> files) {
    Map<String, String> changed = new LinkedHashMap<>();
    List<String> notes = new ArrayList<>();
    Map<String, String> routes = paramRoutes(files);
    for (Map.Entry<String, String> e : files.entrySet()) {
      String path = e.getKey();
      String content = e.getValue();
      if (!AppGenerator.isTestFile(path) || content.contains("<Route ")) {
        continue;
      }
      StringBuilder out = new StringBuilder();
      Matcher m = ROUTERLESS_RENDER.matcher(content);
      List<String> fileNotes = new ArrayList<>();
      while (m.find()) {
        String route = routes.get(m.group(3));
        String element = "<" + m.group(3) + m.group(4) + "/>";
        String replacement = m.group();
        if (route != null) {
          replacement = routed(m, route, element);
          fileNotes.add(
              path
                  + ": renders "
                  + m.group(3)
                  + " on its route "
                  + route
                  + " (it reads useParams)");
        }
        m.appendReplacement(out, Matcher.quoteReplacement(replacement));
      }
      m.appendTail(out);
      if (!fileNotes.isEmpty()) {
        String next = out.toString();
        // An app made before git-agent#26 imports from react-router-dom (React Router 7).
        String module = next.contains("'react-router-dom'") ? "react-router-dom" : "react-router";
        for (String name : List.of("Routes", "Route")) {
          if (!Pattern.compile(
                  "import[^;]*\\b"
                      + name
                      + "\\b[^;]*from\\s+['\"]"
                      + Pattern.quote(module)
                      + "['\"]")
              .matcher(next)
              .find()) {
            next = withNamedImport(next, name, module);
          }
        }
        changed.put(path, next);
        notes.addAll(fileNotes);
      }
    }
    files.putAll(changed);
    return new ImportFixer.Fixes(changed, notes);
  }

  // An import from react-router-dom, and which names it imports.
  private static final Pattern ROUTER_DOM_IMPORT =
      Pattern.compile("import\\s*\\{([^}]*)\\}\\s*from\\s*(['\"])react-router-dom\\2;?");

  /** The two names React Router 8 exports from react-router/dom, not react-router. */
  private static final List<String> DOM_ONLY = List.of("RouterProvider", "HydratedRouter");

  /**
   * In an app on React Router 8 ({@code package.json} lists {@code react-router}), imports from
   * {@code react-router-dom}, which v8 no longer has, come from {@code react-router} ({@code
   * RouterProvider} and {@code HydratedRouter} from {@code react-router/dom}), and a {@code
   * react-router-dom} entry in {@code package.json} is removed (git-agent#26). Models trained on
   * React Router 6 and 7 write {@code react-router-dom} by habit; npm still installs its v7
   * package, whose second router breaks the app at run time. An app on React Router 7 (no {@code
   * react-router} entry) is left alone.
   *
   * @param files the project's files; changed files are updated here
   * @return the changed files and a note each
   */
  static ImportFixer.Fixes routerDomImports(Map<String, String> files) {
    String pkg = files.get("package.json");
    if (pkg == null || !pkg.contains("\"react-router\""))
      return new ImportFixer.Fixes(Map.of(), List.of());
    Map<String, String> changed = new LinkedHashMap<>();
    List<String> notes = new ArrayList<>();
    for (Map.Entry<String, String> e : files.entrySet()) {
      if (!e.getKey().matches(".*\\.(ts|tsx|js|jsx)$")) continue;
      Matcher m = ROUTER_DOM_IMPORT.matcher(e.getValue());
      StringBuilder out = new StringBuilder();
      boolean any = false;
      while (m.find()) {
        any = true;
        List<String> names =
            java.util.Arrays.stream(m.group(1).split(","))
                .map(String::strip)
                .filter(n -> !n.isEmpty())
                .toList();
        List<String> dom =
            names.stream().filter(n -> DOM_ONLY.contains(n.split("\\s")[0])).toList();
        List<String> rest = names.stream().filter(n -> !dom.contains(n)).toList();
        String q = m.group(2);
        List<String> lines = new ArrayList<>();
        if (!rest.isEmpty()) {
          lines.add(
              "import { " + String.join(", ", rest) + " } from " + q + "react-router" + q + ";");
        }
        if (!dom.isEmpty()) {
          lines.add(
              "import { " + String.join(", ", dom) + " } from " + q + "react-router/dom" + q + ";");
        }
        m.appendReplacement(out, Matcher.quoteReplacement(String.join("\n", lines)));
      }
      if (any) {
        m.appendTail(out);
        changed.put(e.getKey(), out.toString());
        notes.add(
            e.getKey() + ": imports from react-router, not react-router-dom (React Router 8)");
      }
    }
    String withoutDom = withoutDependency(pkg, "react-router-dom");
    if (!withoutDom.equals(pkg)) {
      changed.put("package.json", withoutDom);
      notes.add("package.json: removed react-router-dom (React Router 8 is react-router alone)");
    }
    files.putAll(changed);
    return new ImportFixer.Fixes(changed, notes);
  }

  // A dependency's line in package.json, with the comma that joins it to the next or previous one.
  private static String withoutDependency(String pkg, String name) {
    String entry = "\"" + Pattern.quote(name) + "\"\\s*:\\s*\"[^\"]*\"";
    String next = pkg.replaceAll(entry + "\\s*,\\s*", "");
    return next.equals(pkg) ? pkg.replaceAll("\\s*,\\s*" + entry, "") : next;
  }

  // Each component that reads useParams, and the parameterized route the app renders it on.
  private static Map<String, String> paramRoutes(Map<String, String> files) {
    Map<String, String> declared = new LinkedHashMap<>();
    for (Map.Entry<String, String> e : files.entrySet()) {
      if (AppGenerator.isTestFile(e.getKey())) {
        continue;
      }
      for (Pattern p : List.of(ROUTE_JSX, ROUTE_OBJECT)) {
        Matcher m = p.matcher(e.getValue());
        while (m.find()) {
          declared.putIfAbsent(m.group(2), m.group(1));
        }
      }
    }
    Map<String, String> routes = new LinkedHashMap<>();
    declared.forEach(
        (component, route) -> {
          Pattern defines = Pattern.compile("(?:function|const)\\s+" + component + "\\b");
          boolean readsParams =
              files.entrySet().stream()
                  .anyMatch(
                      f ->
                          !AppGenerator.isTestFile(f.getKey())
                              && defines.matcher(f.getValue()).find()
                              && f.getValue().contains("useParams"));
          if (readsParams) {
            routes.put(component, route);
          }
        });
    return routes;
  }

  // The MemoryRouter's content wrapped in Routes, laid out like the original.
  private static String routed(Matcher m, String route, String element) {
    String open = "<MemoryRouter" + m.group(1) + ">";
    String rt = "<Route path=\"" + route + "\" element={" + element + "} />";
    if (!m.group(2).contains("\n")) {
      return open + "<Routes>" + rt + "</Routes></MemoryRouter>";
    }
    String inner = m.group(2).substring(m.group(2).lastIndexOf('\n') + 1);
    String outer = m.group(5).substring(m.group(5).lastIndexOf('\n') + 1);
    return open
        + "\n"
        + inner
        + "<Routes>\n"
        + inner
        + "  "
        + rt
        + "\n"
        + inner
        + "</Routes>\n"
        + outer
        + "</MemoryRouter>";
  }

  // Testing Library: "…Error: Found multiple elements with the text: X".
  private static final Pattern AMBIGUOUS_TEXT =
      Pattern.compile("Found multiple elements with the text: (.+?)\\s*$");

  // A line that clicks what it finds, or names it a button.
  private static final Pattern BUTTON_USE =
      Pattern.compile("(?i)click\\(|(?:button|submit|btn)\\w*\\s*=");

  /**
   * Tells apart the elements a test's {@code getByText('Create Employee')} found several of (the
   * page heading and its submit button, run 30: seven tests): a query on a line that clicks or
   * names a button becomes {@code getByRole('button', { name })}, any other {@code
   * getAllByText(…)[0]}. Only in tests that failed that way, and only queries for exactly that
   * string.
   *
   * @param buildOutput the build's output
   * @param files the project's files; changed tests are updated here
   * @return the changed tests and a note each
   */
  static ImportFixer.Fixes ambiguousTextQueries(String buildOutput, Map<String, String> files) {
    Map<String, String> changed = new LinkedHashMap<>();
    List<String> notes = new ArrayList<>();
    vitestMessages(buildOutput, AMBIGUOUS_TEXT)
        .forEach(
            (path, found) -> {
              String content = files.get(path);
              if (content == null) {
                return;
              }
              String next = content;
              for (String text : found) {
                String before = next;
                next = disambiguated(next, text);
                if (!next.equals(before)) {
                  notes.add(
                      path
                          + ": tells apart the elements that say \""
                          + text
                          + "\" (the button by role)");
                }
              }
              if (!next.equals(content)) {
                changed.put(path, next);
              }
            });
    files.putAll(changed);
    return new ImportFixer.Fixes(changed, notes);
  }

  // Each getByText('text') rewritten by what its line does with the element.
  private static String disambiguated(String content, String text) {
    Pattern query = Pattern.compile("\\bgetByText\\((['\"])" + Pattern.quote(text) + "\\1\\)");
    StringBuilder out = new StringBuilder();
    for (String line : content.split("\n", -1)) {
      Matcher q = query.matcher(line);
      boolean button = BUTTON_USE.matcher(line).find();
      StringBuilder l = new StringBuilder();
      while (q.find()) {
        String literal = q.group(1) + text + q.group(1);
        q.appendReplacement(
            l,
            Matcher.quoteReplacement(
                button
                    ? "getByRole('button', { name: " + literal + " })"
                    : "getAllByText(" + literal + ")[0]"));
      }
      q.appendTail(l);
      out.append(l).append('\n');
    }
    out.setLength(out.length() - 1);
    return out.toString();
  }

  // The line naming a test file in vitest's output: " FAIL  src/a.test.tsx > A > b" (details) or
  // " ❯ src/a.test.tsx (12 tests | 8 failed) 81ms" (summary).
  private static final Pattern VITEST_FILE_LINE =
      Pattern.compile(
          "^\\s*(?:FAIL\\s+(\\S+?)(?:\\s+>|\\s+\\[|$)|❯\\s+(\\S+\\.[cm]?[jt]sx?)\\s+\\()");

  /**
   * What vitest said about each test file: every match of {@code message} (its first group, or the
   * whole match) under the file named last before it. vitest names the file either in a detailed
   * {@code FAIL path > test} block or in its summary list ({@code ❯ path (n tests | m failed)},
   * then {@code × test} and {@code → message}); run 34's ambiguous queries came only in the
   * summary, and no fix saw them in five rounds.
   *
   * @param buildOutput the build's output
   * @param message what to look for on a line
   * @return the messages found, per test file, in order
   */
  static Map<String, Set<String>> vitestMessages(String buildOutput, Pattern message) {
    Map<String, Set<String>> found = new LinkedHashMap<>();
    String file = null;
    for (String line : (buildOutput == null ? "" : buildOutput).split("\n")) {
      Matcher f = VITEST_FILE_LINE.matcher(line);
      if (f.find()) {
        file = f.group(1) != null ? f.group(1) : f.group(2);
      }
      Matcher m = message.matcher(line);
      if (file != null && m.find()) {
        found
            .computeIfAbsent(file, k -> new LinkedHashSet<>())
            .add(m.groupCount() > 0 ? m.group(1) : m.group());
      }
    }
    return found;
  }

  // "jsonPath("$.x", is(2000000.0))", "…equalTo(5.5d)…", "…closeTo(130000.0, 0.001)…".
  private static final Pattern JSON_PATH_DECIMAL =
      Pattern.compile(
          "jsonPath\\(\\s*(\"(?:[^\"\\\\]|\\\\.)*\")\\s*,\\s*"
              + "(?:(?:is|equalTo)\\(\\s*(-?\\d+\\.\\d*[dDfF]?)\\s*\\)"
              + "|(closeTo\\(\\s*-?\\d+(?:\\.\\d*)?[dD]?\\s*,[^()]*\\)))\\s*\\)"
              + "|jsonPath\\(\\s*(\"(?:[^\"\\\\]|\\\\.)*\")\\s*\\)\\.value\\(\\s*"
              + "(closeTo\\([^()]*\\))\\s*\\)");

  /**
   * Compares a decimal {@code jsonPath} value with {@code .value(…)}, which converts the JSON
   * number to the expected type, instead of {@code is(2000000.0)} or {@code closeTo(…)}: a {@code
   * BigDecimal} with no fraction is written as an integer, which those matchers never equal (run
   * 28: 7 failed tests).
   *
   * @param files the project's files; changed tests are updated here
   * @return the changed tests and a note each
   */
  static ImportFixer.Fixes jsonPathNumbers(Map<String, String> files) {
    Map<String, String> changed = new LinkedHashMap<>();
    List<String> notes = new ArrayList<>();
    for (Map.Entry<String, String> e : files.entrySet()) {
      String content = e.getValue();
      if (!e.getKey().endsWith(".java") || content == null || !content.contains("jsonPath(")) {
        continue;
      }
      Matcher m = JSON_PATH_DECIMAL.matcher(content);
      StringBuilder sb = new StringBuilder();
      int n = 0;
      while (m.find()) {
        String path = m.group(1) != null ? m.group(1) : m.group(4);
        String closeTo = m.group(3) != null ? m.group(3) : m.group(5);
        // closeTo takes a Double; Spring reads a whole number (a BigDecimal 1) as an Integer.
        String value = closeTo == null ? m.group(2) : closeTo + ", Double.class";
        m.appendReplacement(
            sb, Matcher.quoteReplacement("jsonPath(" + path + ").value(" + value + ")"));
        n++;
      }
      if (n > 0) {
        m.appendTail(sb);
        changed.put(e.getKey(), sb.toString());
        notes.add(e.getKey() + ": compares " + n + " decimal jsonPath value(s) with value(…)");
      }
    }
    files.putAll(changed);
    return new ImportFixer.Fixes(changed, notes);
  }

  // A RestClient body stub with a bare any(), on its own line or in a when(…)/doReturn(…) chain.
  private static final Pattern BARE_BODY_STUB =
      Pattern.compile("\\.body\\(\\s*any\\(\\s*\\)\\s*\\)");

  /**
   * Stubs RestClient's {@code body(Object)} with {@code any(Object.class)} where a test wrote
   * {@code body(any())}, when Mockito reports a strict-stubbing mismatch on {@code body}: {@code
   * RequestBodySpec.body} is overloaded, and a bare {@code any()} binds to {@code
   * body(StreamingHttpOutputMessage.Body)}, so the code's {@code body(map)} never matches (run 86:
   * every service test, through three repair rounds).
   *
   * @param buildOutput the failed build's output
   * @param files the project's files; changed tests are updated here
   * @return the changed tests and a note each
   */
  static ImportFixer.Fixes overloadedBodyStubs(String buildOutput, Map<String, String> files) {
    Map<String, String> changed = new LinkedHashMap<>();
    List<String> notes = new ArrayList<>();
    if (!buildOutput.contains("Strict stubbing argument mismatch")
        || !buildOutput.contains("'body' method")) {
      return new ImportFixer.Fixes(changed, notes);
    }
    for (Map.Entry<String, String> e : files.entrySet()) {
      String content = e.getValue();
      if (!e.getKey().endsWith(".java") || content == null || !content.contains("RestClient")) {
        continue;
      }
      Matcher m = BARE_BODY_STUB.matcher(content);
      int n = 0;
      StringBuilder sb = new StringBuilder();
      while (m.find()) {
        m.appendReplacement(sb, Matcher.quoteReplacement(".body(any(Object.class))"));
        n++;
      }
      if (n > 0) {
        m.appendTail(sb);
        changed.put(e.getKey(), sb.toString());
        notes.add(
            e.getKey() + ": stubs RestClient's body(Object) with any(Object.class) (" + n + ")");
      }
    }
    files.putAll(changed);
    return new ImportFixer.Fixes(changed, notes);
  }

  // tsc: "src/r.tsx(2,25): error TS2305: Module '"@/pages/List"' has no exported member 'Create'."
  // (TS2614, TS2724 "… named 'Edit'. Did you mean …?" alike).
  private static final Pattern NO_EXPORTED_MEMBER =
      Pattern.compile(
          "(?m)^([\\w./@-]+\\.[jt]sx?)\\((\\d+),\\d+\\): error TS(?:2305|2614|2724):"
              + " (?:Module )?'\"([^\"]+)\"' has no exported member(?: named)? '([\\w$]+)'");

  private static final Pattern SINGLE_LINE_IMPORT =
      Pattern.compile(
          "^(\\s*import\\s+(?:type\\s+)?\\{)([^}]*)(\\}\\s*from\\s*)(['\"])([^'\"]+)\\4(.*)$");

  /**
   * Where a file imports a name from a module that doesn't export it, and exactly one other file of
   * the app does, imports it from that file instead: the module's default export as a default
   * import (run 28: the route table imported every entity's create, edit and detail pages from its
   * list page, 13 errors). Only single-line imports.
   *
   * @param buildOutput the failed build's output (tsc's)
   * @param files the project's files; changed files are updated here
   * @return the changed files and a note each
   */
  static ImportFixer.Fixes misplacedNamedImports(String buildOutput, Map<String, String> files) {
    // file → line (0-based) → names to move
    Map<String, Map<Integer, List<String>>> moves = new LinkedHashMap<>();
    Matcher m = NO_EXPORTED_MEMBER.matcher(buildOutput == null ? "" : buildOutput);
    while (m.find()) {
      moves
          .computeIfAbsent(m.group(1), k -> new java.util.TreeMap<>())
          .computeIfAbsent(Integer.parseInt(m.group(2)) - 1, k -> new ArrayList<>())
          .add(m.group(4));
    }
    Map<String, String> changed = new LinkedHashMap<>();
    List<String> notes = new ArrayList<>();
    moves.forEach(
        (path, byLine) -> {
          String content = files.get(path);
          if (content == null) {
            return;
          }
          List<String> lines = new ArrayList<>(content.lines().toList());
          List<String> moved = new ArrayList<>();
          for (Map.Entry<Integer, List<String>> e : byLine.entrySet()) {
            Matcher imp =
                e.getKey() < lines.size()
                    ? SINGLE_LINE_IMPORT.matcher(lines.get(e.getKey()))
                    : null;
            if (imp == null || !imp.matches()) {
              continue;
            }
            List<String> kept = new ArrayList<>();
            List<String> added = new ArrayList<>();
            for (String entry : imp.group(2).split(",")) {
              String name = entry.strip();
              if (name.isEmpty()) {
                continue;
              }
              Export home = e.getValue().contains(name) ? exporter(name, path, files) : null;
              if (home == null) {
                kept.add(name);
                continue;
              }
              String spec = moduleSpec(path, imp.group(5), home.path());
              String q = imp.group(4);
              added.add(
                  (home.isDefault() ? "import " + name : "import { " + name + " }")
                      + " from "
                      + q
                      + spec
                      + q
                      + ";");
              moved.add(name);
            }
            if (added.isEmpty()) {
              continue;
            }
            List<String> replacement = new ArrayList<>();
            if (!kept.isEmpty()) {
              replacement.add(
                  imp.group(1)
                      + " "
                      + String.join(", ", kept)
                      + " "
                      + imp.group(3)
                      + imp.group(4)
                      + imp.group(5)
                      + imp.group(4)
                      + imp.group(6));
            }
            replacement.addAll(added);
            lines.set(e.getKey(), String.join("\n", replacement));
          }
          if (!moved.isEmpty()) {
            String fixed = String.join("\n", lines) + (content.endsWith("\n") ? "\n" : "");
            files.put(path, fixed);
            changed.put(path, fixed);
            notes.add(
                path
                    + ": imports "
                    + String.join(", ", moved)
                    + " from the files that export them");
          }
        });
    return new ImportFixer.Fixes(changed, notes);
  }

  /** The file that exports a name, and whether as its default export. */
  private record Export(String path, boolean isDefault) {}

  // The one app file (not a test, not the importer) exporting a name: by name (an export list on
  // one line; a block of re-exports spanning lines doesn't count), else as the default export of a
  // file named after it.
  private static @Nullable Export exporter(
      String name, String importer, Map<String, String> files) {
    String n = Pattern.quote(name);
    Pattern named =
        Pattern.compile(
            "(?m)^export\\s+(?:declare\\s+)?(?:async\\s+)?"
                + "(?:function\\*?|const|let|var|class|interface|type|enum)\\s+"
                + n
                + "\\b|^export\\s*(?:type\\s*)?\\{[^}\\n]*\\b"
                + n
                + "\\b[^}\\n]*\\}\\s*;?\\s*$");
    Pattern byDefault =
        Pattern.compile(
            "(?m)^export\\s+default\\s+(?:(?:async\\s+)?function\\*?\\s+|class\\s+)?" + n + "\\b");
    List<Export> found = new ArrayList<>();
    files.forEach(
        (path, content) -> {
          if (content == null
              || path.equals(importer)
              || AppGenerator.isTestFile(path)
              || !path.matches(".*\\.[jt]sx?")) {
            return;
          }
          if (named.matcher(content).find()) {
            found.add(new Export(path, false));
          } else if (stem(path).equals(name) && byDefault.matcher(content).find()) {
            found.add(new Export(path, true));
          }
        });
    return found.size() == 1 ? found.get(0) : null;
  }

  // How the importer names the file: through the "@/" alias if its import did, else relatively.
  private static String moduleSpec(String importer, String original, String target) {
    String noExt = target.replaceFirst("\\.[jt]sx?$", "").replaceFirst("/index$", "");
    if (original.startsWith("@/") && noExt.startsWith("src/")) {
      return "@/" + noExt.substring("src/".length());
    }
    java.nio.file.Path from = java.nio.file.Path.of(importer).getParent();
    String rel =
        (from == null
                ? java.nio.file.Path.of(noExt)
                : from.relativize(java.nio.file.Path.of(noExt)))
            .toString()
            .replace('\\', '/');
    return rel.startsWith(".") ? rel : "./" + rel;
  }

  // tsc: "src/x.tsx(24,8): error TS2307: Cannot find module '@mui/icons-material' or its …"
  // Node, loading vite.config.ts (run 22, after tsc passed): "Error [ERR_MODULE_NOT_FOUND]: Cannot
  // find package '@vitejs/plugin-react' imported from …".
  private static final Pattern MISSING_MODULE =
      Pattern.compile(
          "(?:error TS2307: Cannot find module|Cannot find package)"
              + " '((?:@[\\w.-]+/)?[A-Za-z][\\w.-]*)[^']*'");

  // Node's own modules: never a package to add.
  private static final Set<String> NODE_MODULES =
      Set.of(
          "node",
          "fs",
          "path",
          "os",
          "url",
          "util",
          "crypto",
          "events",
          "stream",
          "http",
          "https",
          "child_process",
          "buffer",
          "process",
          "assert",
          "zlib",
          "net",
          "tty",
          "readline");

  /**
   * The packages a repair may add, at pinned versions: {@code git-agent.create-app.npm-allowlist}'s
   * default (git-agent#12).
   */
  static final Map<String, String> KNOWN_VERSIONS =
      GitAgentProperties.CreateApp.parseNpmAllowlist(
          GitAgentProperties.CreateApp.DEFAULT_NPM_ALLOWLIST);

  /** How a note about packages a repair may not add starts. */
  static final String NOT_ADDED = "package.json: did not add ";

  /** The property that lists the packages a repair may add. */
  static final String ALLOWLIST_PROPERTY = "git-agent.create-app.npm-allowlist";

  /**
   * {@link #missingPackages(String, Map, Map)} with the default allowlist.
   *
   * @param buildOutput the failed build's output
   * @param files the project's files; {@code package.json} is updated here
   * @return the changed {@code package.json} and notes, or nothing
   */
  static ImportFixer.Fixes missingPackages(String buildOutput, Map<String, String> files) {
    return missingPackages(buildOutput, files, KNOWN_VERSIONS);
  }

  /**
   * Adds each package tsc can't find (TS2307 on a bare module name, not a relative path or an
   * alias) to {@code package.json}'s dependencies, when it is on the allowlist, at the version the
   * allowlist pins. Any other package is not added (git-agent#12: a package is the model's choice
   * and npm runs its code in the build), and a note says so, naming the property to add it to. A
   * package already listed is left alone (its types are the problem). In run 12 four pages imported
   * {@code @mui/icons-material}, which the plan's {@code package.json} didn't list, and three
   * repair rounds never touched {@code package.json}.
   *
   * @param buildOutput the failed build's output
   * @param files the project's files; {@code package.json} is updated here
   * @param allowlist package name → pinned version
   * @return the changed {@code package.json} and notes, or nothing
   */
  static ImportFixer.Fixes missingPackages(
      String buildOutput, Map<String, String> files, Map<String, String> allowlist) {
    Map<String, String> changed = new LinkedHashMap<>();
    List<String> notes = new ArrayList<>();
    String pkg = files.get("package.json");
    if (buildOutput == null || pkg == null) {
      return new ImportFixer.Fixes(changed, notes);
    }
    Matcher m = MISSING_MODULE.matcher(buildOutput);
    List<String> wanted = new ArrayList<>();
    while (m.find()) {
      String name = m.group(1);
      if (!NODE_MODULES.contains(name) && !wanted.contains(name)) {
        wanted.add(name);
      }
    }
    if (wanted.isEmpty()) {
      return new ImportFixer.Fixes(changed, notes);
    }
    try {
      JsonNode root = JSONC.readTree(pkg);
      if (!(root instanceof ObjectNode obj)) {
        return new ImportFixer.Fixes(changed, notes);
      }
      ObjectNode deps =
          obj.get("dependencies") instanceof ObjectNode d ? d : obj.putObject("dependencies");
      JsonNode dev = obj.path("devDependencies");
      List<String> added = new ArrayList<>();
      List<String> refused = new ArrayList<>();
      for (String name : wanted) {
        if (deps.has(name) || dev.has(name)) {
          continue;
        }
        String version = allowlist.get(name);
        if (version == null) {
          refused.add(name);
          continue;
        }
        deps.put(name, version);
        added.add(name + " " + version);
      }
      if (!added.isEmpty()) {
        changed.put("package.json", obj.toPrettyString() + "\n");
        notes.add("package.json: added " + String.join(", ", added) + " (imported, not listed)");
      }
      if (!refused.isEmpty()) {
        notes.add(notAllowed(refused, "imported, not listed"));
      }
    } catch (JsonProcessingException e) {
      log.debug("BuildRepairs: package.json isn't JSON: {}", e.getMessage());
    }
    files.putAll(changed);
    return new ImportFixer.Fixes(changed, notes);
  }

  /**
   * The note for packages a repair would have added but may not.
   *
   * @param names the packages
   * @param why why they were wanted
   * @return the note
   */
  static String notAllowed(List<String> names, String why) {
    return NOT_ADDED
        + String.join(", ", names)
        + " ("
        + why
        + "): not on "
        + ALLOWLIST_PROPERTY
        + "; add it there with a pinned version (name@1.2.3), or change the code not to need it";
  }

  /**
   * Returns {@code content} with {@code name} imported from {@code module}: added to the braces of
   * its value import from that module ({@code import React, { useEffect } from 'react'}), after a
   * default-only import ({@code import React from 'react'}), or as a new first line.
   *
   * @param content the file
   * @param name the name to import
   * @param module the module it comes from
   * @return the file with the import
   */
  static String withNamedImport(String content, String name, String module) {
    String from = "from\\s+['\"]" + Pattern.quote(module) + "['\"]";
    Matcher braces =
        Pattern.compile("(?m)^import\\s+(?!type\\b)([\\w$]+\\s*,\\s*)?\\{([^}]*)\\}\\s*" + from)
            .matcher(content);
    if (braces.find()) {
      String inner = braces.group(2).strip();
      String list = inner.isEmpty() ? name : inner.replaceAll(",\\s*$", "") + ", " + name;
      return content.substring(0, braces.start(2))
          + " "
          + list
          + " "
          + content.substring(braces.end(2));
    }
    Matcher def = Pattern.compile("(?m)^import\\s+([\\w$]+)(\\s+" + from + ")").matcher(content);
    if (def.find()) {
      return content.substring(0, def.end(1))
          + ", { "
          + name
          + " }"
          + content.substring(def.end(1));
    }
    return "import { " + name + " } from '" + module + "';\n" + content;
  }

  // npm: "npm error 404 Not Found - GET https://registry.npmjs.org/vitest-ui - Not found"
  private static final Pattern NPM_404 =
      Pattern.compile("404 Not Found - GET https?://\\S+?/((?:@[^/\\s]+(?:/|%2[fF]))?[^/\\s]+) - ");

  // npm: "npm error notarget No matching version found for vite@^9.9.9."
  private static final Pattern NPM_NOTARGET =
      Pattern.compile(
          "No matching version found for ((?:@[^@\\s/]+/)?[^@\\s]+)@(\\S+?)\\.?$",
          Pattern.MULTILINE);

  /** Packages a coder names that don't exist, and the real package. */
  static final Map<String, String> PACKAGE_RENAMES =
      Map.of(
          "vitest-ui", "@vitest/ui",
          "testing-library-react", "@testing-library/react",
          "testing-library-jest-dom", "@testing-library/jest-dom");

  /**
   * Fixes {@code package.json} entries npm can't install: a package that doesn't exist (404) is
   * renamed to the real one when it's a known misspelling, else removed; a version that doesn't
   * exist (notarget) is pinned from the allowlist. In run 13 the plan's {@code package.json} listed
   * {@code vitest-ui} (it's {@code @vitest/ui}) and a whole repair round went to that.
   *
   * @param buildOutput the failed build's output
   * @param files the project's files; {@code package.json} is updated here
   * @return the changed {@code package.json} and a note, or nothing
   */
  static ImportFixer.Fixes unknownPackages(String buildOutput, Map<String, String> files) {
    return unknownPackages(buildOutput, files, KNOWN_VERSIONS);
  }

  /**
   * Fixes {@code package.json} entries npm can't install: a package that doesn't exist (404) is
   * removed, and where it is a known misspelling the real one is added at the allowlist's pinned
   * version; a version that doesn't exist (notarget) becomes the allowlist's pinned version. A
   * package that isn't on the allowlist is never added or re-versioned (git-agent#12, which ended
   * the {@code latest} fallback); a note says so.
   *
   * @param buildOutput the failed build's output
   * @param files the project's files; {@code package.json} is updated here
   * @param allowlist package name → pinned version
   * @return the changed {@code package.json} and notes, or nothing
   */
  static ImportFixer.Fixes unknownPackages(
      String buildOutput, Map<String, String> files, Map<String, String> allowlist) {
    Map<String, String> changed = new LinkedHashMap<>();
    List<String> notes = new ArrayList<>();
    String pkg = files.get("package.json");
    if (buildOutput == null || pkg == null) {
      return new ImportFixer.Fixes(changed, notes);
    }
    Map<String, String> missing = new LinkedHashMap<>();
    Matcher m = NPM_404.matcher(buildOutput);
    while (m.find()) {
      missing.put(m.group(1).replace("%2f", "/").replace("%2F", "/"), null);
    }
    Matcher v = NPM_NOTARGET.matcher(buildOutput);
    while (v.find()) {
      missing.put(v.group(1), v.group(2));
    }
    if (missing.isEmpty()) {
      return new ImportFixer.Fixes(changed, notes);
    }
    try {
      JsonNode root = JSONC.readTree(pkg);
      if (!(root instanceof ObjectNode obj)) {
        return new ImportFixer.Fixes(changed, notes);
      }
      List<String> done = new ArrayList<>();
      List<String> refused = new ArrayList<>();
      for (String section : List.of("dependencies", "devDependencies")) {
        if (!(obj.get(section) instanceof ObjectNode deps)) {
          continue;
        }
        for (Map.Entry<String, String> e : missing.entrySet()) {
          String name = e.getKey();
          if (!deps.has(name)) {
            continue;
          }
          if (e.getValue() != null) {
            String pinned = allowlist.get(name);
            if (pinned == null) {
              refused.add(name + "@" + e.getValue());
            } else if (!pinned.equals(deps.get(name).asText())) {
              deps.put(name, pinned);
              done.add(name + " " + e.getValue() + " → " + pinned + " (no such version)");
            }
            continue;
          }
          deps.remove(name);
          String real = PACKAGE_RENAMES.get(name);
          if (real == null) {
            done.add("removed " + name + " (no such package)");
          } else if (allowlist.containsKey(real)) {
            if (!deps.has(real)) {
              deps.put(real, allowlist.get(real));
            }
            done.add(name + " → " + real + " " + allowlist.get(real) + " (no such package)");
          } else {
            done.add("removed " + name + " (no such package)");
            refused.add(real);
          }
        }
      }
      if (!done.isEmpty()) {
        changed.put("package.json", obj.toPrettyString() + "\n");
        notes.add("package.json: " + String.join(", ", done));
      }
      if (!refused.isEmpty()) {
        notes.add(notAllowed(refused, "npm couldn't install what was listed"));
      }
    } catch (JsonProcessingException e) {
      log.debug("BuildRepairs: package.json isn't JSON: {}", e.getMessage());
    }
    files.putAll(changed);
    return new ImportFixer.Fixes(changed, notes);
  }

  /** Failed tests listed per build, at most. */
  static final int MAX_FAILURES = 30;

  /** Characters of a failure message kept. */
  static final int MAX_MESSAGE = 240;

  private static final Pattern TESTS_RAN = Pattern.compile("\\d+ tests? completed, \\d+ failed");

  /**
   * Adds the failed tests to a Gradle build's output when its tests ran and some failed: Gradle's
   * own output (the end of it, all the report gets) says only "84 tests completed, 25 failed". Each
   * line names the test file, the test and the first line of its failure, plus the first stack
   * frame in the app's own code. In run 8 the API compiled and 25 of 84 tests failed; the planner,
   * seeing no names, rewrote ten services twice and broke the build.
   *
   * @param result the build's result
   * @param repoDir the repo root ({@code build/test-results/test})
   * @param files the project's files, to name each test's source file
   * @param javaPackage the app's package, for the stack frame
   * @return the result, with a "Failed tests" section appended if there were any
   */
  static BuildVerifier.Result withTestFailures(
      BuildVerifier.Result result,
      File repoDir,
      Map<String, String> files,
      @Nullable String javaPackage) {
    if (result.status() != BuildVerifier.Status.FAILED
        || javaPackage == null
        || !TESTS_RAN.matcher(result.output()).find()) {
      return result;
    }
    List<String> failures =
        testFailures(new File(repoDir, "build/test-results/test"), files, javaPackage);
    if (failures.isEmpty()) {
      return result;
    }
    return new BuildVerifier.Result(
        result.status(),
        result.output() + "\n\nFailed tests (build/test-results):\n" + String.join("\n", failures));
  }

  /**
   * Reads the failed tests from JUnit XML reports.
   *
   * @param dir {@code build/test-results/test}
   * @param files the project's files
   * @param javaPackage the app's package
   * @return lines {@code "FAILED path Class.method: message (at frame)"}, at most {@link
   *     #MAX_FAILURES}
   */
  static List<String> testFailures(File dir, Map<String, String> files, String javaPackage) {
    File[] reports = dir.listFiles((d, n) -> n.startsWith("TEST-") && n.endsWith(".xml"));
    List<String> out = new ArrayList<>();
    if (reports == null) {
      return out;
    }
    Arrays.sort(reports, Comparator.comparing(File::getName));
    for (File report : reports) {
      try {
        NodeList cases = parse(report).getElementsByTagName("testcase");
        for (int i = 0; i < cases.getLength() && out.size() < MAX_FAILURES; i++) {
          Element tc = (Element) cases.item(i);
          NodeList fails = tc.getElementsByTagName("failure");
          if (fails.getLength() == 0) {
            fails = tc.getElementsByTagName("error");
          }
          if (fails.getLength() > 0) {
            out.add(line(tc, (Element) fails.item(0), files, javaPackage));
          }
        }
      } catch (IOException | SAXException | ParserConfigurationException e) {
        log.debug("BuildRepairs: can't read {}: {}", report, e.getMessage());
      }
    }
    return out;
  }

  private static String line(
      Element tc, Element failure, Map<String, String> files, String javaPackage) {
    String cls = tc.getAttribute("classname");
    String path = "src/test/java/" + cls.replace('.', '/') + ".java";
    String where = files.containsKey(path) ? path : cls;
    String message = failure.getAttribute("message");
    if (message.isBlank()) {
      message = failure.getAttribute("type");
    }
    message = cut(summary(message));
    String frame =
        failure
            .getTextContent()
            .lines()
            .map(String::strip)
            .filter(l -> l.startsWith("at " + javaPackage + "."))
            .findFirst()
            .map(l -> " (" + l + ")")
            .orElse("");
    // Run 15: "Failed to load ApplicationContext" hid its cause (a derived query on a field the
    // entity doesn't have) deep in the stack trace; the last "Caused by:" is the root.
    String cause =
        rootCause(failure.getTextContent())
            + unnecessaryStubs(failure.getTextContent())
            + unwantedCalls(failure.getTextContent());
    String simple = cls.substring(cls.lastIndexOf('.') + 1);
    return "FAILED "
        + where
        + " "
        + simple
        + "."
        + tc.getAttribute("name")
        + ": "
        + message
        + frame
        + cause;
  }

  // Mockito: "Following stubbings are unnecessary …:\n  1. -> at com.x.FooTest.m(FooTest.java:42)".
  private static final Pattern STUB_FRAME =
      Pattern.compile("-> at ([\\w.$]+\\([\\w$]+\\.java:\\d+\\))");

  /** Unnecessary stubs named per failed test, at most. */
  static final int MAX_STUBS = 5;

  /**
   * Where Mockito found unnecessary stubs, as {@code " — unnecessary stubbing at frame"} per stub,
   * or {@code ""}: the message's first line names none (run 17: 13 of 36 failures).
   */
  static String unnecessaryStubs(String trace) {
    if (!trace.contains("UnnecessaryStubbingException")) {
      return "";
    }
    StringBuilder sb = new StringBuilder();
    Matcher m = STUB_FRAME.matcher(trace);
    for (int n = 0; n < MAX_STUBS && m.find(); n++) {
      sb.append(" — unnecessary stubbing at ").append(m.group(1));
    }
    return sb.toString();
  }

  // Mockito: "Wanted but not invoked:\nrepo.deleteById(1L);\n-> at
  // com.x.FooTest.m(FooTest.java:9)".
  private static final Pattern WANTED =
      Pattern.compile(
          "Wanted but not invoked:\\s*\\n(\\w+)\\.(\\w+)\\(.*?\\n-> at ([\\w.$]+\\([\\w$]+\\.java:\\d+\\))",
          Pattern.DOTALL);

  // One interaction: "repo.delete(\n    com.x.Department@68e24e7\n);" or "repo.findById(1L);".
  private static final Pattern INTERACTION =
      Pattern.compile("(?m)^(\\w+)\\.(\\w+)\\((.*?)\\);\\s*\\n-> at ", Pattern.DOTALL);

  /**
   * For Mockito's "Wanted but not invoked", the calls the code made on that mock instead, as {@code
   * " — verify at frame wants mock.m(…) but the code called mock.a(1 arg), mock.b(0 args)"}, or
   * {@code ""} (run 20: a test verified {@code deleteById} where the service called {@code
   * delete}).
   */
  static String unwantedCalls(String trace) {
    Matcher w = WANTED.matcher(trace);
    int at = trace.indexOf("However, there were");
    if (!w.find() || at < 0) {
      return "";
    }
    String mock = w.group(1);
    List<String> called = new ArrayList<>();
    Matcher m = INTERACTION.matcher(trace);
    m.region(at, trace.length());
    while (m.find()) {
      if (m.group(1).equals(mock)) {
        String args = m.group(3).strip();
        int n = args.isEmpty() ? 0 : args.split(",\\s*\\n").length;
        called.add(mock + "." + m.group(2) + "(" + n + (n == 1 ? " arg)" : " args)"));
      }
    }
    if (called.isEmpty()) {
      return "";
    }
    return " — verify at "
        + w.group(3)
        + " wants "
        + mock
        + "."
        + w.group(2)
        + "(…) but the code called "
        + String.join(", ", called);
  }

  /**
   * Root causes shown per failed test, at most (Spring's span lines: run 16's named both beans).
   */
  static final int MAX_CAUSE = 600;

  /**
   * The last {@code Caused by:} of a stack trace with the lines its message continues on, as {@code
   * " — root cause: …"}, or {@code ""}.
   */
  static String rootCause(String trace) {
    List<String> lines = trace.lines().map(String::strip).toList();
    int at = -1;
    for (int i = 0; i < lines.size(); i++) {
      if (lines.get(i).startsWith("Caused by: ")) {
        at = i;
      }
    }
    if (at < 0) {
      return "";
    }
    StringBuilder sb = new StringBuilder(lines.get(at).substring("Caused by: ".length()));
    for (int i = at + 1; i < lines.size(); i++) {
      String l = lines.get(i);
      if (l.startsWith("at ") || l.startsWith("... ") || l.isEmpty()) {
        break;
      }
      sb.append(' ').append(l);
    }
    String text = sb.toString();
    return " — root cause: "
        + (text.length() > MAX_CAUSE ? text.substring(0, MAX_CAUSE) + "…" : text);
  }

  /**
   * A failure message's first line; or, when that only introduces what follows (Mockito's "…
   * WantedButNotInvoked:" then the wanted call and the calls made), its lines joined, without
   * Mockito's "-> at" frames.
   */
  static String summary(String message) {
    String first = message.lines().findFirst().orElse("").strip();
    if (!first.isEmpty() && !first.endsWith(":")) {
      return first;
    }
    return String.join(
        " ",
        message
            .lines()
            .map(String::strip)
            .filter(l -> !l.isEmpty() && !l.startsWith("-> at ") && !l.startsWith("at "))
            .toList());
  }

  private static String cut(String text) {
    return text.length() > MAX_MESSAGE ? text.substring(0, MAX_MESSAGE) + "…" : text;
  }

  private static Document parse(File xml)
      throws ParserConfigurationException, IOException, SAXException {
    DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
    f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
    f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
    DocumentBuilder b = f.newDocumentBuilder();
    return b.parse(xml);
  }
}

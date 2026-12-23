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
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What a coder prompt says about the app's other files: each file's declarations, and the full text
 * of as many as fit. Model-free; split from {@link AppGenerator} (git-agent#38).
 */
final class FileOutlines {

  private FileOutlines() {}

  /** Declaration lines kept per file in the outline section. */
  static final int OUTLINE_LINES = 40;

  /**
   * Returns the context of the other files for one coder prompt: the declarations of every file (so
   * names match), then the full text of as many files as fit, those named in {@code hint} first,
   * then the most recently written.
   *
   * @param files the project's files (path → content)
   * @param exclude the file being written, left out
   * @param budget maximum characters
   * @param hint text naming the files that matter most (the task, a build log)
   * @return the context, or {@code ""} if there are no other files
   */
  static String filesContext(Map<String, String> files, String exclude, int budget, String hint) {
    List<String> others = new ArrayList<>(files.keySet());
    others.remove(exclude);
    if (others.isEmpty()) {
      return "";
    }
    StringBuilder sb = new StringBuilder("Declarations of the other files:\n\n");
    for (String p : others) {
      sb.append("--- ")
          .append(p)
          .append('\n')
          .append(outline(p, Objects.requireNonNullElse(files.get(p), "")))
          .append('\n');
    }
    sb.append('\n');
    List<String> order = new ArrayList<>(others);
    Collections.reverse(order);
    List<String> named = order.stream().filter(p -> mentions(hint, p)).toList();
    LinkedHashSet<String> full = new LinkedHashSet<>(named);
    full.addAll(order);
    StringBuilder texts = new StringBuilder();
    for (String p : full) {
      String block =
          AppGenerator.FILE_MARKER
              + p
              + " ===\n"
              + Objects.requireNonNullElse(files.get(p), "").strip()
              + "\n"
              + AppGenerator.END_MARKER
              + "\n\n";
      if (sb.length() + texts.length() + block.length() > budget) {
        continue;
      }
      texts.append(block);
    }
    if (!texts.isEmpty()) {
      sb.append("Full text of related files:\n\n").append(texts);
    }
    if (sb.length() > budget) {
      sb.setLength(budget);
      sb.append("\n(declarations cut for length)\n\n");
    }
    return sb.toString();
  }

  private static boolean mentions(String hint, String path) {
    if (hint == null || hint.isBlank()) {
      return false;
    }
    String base = path.substring(path.lastIndexOf('/') + 1);
    int dot = base.lastIndexOf('.');
    String stem = dot > 0 ? base.substring(0, dot) : base;
    return stem.length() > 2 && hint.contains(stem);
  }

  /**
   * Returns a file's declarations: for Java, the package, annotations that map or mark a class, and
   * the public, protected and private members; for TypeScript and JavaScript, the exports; for
   * anything else, its first lines. At most {@value #OUTLINE_LINES} lines.
   *
   * @param path the file's path
   * @param content its content
   * @return the outline
   */
  static String outline(String path, String content) {
    String ext = AppGenerator.extension(path);
    List<String> picked;
    if ("java".equals(ext) || "kt".equals(ext)) {
      picked =
          content
              .lines()
              .map(String::strip)
              .filter(FileOutlines::isJavaDeclaration)
              .map(l -> l.replaceAll("\\s*\\{\\s*$", ""))
              .toList();
    } else if (AppGenerator.SCRIPT_EXTENSIONS.contains(ext)) {
      picked = scriptOutline(content);
      return String.join(
          "\n",
          picked.size() > SCRIPT_OUTLINE_LINES ? picked.subList(0, SCRIPT_OUTLINE_LINES) : picked);
    } else if ("css".equals(ext) || "scss".equals(ext)) {
      picked = cssOutline(content);
    } else {
      picked = content.lines().limit(OUTLINE_LINES).toList();
    }
    if (picked.size() > OUTLINE_LINES) {
      picked = picked.subList(0, OUTLINE_LINES);
    }
    return String.join("\n", picked);
  }

  /** Lines of a TypeScript or JavaScript file's outline (members make it longer than others). */
  static final int SCRIPT_OUTLINE_LINES = 80;

  // A top-level line that opens a block whose members are its API: an object literal, interface,
  // type, class or enum (not a function's body, arrow functions included).
  private static final Pattern MEMBER_BLOCK =
      Pattern.compile(
          "(export\\s+)?(default\\s+)?(declare\\s+)?(abstract\\s+)?"
              + "((interface|type|class|enum)\\b.*|(const|let)\\b[^(]*=\\s*\\{\\s*)");

  // The first line of a member: a property, method or accessor (not the rest of a multi-line one),
  // or an enum constant.
  private static final Pattern MEMBER_START =
      Pattern.compile(
          "((async|static|readonly|public|private|protected|get|set|abstract)\\s+)*"
              + "[\\w$'\"\\[]+[\\]'\"]?\\??\\s*[:(<].*|\\w+\\s*(=.*)?,?");

  // An exported function (a hook, a helper), arrow functions included; its body isn't listed, only
  // the keys of the object it returns.
  private static final Pattern EXPORTED_FUNCTION =
      Pattern.compile(
          "export\\s+(default\\s+)?(async\\s+)?function\\b.*"
              + "|export\\s+(const|let)\\s+[\\w$]+\\s*(:[^=]*)?=\\s*(async\\s*)?(\\(|[\\w$]+\\s*=>|function\\b).*");

  // The key a line of a returned object literal starts with: "loading,", "refresh: load,",
  // "remove(id) {", "...state,".
  private static final Pattern RETURNED_KEY =
      Pattern.compile("(\\.\\.\\.)?[\\w$]+(?=\\s*([,:(]|$))");

  private static void addReturnedKey(List<String> keys, String part) {
    Matcher m = RETURNED_KEY.matcher(part.strip());
    if (m.lookingAt()) {
      keys.add(m.group());
    }
  }

  // A top-level type a file declares without exporting it: a component's props.
  private static final Pattern LOCAL_TYPE = Pattern.compile("(interface|type|enum)\\s+\\w+.*");

  /**
   * Returns a TypeScript or JavaScript file's outline: its top-level exports, the interfaces and
   * types it declares (a component's props usually aren't exported), and the members of exported
   * objects, interfaces, types, classes and enums, indented. In run 11 the outline gave only {@code
   * export const employeeApi}, so every page guessed its methods ({@code getById}, {@code delete}
   * for {@code get}, {@code remove}) and every page's props were guessed by {@code App.tsx}.
   *
   * @param content the file's content
   * @return the outline lines
   */
  static List<String> scriptOutline(String content) {
    List<String> out = new ArrayList<>();
    int depth = 0;
    boolean members = false;
    boolean fn = false;
    boolean inReturn = false;
    List<String> returned = new ArrayList<>();
    List<String> lastReturn = new ArrayList<>();
    for (String raw : content.lines().toList()) {
      String line = raw.strip();
      int start = depth;
      depth = Math.max(0, depth + braceDelta(line));
      if (line.startsWith("//") || line.startsWith("*") || line.startsWith("/*")) {
        continue;
      }
      if (start == 0) {
        boolean top = line.startsWith("export ") || LOCAL_TYPE.matcher(line).matches();
        if (top) {
          out.add(line.replaceAll("[\\s{=(]+$", ""));
        }
        members = top && depth > 0 && MEMBER_BLOCK.matcher(line).matches();
        if (top) {
          fn = !members && EXPORTED_FUNCTION.matcher(line).matches();
          lastReturn = new ArrayList<>();
        }
        if (depth == 0 && line.endsWith(";")) {
          fn = false;
        }
      } else if (fn && start == 1 && line.startsWith("return {")) {
        returned = new ArrayList<>();
        String rest = line.substring("return {".length());
        if (depth == 1) {
          // A line that leaves the depth where it found it has its closing brace.
          for (String part : rest.substring(0, rest.lastIndexOf('}')).split(",")) {
            addReturnedKey(returned, part);
          }
          lastReturn = returned;
        } else {
          addReturnedKey(returned, rest);
          inReturn = true;
        }
      } else if (inReturn && start == 2) {
        addReturnedKey(returned, line);
      }
      if (inReturn && depth <= 1) {
        lastReturn = returned;
        inReturn = false;
      }
      if (fn && start > 0 && depth == 0) {
        if (!lastReturn.isEmpty()) {
          String keys = String.join(", ", lastReturn);
          out.add(
              "  returns { " + (keys.length() > 300 ? keys.substring(0, 300) + "…" : keys) + " }");
        }
        fn = false;
        lastReturn = new ArrayList<>();
      }
      if (start == 1 && members && MEMBER_START.matcher(line).matches()) {
        String member = line.replaceAll("\\s*(\\{|=>\\s*\\{?|=)\\s*$", "");
        out.add("  " + (member.length() > 160 ? member.substring(0, 160) + "…" : member));
      }
      if (depth == 0 && members) {
        out.add("}");
        members = false;
      }
    }
    return out;
  }

  // Opening minus closing braces on one line, outside string literals and line comments.
  private static int braceDelta(String line) {
    int delta = 0;
    char quote = 0;
    boolean escaped = false;
    for (int i = 0; i < line.length(); i++) {
      char c = line.charAt(i);
      if (escaped) {
        escaped = false;
      } else if (quote != 0) {
        if (c == '\\') {
          escaped = true;
        } else if (c == quote) {
          quote = 0;
        }
      } else if (c == '"' || c == '\'' || c == '`') {
        quote = c;
      } else if (c == '/' && i + 1 < line.length() && line.charAt(i + 1) == '/') {
        break;
      } else if (c == '{') {
        delta++;
      } else if (c == '}') {
        delta--;
      }
    }
    return delta;
  }

  /**
   * Returns a stylesheet's class names (what {@code styles.x} in a CSS module refers to), one line.
   *
   * @param content the stylesheet
   * @return the outline lines: one line of class names, or none
   */
  static List<String> cssOutline(String content) {
    Set<String> names = new LinkedHashSet<>();
    Matcher m = CSS_CLASS.matcher(content.replaceAll("(?s)/\\*.*?\\*/", ""));
    while (m.find()) {
      names.add(m.group(1));
    }
    return names.isEmpty() ? List.of() : List.of("classes: ." + String.join(" .", names));
  }

  private static final Pattern CSS_CLASS = Pattern.compile("\\.(-?[A-Za-z_][\\w-]*)(?=[^{};]*\\{)");

  private static boolean isJavaDeclaration(String line) {
    if (line.startsWith("package ")
        || line.startsWith("public ")
        || line.startsWith("protected ")
        || line.startsWith("private ")
        || line.startsWith("record ")
        || line.startsWith("interface ")
        || line.startsWith("class ")
        || line.startsWith("enum ")) {
      return true;
    }
    return line.startsWith("@")
        && (line.contains("Mapping")
            || line.matches(
                "@(RestController|Controller|Service|Repository|Component|Configuration|Entity|"
                    + "Table|Query)\\b.*"));
  }
}

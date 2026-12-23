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

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.json.JsonReadFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Turns a coder's answer into one file's text: cuts what a model adds around the code (a second
 * copy of the file, prose before and after, stray closers, redundant exports) and refuses JSON that
 * doesn't parse. Model-free; split from {@link AppGenerator} (git-agent#38).
 */
final class AnswerText {

  private static final Logger log = LoggerFactory.getLogger(AnswerText.class);

  private AnswerText() {}

  /**
   * A line holding nothing but one XML-style tag ({@code </parameter>}) or a lone {@code <} or
   * {@code >}: debris of the model's own markup.
   */
  private static final Pattern STRAY_TAG =
      Pattern.compile("^\\s*(?:</?[A-Za-z][\\w:-]*>|[<>])\\s*$");

  /**
   * Files that can start or end with a bare tag line. A JSX/TSX module can't: its JSX sits inside
   * an expression ending in {@code )} or {@code ;}.
   */
  private static final Set<String> MARKUP_EXTENSIONS =
      Set.of("html", "htm", "xml", "xhtml", "svg", "vue", "md", "mdx");

  /** More lines than any file of a generated app needs: a coder answer run away. */
  static final int RUNAWAY_LINES = 800;

  /**
   * Whether a generated file is a runaway: longer than {@link #RUNAWAY_LINES}, as when the coder
   * writes helper after helper until its token limit cuts it off mid-function.
   *
   * @param content the generated content
   * @return whether to ask for it again
   */
  static boolean runaway(String content) {
    return content.lines().count() > RUNAWAY_LINES;
  }

  /**
   * The start of an answer with no edit blocks, on one line, for the log: what the repair coder
   * sent instead.
   *
   * @param answer the answer
   * @return {@code "; answer (N chars): ..."}
   */
  static String answerPreview(String answer) {
    String flat = answer.strip().replaceAll("\\s+", " ");
    return "; answer ("
        + answer.length()
        + " chars): "
        + flat.substring(0, Math.min(PREVIEW_CHARS, flat.length()));
  }

  private static final int PREVIEW_CHARS = 300;

  // A whole-line "export default Name;" and "export { a, b as c };" (not a re-export "from").
  private static final Pattern EXPORT_DEFAULT_NAME =
      Pattern.compile("export\\s+default\\s+[\\w$]+\\s*;?");

  private static final Pattern EXPORT_LIST = Pattern.compile("export\\s*\\{([^}]*)\\}\\s*;?");

  // "export const P = P;" or "const P = P;": a name aliased to itself, never valid.
  private static final Pattern SELF_ALIAS =
      Pattern.compile("(?:export\\s+)?(?:const|let|var)\\s+([\\w$]+)\\s*=\\s*\\1\\s*;?");

  private static final Pattern EXPORTED_DECLARATION =
      Pattern.compile(
          "export\\s+(?:declare\\s+)?(?:async\\s+)?(?:abstract\\s+)?"
              + "(?:function\\*?|const|let|var|class|interface|type|enum)\\s+([\\w$]+).*");

  /**
   * Drops the redundant export statements a coder piles at the end of a TypeScript or JavaScript
   * file: a second default export ({@code export default X;} or {@code export { X as default }}
   * when the file already has one), and {@code export { X }} for a name already exported. In run 13
   * most pages ended in {@code export default P; export { P }; export { P as default }; export { P
   * as P };}, and tsc reported each (TS2528, TS2300, TS2323, TS2484): 31 of 60 error lines. A name
   * aliased to itself ({@code export const P = P;}) goes too: run 28's pages ended in one after
   * {@code export function P}, 66 errors.
   *
   * @param path the file's path
   * @param content its content
   * @return the content without the redundant exports
   */
  static String tidyExports(String path, String content) {
    if (!AppGenerator.SCRIPT_EXTENSIONS.contains(AppGenerator.extension(path))) {
      return content;
    }
    List<String> lines = content.lines().toList();
    Set<String> exported = new HashSet<>();
    boolean hasDefault = false;
    for (String line : lines) {
      String t = line.strip();
      Matcher d = EXPORTED_DECLARATION.matcher(t);
      if (d.matches()) {
        exported.add(d.group(1));
      }
      hasDefault |= t.startsWith("export default ") && !EXPORT_DEFAULT_NAME.matcher(t).matches();
    }
    List<String> out = new ArrayList<>();
    boolean changed = false;
    for (String line : lines) {
      String t = line.strip();
      if (SELF_ALIAS.matcher(t).matches()) {
        changed = true;
        continue;
      }
      if (EXPORT_DEFAULT_NAME.matcher(t).matches()) {
        if (hasDefault) {
          changed = true;
          continue;
        }
        hasDefault = true;
      } else {
        Matcher list = EXPORT_LIST.matcher(t);
        if (list.matches()) {
          List<String> kept = new ArrayList<>();
          for (String entry : list.group(1).split(",")) {
            String e = entry.strip();
            if (e.isEmpty()) {
              continue;
            }
            String[] parts = e.split("\\s+as\\s+");
            String name = parts[parts.length - 1].strip();
            boolean keep = "default".equals(name) ? !hasDefault : exported.add(name);
            hasDefault |= "default".equals(name);
            if (keep) {
              kept.add(e);
            }
          }
          String rebuilt = "export { " + String.join(", ", kept) + " };";
          if (kept.isEmpty() || !rebuilt.equals(t)) {
            changed = true;
            if (kept.isEmpty()) {
              continue;
            }
            out.add(rebuilt);
            continue;
          }
        }
      }
      out.add(line);
    }
    if (!changed) {
      return content;
    }
    String tidied = String.join("\n", out).strip();
    return tidied.isEmpty() ? "" : tidied + "\n";
  }

  private static final ObjectMapper STRICT_JSON = new ObjectMapper();

  private static final ObjectMapper LENIENT_JSON =
      JsonMapper.builder()
          .enable(JsonReadFeature.ALLOW_JAVA_COMMENTS)
          .enable(JsonReadFeature.ALLOW_TRAILING_COMMA)
          .build();

  private static final Pattern TRAILING_COMMA = Pattern.compile(",(\\s*[}\\]])");

  /**
   * Checks a coder-written {@code .json} file parses. {@code tsconfig*.json} may have comments and
   * trailing commas (tsc allows them); any other JSON (npm reads {@code package.json} with {@code
   * JSON.parse}) must be strict, and a trailing comma is removed if that makes it parse. In run 7 a
   * repair round wrote {@code package.json} with a trailing comma and npm stopped there.
   *
   * @param path the file's path
   * @param content the coder's content
   * @return the content (trailing commas removed if needed), or {@code ""} if it isn't valid JSON,
   *     which callers treat as "not written"
   */
  static String checkedJson(String path, String content) {
    if (!path.endsWith(".json")) {
      return content;
    }
    String name = path.substring(path.lastIndexOf('/') + 1);
    if (name.startsWith("tsconfig")) {
      return parses(LENIENT_JSON, content) ? content : rejected(path);
    }
    if (parses(STRICT_JSON, content)) {
      return content;
    }
    String fixed = TRAILING_COMMA.matcher(content).replaceAll("$1");
    return parses(STRICT_JSON, fixed) ? fixed : rejected(path);
  }

  private static boolean parses(ObjectMapper mapper, String json) {
    try {
      mapper.readTree(json);
      return true;
    } catch (JsonProcessingException e) {
      return false;
    }
  }

  private static String rejected(String path) {
    log.warn("AppGenerator: {} isn't valid JSON; not written", path);
    return "";
  }

  /**
   * Cuts a coder answer down to one file: drops a leading {@code === FILE:} line, everything from a
   * later {@code === FILE:} or {@code === END ===} line, and a second copy of the file: in Java a
   * second {@code package} line; in TypeScript/JavaScript an {@code import} line after code, which
   * starts another file (in a test, only an import it already has: tests import after their {@code
   * vi.mock} calls, and run 30 lost four tests to that cut) (run 8 sent {@code
   * EmployeesFormPage.tsx} twice, 80 duplicate-identifier errors; run 10 appended a vitest test to
   * {@code SalaryRecordsPage.tsx}).
   *
   * @param path the file's path
   * @param content the coder's answer
   * @return the file's content
   */
  static String singleFile(String path, String content) {
    List<String> lines = new ArrayList<>(content.lines().toList());
    if (!lines.isEmpty() && lines.get(0).strip().startsWith(AppGenerator.FILE_MARKER.strip())) {
      lines.remove(0);
    }
    boolean java = path.endsWith(".java");
    boolean script = AppGenerator.SCRIPT_EXTENSIONS.contains(AppGenerator.extension(path));
    if (script) {
      lines = new ArrayList<>(withoutLeadingScriptProse(lines));
    }
    int cut = lines.size();
    boolean seenPackage = false;
    boolean seenCode = false;
    // A test imports after its vi.mock calls, so there only a repeated import starts a copy.
    boolean test = RepairHints.isTestFile(path);
    Set<String> imports = new HashSet<>();
    for (int i = 0; i < lines.size(); i++) {
      String line = lines.get(i);
      String stripped = line.strip();
      boolean marker =
          stripped.startsWith(AppGenerator.FILE_MARKER.strip())
              || AppGenerator.END_MARKER.equals(stripped);
      boolean importLine = line.startsWith("import ");
      boolean secondCopy =
          (java && line.startsWith("package ") && seenPackage)
              || (seenCode && importLine && (!test || imports.contains(line)));
      if (importLine) {
        imports.add(line);
      }
      if (marker || secondCopy) {
        cut = i;
        break;
      }
      seenPackage |= line.startsWith("package ");
      seenCode |= script && isCode(stripped) && !STRAY_TAG.matcher(line).matches();
    }
    List<String> kept = new ArrayList<>(lines.subList(0, cut));
    if (!MARKUP_EXTENSIONS.contains(AppGenerator.extension(path))) {
      // A bare tag line at either end is the model's own markup leaking (</parameter>,
      // </output>, a lone ">" in the 2026-11-13 run 3), never code in these languages. Blank
      // lines around it go too: in run 9 a test ended "}", "</thinking>", "" and the blank last
      // line kept the tag (javac: "class, interface, enum, or record expected").
      while (!kept.isEmpty()
          && (kept.get(kept.size() - 1).isBlank()
              || STRAY_TAG.matcher(kept.get(kept.size() - 1)).matches())) {
        kept.remove(kept.size() - 1);
      }
      while (!kept.isEmpty()
          && (kept.get(0).isBlank() || STRAY_TAG.matcher(kept.get(0)).matches())) {
        kept.remove(0);
      }
    }
    if (script) {
      kept = withoutTrailingClosers(kept);
    }
    if (java) {
      kept = withoutRepeatedMembers(withoutLeadingProse(kept));
    }
    if (java || script) {
      kept = withoutTrailingProse(kept, java);
    }
    String text = String.join("\n", kept).strip();
    // Run 19: a repair answer was only "… Here's the corrected file:" and no code, and it replaced
    // EmployeeForm.tsx. A Java or script file never ends in ":", so that is the preface alone.
    boolean source = java || script;
    return source && text.endsWith(":") && !text.contains("\n") ? "" : text;
  }

  // A line that only closes things: "</div>", ");", "}", ")}", "})", "];".
  private static final Pattern CLOSER_LINE =
      Pattern.compile("\\s*(</[\\w.]*>|\\)\\s*;?|\\}\\s*;?|\\)\\}|\\}\\)\\s*;?|\\]\\s*;?)\\s*");

  /**
   * A script's lines cut after the first top-level {@code }} (at column 0) of its closing run of
   * closer lines: what follows closes nothing. Run 20: answers ended {@code "}"} and then {@code
   * "</div>", " );", "}"} again, once or for thousands of lines until the token cap (TS1128,
   * TS1109; three rounds undone).
   */
  static List<String> withoutTrailingClosers(List<String> lines) {
    int tail = lines.size();
    while (tail > 0
        && (lines.get(tail - 1).isBlank() || CLOSER_LINE.matcher(lines.get(tail - 1)).matches())) {
      tail--;
    }
    for (int i = tail; i < lines.size(); i++) {
      String line = lines.get(i);
      if ("}".equals(line) || "};".equals(line)) {
        return lines.subList(0, i + 1);
      }
    }
    return lines;
  }

  // A member declaration at column 0, after its class closed: "public void check(A a) {".
  private static final Pattern TOP_LEVEL_METHOD =
      Pattern.compile(
          "(?:@\\w+\\s+)*(?:(?:public|protected|private|static|final|synchronized)\\s+)+"
              + "(?:<[^>]+>\\s+)?[\\w.<>\\[\\], ?]+\\s+(\\w+)\\s*\\(.*");

  /**
   * Java lines without a method the coder wrote again after the class closed: when the first {@code
   * }} at column 0 is followed by a method declaration the class already has, everything after that
   * brace goes. Run 102: StockMovementRules ended its class, then repeated {@code check(...)} and
   * another {@code }}; javac read that as an unnamed class ("unnamed classes are a preview
   * feature", "unnamed class should not have package declaration").
   *
   * @param lines the file's lines
   * @return the lines up to the class's closing brace, or all of them when nothing repeats
   */
  static List<String> withoutRepeatedMembers(List<String> lines) {
    int close = lines.indexOf("}");
    if (close < 0) {
      return lines;
    }
    int next = close + 1;
    while (next < lines.size() && lines.get(next).isBlank()) {
      next++;
    }
    if (next == lines.size()) {
      return lines;
    }
    Matcher m = TOP_LEVEL_METHOD.matcher(lines.get(next));
    if (!m.matches() || lines.get(next).matches(".*\\b(class|interface|enum|record)\\b.*")) {
      return lines;
    }
    Pattern declared =
        Pattern.compile("^\\s+.*\\b" + Pattern.quote(m.group(1)) + "\\s*\\(.*\\{\\s*$");
    boolean repeated =
        lines.subList(0, close).stream().anyMatch(l -> declared.matcher(l).matches());
    return repeated ? lines.subList(0, close + 1) : lines;
  }

  // A script line that is code or a comment, not a sentence: it starts like a statement or a
  // comment, or ends the way a statement or a block does.
  private static final Pattern SCRIPT_CODE_LINE =
      Pattern.compile(
          "\\s*(?:(?://|/\\*|\\*|@|['\"]use |(?:const|let|var|function|type|interface|declare|"
              + "describe|it|test|vi|jest|beforeEach|afterEach)\\b).*|.*[;{}(,]\\s*)");

  /**
   * Script lines without the reasoning a coder writes before the code: everything before the first
   * {@code import} or {@code export} line when each line there is blank, a markdown fence or a
   * sentence, never code or a comment. Run 99: a repair answer for a web test began with a sentence
   * ("TS1434: Unexpected keyword or identifier" at 1:1, 1:9, 1:12), and the round was undone.
   *
   * @param lines the file's lines
   * @return the lines from the first import or export on, or all of them when there is nothing to
   *     drop
   */
  static List<String> withoutLeadingScriptProse(List<String> lines) {
    int first = -1;
    for (int i = 0; i < lines.size(); i++) {
      if (lines.get(i).startsWith("import ") || lines.get(i).startsWith("export ")) {
        first = i;
        break;
      }
    }
    if (first <= 0) {
      return lines;
    }
    boolean prose = false;
    for (String line : lines.subList(0, first)) {
      String stripped = line.strip();
      if (stripped.isEmpty() || stripped.startsWith("```")) {
        continue;
      }
      if (SCRIPT_CODE_LINE.matcher(line).matches()) {
        return lines;
      }
      prose = true;
    }
    return prose ? lines.subList(first, lines.size()) : lines;
  }

  // A markdown line: a bullet, a heading, a numbered item, bold text or a quote.
  private static final Pattern MARKDOWN_LINE =
      Pattern.compile("\\s*(?:[-*+]\\s|#{1,6}\\s|\\d+\\.\\s|\\*\\*|>\\s).*");

  /**
   * Java lines without the reasoning a coder writes before the code: everything before the {@code
   * package} line when any of it is neither blank nor a comment. Run 67: a repair answer began with
   * three paragraphs about the fix, google-java-format couldn't parse the file, and two rounds
   * stalled on "L1 … class expected".
   *
   * @param lines the file's lines
   * @return the lines from the package line on, or all of them when there is nothing to drop
   */
  static List<String> withoutLeadingProse(List<String> lines) {
    int pkg = -1;
    for (int i = 0; i < lines.size(); i++) {
      if (lines.get(i).strip().startsWith("package ")) {
        pkg = i;
        break;
      }
    }
    if (pkg <= 0) {
      return lines;
    }
    boolean prose =
        lines.subList(0, pkg).stream()
            .map(String::strip)
            .anyMatch(
                l ->
                    !l.isEmpty()
                        && !l.startsWith("//")
                        && !l.startsWith("/*")
                        && !l.startsWith("*"));
    return prose ? lines.subList(pkg, lines.size()) : lines;
  }

  /**
   * Source lines without the notes a coder writes after the code: lines after the last top-level
   * {@code }} (or {@code };}) that are all markdown, or, in Java, that hold no code (no line ends
   * in {@code ;}, <code>{</code> or <code>}</code>, none is an annotation or a comment). Run 24: a
   * repair answer ended its test with "- **Stubbing discipline**: …" bullets (javac: "illegal
   * character"), and four rounds never got past it.
   *
   * @param lines the file's lines
   * @param java whether it's a Java file (else a script)
   * @return the lines up to the last top-level closer when the rest is prose; else all of them
   */
  static List<String> withoutTrailingProse(List<String> lines, boolean java) {
    int last = -1;
    for (int i = lines.size() - 1; i >= 0; i--) {
      if ("}".equals(lines.get(i)) || "};".equals(lines.get(i))) {
        last = i;
        break;
      }
    }
    if (last < 0) {
      return lines;
    }
    List<String> tail =
        lines.subList(last + 1, lines.size()).stream().filter(l -> !l.isBlank()).toList();
    boolean markdown = tail.stream().allMatch(l -> MARKDOWN_LINE.matcher(l).matches());
    boolean noCode =
        java
            && tail.stream()
                .map(String::strip)
                .noneMatch(
                    l ->
                        l.endsWith(";")
                            || l.endsWith("{")
                            || l.endsWith("}")
                            || l.startsWith("@")
                            || l.startsWith("//")
                            || l.startsWith("/*"));
    return markdown || noCode ? lines.subList(0, last + 1) : lines;
  }

  // A line past the imports: not blank, not an import or its continuation, not a comment.
  private static boolean isCode(String stripped) {
    return !stripped.startsWith("import ")
        && !stripped.startsWith("//")
        && !stripped.startsWith("/*")
        && !stripped.startsWith("*")
        && !stripped.startsWith("}")
        && !stripped.matches("['\"]use [\\w ]+['\"];?")
        && !IMPORT_CONTINUATION.matcher(stripped).matches();
  }

  // The rest of a multi-line import: "Foo,", "Bar }", "} from './x';".
  private static final Pattern IMPORT_CONTINUATION =
      Pattern.compile("[\\w$,{}\\s*]*(from\\s+['\"][^'\"]*['\"])?;?");
}

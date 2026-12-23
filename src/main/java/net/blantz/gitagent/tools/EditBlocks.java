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
import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Search/replace edit blocks: a way for the coder model to change a few lines of a file without
 * writing the whole file again. A repair round that rewrites a 300-line file to fix one import
 * risks the model dropping or changing lines it was never asked to touch; with edit blocks only the
 * named lines change. The model answers with one or more blocks:
 *
 * <pre>
 * &lt;&lt;&lt;&lt;&lt;&lt;&lt; SEARCH
 * exact existing lines
 * =======
 * replacement lines
 * &gt;&gt;&gt;&gt;&gt;&gt;&gt; REPLACE
 * </pre>
 *
 * {@link #parse} reads them from an answer however the model wrapped them (code fences, prose,
 * CRLF, a marker one character short), and {@link #apply} applies them, matching loosely when the
 * model got the indentation or trailing spaces wrong. Neither throws: a block that can't be applied
 * is reported as a problem so the caller can fall back (for example to a whole-file rewrite).
 */
final class EditBlocks {

  /** Tells the model how to write edit blocks; added to a repair prompt. */
  static final String PROMPT_FORMAT = Prompts.text("edit-blocks/prompt-format.txt");

  // Markers: 5-9 characters (models miscount the usual 7), any surrounding whitespace, and spaces
  // between the characters too (run 95: "< < < < < < SEARCH", so no block was read).
  private static final Pattern SEARCH = Pattern.compile("\\s*(?:<[ \\t]*){5,9}SEARCH\\s*");
  private static final Pattern DIVIDER = Pattern.compile("\\s*(?:=[ \\t]*){5,9}");
  private static final Pattern REPLACE = Pattern.compile("\\s*(?:>[ \\t]*){5,9}REPLACE\\s*");

  private static final int OUTSIDE = 0;
  private static final int IN_SEARCH = 1;
  private static final int IN_REPLACE = 2;

  private static final String NL = "\n";
  private static final String CRLF = "\r\n";

  private EditBlocks() {}

  /**
   * One edit: replace the {@code search} lines with the {@code replace} lines. Nulls become empty
   * strings, so an edit built from incomplete input can still be applied (or reported) safely.
   *
   * @param search the existing lines, joined with {@code \n}; empty means append to the file
   * @param replace the new lines, joined with {@code \n}; empty means delete the search lines
   */
  record Edit(String search, String replace) {

    /** Replaces nulls with empty strings. */
    Edit {
      search = search == null ? "" : search;
      replace = replace == null ? "" : replace;
    }
  }

  /**
   * The outcome of {@link #apply}.
   *
   * @param content the file after every edit that could be applied
   * @param problems one line per edit that was skipped, saying why; empty when all applied
   */
  record Result(String content, List<String> problems) {

    /**
     * Whether every edit applied.
     *
     * @return true when there are no problems
     */
    boolean ok() {
      return problems.isEmpty();
    }
  }

  /**
   * Reads every complete edit block from a model's answer, in order. Lines outside blocks (prose,
   * code fences) are ignored, as is a block missing its divider or its REPLACE marker: applying
   * half an edit would be worse than none. A SEARCH marker inside an unfinished block starts a new
   * block, since the model evidently gave up on the previous one.
   *
   * @param answer the model's answer; may be null
   * @return the edits, empty when there are none
   */
  static List<Edit> parse(String answer) {
    List<Edit> edits = new ArrayList<>();
    if (answer == null) {
      return edits;
    }
    // Where the reader is: outside a block, in its SEARCH part, or in its REPLACE part.
    int state = OUTSIDE;
    List<String> search = new ArrayList<>();
    List<String> replace = new ArrayList<>();
    for (String line : answer.replace(CRLF, NL).split(NL, -1)) {
      if (SEARCH.matcher(line).matches()) {
        state = IN_SEARCH;
        search.clear();
        replace.clear();
      } else if (state == IN_SEARCH) {
        if (DIVIDER.matcher(line).matches()) {
          state = IN_REPLACE;
        } else {
          search.add(line);
        }
      } else if (state == IN_REPLACE) {
        if (REPLACE.matcher(line).matches()) {
          edits.add(new Edit(String.join(NL, search), String.join(NL, replace)));
          state = OUTSIDE;
        } else {
          replace.add(line);
        }
      }
    }
    return edits;
  }

  /**
   * Applies edits in order, each to the content the previous ones left. An edit whose SEARCH text
   * occurs exactly once is replaced there. Otherwise its lines are compared with the file's after
   * stripping leading and trailing whitespace (models often re-indent the code they quote or drop
   * trailing spaces); a unique match replaces those whole lines, with the replacement shifted by
   * the difference between the file's indentation and the SEARCH's. A SEARCH that matches several
   * places or none is skipped and reported, as is a null edit. A blank SEARCH appends the
   * replacement to the file. CRLF files stay CRLF, and the file keeps or lacks its final newline as
   * before.
   *
   * @param content the file's current content; null is treated as empty
   * @param edits the edits; null is treated as none
   * @return the new content and a problem line per skipped edit
   */
  static Result apply(String content, List<Edit> edits) {
    String original = content == null ? "" : content;
    boolean crlf = original.contains(CRLF);
    String text = original.replace(CRLF, NL);
    List<String> problems = new ArrayList<>();
    for (Edit edit : edits == null ? List.<Edit>of() : edits) {
      if (edit == null) {
        continue;
      }
      if (edit.search().isBlank()) {
        text = append(text, edit.replace());
      } else {
        String applied = applyOne(text, edit, problems);
        text = applied == null ? text : applied;
      }
    }
    text = sameFinalNewline(original, text);
    return new Result(crlf ? text.replace(NL, CRLF) : text, problems);
  }

  /** Adds lines at the end, on a line of their own, keeping the final newline state. */
  private static String append(String text, String lines) {
    if (text.isEmpty()) {
      return lines;
    }
    return text.endsWith(NL) ? text + lines + NL : text + NL + lines;
  }

  /** Applies one edit, or adds a problem and returns null. */
  private static @Nullable String applyOne(String text, Edit edit, List<String> problems) {
    String search = edit.search();
    int at = text.indexOf(search);
    if (at >= 0) {
      if (text.indexOf(search, at + 1) >= 0) {
        problems.add("SEARCH is ambiguous (matches more than once): " + firstLine(search));
        return null;
      }
      int end = at + search.length();
      // Deleting whole lines shouldn't leave an empty line behind.
      if (edit.replace().isEmpty() && text.startsWith(NL, end)) {
        end++;
      }
      return text.substring(0, at) + edit.replace() + text.substring(end);
    }
    return applyLoose(text, edit, problems);
  }

  /** Matches the SEARCH lines ignoring surrounding whitespace, and replaces them re-indented. */
  private static @Nullable String applyLoose(String text, Edit edit, List<String> problems) {
    List<String> lines = new ArrayList<>(Arrays.asList(text.split(NL, -1)));
    String[] want = edit.search().split(NL, -1);
    int found = -1;
    int matches = 0;
    for (int i = 0; i + want.length <= lines.size(); i++) {
      if (matchesAt(lines, i, want)) {
        found = i;
        matches++;
      }
    }
    if (matches == 0) {
      problems.add("SEARCH not found: " + firstLine(edit.search()));
      return null;
    }
    if (matches > 1) {
      problems.add(
          "SEARCH is ambiguous (matches " + matches + " places): " + firstLine(edit.search()));
      return null;
    }
    // A blank SEARCH never gets here, so there is a non-blank line to measure indentation by.
    int k = 0;
    while (want[k].isBlank()) {
      k++;
    }
    int shift = indent(lines.get(found + k)).length() - indent(want[k]).length();
    String pad = " ".repeat(Math.max(shift, 0));
    List<String> replacement = new ArrayList<>();
    for (String line : edit.replace().isEmpty() ? new String[0] : edit.replace().split(NL, -1)) {
      replacement.add(reindent(line, shift, pad));
    }
    List<String> region = lines.subList(found, found + want.length);
    region.clear();
    region.addAll(replacement);
    return String.join(NL, lines);
  }

  /** Whether the file's lines from {@code start} equal {@code want}, whitespace stripped. */
  private static boolean matchesAt(List<String> lines, int start, String... want) {
    for (int j = 0; j < want.length; j++) {
      if (!lines.get(start + j).strip().equals(want[j].strip())) {
        return false;
      }
    }
    return true;
  }

  /** Shifts a line by {@code shift} columns; never removes more indentation than it has. */
  private static String reindent(String line, int shift, String pad) {
    if (line.isBlank()) {
      return "";
    }
    if (shift >= 0) {
      return pad + line;
    }
    return line.substring(Math.min(-shift, indent(line).length()));
  }

  /** A line's leading whitespace. */
  private static String indent(String line) {
    return line.substring(0, line.length() - line.stripLeading().length());
  }

  /** The first non-blank line of a non-blank SEARCH, stripped, to name an edit in a problem. */
  private static String firstLine(String search) {
    return search.strip().lines().findFirst().orElse("").strip();
  }

  /** Gives {@code text} a final newline exactly when {@code original} had one. */
  private static String sameFinalNewline(String original, String text) {
    boolean had = original.endsWith(NL);
    if (had && !text.isEmpty() && !text.endsWith(NL)) {
      return text + NL;
    }
    if (!had && text.endsWith(NL)) {
      return text.substring(0, text.length() - 1);
    }
    return text;
  }
}

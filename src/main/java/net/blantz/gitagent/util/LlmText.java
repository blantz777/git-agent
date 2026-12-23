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
package net.blantz.gitagent.util;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Cleans raw model output before git-agent parses it or writes it to disk.
 *
 * <p>Two things leak into model responses regardless of prompt instructions: reasoning blocks
 * ({@code <think>…</think>}, emitted by qwen3-family models in the content when thinking is on) and
 * markdown code fences around what was supposed to be a bare file. Left in, the first breaks the
 * {@code APPROVED}/{@code VERDICT} parsing and the second gets committed into source files.
 */
public final class LlmText {

  private static final Pattern THINK_BLOCK =
      Pattern.compile("<think>.*?</think>", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);

  // A tool call the model wrote out instead of answering plainly: whole-line tags, and an opening
  // parameter tag in front of the first line of the content. In run 12 a repair's package.json
  // ended in "</parameter>\n</invoke>" and npm couldn't parse it.
  private static final Pattern TOOL_CALL_LINE =
      Pattern.compile(
          "(?m)^[ \\t]*</?(function_calls|invoke|parameter|tool_call|antml:[\\w]+)\\b[^>\\n]*>[ \\t]*\\R?");

  private static final Pattern TOOL_CALL_PREFIX =
      Pattern.compile("(?m)^[ \\t]*<parameter\\b[^>\\n]*>");

  private static final Pattern FENCE_LINE = Pattern.compile("^\\s*```[\\w.+#-]*\\s*$");

  private LlmText() {}

  /**
   * Strips reasoning blocks and surrounding whitespace. Use for prose responses: plans, reviews,
   * verdicts.
   *
   * @param raw model output, may be {@code null}
   * @return cleaned text, never {@code null}
   */
  public static String prose(String raw) {
    if (raw == null) {
      return "";
    }
    String text = THINK_BLOCK.matcher(raw).replaceAll("");
    // Some servers drop the opening tag and leave "reasoning…</think>answer".
    int close = text.toLowerCase(Locale.ROOT).indexOf("</think>");
    if (close >= 0) {
      text = text.substring(close + "</think>".length());
    }
    // An unterminated block (truncated output) leaves nothing usable after the tag.
    int open = text.toLowerCase(Locale.ROOT).indexOf("<think>");
    if (open >= 0) {
      text = text.substring(0, open);
    }
    text = TOOL_CALL_LINE.matcher(text).replaceAll("");
    text = TOOL_CALL_PREFIX.matcher(text).replaceAll("");
    return text.strip();
  }

  /**
   * Extracts file content from a response that was asked to contain only a file. Strips reasoning
   * blocks, then unwraps markdown fences: if the response contains fenced blocks, the body of the
   * largest one is returned (discarding any prose or snippets around it); if it starts with a fence
   * that never closes (truncated output), the opening fence line is dropped. The result ends with a
   * single newline.
   *
   * @param raw model output, may be {@code null}
   * @return file content ending in {@code \n}, or {@code ""} if nothing remains
   */
  public static String code(String raw) {
    String text = prose(raw);
    List<String> lines = new ArrayList<>(text.lines().toList());
    List<int[]> blocks = fencedBlocks(lines);
    if (!blocks.isEmpty()) {
      int[] b = largest(blocks);
      lines = new ArrayList<>(lines.subList(b[0] + 1, b[1]));
    } else if (!lines.isEmpty() && isFence(lines.get(0))) {
      lines.remove(0);
    }
    String body = String.join("\n", lines).strip();
    return body.isEmpty() ? "" : body + "\n";
  }

  /**
   * Like {@link #code}, for an answer that is one whole file: when it holds several fenced blocks,
   * the blocks in the same language as the largest one are joined in order. Models sometimes split
   * a file into an imports block and a body block; {@link #code} keeps only the larger and drops
   * the imports (two files in create_app's 2026-11-14 run 4).
   *
   * @param raw the model's answer
   * @return the file's text, ending in a newline, or {@code ""}
   */
  public static String codeJoined(String raw) {
    String text = prose(raw);
    List<String> lines = text.lines().toList();
    List<int[]> blocks = fencedBlocks(lines);
    if (blocks.size() < 2) {
      return code(raw);
    }
    String lang = language(lines.get(largest(blocks)[0]));
    List<List<String>> imports = new ArrayList<>();
    List<List<String>> bodies = new ArrayList<>();
    for (int[] b : blocks) {
      if (language(lines.get(b[0])).equals(lang)) {
        List<String> block = trimBlank(lines.subList(b[0] + 1, b[1]));
        (importsOnly(block) ? imports : bodies).add(block);
      }
    }
    // Import-only blocks go first (after a leading package line): in run 5 the coder sent the
    // class, then "add this import" in a block of its own, and joined in order the import landed
    // after the class.
    List<String> body = join(bodies);
    // Blocks are trimmed and joined, so the body never starts with a blank line.
    int at = !body.isEmpty() && body.get(0).strip().startsWith("package ") ? 1 : 0;
    List<String> out = new ArrayList<>(body.subList(0, at));
    int rest = at;
    // A package line is followed by code (a block of only a package line is an import block), and
    // the body's last line is not blank, so this stops before the end.
    while (at > 0 && body.get(rest).isBlank()) {
      rest++;
    }
    if (!imports.isEmpty()) {
      // Blank lines at either end (no package line, or no body) are stripped below.
      out.add("");
      out.addAll(join(imports));
      out.add("");
    }
    out.addAll(body.subList(imports.isEmpty() ? at : rest, body.size()));
    String joined = String.join("\n", out).strip();
    return joined.isEmpty() ? "" : joined + "\n";
  }

  /** {@code lines} without blank lines at either end. */
  private static List<String> trimBlank(List<String> lines) {
    int from = 0;
    int to = lines.size();
    while (from < to && lines.get(from).isBlank()) {
      from++;
    }
    while (to > from && lines.get(to - 1).isBlank()) {
      to--;
    }
    return lines.subList(from, to);
  }

  /** The blocks' lines, one blank line between blocks. */
  private static List<String> join(List<List<String>> blocks) {
    List<String> out = new ArrayList<>();
    for (List<String> block : blocks) {
      if (!out.isEmpty()) {
        out.add("");
      }
      out.addAll(block);
    }
    return out;
  }

  private static final java.util.regex.Pattern IMPORT_LINE =
      java.util.regex.Pattern.compile("^\\s*(import|package|from)\\s.*");

  /** Whether every non-blank line of {@code block} is an import (or package) line. */
  private static boolean importsOnly(List<String> block) {
    List<String> code = block.stream().filter(l -> !l.isBlank()).toList();
    return !code.isEmpty() && code.stream().allMatch(l -> IMPORT_LINE.matcher(l).matches());
  }

  /** The first word after a fence's backticks, lower case ({@code ""} if none). */
  private static String language(String fence) {
    // A fence line (FENCE_LINE) has one word at most after its backticks.
    return fence
        .strip()
        .replaceFirst("^`{3,}|^~{3,}", "")
        .strip()
        .toLowerCase(java.util.Locale.ROOT);
  }

  /**
   * Returns {@code text} limited to {@code maxLines} lines, with a note saying how many were cut.
   *
   * @param text text to limit
   * @param maxLines maximum lines to keep; {@code <= 0} disables the limit
   * @param where where the full content can be found, e.g. {@code "the proposal branch"}
   * @return the original text, or its first {@code maxLines} lines plus a note
   */
  public static String truncateLines(String text, int maxLines, String where) {
    if (maxLines <= 0) {
      return text;
    }
    List<String> lines = text.lines().toList();
    if (lines.size() <= maxLines) {
      return text;
    }
    return String.join("\n", lines.subList(0, maxLines))
        + "\n… ("
        + (lines.size() - maxLines)
        + " more lines — see "
        + where
        + ")";
  }

  /** Returns [openIndex, closeIndex] pairs of matched fence lines. */
  private static List<int[]> fencedBlocks(List<String> lines) {
    List<int[]> blocks = new ArrayList<>();
    int open = -1;
    for (int i = 0; i < lines.size(); i++) {
      if (!isFence(lines.get(i))) {
        continue;
      }
      if (open < 0) {
        open = i;
      } else {
        blocks.add(new int[] {open, i});
        open = -1;
      }
    }
    return blocks;
  }

  private static int[] largest(List<int[]> blocks) {
    int[] best = blocks.get(0);
    for (int[] b : blocks) {
      if (b[1] - b[0] > best[1] - best[0]) {
        best = b;
      }
    }
    return best;
  }

  private static boolean isFence(String line) {
    Matcher m = FENCE_LINE.matcher(line);
    return m.matches();
  }
}

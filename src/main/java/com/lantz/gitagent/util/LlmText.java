package com.lantz.gitagent.util;

import java.util.ArrayList;
import java.util.List;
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
    int close = text.toLowerCase().indexOf("</think>");
    if (close >= 0) {
      text = text.substring(close + "</think>".length());
    }
    // An unterminated block (truncated output) leaves nothing usable after the tag.
    int open = text.toLowerCase().indexOf("<think>");
    if (open >= 0) {
      text = text.substring(0, open);
    }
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

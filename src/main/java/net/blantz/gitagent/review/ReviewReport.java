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
package net.blantz.gitagent.review;

import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.blantz.gitagent.tools.ToolSupport;

/**
 * The body of a file's review, shared by {@code review_file} and {@code deep_code_review}
 * (git-agent#2). The critics answer in two parts, the current file and the proposed change, and the
 * report keeps them apart under headings that say which is which: readers had taken the critics'
 * review of the coder's rewrite for problems in the current file. An answer without the two parts
 * counts as a review of the rewrite only.
 */
final class ReviewReport {

  /** What each critic is asked to answer with, after its own instructions. */
  static final String TWO_PARTS =
      "Answer in two parts, each a numbered list or 'None.': '## Current file' — problems in the"
          + " original file as it is now, citing its line numbers; '## Proposed change' — problems"
          + " the diff introduces or leaves, citing its +/- lines.";

  private static final Pattern CURRENT =
      Pattern.compile("(?im)^[#*\\s]*current file[:*\\s]*$|^[#*\\s]*current file[:*]+\\s*");
  private static final Pattern PROPOSED =
      Pattern.compile("(?im)^[#*\\s]*proposed change[:*\\s]*$|^[#*\\s]*proposed change[:*]+\\s*");

  /**
   * A critic's answer, split.
   *
   * @param current its findings about the file as it is now, or {@code ""}
   * @param proposed its findings about the proposed change
   */
  record Parts(String current, String proposed) {}

  private ReviewReport() {}

  /**
   * Splits a critic's answer into its two parts.
   *
   * @param answer the critic's answer
   * @return the parts; without both headings, the whole answer is about the proposed change
   */
  static Parts split(String answer) {
    Matcher c = CURRENT.matcher(answer);
    Matcher p = PROPOSED.matcher(answer);
    if (!c.find() || !p.find()) {
      return new Parts("", answer.strip());
    }
    String current =
        c.start() < p.start() ? answer.substring(c.end(), p.start()) : answer.substring(c.end());
    String proposed =
        p.start() < c.start() ? answer.substring(p.end(), c.start()) : answer.substring(p.end());
    return new Parts(current.strip(), proposed.strip());
  }

  /**
   * The review's sections: findings in the current file, the proposed rewrite (not applied), and
   * the review of that rewrite.
   *
   * @param review the file's review, with a diff
   * @param maxDiffLines the diff lines shown
   * @param where where the rest of a cut diff can be seen
   * @param heading the sections' heading level, such as {@code ###}
   * @return the Markdown
   */
  static String body(
      ReviewPipeline.FileReview review, int maxDiffLines, String where, String heading) {
    Parts one = split(review.critic1());
    Parts two = split(review.critic2());
    return heading
        + " Findings in the current file\n\n"
        + "What the critics found in the file as it is now.\n\n"
        + findings(one.current(), two.current())
        + heading
        + " Proposed rewrite (not applied)\n\n"
        + "The coder's suggested version of the file, as a diff against the current one."
        + " Nothing on the branch was changed.\n\n"
        + ToolSupport.diffBlock(review.diff(), maxDiffLines, where)
        + "\n\n"
        + heading
        + " Review of the proposed rewrite\n\n"
        + "What the critics found in the rewrite itself, not in the current file.\n\n"
        + findings(one.proposed(), two.proposed());
  }

  private static final Pattern NUMBERED = Pattern.compile("^ {0,3}\\d+[.)]\\s+(.*)$");
  private static final Pattern BULLET = Pattern.compile("^ {0,3}[-*+]\\s+(.*)$");
  private static final Pattern NONE =
      Pattern.compile("(?i)^[_*\\s]*(none|nothing( listed)?|no (issues|problems|findings))\\b.*");

  /**
   * A critic's part as separate findings (git-agent#9): the items of its numbered list, else of its
   * top-level bulleted list, else the whole text as one. Lines under an item belong to it.
   *
   * @param part one part of a critic's answer
   * @return the findings, each one line; none for an empty part or "None."
   */
  static java.util.List<String> items(String part) {
    String text = part == null ? "" : part.strip();
    if (text.isEmpty() || NONE.matcher(text).matches()) {
      return java.util.List.of();
    }
    java.util.List<String> lines = text.lines().toList();
    Pattern start =
        lines.stream().anyMatch(l -> NUMBERED.matcher(l).matches())
            ? NUMBERED
            : lines.stream().anyMatch(l -> BULLET.matcher(l).matches()) ? BULLET : null;
    if (start == null) {
      return java.util.List.of(flat(text));
    }
    java.util.List<String> items = new java.util.ArrayList<>();
    StringBuilder current = null;
    for (String line : lines) {
      Matcher m = start.matcher(line);
      if (m.matches()) {
        if (current != null) {
          items.add(flat(current.toString()));
        }
        current = new StringBuilder(m.group(1));
      } else if (current != null) {
        current.append(' ').append(line);
      }
    }
    // A start line matched, so there is a last item.
    items.add(flat(java.util.Objects.requireNonNull(current).toString()));
    items.removeIf(i -> i.isBlank() || NONE.matcher(i).matches());
    return items;
  }

  /** The longest a finding's one line is, in characters. */
  static final int MAX_ITEM = 400;

  /**
   * A finding on one line: whitespace collapsed, cut at {@link #MAX_ITEM} characters.
   *
   * @param text the finding
   * @return one line
   */
  static String flat(String text) {
    String one = text.replaceAll("\\s+", " ").strip();
    return one.length() > MAX_ITEM ? one.substring(0, MAX_ITEM - 1) + "…" : one;
  }

  /**
   * A file's findings in the current file, split into items, with which critic found each.
   *
   * @param review the file's review
   * @return correctness findings, then design findings
   */
  static Findings currentFindings(ReviewPipeline.FileReview review) {
    return new Findings(
        items(split(review.critic1()).current()), items(split(review.critic2()).current()));
  }

  /**
   * A file's findings in the current file.
   *
   * @param correctness critic 1's
   * @param design critic 2's
   */
  record Findings(java.util.List<String> correctness, java.util.List<String> design) {}

  private static String findings(String correctness, String design) {
    return "**Correctness (critic 1):**\n\n"
        + orNothing(correctness)
        + "\n\n**Design and security (critic 2):**\n\n"
        + orNothing(design)
        + "\n\n";
  }

  private static String orNothing(String text) {
    return text.isBlank() ? "_Nothing listed._" : text;
  }
}

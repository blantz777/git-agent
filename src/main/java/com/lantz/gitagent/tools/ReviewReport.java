package com.lantz.gitagent.tools;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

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

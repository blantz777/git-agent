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
package net.blantz.gitagent.pulls;

import java.util.List;
import net.blantz.gitagent.forgejo.ForgejoClient;
import net.blantz.gitagent.forgejo.ForgejoClient.Comment;
import net.blantz.gitagent.forgejo.ForgejoClient.Issue;
import net.blantz.gitagent.forgejo.ForgejoException;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * How often git-agent has started an issue without finishing it (git-agent#17). An issue still
 * labelled {@code in-progress} when git-agent takes it was left by a restart or crash mid-run; each
 * start left a claim comment, and a run that ended (a pull request, or the issue handed back) left
 * another comment after it. So the claim comments at the end of git-agent's own comments are the
 * starts that never finished. After {@link #MAX} of them the issue goes back to the user instead of
 * being tried forever.
 */
final class Attempts {

  /** Unfinished starts after which an issue goes back with {@code needs-you}. */
  static final int MAX = 3;

  private static final Logger log = LoggerFactory.getLogger(Attempts.class);

  private Attempts() {}

  /**
   * The starts in a row that never finished: git-agent's claim comments after its last other
   * comment.
   *
   * @param comments the issue's comments, oldest first
   * @param self git-agent's user name
   * @param claim how a claim comment starts
   * @return the count
   */
  static int unfinished(List<Comment> comments, String self, String claim) {
    int count = 0;
    for (Comment c : comments) {
      if (self.equals(c.author())) {
        count = c.body().startsWith(claim) ? count + 1 : 0;
      }
    }
    return count;
  }

  /**
   * Why an issue left {@code in-progress} too often goes back, or null to try it again. Reading the
   * comments failing counts as no earlier attempts.
   *
   * @param forgejo the Forgejo API
   * @param issue the issue
   * @param self git-agent's user name
   * @param claim how a claim comment starts
   * @return the reason, or null
   */
  static @Nullable String exhausted(ForgejoClient forgejo, Issue issue, String self, String claim) {
    if (!issue.has(IssueQueue.IN_PROGRESS)) {
      return null;
    }
    int started;
    try {
      started = unfinished(forgejo.comments(issue.repo(), issue.number()), self, claim);
    } catch (ForgejoException e) {
      log.warn(
          "Attempts: can't read {}#{}'s comments: {}",
          issue.repo(),
          issue.number(),
          e.getMessage());
      return null;
    }
    if (started < MAX) {
      return null;
    }
    return "git-agent started this "
        + started
        + " times without finishing (each time it restarted or stopped mid-run), so it stops"
        + " trying. Its log for those runs says what happened.";
  }
}

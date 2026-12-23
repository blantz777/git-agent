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

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class ReviewReportTest {

  @Test
  void aCriticsAnswerSplitsIntoTheCurrentFileAndTheProposedChange() {
    ReviewReport.Parts parts =
        ReviewReport.split(
            "## Current file\n1. A null check is missing on line 12.\n\n"
                + "## Proposed change\n1. The new loop skips the last row.\n");

    assertThat(parts.current()).isEqualTo("1. A null check is missing on line 12.");
    assertThat(parts.proposed()).isEqualTo("1. The new loop skips the last row.");
  }

  @Test
  void headingsInOtherShapesAndOrders() {
    ReviewReport.Parts parts =
        ReviewReport.split("**Proposed change:** None.\n**Current file:**\n- Leaks a stream.");

    assertThat(parts.current()).isEqualTo("- Leaks a stream.");
    assertThat(parts.proposed()).isEqualTo("None.");
  }

  @Test
  void anAnswerWithoutTheTwoPartsIsAboutTheRewriteOnly() {
    // Never shown as findings about the current file: that was the bug (git-agent#2).
    ReviewReport.Parts parts = ReviewReport.split("1. The rewrite drops a check.");

    assertThat(parts.current()).isEmpty();
    assertThat(parts.proposed()).isEqualTo("1. The rewrite drops a check.");
  }

  @Test
  void theReportSaysWhatIsAboutWhich() {
    ReviewPipeline.FileReview review =
        new ReviewPipeline.FileReview(
            "--- a/A.java\n+++ b/A.java\n-old\n+new\n",
            "## Current file\n1. Bug now.\n## Proposed change\nNo issues found.",
            "1. Design issue in the rewrite.");

    String body = ReviewReport.body(review, 300, "review_file on this file", "###");

    assertThat(body)
        .contains("### Findings in the current file")
        .contains("**Correctness (critic 1):**\n\n1. Bug now.")
        .contains("**Design and security (critic 2):**\n\n_Nothing listed._")
        .contains("### Proposed rewrite (not applied)")
        .contains("Nothing on the branch was changed.")
        .contains("```diff")
        .contains("### Review of the proposed rewrite")
        .contains("**Correctness (critic 1):**\n\nNo issues found.")
        .contains("**Design and security (critic 2):**\n\n1. Design issue in the rewrite.");
    assertThat(body.indexOf("Findings in the current file"))
        .isLessThan(body.indexOf("Proposed rewrite (not applied)"));
  }

  @Test
  void findingsSplitIntoItems() {
    assertThat(ReviewReport.items("1. First problem,\n   on two lines.\n2) Second.\n   - a detail"))
        .containsExactly("First problem, on two lines.", "Second. - a detail");
    assertThat(ReviewReport.items("Intro.\n- One\n- Two\n  more"))
        .containsExactly("One", "Two more");
    assertThat(ReviewReport.items("Just one paragraph\nof text."))
        .containsExactly("Just one paragraph of text.");
    assertThat(ReviewReport.items("None.")).isEmpty();
    assertThat(ReviewReport.items("_Nothing listed._")).isEmpty();
    assertThat(ReviewReport.items("  ")).isEmpty();
    assertThat(ReviewReport.items(null)).isEmpty();
    assertThat(ReviewReport.items("1. A real one.\n2. None")).containsExactly("A real one.");
    assertThat(ReviewReport.items("None found here,\nbut line 3 is odd.")).hasSize(1);
    assertThat(ReviewReport.flat("x".repeat(500))).hasSize(ReviewReport.MAX_ITEM).endsWith("…");
  }

  @Test
  void currentFindingsPerCritic() {
    ReviewReport.Findings f =
        ReviewReport.currentFindings(
            new ReviewPipeline.FileReview(
                "diff",
                "## Current file\n1. Null on line 3.\n## Proposed change\n1. Rewrite issue.",
                "## Current file\nNone.\n## Proposed change\nNone."));

    assertThat(f.correctness()).containsExactly("Null on line 3.");
    assertThat(f.design()).isEmpty();
  }

  @Test
  void oneHeadingAloneIsNotASplit() {
    assertThat(ReviewReport.split("## Current file\n1. Bug.\n"))
        .isEqualTo(new ReviewReport.Parts("", "## Current file\n1. Bug."));
    assertThat(ReviewReport.split("## Proposed change\n1. Bug.\n"))
        .isEqualTo(new ReviewReport.Parts("", "## Proposed change\n1. Bug."));
  }

  @Test
  void blankItemsDropAndLongOnesCutJustPastTheLimit() {
    assertThat(ReviewReport.items("1.  \n2. Real one.")).containsExactly("Real one.");
    String limit = "x".repeat(ReviewReport.MAX_ITEM);
    assertThat(ReviewReport.flat(limit)).isEqualTo(limit);
    assertThat(ReviewReport.flat(limit + "y"))
        .isEqualTo("x".repeat(ReviewReport.MAX_ITEM - 1) + "…");
  }
}

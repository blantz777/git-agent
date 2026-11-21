package com.lantz.gitagent.tools;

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
}

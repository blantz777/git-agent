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

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class ReviewIssueTest {

  private static final ReviewIssue.Target TARGET = new ReviewIssue.Target("spock", "master");

  private static String body(String report) {
    return ReviewIssue.body(
        "deep_code_review",
        "spock:master:src",
        TARGET,
        List.of(
            new ReviewIssue.FileFindings(
                "src/A.java",
                List.of("Line 12 dereferences a null name.", "Off by one on L30."),
                List.of("Line 12 trusts its caller.")),
            new ReviewIssue.FileFindings("src/B.java", List.of(), List.of())),
        report,
        "/git-agent");
  }

  @Test
  void findingsAreANumberedChecklistPerFile() {
    String body = body("# Deep Code Review");

    assertThat(body)
        .contains("comment `/git-agent fix 1, 4`")
        .contains("### `src/A.java`")
        .contains(
            "- [ ] **1** · correctness (both critics) · Line 12 dereferences a null name."
                + " <!-- finding=1 file=src/A.java -->")
        .contains(
            "- [ ] **2** · correctness · Off by one on L30. <!-- finding=2 file=src/A.java -->")
        .contains("- [ ] **3** · design (both critics) · Line 12 trusts its caller.")
        .contains("### `src/B.java`\n\n_Nothing found in the current file._")
        .contains("<details>\n<summary>Full report</summary>\n\n# Deep Code Review\n\n</details>")
        .endsWith("<!-- git-agent review repo=spock branch=master -->\n");
    assertThat(ReviewIssue.target(body)).isEqualTo(TARGET);
    assertThat(ReviewIssue.target("a plain issue")).isNull();
  }

  @Test
  void aLongReportIsCut() {
    String body = body("x".repeat(ReviewIssue.MAX_REPORT + 10));

    assertThat(body).contains("_(Cut here; the tool's answer has the whole report.)_");
    assertThat(body).doesNotContain("x".repeat(ReviewIssue.MAX_REPORT + 1));
    String exact = body("y".repeat(ReviewIssue.MAX_REPORT));
    assertThat(exact).contains("y".repeat(ReviewIssue.MAX_REPORT)).doesNotContain("Cut here");
    assertThat(exact.split("_Nothing found in the current file._", -1)).hasSize(2);
  }

  @Test
  void itemsReadBackWithTicksAndState() {
    String body = body("r").replace("- [ ] **2**", "- [x] **2**");
    body = ReviewIssue.withState(body, 2, 14, "queued: #14");

    List<ReviewIssue.Item> items = ReviewIssue.items(body);

    assertThat(items).hasSize(3);
    assertThat(items.get(0))
        .isEqualTo(
            new ReviewIssue.Item(
                1,
                false,
                "correctness (both critics) · Line 12 dereferences a null name.",
                "",
                "src/A.java",
                0));
    assertThat(items.get(1))
        .isEqualTo(
            new ReviewIssue.Item(
                2, true, "correctness · Off by one on L30.", "queued: #14", "src/A.java", 14));
    assertThat(body)
        .contains(
            "- [x] **2** · correctness · Off by one on L30. — **git-agent:** queued: #14"
                + " <!-- finding=2 file=src/A.java job=14 -->");

    String again = ReviewIssue.withState(body, 2, 14, "closed: #14");
    assertThat(ReviewIssue.items(again).get(1).state()).isEqualTo("closed: #14");
    assertThat(ReviewIssue.items(again).get(1).what())
        .isEqualTo("correctness · Off by one on L30.");
  }

  @Test
  void commentsPickNumbersAndRanges() {
    assertThat(ReviewIssue.picked("/git-agent fix 1, 4 7", "/git-agent")).containsExactly(1, 4, 7);
    assertThat(ReviewIssue.picked("Thanks!\n/git-agent fix 2-4, 9", "/git-agent"))
        .containsExactly(2, 3, 4, 9);
    assertThat(ReviewIssue.picked("/git-agent fix 3, 3", "/git-agent")).containsExactly(3);
    assertThat(ReviewIssue.picked("/git-agent fix -, 5-", "/git-agent")).isEmpty();
    assertThat(ReviewIssue.picked("/git-agent please look again", "/git-agent")).isEmpty();
    assertThat(ReviewIssue.picked("fix 1", "/git-agent")).isEmpty();
    assertThat(ReviewIssue.picked("/git-agent fix -5, 5-3", "/git-agent")).isEmpty();
    assertThat(ReviewIssue.picked("/git-agent fix 7-7", "/git-agent")).containsExactly(7);
    // A range is capped at 200 numbers.
    List<Integer> capped = ReviewIssue.picked("/git-agent fix 1-500", "/git-agent");
    assertThat(capped).hasSize(200).startsWith(1).endsWith(200);
  }
}

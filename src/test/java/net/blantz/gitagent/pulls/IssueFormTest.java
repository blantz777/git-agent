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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import net.blantz.gitagent.forgejo.ForgejoClient.Issue;
import org.junit.jupiter.api.Test;

class IssueFormTest {

  private static Issue issue(String title, String body) {
    return new Issue("spock", 7, title, body, List.of("git-agent"), "u");
  }

  @Test
  void aFiledJobReadsBackTheSame() {
    IssueForm.Job job =
        new IssueForm.Job("fix_issue", "spock:master:src/A.java", "The null check\nis wrong");

    String body = IssueForm.body(job);

    assertThat(body)
        .contains("### Tool\n\nfix_issue\n")
        .contains("### Ref\n\nspock:master:src/A.java\n")
        .contains("### Description\n\nThe null check\nis wrong\n");
    assertThat(IssueForm.parse(issue("t", body), "spock")).isEqualTo(job);
    assertThat(IssueForm.title(job)).isEqualTo("fix_issue: The null check");
    assertThat(IssueForm.title(new IssueForm.Job("document_file", "spock:master:src/A.java", "")))
        .isEqualTo("document_file: spock:master:src/A.java");
  }

  @Test
  void anIssueFromTheFormWithNoDescription() {
    // git-agent#7: Forgejo writes an empty form field as "_No response_".
    String body =
        "### Tool\n\ndocument_file\n\n### Ref\n\nmaster:src/A.java\n\n### Description\n\n"
            + IssueForm.NO_RESPONSE
            + "\n";

    IssueForm.Job job = IssueForm.parse(issue("git-agent: document A", body), "spock");

    assertThat(job.tool()).isEqualTo("document_file");
    assertThat(job.ref()).isEqualTo("spock:master:src/A.java");
    assertThat(job.description()).isEqualTo("git-agent: document A");
  }

  @Test
  void aHandWrittenIssue() {
    // Forgejo's issue forms write "### Label" sections; headings are matched in any case, and
    // a ref without the repo is in the issue's repo.
    String body =
        "### tool\n\nadd_unit_tests\n\n### ref\n\n`master:src/main/java/A.java`\n\nThanks!\n";

    IssueForm.Job job = IssueForm.parse(issue("Tests for A", body), "spock");

    assertThat(job.tool()).isEqualTo("add_unit_tests");
    assertThat(job.ref()).isEqualTo("spock:master:src/main/java/A.java");
    // No Description section: the title and the rest of the text describe the work.
    assertThat(job.description()).isEqualTo("Tests for A\n\nThanks!");
  }

  @Test
  void aRefWithOnlyTheRepoAndBranch() {
    IssueForm.Job job =
        IssueForm.parse(issue("t", "### Tool\nadd_unit_tests\n### Ref\nspock:master\n"), "spock");

    assertThat(job.ref()).isEqualTo("spock:master");
  }

  @Test
  void aJobWithoutADescription() {
    IssueForm.Job job = new IssueForm.Job("document_file", "spock:master:src/A.java", "");

    assertThat(IssueForm.body(job)).doesNotContain("### Description");
    // Read back, the issue's title describes it.
    assertThat(IssueForm.parse(issue("Document A", IssueForm.body(job)), "spock").description())
        .isEqualTo("Document A");
    assertThat(IssueForm.title(new IssueForm.Job("fix_issue", "r:m:A", "x".repeat(150))))
        .hasSize(100)
        .endsWith("…");
  }

  @Test
  void textBeforeTheSectionsDescribesTheWork() {
    IssueForm.Job job =
        IssueForm.parse(
            issue(
                "Null in A",
                "It crashes on startup.\n\n### Tool\nfix_issue\n### Ref\nmaster:A.java"),
            "spock");

    assertThat(job.description()).isEqualTo("Null in A\n\nIt crashes on startup.");
  }

  @Test
  void whatCantBeRun() {
    assertThatThrownBy(() -> IssueForm.parse(issue("Just text", "Please fix it"), "spock"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("### Tool")
        .hasMessageContaining("fix_issue, document_file, add_unit_tests, generate_with_plan");
    assertThatThrownBy(
            () ->
                IssueForm.parse(issue("t", "### Tool\n\nreview_file\n### Ref\nspock:m:A"), "spock"))
        .hasMessageContaining("review_file");
    assertThatThrownBy(() -> IssueForm.parse(issue("t", "### Tool\n\nfix_issue\n"), "spock"))
        .hasMessageContaining("### Ref");
    assertThatThrownBy(
            () ->
                IssueForm.parse(
                    issue("t", "### Tool\nfix_issue\n### Ref\nAi-router:master:A.java"), "spock"))
        .hasMessageContaining("file the issue in Ai-router");
  }

  @Test
  void aTitleOfExactlyOneHundredCharactersIsKeptWhole() {
    // "fix_issue: " is 11 characters.
    String whole = "x".repeat(89);
    String longer = "x".repeat(90);

    assertThat(IssueForm.title(new IssueForm.Job("fix_issue", "r:m:A", whole)))
        .isEqualTo("fix_issue: " + whole)
        .hasSize(100);
    assertThat(IssueForm.title(new IssueForm.Job("fix_issue", "r:m:A", longer)))
        .isEqualTo("fix_issue: " + "x".repeat(88) + "…");
  }

  @Test
  void theLinesAfterTheRefAreKeptWithTheTextBeforeTheSections() {
    IssueForm.Job job =
        IssueForm.parse(
            issue(
                "Null in A",
                "It crashes.\n\n### Tool\nfix_issue\n### Ref\nmaster:A.java\nOn startup only.\n"),
            "spock");

    assertThat(job.description()).isEqualTo("Null in A\n\nIt crashes.\n\nOn startup only.");
  }

  @Test
  void aSingleLineAfterTheRefIsKept() {
    IssueForm.Job job =
        IssueForm.parse(
            issue("Null in A", "### Tool\nfix_issue\n### Ref\nmaster:A.java\nOn startup only.\n"),
            "spock");

    assertThat(job.description()).isEqualTo("Null in A\n\nOn startup only.");
  }

  @Test
  void aRefOfOneLineAddsNothingToTheDescription() {
    IssueForm.Job job =
        IssueForm.parse(
            issue("Null in A", "### Tool\nfix_issue\n### Ref\nmaster:A.java\n"), "spock");

    assertThat(job.description()).isEqualTo("Null in A");
  }
}

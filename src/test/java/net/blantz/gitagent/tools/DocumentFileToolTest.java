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

import static net.blantz.gitagent.GitFixture.BAR;
import static net.blantz.gitagent.GitFixture.BAR_PATH;
import static net.blantz.gitagent.GitFixture.FOO;
import static net.blantz.gitagent.GitFixture.FOO_PATH;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.util.function.Function;
import net.blantz.gitagent.GitFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DocumentFileToolTest {

  static final String FOO_DOC =
      "/** Foo docs. */\n" + FOO.replace("  public int one", "  /** One. */\n  public int one");
  static final String BAR_DOC = "/** Bar docs. */\n" + BAR;

  @TempDir Path tmp;
  GitFixture fx;

  @BeforeEach
  void setUp() {
    fx = GitFixture.create(tmp);
  }

  private DocumentFileTool tool(Function<String, String> coder) {
    return new DocumentFileTool(fx.workspace, fx.git, GitFixture.model(coder), fx.props);
  }

  private static Function<String, String> byFile(String fooOut, String barOut) {
    return p -> p.contains("File: " + FOO_PATH) ? fooOut : barOut;
  }

  /**
   * Regression: a file where the model changed code is rejected; only the comment-only one is
   * committed.
   */
  @Test
  void rejectsCodeChange_commitsOnlyCommentOnlyFile() {
    String mainBefore = fx.serverMain();
    String barChanged = "/** Bar. */\n" + BAR.replace("\"bar\"", "\"BAR\"");
    String report =
        tool(byFile("```java\n" + FOO_DOC + "```", barChanged))
            .documentFile("demo:main:src/main/java");

    assertThat(report)
        .startsWith("## Javadoc added")
        .contains(
            "**Rejected — Coder changed code, not just comments (1):**\n- `" + BAR_PATH + "`");
    String branch = GitFixture.proposalBranch(report);
    assertThat(branch).startsWith("git-agent/document-file/main/");
    assertThat(fx.serverBranches()).contains(branch);
    assertThat(fx.serverFile(branch, FOO_PATH)).isEqualTo(FOO_DOC);
    assertThat(fx.serverFile(branch, BAR_PATH)).isEqualTo(BAR);
    assertThat(fx.serverSubject(branch)).isEqualTo("Add Javadoc to " + FOO_PATH + " [git-agent]");
    assertThat(fx.serverMain()).isEqualTo(mainBefore);
    assertThat(fx.leftoverClones("document-file")).isZero();
  }

  @Test
  void multipleFilesDocumented_subjectCountsFiles() {
    String report = tool(byFile(FOO_DOC, BAR_DOC)).documentFile("demo:main");
    String branch = GitFixture.proposalBranch(report);
    assertThat(report).doesNotContain("Rejected");
    assertThat(fx.serverSubject(branch)).isEqualTo("Add Javadoc to 2 files [git-agent]");
    assertThat(fx.serverFile(branch, BAR_PATH)).isEqualTo(BAR_DOC);
  }

  @Test
  void identicalOutput_noCommit() {
    String report = tool(byFile(FOO, BAR)).documentFile("demo:main:src/main/java");
    assertThat(report)
        .isEqualTo("No changes committed — Coder produced identical content for all files.");
    assertThat(fx.serverBranches().strip()).isEqualTo("main");
  }

  @Test
  void allRejectedOrBlank_noCommit_listsRejected() {
    String report = tool(byFile("", "class Different {}")).documentFile("demo:main:src/main/java");
    assertThat(report)
        .startsWith(
            "No changes committed — Coder produced identical content or changed code for all files.")
        .contains("(2):**")
        .contains(FOO_PATH)
        .contains(BAR_PATH);
    assertThat(fx.serverBranches().strip()).isEqualTo("main");
  }

  @Test
  void noJavaFiles_throws() {
    DocumentFileTool t = tool(p -> "");
    assertThatThrownBy(() -> t.documentFile("demo:main:src/test"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("No .java files");
    assertThat(fx.leftoverClones("document-file")).isZero();
  }

  @Test
  void aBlankAnswerForAFileOfOnlyCommentsIsRejected_notWrittenOver() {
    String notes = "src/main/java/com/example/Notes.java";
    String comment = "// nothing but a comment\n";
    fx.pushCommit("main", notes, comment, "add notes");
    String report = tool(p -> "").documentFile("demo:main:" + notes);
    assertThat(report)
        .startsWith("No changes committed")
        .contains("**Rejected")
        .contains("`" + notes + "`");
    assertThat(fx.serverFile("main", notes)).isEqualTo(comment);
  }
}

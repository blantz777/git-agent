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

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.blantz.gitagent.config.GitAgentProperties;
import net.blantz.gitagent.git.GitWorkspace;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.InOrder;

class ApiCompatNoteTest {

  private static final String REPORT =
      "/w/base/build/classes/java/main against /w/head/build/classes/java/main; dependents"
          + " searched: app, quiet\n"
          + "binary break (1)\n"
          + "  Widget.spin: removed: `public int spin()`\n"
          + "      app/src/App.java:3: int a = w.spin();\n"
          + "Verdict: BREAKS_REACH_DEPENDENTS (1 of 1 breaks)\n";

  @TempDir private Path dir;
  private final GitAgentProperties props = new GitAgentProperties();
  private final GitWorkspace workspace = mock(GitWorkspace.class);
  private final BuildVerifier verifier = mock(BuildVerifier.class);
  private final List<String> compared = new ArrayList<>();
  private String report = REPORT;
  private File base;
  private File head;
  private ApiCompatNote note;

  @BeforeEach
  void setUp() throws IOException {
    props.getApiCompat().setEnabled(true);
    props.getApiCompat().setLibraries(List.of("mcp-api", "App-Commons"));
    props.getApiCompat().setCommand("build it");
    props.getApiCompat().setTimeout(Duration.ofMinutes(3));
    base = dir.resolve("base").toFile();
    head = dir.resolve("head").toFile();
    Files.createDirectories(base.toPath().resolve("build/classes/java/main"));
    Files.createDirectories(head.toPath().resolve("build/classes/java/main"));
    when(workspace.checkout(eq("mcp-api"), eq("master"), startsWith("api-compat/")))
        .thenReturn(base);
    when(workspace.checkoutFork(eq("mcp-api"), eq("git-agent/fix/1"), startsWith("api-compat/")))
        .thenReturn(head);
    when(verifier.run(any(), anyString(), any(), any()))
        .thenReturn(new BuildVerifier.Result(BuildVerifier.Status.PASSED, ""));
    note =
        new ApiCompatNote(
            props,
            workspace,
            verifier,
            (library, before, after) -> {
              compared.add(library + " " + before + " " + after);
              if (report == null) {
                throw new IllegalStateException("api-compat-mcp did not start (x.jar)\nmore");
              }
              return report;
            });
  }

  @Test
  void bothBranchesAreBuiltLikeAnyBuildCheckComparedAndRemoved() {
    String section = note.note("mcp-api", "git-agent/fix/1", "master");

    assertThat(section)
        .isEqualTo(
            "\n\n## API compatibility\n\n"
                + "**This change breaks code in other repos that use this library.** Before"
                + " merging, change those callers in the same change, keep the old members beside"
                + " the new ones, or bump the library's version.\n\n"
                + "<details><summary>Report</summary>\n\n```\n"
                + "`master` against `git-agent/fix/1`; dependents searched: app, quiet\n"
                + "binary break (1)\n"
                + "  Widget.spin: removed: `public int spin()`\n"
                + "      app/src/App.java:3: int a = w.spin();\n"
                + "Verdict: BREAKS_REACH_DEPENDENTS (1 of 1 breaks)\n```\n\n</details>");
    assertThat(compared)
        .containsExactly(
            "mcp-api "
                + base.toPath().resolve("build/classes/java/main")
                + " "
                + head.toPath().resolve("build/classes/java/main"));
    InOrder order = inOrder(workspace, verifier);
    order.verify(workspace).checkout(eq("mcp-api"), eq("master"), startsWith("api-compat/"));
    order.verify(workspace).checkoutFork(eq("mcp-api"), eq("git-agent/fix/1"), anyString());
    order.verify(verifier).linkIncludedBuilds(base);
    order.verify(verifier).run(base, "build it", Duration.ofMinutes(3), Map.of());
    order.verify(verifier).linkIncludedBuilds(head);
    order.verify(verifier).run(head, "build it", Duration.ofMinutes(3), Map.of());
    order.verify(workspace).remove(head);
    order.verify(workspace).remove(base);
  }

  @Test
  void theTwoTreesOfOneRunHaveTheirOwnFolders() {
    note.note("mcp-api", "git-agent/fix/1", "master");
    var baseLabel = org.mockito.ArgumentCaptor.forClass(String.class);
    var headLabel = org.mockito.ArgumentCaptor.forClass(String.class);
    verify(workspace).checkout(eq("mcp-api"), eq("master"), baseLabel.capture());
    verify(workspace).checkoutFork(eq("mcp-api"), eq("git-agent/fix/1"), headLabel.capture());
    assertThat(baseLabel.getValue()).matches("api-compat/.+-base");
    assertThat(headLabel.getValue())
        .isEqualTo(baseLabel.getValue().replaceFirst("-base$", "-head"));
  }

  @Test
  void nothingHappensWhenOffOrForARepoThatIsNotAListedLibrary() {
    assertThat(note.note("spock", "git-agent/fix/1", "master")).isEmpty();
    props.getApiCompat().setEnabled(false);
    assertThat(note.note("mcp-api", "git-agent/fix/1", "master")).isEmpty();
    verifyNoInteractions(workspace, verifier);
    assertThat(compared).isEmpty();
  }

  @Test
  void aLibraryIsMatchedWhateverTheCaseOfItsName() {
    when(workspace.checkout(eq("app-commons"), anyString(), anyString())).thenReturn(base);
    when(workspace.checkoutFork(eq("app-commons"), anyString(), anyString())).thenReturn(head);
    assertThat(note.note("app-commons", "b", "master")).contains("## API compatibility");
  }

  @Test
  void anUnchangedApiAddsNothingToThePullRequest() {
    report =
        "a against b; dependents searched: none\nVerdict: SAME (no difference in the public API)";
    assertThat(note.note("mcp-api", "git-agent/fix/1", "master")).isEmpty();
    verify(workspace).remove(head);
    verify(workspace).remove(base);
  }

  @Test
  void eachVerdictHasItsOwnSentence() {
    assertThat(
            ApiCompatNote.section(
                "x against y\nsafe (1)\n  A.m\nVerdict: COMPATIBLE (no)", "b", "m"))
        .isEqualTo(
            "\n\n## API compatibility\n\n"
                + "No break in the public API: additions and changed behaviour only.\n\n"
                + "<details><summary>Report</summary>\n\n```\n"
                + "`m` against `b`\nsafe (1)\n  A.m\nVerdict: COMPATIBLE (no)\n```\n\n</details>");
    assertThat(
            ApiCompatNote.section("x\nVerdict: BREAKS_UNUSED (1 breaks, no use found)", "b", "m"))
        .contains(
            "\n\nThis change breaks the library's public API. No use of what breaks was found in"
                + " the repos searched.\n\n");
    assertThat(ApiCompatNote.section("x\nsomething new", "b", "m"))
        .contains("\n\nThe comparison's result:\n\n")
        .contains("`m` against `b`\nsomething new\n```");
    assertThat(ApiCompatNote.section("only one line", "b", "m"))
        .contains("The comparison's result:")
        .contains("```\n`m` against `b`\n```");
    assertThat(ApiCompatNote.section("Verdict: SAME (x)\n", "b", "m")).isEmpty();
  }

  @Test
  void aLongReportIsCutButKeepsItsVerdictAndCannotCloseTheCodeBlock() {
    String longReport =
        "x against y\n"
            + "  A.m: removed ```\n".repeat(600)
            + "Verdict: BREAKS_UNUSED (600 breaks)";
    String section = ApiCompatNote.section(longReport, "b", "m");
    assertThat(section)
        .endsWith("\n… (cut)\nVerdict: BREAKS_UNUSED (600 breaks)\n```\n\n</details>");
    assertThat(section.length()).isLessThan(6500);
    assertThat(section.replace("</summary>\n\n```\n", "").replace("\n```\n\n</details>", ""))
        .doesNotContain("```")
        .contains("removed '''");
    // Exactly at the limit nothing is cut.
    String exact = "`m` against `b`\n";
    String fits =
        "x\n"
            + "y".repeat(6000 - exact.length() - "\nVerdict: COMPATIBLE".length())
            + "\nVerdict: COMPATIBLE";
    assertThat(ApiCompatNote.section(fits, "b", "m")).doesNotContain("(cut)");
    assertThat(ApiCompatNote.section(fits.replaceFirst("y", "yy"), "b", "m")).contains("(cut)");
  }

  @Test
  void aBranchThatDoesNotCompileIsSaidNotCompared() {
    when(verifier.run(eq(base), anyString(), any(), any()))
        .thenReturn(new BuildVerifier.Result(BuildVerifier.Status.FAILED, "error: x"));
    assertThat(note.note("mcp-api", "git-agent/fix/1", "master"))
        .isEqualTo(
            "\n\n## API compatibility\n\nNot checked: the base branch master did not compile");
    verify(verifier, never()).run(eq(head), anyString(), any(), any());

    when(verifier.run(eq(base), anyString(), any(), any()))
        .thenReturn(new BuildVerifier.Result(BuildVerifier.Status.PASSED, ""));
    when(verifier.run(eq(head), anyString(), any(), any()))
        .thenReturn(new BuildVerifier.Result(BuildVerifier.Status.FAILED, "error: x"));
    assertThat(note.note("mcp-api", "git-agent/fix/1", "master"))
        .isEqualTo("\n\n## API compatibility\n\nNot checked: the proposal did not compile");
    assertThat(compared).isEmpty();
    verify(workspace, org.mockito.Mockito.times(2)).remove(head);
    verify(workspace, org.mockito.Mockito.times(2)).remove(base);
  }

  @Test
  void aBuildThatLeavesNoClassesIsSaid() throws IOException {
    Files.delete(head.toPath().resolve("build/classes/java/main"));
    assertThat(note.note("mcp-api", "git-agent/fix/1", "master"))
        .isEqualTo(
            "\n\n## API compatibility\n\nNot checked: the proposal has no build/classes/java/main"
                + " after its build");
    Files.delete(base.toPath().resolve("build/classes/java/main"));
    assertThat(note.note("mcp-api", "git-agent/fix/1", "master"))
        .contains("Not checked: the base branch master has no build/classes/java/main");
    assertThat(compared).isEmpty();
  }

  @Test
  void aCheckThatFailsNeverStopsThePullRequestAndSaysWhyInOneLine() {
    report = null;
    assertThat(note.note("mcp-api", "git-agent/fix/1", "master"))
        .isEqualTo("\n\n## API compatibility\n\nNot checked: api-compat-mcp did not start (x.jar)");
    verify(workspace).remove(head);
    verify(workspace).remove(base);
  }

  @Test
  void aCheckoutThatFailsIsSaidAndOnlyWhatWasCheckedOutIsRemoved() {
    when(workspace.checkoutFork(anyString(), anyString(), anyString()))
        .thenThrow(new IllegalStateException("x".repeat(400)));
    assertThat(note.note("mcp-api", "git-agent/fix/1", "master"))
        .isEqualTo("\n\n## API compatibility\n\nNot checked: " + "x".repeat(300) + "…");
    verify(workspace).remove(base);
    verify(workspace, never()).remove(head);
    verify(workspace, never()).remove(org.mockito.ArgumentMatchers.isNull());

    org.mockito.Mockito.doThrow(new IllegalArgumentException(" \n"))
        .when(workspace)
        .checkout(anyString(), anyString(), anyString());
    assertThat(note.note("mcp-api", "git-agent/fix/1", "master"))
        .isEqualTo("\n\n## API compatibility\n\nNot checked: no reason given");
    org.mockito.Mockito.doThrow(new IllegalArgumentException("x".repeat(300)))
        .when(workspace)
        .checkout(anyString(), anyString(), anyString());
    assertThat(note.note("mcp-api", "git-agent/fix/1", "master")).endsWith("x".repeat(300));
    // Nothing was checked out in those two runs, so nothing more was removed.
    verify(workspace).remove(base);
    verify(workspace, never()).remove(head);
  }

  @Test
  void aRevisionsSectionReplacesTheOldOneWhereItStood() {
    String old = "\n\n## API compatibility\n\nNot checked: the proposal did not compile";
    String body = "## Fix applied\n\nreport" + old + "\n\nCloses #7\n\n<!-- git-agent issue=7 -->";
    String fresh = note.note("mcp-api", "git-agent/fix/1", "master");

    String refreshed = note.refreshed("mcp-api", "git-agent/fix/1", "master", body);

    assertThat(refreshed)
        .isEqualTo(
            "## Fix applied\n\nreport" + fresh + "\n\nCloses #7\n\n<!-- git-agent issue=7 -->");
    assertThat(fresh).startsWith("\n\n## API compatibility\n\n**This change breaks");
    // A second refresh with the same result changes nothing.
    assertThat(note.refreshed("mcp-api", "git-agent/fix/1", "master", refreshed))
        .isEqualTo(refreshed);
  }

  @Test
  void aRepoThatIsNotCheckedKeepsItsDescription() {
    String body = "report\n\n## API compatibility\n\nold\n\nCloses #7";
    assertThat(note.refreshed("spock", "b", "master", body)).isSameAs(body);
    props.getApiCompat().setEnabled(false);
    assertThat(note.refreshed("mcp-api", "b", "master", body)).isSameAs(body);
    assertThat(note.applies("mcp-api")).isFalse();
    props.getApiCompat().setEnabled(true);
    assertThat(note.applies("MCP-API")).isTrue();
    assertThat(note.applies("spock")).isFalse();
    verifyNoInteractions(workspace, verifier);
  }

  @Test
  void aSectionIsPutAboveTheClosingLinesOrAtTheEnd() {
    String section = "\n\n## API compatibility\n\nnew";
    assertThat(ApiCompatNote.withSection("report\n\nCloses #7\n\n<!-- git-agent x -->", section))
        .isEqualTo("report\n\n## API compatibility\n\nnew\n\nCloses #7\n\n<!-- git-agent x -->");
    assertThat(ApiCompatNote.withSection("report\n\n<!-- git-agent x -->", section))
        .isEqualTo("report\n\n## API compatibility\n\nnew\n\n<!-- git-agent x -->");
    assertThat(ApiCompatNote.withSection("report\n", section))
        .isEqualTo("report\n\n## API compatibility\n\nnew");
    assertThat(ApiCompatNote.withSection("", section)).isEqualTo("\n\n## API compatibility\n\nnew");
    // The closing lines at the very start, and whichever of them comes first.
    assertThat(ApiCompatNote.withSection("\n\nCloses #7", section))
        .isEqualTo("\n\n## API compatibility\n\nnew\n\nCloses #7");
    assertThat(ApiCompatNote.withSection("\n\nCloses #7\n\n<!-- git-agent x -->", section))
        .isEqualTo("\n\n## API compatibility\n\nnew\n\nCloses #7\n\n<!-- git-agent x -->");
    assertThat(ApiCompatNote.withSection("a\n\n<!-- git-agent x -->\n\nCloses #7", section))
        .isEqualTo("a\n\n## API compatibility\n\nnew\n\n<!-- git-agent x -->\n\nCloses #7");
  }

  @Test
  void aSectionAtTheVeryStartOfTheDescriptionIsStillReplaced() {
    assertThat(
            ApiCompatNote.withSection(
                "## API compatibility\n\nold\n\nCloses #1", "\n\n## API compatibility\n\nnew"))
        .isEqualTo("## API compatibility\n\nnew\n\nCloses #1");
    assertThat(ApiCompatNote.withSection("## API compatibility\n\nold\n\n## Next\n\nCloses #1", ""))
        .isEqualTo(
            "## API compatibility\n\n" + ApiCompatNote.UNCHANGED_NOW + "\n\n## Next\n\nCloses #1");
  }

  @Test
  void aReportsFirstLineKeepsOnlyWhatWasSearched() {
    assertThat(
            ApiCompatNote.section(
                "; dependents searched: app\nsafe (1)\n  A.m\nVerdict: COMPATIBLE (no)", "b", "m"))
        .contains(
            "```\n`m` against `b`; dependents searched: app\nsafe (1)\n  A.m\nVerdict: COMPATIBLE (no)\n```");
    assertThat(
            ApiCompatNote.section(
                "x; dependents searched: app\nVerdict: COMPATIBLE (no)", "b", "m"))
        .contains("```\n`m` against `b`; dependents searched: app\nVerdict: COMPATIBLE (no)\n```");
    assertThat(ApiCompatNote.section("", "b", "m")).contains("```\n`m` against `b`\n```");
  }

  @Test
  void anOldSectionEndsAtTheNextHeadingTheClosingLinesOrTheEnd() {
    String section = "\n\n## API compatibility\n\nnew";
    assertThat(
            ApiCompatNote.withSection(
                "a\n\n## API compatibility\n\nold\n\nmore old\n\n## Next\n\nb\n\nCloses #1",
                section))
        .isEqualTo("a\n\n## API compatibility\n\nnew\n\n## Next\n\nb\n\nCloses #1");
    assertThat(
            ApiCompatNote.withSection(
                "a\n\n## API compatibility\n\nold\n\n<!-- git-agent x -->", section))
        .isEqualTo("a\n\n## API compatibility\n\nnew\n\n<!-- git-agent x -->");
    assertThat(ApiCompatNote.withSection("a\n\n## API compatibility\n\nold\nlines", section))
        .isEqualTo("a\n\n## API compatibility\n\nnew");
    // A "Closes" before the section is not where it ends.
    assertThat(ApiCompatNote.withSection("Closes #1\n\n## API compatibility\n\nold", section))
        .isEqualTo("Closes #1\n\n## API compatibility\n\nnew");
  }

  @Test
  void anApiThatIsUnchangedNowSaysSoInPlaceOfAnOldSectionAndAddsNothingOtherwise() {
    assertThat(ApiCompatNote.withSection("a\n\n## API compatibility\n\nold\n\nCloses #1", ""))
        .isEqualTo(
            "a\n\n## API compatibility\n\nAfter the latest revision the public API is the same"
                + " as the base branch's.\n\nCloses #1");
    assertThat(ApiCompatNote.withSection("a\n\nCloses #1", "")).isEqualTo("a\n\nCloses #1");
    report = "x\nVerdict: SAME (no difference in the public API)";
    assertThat(
            note.refreshed(
                "mcp-api", "git-agent/fix/1", "master", "a\n\n## API compatibility\n\nold"))
        .isEqualTo("a\n\n## API compatibility\n\n" + ApiCompatNote.UNCHANGED_NOW);
  }

  @Test
  void theSettingsHaveDefaultsThatLeaveTheCheckOff() {
    GitAgentProperties.ApiCompat defaults = new GitAgentProperties().getApiCompat();
    assertThat(defaults.isEnabled()).isFalse();
    assertThat(defaults.getJar()).isEmpty();
    assertThat(defaults.getLibraries()).isEmpty();
    assertThat(defaults.getWorkspace()).isEmpty();
    assertThat(defaults.getCommand())
        .isEqualTo("./gradlew classes -PskipFrontend --console=plain -q");
    assertThat(defaults.getTimeout()).isEqualTo(Duration.ofMinutes(10));
    GitAgentProperties changed = new GitAgentProperties();
    GitAgentProperties.ApiCompat other = new GitAgentProperties.ApiCompat();
    other.setJar("/x.jar");
    other.setWorkspace("/ws");
    changed.setApiCompat(other);
    assertThat(changed.getApiCompat().getJar()).isEqualTo("/x.jar");
    assertThat(changed.getApiCompat().getWorkspace()).isEqualTo("/ws");
  }
}

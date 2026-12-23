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
package net.blantz.gitagent.git;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.File;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class GitRefTest {

  @TempDir Path tmp;

  // ── parse ─────────────────────────────────────────────────────────────────

  @Test
  void parse_repoBranchPath() {
    GitRef r = GitRef.parse(" demo : main : src/A.java ");
    assertThat(r).isEqualTo(new GitRef("demo", "main", "src/A.java"));
  }

  @Test
  void parse_withoutPath_givesEmptyPath() {
    assertThat(GitRef.parse("demo:feature/x").path()).isEmpty();
  }

  @Test
  void parse_pathMayContainColons() {
    assertThat(GitRef.parse("demo:main:a:b").path()).isEqualTo("a:b");
  }

  @Test
  void parse_dotSlashPrefixAndDotNormalised() {
    assertThat(GitRef.parse("demo:main:./././src/A.java").path()).isEqualTo("src/A.java");
    assertThat(GitRef.parse("demo:main:.").path()).isEmpty();
    assertThat(GitRef.parse("demo:main:./.").path()).isEmpty();
    assertThat(GitRef.parse("demo:main:src\\A.java").path()).isEqualTo("src/A.java");
  }

  @Test
  void parse_blankOrNull_throws() {
    assertThatThrownBy(() -> GitRef.parse(null))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("required");
    assertThatThrownBy(() -> GitRef.parse("   "))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("required");
  }

  @Test
  void parse_noBranch_throws() {
    assertThatThrownBy(() -> GitRef.parse("demo"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("repo:branch");
  }

  @ParameterizedTest
  @ValueSource(strings = {"-rf", "../x", "a b", "", ".hidden", "repo/x", "re po"})
  void parse_badRepoName_throws(String repo) {
    assertThatThrownBy(() -> GitRef.parse(repo + ":main"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("Invalid repo name");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "-main",
        "--upload-pack=x",
        "a..b",
        "a@{1}",
        "main.lock",
        "a b",
        "/main",
        "main/",
        "main.",
        "a//b",
        "a~1",
        "a^",
        "a?",
        "a*",
        "a[b",
        "a\\b",
        "a\tb"
      })
  void validateBranch_rejectsBadNames(String branch) {
    assertThatThrownBy(() -> GitRef.validateBranch(branch))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("Invalid branch name");
  }

  @Test
  void parse_emptyBranch_throws() {
    assertThatThrownBy(() -> GitRef.parse("demo::path"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("Invalid branch name");
  }

  @Test
  void parse_branchWithSpaceInside_throws() {
    assertThatThrownBy(() -> GitRef.parse("demo:my branch:x"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("Invalid branch name");
  }

  @ParameterizedTest
  @ValueSource(strings = {"main", "feature/foo-bar", "release-1.2", "a.b", "x_y"})
  void validateBranch_acceptsGoodNames(String branch) {
    GitRef.validateBranch(branch);
    assertThat(GitRef.parse("demo:" + branch).branch()).isEqualTo(branch);
  }

  // ── parseWithPath ─────────────────────────────────────────────────────────

  @Test
  void parseWithPath_missingPath_throws() {
    assertThatThrownBy(() -> GitRef.parseWithPath("demo:main"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("repo:branch:filepath");
    assertThatThrownBy(() -> GitRef.parseWithPath("demo:main:."))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("repo:branch:filepath");
  }

  @Test
  void parseWithPath_ok() {
    assertThat(GitRef.parseWithPath("demo:main:a/B.java").path()).isEqualTo("a/B.java");
  }

  // ── resolve / resolveInside ───────────────────────────────────────────────

  @Test
  void resolve_insideTree() {
    File root = tmp.toFile();
    File f = GitRef.parse("demo:main:src/A.java").resolve(root);
    assertThat(f.toPath()).isEqualTo(tmp.toAbsolutePath().normalize().resolve("src/A.java"));
  }

  @Test
  void resolveInside_emptyOrNull_isRoot() {
    Path base = tmp.toAbsolutePath().normalize();
    assertThat(GitRef.resolveInside(tmp.toFile(), "").toPath()).isEqualTo(base);
    assertThat(GitRef.resolveInside(tmp.toFile(), null).toPath()).isEqualTo(base);
  }

  @Test
  void resolveInside_innerDotDotStayingInside_ok() {
    assertThat(GitRef.resolveInside(tmp.toFile(), "a/../b").toPath())
        .isEqualTo(tmp.toAbsolutePath().normalize().resolve("b"));
  }

  @ParameterizedTest
  @ValueSource(strings = {"../x", "a/../../x", "/etc/passwd", ".."})
  void resolveInside_traversal_rejected(String path) {
    assertThatThrownBy(() -> GitRef.resolveInside(tmp.toFile(), path))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("escapes");
  }

  @ParameterizedTest
  @ValueSource(strings = {".git", ".git/config", "a/../.git/hooks/pre-commit"})
  void resolveInside_intoDotGit_rejected(String path) {
    assertThatThrownBy(() -> GitRef.resolveInside(tmp.toFile(), path))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining(".git");
  }

  @Test
  void parse_traversalPath_rejectedOnResolve() {
    GitRef r = GitRef.parse("demo:main:../../etc/passwd");
    assertThatThrownBy(() -> r.resolve(tmp.toFile())).isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void resolveInside_nestedGitDirName_allowed() {
    assertThat(GitRef.resolveInside(tmp.toFile(), "docs/.git-notes").getName())
        .isEqualTo(".git-notes");
  }
}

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
import java.util.List;
import net.blantz.gitagent.GitFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FileWalkerTest {

  @TempDir Path tmp;
  File tree;

  @BeforeEach
  void setUp() {
    tree = tmp.toFile();
    GitFixture.write(tree, "src/main/java/a/A.java", "class A {}");
    GitFixture.write(tree, "src/main/java/a/B.java", "class B {}");
    GitFixture.write(tree, "src/main/java/a/notes.txt", "x");
    GitFixture.write(tree, "src/test/java/a/ATest.java", "class ATest {}");
    GitFixture.write(tree, "mod/src/test/java/X.java", "class X {}");
    GitFixture.write(tree, "mod/src/main/java/Y.java", "class Y {}");
    GitFixture.write(tree, "src/testing/Z.java", "class Z {}");
    GitFixture.write(tree, "Root.java", "class Root {}");
  }

  private List<String> rel(List<File> files) {
    return files.stream().map(f -> FileWalker.repoRelativePath(tree, f)).toList();
  }

  @Test
  void wholeRepo_excludesSrcTestAtAnyDepth_sorted() {
    List<String> expected =
        List.of(
            "Root.java",
            "mod/src/main/java/Y.java",
            "src/main/java/a/A.java",
            "src/main/java/a/B.java",
            "src/testing/Z.java");
    assertThat(rel(FileWalker.resolveJavaFiles(tree, ""))).containsExactlyElementsOf(expected);
    assertThat(rel(FileWalker.resolveJavaFiles(tree, null))).containsExactlyElementsOf(expected);
    assertThat(rel(FileWalker.resolveJavaFiles(tree, " "))).containsExactlyElementsOf(expected);
    assertThat(rel(FileWalker.resolveJavaFiles(tree, "."))).containsExactlyElementsOf(expected);
  }

  @Test
  void directory_walked() {
    assertThat(rel(FileWalker.resolveJavaFiles(tree, "src/main/java")))
        .containsExactly("src/main/java/a/A.java", "src/main/java/a/B.java");
  }

  @Test
  void singleJavaFile() {
    assertThat(rel(FileWalker.resolveJavaFiles(tree, "src/main/java/a/A.java")))
        .containsExactly("src/main/java/a/A.java");
  }

  @Test
  void nonJavaFile_throws() {
    assertThatThrownBy(() -> FileWalker.resolveJavaFiles(tree, "src/main/java/a/notes.txt"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("Not a .java file");
  }

  @Test
  void missingPath_throws() {
    assertThatThrownBy(() -> FileWalker.resolveJavaFiles(tree, "nope"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("Path not found");
  }

  @Test
  void escapingPath_throws() {
    assertThatThrownBy(() -> FileWalker.resolveJavaFiles(tree, "../x"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("escapes");
  }

  @Test
  void unreadableDirectory_throwsRuntimeException() {
    File dir = new File(tree, "src/main/java/a");
    assertThat(dir.setReadable(false)).isTrue();
    try {
      assertThatThrownBy(() -> FileWalker.resolveJavaFiles(tree, "src/main/java/a"))
          .isInstanceOf(RuntimeException.class)
          .hasMessageContaining("Failed to walk");
    } finally {
      dir.setReadable(true);
    }
  }

  @Test
  void onlySrcTestIsLeftOutAndOnlyJavaFilesComeBack() {
    GitFixture.write(tree, "lib/test/T.java", "class T {}");
    GitFixture.write(tree, "lib/odd.java/C.java", "class C {}");
    assertThat(rel(FileWalker.resolveJavaFiles(tree, "lib")))
        .containsExactly("lib/odd.java/C.java", "lib/test/T.java");
  }

  @Test
  void relativeTreeDir_wholeRepoKeepsItsPaths() throws Exception {
    File relativeTree =
        Path.of("").toAbsolutePath().relativize(tree.toPath().toAbsolutePath()).toFile();
    assertThat(relativeTree.isAbsolute()).isFalse();
    List<File> files = FileWalker.resolveJavaFiles(relativeTree, ".");
    assertThat(files).hasSize(5).allMatch(f -> !f.isAbsolute());
    assertThat(files)
        .extracting(f -> FileWalker.repoRelativePath(relativeTree, f))
        .contains("Root.java");
    assertThat(FileWalker.resolveJavaFiles(relativeTree, "")).hasSize(5);
  }
}

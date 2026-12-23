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

import static net.blantz.gitagent.GitFixture.BAR_TEST_PATH;
import static net.blantz.gitagent.GitFixture.BAZ_PATH;
import static net.blantz.gitagent.GitFixture.FOO_PATH;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.File;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import net.blantz.gitagent.GitFixture;
import net.blantz.gitagent.tools.BuildVerifier.Result;
import net.blantz.gitagent.tools.BuildVerifier.Status;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AddUnitTestsToolTest {

  static final String FOO_TEST_PATH = "src/test/java/com/example/FooTest.java";
  static final String BAZ_TEST_PATH = "src/test/java/com/example/BazTest.java";

  @TempDir Path tmp;
  GitFixture fx;
  final BuildVerifier verifier = mock(BuildVerifier.class);
  final List<String> prompts = new CopyOnWriteArrayList<>();

  private AddUnitTestsTool tool(Function<String, String> coder) {
    return new AddUnitTestsTool(
        fx.workspace,
        fx.git,
        GitFixture.model(
            p -> {
              prompts.add(p);
              return coder.apply(p);
            }),
        verifier,
        fx.props,
        new SkillLibrary(fx.props));
  }

  private static String testFor(String prompt) {
    String cls = prompt.contains("File: " + FOO_PATH) ? "FooTest" : "BazTest";
    return "```java\npackage com.example;\n\nclass " + cls + " {}\n```";
  }

  @Test
  void generatesMissingTests_skipsExisting_pushesBranch() {
    fx = GitFixture.create(tmp);
    when(verifier.verify(any(File.class))).thenReturn(new Result(Status.PASSED, ""));
    String mainBefore = fx.serverMain();

    String report = tool(AddUnitTestsToolTest::testFor).addUnitTests("demo:main:src/main/java");

    String branch = GitFixture.proposalBranch(report);
    assertThat(branch).startsWith("git-agent/add-unit-tests/main/");
    assertThat(fx.serverFile(branch, FOO_TEST_PATH))
        .isEqualTo("package com.example;\n\nclass FooTest {}\n");
    assertThat(fx.serverSubject(branch))
        .isEqualTo("Add unit tests for " + FOO_TEST_PATH + " [git-agent]");
    assertThat(fx.serverMain()).isEqualTo(mainBefore);
    assertThat(report)
        .contains("**Build check:** passed")
        .contains("**Generated (1):**\n- `" + FOO_TEST_PATH + "`")
        .contains("**Skipped — test already exists (1):**\n- `" + BAR_TEST_PATH + "`")
        .doesNotContain("No tests — Coder returned no content");
    assertThat(prompts).hasSize(1);
    assertThat(fx.leftoverClones("add-unit-tests")).isZero();
  }

  @Test
  void configuredSkill_isInTheCoderPrompt() {
    fx = GitFixture.create(tmp);
    fx.props.setToolSkills(Map.of("add_unit_tests", List.of("increase-code-coverage")));
    when(verifier.verify(any(File.class))).thenReturn(new Result(Status.PASSED, ""));

    tool(AddUnitTestsToolTest::testFor).addUnitTests("demo:main:src/main/java");

    assertThat(prompts.get(0))
        .contains("<skill name=\"increase-code-coverage\">")
        .contains("# Increase overall code coverage")
        .doesNotContain("allowed-tools")
        .endsWith("Output ONLY the Java source of the test class.");
  }

  @Test
  void buildFailure_regeneratesNamedFile_stillFailing_taggedDoesNotCompile() {
    fx = GitFixture.createWithBaz(tmp);
    Result failed = new Result(Status.FAILED, FOO_TEST_PATH + ":3: error: cannot find symbol");
    when(verifier.verify(any(File.class))).thenReturn(failed);

    String report = tool(AddUnitTestsToolTest::testFor).addUnitTests("demo:main");

    String branch = GitFixture.proposalBranch(report);
    assertThat(fx.serverSubject(branch))
        .isEqualTo("Add unit tests for 2 classes [git-agent] [does-not-compile]");
    // initial Baz + Foo, then one regeneration for FooTest only
    assertThat(prompts).hasSize(3);
    assertThat(prompts.get(2))
        .contains("File: " + FOO_PATH)
        .contains("failed to compile")
        .contains("Previous version of " + FOO_TEST_PATH);
    verify(verifier, times(2)).verify(any(File.class));
    assertThat(report)
        .contains("FAILED")
        .contains("### Build output")
        .contains("cannot find symbol");
  }

  @Test
  void buildFailure_noGeneratedFileNamed_noRegeneration() {
    fx = GitFixture.create(tmp);
    when(verifier.verify(any(File.class)))
        .thenReturn(new Result(Status.FAILED, "Some unrelated error"));
    String report = tool(AddUnitTestsToolTest::testFor).addUnitTests("demo:main:" + FOO_PATH);
    assertThat(prompts).hasSize(1);
    verify(verifier, times(1)).verify(any(File.class));
    assertThat(fx.serverSubject(GitFixture.proposalBranch(report))).endsWith("[does-not-compile]");
  }

  @Test
  void buildFailure_regenerationFixesIt() {
    fx = GitFixture.create(tmp);
    when(verifier.verify(any(File.class)))
        .thenReturn(
            new Result(Status.FAILED, "error in " + FOO_TEST_PATH), new Result(Status.PASSED, ""));
    String report =
        tool(p ->
                p.contains("Previous version of")
                    ? "package com.example;\n\nclass FooTest { int fixed; }\n"
                    : testFor(p))
            .addUnitTests("demo:main:" + FOO_PATH);
    String branch = GitFixture.proposalBranch(report);
    assertThat(fx.serverSubject(branch))
        .isEqualTo("Add unit tests for " + FOO_TEST_PATH + " [git-agent]");
    assertThat(fx.serverFile(branch, FOO_TEST_PATH))
        .isEqualTo("package com.example;\n\nclass FooTest { int fixed; }\n");
    assertThat(report).doesNotContain("Skipped");
  }

  @Test
  void passedBuildThatMentionsTheTestFile_isNotRegenerated() {
    fx = GitFixture.create(tmp);
    when(verifier.verify(any(File.class)))
        .thenReturn(new Result(Status.PASSED, "warning in " + FOO_TEST_PATH));
    tool(AddUnitTestsToolTest::testFor).addUnitTests("demo:main:" + FOO_PATH);
    assertThat(prompts).hasSize(1);
    assertThat(prompts.get(0)).doesNotContain("null");
    verify(verifier, times(1)).verify(any(File.class));
  }

  @Test
  void blankForOne_listedAsNoContent() {
    fx = GitFixture.createWithBaz(tmp);
    when(verifier.verify(any(File.class))).thenReturn(new Result(Status.SKIPPED, "disabled"));
    String report =
        tool(p -> p.contains("File: " + BAZ_PATH) ? "<think>gave up</think>" : testFor(p))
            .addUnitTests("demo:main");
    assertThat(report)
        .contains("**Build check:** skipped (disabled)")
        .contains("**No tests — Coder returned no content (1):**\n- `" + BAZ_PATH + "`");
    assertThat(fx.serverFile(GitFixture.proposalBranch(report), FOO_TEST_PATH)).contains("FooTest");
  }

  @Test
  void allHaveTests_nothingGenerated() {
    fx = GitFixture.create(tmp);
    String report = tool(p -> "x").addUnitTests("demo:main:src/main/java/com/example/Bar.java");
    assertThat(report).startsWith("No new test files generated — all source files");
    assertThat(prompts).isEmpty();
    verify(verifier, never()).verify(any(File.class));
    assertThat(fx.serverBranches().strip()).isEqualTo("main");
  }

  @Test
  void coderReturnsNothing_nothingGenerated() {
    fx = GitFixture.create(tmp);
    String report = tool(p -> "  ").addUnitTests("demo:main:" + FOO_PATH);
    assertThat(report)
        .isEqualTo(
            "No test files generated — the Coder returned no content for: [" + FOO_PATH + "]");
    assertThat(fx.serverBranches().strip()).isEqualTo("main");
  }

  @Test
  void noSources_throws() {
    fx = GitFixture.create(tmp);
    AddUnitTestsTool t = tool(p -> "x");
    assertThatThrownBy(() -> t.addUnitTests("demo:main:src/test"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("No .java source files");
    assertThat(fx.leftoverClones("add-unit-tests")).isZero();
  }

  @Test
  void deriveTestPath() {
    assertThat(AddUnitTestsTool.deriveTestPath("src/main/java/a/Foo.java"))
        .isEqualTo("src/test/java/a/FooTest.java");
    assertThat(AddUnitTestsTool.deriveTestPath("mod/src/main/java/a/Foo.java"))
        .isEqualTo("mod/src/test/java/a/FooTest.java");
    assertThat(AddUnitTestsTool.deriveTestPath("Foo.java")).isEqualTo("FooTest.java");
  }

  @Test
  void failingFiles() {
    assertThat(
            AddUnitTestsTool.failingFiles(
                List.of("a/ATest.java", "b/BTest.java"), "x b/BTest.java:1"))
        .containsExactly("b/BTest.java");
  }

  @Test
  void addUnitTests_skipsTestClassOutsideSrcTest() {
    fx = GitFixture.create(tmp);
    fx.pushCommit("main", "FooTest.java", "class FooTest {}\n", "stray test");

    String report = tool(AddUnitTestsToolTest::testFor).addUnitTests("demo:main:FooTest.java");

    assertThat(report).startsWith("No new test files generated");
    assertThat(fx.serverBranches()).doesNotContain("git-agent/");
  }
}

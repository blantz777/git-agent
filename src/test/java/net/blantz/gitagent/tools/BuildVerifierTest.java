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

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import net.blantz.gitagent.config.GitAgentProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BuildVerifierTest {

  @TempDir Path tmp;

  private BuildVerifier verifier(String command, Duration timeout, boolean enabled) {
    return verifier(command, "", timeout, enabled);
  }

  private BuildVerifier verifier(String command, String check, Duration timeout, boolean enabled) {
    GitAgentProperties p = new GitAgentProperties();
    p.getVerify().setCheckCommand(check);
    p.getVerify().setCommand(command);
    p.getVerify().setTimeout(timeout);
    p.getVerify().setEnabled(enabled);
    return new BuildVerifier(p);
  }

  private BuildVerifier verifier(String command) {
    return verifier(command, Duration.ofSeconds(30), true);
  }

  @Test
  void disabled_skipped() {
    BuildVerifier.Result r = verifier("exit 1", Duration.ofSeconds(5), false).verify(tmp.toFile());
    assertThat(r.status()).isEqualTo(BuildVerifier.Status.SKIPPED);
    assertThat(r.ok()).isTrue();
    assertThat(r.summary())
        .isEqualTo("**Build check:** skipped (disabled by git-agent.verify.enabled)");
  }

  @Test
  void dotSlashCommandAbsent_skipped() {
    BuildVerifier.Result r = verifier("  ./ok.sh --flag ").verify(tmp.toFile());
    assertThat(r.status()).isEqualTo(BuildVerifier.Status.SKIPPED);
    assertThat(r.output()).isEqualTo("./ok.sh not found in repo");
  }

  @Test
  void dotSlashCommandIsDirectory_skipped() throws Exception {
    Files.createDirectories(tmp.resolve("ok.sh"));
    assertThat(verifier("./ok.sh").verify(tmp.toFile()).status())
        .isEqualTo(BuildVerifier.Status.SKIPPED);
  }

  @Test
  void dotSlashCommandPresent_passed() throws Exception {
    Path script = Files.writeString(tmp.resolve("ok.sh"), "#!/bin/sh\necho built \"$1\"\n");
    assertThat(script.toFile().setExecutable(true)).isTrue();
    BuildVerifier.Result r = verifier("./ok.sh arg").verify(tmp.toFile());
    assertThat(r.status()).isEqualTo(BuildVerifier.Status.PASSED);
    assertThat(r.output()).isEqualTo("built arg");
    assertThat(r.ok()).isTrue();
    assertThat(r.summary()).isEqualTo("**Build check:** passed");
    assertThat(BuildVerifier.failureSection(r)).isEmpty();
  }

  @Test
  void theCheckRunsAfterTheCompileAndItsFailureIsTaggedApart() {
    BuildVerifier.Result r =
        verifier("echo compiled", "echo test failed >&2; exit 1", Duration.ofSeconds(30), true)
            .verify(tmp.toFile());
    assertThat(r.status()).isEqualTo(BuildVerifier.Status.FAILED);
    assertThat(r.checkStage()).isTrue();
    assertThat(r.output()).isEqualTo("test failed");
    assertThat(r.failureTag()).isEqualTo(" [check-fails]");
    assertThat(r.summary()).contains("compiles, but the repo's check FAILED");
    assertThat(BuildVerifier.coderFeedback(r))
        .startsWith("The previous version compiles, but the repo's check failed")
        .endsWith("Build output:\ntest failed");
  }

  @Test
  void aCompileFailureSkipsTheCheck() {
    BuildVerifier.Result r =
        verifier("echo nope; exit 1", "echo checked > checked.txt", Duration.ofSeconds(30), true)
            .verify(tmp.toFile());
    assertThat(r.checkStage()).isFalse();
    assertThat(r.failureTag()).isEqualTo(" [does-not-compile]");
    assertThat(tmp.resolve("checked.txt")).doesNotExist();
  }

  @Test
  void aPassingCheckPassesAndTagsNothing() {
    BuildVerifier.Result r =
        verifier("true", "echo all green", Duration.ofSeconds(30), true).verify(tmp.toFile());
    assertThat(r.ok()).isTrue();
    assertThat(r.output()).isEqualTo("all green");
    assertThat(r.failureTag()).isEmpty();
    GitAgentProperties p = new GitAgentProperties();
    p.getVerify().setCheckCommand(null);
    p.getVerify().setCommand("echo only compile");
    assertThat(new BuildVerifier(p).verify(tmp.toFile()).output()).isEqualTo("only compile");
  }

  @Test
  void nonZeroExit_failed() {
    BuildVerifier.Result r = verifier("echo oops >&2; exit 1").verify(tmp.toFile());
    assertThat(r.status()).isEqualTo(BuildVerifier.Status.FAILED);
    assertThat(r.ok()).isFalse();
    assertThat(r.output()).isEqualTo("oops");
    assertThat(r.summary()).contains("FAILED");
    assertThat(BuildVerifier.failureSection(r))
        .isEqualTo("\n\n---\n\n### Build output\n\n```\noops\n```\n");
    assertThat(BuildVerifier.coderFeedback(r))
        .isEqualTo("The previous version failed to compile. Build output:\noops");
  }

  @Test
  void timeout_failed() {
    long start = System.nanoTime();
    BuildVerifier.Result r = verifier("sleep 5", Duration.ofSeconds(1), true).verify(tmp.toFile());
    assertThat(r.status()).isEqualTo(BuildVerifier.Status.FAILED);
    assertThat(r.output()).startsWith("Timed out after PT1S");
    assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(4));
  }

  @Test
  void longOutput_keepsTail() {
    BuildVerifier.Result r = verifier("seq 1 200").verify(tmp.toFile());
    assertThat(r.output()).startsWith("…\n121\n").endsWith("\n200");
    assertThat(r.output().lines().count()).isEqualTo(BuildVerifier.OUTPUT_TAIL_LINES + 1);
  }

  @Test
  void longOutput_keepsTheFailureLinesBeforeTheTail() {
    StringBuilder out = new StringBuilder();
    out.append(" FAIL  src/a.test.tsx > A > shows the error\n")
        .append("TestingLibraryElementError: Unable to find role=\"alert\"\n");
    for (int i = 0; i < 300; i++) {
      out.append("      <div>\n");
    }
    out.append("Error: No test suite found in file /w/app/src/b.test.tsx\n")
        .append("src/c.ts(1,2): error TS2304: Cannot find name 'x'.\n")
        .append("   × A > shows the error 12ms\n")
        .append("     → expected 1 to be 2\n")
        .append(" FAIL  src/a.test.tsx > A > shows the error\n");
    for (int i = 0; i < 200; i++) {
      out.append("      <span>\n");
    }
    out.append(" Tests  1 failed\n");

    String kept = BuildVerifier.condense(out.toString());

    assertThat(kept)
        .startsWith(
            " FAIL  src/a.test.tsx > A > shows the error\n"
                + "TestingLibraryElementError: Unable to find role=\"alert\"\n"
                + "Error: No test suite found in file /w/app/src/b.test.tsx\n"
                + "src/c.ts(1,2): error TS2304: Cannot find name 'x'.\n"
                + "   × A > shows the error 12ms\n"
                + "     → expected 1 to be 2\n"
                + "…\n")
        .endsWith(" Tests  1 failed");
    assertThat(kept.lines().count()).isEqualTo(6 + 1 + BuildVerifier.OUTPUT_TAIL_LINES);

    StringBuilder many = new StringBuilder();
    for (int i = 0; i < 500; i++) {
      many.append("src/f").append(i).append(".ts(1,1): error TS1005: x\n");
    }
    assertThat(BuildVerifier.condense(many.toString()).lines().count())
        .isEqualTo(BuildVerifier.KEY_LINES + 1 + BuildVerifier.OUTPUT_TAIL_LINES);
    assertThat(BuildVerifier.condense("a\nb")).isEqualTo("a\nb");
  }

  @Test
  void condense_keepsTestSummaries() {
    // Run 35: vitest prints its summary on stdout and the failures on stderr, which comes last;
    // with 57 failures the summary was neither in the tail nor in the first key lines.
    StringBuilder out = new StringBuilder();
    for (int i = 0; i < 100; i++) {
      out.append("   × A > test ").append(i).append(" 1ms\n");
    }
    out.append(" Test Files  8 failed | 15 passed (23)\n");
    out.append("      Tests  57 failed | 392 passed (449)\n");
    out.append("84 tests completed, 25 failed\n");
    for (int i = 0; i < 200; i++) {
      out.append("    at frame ").append(i).append('\n');
    }
    String kept = BuildVerifier.condense(out.toString());
    assertThat(kept)
        .contains("      Tests  57 failed | 392 passed (449)\n84 tests completed, 25 failed\n…\n");
    assertThat(kept.lines().count())
        .isEqualTo(BuildVerifier.KEY_LINES + 3 + 1 + BuildVerifier.OUTPUT_TAIL_LINES);
  }

  @Test
  void missingTreeDir_failedCouldNotRun() {
    File missing = tmp.resolve("missing").toFile();
    BuildVerifier.Result r = verifier("true").verify(missing);
    assertThat(r.status()).isEqualTo(BuildVerifier.Status.FAILED);
    assertThat(r.output()).startsWith("Could not run build:");
  }

  @Test
  void interrupted_failed() {
    Thread.currentThread().interrupt();
    try {
      BuildVerifier.Result r = verifier("sleep 3").verify(tmp.toFile());
      assertThat(r.status()).isEqualTo(BuildVerifier.Status.FAILED);
      assertThat(r.output()).isEqualTo("Build interrupted");
      assertThat(Thread.currentThread().isInterrupted()).isTrue();
    } finally {
      Thread.interrupted();
    }
  }

  @Test
  void coderFeedback_truncatesLongOutput() {
    StringBuilder sb = new StringBuilder();
    for (int i = 0; i < 100; i++) {
      sb.append("line").append(i).append('\n');
    }
    String fb =
        BuildVerifier.coderFeedback(
            new BuildVerifier.Result(BuildVerifier.Status.FAILED, sb.toString()));
    assertThat(fb).contains("more lines — see the build log").doesNotContain("line99");
  }

  @Test
  void condense_exactlyTheTailIsKeptWhole_aSummaryThatIsAlsoAKeyLineOnce() {
    StringBuilder tail = new StringBuilder();
    for (int i = 0; i < BuildVerifier.OUTPUT_TAIL_LINES; i++) {
      tail.append("line ").append(i).append('\n');
    }
    assertThat(BuildVerifier.condense(tail.toString())).isEqualTo(tail.toString().strip());
    String one = BuildVerifier.condense("first\n" + tail);
    assertThat(one).startsWith("…\nline 0\n").doesNotContain("first");

    String summary = "      Tests  2 failed | 3 passed (5)";
    String kept = BuildVerifier.condense("noise\n" + summary + "\n" + tail);
    assertThat(kept).startsWith(summary + "\n…\n");
    assertThat(kept.split(java.util.regex.Pattern.quote(summary), -1)).hasSize(2);
  }

  @Test
  void verify_recordsTheBuildInTheRun(@TempDir Path records) throws Exception {
    net.blantz.gitagent.status.RunRecords runs =
        new net.blantz.gitagent.status.RunRecords(
            records, Duration.ofDays(1), java.time.Clock.systemUTC());
    BuildVerifier v = verifier("echo built");
    runs.record(
        1,
        "fix_issue",
        java.util.Map.of(),
        () -> {
          assertThat(v.verify(tmp.toFile()).ok()).isTrue();
          return "## Done";
        });
    try (var dirs = Files.list(records)) {
      Path run = dirs.filter(Files::isDirectory).findFirst().orElseThrow();
      assertThat(Files.readString(run.resolve("build-001.txt")))
          .startsWith("status: PASSED")
          .contains("built");
    }
  }
}

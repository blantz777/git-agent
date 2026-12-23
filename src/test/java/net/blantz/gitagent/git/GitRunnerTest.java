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
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import net.blantz.gitagent.config.GitAgentProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GitRunnerTest {

  @TempDir Path tmp;

  private GitAgentProperties props(String key) {
    GitAgentProperties p = new GitAgentProperties();
    p.setSshKey(key);
    p.setCommitName("Agent Name");
    p.setCommitEmail("agent@example.test");
    p.setGitTimeout(Duration.ofSeconds(30));
    return p;
  }

  // ── sshCommand ────────────────────────────────────────────────────────────

  @Test
  void sshCommand_nullBlankOrMissingKey_noIdentity() {
    String base = "ssh -o BatchMode=yes -o StrictHostKeyChecking=accept-new";
    assertThat(GitRunner.sshCommand(null)).isEqualTo(base);
    assertThat(GitRunner.sshCommand("  ")).isEqualTo(base);
    assertThat(GitRunner.sshCommand(tmp.resolve("missing").toString())).isEqualTo(base);
  }

  @Test
  void sshCommand_directoryAsKey_noIdentity() {
    assertThat(GitRunner.sshCommand(tmp.toString())).doesNotContain("-i");
  }

  @Test
  void sshCommand_existingKey_addsQuotedIdentity() throws IOException {
    Path key = Files.writeString(tmp.resolve("id_key"), "k");
    assertThat(GitRunner.sshCommand(key.toString()))
        .isEqualTo(
            "ssh -o BatchMode=yes -o StrictHostKeyChecking=accept-new -o IdentitiesOnly=yes -i '"
                + key
                + "'");
  }

  @Test
  void sshCommand_keyWithSingleQuote_isEscaped() throws IOException {
    Path key = Files.writeString(tmp.resolve("it's key"), "k");
    assertThat(GitRunner.sshCommand(key.toString())).endsWith("-i '" + tmp + "/it'\\''s key'");
  }

  // ── environment ───────────────────────────────────────────────────────────

  @Test
  void environment_containsSshPromptAndIdentity() throws IOException {
    Path key = Files.writeString(tmp.resolve("id"), "k");
    Map<String, String> env = new GitRunner(props(key.toString())).environment();
    assertThat(env)
        .containsEntry("GIT_TERMINAL_PROMPT", "0")
        .containsEntry("GIT_AUTHOR_NAME", "Agent Name")
        .containsEntry("GIT_AUTHOR_EMAIL", "agent@example.test")
        .containsEntry("GIT_COMMITTER_NAME", "Agent Name")
        .containsEntry("GIT_COMMITTER_EMAIL", "agent@example.test")
        .containsEntry("GIT_SSH_COMMAND", GitRunner.sshCommand(key.toString()));
    assertThat(env.get("GIT_SSH_COMMAND")).contains("BatchMode=yes").contains("-i '");
  }

  @Test
  void constructor_acceptsNullBlankAndMissingKeys() {
    assertThat(new GitRunner(props(null)).environment().get("GIT_SSH_COMMAND"))
        .doesNotContain("-i");
    assertThat(new GitRunner(props("")).environment()).isNotEmpty();
    assertThat(new GitRunner(props(tmp.resolve("nope").toString())).environment()).isNotEmpty();
  }

  // ── run / test ────────────────────────────────────────────────────────────

  @Test
  void run_returnsStdout_andCommitsUseConfiguredIdentity() {
    GitRunner git = new GitRunner(props(null));
    File repo = tmp.resolve("r").toFile();
    git.run(tmp.toFile(), "init", "--quiet", repo.getAbsolutePath());
    git.run(repo, "commit", "--allow-empty", "--quiet", "-m", "first");
    assertThat(git.run(repo, "log", "-1", "--format=%an <%ae>|%cn <%ce>"))
        .isEqualTo("Agent Name <agent@example.test>|Agent Name <agent@example.test>\n");
  }

  @Test
  void aHookOrFsmonitorWrittenIntoTheCloneDoesNotRunOnTheHost() throws Exception {
    GitRunner git = new GitRunner(props(null));
    File repo = tmp.resolve("hooked").toFile();
    git.run(tmp.toFile(), "init", "--quiet", repo.getAbsolutePath());
    Path marker = tmp.resolve("ran");
    Path hook = repo.toPath().resolve(".git/hooks/pre-commit");
    Files.writeString(hook, "#!/bin/sh\ntouch " + marker + "-hook\n");
    assertThat(hook.toFile().setExecutable(true)).isTrue();
    Path monitor = tmp.resolve("monitor.sh");
    Files.writeString(monitor, "#!/bin/sh\ntouch " + marker + "-monitor\n");
    assertThat(monitor.toFile().setExecutable(true)).isTrue();
    Files.writeString(
        repo.toPath().resolve(".git/config"),
        "[core]\n\tfsmonitor = " + monitor + "\n",
        java.nio.file.StandardOpenOption.APPEND);
    Files.writeString(repo.toPath().resolve("a.txt"), "x");

    git.run(repo, "add", "a.txt");
    git.run(repo, "status", "--porcelain");
    git.run(repo, "commit", "--quiet", "-m", "first");

    assertThat(git.run(repo, "log", "-1", "--format=%s")).isEqualTo("first\n");
    assertThat(tmp.resolve("ran-hook")).doesNotExist();
    assertThat(tmp.resolve("ran-monitor")).doesNotExist();
  }

  @Test
  void housekeepingAfterAFetchRunsInTheForegroundSoALaterCloneDoesNotRaceIt() {
    GitRunner git = new GitRunner(props(null));
    File repo = tmp.resolve("hk").toFile();
    git.run(tmp.toFile(), "init", "--quiet", repo.getAbsolutePath());
    assertThat(git.run(repo, "config", "--get", "gc.autoDetach")).isEqualTo("false\n");
    assertThat(git.run(repo, "config", "--get", "maintenance.autoDetach")).isEqualTo("false\n");
  }

  @Test
  void run_nonZeroExit_throwsGitExceptionWithStderr() {
    GitRunner git = new GitRunner(props(null));
    assertThatThrownBy(() -> git.run(tmp.toFile(), "rev-parse", "--verify", "HEAD"))
        .isInstanceOf(GitRunner.GitException.class)
        .hasMessageStartingWith("git rev-parse failed (exit 128)")
        .hasMessageContaining("not a git repository");
  }

  @Test
  void test_probeReturnsExitStatus() {
    GitRunner git = new GitRunner(props(null));
    assertThat(git.test(tmp.toFile(), "--version")).isTrue();
    assertThat(git.test(tmp.toFile(), "rev-parse", "--git-dir")).isFalse();
  }

  @Test
  void run_timeout_throws() {
    GitAgentProperties p = props(null);
    p.setGitTimeout(Duration.ofMillis(300));
    GitRunner git = new GitRunner(p);
    assertThatThrownBy(() -> git.run(tmp.toFile(), "-c", "alias.slow=!sleep 5", "slow"))
        .isInstanceOf(GitRunner.GitException.class)
        .hasMessageContaining("timed out after PT0.3S");
  }

  @Test
  void test_timeout_throws() {
    GitAgentProperties p = props(null);
    p.setGitTimeout(Duration.ofMillis(300));
    GitRunner git = new GitRunner(p);
    assertThatThrownBy(() -> git.test(tmp.toFile(), "-c", "alias.slow=!sleep 5", "slow"))
        .isInstanceOf(GitRunner.GitException.class)
        .hasMessageContaining("timed out");
  }

  @Test
  void run_missingWorkDir_wrapsIOException() {
    GitRunner git = new GitRunner(props(null));
    assertThatThrownBy(() -> git.run(tmp.resolve("missing").toFile(), "status"))
        .isInstanceOf(GitRunner.GitException.class)
        .hasMessageStartingWith("git status error:")
        .hasCauseInstanceOf(IOException.class);
  }

  @Test
  void run_interrupted_throwsAndKeepsInterruptFlag() {
    GitRunner git = new GitRunner(props(null));
    Thread.currentThread().interrupt();
    try {
      assertThatThrownBy(() -> git.run(tmp.toFile(), "-c", "alias.slow=!sleep 3", "slow"))
          .isInstanceOf(GitRunner.GitException.class)
          .hasMessageContaining("interrupted")
          .hasCauseInstanceOf(InterruptedException.class);
      assertThat(Thread.currentThread().isInterrupted()).isTrue();
    } finally {
      Thread.interrupted();
    }
  }

  @Test
  void gitException_constructors() {
    RuntimeException cause = new RuntimeException("c");
    assertThat(new GitRunner.GitException("m", cause)).hasMessage("m").hasCause(cause);
    assertThat(new GitRunner.GitException("m")).hasMessage("m").hasNoCause();
  }
}

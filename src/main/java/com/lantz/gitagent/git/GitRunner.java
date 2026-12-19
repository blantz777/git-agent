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
package com.lantz.gitagent.git;

import com.lantz.gitagent.config.GitAgentProperties;
import com.lantz.gitagent.util.ProcessRunner;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Runs git commands as child processes with git-agent's SSH settings and commit identity.
 *
 * <p>Every invocation is non-interactive: {@code GIT_TERMINAL_PROMPT=0} and SSH {@code
 * BatchMode=yes} make a missing credential fail immediately instead of hanging, and each command is
 * killed after {@code git-agent.git-timeout}.
 */
@Component
public class GitRunner {

  private static final Logger log = LoggerFactory.getLogger(GitRunner.class);

  private final GitAgentProperties props;

  /**
   * Creates the runner with the git-agent configuration used to set the SSH key and commit-identity
   * environment variables on every git invocation.
   *
   * @param props git-agent configuration providing the SSH key path and commit name/email
   */
  public GitRunner(GitAgentProperties props) {
    this.props = props;
    String key = props.getSshKey();
    if (key != null && !key.isBlank() && !new File(key).isFile()) {
      log.warn(
          "GitRunner: git-agent.ssh-key {} does not exist — using the default SSH identity", key);
    }
  }

  /**
   * Runs a git command in the given working directory and returns stdout.
   *
   * @param workDir directory in which to run git
   * @param args git subcommand and arguments
   * @return stdout decoded as UTF-8 (not trimmed)
   * @throws GitException if the process exits non-zero, times out, or cannot be run
   */
  public String run(File workDir, String... args) {
    return runRaw(workDir, args).stdoutText();
  }

  /**
   * Runs a git command and returns {@code true} if it exits zero, {@code false} otherwise. Use for
   * probes such as {@code rev-parse --verify}, where a non-zero exit is an answer, not an error.
   *
   * @param workDir directory in which to run git
   * @param args git subcommand and arguments
   * @return whether the command succeeded
   * @throws GitException if the process times out or cannot be run
   */
  public boolean test(File workDir, String... args) {
    ProcessRunner.Result result = execute(workDir, args);
    if (result.timedOut()) {
      throw new GitException("git " + args[0] + " timed out after " + props.getGitTimeout());
    }
    return result.exitCode() == 0;
  }

  private ProcessRunner.Result runRaw(File workDir, String... args) {
    ProcessRunner.Result result = execute(workDir, args);
    if (result.timedOut()) {
      throw new GitException("git " + args[0] + " timed out after " + props.getGitTimeout());
    }
    if (result.exitCode() != 0) {
      String stderr = result.stderr().strip();
      log.warn("GitRunner: exit={} stderr={}", result.exitCode(), stderr);
      throw new GitException(
          "git " + args[0] + " failed (exit " + result.exitCode() + "): " + stderr);
    }
    return result;
  }

  /**
   * Config on every git call. A clone a build has written to is untrusted: a hook in its {@code
   * .git/hooks} or a {@code core.fsmonitor} line in its {@code .git/config} would otherwise run on
   * this host with its privileges (git-agent#32). Housekeeping stays in the foreground.
   */
  static final List<String> SAFE_CONFIG =
      List.of(
          "-c",
          "core.hooksPath=/dev/null",
          "-c",
          "core.fsmonitor=false",
          // A fetch into the cache that starts housekeeping in the background (git 2.29 and later:
          // maintenance, which repacks and removes loose objects) while the next clone hard-links
          // them fails that clone, "failed to create link ... No such file" (the PR-flow canary's
          // first run, git-agent#36). In the foreground it ends inside the fetch, before the lock
          // lets a clone start.
          "-c",
          "gc.autoDetach=false",
          "-c",
          "maintenance.autoDetach=false");

  private ProcessRunner.Result execute(File workDir, String... args) {
    List<String> cmd = new ArrayList<>();
    cmd.add("git");
    cmd.addAll(SAFE_CONFIG);
    cmd.addAll(List.of(args));
    log.debug("GitRunner: dir={} cmd={}", workDir, cmd);
    try {
      return ProcessRunner.run(cmd, workDir, environment(), props.getGitTimeout());
    } catch (IOException e) {
      throw new GitException("git " + args[0] + " error: " + e.getMessage(), e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new GitException("git " + args[0] + " interrupted", e);
    }
  }

  /** Environment added to every git process. Package-private for tests. */
  Map<String, String> environment() {
    Map<String, String> env = new HashMap<>();
    env.put("GIT_SSH_COMMAND", sshCommand(props.getSshKey()));
    env.put("GIT_TERMINAL_PROMPT", "0");
    env.put("GIT_AUTHOR_NAME", props.getCommitName());
    env.put("GIT_AUTHOR_EMAIL", props.getCommitEmail());
    env.put("GIT_COMMITTER_NAME", props.getCommitName());
    env.put("GIT_COMMITTER_EMAIL", props.getCommitEmail());
    return env;
  }

  /**
   * Builds the {@code GIT_SSH_COMMAND} value. The dedicated key is used only when the file exists;
   * otherwise SSH falls back to the default identity and {@code ~/.ssh/config}. {@code
   * StrictHostKeyChecking=accept-new} records a new host key without prompting but still rejects a
   * changed one.
   */
  static String sshCommand(@Nullable String sshKey) {
    StringBuilder sb =
        new StringBuilder("ssh -o BatchMode=yes -o StrictHostKeyChecking=accept-new");
    if (sshKey != null && !sshKey.isBlank() && new File(sshKey).isFile()) {
      sb.append(" -o IdentitiesOnly=yes -i '").append(sshKey.replace("'", "'\\''")).append('\'');
    }
    return sb.toString();
  }

  /** Unchecked exception wrapping a non-zero git exit, timeout, or IO failure. */
  public static class GitException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates the exception with a message describing the git failure.
     *
     * @param message description of the failure (e.g. the non-zero exit code and stderr)
     */
    public GitException(String message) {
      super(message);
    }

    /**
     * Creates the exception with a message and an underlying cause.
     *
     * @param message description of the failure
     * @param cause the underlying exception (e.g. an {@link IOException} or {@code
     *     InterruptedException} from the git process)
     */
    public GitException(String message, Throwable cause) {
      super(message, cause);
    }
  }
}

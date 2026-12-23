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
package net.blantz.gitagent.util;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Runs an external process with a timeout, capturing stdout and stderr.
 *
 * <p>Both streams are redirected to temporary files rather than read through pipes, so a process
 * that writes heavily to one stream can never block on a full pipe buffer while the caller waits on
 * the other, and the timeout applies to the whole run.
 */
public final class ProcessRunner {

  private ProcessRunner() {}

  /**
   * Outcome of a process run.
   *
   * @param exitCode process exit code, or {@code -1} if the process timed out
   * @param stdout raw stdout bytes
   * @param stderr stderr decoded as UTF-8
   * @param timedOut {@code true} if the process was killed for exceeding the timeout
   */
  public record Result(int exitCode, byte[] stdout, String stderr, boolean timedOut) {

    /**
     * Returns stdout decoded as UTF-8.
     *
     * @return stdout text
     */
    public String stdoutText() {
      return new String(stdout, StandardCharsets.UTF_8);
    }

    /**
     * Returns {@code true} if the process finished within the timeout with exit code 0.
     *
     * @return whether the run succeeded
     */
    public boolean succeeded() {
      return !timedOut && exitCode == 0;
    }
  }

  /**
   * Runs {@code command} in {@code workDir} with extra environment variables.
   *
   * @param command the command and its arguments
   * @param workDir directory to run in
   * @param env environment variables added to the inherited environment
   * @param timeout maximum run time; the process is killed if it runs longer
   * @return the process result
   * @throws IOException if the process cannot be started or its output cannot be read
   * @throws InterruptedException if the calling thread is interrupted while waiting
   */
  public static Result run(
      List<String> command, File workDir, Map<String, String> env, Duration timeout)
      throws IOException, InterruptedException {
    File out = File.createTempFile("git-agent-out", ".txt");
    File err = File.createTempFile("git-agent-err", ".txt");
    try {
      ProcessBuilder pb =
          new ProcessBuilder(command)
              .directory(workDir)
              .redirectOutput(out)
              .redirectError(err)
              .redirectInput(ProcessBuilder.Redirect.from(new File("/dev/null")));
      pb.environment().putAll(env);
      Process process = pb.start();
      boolean finished = process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS);
      if (!finished) {
        process.destroyForcibly();
        process.waitFor(10, TimeUnit.SECONDS);
      }
      return new Result(
          finished ? process.exitValue() : -1,
          Files.readAllBytes(out.toPath()),
          Files.readString(err.toPath(), StandardCharsets.UTF_8),
          !finished);
    } finally {
      Files.deleteIfExists(out.toPath());
      Files.deleteIfExists(err.toPath());
    }
  }
}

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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ProcessRunnerTest {

  @TempDir Path tmp;

  @Test
  void run_capturesStdoutStderrAndEnv() throws Exception {
    ProcessRunner.Result r =
        ProcessRunner.run(
            List.of("sh", "-c", "echo out-$FOO; echo err >&2; exit 3"),
            tmp.toFile(),
            Map.of("FOO", "bar"),
            Duration.ofSeconds(30));
    assertThat(r.stdoutText()).isEqualTo("out-bar\n");
    assertThat(r.stderr()).isEqualTo("err\n");
    assertThat(r.exitCode()).isEqualTo(3);
    assertThat(r.timedOut()).isFalse();
    assertThat(r.succeeded()).isFalse();
  }

  @Test
  void run_success() throws Exception {
    ProcessRunner.Result r =
        ProcessRunner.run(List.of("true"), tmp.toFile(), Map.of(), Duration.ofSeconds(30));
    assertThat(r.succeeded()).isTrue();
  }

  @Test
  void run_timeout_killsProcess() throws Exception {
    long start = System.nanoTime();
    ProcessRunner.Result r =
        ProcessRunner.run(List.of("sleep", "5"), tmp.toFile(), Map.of(), Duration.ofMillis(300));
    assertThat(r.timedOut()).isTrue();
    assertThat(r.exitCode()).isEqualTo(-1);
    assertThat(r.succeeded()).isFalse();
    assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(4));
  }

  @Test
  void run_missingWorkDir_throwsIOException() {
    File missing = tmp.resolve("missing").toFile();
    assertThatThrownBy(
            () -> ProcessRunner.run(List.of("true"), missing, Map.of(), Duration.ofSeconds(5)))
        .isInstanceOf(IOException.class);
  }

  @Test
  void succeeded_needsNoTimeoutAndExitZero() {
    byte[] none = new byte[0];
    assertThat(new ProcessRunner.Result(0, none, "", false).succeeded()).isTrue();
    assertThat(new ProcessRunner.Result(0, none, "", true).succeeded()).isFalse();
    assertThat(new ProcessRunner.Result(1, none, "", false).succeeded()).isFalse();
    assertThat(new ProcessRunner.Result(-1, none, "", true).succeeded()).isFalse();
  }

  @Test
  void run_timeout_theProcessIsDeadWhenRunReturns() throws Exception {
    File pidFile = tmp.resolve("pid").toFile();
    ProcessRunner.Result r =
        ProcessRunner.run(
            List.of("sh", "-c", "echo $$ > '" + pidFile + "'; exec sleep 30"),
            tmp.toFile(),
            Map.of(),
            Duration.ofSeconds(1));
    assertThat(r.timedOut()).isTrue();
    long pid = Long.parseLong(java.nio.file.Files.readString(pidFile.toPath()).strip());
    assertThat(ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false)).isFalse();
  }
}

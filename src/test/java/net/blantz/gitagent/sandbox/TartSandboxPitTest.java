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
package net.blantz.gitagent.sandbox;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import net.blantz.gitagent.config.GitAgentProperties;
import net.blantz.gitagent.config.SandboxSettings;
import net.blantz.gitagent.util.ProcessRunner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Edge cases of {@link TartSandbox}: the run's environment, its clean-up, its mounts. */
class TartSandboxPitTest {

  @TempDir Path tmp;

  private Path fakeDir;
  private Path fake;
  private GitAgentProperties props;
  private TartSandbox sandbox;
  private File repo;

  /**
   * A fake {@code tart} of its own: {@code run} records its PATH and PID and the VM's name in its
   * log; with {@code ignorestop} it never ends by itself; {@code --version} is slow with {@code
   * slowversion}.
   */
  private static Path writeFake(Path dir) throws IOException {
    Path cmd = dir.resolve("tart");
    String d = dir.toString();
    Files.writeString(
        cmd,
        "#!/bin/sh\n"
            + "D='"
            + d
            + "'\n"
            + "echo \"$*\" >> \"$D/calls.log\"\n"
            + "case \"$1\" in\n"
            + "  --version) if [ -f \"$D/slowversion\" ]; then sleep 2; fi; echo 2.30.0 ;;\n"
            + "  clone) ;;\n"
            + "  set) ;;\n"
            + "  run) echo \"$PATH\" > \"$D/run-path\"; echo $$ > \"$D/run-pid\"; echo \"vm=$2\"\n"
            + "       if [ -f \"$D/failrun\" ]; then exit 1; fi\n"
            + "       while [ ! -f \"$D/stopped-$2\" ]; do sleep 0.05; done ;;\n"
            + "  stop) if [ ! -f \"$D/ignorestop\" ]; then touch \"$D/stopped-$2\"; fi ;;\n"
            + "  delete) ;;\n"
            + "  exec) if [ \"$3\" = true ]; then if [ -f \"$D/noboot\" ]; then exit 1; fi;"
            + " exit 0; fi\n"
            + "        echo 'built' ;;\n"
            + "esac\n"
            + "exit 0\n");
    if (!cmd.toFile().setExecutable(true)) {
      throw new IOException("can't make " + cmd + " executable");
    }
    return cmd;
  }

  @BeforeEach
  void setUp() throws Exception {
    fakeDir = Files.createDirectories(tmp.resolve("fake"));
    fake = writeFake(fakeDir);
    props = new GitAgentProperties();
    SandboxSettings s = props.getSandbox();
    s.setEnabled(true);
    s.setTart(fake.toString());
    s.setBootTimeout(Duration.ofSeconds(20));
    s.setStopTimeout(Duration.ofSeconds(10));
    sandbox = new TartSandbox(props);
    repo = Files.createDirectories(tmp.resolve("work/repo/tool/run1")).toFile();
    Files.createDirectories(repo.toPath().resolve(".git"));
  }

  private List<String> calls() throws IOException {
    Path log = fakeDir.resolve("calls.log");
    return Files.exists(log) ? Files.readAllLines(log) : List.of();
  }

  private String vm() throws IOException {
    return calls().get(0).split(" ")[2];
  }

  private static List<Path> runLogsMentioning(String vm) throws IOException {
    Path tmpDir = Path.of(System.getProperty("java.io.tmpdir"));
    try (Stream<Path> files = Files.list(tmpDir)) {
      return files
          .filter(p -> p.getFileName().toString().startsWith("git-agent-tart-run"))
          .filter(
              p -> {
                try {
                  return Files.readString(p).contains("vm=" + vm);
                } catch (IOException e) {
                  return false;
                }
              })
          .toList();
    }
  }

  @Test
  void theVmRunsWithTartsFolderFirstOnThePathAndNoEmptyTartCalls() throws Exception {
    ProcessRunner.Result r = sandbox.run(repo, "make", Map.of(), Duration.ofMinutes(1));

    assertThat(r.exitCode()).isZero();
    assertThat(r.stdoutText()).isEqualTo("built\n");
    assertThat(Files.readString(fakeDir.resolve("run-path")))
        .startsWith(fakeDir.toString() + File.pathSeparator);
    // Neither allow-cidrs nor read-only siblings: no firewall or copy call (a bare "tart").
    assertThat(calls()).doesNotContain("").noneMatch(c -> c.contains("sudo -n sh -c"));
    // The run's log file is deleted afterwards.
    assertThat(runLogsMentioning(vm())).isEmpty();
  }

  @Test
  void aVmWhoseProcessEndedIsNotStoppedAndItsLogIsDeleted() throws Exception {
    Files.writeString(fakeDir.resolve("failrun"), "");
    Files.writeString(fakeDir.resolve("noboot"), "");
    ProcessRunner.Result r = sandbox.run(repo, "x", Map.of(), Duration.ofMinutes(1));

    assertThat(r.exitCode()).isEqualTo(-1);
    assertThat(r.stderr()).startsWith("Sandbox: the VM stopped while booting: vm=");
    String vm = vm();
    assertThat(calls()).noneMatch(c -> c.startsWith("stop ")).endsWith("delete " + vm);
    assertThat(runLogsMentioning(vm)).isEmpty();
  }

  @Test
  void aVmThatIgnoresStopIsKilled() throws Exception {
    Files.writeString(fakeDir.resolve("ignorestop"), "");
    props.getSandbox().setStopTimeout(Duration.ofMillis(500));
    sandbox.run(repo, "x", Map.of(), Duration.ofMinutes(1));

    long pid = Long.parseLong(Files.readString(fakeDir.resolve("run-pid")).strip());
    Optional<ProcessHandle> left = ProcessHandle.of(pid).filter(ProcessHandle::isAlive);
    left.ifPresent(ProcessHandle::destroyForcibly);
    assertThat(left).isEmpty();
    assertThat(calls()).contains("stop " + vm() + " --timeout 5");
  }

  @Test
  void bootPollingWaitsBetweenTries() throws Exception {
    Files.writeString(fakeDir.resolve("noboot"), "");
    props.getSandbox().setBootTimeout(Duration.ofMillis(1200));
    ProcessRunner.Result r = sandbox.run(repo, "x", Map.of(), Duration.ofMinutes(1));

    assertThat(r.stderr()).startsWith("Sandbox: the VM didn't answer within PT1.2S: vm=");
    String poll = "exec " + vm() + " true";
    long tries = calls().stream().filter(poll::equals).count();
    assertThat(tries).isBetween(1L, 4L);
  }

  @Test
  void aTartThatCannotStartFailsTheRun() {
    props.getSandbox().setTart(tmp.resolve("no-such-tart").toString());
    ProcessRunner.Result r =
        assertThatNoThrow(() -> sandbox.run(repo, "x", Map.of(), Duration.ofMinutes(1)));
    assertThat(r.exitCode()).isEqualTo(-1);
    assertThat(r.stderr()).startsWith("Sandbox: ").contains("no-such-tart");
    assertThat(r.timedOut()).isFalse();
  }

  private interface Call {
    ProcessRunner.Result get() throws Exception;
  }

  private static ProcessRunner.Result assertThatNoThrow(Call call) {
    try {
      return call.get();
    } catch (Exception e) {
      throw new AssertionError(e);
    }
  }

  @Test
  void interruptedVersionCheckIsNotAvailableAndKeepsTheInterrupt() throws Exception {
    Files.writeString(fakeDir.resolve("slowversion"), "");
    Thread.currentThread().interrupt();
    boolean available;
    try {
      available = sandbox.tartAvailable();
    } finally {
      assertThat(Thread.interrupted()).isTrue();
    }
    assertThat(available).isFalse();
  }

  @Test
  void execCommandWithoutAUserRunsAsTheDefault() {
    props.getSandbox().setUser(null);
    assertThat(sandbox.execCommand("vm", "s")).containsExactly("exec", "vm", "sh", "-c", "s");
  }

  @Test
  void aRepoInsideAnotherRepoIsItsOwnRoot() throws Exception {
    File inner = Files.createDirectories(repo.toPath().resolve("nested")).toFile();
    Files.createDirectories(inner.toPath().resolve(".git"));
    assertThat(TartSandbox.mountRoot(inner)).isEqualTo(inner);
  }

  @Test
  void includedSiblingsAreListedOnceInOrder() throws Exception {
    Files.writeString(
        repo.toPath().resolve("settings.gradle"),
        "includeBuild '../build-logic'\nincludeBuild('../other')\nincludeBuild '../build-logic'\n");
    Files.writeString(repo.toPath().resolve("settings.gradle.kts"), "includeBuild(\"../other\")\n");
    assertThat(TartSandbox.includedSiblings(repo)).containsExactly("build-logic", "other");
  }

  @Test
  void aSiblingNamedWorkDoesNotReplaceTheRoot() throws Exception {
    Files.writeString(
        repo.toPath().resolve("settings.gradle"),
        "includeBuild '../work'\nincludeBuild '../gradle-props'\n");
    Files.createDirectories(repo.toPath().resolveSibling("work"));
    Path gp = Files.createDirectories(repo.toPath().resolveSibling("gradle-props"));
    Files.writeString(gp.resolve("gradle.properties"), "x=1\n");
    Map<String, File> mounts = sandbox.mounts(repo);
    assertThat(mounts).containsOnlyKeys("work").containsEntry("work", repo);
  }

  @Test
  void noGradlePropertiesDirSharesNone() {
    props.getSandbox().setGradlePropertiesDir(null);
    assertThat(sandbox.mounts(repo)).containsOnlyKeys("work");
  }

  // ── log lines: durations, warnings ──────────────────────────────────────────

  private final ch.qos.logback.classic.Logger sandboxLog =
      (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(TartSandbox.class);
  private final ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>
      appender = new ch.qos.logback.core.read.ListAppender<>();

  @org.junit.jupiter.api.BeforeEach
  void attachAppender() {
    appender.start();
    sandboxLog.addAppender(appender);
  }

  @org.junit.jupiter.api.AfterEach
  void detachAppender() {
    sandboxLog.detachAppender(appender);
  }

  private List<String> logged() {
    return appender.list.stream().map(e -> e.getLevel() + " " + e.getFormattedMessage()).toList();
  }

  private void patchFake(String from, String to) throws IOException {
    String script = Files.readString(fake);
    assertThat(script).contains(from);
    Files.writeString(fake, script.replace(from, to));
  }

  @Test
  void theRunLogsCloneBootAndBuildTimesInMilliseconds() throws Exception {
    sandbox.run(repo, "make", Map.of(), Duration.ofMinutes(1));
    java.util.regex.Pattern timing =
        java.util.regex.Pattern.compile("clone (\\d+) ms, boot (\\d+) ms, build (\\d+) ms, exit 0");
    String line = logged().stream().filter(l -> timing.matcher(l).find()).findFirst().orElseThrow();
    java.util.regex.Matcher m = timing.matcher(line);
    assertThat(m.find()).isTrue();
    for (int i = 1; i <= 3; i++) {
      // A real run of the fake takes well under a minute; a wrong unit or sign is far off.
      assertThat(Long.parseLong(m.group(i))).isBetween(0L, 60_000L);
    }
  }

  @Test
  void aBlankGradlePropertiesDirIsNotWarnedAbout() {
    props.getSandbox().setGradlePropertiesDir("  ");
    assertThat(sandbox.mounts(repo)).containsOnlyKeys("work");
    assertThat(logged()).noneMatch(l -> l.contains("no gradle.properties"));
    props.getSandbox().setGradlePropertiesDir(tmp.resolve("no-such-dir").toString());
    assertThat(sandbox.mounts(repo)).containsOnlyKeys("work");
    assertThat(logged()).anyMatch(l -> l.startsWith("WARN") && l.contains("no gradle.properties"));
  }

  @Test
  void aMissingSettingsFileIsSkippedWithoutAWarning() throws Exception {
    Files.writeString(repo.toPath().resolve("settings.gradle"), "includeBuild '../a'\n");
    assertThat(TartSandbox.includedSiblings(repo)).containsExactly("a");
    assertThat(logged()).noneMatch(l -> l.contains("can't read"));
  }

  @Test
  void aFolderCalledPackageJsonIsNotAWorkspaceRoot() throws Exception {
    File parent = Files.createDirectories(tmp.resolve("ws/app/run")).toFile();
    Files.createDirectories(parent.getParentFile().toPath().resolve("package.json"));
    assertThat(TartSandbox.mountRoot(parent)).isEqualTo(parent);
    Files.delete(parent.getParentFile().toPath().resolve("package.json"));
    Files.writeString(
        parent.getParentFile().toPath().resolve("package.json"), "{\"workspaces\":[]}");
    assertThat(TartSandbox.mountRoot(parent)).isEqualTo(parent.getParentFile());
  }

  @Test
  void aVmThatCannotBeDeletedIsWarnedAboutAndOneThatCanIsNot() throws Exception {
    patchFake(
        "delete) ;;", "delete) if [ -f \"$D/faildelete\" ]; then echo busy >&2; exit 1; fi ;;");
    sandbox.run(repo, "make", Map.of(), Duration.ofMinutes(1));
    assertThat(logged()).noneMatch(l -> l.contains("could not delete"));
    Files.writeString(fakeDir.resolve("faildelete"), "");
    sandbox.run(repo, "make", Map.of(), Duration.ofMinutes(1));
    assertThat(logged())
        .anyMatch(
            l -> l.startsWith("WARN") && l.contains("could not delete") && l.contains("busy"));
  }

  @Test
  void anInterruptDuringCleanUpIsPassedOn() throws Exception {
    patchFake(
        "stop) if [ ! -f \"$D/ignorestop\" ]; then touch \"$D/stopped-$2\"; fi ;;",
        "stop) touch \"$D/stopped-$2\"; touch \"$D/stop-started\"; sleep 3 ;;");
    java.util.concurrent.atomic.AtomicReference<Thread> worker =
        new java.util.concurrent.atomic.AtomicReference<>();
    java.util.concurrent.ExecutorService pool =
        java.util.concurrent.Executors.newSingleThreadExecutor();
    try {
      java.util.concurrent.Future<Boolean> flag =
          pool.submit(
              () -> {
                worker.set(Thread.currentThread());
                sandbox.run(repo, "make", Map.of(), Duration.ofMinutes(1));
                return Thread.currentThread().isInterrupted();
              });
      for (int i = 0; i < 600 && !Files.exists(fakeDir.resolve("stop-started")); i++) {
        Thread.sleep(50);
      }
      assertThat(fakeDir.resolve("stop-started")).exists();
      worker.get().interrupt();
      assertThat(flag.get(30, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
      assertThat(logged()).anyMatch(l -> l.contains("interrupted cleaning up"));
    } finally {
      pool.shutdownNow();
    }
  }
}

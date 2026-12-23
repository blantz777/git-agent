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
package net.blantz.gitagent.status;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import net.blantz.gitagent.config.GitAgentProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;

class DiskPrunerTest {

  private static final Instant NOW = Instant.parse("2026-11-21T12:00:00Z");

  @TempDir Path tmp;
  private final GitAgentProperties props = new GitAgentProperties();
  private final ToolRunTracker tracker = mock(ToolRunTracker.class);
  private Path runs;
  private Path work;
  private Path outside;
  private DiskPruner pruner;

  @BeforeEach
  void setUp() throws IOException {
    runs = tmp.resolve("runs");
    work = tmp.resolve("workspace/work");
    outside = Files.createDirectories(tmp.resolve("outside"));
    Files.writeString(outside.resolve("keep.txt"), "mine");
    props.setWorkspace(tmp.resolve("workspace").toString());
    props.getPrune().setRunsDir(runs.toString());
    when(tracker.inFlight()).thenReturn(List.of());
    pruner = new DiskPruner(props, tracker, Clock.fixed(NOW, ZoneOffset.UTC));
  }

  private Path app(String run, String app) throws IOException {
    Path dir = Files.createDirectories(runs.resolve("apps").resolve(run).resolve(app));
    Files.createDirectories(dir.resolve("node_modules/x"));
    Files.writeString(dir.resolve("node_modules/x/index.js"), "x");
    return dir;
  }

  private Path clone(String label, Duration age) throws IOException {
    Path dir = Files.createDirectories(work.resolve(label));
    Files.writeString(dir.resolve("README.md"), "r");
    Files.setLastModifiedTime(dir, FileTime.from(NOW.minus(age)));
    return dir;
  }

  private static ToolRun running(Instant started) {
    return new ToolRun(1, "create_app", "", Map.of(), started, null, 0, "running", "", null, 0);
  }

  @Test
  void theNewestRunsAreKept() throws IOException {
    for (String run : List.of("run1", "run9", "run32", "queue40", "run41", "queue54")) {
      app(run, "vet-api");
    }
    app("run9", "budget-api");
    app("run32", "budget-api");
    Path link = runs.resolve("apps/run9/vet-api/linked");
    Files.createSymbolicLink(link, outside);
    Files.writeString(runs.resolve("apps/run1/.DS_Store"), "");
    Files.writeString(runs.resolve("apps/notes.txt"), "n");

    assertThat(pruner.pruneRuns()).isEqualTo(3);

    assertThat(runs.resolve("apps/run1")).doesNotExist();
    assertThat(runs.resolve("apps/run9")).doesNotExist();
    assertThat(runs.resolve("apps/run32")).doesNotExist();
    assertThat(runs.resolve("apps/queue40/vet-api")).exists();
    assertThat(runs.resolve("apps/run41/vet-api")).exists();
    assertThat(runs.resolve("apps/queue54/vet-api")).exists();
    assertThat(runs.resolve("apps/notes.txt")).exists();
    assertThat(outside.resolve("keep.txt")).hasContent("mine");
  }

  @Test
  void runsWithoutANumberGoByTime() throws IOException {
    props.getPrune().setKeepRuns(1);
    app("first", "vet-api");
    Path newer = app("second", "vet-api");
    Files.setLastModifiedTime(runs.resolve("apps/first"), FileTime.from(NOW.minusSeconds(60)));
    Files.setLastModifiedTime(runs.resolve("apps/second"), FileTime.from(NOW));

    assertThat(pruner.pruneRuns()).isEqualTo(1);

    assertThat(newer).exists();
    assertThat(runs.resolve("apps/first")).doesNotExist();
  }

  @Test
  void keepRunsBelowOneStillKeepsOne() throws IOException {
    props.getPrune().setKeepRuns(0);
    app("run1", "a");
    app("run2", "a");
    assertThat(pruner.pruneRuns()).isEqualTo(1);
    assertThat(runs.resolve("apps/run2/a")).exists();
  }

  @Test
  void noRunsFolderNothingToDo() {
    assertThat(pruner.pruneRuns()).isZero();
    props.getPrune().setRunsDir(" ");
    assertThat(pruner.pruneRuns()).isZero();
    props.getPrune().setRunsDir(null);
    assertThat(pruner.pruneRuns()).isZero();
  }

  @Test
  void oldClonesGoNewOnesAndLinkedTargetsStay() throws IOException {
    Path old = clone("spock/fix-issue/20261101-1", Duration.ofDays(8));
    Path recent = clone("spock/review-file/20261120-1", Duration.ofDays(1));
    Path lonely = clone("mcpsample/revise-pr/20261101-2", Duration.ofDays(30));
    Path link = work.resolve("spock/fix-issue/build-logic");
    Files.createSymbolicLink(link, outside);
    Files.getFileAttributeView(
            link, java.nio.file.attribute.BasicFileAttributeView.class, LinkOption.NOFOLLOW_LINKS)
        .setTimes(
            FileTime.from(NOW.minus(Duration.ofDays(9))),
            null,
            null); // follows the link: the target is new, the link is not

    int removed = pruner.pruneWork();

    assertThat(removed).isEqualTo(3);
    assertThat(link).doesNotExist();
    assertThat(old).doesNotExist();
    assertThat(lonely).doesNotExist();
    assertThat(work.resolve("mcpsample/revise-pr")).doesNotExist();
    assertThat(recent).exists();
    assertThat(outside.resolve("keep.txt")).hasContent("mine");
  }

  @Test
  void aCloneARunInProgressCouldUseStays() throws IOException {
    Path old = clone("spock/create-app/20261101-1", Duration.ofDays(10));
    when(tracker.inFlight()).thenReturn(List.of(running(NOW.minus(Duration.ofDays(11)))));

    assertThat(pruner.pruneWork()).isZero();
    assertThat(old).exists();

    when(tracker.inFlight()).thenReturn(List.of(running(NOW.minus(Duration.ofDays(1)))));
    assertThat(pruner.pruneWork()).isEqualTo(1);
    assertThat(old).doesNotExist();
  }

  @Test
  void pruneDoesBothUnlessOff() throws IOException {
    app("run1", "a");
    app("run2", "a");
    app("run3", "a");
    app("run4", "a");
    Path old = clone("spock/fix-issue/1", Duration.ofDays(8));

    props.getPrune().setEnabled(false);
    pruner.prune();
    assertThat(runs.resolve("apps/run1")).exists();
    assertThat(old).exists();

    props.getPrune().setEnabled(true);
    pruner.prune();
    assertThat(runs.resolve("apps/run1")).doesNotExist();
    assertThat(old).doesNotExist();
  }

  @Test
  void aKeptRunLeftEmptyOrWithOnlyFindersFileGoes() throws IOException {
    Files.createDirectories(runs.resolve("apps/run7"));
    Files.writeString(Files.createDirectories(runs.resolve("apps/run8")).resolve(".DS_Store"), "");
    app("run9", "vet-api");
    Files.writeString(runs.resolve("apps/run9/.DS_Store"), "");

    assertThat(pruner.pruneRuns()).isZero();

    assertThat(runs.resolve("apps/run7")).doesNotExist();
    assertThat(runs.resolve("apps/run8")).doesNotExist();
    assertThat(runs.resolve("apps/run9/vet-api")).exists();
  }

  @Test
  void theRootItselfIsNotDeleted() throws IOException {
    Files.createDirectories(work);
    Files.writeString(work.resolve("f.txt"), "f");
    assertThat(DiskPruner.delete(work, work.toAbsolutePath().normalize())).isFalse();
    assertThat(work.resolve("f.txt")).exists();
  }

  @Test
  void nothingOutsideTheRootIsDeleted() {
    assertThat(DiskPruner.delete(outside, work)).isFalse();
    assertThat(DiskPruner.delete(work.resolve("../../outside"), work)).isFalse();
    assertThat(DiskPruner.delete(work, work.toAbsolutePath().normalize())).isFalse();
    assertThat(outside.resolve("keep.txt")).exists();
  }

  @Test
  void whatCantBeReadOrRemovedIsLeft() throws IOException {
    Path locked = clone("spock/fix-issue/1", Duration.ofDays(8));
    Path tool = work.resolve("spock/fix-issue");
    Files.setPosixFilePermissions(tool, PosixFilePermissions.fromString("r-xr-xr-x"));
    try {
      assertThat(pruner.pruneWork()).isZero();
      assertThat(locked).exists();
    } finally {
      Files.setPosixFilePermissions(tool, PosixFilePermissions.fromString("rwxr-xr-x"));
    }
    Path repo = work.resolve("spock");
    Files.setPosixFilePermissions(repo, PosixFilePermissions.fromString("-wx------"));
    try {
      assertThat(pruner.pruneWork()).isZero();
    } finally {
      Files.setPosixFilePermissions(repo, PosixFilePermissions.fromString("rwxr-xr-x"));
    }
  }

  @Test
  void runNumbersAndUnreadableTimes() {
    assertThat(DiskPruner.runNumber(Path.of("queue54"))).isEqualTo(54);
    assertThat(DiskPruner.runNumber(Path.of("clean"))).isEqualTo(-1);
    assertThat(pruner.modified(tmp.resolve("gone"))).isEqualTo(NOW);
  }

  @Test
  void theSpringConstructorUsesTheSystemClock() {
    assertThat(new DiskPruner(props, tracker).modified(tmp.resolve("gone")))
        .isAfter(Instant.parse("2026-01-01T00:00:00Z"));
  }

  @Test
  void aRunThatCantBeRemovedIsNotCountedAndStays() throws IOException {
    props.getPrune().setKeepRuns(1);
    Path stuck = app("run1", "a").resolve("node_modules/x");
    app("run2", "a");
    Files.setPosixFilePermissions(stuck, PosixFilePermissions.fromString("r-xr-xr-x"));
    try {
      assertThat(pruner.pruneRuns()).isZero();
      assertThat(stuck.resolve("index.js")).exists();
    } finally {
      Files.setPosixFilePermissions(stuck, PosixFilePermissions.fromString("rwxr-xr-x"));
    }
    assertThat(pruner.pruneRuns()).isEqualTo(1);
  }

  @Test
  void aRunNewerThanTheCutoffDoesNotMoveTheCutoff() throws IOException {
    Path middle = clone("spock/fix-issue/20261118-1", Duration.ofDays(3));
    Path old = clone("spock/fix-issue/20261101-1", Duration.ofDays(10));
    when(tracker.inFlight()).thenReturn(List.of(running(NOW.minus(Duration.ofDays(1)))));

    assertThat(pruner.pruneWork()).isEqualTo(1);

    assertThat(middle).exists();
    assertThat(old).doesNotExist();
  }

  @Test
  void aFolderThatIsNotThereIsNoWarning() {
    Logger logger = (Logger) LoggerFactory.getLogger(DiskPruner.class);
    ListAppender<ILoggingEvent> appender = new ListAppender<>();
    appender.start();
    logger.addAppender(appender);
    try {
      assertThat(pruner.pruneRuns()).isZero();
      assertThat(pruner.pruneWork()).isZero();
    } finally {
      logger.detachAppender(appender);
    }
    assertThat(appender.list).noneMatch(e -> e.getLevel() == Level.WARN);
  }
}

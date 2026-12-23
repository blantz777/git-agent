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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import net.blantz.gitagent.config.GitAgentProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ToolRunTrackerTest {

  /** Clock that only moves when told to. */
  static final class StepClock extends Clock {
    volatile Instant now = Instant.parse("2026-10-28T12:00:00Z");

    void advance(Duration d) {
      now = now.plus(d);
    }

    @Override
    public ZoneId getZone() {
      return ZoneId.of("UTC");
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return now;
    }
  }

  final StepClock clock = new StepClock();
  final ToolRunTracker tracker = new ToolRunTracker(clock);

  private static ObjectNode args(String... kv) {
    ObjectNode n = JsonNodeFactory.instance.objectNode();
    for (int i = 0; i < kv.length; i += 2) {
      n.put(kv[i], kv[i + 1]);
    }
    return n;
  }

  @Test
  void track_success_recordsRunWithHeadlineAndBranch() throws Exception {
    String report =
        "\n## Fix applied\n\n**Branch:** `git-agent/fix-issue/main/20261028-120000-ab12`.\n";
    String out =
        tracker.track(
            "fix_issue",
            args("ref", "demo:main:A.java", "description", "it  breaks\non null"),
            () -> {
              clock.advance(Duration.ofSeconds(90));
              return report;
            });

    assertThat(out).isSameAs(report);
    assertThat(tracker.inFlight()).isEmpty();
    assertThat(tracker.recent()).hasSize(1);
    ToolRun r = tracker.recent().get(0);
    assertThat(r.id()).isEqualTo(1);
    assertThat(r.tool()).isEqualTo("fix_issue");
    assertThat(r.args()).isEqualTo("ref=demo:main:A.java · description=it breaks on null");
    assertThat(r.outcome()).isEqualTo(ToolRun.OK);
    assertThat(r.durationMs()).isEqualTo(90_000);
    assertThat(r.finished()).isEqualTo(r.started().plusSeconds(90));
    assertThat(r.detail()).isEqualTo("Fix applied");
    assertThat(r.branch()).isEqualTo("git-agent/fix-issue/main/20261028-120000-ab12");
  }

  @Test
  void track_failure_recordsErrorAndRethrows() {
    IllegalArgumentException boom = new IllegalArgumentException("File not found in branch: X");
    assertThatThrownBy(
            () ->
                tracker.track(
                    "review_file",
                    args("ref", "r"),
                    () -> {
                      throw boom;
                    }))
        .isSameAs(boom);
    ToolRun r = tracker.recent().get(0);
    assertThat(r.outcome()).isEqualTo(ToolRun.ERROR);
    assertThat(r.detail()).isEqualTo("IllegalArgumentException: File not found in branch: X");
    assertThat(r.branch()).isNull();
    assertThat(tracker.inFlight()).isEmpty();
  }

  @Test
  void track_failureWithoutMessage_classNameOnly() {
    assertThatThrownBy(
        () ->
            tracker.track(
                "t",
                null,
                () -> {
                  throw new IllegalStateException();
                }));
    assertThatThrownBy(
        () ->
            tracker.track(
                "t",
                null,
                () -> {
                  throw new IllegalStateException("  ");
                }));
    assertThat(tracker.recent())
        .extracting(ToolRun::detail)
        .containsExactly("IllegalStateException", "IllegalStateException");
    assertThat(tracker.recent()).extracting(ToolRun::args).containsOnly("");
  }

  @Test
  void inFlight_showsRunningCallsOldestFirstWithElapsed() throws Exception {
    CountDownLatch firstStarted = new CountDownLatch(1);
    CountDownLatch secondStarted = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    ExecutorService pool = Executors.newFixedThreadPool(2);
    try {
      Future<String> first =
          pool.submit(
              () ->
                  tracker.track(
                      "deep_code_review",
                      args("ref", "a"),
                      () -> {
                        firstStarted.countDown();
                        release.await();
                        return "done";
                      }));
      assertThat(firstStarted.await(5, TimeUnit.SECONDS)).isTrue();
      clock.advance(Duration.ofMinutes(2));
      Future<String> second =
          pool.submit(
              () ->
                  tracker.track(
                      "create_app",
                      args("baseName", "b"),
                      () -> {
                        secondStarted.countDown();
                        release.await();
                        return "done";
                      }));
      assertThat(secondStarted.await(5, TimeUnit.SECONDS)).isTrue();
      clock.advance(Duration.ofSeconds(30));

      assertThat(tracker.inFlight())
          .extracting(ToolRun::tool, ToolRun::durationMs, ToolRun::outcome)
          .containsExactly(
              org.assertj.core.groups.Tuple.tuple("deep_code_review", 150_000L, ToolRun.RUNNING),
              org.assertj.core.groups.Tuple.tuple("create_app", 30_000L, ToolRun.RUNNING));
      assertThat(tracker.recent()).isEmpty();

      release.countDown();
      assertThat(first.get(5, TimeUnit.SECONDS)).isEqualTo("done");
      assertThat(second.get(5, TimeUnit.SECONDS)).isEqualTo("done");
      assertThat(tracker.inFlight()).isEmpty();
      assertThat(tracker.recent()).hasSize(2);
    } finally {
      pool.shutdownNow();
    }
  }

  @Test
  void recent_newestFirst_cappedAtHistory() throws Exception {
    for (int i = 1; i <= ToolRunTracker.HISTORY + 5; i++) {
      String n = String.valueOf(i);
      tracker.track("t", args("n", n), () -> "run " + n);
    }
    assertThat(tracker.recent()).hasSize(ToolRunTracker.HISTORY);
    assertThat(tracker.recent().get(0).detail()).isEqualTo("run " + (ToolRunTracker.HISTORY + 5));
    assertThat(tracker.recent().get(ToolRunTracker.HISTORY - 1).detail()).isEqualTo("run 6");
  }

  @Test
  void summarise_nonTextValuesAndLongValuesCut() {
    ObjectNode a = JsonNodeFactory.instance.objectNode();
    a.put("n", 3);
    a.put("long", "x".repeat(500));
    String s = ToolRunTracker.summarise(a);
    assertThat(s).startsWith("n=3 · long=xxx").endsWith("…");
    assertThat(s.length()).isEqualTo("n=3 · long=".length() + ToolRunTracker.MAX_TEXT);
    assertThat(ToolRunTracker.summarise(null)).isEmpty();
  }

  @Test
  void fullArgs_keepsValuesWholeUpToTheLimit() throws Exception {
    ObjectNode a = JsonNodeFactory.instance.objectNode();
    a.put("description", "line one\n  line two " + "y".repeat(500));
    a.putArray("files").add("a.java");
    a.put("huge", "z".repeat(ToolRunTracker.MAX_FULL_TEXT + 10));
    var full = ToolRunTracker.fullArgs(a);
    assertThat(full).containsOnlyKeys("description", "files", "huge");
    assertThat(full.get("description")).isEqualTo("line one\n  line two " + "y".repeat(500));
    assertThat(full.get("files")).contains("\"a.java\"");
    assertThat(full.get("huge"))
        .startsWith("z".repeat(ToolRunTracker.MAX_FULL_TEXT))
        .endsWith("(cut at " + ToolRunTracker.MAX_FULL_TEXT + " characters)");
    assertThat(ToolRunTracker.fullArgs(null)).isEmpty();

    tracker.track("t", a, () -> "done");
    assertThat(tracker.recent().get(0).fullArgs()).isEqualTo(full);
  }

  @Test
  void argumentsAtTheirLimitsAreKeptWhole_arraysAsJson() {
    ObjectNode a = JsonNodeFactory.instance.objectNode();
    a.putArray("files").add("a.java");
    a.put("exact", "x".repeat(ToolRunTracker.MAX_TEXT));
    assertThat(ToolRunTracker.summarise(a))
        .isEqualTo("files=[\"a.java\"] · exact=" + "x".repeat(ToolRunTracker.MAX_TEXT));
    ObjectNode b = JsonNodeFactory.instance.objectNode();
    b.put("exact", "z".repeat(ToolRunTracker.MAX_FULL_TEXT));
    assertThat(ToolRunTracker.fullArgs(b).get("exact"))
        .isEqualTo("z".repeat(ToolRunTracker.MAX_FULL_TEXT));
  }

  @Test
  void headline_cases() {
    assertThat(ToolRunTracker.headline(null)).isEqualTo("(empty report)");
    assertThat(ToolRunTracker.headline(" \n\n## \n")).isEqualTo("(empty report)");
    assertThat(ToolRunTracker.headline("No changes — identical.\nmore"))
        .isEqualTo("No changes — identical.");
    assertThat(ToolRunTracker.headline("# **Review** of A.java")).isEqualTo("Review of A.java");
  }

  @Test
  void proposalBranch_cases() {
    assertThat(ToolRunTracker.proposalBranch(null)).isNull();
    assertThat(ToolRunTracker.proposalBranch("read-only review, no branch")).isNull();
    assertThat(ToolRunTracker.proposalBranch("pushed git-agent/add-unit-tests/dev/1-x."))
        .isEqualTo("git-agent/add-unit-tests/dev/1-x");
  }

  /** Waits up to five seconds for {@code condition}. */
  private static void await(BooleanSupplier condition) throws InterruptedException {
    long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    while (!condition.getAsBoolean()) {
      assertThat(System.nanoTime()).as("timed out").isLessThan(end);
      Thread.sleep(5);
    }
  }

  @Test
  void lane_queuesRunsBeyondItsSlots() throws Exception {
    ToolRunTracker t =
        new ToolRunTracker(
            clock, List.of(new RunLane("apps", 1, List.of("create_app", "enhance_app"))));
    CountDownLatch firstRunning = new CountDownLatch(1);
    CountDownLatch releaseFirst = new CountDownLatch(1);
    try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
      Future<String> first =
          pool.submit(
              () ->
                  t.track(
                      "create_app",
                      args("description", "a"),
                      () -> {
                        firstRunning.countDown();
                        releaseFirst.await();
                        return "## A";
                      }));
      firstRunning.await();
      Future<String> second =
          pool.submit(() -> t.track("enhance_app", args("name", "b"), () -> "## B"));
      await(() -> t.queued().size() == 1);
      // A tool in no lane doesn't wait.
      assertThat(t.track("review_file", null, () -> "## R")).isEqualTo("## R");
      clock.advance(Duration.ofMinutes(5));
      ToolRun waiting = t.queued().get(0);
      assertThat(waiting.tool()).isEqualTo("enhance_app");
      assertThat(waiting.outcome()).isEqualTo(ToolRun.QUEUED);
      assertThat(waiting.durationMs()).isEqualTo(300_000);
      assertThat(t.inFlight()).extracting(ToolRun::tool).containsExactly("create_app");
      assertThat(t.lanes())
          .containsExactly(
              new ToolRunTracker.LaneStatus("apps", 1, List.of("create_app", "enhance_app"), 1, 1));
      releaseFirst.countDown();
      assertThat(second.get(5, TimeUnit.SECONDS)).isEqualTo("## B");
      assertThat(first.get(5, TimeUnit.SECONDS)).isEqualTo("## A");
    }
    assertThat(t.queued()).isEmpty();
    ToolRun b = t.recent().get(0);
    assertThat(b.tool()).isEqualTo("enhance_app");
    assertThat(b.waitedMs()).isEqualTo(300_000);
    assertThat(b.started()).isEqualTo(clock.instant());
    assertThat(t.lanes().get(0).running()).isZero();
  }

  @Test
  void lane_waitingIsAGauge() {
    io.micrometer.core.instrument.simple.SimpleMeterRegistry registry =
        new io.micrometer.core.instrument.simple.SimpleMeterRegistry();
    io.micrometer.core.instrument.Metrics.addRegistry(registry);
    try {
      ToolRunTracker t =
          new ToolRunTracker(clock, List.of(new RunLane("gauged", 1, List.of("create_app"))));
      assertThat(registry.find("gitagent.lane.waiting").tag("lane", "gauged").gauge().value())
          .isZero();
      assertThat(t.lanes().get(0).waiting()).isZero();
    } finally {
      io.micrometer.core.instrument.Metrics.removeRegistry(registry);
    }
  }

  @Test
  void lane_interruptedWhileQueued_recordsAnErrorAndKeepsItsSlots() throws Exception {
    ToolRunTracker t =
        new ToolRunTracker(clock, List.of(new RunLane("apps", 1, List.of("create_app"))));
    CountDownLatch firstRunning = new CountDownLatch(1);
    CountDownLatch releaseFirst = new CountDownLatch(1);
    try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
      Future<String> first =
          pool.submit(
              () ->
                  t.track(
                      "create_app",
                      null,
                      () -> {
                        firstRunning.countDown();
                        releaseFirst.await();
                        return "## A";
                      }));
      firstRunning.await();
      Future<String> second = pool.submit(() -> t.track("create_app", null, () -> "## B"));
      await(() -> t.queued().size() == 1);
      second.cancel(true);
      await(() -> t.queued().isEmpty() && !t.recent().isEmpty());
      assertThat(t.recent().get(0).outcome()).isEqualTo(ToolRun.ERROR);
      assertThat(t.recent().get(0).detail()).startsWith("InterruptedException");
      releaseFirst.countDown();
      first.get(5, TimeUnit.SECONDS);
    }
    // The cancelled run never held a slot, so the lane is free again.
    assertThat(t.lanes().get(0).running()).isZero();
    assertThat(t.track("create_app", null, () -> "## C")).isEqualTo("## C");
  }

  @Test
  void lanesFromProperties() throws Exception {
    GitAgentProperties props = new GitAgentProperties();
    assertThat(new ToolRunTracker(props).lanes()).isEmpty();
    GitAgentProperties.QueueLane apps = new GitAgentProperties.QueueLane();
    apps.setTools(List.of("create_app"));
    apps.setSlots(2);
    props.getQueue().getLanes().put("apps", apps);
    assertThat(new ToolRunTracker(props).lanes())
        .containsExactly(new ToolRunTracker.LaneStatus("apps", 2, List.of("create_app"), 0, 0));
    assertThat(new GitAgentProperties.QueueLane().getSlots()).isEqualTo(1);
  }

  @Test
  void defaultConstructor_usesSystemClock() throws Exception {
    ToolRunTracker t = new ToolRunTracker();
    Instant before = Instant.now();
    t.track("t", null, () -> "ok");
    assertThat(t.recent().get(0).started()).isBetween(before, Instant.now());
  }

  @Test
  void lane_waitsAreTimedAndCountedPerLaneAndInFlightRunsListByStart() throws Exception {
    // Names of their own: a gauge is made once per name for the JVM, whichever tracker asked.
    String ordered = "ordered-" + System.nanoTime();
    String idle = "idle-" + System.nanoTime();
    SimpleMeterRegistry registry = new SimpleMeterRegistry();
    Metrics.addRegistry(registry);
    try {
      ToolRunTracker t =
          new ToolRunTracker(
              clock,
              List.of(
                  new RunLane(ordered, 1, List.of("create_app", "enhance_app")),
                  new RunLane(idle, 1, List.of("fix_issue"))));
      CountDownLatch firstRunning = new CountDownLatch(1);
      CountDownLatch plainRunning = new CountDownLatch(1);
      CountDownLatch releaseFirst = new CountDownLatch(1);
      CountDownLatch releaseRest = new CountDownLatch(1);
      try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
        Future<String> first =
            pool.submit(
                () ->
                    t.track(
                        "create_app",
                        null,
                        () -> {
                          firstRunning.countDown();
                          releaseFirst.await();
                          return "## A";
                        }));
        firstRunning.await();
        Future<String> second =
            pool.submit(
                () ->
                    t.track(
                        "enhance_app",
                        null,
                        () -> {
                          releaseRest.await();
                          return "## B";
                        }));
        await(() -> t.queued().size() == 1);
        Future<String> plain =
            pool.submit(
                () ->
                    t.track(
                        "review_file",
                        null,
                        () -> {
                          plainRunning.countDown();
                          releaseRest.await();
                          return "## R";
                        }));
        plainRunning.await();

        // One run waits in "ordered", none in "idle": the gauge and the lanes say so.
        assertThat(registry.find("gitagent.lane.waiting").tag("lane", ordered).gauge().value())
            .isEqualTo(1);
        assertThat(registry.find("gitagent.lane.waiting").tag("lane", idle).gauge().value())
            .isZero();
        assertThat(t.lanes()).extracting(ToolRunTracker.LaneStatus::waiting).containsExactly(1, 0);

        clock.advance(Duration.ofMinutes(1));
        releaseFirst.countDown();
        await(() -> t.queued().isEmpty());
        await(() -> t.inFlight().size() == 2);
        // Listed by when they started, not by their numbers: review_file (3) before enhance_app
        // (2).
        assertThat(t.inFlight())
            .extracting(ToolRun::tool)
            .containsExactly("review_file", "enhance_app");
        releaseRest.countDown();
        assertThat(first.get(5, TimeUnit.SECONDS)).isEqualTo("## A");
        assertThat(second.get(5, TimeUnit.SECONDS)).isEqualTo("## B");
        assertThat(plain.get(5, TimeUnit.SECONDS)).isEqualTo("## R");
      }
      var waited =
          registry.find("gitagent.lane.wait").tags("lane", ordered, "tool", "enhance_app").timer();
      assertThat(waited.count()).isEqualTo(1);
      assertThat(waited.totalTime(TimeUnit.SECONDS)).isEqualTo(60);
      assertThat(
              registry
                  .find("gitagent.lane.wait")
                  .tags("lane", ordered, "tool", "create_app")
                  .timer()
                  .count())
          .isEqualTo(1);
      // A tool in no lane waits for nothing and is not timed.
      assertThat(registry.find("gitagent.lane.wait").tag("tool", "review_file").timer()).isNull();
    } finally {
      Metrics.removeRegistry(registry);
    }
  }

  @Test
  void eachRunIsRecordedWhenThereAreRecords(@TempDir Path root) throws Exception {
    ToolRunTracker t = new ToolRunTracker(clock);
    t.setRunRecords(new RunRecords(root, Duration.ofDays(14), clock));
    assertThat(t.track("review_file", args("ref", "r"), () -> "## R")).isEqualTo("## R");
    try (var dirs = Files.list(root)) {
      assertThat(dirs.toList())
          .singleElement()
          .satisfies(d -> assertThat(d.resolve("run.json")).exists());
    }
  }
}

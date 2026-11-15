package com.lantz.gitagent.status;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class ToolRunTrackerTest {

  /** Clock that only moves when told to. */
  static final class StepClock extends Clock {
    Instant now = Instant.parse("2026-10-28T12:00:00Z");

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

  @Test
  void defaultConstructor_usesSystemClock() throws Exception {
    ToolRunTracker t = new ToolRunTracker();
    Instant before = Instant.now();
    t.track("t", null, () -> "ok");
    assertThat(t.recent().get(0).started()).isBetween(before, Instant.now());
  }
}

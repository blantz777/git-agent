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

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;

class RunRecordsTest {

  private static final ObjectMapper M = new ObjectMapper();
  @TempDir Path root;
  private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
  private RunRecords records;

  @BeforeEach
  void setUp() {
    Metrics.addRegistry(registry);
    records =
        new RunRecords(
            root,
            Duration.ofDays(14),
            Clock.fixed(Instant.parse("2026-11-22T12:00:00Z"), ZoneOffset.UTC));
  }

  @AfterEach
  void tearDown() {
    Metrics.removeRegistry(registry);
  }

  private Path only() throws Exception {
    try (var dirs = Files.list(root)) {
      return dirs.filter(Files::isDirectory).findFirst().orElseThrow();
    }
  }

  @Test
  void aRunKeepsItsCallsBuildsReportAndTotals() throws Exception {
    String report =
        records.record(
            7,
            "fix_issue",
            Map.of("ref", "demo:main:A.java"),
            () -> {
              RunRecords.call("qwen", "the prompt", "the answer", 100, 20, 1500, "STOP");
              RunRecords.call(null, null, null, null, null, 5, null);
              RunRecords.build("PASSED", true, "BUILD SUCCESSFUL");
              assertThat(RunRecords.current()).isPresent();
              // Work on another thread records into the same run.
              CompletableFuture.supplyAsync(
                      RunRecords.carry(
                          () -> {
                            RunRecords.call("critic", "p", "a", 1, 1, 1, "STOP");
                            return 0;
                          }))
                  .get();
              return "## Fixed it\n\nProposal branch: `git-agent/fix-issue/main/1`";
            });
    assertThat(report).startsWith("## Fixed it");
    assertThat(RunRecords.current()).isEmpty();
    Path dir = only();
    assertThat(dir.getFileName().toString()).endsWith("-fix_issue-7");
    JsonNode run = M.readTree(dir.resolve("run.json").toFile());
    assertThat(run.path("outcome").asText()).isEqualTo("ok");
    assertThat(run.path("branch").asText()).isEqualTo("git-agent/fix-issue/main/1");
    assertThat(run.path("headline").asText()).isEqualTo("Fixed it");
    assertThat(run.path("args").path("ref").asText()).isEqualTo("demo:main:A.java");
    assertThat(run.path("totals").path("model_calls").asInt()).isEqualTo(3);
    assertThat(run.path("totals").path("prompt_tokens").asInt()).isEqualTo(101);
    assertThat(run.path("totals").path("answer_tokens").asInt()).isEqualTo(21);
    assertThat(run.path("totals").path("model_millis").asInt()).isEqualTo(1506);
    assertThat(run.path("totals").path("builds").asInt()).isEqualTo(1);
    assertThat(Files.readString(dir.resolve("001-qwen.prompt.txt"))).isEqualTo("the prompt");
    assertThat(Files.readString(dir.resolve("001-qwen.answer.txt"))).isEqualTo("the answer");
    assertThat(Files.readString(dir.resolve("002-unknown.answer.txt"))).isEmpty();
    assertThat(Files.readString(dir.resolve("calls.jsonl")).lines()).hasSize(3);
    assertThat(Files.readString(dir.resolve("build-001.txt")))
        .startsWith("status: PASSED (check stage)");
    assertThat(Files.readString(dir.resolve("report.md"))).startsWith("## Fixed it");
    assertThat(registry.counter("gitagent.runs", "tool", "fix_issue", "outcome", "ok").count())
        .isEqualTo(1);
    assertThat(registry.counter("gitagent.tokens", "model", "qwen", "kind", "prompt").count())
        .isEqualTo(100);
    assertThat(registry.counter("gitagent.tokens", "model", "qwen", "kind", "completion").count())
        .isEqualTo(20);
    assertThat(registry.timer("gitagent.run.seconds", "tool", "fix_issue").count()).isEqualTo(1);
    assertThat(Files.readString(dir.resolve("calls.jsonl")).lines().toList())
        .startsWith(
            "{\"n\":1,\"model\":\"qwen\",\"millis\":1500,\"finish_reason\":\"STOP\","
                + "\"prompt_file\":\"001-qwen.prompt.txt\",\"answer_file\":\"001-qwen.answer.txt\","
                + "\"prompt_tokens\":100,\"answer_tokens\":20}",
            "{\"n\":2,\"model\":\"unknown\",\"millis\":5,\"finish_reason\":null,"
                + "\"prompt_file\":\"002-unknown.prompt.txt\","
                + "\"answer_file\":\"002-unknown.answer.txt\"}");

    // The pull request it opened ends: written back once, counted.
    assertThat(records.pullEnded("git-agent/fix-issue/main/1", "merged")).isTrue();
    assertThat(records.pullEnded("git-agent/fix-issue/main/1", "merged")).isFalse();
    assertThat(records.pullEnded("git-agent/other", "closed")).isFalse();
    assertThat(M.readTree(dir.resolve("run.json").toFile()).path("pull").path("outcome").asText())
        .isEqualTo("merged");
    assertThat(registry.counter("gitagent.pulls", "tool", "fix_issue", "outcome", "merged").count())
        .isEqualTo(1);
  }

  @Test
  void aFailedRunAndNestedRunsAndCallsOutsideARun() throws Exception {
    RunRecords.call("qwen", "p", "a", 3, 4, 1, "STOP"); // no run: only the metric
    RunRecords.build("FAILED", false, "x");
    assertThatThrownBy(
            () ->
                records.record(
                    1,
                    "outer",
                    Map.of(),
                    () ->
                        records.record(
                            2,
                            "inner",
                            Map.of(),
                            () -> {
                              throw new IllegalStateException("boom");
                            })))
        .hasMessage("boom");
    try (var dirs = Files.list(root)) {
      assertThat(dirs.count()).isEqualTo(2);
    }
    String ok = records.record(3, "nonstring", Map.of(), () -> null);
    assertThat(ok).isNull();
  }

  @Test
  void oldRunsArePrunedAndUnwritableFoldersOnlyLog() throws Exception {
    Path old = Files.createDirectories(root.resolve("20261001-000000-x-1"));
    Files.writeString(old.resolve("run.json"), "{}");
    Files.writeString(old.resolve("calls.jsonl"), "");
    Files.setLastModifiedTime(old, FileTime.from(Instant.parse("2026-10-01T00:00:00Z")));
    Files.createDirectories(root.resolve("not-a-run"));
    records.record(1, "t", Map.of(), () -> "ok");
    assertThat(old).doesNotExist();
    assertThat(root.resolve("not-a-run")).exists();

    Path file = Files.writeString(root.resolve("blocked"), "x");
    RunRecords broken = new RunRecords(file, Duration.ofDays(1), Clock.systemUTC());
    assertThat(broken.record(2, "t", Map.of(), () -> "ok")).isEqualTo("ok");
    assertThat(broken.pullEnded("b", "merged")).isFalse();
    broken.prune();

    Files.writeString(Files.createDirectories(root.resolve("zz-bad")).resolve("run.json"), "{bad");
    assertThat(records.pullEnded("b", "merged")).isFalse();
  }

  @Test
  void aBuildOutsideTheCheckStageAndAFailedRunsError() throws Exception {
    assertThatThrownBy(
            () ->
                records.record(
                    4,
                    "t",
                    Map.of(),
                    () -> {
                      RunRecords.build("FAILED", false, "x");
                      throw new IllegalStateException("boom");
                    }))
        .hasMessage("boom");
    Path dir = only();
    assertThat(Files.readString(dir.resolve("build-001.txt"))).isEqualTo("status: FAILED\n\nx");
    JsonNode run = M.readTree(dir.resolve("run.json").toFile());
    assertThat(run.path("outcome").asText()).isEqualTo("error");
    assertThat(run.path("error").asText()).isEqualTo("java.lang.IllegalStateException: boom");
    assertThat(run.has("headline")).isFalse();
    assertThat(dir.resolve("report.md")).doesNotExist();
    assertThat(registry.counter("gitagent.runs", "tool", "t", "outcome", "error").count())
        .isEqualTo(1);
  }

  @Test
  void aNestedRunGivesTheThreadBackToItsOuterRun() throws Exception {
    String inner =
        records.record(
            1,
            "outer",
            Map.of(),
            () -> {
              records.record(2, "inner", Map.of(), () -> "in");
              return RunRecords.current().orElseThrow().dir().getFileName().toString();
            });
    assertThat(inner).endsWith("-outer-1");
    assertThat(RunRecords.current()).isEmpty();
  }

  @Test
  void carriedWorkLeavesEachThreadAsItWas() throws Exception {
    records.record(
        1,
        "first",
        Map.of(),
        () -> {
          java.util.function.Supplier<String> carried =
              RunRecords.carry(
                  () -> RunRecords.current().orElseThrow().dir().getFileName().toString());
          // On another run's thread: that run is the thread's again after.
          records.record(
              2,
              "second",
              Map.of(),
              () -> {
                assertThat(carried.get()).endsWith("-first-1");
                assertThat(RunRecords.current().orElseThrow().dir().getFileName().toString())
                    .endsWith("-second-2");
                return "ok";
              });
          // On a thread with no run: none after.
          assertThat(
                  CompletableFuture.supplyAsync(
                          () -> carried.get() + " " + RunRecords.current().isPresent())
                      .get())
              .endsWith("-first-1 false");
          return "ok";
        });
  }

  @Test
  void aRunThatCantBeWrittenStopsBeingRecorded() throws Exception {
    records.record(
        1,
        "t",
        Map.of(),
        () -> {
          Path dir = RunRecords.current().orElseThrow().dir();
          Files.createDirectories(dir.resolve("001-m.prompt.txt"));
          RunRecords.call("m", "p", "a", 1, 1, 1, "STOP");
          return "## Done";
        });
    Path dir = only();
    assertThat(dir.resolve("001-m.answer.txt")).doesNotExist();
    assertThat(M.readTree(dir.resolve("run.json").toFile()).has("outcome")).isFalse();
  }

  @Test
  void aPullOfABranchNoRunMadeIsNotRecorded() throws Exception {
    records.record(1, "t", Map.of(), () -> "Proposal branch: `git-agent/fix/1`");
    assertThat(records.pullEnded("git-agent/fix/2", "closed")).isFalse();
    assertThat(M.readTree(only().resolve("run.json").toFile()).has("pull")).isFalse();
    assertThat(records.pullEnded("git-agent/fix/1", "closed")).isTrue();
  }

  @Test
  void aRunsBuildOutcomeAndItsPullRequestsRevisionsAreKept() throws Exception {
    records.record(
        1,
        "create_app",
        Map.of(),
        () -> {
          RunRecords.buildOutcome("PASSED_WITH_TESTS_DROPPED");
          return "Proposal branch: `git-agent/fix/9`";
        });
    records.record(2, "revise_pr", Map.of(), () -> "Proposal branch: `git-agent/fix/9`");
    records.record(3, "revise_pr", Map.of(), () -> "Proposal branch: `git-agent/fix/9`");
    assertThat(records.pullEnded("git-agent/fix/9", "merged")).isTrue();

    Path first;
    try (var dirs = Files.list(root)) {
      first =
          dirs.filter(d -> d.getFileName().toString().endsWith("-create_app-1"))
              .findFirst()
              .orElseThrow();
    }
    var json = M.readTree(first.resolve("run.json").toFile());
    assertThat(json.path("build_outcome").asText()).isEqualTo("PASSED_WITH_TESTS_DROPPED");
    assertThat(json.path("pull").path("outcome").asText()).isEqualTo("merged");
    assertThat(json.path("pull").path("revisions").asInt()).isEqualTo(2);
  }

  @Test
  void aPrunedRunLeavesOneLineInTheHistory() throws Exception {
    Path old = Files.createDirectories(root.resolve("20261001-000000-create_app-1"));
    Files.writeString(
        old.resolve("run.json"),
        "{\"started\":\"2026-10-01T00:00:00Z\",\"tool\":\"create_app\",\"outcome\":\"ok\","
            + "\"build_outcome\":\"PASSED\",\"millis\":5,"
            + "\"pull\":{\"outcome\":\"merged\",\"revisions\":1}}");
    Files.setLastModifiedTime(old, FileTime.from(Instant.parse("2026-10-01T00:00:00Z")));

    records.prune();

    assertThat(old).doesNotExist();
    var line = M.readTree(Files.readAllLines(root.resolve("history.jsonl")).get(0));
    assertThat(line.path("tool").asText()).isEqualTo("create_app");
    assertThat(line.path("started").asText()).isEqualTo("2026-10-01T00:00:00Z");
    assertThat(line.path("build_outcome").asText()).isEqualTo("PASSED");
    assertThat(line.path("pull").asText()).isEqualTo("merged");
    assertThat(line.path("revisions").asInt()).isEqualTo(1);
    assertThat(line.path("millis").asLong()).isEqualTo(5);
  }

  @Test
  void aResultThatIsNoTextIsReturnedAsItIsAndLeavesNoReport() throws Exception {
    Integer result = records.record(3, "t", Map.of(), () -> 42);
    assertThat(result).isEqualTo(42);
    Path dir = only();
    JsonNode run = M.readTree(dir.resolve("run.json").toFile());
    assertThat(run.path("outcome").asText()).isEqualTo("ok");
    assertThat(run.has("error")).isFalse();
    assertThat(dir.resolve("report.md")).doesNotExist();
  }

  @Test
  void aBuildOutcomeOutsideARunIsDropped() {
    RunRecords.buildOutcome("PASSED");
    assertThat(RunRecords.current()).isEmpty();
  }

  @Test
  void foldersAndFilesWithoutARunRecordAreNotRuns() throws Exception {
    records.record(1, "t", Map.of(), () -> "Proposal branch: `git-agent/fix/1`");
    Path stray = Files.createDirectories(root.resolve("zz-stray"));
    Files.writeString(root.resolve("zz-notes.txt"), "n");
    Files.setLastModifiedTime(stray, FileTime.from(Instant.parse("2026-01-01T00:00:00Z")));

    assertThat(records.pullEnded("git-agent/fix/1", "merged")).isTrue();
    records.prune();

    assertThat(stray).exists();
    assertThat(root.resolve("zz-notes.txt")).exists();
    assertThat(root.resolve("history.jsonl")).doesNotExist();
  }

  @Test
  void aRunFolderThatCantBeMadeIsLoggedWithTheReasonAndTheReportStillComesBack() throws Exception {
    Path other = Files.createDirectories(root.resolve("other"));
    new RunRecords(
            other,
            Duration.ofDays(14),
            Clock.fixed(Instant.parse("2026-11-22T12:00:00Z"), ZoneOffset.UTC))
        .record(9, "t", Map.of(), () -> "x");
    String name;
    try (var dirs = Files.list(other)) {
      name = dirs.findFirst().orElseThrow().getFileName().toString();
    }
    Path blocked = Files.createDirectories(root.resolve("blocked"));
    Files.writeString(blocked.resolve(name), "a file where the run's folder should be");
    RunRecords stuck =
        new RunRecords(
            blocked,
            Duration.ofDays(14),
            Clock.fixed(Instant.parse("2026-11-22T12:00:00Z"), ZoneOffset.UTC));

    Logger logger = (Logger) LoggerFactory.getLogger(RunRecords.class);
    ListAppender<ILoggingEvent> appender = new ListAppender<>();
    appender.start();
    logger.addAppender(appender);
    try {
      assertThat(stuck.record(9, "t", Map.of(), () -> "## Done")).isEqualTo("## Done");
    } finally {
      logger.detachAppender(appender);
    }
    assertThat(appender.list)
        .filteredOn(e -> e.getLevel() == Level.WARN)
        .singleElement()
        .extracting(ILoggingEvent::getFormattedMessage)
        .asString()
        .contains("FileAlreadyExistsException")
        .contains("this run isn't recorded");
  }
}

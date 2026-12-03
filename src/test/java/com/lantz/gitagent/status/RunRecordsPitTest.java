package com.lantz.gitagent.status;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** {@link RunRecords#pullEnded} with a run record it can't read. */
class RunRecordsPitTest {

  @TempDir Path root;

  @Test
  void anUnreadableRunRecordEndsNoPull() throws Exception {
    RunRecords records = new RunRecords(root, Duration.ofDays(1), Clock.systemUTC());
    records.record(1, "t", Map.of(), () -> "Proposal branch: `git-agent/fix/1`");
    Path dir;
    try (var dirs = Files.list(root)) {
      dir = dirs.findFirst().orElseThrow();
    }
    Files.writeString(dir.resolve("run.json"), "{ not json");
    assertThat(records.pullEnded("git-agent/fix/1", "merged")).isFalse();
    assertThat(Files.readString(dir.resolve("run.json"))).isEqualTo("{ not json");
  }

  @Test
  void aPullEndsOnce() throws Exception {
    RunRecords records = new RunRecords(root, Duration.ofDays(1), Clock.systemUTC());
    records.record(1, "t", Map.of(), () -> "Proposal branch: `git-agent/fix/1`");
    assertThat(records.pullEnded("git-agent/fix/1", "merged")).isTrue();
    assertThat(records.pullEnded("git-agent/fix/1", "closed")).isFalse();
  }
}

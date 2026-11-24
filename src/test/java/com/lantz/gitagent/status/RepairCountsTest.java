package com.lantz.gitagent.status;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RepairCountsTest {

  @TempDir Path dir;

  // Before too: a Spring context test earlier in the run leaves its counter set.
  @org.junit.jupiter.api.BeforeEach
  @AfterEach
  void forget() {
    RepairCounts.reset();
  }

  @Test
  void countsFiringsAndListsEveryKnownRepair() throws Exception {
    RepairCounts.record(List.of("a"), List.of("a")); // none yet: dropped
    Path file = dir.resolve("r/repair-counts.json");
    new RepairCounts(file, Clock.fixed(Instant.parse("2026-11-23T01:00:00Z"), ZoneOffset.UTC));
    RepairCounts.record(List.of("a", "b"), List.of("a"));
    RepairCounts.record(List.of("a", "b"), List.of("a", "extra"));
    JsonNode root = new ObjectMapper().readTree(file.toFile());
    assertThat(root.path("a").path("fired").asInt()).isEqualTo(2);
    assertThat(root.path("a").path("last").asText()).isEqualTo("2026-11-23T01:00:00Z");
    assertThat(root.path("b").path("fired").asInt()).isZero();
    assertThat(root.path("extra").path("fired").asInt()).isEqualTo(1);
  }

  @Test
  void anUnreadableFileIsLeftAlone() throws Exception {
    Path file = dir.resolve("repair-counts.json");
    Files.writeString(file, "[1, 2]");
    new RepairCounts(file, Clock.systemUTC());
    RepairCounts.record(List.of("a"), List.of("a"));
    assertThat(Files.readString(file)).isEqualTo("[1, 2]");
    assertThat(new RepairCounts(dir.toString()).toString()).isNotEmpty();
  }
}

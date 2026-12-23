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
    assertThat(root.has("b")).isTrue();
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

  @Test
  void afterAResetTheCountsAreDroppedAgain() {
    Path file = dir.resolve("repair-counts.json");
    new RepairCounts(file, Clock.systemUTC());
    RepairCounts.reset();
    RepairCounts.record(List.of("a"), List.of("a"));
    assertThat(file).doesNotExist();
  }
}

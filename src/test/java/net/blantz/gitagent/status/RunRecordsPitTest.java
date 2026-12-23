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

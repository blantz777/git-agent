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

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.util.Collection;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * How often each of create_app's model-free repairs has changed a file (git-agent#20): about 90
 * regex repairs each patch one failure seen in runs 3-41, and since the CRUD templates many may
 * never fire. Kept across runs and restarts in {@code <records.dir>/repair-counts.json}: {@code
 * {"<repair>": {"fired": n, "last": "<time>"}}}, every known repair listed (0 until it fires), so
 * after enough runs the ones still at 0 can go.
 */
@Component
public class RepairCounts {

  private static final Logger log = LoggerFactory.getLogger(RepairCounts.class);

  /** The counts the running service writes to; none (counts dropped) until Spring builds one. */
  private static final java.util.concurrent.atomic.AtomicReference<RepairCounts> INSTANCE =
      new java.util.concurrent.atomic.AtomicReference<>();

  private final Object lock = new Object();

  private final Path file;
  private final Clock clock;
  private final ObjectMapper mapper = new ObjectMapper();

  /**
   * Creates the counter and makes it the one {@link #fired} writes to.
   *
   * @param dir the run records folder ({@code git-agent.records.dir})
   */
  @org.springframework.beans.factory.annotation.Autowired
  public RepairCounts(
      @Value("${git-agent.records.dir:${user.home}/ai-env/git-agent/records}") final String dir) {
    this(Path.of(dir).resolve("repair-counts.json"), Clock.systemUTC());
  }

  /**
   * Creates a counter on a file (tests).
   *
   * @param file the JSON file
   * @param clock the time a firing is stamped with
   */
  RepairCounts(final Path file, final Clock clock) {
    this.file = file;
    this.clock = clock;
    INSTANCE.set(this);
  }

  /**
   * Counts the repairs that changed something in one pass, and lists every known one.
   *
   * @param known every repair's name
   * @param fired the names of those that changed a file
   */
  public static void record(final Collection<String> known, final Collection<String> fired) {
    final RepairCounts counts = INSTANCE.get();
    if (counts != null) counts.add(known, fired);
  }

  void add(final Collection<String> known, final Collection<String> fired) {
    synchronized (lock) {
      write(known, fired);
    }
  }

  private void write(final Collection<String> known, final Collection<String> fired) {
    try {
      final ObjectNode root =
          Files.exists(file)
              ? (ObjectNode) mapper.readTree(file.toFile())
              : mapper.createObjectNode();
      for (final String name : known) {
        if (!root.has(name)) root.putObject(name).put("fired", 0);
      }
      for (final String name : fired) {
        final ObjectNode entry =
            root.has(name) ? (ObjectNode) root.get(name) : root.putObject(name).put("fired", 0);
        entry.put("fired", entry.path("fired").asInt() + 1).put("last", clock.instant().toString());
      }
      Files.createDirectories(file.toAbsolutePath().getParent());
      final Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
      mapper.writerWithDefaultPrettyPrinter().writeValue(tmp.toFile(), root);
      Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    } catch (IOException | ClassCastException e) {
      log.warn("RepairCounts: can't update {} — {}", file, e.toString());
    }
  }

  /** Forgets the running counter (tests). */
  static void reset() {
    INSTANCE.set(null);
  }
}

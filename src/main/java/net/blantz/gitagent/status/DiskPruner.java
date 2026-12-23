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

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import net.blantz.gitagent.config.GitAgentProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Frees the disk git-agent's runs fill (git-agent#19), soon after startup and then daily:
 *
 * <ul>
 *   <li>The run kit's runs, {@code <runs-dir>/apps/<run>/}: the newest {@code keep-runs} are kept,
 *       by the run's number ({@code run41}, {@code queue54}), then by time; older runs are removed.
 *   <li>Per-run clones a crash or restart left in the workspace, {@code work/<repo>/<tool>/<run>},
 *       older than {@code work-max-age} and older than the start of every run still in progress.
 * </ul>
 *
 * Nothing outside those folders is touched, and symbolic links are removed, never followed.
 */
@Component
public class DiskPruner {

  private static final Logger log = LoggerFactory.getLogger(DiskPruner.class);
  private static final Pattern RUN_NUMBER = Pattern.compile("(\\d+)$");
  private static final String FINDER_FILE = ".DS_Store";

  private final GitAgentProperties props;
  private final ToolRunTracker tracker;
  private final Clock clock;

  /**
   * Creates the pruner.
   *
   * @param props {@code git-agent.prune.*} and the workspace
   * @param tracker the runs in progress
   */
  @Autowired
  public DiskPruner(GitAgentProperties props, ToolRunTracker tracker) {
    this(props, tracker, Clock.systemUTC());
  }

  /**
   * Creates the pruner with a clock (tests).
   *
   * @param props {@code git-agent.prune.*} and the workspace
   * @param tracker the runs in progress
   * @param clock the time
   */
  DiskPruner(GitAgentProperties props, ToolRunTracker tracker, Clock clock) {
    this.props = props;
    this.tracker = tracker;
    this.clock = clock;
  }

  /** One prune, if {@code git-agent.prune.enabled}. */
  @Scheduled(
      initialDelayString = "${git-agent.prune.initial-delay:PT2M}",
      fixedDelayString = "${git-agent.prune.interval:PT24H}")
  public void prune() {
    if (!props.getPrune().isEnabled()) {
      return;
    }
    int apps = pruneRuns();
    int clones = pruneWork();
    log.info("DiskPruner: removed {} old run(s) and {} leftover clone(s)", apps, clones);
  }

  /**
   * Removes all but the newest {@code keep-runs} run folders under the runs folder. Each run makes
   * apps of its own names, so keeping a number of copies per app kept nearly everything.
   *
   * @return the run folders removed
   */
  int pruneRuns() {
    String dir = props.getPrune().getRunsDir();
    if (dir == null || dir.isBlank()) {
      return 0;
    }
    Path apps = Path.of(dir).resolve("apps").toAbsolutePath().normalize();
    List<Path> runs = new ArrayList<>(directories(apps));
    runs.sort(newestFirst());
    int keep = Math.max(1, props.getPrune().getKeepRuns());
    int removed = 0;
    for (Path old : runs.subList(Math.min(keep, runs.size()), runs.size())) {
      if (delete(old, apps)) {
        removed++;
      }
    }
    for (Path run : directories(apps)) {
      if (emptyButFinder(run)) {
        delete(run, apps);
      }
    }
    return removed;
  }

  /**
   * Removes per-run clones in the workspace's {@code work/} older than {@code work-max-age} and
   * than every run in progress.
   *
   * @return the clones removed
   */
  int pruneWork() {
    Path work = Path.of(props.getWorkspace(), "work").toAbsolutePath().normalize();
    Instant cutoff = clock.instant().minus(props.getPrune().getWorkMaxAge());
    for (ToolRun run : tracker.inFlight()) {
      if (run.started().isBefore(cutoff)) {
        cutoff = run.started();
      }
    }
    int removed = 0;
    for (Path repo : directories(work)) {
      for (Path tool : directories(repo)) {
        removed += pruneClones(tool, cutoff, work);
      }
    }
    return removed;
  }

  private int pruneClones(Path tool, Instant cutoff, Path work) {
    int removed = 0;
    for (Path clone : entries(tool)) {
      if (modified(clone).isBefore(cutoff) && delete(clone, work)) {
        removed++;
      }
    }
    if (entries(tool).isEmpty()) {
      delete(tool, work);
    }
    return removed;
  }

  // Newest first: the run's number, then the folder's time.
  private Comparator<Path> newestFirst() {
    Comparator<Path> byNumber = Comparator.comparingLong(DiskPruner::runNumber);
    return byNumber.thenComparing(this::modified).reversed();
  }

  /**
   * The number a run folder ends with, or -1.
   *
   * @param run the run folder
   * @return the number
   */
  static long runNumber(Path run) {
    Matcher m = RUN_NUMBER.matcher(run.getFileName().toString());
    return m.find() ? Long.parseLong(m.group(1)) : -1;
  }

  /**
   * When a file, link or folder last changed; now when that can't be read, so it isn't old.
   *
   * @param path the path
   * @return the time
   */
  Instant modified(Path path) {
    try {
      return Files.getLastModifiedTime(path, LinkOption.NOFOLLOW_LINKS).toInstant();
    } catch (IOException e) {
      return clock.instant();
    }
  }

  private static boolean emptyButFinder(Path dir) {
    return entries(dir).stream().allMatch(p -> FINDER_FILE.equals(p.getFileName().toString()));
  }

  // The real directories in a folder (no links), sorted; none when it can't be read.
  private static List<Path> directories(Path dir) {
    return entries(dir).stream()
        .filter(p -> Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS))
        .toList();
  }

  private static List<Path> entries(Path dir) {
    if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
      return List.of();
    }
    try (Stream<Path> list = Files.list(dir)) {
      return list.sorted().toList();
    } catch (IOException e) {
      log.warn("DiskPruner: can't list {}: {}", dir, e.getMessage());
      return List.of();
    }
  }

  /**
   * Removes a file, link or folder tree inside {@code root}, never following links.
   *
   * @param target what to remove
   * @param root the folder it must be inside
   * @return whether it was removed
   */
  static boolean delete(Path target, Path root) {
    Path path = target.toAbsolutePath().normalize();
    if (!path.startsWith(root) || path.equals(root)) {
      log.warn("DiskPruner: {} is not inside {}, left alone", path, root);
      return false;
    }
    try {
      Files.walkFileTree(
          path,
          new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs)
                throws IOException {
              Files.delete(file);
              return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path dir, IOException e) throws IOException {
              super.postVisitDirectory(dir, e);
              Files.delete(dir);
              return FileVisitResult.CONTINUE;
            }
          });
      log.info("DiskPruner: removed {}", path);
      return true;
    } catch (IOException e) {
      log.warn("DiskPruner: can't remove {}: {}", path, e.getMessage());
      return false;
    }
  }
}

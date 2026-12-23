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

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.StringJoiner;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.blantz.gitagent.config.GitAgentProperties;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Records every MCP tool call — the ones running now and the last {@link #HISTORY} that finished —
 * for the status page.
 *
 * <p>Held in memory only, so the history starts empty after a restart. A run keeps going after the
 * router gives up on it (its own timeout), and this tracker still shows how it ended.
 *
 * <p>A tool in a {@link RunLane} waits its turn there: the call is shown as queued until a slot is
 * free, then runs. The caller's MCP call stays open while it waits.
 */
@Component
public class ToolRunTracker {

  /** Finished runs kept, newest first. */
  static final int HISTORY = 50;

  /** Longest argument value / error message kept on a run. */
  static final int MAX_TEXT = 200;

  /** Longest argument value kept in full for the status page's popup. */
  static final int MAX_FULL_TEXT = 50_000;

  private static final Pattern PROPOSAL_BRANCH = Pattern.compile("git-agent/[\\w./-]+[\\w]");

  private final Clock clock;
  private final AtomicLong ids = new AtomicLong();
  private final Map<Long, ToolRun> inFlight = new ConcurrentHashMap<>();
  private final Deque<ToolRun> recent = new ArrayDeque<>();
  private final Map<Long, ToolRun> queued = new ConcurrentHashMap<>();
  private final Map<String, RunLane> laneOfTool = new LinkedHashMap<>();
  private final List<RunLane> lanes;

  /**
   * One lane on the status page.
   *
   * @param name the lane's name
   * @param slots runs it allows at once
   * @param tools the tools that wait in it
   * @param running its runs running now
   * @param waiting its runs waiting now
   */
  public record LaneStatus(String name, int slots, List<String> tools, int running, int waiting) {}

  /** Where each run is recorded; none until Spring sets it (tests). */
  private RunRecords records;

  /**
   * Records each run (git-agent#18).
   *
   * @param records the records
   */
  @org.springframework.beans.factory.annotation.Autowired(required = false)
  public void setRunRecords(RunRecords records) {
    this.records = records;
  }

  /** Creates a tracker on the system clock, with no lanes. */
  public ToolRunTracker() {
    this(Clock.systemUTC());
  }

  /**
   * Creates a tracker on the system clock with the lanes of {@code git-agent.queue.lanes}.
   *
   * @param props the settings
   */
  @Autowired
  public ToolRunTracker(GitAgentProperties props) {
    this(
        Clock.systemUTC(),
        props.getQueue().getLanes().entrySet().stream()
            .map(e -> new RunLane(e.getKey(), e.getValue().getSlots(), e.getValue().getTools()))
            .toList());
  }

  /**
   * Creates a tracker on the given clock. Package-private for tests.
   *
   * @param clock source of start/finish times
   */
  ToolRunTracker(Clock clock) {
    this(clock, List.of());
  }

  /**
   * Creates a tracker on the given clock with lanes. Package-private for tests.
   *
   * @param clock source of start/finish times
   * @param lanes the lanes; a tool in none runs at once
   */
  ToolRunTracker(Clock clock, List<RunLane> lanes) {
    this.clock = clock;
    this.lanes = List.copyOf(lanes);
    for (RunLane lane : this.lanes) {
      lane.tools().forEach(tool -> laneOfTool.putIfAbsent(tool, lane));
      // Ai-router#1 phase E: runs waiting for this lane's slots.
      io.micrometer.core.instrument.Gauge.builder(
              "gitagent.lane.waiting", this, t -> t.waitingIn(lane))
          .description("Tool runs waiting for a lane's slots")
          .tag("lane", lane.name())
          .register(io.micrometer.core.instrument.Metrics.globalRegistry);
    }
  }

  /**
   * Runs {@code body} as tool call {@code tool}, recording it as in flight until it returns or
   * throws. The result or exception is passed through unchanged.
   *
   * @param tool MCP tool name
   * @param args tool arguments, summarised on the run
   * @param body the tool call; returns the markdown report
   * @return the report from {@code body}
   * @throws Exception whatever {@code body} throws
   */
  public String track(String tool, JsonNode args, Callable<String> body) throws Exception {
    long id = ids.incrementAndGet();
    Instant arrived = clock.instant();
    ToolRun waiting =
        new ToolRun(
            id,
            tool,
            summarise(args),
            fullArgs(args),
            arrived,
            null,
            0,
            ToolRun.QUEUED,
            null,
            null,
            0);
    RunLane lane = laneOfTool.get(tool);
    if (lane != null) {
      waitInLine(lane, waiting);
    }
    try {
      Instant started = clock.instant();
      if (lane != null) {
        AgentMeters.laneWait(lane.name(), tool, Duration.between(arrived, started).toMillis());
      }
      ToolRun run =
          new ToolRun(
              id,
              tool,
              waiting.args(),
              waiting.fullArgs(),
              started,
              null,
              0,
              ToolRun.RUNNING,
              null,
              null,
              Duration.between(arrived, started).toMillis());
      inFlight.put(id, run);
      try {
        // git-agent#18: the run's folder of prompts, answers, builds and totals.
        String result =
            records == null ? body.call() : records.record(id, tool, waiting.fullArgs(), body);
        finish(run, ToolRun.OK, headline(result), proposalBranch(result));
        return result;
      } catch (Exception e) {
        finish(run, ToolRun.ERROR, error(e), null);
        throw e;
      }
    } finally {
      if (lane != null) {
        lane.permits().release();
      }
    }
  }

  /**
   * Takes a slot of {@code lane}, waiting in line (shown as queued) when none is free. A wait that
   * is interrupted ends the run as an error, holding no slot.
   */
  private void waitInLine(RunLane lane, ToolRun waiting) throws InterruptedException {
    // tryAcquire with a timeout keeps the fair order; a plain tryAcquire() would jump the line.
    if (lane.permits().tryAcquire(0, TimeUnit.SECONDS)) {
      return;
    }
    queued.put(waiting.id(), waiting);
    try {
      lane.permits().acquire();
    } catch (InterruptedException e) {
      finish(waiting, ToolRun.ERROR, error(e), null);
      throw e;
    } finally {
      queued.remove(waiting.id());
    }
  }

  /**
   * Returns the runs waiting in a lane, first in line first, with {@link ToolRun#durationMs()} as
   * the time waited so far.
   *
   * @return snapshot of the queued runs
   */
  public List<ToolRun> queued() {
    return elapsed(queued.values());
  }

  /**
   * Returns each lane with how many of its runs are running and waiting.
   *
   * @return the lanes, in configuration order
   */
  public List<LaneStatus> lanes() {
    List<LaneStatus> out = new ArrayList<>();
    for (RunLane lane : lanes) {
      int waiting = waitingIn(lane);
      out.add(new LaneStatus(lane.name(), lane.slots(), lane.tools(), lane.running(), waiting));
    }
    return out;
  }

  /** How many runs wait for a lane's slots. */
  int waitingIn(final RunLane lane) {
    return (int)
        queued.values().stream().filter(r -> lane.equals(laneOfTool.get(r.tool()))).count();
  }

  /**
   * Returns the runs in progress, oldest first, with {@link ToolRun#durationMs()} as the time
   * elapsed so far.
   *
   * @return snapshot of the in-flight runs
   */
  public List<ToolRun> inFlight() {
    return elapsed(inFlight.values());
  }

  /** The runs, oldest first (ties by id), with their time so far as {@code durationMs}. */
  private List<ToolRun> elapsed(Iterable<ToolRun> source) {
    Instant now = clock.instant();
    List<ToolRun> runs = new ArrayList<>();
    for (ToolRun r : source) {
      runs.add(r.withDuration(Duration.between(r.started(), now).toMillis()));
    }
    runs.sort(Comparator.comparing(ToolRun::started).thenComparingLong(ToolRun::id));
    return runs;
  }

  /**
   * Returns the finished runs, newest first.
   *
   * @return snapshot of at most {@link #HISTORY} runs
   */
  public List<ToolRun> recent() {
    synchronized (recent) {
      return new ArrayList<>(recent);
    }
  }

  private void finish(ToolRun run, String outcome, String detail, @Nullable String branch) {
    Instant finished = clock.instant();
    ToolRun done =
        new ToolRun(
            run.id(),
            run.tool(),
            run.args(),
            run.fullArgs(),
            run.started(),
            finished,
            Duration.between(run.started(), finished).toMillis(),
            outcome,
            detail,
            branch,
            run.waitedMs());
    synchronized (recent) {
      recent.addFirst(done);
      if (recent.size() > HISTORY) {
        recent.removeLast();
      }
    }
    inFlight.remove(run.id());
  }

  /** Joins the argument values as {@code name=value} pairs, each value cut to {@link #MAX_TEXT}. */
  static String summarise(JsonNode args) {
    StringJoiner out = new StringJoiner(" · ");
    if (args != null) {
      for (Map.Entry<String, JsonNode> f : args.properties()) {
        String value = f.getValue().isTextual() ? f.getValue().asText() : f.getValue().toString();
        out.add(f.getKey() + "=" + cut(value.replaceAll("\\s+", " ").strip()));
      }
    }
    return out.toString();
  }

  /**
   * Every argument as written (text as is, anything else as JSON), each value cut to {@link
   * #MAX_FULL_TEXT}.
   *
   * @param args the tool arguments, or {@code null}
   * @return name → value, in argument order
   */
  static Map<String, String> fullArgs(JsonNode args) {
    Map<String, String> out = new LinkedHashMap<>();
    if (args != null) {
      for (Map.Entry<String, JsonNode> f : args.properties()) {
        String value =
            f.getValue().isTextual() ? f.getValue().asText() : f.getValue().toPrettyString();
        out.put(
            f.getKey(),
            value.length() <= MAX_FULL_TEXT
                ? value
                : value.substring(0, MAX_FULL_TEXT)
                    + "\n… (cut at "
                    + MAX_FULL_TEXT
                    + " characters)");
      }
    }
    return Collections.unmodifiableMap(out);
  }

  /** First non-blank line of the report, without markdown heading/bold markers. */
  static String headline(@Nullable String report) {
    if (report != null) {
      for (String line : report.split("\n")) {
        String text = line.replaceAll("^#+\\s*", "").replace("**", "").strip();
        if (!text.isEmpty()) {
          return cut(text);
        }
      }
    }
    return "(empty report)";
  }

  /** The {@code git-agent/…} proposal branch named in the report, or {@code null}. */
  public static @Nullable String proposalBranch(@Nullable String report) {
    if (report == null) {
      return null;
    }
    Matcher m = PROPOSAL_BRANCH.matcher(report);
    return m.find() ? m.group() : null;
  }

  private static String error(Exception e) {
    String msg = e.getMessage();
    return cut(
        e.getClass().getSimpleName() + (msg == null || msg.isBlank() ? "" : ": " + msg.strip()));
  }

  private static String cut(String s) {
    return s.length() <= MAX_TEXT ? s : s.substring(0, MAX_TEXT - 1) + "…";
  }
}

package com.lantz.gitagent.status;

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
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * Records every MCP tool call — the ones running now and the last {@link #HISTORY} that finished —
 * for the status page.
 *
 * <p>Held in memory only, so the history starts empty after a restart. A run keeps going after the
 * router gives up on it (its own timeout), and this tracker still shows how it ended.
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

  /** Creates a tracker on the system clock. */
  public ToolRunTracker() {
    this(Clock.systemUTC());
  }

  /**
   * Creates a tracker on the given clock. Package-private for tests.
   *
   * @param clock source of start/finish times
   */
  ToolRunTracker(Clock clock) {
    this.clock = clock;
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
    ToolRun run =
        new ToolRun(
            id,
            tool,
            summarise(args),
            fullArgs(args),
            clock.instant(),
            null,
            0,
            ToolRun.RUNNING,
            null,
            null);
    inFlight.put(id, run);
    try {
      String result = body.call();
      finish(run, ToolRun.OK, headline(result), proposalBranch(result));
      return result;
    } catch (Exception e) {
      finish(run, ToolRun.ERROR, error(e), null);
      throw e;
    }
  }

  /**
   * Returns the runs in progress, oldest first, with {@link ToolRun#durationMs()} as the time
   * elapsed so far.
   *
   * @return snapshot of the in-flight runs
   */
  public List<ToolRun> inFlight() {
    Instant now = clock.instant();
    List<ToolRun> runs = new ArrayList<>();
    for (ToolRun r : inFlight.values()) {
      runs.add(r.withDuration(Duration.between(r.started(), now).toMillis()));
    }
    runs.sort(Comparator.comparing(ToolRun::started));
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

  private void finish(ToolRun run, String outcome, String detail, String branch) {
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
            branch);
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
  static String headline(String report) {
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
  static String proposalBranch(String report) {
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

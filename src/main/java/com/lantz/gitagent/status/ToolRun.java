package com.lantz.gitagent.status;

import java.time.Instant;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * One MCP tool call, as shown on the status page.
 *
 * @param id sequence number, unique since startup
 * @param tool MCP tool name
 * @param args summary of the call's arguments
 * @param fullArgs every argument in full (name → value), each value at most {@link
 *     ToolRunTracker#MAX_FULL_TEXT} characters; the status page shows it on a click
 * @param started when the call started running (when it arrived, while queued)
 * @param finished when it returned or threw; {@code null} while running
 * @param durationMs run time in milliseconds (elapsed so far while running, waited so far while
 *     queued)
 * @param outcome {@link #QUEUED}, {@link #RUNNING}, {@link #OK} or {@link #ERROR}
 * @param detail first line of the report, or the exception; {@code null} while running
 * @param branch proposal branch named in the report, if any
 * @param waitedMs how long it waited in its lane's line before it started; 0 if it didn't
 */
public record ToolRun(
    long id,
    String tool,
    String args,
    Map<String, String> fullArgs,
    Instant started,
    @Nullable Instant finished,
    long durationMs,
    String outcome,
    @Nullable String detail,
    @Nullable String branch,
    long waitedMs) {

  /** Outcome of a call waiting its turn in a lane. */
  public static final String QUEUED = "queued";

  /** Outcome of a call still in progress. */
  public static final String RUNNING = "running";

  /** Outcome of a call that returned a report. */
  public static final String OK = "ok";

  /** Outcome of a call that threw. */
  public static final String ERROR = "error";

  /**
   * Returns a copy with a different {@link #durationMs()}.
   *
   * @param ms the new duration
   * @return the copy
   */
  ToolRun withDuration(long ms) {
    return new ToolRun(
        id, tool, args, fullArgs, started, finished, ms, outcome, detail, branch, waitedMs);
  }
}

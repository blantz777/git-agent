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
package com.lantz.gitagent.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.Timer;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * A record of each run (git-agent#18): one folder per tool run under {@code git-agent.records.dir}
 * ({@code ~/ai-env/git-agent/records}), kept {@code git-agent.records.keep-days} (14), holding what
 * is needed to see, measure or replay it:
 *
 * <ul>
 *   <li>{@code run.json}: the tool, its arguments, start and end, outcome, the report's headline,
 *       the proposal branch, totals (model calls, prompt and answer tokens, model seconds, builds),
 *       and, once its pull request is closed, {@code pull: merged | closed};
 *   <li>{@code calls.jsonl}: one line per model call (model, tokens, seconds, finish reason, and
 *       the files holding its prompt and answer), and {@code NNN-<model>.prompt.txt} / {@code
 *       .answer.txt};
 *   <li>{@code build-NNN.txt}: each build check's output, with its status.
 * </ul>
 *
 * <p>The run is the thread's: {@link ToolRunTracker#track} opens it, the model listener ({@code
 * RunRecordingListener}) and {@code BuildVerifier} add to it, and work handed to another thread
 * carries it with {@link #carry}. Writing never fails a run: an I/O error is logged once per run.
 * Micrometer records {@code gitagent_runs_total{tool,outcome}}, {@code gitagent_run_seconds{tool}},
 * {@code gitagent_tokens_total{model,kind}} and {@code gitagent_pulls_total{tool,outcome}} for
 * {@code /actuator/prometheus}.
 */
public final class RunRecords {

  private static final Logger log = LoggerFactory.getLogger(RunRecords.class);
  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final DateTimeFormatter STAMP =
      DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneId.systemDefault());
  private static final ThreadLocal<OpenRun> CURRENT = new ThreadLocal<>();

  /** One open run. */
  public static final class OpenRun {
    private final Path dir;
    private final ObjectNode json;
    private final String tool;
    private final Instant started;
    private final AtomicInteger calls = new AtomicInteger();
    private final AtomicInteger builds = new AtomicInteger();
    private final AtomicLong inputTokens = new AtomicLong();
    private final AtomicLong outputTokens = new AtomicLong();
    private final AtomicLong modelMillis = new AtomicLong();
    private volatile boolean failed;

    private OpenRun(
        final Path dir, final ObjectNode json, final String tool, final Instant started) {
      this.dir = dir;
      this.json = json;
      this.tool = tool;
      this.started = started;
    }

    /**
     * The run's folder.
     *
     * @return its path
     */
    public Path dir() {
      return dir;
    }
  }

  private final Path root;
  private final Duration keep;
  private final Clock clock;

  /**
   * Creates the records.
   *
   * @param root the folder of run folders
   * @param keep how long a run folder is kept
   * @param clock the clock
   */
  public RunRecords(final Path root, final Duration keep, final Clock clock) {
    this.root = root;
    this.keep = keep;
    this.clock = clock;
  }

  /**
   * Runs {@code body} as a recorded run: opens it, makes it the thread's, closes it with the
   * outcome.
   *
   * @param id the tracker's run id
   * @param tool the tool
   * @param args the arguments as written
   * @param body the run
   * @param <T> its result type
   * @return its result
   * @throws Exception whatever {@code body} throws
   */
  public <T> T record(
      final long id, final String tool, final Map<String, String> args, final Callable<T> body)
      throws Exception {
    final OpenRun outer = CURRENT.get();
    final OpenRun run = open(id, tool, args);
    CURRENT.set(run);
    try {
      final T result = body.call();
      close(run, "ok", result instanceof String s ? s : null);
      return result;
    } catch (Exception e) {
      close(run, "error", e.toString());
      throw e;
    } finally {
      if (outer == null) {
        CURRENT.remove();
      } else {
        CURRENT.set(outer);
      }
    }
  }

  /**
   * The thread's run.
   *
   * @return it, or empty outside a run
   */
  public static Optional<OpenRun> current() {
    return Optional.ofNullable(CURRENT.get());
  }

  /**
   * Wraps work for another thread so it records into this thread's run.
   *
   * @param work the work
   * @param <T> its result type
   * @return the work, carrying the run
   */
  public static <T> Supplier<T> carry(final Supplier<T> work) {
    final OpenRun run = CURRENT.get();
    return () -> {
      final OpenRun before = CURRENT.get();
      CURRENT.set(run);
      try {
        return work.get();
      } finally {
        if (before == null) {
          CURRENT.remove();
        } else {
          CURRENT.set(before);
        }
      }
    };
  }

  /**
   * Records a model call into the thread's run (none: only the token metric).
   *
   * @param model the model
   * @param prompt the prompt sent
   * @param answer the answer text
   * @param inputTokens prompt tokens, or {@code null}
   * @param outputTokens answer tokens, or {@code null}
   * @param millis how long it took
   * @param finishReason why it stopped, or {@code null}
   */
  public static void call(
      final @Nullable String model,
      final String prompt,
      final String answer,
      final @Nullable Integer inputTokens,
      final @Nullable Integer outputTokens,
      final long millis,
      final @Nullable String finishReason) {
    final String name = model == null ? "unknown" : model;
    if (inputTokens != null)
      Metrics.counter("gitagent.tokens", "model", name, "kind", "prompt").increment(inputTokens);
    if (outputTokens != null) {
      Metrics.counter("gitagent.tokens", "model", name, "kind", "completion")
          .increment(outputTokens);
    }
    final OpenRun run = CURRENT.get();
    if (run == null) return;
    final int n = run.calls.incrementAndGet();
    if (inputTokens != null) run.inputTokens.addAndGet(inputTokens);
    if (outputTokens != null) run.outputTokens.addAndGet(outputTokens);
    run.modelMillis.addAndGet(millis);
    final String base = String.format("%03d-%s", n, name.replaceAll("[^A-Za-z0-9._-]", "_"));
    final ObjectNode line =
        MAPPER
            .createObjectNode()
            .put("n", n)
            .put("model", name)
            .put("millis", millis)
            .put("finish_reason", finishReason)
            .put("prompt_file", base + ".prompt.txt")
            .put("answer_file", base + ".answer.txt");
    if (inputTokens != null) line.put("prompt_tokens", inputTokens);
    if (outputTokens != null) line.put("answer_tokens", outputTokens);
    write(run, base + ".prompt.txt", prompt == null ? "" : prompt, false);
    write(run, base + ".answer.txt", answer == null ? "" : answer, false);
    write(run, "calls.jsonl", line + "\n", true);
  }

  /**
   * Records a build check's output into the thread's run.
   *
   * @param status its status ({@code PASSED}, {@code FAILED}, {@code SKIPPED})
   * @param checkStage whether the check stage (tests) ran
   * @param output its output
   */
  public static void build(final String status, final boolean checkStage, final String output) {
    final OpenRun run = CURRENT.get();
    if (run == null) return;
    final int n = run.builds.incrementAndGet();
    write(
        run,
        String.format("build-%03d.txt", n),
        "status: " + status + (checkStage ? " (check stage)" : "") + "\n\n" + output,
        false);
  }

  /**
   * Records how the run's builds ended (git-agent#34): {@code build_outcome} in its {@code
   * run.json} ({@code PASSED}, {@code FAILED}, {@code SKIPPED} or {@code
   * PASSED_WITH_TESTS_DROPPED}), so a pass that kept its tests and one that dropped failing ones
   * count apart.
   *
   * @param outcome the label
   */
  public static void buildOutcome(final String outcome) {
    final OpenRun run = CURRENT.get();
    if (run == null) return;
    run.json.put("build_outcome", outcome);
  }

  /**
   * Records how the pull request of the run that made {@code branch} ended (git-agent#18): {@code
   * pull} in its {@code run.json}, and {@code gitagent_pulls_total{tool,outcome}}.
   *
   * @param branch the proposal branch
   * @param outcome {@code merged} or {@code closed}
   * @return whether a run was found for it
   */
  public boolean pullEnded(final String branch, final String outcome) {
    try (Stream<Path> dirs = runDirs()) {
      // The run that made the branch is the oldest with it; later runs on it are revisions.
      Path made = null;
      int others = 0;
      for (final Path dir : (Iterable<Path>) dirs::iterator) {
        final JsonNode json = MAPPER.readTree(dir.resolve("run.json").toFile());
        if (!branch.equals(json.path("branch").asText())) continue;
        if (json.has("pull")) return false;
        if (made != null) others++;
        made = dir; // runDirs lists newest first, so the last one seen is the oldest
      }
      if (made == null) return false;
      final Path file = made.resolve("run.json");
      final JsonNode json = MAPPER.readTree(file.toFile());
      ((ObjectNode) json)
          .putObject("pull")
          .put("outcome", outcome)
          .put("revisions", others)
          .put("at", clock.instant().toString());
      Files.writeString(file, MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(json));
      Metrics.counter("gitagent.pulls", "tool", json.path("tool").asText(), "outcome", outcome)
          .increment();
      return true;
    } catch (IOException e) {
      log.warn("RunRecords: can't record the end of {}'s pull request -- {}", branch, e.toString());
    }
    return false;
  }

  /**
   * Removes run folders older than {@code keep}. Before a run goes, one line about it is appended
   * to {@code history.jsonl} in the records folder (git-agent#36), so a month's runs can still be
   * counted: when it started, the tool, the outcome, the build outcome, how its pull request ended.
   */
  void prune() {
    final Instant cutoff = clock.instant().minus(keep);
    try (Stream<Path> dirs = runDirs()) {
      for (final Path dir : (Iterable<Path>) dirs::iterator) {
        if (Files.getLastModifiedTime(dir).toInstant().isBefore(cutoff)) {
          remember(dir);
          delete(dir);
        }
      }
    } catch (IOException e) {
      log.warn("RunRecords: can't prune {} -- {}", root, e.toString());
    }
  }

  private void remember(final Path dir) {
    try {
      final JsonNode json = MAPPER.readTree(dir.resolve("run.json").toFile());
      final ObjectNode line = MAPPER.createObjectNode();
      line.put("started", json.path("started").asText());
      line.put("tool", json.path("tool").asText());
      line.put("outcome", json.path("outcome").asText());
      line.put("build_outcome", json.path("build_outcome").asText());
      line.put("pull", json.path("pull").path("outcome").asText());
      line.put("revisions", json.path("pull").path("revisions").asInt());
      line.put("millis", json.path("millis").asLong());
      Files.writeString(
          root.resolve("history.jsonl"),
          MAPPER.writeValueAsString(line) + "\n",
          StandardOpenOption.CREATE,
          StandardOpenOption.APPEND);
    } catch (IOException e) {
      log.warn("RunRecords: can't keep a line about {} -- {}", dir, e.toString());
    }
  }

  private Stream<Path> runDirs() throws IOException {
    if (!Files.isDirectory(root)) return Stream.empty();
    return Files.list(root)
        .filter(p -> Files.isRegularFile(p.resolve("run.json")))
        .sorted(Comparator.reverseOrder());
  }

  private static void delete(final Path dir) throws IOException {
    try (Stream<Path> files = Files.walk(dir)) {
      for (final Path p : files.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(p);
    }
  }

  private OpenRun open(final long id, final String tool, final Map<String, String> args) {
    final Instant started = clock.instant();
    final Path dir =
        root.resolve(
            STAMP.format(started) + "-" + tool.replaceAll("[^A-Za-z0-9_-]", "_") + "-" + id);
    final ObjectNode json =
        MAPPER
            .createObjectNode()
            .put("id", id)
            .put("tool", tool)
            .put("started", started.toString());
    final ObjectNode a = json.putObject("args");
    args.forEach(a::put);
    final OpenRun run = new OpenRun(dir, json, tool, started);
    try {
      Files.createDirectories(dir);
      prune();
    } catch (IOException e) {
      fail(run, e);
    }
    writeJson(run);
    return run;
  }

  private void close(
      final OpenRun run, final String outcome, final @Nullable String reportOrError) {
    final Instant ended = clock.instant();
    final long millis = Duration.between(run.started, ended).toMillis();
    run.json.put("ended", ended.toString()).put("outcome", outcome).put("millis", millis);
    if ("ok".equals(outcome)) {
      run.json.put("headline", ToolRunTracker.headline(reportOrError));
      final String branch = ToolRunTracker.proposalBranch(reportOrError);
      if (branch != null) run.json.put("branch", branch);
      if (reportOrError != null) write(run, "report.md", reportOrError, false);
    } else {
      run.json.put("error", reportOrError);
    }
    run.json
        .putObject("totals")
        .put("model_calls", run.calls.get())
        .put("prompt_tokens", run.inputTokens.get())
        .put("answer_tokens", run.outputTokens.get())
        .put("model_millis", run.modelMillis.get())
        .put("builds", run.builds.get());
    writeJson(run);
    Metrics.counter("gitagent.runs", "tool", run.tool, "outcome", outcome).increment();
    Timer.builder("gitagent.run.seconds")
        .tag("tool", run.tool)
        .register(Metrics.globalRegistry)
        .record(Duration.ofMillis(millis));
  }

  private static void writeJson(final OpenRun run) {
    try {
      write(
          run,
          "run.json",
          MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(run.json),
          false);
    } catch (IOException e) {
      fail(run, e);
    }
  }

  private static void write(
      final OpenRun run, final String name, final String text, final boolean append) {
    if (run.failed) return;
    try {
      if (append) {
        Files.writeString(
            run.dir.resolve(name),
            text,
            StandardCharsets.UTF_8,
            StandardOpenOption.CREATE,
            StandardOpenOption.APPEND);
      } else {
        Files.writeString(run.dir.resolve(name), text, StandardCharsets.UTF_8);
      }
    } catch (IOException e) {
      fail(run, e);
    }
  }

  private static void fail(final OpenRun run, final IOException e) {
    if (!run.failed) {
      run.failed = true;
      log.warn("RunRecords: can't write {} -- {}; this run isn't recorded", run.dir, e.toString());
    }
  }
}

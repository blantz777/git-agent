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

import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.Timer;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * git-agent's work metrics (Ai-router#1 phase E; cluster-build docs/Observability_Plan.md, group
 * 6), on Micrometer's global registry like {@link RunRecords}' {@code gitagent.runs}:
 *
 * <ul>
 *   <li>{@code gitagent.lane.waiting{lane}} and {@code gitagent.lane.wait{lane, tool}};
 *   <li>{@code gitagent.issues.queued{queue}}: the issues each queue saw waiting at its last read;
 *   <li>{@code gitagent.pulls.open{state}} and {@code gitagent.pulls.answers{repos, kind,
 *       outcome}};
 *   <li>{@code gitagent.app.build.rounds{type, outcome}} and {@code
 *       gitagent.app.build.duration{type, outcome}}: create_app's and enhance_app's
 *       build-and-repair per app;
 *   <li>{@code gitagent.model.calls{role, outcome}} and {@code gitagent.model.duration{role}};
 *   <li>{@code gitagent.alerts{rule, outcome}}: Grafana's alerts handled (cluster-build#13).
 * </ul>
 */
public final class AgentMeters {

  /** The open-PR states, in the order a PR is given one (the first that applies). */
  public static final List<String> PULL_STATES =
      List.of("on-hold", "needs-you", "ci-failing", "checks-pending", "open");

  private static final Map<String, AtomicInteger> GAUGES = new ConcurrentHashMap<>();

  private AgentMeters() {}

  /**
   * How long a run waited in its lane.
   *
   * @param lane the lane
   * @param tool the tool
   * @param millis how long
   */
  public static void laneWait(final String lane, final String tool, final long millis) {
    Timer.builder("gitagent.lane.wait")
        .description("Time a tool run waited for its lane")
        .tags("lane", lane, "tool", tool)
        .register(Metrics.globalRegistry)
        .record(millis, TimeUnit.MILLISECONDS);
  }

  /**
   * The issues a queue saw waiting at its last read.
   *
   * @param queue {@code ai} (the ai repos' issues), {@code app-issues} or {@code app-requests}
   * @param count how many
   */
  public static void queued(final String queue, final int count) {
    gauge("gitagent.issues.queued", "queue", queue, "Issues waiting at the queue's last read")
        .set(count);
  }

  /**
   * The ai repos' open pull requests git-agent manages, by state, at the last scan.
   *
   * @param states one state per open pull request (one of {@link #PULL_STATES})
   */
  public static void openPulls(final List<String> states) {
    for (final String state : PULL_STATES) {
      gauge("gitagent.pulls.open", "state", state, "Open pull requests at the last scan")
          .set((int) states.stream().filter(state::equals).count());
    }
  }

  /**
   * The state of one open pull request, from its labels and checks.
   *
   * @param labels its labels
   * @param checks its combined check state ({@code pending}, {@code success}, …)
   * @return one of {@link #PULL_STATES}
   */
  public static String pullState(final List<String> labels, final String checks) {
    if (labels.contains("on-hold")) return "on-hold";
    if (labels.contains("needs-you")) return "needs-you";
    if (labels.contains("ci-failing")) return "ci-failing";
    if ("pending".equals(checks)) return "checks-pending";
    return "open";
  }

  /**
   * An answer on a pull request.
   *
   * @param repos {@code ai} or {@code apps}
   * @param kind what it answered ({@code revise}, {@code ci_repair}, {@code cap}, {@code ignore})
   * @param outcome {@code revised}, {@code unchanged}, {@code failed}, {@code declined}, {@code
   *     no-log}
   */
  public static void answer(final String repos, final String kind, final String outcome) {
    Metrics.counter(
            "gitagent.pulls.answers",
            "repos",
            repos,
            "kind",
            kind.toLowerCase(Locale.ROOT),
            "outcome",
            outcome)
        .increment();
  }

  /**
   * One app's build and repair rounds in create_app or enhance_app.
   *
   * @param type the app type ({@code backend}, {@code react}, {@code react_native})
   * @param outcome the last build's status ({@code passed}, {@code failed}, {@code skipped})
   * @param rounds the repair rounds run
   * @param nanos how long the builds and repairs took
   */
  public static void appBuild(
      final String type, final String outcome, final int rounds, final long nanos) {
    final String t = type.toLowerCase(Locale.ROOT);
    final String o = outcome.toLowerCase(Locale.ROOT);
    DistributionSummary.builder("gitagent.app.build.rounds")
        .description("Repair rounds an app's build needed")
        .tags("type", t, "outcome", o)
        .register(Metrics.globalRegistry)
        .record(rounds);
    Timer.builder("gitagent.app.build.duration")
        .description("An app's builds and repair rounds")
        .tags("type", t, "outcome", o)
        .register(Metrics.globalRegistry)
        .record(nanos, TimeUnit.NANOSECONDS);
  }

  /**
   * A model call.
   *
   * @param role the model bean's role ({@code planner}, {@code coder}, {@code repair}, …)
   * @param ok whether it answered
   * @param millis how long it took
   */
  public static void modelCall(final String role, final boolean ok, final long millis) {
    Metrics.counter("gitagent.model.calls", "role", role, "outcome", ok ? "ok" : "error")
        .increment();
    Timer.builder("gitagent.model.duration")
        .description("Model calls by role")
        .tag("role", role)
        .register(Metrics.globalRegistry)
        .record(millis, TimeUnit.MILLISECONDS);
  }

  /**
   * An alert handled (cluster-build#13).
   *
   * @param rule the alert rule's title
   * @param outcome {@code diagnosed}, {@code commented}, {@code resolved}, {@code skipped} or
   *     {@code failed}
   */
  public static void alert(final String rule, final String outcome) {
    Metrics.counter("gitagent.alerts", "rule", rule, "outcome", outcome).increment();
  }

  private static AtomicInteger gauge(
      final String name, final String tag, final String value, final String description) {
    return GAUGES.computeIfAbsent(
        name + "\0" + value,
        k -> {
          final AtomicInteger v = new AtomicInteger();
          Gauge.builder(name, v, AtomicInteger::get)
              .description(description)
              .tag(tag, value)
              .strongReference(true)
              .register(Metrics.globalRegistry);
          return v;
        });
  }
}

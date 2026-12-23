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
package net.blantz.gitagent.alerts;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.langchain4j.model.chat.ChatModel;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import net.blantz.gitagent.forgejo.ForgejoClient;
import net.blantz.gitagent.forgejo.ForgejoClient.Issue;
import net.blantz.gitagent.status.AgentMeters;
import net.blantz.gitagent.status.ToolRunTracker;
import net.blantz.gitagent.tools.Prompts;
import net.blantz.gitagent.util.LlmText;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

/**
 * Turns a Grafana alert into an explained issue (cluster-build#13; plan: cluster-build
 * docs/Alert_Diagnosis_Plan.md). For each alert {@link AlertController} hands it, on its own {@code
 * alerts} thread, one at a time:
 *
 * <ol>
 *   <li>finds the alert's open issue in its repo ({@link AlertScope#repo}) by a hidden marker;
 *   <li>a resolved alert: says so on that issue;
 *   <li>a firing one: reads the service's logs (Loki) and a few series (Prometheus), has the
 *       escalation model (gpt-oss, background priority) write what happened and the likely cause,
 *       and opens an issue labelled {@code bug}, or comments on the open one. Within the quiet
 *       period after a diagnosis, or past {@code max-per-hour} model calls, it only notes the
 *       alert;
 *   <li>alerts on one host that start within {@code group-window} of the first share its issue
 *       ({@link HostGroup}): each is listed in the issue's body, with no issue or diagnosis of its
 *       own, and the group's resolves are one comment once all have resolved.
 * </ol>
 *
 * Each is a run of tool {@value #TOOL} on the status page and in the run records. Nothing is fixed:
 * the issue isn't labelled {@code git-agent}, so the job queue leaves it alone.
 */
@Component
public class AlertDiagnosis {

  /** The run's tool name. */
  static final String TOOL = "diagnose_alert";

  private static final Logger log = LoggerFactory.getLogger(AlertDiagnosis.class);
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final DateTimeFormatter WHEN =
      DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss z", Locale.ROOT)
          .withZone(ZoneId.systemDefault());

  /** Fewer warnings and errors than this: the logs are read whole instead. */
  static final int FEW_PROBLEMS = 50;

  /** The most characters of logs given to the model (its context is 32k tokens). */
  static final int MAX_LOG_CHARS = 30_000;

  /** Alerts remembered so a repeated webhook isn't handled twice. */
  private static final int MAX_SEEN = 1000;

  private static final Duration STEP = Duration.ofMinutes(5);
  private static final Duration HOUR = Duration.ofHours(1);
  private static final String FOOTER =
      "_Written by git-agent from a Grafana alert (cluster-build#13). The diagnosis is a model's"
          + " reading of the evidence below: check it._";

  private final AlertSettings settings;
  private final ForgejoClient forgejo;
  private final ChatModel model;
  private final ToolRunTracker tracker;
  private final Telemetry telemetry;
  private final Clock clock;
  private final ExecutorService worker;
  private final Set<String> seen = ConcurrentHashMap.newKeySet();
  private final Map<String, Instant> diagnosed = new ConcurrentHashMap<>();
  private final Deque<Instant> calls = new ArrayDeque<>();

  /** Each host's alert group (git-agent.alerts.group-window); only the alerts thread uses it. */
  private final Map<String, HostGroup> groups = new HashMap<>();

  /**
   * Creates the job (Spring does).
   *
   * @param settings {@code git-agent.alerts.*}
   * @param forgejo the Forgejo client
   * @param model the escalation model
   * @param tracker the run tracker
   */
  @Autowired
  public AlertDiagnosis(
      final AlertSettings settings,
      final ForgejoClient forgejo,
      @Qualifier("escalationChatModel") final ChatModel model,
      final ToolRunTracker tracker) {
    this(
        settings,
        forgejo,
        model,
        tracker,
        new Telemetry(settings.getLokiUrl(), settings.getPrometheusUrl()),
        Clock.system(ZoneId.systemDefault()),
        Executors.newSingleThreadExecutor(
            r -> {
              final Thread t = new Thread(r, "alerts");
              t.setDaemon(true);
              return t;
            }));
  }

  AlertDiagnosis(
      final AlertSettings settings,
      final ForgejoClient forgejo,
      final ChatModel model,
      final ToolRunTracker tracker,
      final Telemetry telemetry,
      final Clock clock,
      final ExecutorService worker) {
    this.settings = settings;
    this.forgejo = forgejo;
    this.model = model;
    this.tracker = tracker;
    this.telemetry = telemetry;
    this.clock = clock;
    this.worker = worker;
  }

  /**
   * Queues a notification's alerts; one already queued (same series, start and status) is left out,
   * since Grafana resends a webhook that failed.
   *
   * @param alerts the alerts
   * @return how many were queued
   */
  public int submit(final List<Alert> alerts) {
    int queued = 0;
    for (final Alert a : alerts) {
      if (seen.size() > MAX_SEEN) seen.clear();
      final String id = a.fingerprint() + "|" + a.startsAt() + "|" + a.firing() + "|" + a.key();
      if (!seen.add(id)) continue;
      worker.execute(() -> handle(a));
      queued++;
    }
    return queued;
  }

  /** Handles one alert as a tracked run; a failure is logged and counted, never thrown. */
  void handle(final Alert alert) {
    final ObjectNode args =
        JSON.createObjectNode()
            .put("rule", alert.name())
            .put("scope", alert.scope())
            .put("status", alert.firing() ? "firing" : "resolved");
    try {
      tracker.track(TOOL, args, () -> run(alert));
    } catch (Exception e) {
      log.warn("Alerts: {} failed -- {}", alert.key(), e.toString());
      AgentMeters.alert(alert.name(), "failed");
    }
  }

  /** The work for one alert; returns the run's report. */
  String run(final Alert alert) {
    final HostGroup group = group(alert);
    if (group != null) {
      return alert.firing() ? join(alert, group) : groupResolved(alert, group);
    }
    final String repo = AlertScope.repo(alert, settings);
    final String marker = "<!-- alert=" + alert.key() + " -->";
    final Issue open = find(repo, marker);
    if (!alert.firing()) return resolved(alert, repo, open);
    final Instant now = clock.instant();
    final Instant last = diagnosed.get(alert.key());
    if (open != null && last != null && last.plus(settings.getQuietPeriod()).isAfter(now)) {
      lead(alert, open);
      return noted(alert, repo, open, "diagnosed at " + WHEN.format(last));
    }
    if (!takeCall(now)) {
      final String why = "more than " + settings.getMaxPerHour() + " alerts diagnosed this hour";
      if (open != null) {
        lead(alert, open);
        return noted(alert, repo, open, why);
      }
      final Evidence ev = evidence(alert);
      final Issue made =
          forgejo.createIssue(
              repo,
              title(alert),
              body(alert, "_No diagnosis: " + why + "._", ev, marker),
              List.of(settings.getLabel()));
      lead(alert, made);
      AgentMeters.alert(alert.name(), "skipped");
      return "Filed " + made.url() + " without a diagnosis (" + why + ")";
    }
    final Evidence ev = evidence(alert);
    final String diagnosis = diagnose(alert, ev);
    diagnosed.put(alert.key(), now);
    AgentMeters.alert(alert.name(), "diagnosed");
    if (open == null) {
      final Issue made =
          forgejo.createIssue(
              repo, title(alert), body(alert, diagnosis, ev, marker), List.of(settings.getLabel()));
      lead(alert, made);
      return "Filed " + made.url() + "\n\n" + diagnosis;
    }
    lead(alert, open);
    forgejo.comment(
        repo,
        open.number(),
        "**Fired again** at "
            + when(alert.startsAt())
            + ".\n\n"
            + diagnosis
            + "\n\n"
            + ev.details()
            + "\n\n"
            + FOOTER);
    return "Commented on " + open.url() + "\n\n" + diagnosis;
  }

  /**
   * The group an alert goes with: a resolved alert, the group it is in; a firing one, its host's
   * group when it started within the window of the group's first (a member firing again much later
   * is handled on its own, since the group's issue may be closed by then).
   */
  private @Nullable HostGroup group(final Alert alert) {
    final String host = alert.host();
    if (settings.getGroupWindow().isZero()) return null;
    // An alert without a host finds none: lead() never keeps a group for it.
    final HostGroup g = groups.get(host);
    if (g == null) return null;
    if (!alert.firing()) return g.has(alert) ? g : null;
    return g.near(startOf(alert), settings.getGroupWindow()) ? g : null;
  }

  /** Makes a firing alert's issue its host's group, unless that host has a group it is in. */
  private void lead(final Alert alert, final Issue issue) {
    final String host = alert.host();
    if (host == null || settings.getGroupWindow().isZero()) return;
    groups.put(host, new HostGroup(alert, issue, startOf(alert)));
  }

  private Instant startOf(final Alert alert) {
    return alert.startsAt() == null ? clock.instant() : alert.startsAt();
  }

  /** A firing alert joins its host's issue: listed in its body (an edit, so no mail). */
  private String join(final Alert alert, final HostGroup group) {
    final Issue issue = group.issue();
    if (!group.add(alert)) {
      AgentMeters.alert(alert.name(), "grouped");
      return "Fired again; already listed on " + issue.url();
    }
    forgejo.editIssueBody(
        issue.repo(), issue.number(), group.body(settings.getGroupWindow(), AlertDiagnosis::when));
    AgentMeters.alert(alert.name(), "grouped");
    return "Listed on " + issue.url() + " with the other alerts on " + alert.host();
  }

  /** A grouped alert resolved: one comment once every alert of the group has. */
  private String groupResolved(final Alert alert, final HostGroup group) {
    final Issue issue = group.issue();
    if (!group.resolve(alert)) {
      return "Resolved (" + group.progress() + " on " + alert.host() + "); " + issue.url();
    }
    groups.remove(alert.host());
    forgejo.comment(
        issue.repo(),
        issue.number(),
        group.resolvedComment(AlertDiagnosis::when, AlertDiagnosis::minutes));
    AgentMeters.alert(alert.name(), "resolved");
    return "Resolved: every alert on " + alert.host() + "; commented on " + issue.url();
  }

  private String resolved(final Alert alert, final String repo, final @Nullable Issue open) {
    if (open == null) return "Resolved; no open issue for " + alert.key();
    final Duration fired = alert.firedFor();
    forgejo.comment(
        repo,
        open.number(),
        "**Resolved** at "
            + when(alert.endsAt())
            + (fired == null ? "" : ", after " + minutes(fired))
            + ". Close this issue when nothing more is needed.");
    AgentMeters.alert(alert.name(), "resolved");
    return "Resolved: commented on " + open.url();
  }

  private String noted(final Alert alert, final String repo, final Issue open, final String why) {
    forgejo.comment(
        repo,
        open.number(),
        "**Fired again** at "
            + when(alert.startsAt())
            + ": "
            + (alert.summary().isBlank() ? alert.name() : alert.summary())
            + ". No new diagnosis ("
            + why
            + ").");
    AgentMeters.alert(alert.name(), "commented");
    return "Noted on " + open.url() + " (" + why + ")";
  }

  /** The alert's open issue in its repo, by marker; none when Forgejo can't be read either. */
  private @Nullable Issue find(final String repo, final String marker) {
    for (final Issue i : forgejo.openIssues(repo, settings.getLabel())) {
      if (i.body() != null && i.body().contains(marker)) return i;
    }
    return null;
  }

  /** Counts a model call if the hour's cap allows it. */
  private boolean takeCall(final Instant now) {
    synchronized (calls) {
      while (!calls.isEmpty() && calls.peekFirst().plus(HOUR).isBefore(now)) calls.pollFirst();
      if (calls.size() >= settings.getMaxPerHour()) return false;
      calls.addLast(now);
      return true;
    }
  }

  /** The logs and series an alert's diagnosis reads. */
  Evidence evidence(final Alert alert) {
    final Instant end = clock.instant();
    final Instant from =
        (alert.startsAt() == null ? end : alert.startsAt()).minus(settings.getLogWindow());
    final String selector = AlertScope.logSelector(alert);
    String logsAbout = "none shipped for " + alert.scope();
    List<String> lines = List.of();
    if (selector != null) {
      try {
        lines = telemetry.logs(AlertScope.problems(selector), from, end, settings.getMaxLogLines());
        logsAbout = "warnings and errors of " + selector;
        if (lines.size() < FEW_PROBLEMS) {
          lines = telemetry.logs(selector, from, end, settings.getMaxLogLines());
          logsAbout = "all lines of " + selector;
        }
      } catch (IOException e) {
        logsAbout = "Loki couldn't be read: " + e.getMessage();
      }
    }
    final List<String> series = new ArrayList<>();
    for (final String expr : AlertScope.series(alert)) {
      String text;
      try {
        text = telemetry.series(expr, end.minus(HOUR), end, STEP);
      } catch (IOException e) {
        text = "(Prometheus couldn't be read: " + e.getMessage() + ")";
      }
      series.add(expr + "\n" + text);
    }
    return new Evidence(logsAbout, newest(lines), String.join("\n\n", series));
  }

  /** The newest lines that fit {@link #MAX_LOG_CHARS}, oldest first. */
  static List<String> newest(final List<String> lines) {
    final Deque<String> kept = new ArrayDeque<>();
    int chars = 0;
    for (int i = lines.size() - 1; i >= 0; i--) {
      chars += lines.get(i).length() + 1;
      if (chars > MAX_LOG_CHARS) break;
      kept.addFirst(lines.get(i));
    }
    return List.copyOf(kept);
  }

  private String diagnose(final Alert alert, final Evidence ev) {
    final String prompt =
        Prompts.text("alert-diagnosis/diagnose.txt")
            .formatted(
                alertText(alert),
                ev.logsAbout(),
                ev.lines().isEmpty() ? "(no lines)" : String.join("\n", ev.lines()),
                ev.series().isEmpty() ? "(none)" : ev.series());
    return LlmText.prose(model.chat(prompt)).strip();
  }

  private static String alertText(final Alert alert) {
    final StringBuilder b = new StringBuilder();
    b.append("Rule: ").append(alert.name()).append('\n');
    if (!alert.summary().isBlank()) b.append("Summary: ").append(alert.summary()).append('\n');
    b.append("Labels: ").append(alert.labelText()).append('\n');
    b.append("Started: ").append(when(alert.startsAt())).append('\n');
    if (!alert.values().isEmpty()) b.append("Values: ").append(alert.values()).append('\n');
    return b.toString().strip();
  }

  /** An issue's title: rule, scope and host. */
  static String title(final Alert alert) {
    final String host = alert.host();
    final String scope = alert.scope();
    return alert.name() + ": " + scope + (host == null || host.equals(scope) ? "" : " on " + host);
  }

  private String body(
      final Alert alert, final String diagnosis, final Evidence ev, final String marker) {
    final StringBuilder b = new StringBuilder(marker).append('\n');
    b.append("**Alert:** ").append(alert.name());
    if (!alert.summary().isBlank()) b.append(" — ").append(alert.summary());
    b.append("\n**Labels:** ").append(alert.labelText());
    b.append("\n**Started:** ").append(when(alert.startsAt()));
    if (!alert.url().isBlank())
      b.append(" · [the rule in Grafana](").append(alert.url()).append(')');
    b.append(" · [Grafana](").append(settings.getGrafanaUrl()).append(")\n\n");
    b.append(diagnosis).append("\n\n").append(ev.details()).append("\n\n").append(FOOTER);
    return b.toString();
  }

  private static String when(final @Nullable Instant t) {
    return t == null ? "an unknown time" : WHEN.format(t);
  }

  private static String minutes(final Duration d) {
    final long m = Math.max(1, Math.round(d.toSeconds() / 60.0));
    return m + (m == 1 ? " minute" : " minutes");
  }

  /** Stops the alerts thread. */
  @PreDestroy
  public void stop() {
    worker.shutdownNow();
  }

  /**
   * What a diagnosis read.
   *
   * @param logsAbout which logs, or why there are none
   * @param lines the log lines, oldest first
   * @param series the metric series, as text
   */
  record Evidence(String logsAbout, List<String> lines, String series) {

    /** Both, folded, for an issue. */
    String details() {
      return "<details><summary>Logs: "
          + lines.size()
          + " lines ("
          + logsAbout
          + ")</summary>\n\n"
          + fenced(String.join("\n", lines))
          + "\n</details>\n\n<details><summary>Metrics: the last hour, every 5 minutes</summary>"
          + "\n\n"
          + fenced(series)
          + "\n</details>";
    }

    /** A text block that no backtick run inside can close early; "(none)" for no text. */
    private static String fenced(final String text) {
      if (text.isBlank()) return "(none)";
      return "````text\n" + text.replaceAll("`{4,}", "```") + "\n````";
    }
  }
}

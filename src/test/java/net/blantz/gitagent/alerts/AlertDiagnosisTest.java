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

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.langchain4j.model.chat.ChatModel;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.TimeUnit;
import net.blantz.gitagent.forgejo.ForgejoClient;
import net.blantz.gitagent.forgejo.ForgejoClient.Issue;
import net.blantz.gitagent.status.ToolRun;
import net.blantz.gitagent.status.ToolRunTracker;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class AlertDiagnosisTest {

  private static final Instant START = Instant.parse("2026-11-25T17:00:00Z");

  private final ForgejoClient forgejo = mock(ForgejoClient.class);
  private final ChatModel model = mock(ChatModel.class);
  private final Telemetry telemetry = mock(Telemetry.class);
  private final AlertSettings settings = new AlertSettings();
  private final MutableClock clock = new MutableClock(START.plusSeconds(60));
  private final Inline worker = new Inline();
  private final ToolRunTracker tracker = new ToolRunTracker();
  private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
  private AlertDiagnosis job;

  @BeforeEach
  void setUp() throws IOException {
    Metrics.addRegistry(registry);
    settings.getRepos().put("ai-router", "Ai-router");
    settings.setMaxPerHour(2);
    job = new AlertDiagnosis(settings, forgejo, model, tracker, telemetry, clock, worker);
    when(model.chat(anyString()))
        .thenReturn("<think>hmm</think>\n### What happened\nThe router stopped.\n");
    when(telemetry.logs(anyString(), any(), any(), anyInt())).thenReturn(List.of("12:00:00  boom"));
    when(telemetry.series(anyString(), any(), any(), any())).thenReturn("{job=x}: 1 0");
    when(forgejo.openIssues(anyString(), anyString())).thenReturn(List.of());
    when(forgejo.createIssue(anyString(), anyString(), anyString(), any()))
        .thenAnswer(
            i ->
                new Issue(
                    i.getArgument(0), 7, i.getArgument(1), i.getArgument(2), List.of(), "u7"));
  }

  @AfterEach
  void tearDown() {
    Metrics.removeRegistry(registry);
  }

  /** How often alerts of {@code rule} ended with {@code outcome}. */
  private double counted(final String rule, final String outcome) {
    return registry
        .find("gitagent.alerts")
        .tags("rule", rule, "outcome", outcome)
        .counters()
        .stream()
        .mapToDouble(Counter::count)
        .sum();
  }

  private static String at(final Instant t) {
    return DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss z", Locale.ROOT)
        .withZone(ZoneId.systemDefault())
        .format(t);
  }

  private static Alert down(final boolean firing) {
    return new Alert(
        firing,
        "Service down",
        Map.of("alertname", "Service down", "service", "router", "host", "defiant"),
        "router on defiant fails its health check",
        START,
        firing ? null : START.plusSeconds(600),
        "fp",
        Map.of("A", "1"),
        "http://grafana/rule");
  }

  private Issue openIssue() {
    return new Issue(
        "Ai-router", 7, "t", "<!-- alert=service-down/router -->\nbody", List.of("bug"), "u7");
  }

  @Test
  void aFiringAlertBecomesAnIssue() {
    assertThat(job.submit(List.of(down(true)))).isEqualTo(1);

    final ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
    verify(forgejo)
        .createIssue(
            eq("Ai-router"),
            eq("Service down: router on defiant"),
            body.capture(),
            eq(List.of("bug")));
    assertThat(body.getValue())
        .startsWith("<!-- alert=service-down/router -->\n**Alert:** Service down — router on")
        .contains("[the rule in Grafana](http://grafana/rule)")
        .contains("### What happened\nThe router stopped.")
        .doesNotContain("<think>")
        .contains("12:00:00  boom", "probe_success{service=\"router\"}\n{job=x}: 1 0")
        .contains("all lines of {service=\"ai-router\"}");
    final ArgumentCaptor<String> prompt = ArgumentCaptor.forClass(String.class);
    verify(model).chat(prompt.capture());
    assertThat(prompt.getValue())
        .contains("Rule: Service down", "Values: {A=1}", "12:00:00  boom", "BEGIN METRICS");
  }

  @Test
  void aRepeatedWebhookIsDroppedAndAResolvedOneComments() {
    job.submit(List.of(down(true)));
    assertThat(job.submit(List.of(down(true)))).isZero();

    when(forgejo.openIssues("Ai-router", "bug")).thenReturn(List.of(openIssue()));
    job.submit(List.of(down(false)));
    verify(forgejo)
        .comment(
            eq("Ai-router"),
            eq(7),
            eq(
                "**Resolved** at "
                    + java.time.format.DateTimeFormatter.ofPattern(
                            "yyyy-MM-dd HH:mm:ss z", java.util.Locale.ROOT)
                        .withZone(java.time.ZoneId.systemDefault())
                        .format(START.plusSeconds(600))
                    + ", after 10 minutes. Close this issue when nothing more is needed."));
  }

  private static Alert on(
      final String rule,
      final String label,
      final String what,
      final String host,
      final Instant start,
      final Instant end) {
    final Map<String, String> labels = new java.util.HashMap<>();
    labels.put("alertname", rule);
    labels.put(label, what);
    if (host != null) labels.put("host", host);
    return new Alert(end == null, rule, labels, "", start, end, what, Map.of(), "");
  }

  @Test
  void aHostRestartSharesOneIssueAndResolvesInOneComment() {
    final Instant end = START.plusSeconds(300);
    assertThat(job.run(down(true))).startsWith("Filed u7");
    final Alert agent =
        on("Service down", "service", "git-agent", "defiant", START.plusSeconds(60), null);
    final Alert ollama =
        on("Ollama node down", "node", "ultra128", "defiant", START.minusSeconds(30), null);
    assertThat(job.run(agent)).startsWith("Listed on u7 with the other alerts on defiant");
    assertThat(job.run(ollama)).startsWith("Listed on u7");
    assertThat(job.run(agent)).startsWith("Fired again; already listed on u7");
    verify(forgejo, times(1)).createIssue(anyString(), anyString(), anyString(), any());
    verify(model, times(1)).chat(anyString());
    assertThat(counted("Service down", "grouped")).isEqualTo(2);
    assertThat(counted("Ollama node down", "grouped")).isEqualTo(1);
    final ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
    verify(forgejo, times(2)).editIssueBody(eq("Ai-router"), eq(7), body.capture());
    assertThat(body.getValue())
        .startsWith("<!-- alert=service-down/router -->")
        .contains("### Also firing on defiant", "within 10 minutes")
        .contains("- Service down: git-agent on defiant, since ")
        .contains("<!-- alert=service-down/git-agent -->")
        .contains("- Ollama node down: ultra128 on defiant, since ")
        .contains("<!-- alert=ollama-node-down/ultra128 -->");

    assertThat(
            job.run(
                on("Service down", "service", "git-agent", "defiant", START.plusSeconds(60), end)))
        .startsWith("Resolved (1 of 3 on defiant)");
    assertThat(job.run(down(false))).startsWith("Resolved (2 of 3");
    verify(forgejo, never()).comment(anyString(), anyInt(), anyString());
    assertThat(
            job.run(
                on("Ollama node down", "node", "ultra128", "defiant", START.minusSeconds(30), end)))
        .startsWith("Resolved: every alert on defiant; commented on u7");
    final ArgumentCaptor<String> comment = ArgumentCaptor.forClass(String.class);
    verify(forgejo).comment(eq("Ai-router"), eq(7), comment.capture());
    assertThat(comment.getValue())
        .startsWith(
            "**Resolved:** all 3 alerts on defiant.\n\n- Service down: router on defiant: at ")
        .contains(", after 10 minutes\n", "- Service down: git-agent on defiant: at ")
        .contains("- Ollama node down: ultra128 on defiant: at ", ", after 6 minutes\n")
        .endsWith("Close this issue when nothing more is needed.");
    assertThat(counted("Ollama node down", "resolved")).isEqualTo(1);

    // The group is gone: the next alert on the host gets its own issue.
    assertThat(job.run(agent)).startsWith("Filed u7");
  }

  @Test
  void alertsFarApartOrWithoutAHostAreOnTheirOwn() {
    job.run(down(true));
    final Alert later =
        on("Service down", "service", "spock", "defiant", START.plus(Duration.ofMinutes(15)), null);
    assertThat(job.run(later)).startsWith("Filed u7");
    final Alert hostless = on("Cloud budget spent", "repo", "Ai-router", null, null, null);
    assertThat(job.run(hostless)).startsWith("Filed u7");
    // ...and no group is kept for it either: a second one without a host is its own too.
    assertThat(job.run(on("Disk", "repo", "Ai-router", null, null, null))).startsWith("Filed u7");
    verify(forgejo, times(4)).createIssue(anyString(), anyString(), anyString(), any());
    verify(forgejo, never()).editIssueBody(anyString(), anyInt(), anyString());
    // A resolved alert the group doesn't have takes the usual way.
    assertThat(job.run(on("Disk", "service", "x", "spock", START, START.plusSeconds(60))))
        .startsWith("Resolved; no open issue");
    assertThat(
            job.run(
                on("Service down", "service", "mealie", "defiant", START, START.plusSeconds(60))))
        .startsWith("Resolved; no open issue");
  }

  @Test
  void aLoneAlertWithNoEndStillResolvesItsIssue() {
    job.run(down(true));
    final Alert noEnd =
        new Alert(
            false,
            "Service down",
            Map.of("alertname", "Service down", "service", "router", "host", "defiant"),
            "",
            START,
            null,
            "fp",
            Map.of(),
            "");
    assertThat(job.run(noEnd)).startsWith("Resolved: every alert on defiant");
    verify(forgejo)
        .comment(
            eq("Ai-router"),
            eq(7),
            eq("**Resolved** at an unknown time. Close this issue when nothing more is needed."));
  }

  @Test
  void groupsWithAnUnknownEndAndNoIssueText() {
    final Issue bare = new Issue("cluster-build", 3, "t", null, List.of(), "u3");
    final Alert first = on("Disk", "service", "qdrant", "nas", null, null);
    final HostGroup group = new HostGroup(first, bare, START);
    assertThat(group.body(Duration.ofMinutes(10), t -> "then")).isEmpty();
    group.add(on("Disk", "service", "grafana", "nas", START, null));
    assertThat(group.body(Duration.ofMinutes(10), t -> "then"))
        .startsWith("### Also firing on nas")
        .contains("- Disk: grafana on nas, since then");
    final Alert noEnd =
        new Alert(
            false,
            "Disk",
            Map.of("service", "grafana", "host", "nas"),
            "",
            START,
            null,
            "grafana",
            Map.of(),
            "");
    assertThat(group.resolve(noEnd)).isFalse();
    assertThat(group.resolve(on("Disk", "service", "qdrant", "nas", START, START.plusSeconds(60))))
        .isTrue();
    assertThat(group.resolvedComment(t -> "then", d -> d.toMinutes() + "m"))
        .contains("- Disk: qdrant on nas: at then, after 1m\n")
        .contains("- Disk: grafana on nas: at then\n");
  }

  @Test
  void groupingCanBeTurnedOff() {
    settings.setGroupWindow(Duration.ZERO);
    job.run(down(true));
    job.run(on("Service down", "service", "spock", "defiant", START, null));
    verify(forgejo, times(2)).createIssue(anyString(), anyString(), anyString(), any());
    assertThat(settings.getGroupWindow()).isZero();
  }

  @Test
  void aResolvedAlertWithoutAnIssueDoesNothing() {
    assertThat(job.run(down(false))).startsWith("Resolved; no open issue");
    verify(forgejo, never()).comment(anyString(), anyInt(), anyString());
  }

  @Test
  void firingAgainCommentsWithANewDiagnosisThenOnlyNotesItInTheQuietPeriod() {
    settings.setGroupWindow(Duration.ZERO);
    when(forgejo.openIssues("Ai-router", "bug")).thenReturn(List.of(openIssue()));
    assertThat(job.run(down(true))).startsWith("Commented on u7");
    assertThat(job.run(down(true))).startsWith("Noted on u7");
    verify(model, times(1)).chat(anyString());
    final ArgumentCaptor<String> comments = ArgumentCaptor.forClass(String.class);
    verify(forgejo, times(2)).comment(eq("Ai-router"), eq(7), comments.capture());
    assertThat(comments.getAllValues().get(0))
        .startsWith("**Fired again** at ")
        .contains("<details>");
    assertThat(comments.getAllValues().get(1)).contains("No new diagnosis (diagnosed at ");

    clock.now = clock.now.plus(Duration.ofHours(13));
    assertThat(job.run(down(true))).startsWith("Commented on u7");
  }

  @Test
  void pastTheHourlyCapNoModelIsAsked() {
    settings.setGroupWindow(Duration.ZERO);
    final Alert other =
        new Alert(
            true, "Disk almost full", Map.of("host", "nas"), "", null, null, "", Map.of(), "");
    job.run(down(true));
    job.run(other);
    assertThat(
            job.run(
                new Alert(
                    true, "Memory", Map.of("host", "m2max"), "", START, null, "", Map.of(), "")))
        .startsWith("Filed u7 without a diagnosis");
    verify(model, times(2)).chat(anyString());

    when(forgejo.openIssues("cluster-build", "bug"))
        .thenReturn(
            List.of(
                new Issue("cluster-build", 9, "t", null, List.of(), "u9"),
                new Issue(
                    "cluster-build", 8, "t", "<!-- alert=memory/m2max -->", List.of(), "u8")));
    assertThat(
            job.run(
                new Alert(
                    true, "Memory", Map.of("host", "m2max"), "", START, null, "", Map.of(), "")))
        .startsWith("Noted on u8 (more than 2 alerts");

    clock.now = clock.now.plus(Duration.ofMinutes(61));
    assertThat(job.run(other)).startsWith("Filed u7\n");
  }

  @Test
  void manyWarningsAreEnoughAndUnreadableSourcesAreSaid() throws IOException {
    final List<String> many = new ArrayList<>();
    for (int i = 0; i < AlertDiagnosis.FEW_PROBLEMS; i++) many.add("w" + i);
    when(telemetry.logs(
            eq("{service=\"ai-router\", level=~\"warn|warning|error\"}"), any(), any(), anyInt()))
        .thenReturn(many);
    final AlertDiagnosis.Evidence ev = job.evidence(down(true));
    assertThat(ev.logsAbout()).startsWith("warnings and errors of");
    assertThat(ev.lines()).hasSize(AlertDiagnosis.FEW_PROBLEMS);

    when(telemetry.logs(anyString(), any(), any(), anyInt()))
        .thenThrow(new IOException("HTTP 502"));
    when(telemetry.series(anyString(), any(), any(), any())).thenThrow(new IOException("refused"));
    final AlertDiagnosis.Evidence broken = job.evidence(down(true));
    assertThat(broken.logsAbout()).isEqualTo("Loki couldn't be read: HTTP 502");
    assertThat(broken.series()).contains("(Prometheus couldn't be read: refused)");

    final Alert nothing = new Alert(true, "x", Map.of(), "", null, null, "", Map.of(), "");
    final AlertDiagnosis.Evidence none = job.evidence(nothing);
    assertThat(none.logsAbout()).isEqualTo("none shipped for all");
    assertThat(none.details())
        .contains("Logs: 0 lines")
        .contains("</summary>\n\n(none)\n</details>")
        .doesNotContain("````text\n\n````");
  }

  @Test
  void theNewestLogsThatFit() {
    final String line = "y".repeat(999);
    final List<String> lines = new ArrayList<>();
    for (int i = 0; i < 40; i++) lines.add(i + line);
    final List<String> kept = AlertDiagnosis.newest(lines);
    assertThat(kept).hasSizeBetween(20, 39).last().isEqualTo("39" + line);
    assertThat(kept.stream().mapToInt(l -> l.length() + 1).sum())
        .isLessThanOrEqualTo(AlertDiagnosis.MAX_LOG_CHARS);
  }

  @Test
  void aFailedRunIsCountedNotThrown() {
    when(forgejo.openIssues(anyString(), anyString())).thenThrow(new IllegalStateException("down"));
    job.handle(down(true));
    verify(forgejo, never()).createIssue(anyString(), anyString(), anyString(), any());
    assertThat(counted("Service down", "failed")).isEqualTo(1);
  }

  @Test
  void titlesAndTheThread() {
    assertThat(
            AlertDiagnosis.title(
                new Alert(true, "Disk", Map.of("host", "nas"), "", null, null, "", Map.of(), "")))
        .isEqualTo("Disk: nas");
    assertThat(
            AlertDiagnosis.title(
                new Alert(
                    true, "Down", Map.of("service", "spock"), "", null, null, "", Map.of(), "")))
        .isEqualTo("Down: spock");
    job.stop();
    assertThat(worker.isShutdown()).isTrue();
  }

  private static Alert agent() {
    return on("Service down", "service", "git-agent", "defiant", START.plusSeconds(60), null);
  }

  @Test
  void eachAlertIsATrackedRunAndCounted() {
    job.submit(List.of(down(true)));
    job.submit(List.of(down(false)));
    assertThat(
            tracker.recent().stream()
                .map(r -> r.tool() + " " + r.fullArgs().get("status") + ": " + r.detail()))
        .containsExactlyInAnyOrder(
            "diagnose_alert firing: Filed u7",
            "diagnose_alert resolved: Resolved: every alert on defiant; commented on u7");
    assertThat(tracker.recent()).extracting(ToolRun::outcome).containsOnly(ToolRun.OK);
    assertThat(counted("Service down", "diagnosed")).isEqualTo(1);
    assertThat(counted("Service down", "resolved")).isEqualTo(1);
  }

  @Test
  void aCommentedAlertLeadsItsHostsGroup() {
    when(forgejo.openIssues("Ai-router", "bug")).thenReturn(List.of(openIssue()));
    assertThat(job.run(down(true))).startsWith("Commented on u7");
    assertThat(job.run(agent())).isEqualTo("Listed on u7 with the other alerts on defiant");
  }

  @Test
  void aNotedAlertInTheQuietPeriodLeadsItsHostsGroup() {
    when(forgejo.openIssues("Ai-router", "bug")).thenReturn(List.of(openIssue()));
    job.run(down(true));
    assertThat(job.run(down(false))).startsWith("Resolved: every alert on defiant");
    assertThat(job.run(down(true))).startsWith("Noted on u7 (diagnosed at ");
    assertThat(job.run(agent())).isEqualTo("Listed on u7 with the other alerts on defiant");
    verify(model, times(1)).chat(anyString());
  }

  @Test
  void anAlertPastTheCapLeadsItsHostsGroupWithOrWithoutAnIssue() {
    settings.setMaxPerHour(0);
    assertThat(job.run(down(true)))
        .isEqualTo("Filed u7 without a diagnosis (more than 0 alerts diagnosed this hour)");
    assertThat(job.run(agent())).startsWith("Listed on u7");
    assertThat(counted("Service down", "skipped")).isEqualTo(1);

    final AlertDiagnosis fresh =
        new AlertDiagnosis(settings, forgejo, model, tracker, telemetry, clock, worker);
    when(forgejo.openIssues("Ai-router", "bug")).thenReturn(List.of(openIssue()));
    assertThat(fresh.run(down(true)))
        .isEqualTo("Noted on u7 (more than 0 alerts diagnosed this hour)");
    assertThat(fresh.run(agent())).startsWith("Listed on u7");
    verify(model, never()).chat(anyString());
  }

  @Test
  void aLeaderWithoutAStartIsTimedFromNow() {
    final Alert noStart =
        on("Ollama node down", "node", "ultra128", "defiant", null, null); // now: START + 1 min
    assertThat(job.run(noStart)).startsWith("Filed u7");
    assertThat(job.run(on("Service down", "service", "spock", "defiant", START, null)))
        .startsWith("Listed on u7");
  }

  @Test
  void aResolvedAlertOutsideTheGroupIsNotJoinedEvenWhenNear() {
    job.run(down(true));
    assertThat(
            job.run(
                on("Service down", "service", "mealie", "defiant", START, START.plusSeconds(60))))
        .isEqualTo("Resolved; no open issue for service-down/mealie");
    verify(forgejo, never()).editIssueBody(anyString(), anyInt(), anyString());
  }

  @Test
  void turningGroupingOffOrOnTakesEffectAtOnce() {
    job.run(down(true));
    settings.setGroupWindow(Duration.ZERO);
    assertThat(job.run(on("Service down", "service", "spock", "defiant", START, null)))
        .startsWith("Filed u7\n");

    final AlertDiagnosis fresh =
        new AlertDiagnosis(settings, forgejo, model, tracker, telemetry, clock, worker);
    fresh.run(down(true));
    settings.setGroupWindow(Duration.ofMinutes(10));
    clock.now = clock.now.plus(Duration.ofHours(2)); // past the hourly cap
    assertThat(fresh.run(on("Service down", "service", "spock", "defiant", START, null)))
        .startsWith("Filed u7\n");
    verify(forgejo, never()).editIssueBody(anyString(), anyInt(), anyString());
  }

  @Test
  void aLoneResolvedAlertCommentsWithItsDuration() {
    settings.setGroupWindow(Duration.ZERO);
    when(forgejo.openIssues("Ai-router", "bug")).thenReturn(List.of(openIssue()));
    final Alert minute =
        new Alert(
            false,
            "Service down",
            Map.of("service", "router", "host", "defiant"),
            "",
            START,
            START.plusSeconds(60),
            "fp",
            Map.of(),
            "");
    assertThat(job.run(minute)).isEqualTo("Resolved: commented on u7");
    final Alert noEnd =
        new Alert(
            false,
            "Service down",
            Map.of("service", "router", "host", "defiant"),
            "",
            START,
            null,
            "fp",
            Map.of(),
            "");
    assertThat(job.run(noEnd)).isEqualTo("Resolved: commented on u7");
    final ArgumentCaptor<String> comments = ArgumentCaptor.forClass(String.class);
    verify(forgejo, times(2)).comment(eq("Ai-router"), eq(7), comments.capture());
    assertThat(comments.getAllValues())
        .containsExactly(
            "**Resolved** at "
                + at(START.plusSeconds(60))
                + ", after 1 minute. Close this issue when nothing more is needed.",
            "**Resolved** at an unknown time. Close this issue when nothing more is needed.");
    assertThat(counted("Service down", "resolved")).isEqualTo(2);
  }

  @Test
  void aNoteNamesTheSummaryElseTheRule() {
    settings.setMaxPerHour(0);
    settings.setGroupWindow(Duration.ZERO);
    when(forgejo.openIssues("Ai-router", "bug")).thenReturn(List.of(openIssue()));
    when(forgejo.openIssues("cluster-build", "bug"))
        .thenReturn(
            List.of(
                new Issue(
                    "cluster-build", 8, "t", "<!-- alert=memory/m2max -->", List.of(), "u8")));
    job.run(down(true));
    job.run(new Alert(true, "Memory", Map.of("host", "m2max"), " ", null, null, "", Map.of(), ""));
    verify(forgejo)
        .comment(
            "Ai-router",
            7,
            "**Fired again** at "
                + at(START)
                + ": router on defiant fails its health check. No new diagnosis (more than 0"
                + " alerts diagnosed this hour).");
    verify(forgejo)
        .comment(
            "cluster-build",
            8,
            "**Fired again** at an unknown time: Memory. No new diagnosis (more than 0 alerts"
                + " diagnosed this hour).");
    assertThat(counted("Service down", "commented")).isEqualTo(1);
    assertThat(counted("Memory", "commented")).isEqualTo(1);
  }

  @Test
  void thePromptCarriesTheAlertLogsAndSeries() {
    job.run(down(true));
    final ArgumentCaptor<String> prompt = ArgumentCaptor.forClass(String.class);
    verify(model).chat(prompt.capture());
    assertThat(prompt.getValue())
        .contains(
            "BEGIN ALERT\nRule: Service down\nSummary: router on defiant fails its health check\n"
                + "Labels: ")
        .contains("\nStarted: " + at(START) + "\nValues: {A=1}\nEND ALERT")
        .contains(
            "BEGIN LOGS (all lines of {service=\"ai-router\"}, oldest first)\n12:00:00  boom\n"
                + "END LOGS")
        .contains(
            "oldest first)\nprobe_success{service=\"router\"}\n{job=x}: 1 0\n\n"
                + "macos_memory_pressure_level{host=\"defiant\"}\n{job=x}: 1 0\n\n");
  }

  @Test
  void aBareAlertsPromptAndIssueSayWhatIsMissing() throws IOException {
    final Alert bare = new Alert(true, "x", Map.of(), " ", null, null, "", Map.of(), " ");
    assertThat(AlertScope.series(bare)).isEmpty();
    when(model.chat(anyString())).thenReturn("Unclear.");
    assertThat(job.run(bare)).isEqualTo("Filed u7\n\nUnclear.");
    final ArgumentCaptor<String> prompt = ArgumentCaptor.forClass(String.class);
    verify(model).chat(prompt.capture());
    assertThat(prompt.getValue())
        .contains("BEGIN ALERT\nRule: x\nLabels: \nStarted: an unknown time\nEND ALERT")
        .contains("BEGIN LOGS (none shipped for all, oldest first)\n(no lines)\nEND LOGS")
        .contains("oldest first)\n(none)\nEND METRICS");
    final ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
    verify(forgejo).createIssue(eq("cluster-build"), eq("x: all"), body.capture(), any());
    assertThat(body.getValue())
        .startsWith(
            "<!-- alert=x/all -->\n**Alert:** x\n**Labels:** \n**Started:** an unknown time"
                + " · [Grafana](http://synology.blantz.net:3340)\n\nUnclear.\n\n<details>");
  }

  @Test
  void theLogsAreReadFromTheWindowBeforeTheStart() throws IOException {
    job.evidence(down(true));
    verify(telemetry)
        .logs(
            "{service=\"ai-router\"}",
            START.minus(settings.getLogWindow()),
            clock.now,
            settings.getMaxLogLines());
    job.evidence(
        new Alert(true, "x", Map.of("service", "router"), "", null, null, "", Map.of(), ""));
    verify(telemetry)
        .logs(
            "{service=\"ai-router\"}",
            clock.now.minus(settings.getLogWindow()),
            clock.now,
            settings.getMaxLogLines());
  }

  @Test
  void logsThatExactlyFitAreAllKept() {
    final List<String> lines = new ArrayList<>();
    for (int i = 0; i < 30; i++) lines.add("z".repeat(999));
    assertThat(AlertDiagnosis.MAX_LOG_CHARS).isEqualTo(30 * 1000);
    assertThat(AlertDiagnosis.newest(lines)).hasSize(30);
    lines.add("z");
    assertThat(AlertDiagnosis.newest(lines)).hasSize(30).last().isEqualTo("z");
  }

  @Test
  void theMemoryOfQueuedAlertsIsBoundedAt1000() {
    final List<Runnable> queued = new ArrayList<>();
    final AlertDiagnosis counting =
        new AlertDiagnosis(
            settings,
            forgejo,
            model,
            tracker,
            telemetry,
            clock,
            new Inline() {
              @Override
              public void execute(final Runnable command) {
                queued.add(command);
              }
            });
    final List<Alert> alerts = new ArrayList<>();
    for (int i = 0; i <= 1000; i++) {
      alerts.add(new Alert(true, "x", Map.of(), "", null, null, "fp" + i, Map.of(), ""));
    }
    assertThat(counting.submit(alerts.subList(0, 1000))).isEqualTo(1000);
    // 1000 remembered: a repeat is still dropped.
    assertThat(counting.submit(List.of(alerts.get(0)))).isZero();
    assertThat(counting.submit(List.of(alerts.get(1000)))).isEqualTo(1);
    // Past 1000 the memory starts over, so an old one is queued again.
    assertThat(counting.submit(List.of(alerts.get(0)))).isEqualTo(1);
    assertThat(queued).hasSize(1002);
  }

  @Test
  void alertsAreHandledOnTheirOwnDaemonThread() throws Exception {
    final java.util.concurrent.CompletableFuture<Thread> ran =
        new java.util.concurrent.CompletableFuture<>();
    when(forgejo.openIssues(anyString(), anyString()))
        .thenAnswer(
            i -> {
              ran.complete(Thread.currentThread());
              return List.of();
            });
    final AlertDiagnosis real = new AlertDiagnosis(settings, forgejo, model, tracker);
    try {
      assertThat(real.submit(List.of(down(true)))).isEqualTo(1);
      final Thread t = ran.get(10, TimeUnit.SECONDS);
      assertThat(t.getName()).isEqualTo("alerts");
      assertThat(t.isDaemon()).isTrue();
    } finally {
      real.stop();
    }
  }

  /** Runs each task at once, on the caller's thread. */
  private static class Inline extends AbstractExecutorService {
    private boolean down;

    @Override
    public void execute(final Runnable command) {
      command.run();
    }

    @Override
    public void shutdown() {
      down = true;
    }

    @Override
    public List<Runnable> shutdownNow() {
      down = true;
      return List.of();
    }

    @Override
    public boolean isShutdown() {
      return down;
    }

    @Override
    public boolean isTerminated() {
      return down;
    }

    @Override
    public boolean awaitTermination(final long timeout, final TimeUnit unit) {
      return true;
    }
  }

  /** A clock the test moves. */
  private static final class MutableClock extends Clock {
    private Instant now;

    MutableClock(final Instant now) {
      this.now = now;
    }

    @Override
    public java.time.ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(final java.time.ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return now;
    }
  }
}

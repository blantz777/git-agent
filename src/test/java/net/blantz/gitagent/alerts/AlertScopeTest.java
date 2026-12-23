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

import java.util.Map;
import org.junit.jupiter.api.Test;

class AlertScopeTest {

  private static Alert alert(final String name, final Map<String, String> labels) {
    return new Alert(true, name, labels, "", null, null, "", Map.of(), "");
  }

  private static AlertSettings settings() {
    final AlertSettings s = new AlertSettings();
    s.getRepos().put("ai-router", "Ai-router");
    s.getRepos().put("spock", "spock");
    return s;
  }

  @Test
  void aServiceInLokiByItsName() {
    final Alert probe = alert("Service down", Map.of("service", "router", "host", "defiant"));
    assertThat(AlertScope.service(probe)).isEqualTo("ai-router");
    assertThat(AlertScope.logSelector(probe)).isEqualTo("{service=\"ai-router\"}");
    assertThat(AlertScope.problems("{service=\"ai-router\"}"))
        .isEqualTo("{service=\"ai-router\", level=~\"warn|warning|error\"}");
    assertThat(AlertScope.repo(probe, settings())).isEqualTo("Ai-router");
    assertThat(AlertScope.series(probe))
        .containsExactly(
            "probe_success{service=\"router\"}",
            "macos_memory_pressure_level{host=\"defiant\"}",
            "1 - node_filesystem_avail_bytes{host=\"defiant\", mountpoint=\"/System/Volumes/Data\"}"
                + " / node_filesystem_size_bytes{host=\"defiant\","
                + " mountpoint=\"/System/Volumes/Data\"}");
  }

  @Test
  void anOllamaOnAShippingHostOrJustTheHost() {
    // The router's metric: its job, application and host come with the node.
    final Alert ollama =
        alert(
            "Ollama node down",
            Map.of(
                "node",
                "ultra128",
                "job",
                "ai-router",
                "application",
                "ai-router",
                "host",
                "defiant"));
    assertThat(AlertScope.service(ollama)).isEqualTo("ultra128");
    assertThat(AlertScope.logSelector(ollama)).isEqualTo("{service=\"ollama\", host=\"defiant\"}");
    assertThat(AlertScope.series(ollama)).containsExactly("ollama_up{node=\"ultra128\"}");
    assertThat(AlertScope.repo(ollama, settings())).isEqualTo("cluster-build");
    final Alert m2 = alert("Ollama node down", Map.of("node", "m2max", "host", "defiant"));
    assertThat(AlertScope.logSelector(m2)).isNull();
    assertThat(AlertScope.logSelector(alert("x", Map.of("node", " ", "host", "mini3"))))
        .isEqualTo("{host=\"mini3\"}");
    final Alert probe =
        alert("Service down", Map.of("service", "ollama-ultra128", "host", "defiant"));
    assertThat(AlertScope.logSelector(probe)).isEqualTo("{service=\"ollama\", host=\"defiant\"}");
    final Alert remote =
        alert("Service down", Map.of("service", "ollama-ultra64", "host", "ultra64"));
    assertThat(AlertScope.logSelector(remote)).isNull();
    // A service that is no Ollama and ships no logs: the host's logs, not an Ollama selector.
    assertThat(AlertScope.logSelector(alert("x", Map.of("service", "other", "host", "defiant"))))
        .isEqualTo("{host=\"defiant\"}");
    final Alert noHost = alert("x", Map.of("service", "ollama-m2max"));
    assertThat(AlertScope.logSelector(noHost)).isNull();
    assertThat(AlertScope.repo(remote, settings())).isEqualTo("cluster-build");
  }

  @Test
  void anAlertWithoutAServiceGoesToTheDefaultRepoEvenIfAnEntryHasNoKey() {
    final AlertSettings s = settings();
    s.getRepos().put(null, "wrong");
    assertThat(AlertScope.repo(alert("x", Map.of("host", "defiant")), s))
        .isEqualTo(s.getDefaultRepo());
  }

  @Test
  void aJobsSeriesAndARulesOwnRepo() {
    final Alert scrape = alert("Metrics scrape down", Map.of("job", "spock", "instance", "x"));
    assertThat(AlertScope.series(scrape))
        .containsExactly(
            "up{job=\"spock\"}",
            "changes(process_start_time_seconds{job=\"spock\"}[15m])",
            "jvm_memory_used_bytes{job=\"spock\", area=\"heap\"}");
    assertThat(AlertScope.repo(scrape, settings())).isEqualTo("spock");
    final Alert app = alert("x", Map.of("application", "git-agent"));
    assertThat(AlertScope.series(app)).first().isEqualTo("up{job=\"git-agent\"}");

    final Alert budget = alert("Cloud budget spent", Map.of("repo", "Ai-router"));
    assertThat(AlertScope.repo(budget, settings())).isEqualTo("Ai-router");
    assertThat(AlertScope.service(budget)).isNull();
    assertThat(AlertScope.logSelector(budget)).isNull();
    assertThat(AlertScope.series(budget)).isEmpty();
    assertThat(AlertScope.repo(alert("x", Map.of("repo", " ")), settings()))
        .isEqualTo("cluster-build");
    assertThat(AlertScope.quote("a\"b\\c")).isEqualTo("\"a\\\"b\\\\c\"");
  }
}

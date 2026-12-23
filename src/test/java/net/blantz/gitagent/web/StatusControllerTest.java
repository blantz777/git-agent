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
package net.blantz.gitagent.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import net.blantz.gitagent.config.GitAgentProperties;
import net.blantz.gitagent.config.OllamaHealthIndicator;
import net.blantz.gitagent.mcp.GitAgentMcpTools;
import net.blantz.gitagent.status.ToolRun;
import net.blantz.gitagent.status.ToolRunTracker;
import net.blantz.mcp.api.ToolDefinition;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.health.contributor.Health;

@SuppressWarnings("unchecked")
class StatusControllerTest {

  GitAgentProperties props = new GitAgentProperties();
  OllamaHealthIndicator health = mock(OllamaHealthIndicator.class);
  GitAgentMcpTools tools = mock(GitAgentMcpTools.class);
  ToolRunTracker tracker = new ToolRunTracker();

  @BeforeEach
  void setUp() {
    props.setWorkspace("/ws");
    props.setRepos(Map.of("demo", "ssh://host/demo.git"));
    ToolDefinition def = mock(ToolDefinition.class);
    when(def.name()).thenReturn("review_file");
    when(tools.toolDefinitions()).thenReturn(List.of(def));
    when(tools.mcpServerName()).thenReturn("git-agent");
    when(tools.mcpServerVersion()).thenReturn("0.0.1");
  }

  private final net.blantz.gitagent.pulls.QueueView queueView =
      new net.blantz.gitagent.pulls.QueueView();

  private StatusController controller(String base, String critic) {
    return new StatusController(
        props, health, tools, tracker, queueView, base, critic, "plan:1", 1000, "code:1", 2000,
        "crit:1", 3000, "PT10M");
  }

  private static Map<String, Object> map(Object o) {
    return (Map<String, Object>) o;
  }

  @Test
  void status_reportsServiceConfigToolsAndRuns() throws Exception {
    tracker.track("review_file", null, () -> "## Review");
    Map<String, Object> s = controller("http://a:1/", "http://b:2/").status();

    Map<String, Object> service = map(s.get("service"));
    assertThat(service)
        .containsEntry("name", "git-agent")
        .containsEntry("version", "0.0.1")
        .containsKeys("java", "now");
    assertThat((Instant) service.get("startedAt")).isBefore(Instant.now().plusSeconds(1));

    Map<String, Object> pulls = map(s.get("pulls"));
    assertThat(pulls)
        .containsEntry("enabled", false)
        .containsEntry("issues", List.of())
        .containsEntry("pulls", List.of())
        .containsKeys("issuesRead", "pullsRead");

    Map<String, Object> config = map(s.get("config"));
    Map<String, Object> roles = map(map(config.get("ollama")).get("roles"));
    assertThat(map(roles.get("planner")))
        .containsEntry("url", "http://a:1")
        .containsEntry("model", "plan:1")
        .containsEntry("numCtx", 1000);
    assertThat(map(roles.get("coder"))).containsEntry("url", "http://a:1");
    assertThat(map(roles.get("critic")))
        .containsEntry("url", "http://b:2")
        .containsEntry("model", "crit:1")
        .containsEntry("numCtx", 3000);
    assertThat(map(config.get("ollama"))).containsEntry("timeout", "PT10M");
    assertThat(map(config.get("git")))
        .containsEntry("workspace", "/ws")
        .containsEntry("repos", Map.of("demo", "ssh://host/demo.git"))
        .containsEntry("commitIdentity", "git-agent <git-agent@blantz.net>")
        .containsEntry("gitTimeout", "PT10M");
    assertThat(map(config.get("verify")))
        .containsEntry("enabled", true)
        .containsEntry("timeout", "PT15M");
    assertThat(map(config.get("limits")))
        .containsEntry("deepReviewMaxFiles", 25)
        .containsEntry("reportMaxDiffLines", 300);

    assertThat(s.get("tools")).isEqualTo(List.of("review_file"));
    Map<String, Object> runs = map(s.get("runs"));
    assertThat((List<ToolRun>) runs.get("inFlight")).isEmpty();
    assertThat((List<ToolRun>) runs.get("queued")).isEmpty();
    assertThat((List<ToolRunTracker.LaneStatus>) config.get("queue")).isEmpty();
    assertThat((List<ToolRun>) runs.get("recent"))
        .singleElement()
        .extracting(ToolRun::detail)
        .isEqualTo("Review");
  }

  @Test
  void status_includesTheSandboxCheckWhenThereIsOne() {
    StatusController c = controller("http://a:1/", "");
    assertThat(c.status()).doesNotContainKey("sandbox");
    c.setSandboxCheck(
        new net.blantz.gitagent.sandbox.SandboxSelfCheck(
            props, new net.blantz.gitagent.sandbox.TartSandbox(props)));
    assertThat(map(c.status().get("sandbox"))).containsEntry("check", "off");
  }

  @Test
  void status_blankOrNullCriticUrl_usesBaseUrl() {
    for (String critic : new String[] {"", " ", null}) {
      Map<String, Object> roles =
          map(
              map(map(controller("http://a:1", critic).status().get("config")).get("ollama"))
                  .get("roles"));
      assertThat(map(roles.get("critic"))).containsEntry("url", "http://a:1");
    }
  }

  @Test
  void ollama_reportsHealthStatusAndEndpoints() {
    when(health.health())
        .thenReturn(Health.down().withDetail("http://a:1", "missing models [x]").build());
    Map<String, Object> o = controller("http://a:1", "").ollama();
    assertThat(o).containsEntry("status", "DOWN");
    assertThat(map(o.get("endpoints"))).containsEntry("http://a:1", "missing models [x]");
  }
}

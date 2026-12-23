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

import java.lang.management.ManagementFactory;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.blantz.gitagent.config.GitAgentProperties;
import net.blantz.gitagent.config.OllamaHealthIndicator;
import net.blantz.gitagent.mcp.GitAgentMcpTools;
import net.blantz.gitagent.pulls.QueueView;
import net.blantz.gitagent.sandbox.SandboxSelfCheck;
import net.blantz.gitagent.status.ToolRunTracker;
import net.blantz.mcp.api.ToolDefinition;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.health.contributor.Health;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * JSON behind the status page ({@code static/index.html}, served at {@code /}).
 *
 * <ul>
 *   <li>{@code GET /api/status} — service identity and uptime, effective configuration, the tool
 *       list (with the queue's lanes), queued / in-flight / recent tool runs, and the pull-request
 *       flow's issue queue and open pull requests as the worker last read them. Cheap; the page
 *       polls it every few seconds.
 *   <li>{@code GET /api/status/ollama} — the {@link OllamaHealthIndicator} check (one {@code
 *       /api/tags} call per endpoint, 5 s timeout each). Polled less often.
 * </ul>
 */
@RestController
@RequestMapping(value = "/api/status", produces = MediaType.APPLICATION_JSON_VALUE)
public class StatusController {

  private final GitAgentProperties props;
  private final OllamaHealthIndicator ollamaHealth;
  private final GitAgentMcpTools tools;
  private final ToolRunTracker tracker;
  private final QueueView queueView;
  private final Map<String, Object> ollamaConfig;
  private final Instant startedAt;
  private SandboxSelfCheck sandboxCheck;

  /**
   * Creates the controller.
   *
   * @param props {@code git-agent.*} settings
   * @param ollamaHealth Ollama endpoint/model check
   * @param tools registered MCP tools
   * @param tracker tool-run history
   * @param queueView what the pull-request worker last read: waiting issues, open pull requests
   * @param baseUrl planner/coder endpoint
   * @param criticBaseUrl critic endpoint; blank means {@code baseUrl}
   * @param plannerModel planner model name
   * @param plannerNumCtx planner context window
   * @param coderModel coder model name
   * @param coderNumCtx coder context window
   * @param criticModel critic model name
   * @param criticNumCtx critic context window
   * @param timeout per-call model timeout
   */
  public StatusController(
      GitAgentProperties props,
      OllamaHealthIndicator ollamaHealth,
      GitAgentMcpTools tools,
      ToolRunTracker tracker,
      QueueView queueView,
      @Value("${ollama.base-url}") String baseUrl,
      @Value("${ollama.critic-base-url:}") String criticBaseUrl,
      @Value("${ollama.planner-model}") String plannerModel,
      @Value("${ollama.planner-num-ctx}") int plannerNumCtx,
      @Value("${ollama.coder-model}") String coderModel,
      @Value("${ollama.coder-num-ctx}") int coderNumCtx,
      @Value("${ollama.critic-model}") String criticModel,
      @Value("${ollama.critic-num-ctx}") int criticNumCtx,
      @Value("${ollama.timeout:PT10M}") String timeout) {
    this.props = props;
    this.ollamaHealth = ollamaHealth;
    this.tools = tools;
    this.tracker = tracker;
    this.queueView = queueView;
    String base = trim(baseUrl);
    String critic = criticBaseUrl == null || criticBaseUrl.isBlank() ? base : trim(criticBaseUrl);
    Map<String, Object> roles = new LinkedHashMap<>();
    roles.put("planner", role(base, plannerModel, plannerNumCtx));
    roles.put("coder", role(base, coderModel, coderNumCtx));
    roles.put("critic", role(critic, criticModel, criticNumCtx));
    this.ollamaConfig = new LinkedHashMap<>();
    ollamaConfig.put("roles", roles);
    ollamaConfig.put("timeout", timeout);
    this.startedAt = Instant.ofEpochMilli(ManagementFactory.getRuntimeMXBean().getStartTime());
  }

  /**
   * Returns the service, configuration and tool-run snapshot.
   *
   * @return JSON object with {@code service}, {@code config}, {@code tools} and {@code runs}
   */
  /**
   * Adds the sandbox's startup check to the status ({@code sandbox}).
   *
   * @param sandboxCheck the check
   */
  @org.springframework.beans.factory.annotation.Autowired(required = false)
  public void setSandboxCheck(SandboxSelfCheck sandboxCheck) {
    this.sandboxCheck = sandboxCheck;
  }

  @GetMapping
  public Map<String, Object> status() {
    Map<String, Object> service = new LinkedHashMap<>();
    service.put("name", tools.mcpServerName());
    service.put("version", tools.mcpServerVersion());
    service.put("startedAt", startedAt);
    service.put("now", Instant.now());
    service.put("java", Runtime.version().toString());

    Map<String, Object> verify = new LinkedHashMap<>();
    verify.put("enabled", props.getVerify().isEnabled());
    verify.put("command", props.getVerify().getCommand());
    verify.put("timeout", props.getVerify().getTimeout().toString());

    Map<String, Object> git = new LinkedHashMap<>();
    git.put("workspace", props.getWorkspace());
    git.put("repos", props.getRepos());
    git.put("newRepoUrlTemplate", props.getNewRepoUrlTemplate());
    git.put("commitIdentity", props.getCommitName() + " <" + props.getCommitEmail() + ">");
    git.put("gitTimeout", props.getGitTimeout().toString());

    Map<String, Object> limits = new LinkedHashMap<>();
    limits.put("deepReviewMaxFiles", props.getDeepReviewMaxFiles());
    limits.put("reportMaxDiffLines", props.getReportMaxDiffLines());

    Map<String, Object> config = new LinkedHashMap<>();
    config.put("ollama", ollamaConfig);
    config.put("git", git);
    config.put("verify", verify);
    config.put("limits", limits);
    config.put("queue", tracker.lanes());

    List<String> toolNames = new ArrayList<>();
    for (ToolDefinition t : tools.toolDefinitions()) {
      toolNames.add(t.name());
    }

    Map<String, Object> runs = new LinkedHashMap<>();
    runs.put("inFlight", tracker.inFlight());
    runs.put("queued", tracker.queued());
    runs.put("recent", tracker.recent());

    Map<String, Object> out = new LinkedHashMap<>();
    out.put("service", service);
    out.put("config", config);
    out.put("tools", toolNames);
    out.put("runs", runs);
    if (sandboxCheck != null) {
      out.put("sandbox", sandboxCheck.status());
    }
    Map<String, Object> pulls = new LinkedHashMap<>(queueView.view());
    pulls.put("enabled", props.getPulls().isEnabled());
    out.put("pulls", pulls);
    return out;
  }

  /**
   * Checks each Ollama endpoint now.
   *
   * @return {@code {"status":"UP"|"DOWN","endpoints":{url: "ok" | problem}}}
   */
  @GetMapping("/ollama")
  public Map<String, Object> ollama() {
    Health h = ollamaHealth.health();
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("status", h.getStatus().getCode());
    out.put("endpoints", h.getDetails());
    return out;
  }

  private static Map<String, Object> role(String url, String model, int numCtx) {
    Map<String, Object> r = new LinkedHashMap<>();
    r.put("url", url);
    r.put("model", model);
    r.put("numCtx", numCtx);
    return r;
  }

  private static String trim(String url) {
    return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
  }
}

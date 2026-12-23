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
package net.blantz.gitagent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.forwardedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.file.Path;
import net.blantz.gitagent.mcp.GitAgentMcpTools;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(
    properties = {
      // Closed local port: the startup Ollama check fails fast without touching the network.
      "ollama.base-url=http://127.0.0.1:1",
      "ollama.critic-base-url=http://127.0.0.1:1",
      "git-agent.ssh-key=/dev/null",
      // No VMs from the context test: the sandbox (on in production) stays off here.
      "git-agent.sandbox.enabled=false",
      "git-agent.repos.test-repo=git@localhost:test/test.git",
      // Never the real Forgejo: this app would otherwise work the real issue queue (it claimed
      // ai/spock#9 from a CI run on 2026-11-20).
      "git-agent.pulls.enabled=false",
      "git-agent.forgejo.token-file=",
      "git-agent.forgejo.url=http://127.0.0.1:1",
      // Never the real run kit's folder: the disk prune would delete its old runs.
      "git-agent.prune.enabled=false",
      "git-agent.prune.runs-dir="
    })
class GitAgentApplicationTest {

  @TempDir static Path workspace;

  @DynamicPropertySource
  static void workspace(DynamicPropertyRegistry registry) {
    registry.add("git-agent.workspace", () -> workspace.toString());
    // Never the real records folder: the context's RepairCounts would let any later test's repairs
    // count in the service's repair-counts.json (a test's "a" did, 2026-11-23).
    registry.add("git-agent.records.dir", () -> workspace.resolve("records").toString());
  }

  @Autowired GitAgentMcpTools tools;
  @Autowired net.blantz.gitagent.pulls.IssueQueue issueQueue;
  @Autowired MockMvc mvc;

  @Test
  void theTestAppNeverReachesTheRealIssueQueue() {
    assertThat(issueQueue.enabled()).isFalse();
  }

  @Test
  void contextLoads() {
    assertThat(tools.toolDefinitions()).hasSize(14);
    assertThat(workspace.resolve("repos")).isDirectory();
  }

  @Test
  void statusPageAndApi() throws Exception {
    mvc.perform(get("/")).andExpect(status().isOk()).andExpect(forwardedUrl("index.html"));
    mvc.perform(get("/index.html"))
        .andExpect(status().isOk())
        .andExpect(content().string(org.hamcrest.Matchers.containsString("api/status")));
    mvc.perform(get("/api/status"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.service.name").value("git-agent"))
        .andExpect(jsonPath("$.service.startedAt").isString())
        .andExpect(jsonPath("$.config.ollama.roles.critic.url").value("http://127.0.0.1:1"))
        .andExpect(jsonPath("$.tools.length()").value(14))
        .andExpect(jsonPath("$.runs.recent").isArray());
    mvc.perform(get("/api/status/ollama"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("DOWN"))
        .andExpect(jsonPath("$.endpoints['http://127.0.0.1:1']").isString());
  }
}

package com.lantz.gitagent;

import static org.assertj.core.api.Assertions.assertThat;

import com.lantz.gitagent.mcp.GitAgentMcpTools;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;

@SpringBootTest
@TestPropertySource(
    properties = {
      // Closed local port: the startup Ollama check fails fast without touching the network.
      "ollama.base-url=http://127.0.0.1:1",
      "ollama.critic-base-url=http://127.0.0.1:1",
      "git-agent.ssh-key=/dev/null",
      "git-agent.repos.test-repo=git@localhost:test/test.git"
    })
class GitAgentApplicationTest {

  @TempDir static Path workspace;

  @DynamicPropertySource
  static void workspace(DynamicPropertyRegistry registry) {
    registry.add("git-agent.workspace", () -> workspace.toString());
  }

  @Autowired GitAgentMcpTools tools;

  @Test
  void contextLoads() {
    assertThat(tools.toolDefinitions()).hasSize(7);
    assertThat(workspace.resolve("repos")).isDirectory();
  }
}

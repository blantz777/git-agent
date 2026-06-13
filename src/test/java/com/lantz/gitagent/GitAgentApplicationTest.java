package com.lantz.gitagent;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestPropertySource;

@SpringBootTest
@TestPropertySource(
    properties = {
      "ollama.base-url=http://localhost:11434",
      "git-agent.workspace=/tmp/git-agent-test",
      "git-agent.ssh-key=/dev/null",
      "git-agent.repos.test-repo=git@localhost:test/test.git"
    })
class GitAgentApplicationTest {

  @Test
  void contextLoads() {}
}

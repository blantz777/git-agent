package com.lantz.gitagent.pulls;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lantz.gitagent.config.GitAgentProperties;
import com.lantz.gitagent.forgejo.ForgejoClient;
import com.lantz.gitagent.forgejo.ForgejoClient.PullInfo;
import com.lantz.gitagent.forgejo.ForgejoException;
import java.util.LinkedHashMap;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class PullToolsTest {

  private static final ObjectMapper JSON = new ObjectMapper();
  private final GitAgentProperties props = new GitAgentProperties();
  private final ForgejoClient forgejo = mock(ForgejoClient.class);
  private final PullTools tools = new PullTools(props, forgejo);

  private static final PullInfo PR =
      new PullInfo(
          "spock",
          8,
          "fix",
          "report",
          "git-agent/x",
          "abc",
          "master",
          List.of("git-agent", "needs-you"),
          "u8");

  @BeforeEach
  void setUp() {
    LinkedHashMap<String, String> repos = new LinkedHashMap<>();
    repos.put("spock", "ssh://h/ai/spock.git");
    repos.put("router", "ssh://h/ai/Ai-router.git");
    props.setRepos(repos);
  }

  private static JsonNode json(String text) throws Exception {
    return JSON.readTree(text);
  }

  @Test
  void listsGitAgentsOpenPullsWithTheirChecks() throws Exception {
    when(forgejo.openPulls("spock")).thenReturn(List.of(PR));
    when(forgejo.checks("spock", "abc")).thenReturn("success");
    when(forgejo.openPulls("Ai-router")).thenThrow(new ForgejoException("down", 0, null));

    JsonNode all = json(tools.listPulls(""));

    JsonNode pull = all.path("pulls").get(0);
    assertThat(pull.path("repo").asText()).isEqualTo("spock");
    assertThat(pull.path("number").asInt()).isEqualTo(8);
    assertThat(pull.path("title").asText()).isEqualTo("fix");
    assertThat(pull.path("base").asText()).isEqualTo("master");
    assertThat(pull.path("checks").asText()).isEqualTo("success");
    assertThat(pull.path("labels").toString()).isEqualTo("[\"git-agent\",\"needs-you\"]");
    assertThat(pull.path("url").asText()).isEqualTo("u8");
    assertThat(all.path("errors").get(0).path("repo").asText()).isEqualTo("router");

    JsonNode one = json(tools.listPulls("spock"));
    assertThat(one.path("pulls")).hasSize(1);
    assertThat(one.has("errors")).isFalse();
    assertThat(json(tools.listPulls("nope")).path("error").asText()).contains("Unknown repo");
  }

  @Test
  void closesOneOfGitAgentsPullsAndItsBranch() throws Exception {
    when(forgejo.openPulls("spock")).thenReturn(List.of(PR));
    when(forgejo.deleteForkBranch("spock", "git-agent/x")).thenReturn(true);

    JsonNode closed = json(tools.closePull("spock", 8));

    verify(forgejo).closePull("spock", 8);
    assertThat(closed.path("closed").asBoolean()).isTrue();
    assertThat(closed.path("branchDeleted").asBoolean()).isTrue();

    JsonNode missing = json(tools.closePull("spock", 9));
    assertThat(missing.path("error").asText()).contains("#9");
    verify(forgejo, never()).closePull("spock", 9);
  }
}

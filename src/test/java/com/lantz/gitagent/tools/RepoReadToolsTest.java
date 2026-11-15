package com.lantz.gitagent.tools;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.lantz.gitagent.git.GitRef;
import com.lantz.gitagent.git.GitWorkspace;
import com.lantz.mcp.api.ToolDefinition;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class RepoReadToolsTest {

  private static final ObjectMapper JSON = new ObjectMapper();
  private final GitWorkspace workspace = mock(GitWorkspace.class);
  private Map<String, ToolDefinition> tools;

  @BeforeEach
  void setUp() {
    tools =
        new RepoReadTools(workspace)
            .definitions().stream()
                .collect(Collectors.toMap(ToolDefinition::name, Function.identity()));
  }

  private JsonNode call(String tool, String ref) throws Exception {
    ArrayNode content = tools.get(tool).executeTool(JSON.createObjectNode().put("ref", ref), "key");
    return JSON.readTree(content.get(0).path("text").asText());
  }

  @Test
  void lsTree_answersJsonWithFiles() throws Exception {
    when(workspace.listFiles(GitRef.parse("demo:main:src")))
        .thenReturn(new GitWorkspace.Listing(List.of("src/A.java", "src/B.java"), true));
    JsonNode out = call("git_ls_tree", "demo:main:src");
    assertThat(out.path("repo").asText()).isEqualTo("demo");
    assertThat(out.path("branch").asText()).isEqualTo("main");
    assertThat(out.path("path").asText()).isEqualTo("src");
    assertThat(out.path("truncated").asBoolean()).isTrue();
    assertThat(out.path("files"))
        .extracting(JsonNode::asText)
        .containsExactly("src/A.java", "src/B.java");
  }

  @Test
  void lsTree_withoutARef_listsTheRepos() throws Exception {
    when(workspace.repoNames()).thenReturn(List.of("Ai-router", "spock"));
    ArrayNode content = tools.get("git_ls_tree").executeTool(JSON.createObjectNode(), "key");
    JsonNode out = JSON.readTree(content.get(0).path("text").asText());
    assertThat(out.path("repos"))
        .extracting(JsonNode::asText)
        .containsExactly("Ai-router", "spock");
  }

  @Test
  void catFile_answersJsonWithBlobAndContent() throws Exception {
    when(workspace.readFile(GitRef.parse("demo:main:a.txt")))
        .thenReturn(new GitWorkspace.FileAt("a.txt", "abc123", "hello\n"));
    JsonNode out = call("git_cat_file", "demo:main:a.txt");
    assertThat(out.path("blob").asText()).isEqualTo("abc123");
    assertThat(out.path("content").asText()).isEqualTo("hello\n");
    assertThat(out.path("path").asText()).isEqualTo("a.txt");
  }

  @Test
  void badRefsAndFailuresBecomeErrorObjects() throws Exception {
    when(workspace.readFile(any())).thenThrow(new IllegalArgumentException("No file x"));
    when(workspace.listFiles(any())).thenThrow(new IllegalStateException("git died"));
    assertThat(call("git_cat_file", "").path("error").asText()).contains("ref is required");
    assertThat(call("git_cat_file", "demo:main:x").path("error").asText()).isEqualTo("No file x");
    assertThat(call("git_ls_tree", "demo:main").path("error").asText())
        .isEqualTo("Read failed: git died");
  }

  @Test
  void onlyTheirOwnNamesMatchAPrompt() {
    assertThat(tools.get("git_ls_tree").hasTool("list the files in my repo")).isFalse();
    assertThat(tools.get("git_ls_tree").hasTool("run git_ls_tree")).isTrue();
    assertThat(tools.get("git_cat_file").hasTool("read the file")).isFalse();
    assertThat(tools.get("git_cat_file").hasTool("GIT_CAT_FILE demo:main:a")).isTrue();
  }

  @Test
  void forEachRef_listsBranchesPerRepo_andErrorsPerRepo() throws Exception {
    when(workspace.repoNames()).thenReturn(List.of("demo", "gone", "broken"));
    when(workspace.proposalBranches("demo"))
        .thenReturn(
            List.of(
                new GitWorkspace.ProposalBranch(
                    "git-agent/apply/main/r1", "main", true, 0, "abc", "2026-11-01T10:00:00Z", "a"),
                new GitWorkspace.ProposalBranch(
                    "git-agent/odd", null, false, -1, "def", "2026-11-02T10:00:00Z", "b")));
    when(workspace.proposalBranches("gone"))
        .thenThrow(new IllegalArgumentException("Unknown repo"));
    when(workspace.proposalBranches("broken")).thenThrow(new IllegalStateException("git died"));
    ArrayNode content = tools.get("git_for_each_ref").executeTool(JSON.createObjectNode(), "k");
    JsonNode repos = JSON.readTree(content.get(0).path("text").asText()).path("repos");
    JsonNode first = repos.path(0).path("branches").path(0);
    assertThat(first.path("branch").asText()).isEqualTo("git-agent/apply/main/r1");
    assertThat(first.path("merged").asBoolean()).isTrue();
    assertThat(first.path("source").asText()).isEqualTo("main");
    JsonNode odd = repos.path(0).path("branches").path(1);
    assertThat(odd.path("merged").asBoolean()).isFalse();
    assertThat(odd.path("source").isNull()).isTrue();
    assertThat(repos.path(1).path("error").asText()).isEqualTo("Unknown repo");
    assertThat(repos.path(1).has("branches")).isFalse();
    assertThat(repos.path(2).path("error").asText()).isEqualTo("Read failed: git died");

    ArrayNode one =
        tools
            .get("git_for_each_ref")
            .executeTool(JSON.createObjectNode().put("repo", " demo "), "k");
    assertThat(JSON.readTree(one.get(0).path("text").asText()).path("repos")).hasSize(1);
    assertThat(tools.get("git_for_each_ref").hasTool("list my branches")).isFalse();
    assertThat(tools.get("git_for_each_ref").hasTool("git_for_each_ref")).isTrue();
  }
}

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
package net.blantz.gitagent.tools;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import net.blantz.gitagent.git.GitRef;
import net.blantz.gitagent.git.GitWorkspace;
import net.blantz.mcp.api.ToolDefinition;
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
}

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
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import net.blantz.gitagent.config.GitAgentProperties;
import net.blantz.mcp.api.ToolErrors;
import net.blantz.mcpclient.McpClientSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class McpApiCompatCheckerTest {

  private static final Path BASE = Path.of("/w/base/classes");
  private static final Path HEAD = Path.of("/w/head/classes");

  private final GitAgentProperties props = new GitAgentProperties();
  private final McpClientSupport client = mock(McpClientSupport.class);
  private final List<List<String>> started = new ArrayList<>();
  private McpApiCompatChecker checker;

  private static ArrayNode text(String text) {
    ArrayNode content = JsonNodeFactory.instance.arrayNode();
    content.addObject().put("type", "text").put("text", text);
    return content;
  }

  @BeforeEach
  void setUp() {
    props.getApiCompat().setJar(" /opt/api-compat-mcp.jar ");
    when(client.isAvailable()).thenReturn(true);
    when(client.executeAsContent(eq("api_compare"), any()))
        .thenReturn(text(" report\nVerdict: SAME \n"));
    checker =
        new McpApiCompatChecker(
            props,
            command -> {
              started.add(command);
              return client;
            });
  }

  @Test
  void theServerIsStartedForOneCallGivenOnlyTheTwoFoldersAndClosed() {
    assertThat(checker.compare("mcp-api", BASE, HEAD)).isEqualTo("report\nVerdict: SAME");

    assertThat(started)
        .containsExactly(
            List.of(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-jar",
                "/opt/api-compat-mcp.jar",
                "--apicompat.roots=/w/base/classes,/w/head/classes"));
    ArgumentCaptor<JsonNode> arguments = ArgumentCaptor.forClass(JsonNode.class);
    verify(client).executeAsContent(eq("api_compare"), arguments.capture());
    assertThat(arguments.getValue().toString())
        .isEqualTo("{\"base\":\"/w/base/classes\",\"current\":\"/w/head/classes\"}");
    verify(client).close();
  }

  @Test
  void withAWorkspaceTheLibraryIsNamedSoItsDependentsAreSearched() {
    props.getApiCompat().setWorkspace(" /Users/x/git/ai ");
    checker.compare("mcp-api", BASE, HEAD);
    assertThat(started.getFirst()).endsWith("--apicompat.workspace=/Users/x/git/ai").hasSize(5);
    ArgumentCaptor<JsonNode> arguments = ArgumentCaptor.forClass(JsonNode.class);
    verify(client).executeAsContent(eq("api_compare"), arguments.capture());
    assertThat(arguments.getValue().path("library").asText()).isEqualTo("mcp-api");
    assertThat(arguments.getValue().size()).isEqualTo(3);
  }

  @Test
  void withoutAJarNothingIsStarted() {
    props.getApiCompat().setJar("  ");
    assertThatThrownBy(() -> checker.compare("mcp-api", BASE, HEAD))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("git-agent.api-compat.jar is not set");
    assertThat(started).isEmpty();
  }

  @Test
  void aServerThatDoesNotStartIsSaidAndStillClosed() {
    when(client.isAvailable()).thenReturn(false);
    assertThatThrownBy(() -> checker.compare("mcp-api", BASE, HEAD))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("api-compat-mcp did not start (/opt/api-compat-mcp.jar)");
    verify(client, never()).executeAsContent(any(), any());
    verify(client).close();
  }

  @Test
  void anErrorAnswerOrAnEmptyOneIsAFailureWithTheServersWords() {
    when(client.executeAsContent(eq("api_compare"), any()))
        .thenReturn(ToolErrors.errorContent("Tool execution failed: No public classes in /w"));
    assertThatThrownBy(() -> checker.compare("mcp-api", BASE, HEAD))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("Tool execution failed: No public classes in /w");
    when(client.executeAsContent(eq("api_compare"), any()))
        .thenReturn(JsonNodeFactory.instance.arrayNode());
    assertThatThrownBy(() -> checker.compare("mcp-api", BASE, HEAD))
        .hasMessage("api-compat-mcp gave no answer");
    when(client.executeAsContent(eq("api_compare"), any())).thenReturn(text("  "));
    assertThatThrownBy(() -> checker.compare("mcp-api", BASE, HEAD))
        .hasMessage("api-compat-mcp gave no answer");
    verify(client, org.mockito.Mockito.times(3)).close();
  }

  @Test
  void theRealConnectorReportsAJarThatIsNotThere() {
    props.getApiCompat().setJar("/no/such/api-compat-mcp.jar");
    props.getApiCompat().setTimeout(java.time.Duration.ofSeconds(5));
    assertThatThrownBy(() -> new McpApiCompatChecker(props).compare("mcp-api", BASE, HEAD))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("api-compat-mcp did not start (/no/such/api-compat-mcp.jar)");
  }
}

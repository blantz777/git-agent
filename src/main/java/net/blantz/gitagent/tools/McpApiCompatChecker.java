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

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import net.blantz.gitagent.config.GitAgentProperties;
import net.blantz.mcp.api.ToolErrors;
import net.blantz.mcpclient.McpClientSupport;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Asks the api-compat-mcp server (cluster-build#81) for the comparison: starts its jar for one call
 * over stdio and stops it again. The server is given two folders of classes and never builds
 * anything, so a proposal's build runs only where git-agent's other builds run.
 */
@Component
public class McpApiCompatChecker implements ApiCompatChecker {

  private final GitAgentProperties props;
  private final Function<List<String>, McpClientSupport> connector;

  /**
   * Creates the checker.
   *
   * @param props the {@code git-agent.api-compat.*} settings
   */
  @Autowired
  public McpApiCompatChecker(GitAgentProperties props) {
    this(
        props,
        command ->
            McpClientSupport.forStdio(
                "api-compat-mcp", command, props.getApiCompat().getTimeout(), "git-agent"));
  }

  McpApiCompatChecker(
      GitAgentProperties props, Function<List<String>, McpClientSupport> connector) {
    this.props = props;
    this.connector = connector;
  }

  @Override
  public String compare(String library, Path base, Path current) {
    GitAgentProperties.ApiCompat cfg = props.getApiCompat();
    String jar = cfg.getJar().strip();
    if (jar.isEmpty()) {
      throw new IllegalStateException("git-agent.api-compat.jar is not set");
    }
    String workspace = cfg.getWorkspace().strip();
    List<String> command =
        new ArrayList<>(
            List.of(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-jar",
                jar,
                // The two folders are all the server may read besides the workspace.
                "--apicompat.roots=" + base + "," + current));
    ObjectNode arguments =
        JsonNodeFactory.instance
            .objectNode()
            .put("base", base.toString())
            .put("current", current.toString());
    if (!workspace.isEmpty()) {
      command.add("--apicompat.workspace=" + workspace);
      // With the library named, the server searches its dependents in the workspace.
      arguments.put("library", library);
    }
    try (McpClientSupport client = connector.apply(command)) {
      if (!client.isAvailable()) {
        throw new IllegalStateException("api-compat-mcp did not start (" + jar + ")");
      }
      ArrayNode content = client.executeAsContent("api_compare", arguments);
      String text = content.path(0).path("text").asText("").strip();
      if (ToolErrors.takeError(content) || text.isEmpty()) {
        throw new IllegalStateException(text.isEmpty() ? "api-compat-mcp gave no answer" : text);
      }
      return text;
    }
  }
}

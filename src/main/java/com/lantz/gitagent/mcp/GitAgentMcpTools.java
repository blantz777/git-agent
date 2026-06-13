package com.lantz.gitagent.mcp;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.lantz.gitagent.tools.ReviewFileTool;
import com.lantz.mcpserver.config.McpToolProvider;
import com.lantz.mcpserver.pojo.ToolDefinition;
import com.lantz.mcpserver.pojo.ToolParameter;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * Implements {@link McpToolProvider} for the git-agent service.
 *
 * <p>Registers one tool per tool class. Add entries here as new tools are implemented.
 */
@Component
public class GitAgentMcpTools implements McpToolProvider {

  private final ReviewFileTool reviewFileTool;
  private final List<ToolDefinition> tools;

  public GitAgentMcpTools(ReviewFileTool reviewFileTool) {
    this.reviewFileTool = reviewFileTool;
    this.tools = List.of(buildReviewFileTool());
  }

  @Override
  public List<ToolDefinition> toolDefinitions() {
    return tools;
  }

  @Override
  public String mcpServerName() {
    return "git-agent";
  }

  @Override
  public String mcpServerVersion() {
    return "0.0.1";
  }

  private ToolDefinition buildReviewFileTool() {
    return ToolDefinition.of(
        "review_file",
        "Performs a full Coder + dual-Critic review of a source file in a git repository. "
            + "The Coder produces a revised version of the file; both Critics review the diff. "
            + "Returns a markdown report with the unified diff and all findings. "
            + "Use this when the user asks to review, critique, or improve a specific file in a repo.",
        List.of(
            new ToolParameter(
                "ref",
                "Git reference in the form repo:branch:filepath. "
                    + "Example: Ai-router:main:src/main/java/com/lantz/airouter/service/ClusterService.java")),
        prompt -> {
          String lower = prompt.toLowerCase();
          return (lower.contains("review")
                  || lower.contains("critique")
                  || lower.contains("review_file"))
              && lower.contains(":");
        },
        (args, memoryKey) -> {
          String ref = args.path("ref").asText();
          String result = reviewFileTool.reviewFile(ref);
          JsonNodeFactory f = JsonNodeFactory.instance;
          ArrayNode content = f.arrayNode();
          content.add(f.objectNode().put("type", "text").put("text", result));
          return content;
        });
  }
}

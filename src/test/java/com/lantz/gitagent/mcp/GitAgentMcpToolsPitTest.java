package com.lantz.gitagent.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.lantz.gitagent.git.GitWorkspace;
import com.lantz.gitagent.pulls.IssueQueue;
import com.lantz.gitagent.pulls.PullScanner;
import com.lantz.gitagent.pulls.PullTools;
import com.lantz.gitagent.review.DeepCodeReviewTool;
import com.lantz.gitagent.review.ReviewFileTool;
import com.lantz.gitagent.status.ToolRunTracker;
import com.lantz.gitagent.tools.AddUnitTestsTool;
import com.lantz.gitagent.tools.ApplyChangeTool;
import com.lantz.gitagent.tools.CreateAppTool;
import com.lantz.gitagent.tools.DocumentFileTool;
import com.lantz.gitagent.tools.EnhanceAppTool;
import com.lantz.gitagent.tools.FixIssueTool;
import com.lantz.gitagent.tools.GenerateWithPlanTool;
import com.lantz.gitagent.tools.RepoReadTools;
import com.lantz.mcp.api.ToolDefinition;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Matchers, tracked arguments and integer arguments of {@link GitAgentMcpTools}. */
class GitAgentMcpToolsPitTest {

  ApplyChangeTool apply = mock(ApplyChangeTool.class);
  ToolRunTracker tracker = new ToolRunTracker();
  Map<String, ToolDefinition> byName;

  @BeforeEach
  void setUp() {
    GitAgentMcpTools tools =
        new GitAgentMcpTools(
            mock(ReviewFileTool.class),
            mock(DocumentFileTool.class),
            mock(AddUnitTestsTool.class),
            mock(FixIssueTool.class),
            mock(DeepCodeReviewTool.class),
            mock(GenerateWithPlanTool.class),
            mock(CreateAppTool.class),
            mock(EnhanceAppTool.class),
            tracker,
            new RepoReadTools(mock(GitWorkspace.class)),
            apply,
            mock(IssueQueue.class),
            mock(PullScanner.class),
            mock(PullTools.class));
    byName =
        tools.toolDefinitions().stream()
            .collect(Collectors.toMap(ToolDefinition::name, Function.identity()));
  }

  @Test
  void applyFilesIsPickedByItsName() {
    assertThat(byName.get("git_apply_files").matcher().test("please use GIT_APPLY_FILES now"))
        .isTrue();
  }

  @Test
  void documentNeedsARefWhenNotAskedByName() {
    assertThat(byName.get("document_file").matcher().test("hello a:b")).isFalse();
    assertThat(byName.get("document_file").matcher().test("add documentation")).isTrue();
  }

  @Test
  void filesThatAreNotAJsonArrayTrackNoPaths() throws Exception {
    when(apply.apply(anyString(), anyString(), anyString())).thenReturn("{}");
    var args =
        JsonNodeFactory.instance
            .objectNode()
            .put("ref", "spock:master")
            .put("files", "{\"one\": {\"path\": \"hidden.txt\"}}")
            .put("message", "m");
    byName.get("git_apply_files").executeTool(args, "k");
    assertThat(tracker.recent())
        .singleElement()
        .extracting("args")
        .asString()
        .contains("spock:master")
        .doesNotContain("hidden.txt");
  }

  @Test
  void aNegativeNumberIsAWholeNumber() {
    assertThat(GitAgentMcpTools.intArg(JsonNodeFactory.instance.numberNode(-5))).isEqualTo(-5);
    assertThat(GitAgentMcpTools.intArg(JsonNodeFactory.instance.numberNode(12_345_678_901L)))
        .isEqualTo((int) 12_345_678_901L);
  }
}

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
package net.blantz.gitagent.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import net.blantz.gitagent.git.GitWorkspace;
import net.blantz.gitagent.pulls.IssueQueue;
import net.blantz.gitagent.pulls.PullScanner;
import net.blantz.gitagent.pulls.PullTools;
import net.blantz.gitagent.review.DeepCodeReviewTool;
import net.blantz.gitagent.review.ReviewFileTool;
import net.blantz.gitagent.status.ToolRunTracker;
import net.blantz.gitagent.tools.AddUnitTestsTool;
import net.blantz.gitagent.tools.ApplyChangeTool;
import net.blantz.gitagent.tools.CreateAppTool;
import net.blantz.gitagent.tools.DocumentFileTool;
import net.blantz.gitagent.tools.EnhanceAppTool;
import net.blantz.gitagent.tools.FixIssueTool;
import net.blantz.gitagent.tools.GenerateWithPlanTool;
import net.blantz.gitagent.tools.RepoReadTools;
import net.blantz.mcp.api.ToolDefinition;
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

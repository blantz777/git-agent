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
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import net.blantz.gitagent.git.GitWorkspace;
import net.blantz.gitagent.pulls.IssueQueue;
import net.blantz.gitagent.pulls.PullScanner;
import net.blantz.gitagent.pulls.PullTools;
import net.blantz.gitagent.review.DeepCodeReviewTool;
import net.blantz.gitagent.review.ReviewFileTool;
import net.blantz.gitagent.status.ToolRun;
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
import net.blantz.mcp.api.ToolParameter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class GitAgentMcpToolsTest {

  ReviewFileTool review = mock(ReviewFileTool.class);
  DocumentFileTool document = mock(DocumentFileTool.class);
  AddUnitTestsTool addTests = mock(AddUnitTestsTool.class);
  FixIssueTool fix = mock(FixIssueTool.class);
  DeepCodeReviewTool deep = mock(DeepCodeReviewTool.class);
  GenerateWithPlanTool generate = mock(GenerateWithPlanTool.class);
  CreateAppTool create = mock(CreateAppTool.class);
  EnhanceAppTool enhance = mock(EnhanceAppTool.class);
  ApplyChangeTool apply = mock(ApplyChangeTool.class);
  ToolRunTracker tracker = new ToolRunTracker();
  IssueQueue queue = mock(IssueQueue.class);
  PullScanner scanner = mock(PullScanner.class);
  PullTools pullTools = mock(PullTools.class);
  GitAgentMcpTools tools;
  Map<String, ToolDefinition> byName;

  @BeforeEach
  void setUp() {
    tools =
        new GitAgentMcpTools(
            review,
            document,
            addTests,
            fix,
            deep,
            generate,
            create,
            enhance,
            tracker,
            new RepoReadTools(mock(GitWorkspace.class)),
            apply,
            queue,
            scanner,
            pullTools);
    byName =
        tools.toolDefinitions().stream()
            .collect(Collectors.toMap(ToolDefinition::name, Function.identity()));
  }

  private static ObjectNode args(String... kv) {
    ObjectNode n = JsonNodeFactory.instance.objectNode();
    for (int i = 0; i < kv.length; i += 2) {
      n.put(kv[i], kv[i + 1]);
    }
    return n;
  }

  private String call(String tool, JsonNode args) throws Exception {
    ArrayNode out = byName.get(tool).executeTool(args, "mem");
    assertThat(out).hasSize(1);
    assertThat(out.get(0).path("type").asText()).isEqualTo("text");
    return out.get(0).path("text").asText();
  }

  private boolean matches(String tool, String prompt) {
    return byName.get(tool).matcher().test(prompt);
  }

  @Test
  void withThePullRequestFlowOnWriteBackToolsFileAnIssue() throws Exception {
    when(queue.enabled()).thenReturn(true);
    when(queue.file("fix_issue", "spock:master:A.java", "the bug"))
        .thenReturn("Queued as issue #9");
    when(queue.file("document_file", "spock:master:A.java", "")).thenReturn("Queued as issue #10");
    when(queue.file("add_unit_tests", "spock:master", "")).thenReturn("Queued as issue #11");
    when(queue.file("generate_with_plan", "spock:master:B.java", "a B")).thenReturn("Queued #12");

    assertThat(call("fix_issue", args("ref", "spock:master:A.java", "description", "the bug")))
        .isEqualTo("Queued as issue #9");
    assertThat(call("document_file", args("ref", "spock:master:A.java"))).contains("#10");
    assertThat(call("add_unit_tests", args("ref", "spock:master"))).contains("#11");
    assertThat(call("generate_with_plan", args("ref", "spock:master:B.java", "description", "a B")))
        .contains("#12");
    org.mockito.Mockito.verifyNoInteractions(fix, document, addTests, generate);
  }

  @Test
  void revisePrAsksThroughThePullRequest() throws Exception {
    when(scanner.request("spock", 8, "Call it Foo")).thenReturn("Asked for a revision");

    assertThat(call("revise_pr", args("repo", "spock", "pr", "8", "instructions", "Call it Foo")))
        .isEqualTo("Asked for a revision");
    assertThat(matches("revise_pr", "please revise_pr 8")).isTrue();
    assertThat(matches("revise_pr", "revise this")).isFalse();
  }

  @Test
  void spocksPullRequestTools() throws Exception {
    when(pullTools.listPulls("")).thenReturn("{\"pulls\":[]}");
    when(pullTools.closePull("spock", 8)).thenReturn("{\"closed\":true}");

    assertThat(call("git_list_pulls", args())).isEqualTo("{\"pulls\":[]}");
    assertThat(call("git_close_pull", args("repo", "spock", "pr", "8"))).contains("closed");
    assertThat(matches("git_list_pulls", "git list pulls")).isFalse();
    assertThat(matches("git_close_pull", "git close pull")).isFalse();
  }

  @Test
  void serverIdentity() {
    assertThat(tools.mcpServerName()).isEqualTo("git-agent");
    assertThat(tools.mcpServerVersion()).isEqualTo("0.0.1");
  }

  @Test
  void applyFiles_delegatesAndTracksOnlyRefAndPaths() throws Exception {
    when(apply.apply("spock:master", "[{\"path\":\"a.txt\",\"content\":\"secret\"}]", "msg"))
        .thenReturn("{\"branch\":\"git-agent/apply/master/1\"}");
    var args =
        new com.fasterxml.jackson.databind.ObjectMapper()
            .createObjectNode()
            .put("ref", "spock:master")
            .put("files", "[{\"path\":\"a.txt\",\"content\":\"secret\"}]")
            .put("message", "msg");
    var out = byName.get("git_apply_files").executeTool(args, "k");
    assertThat(out.get(0).path("text").asText()).contains("git-agent/apply/master/1");
    assertThat(tracker.recent().toString()).contains("a.txt").doesNotContain("secret");
    var bad = args.deepCopy().put("files", "nope");
    when(apply.apply("spock:master", "nope", "msg")).thenReturn("{\"error\":\"x\"}");
    byName.get("git_apply_files").executeTool(bad, "k");
    assertThat(byName.get("git_apply_files").hasTool("apply this change")).isFalse();
  }

  @Test
  void toolDefinitions_sizeAndNames() {
    assertThat(tools.toolDefinitions())
        .extracting(ToolDefinition::name)
        .containsExactly(
            "review_file",
            "document_file",
            "add_unit_tests",
            "fix_issue",
            "deep_code_review",
            "generate_with_plan",
            "create_app",
            "enhance_app",
            "git_ls_tree",
            "git_cat_file",
            "git_apply_files",
            "revise_pr",
            "git_list_pulls",
            "git_close_pull");
    assertThat(tools.toolDefinitions()).allSatisfy(d -> assertThat(d.description()).isNotBlank());
    assertThat(byName.get("fix_issue").parameters())
        .extracting(ToolParameter::name)
        .containsExactly("ref", "description");
    assertThat(byName.get("create_app").parameters())
        .extracting(ToolParameter::name)
        .containsExactly("description", "type", "baseName", "port");
    assertThat(byName.get("create_app").parameters())
        .extracting(ToolParameter::optional)
        .containsExactly(false, false, true, true);
    assertThat(byName.get("enhance_app").parameters())
        .extracting(ToolParameter::name)
        .containsExactly("name", "description");
  }

  @Test
  void reviewFile() throws Exception {
    when(review.reviewFile("demo:main:A.java")).thenReturn("reviewed");
    assertThat(call("review_file", args("ref", "demo:main:A.java"))).isEqualTo("reviewed");
    assertThat(matches("review_file", "please review demo:main:A.java")).isTrue();
    assertThat(matches("review_file", "Critique repo:main:x")).isTrue();
    assertThat(matches("review_file", "review_file x:y")).isTrue();
    assertThat(matches("review_file", "review this")).isFalse();
    assertThat(matches("review_file", "hello a:b")).isFalse();
  }

  @Test
  void documentFile() throws Exception {
    when(document.documentFile("r")).thenReturn("doc");
    assertThat(call("document_file", args("ref", "r"))).isEqualTo("doc");
    assertThat(matches("document_file", "document_file")).isTrue();
    assertThat(matches("document_file", "Add Javadoc please")).isTrue();
    assertThat(matches("document_file", "add documentation")).isTrue();
    assertThat(matches("document_file", "document demo:main")).isTrue();
    assertThat(matches("document_file", "document this")).isFalse();
    assertThat(matches("document_file", "hello")).isFalse();
  }

  @Test
  void addUnitTests() throws Exception {
    when(addTests.addUnitTests("r")).thenReturn("tests");
    assertThat(call("add_unit_tests", args("ref", "r"))).isEqualTo("tests");
    for (String p :
        new String[] {
          "add_unit_tests",
          "Add unit tests",
          "generate unit tests",
          "write tests",
          "write unit tests"
        }) {
      assertThat(matches("add_unit_tests", p)).as(p).isTrue();
    }
    assertThat(matches("add_unit_tests", "run the tests")).isFalse();
  }

  @Test
  void fixIssue() throws Exception {
    when(fix.fixIssue("r", "d")).thenReturn("fixed");
    assertThat(call("fix_issue", args("ref", "r", "description", "d"))).isEqualTo("fixed");
    for (String p : new String[] {"fix_issue", "fix the issue", "Fix this bug", "fix the bug"}) {
      assertThat(matches("fix_issue", p)).as(p).isTrue();
    }
    assertThat(matches("fix_issue", "fix")).isFalse();
  }

  @Test
  void deepCodeReview() throws Exception {
    when(deep.deepCodeReview("r")).thenReturn("deep");
    assertThat(call("deep_code_review", args("ref", "r"))).isEqualTo("deep");
    for (String p :
        new String[] {
          "deep_code_review",
          "review the project",
          "review the package",
          "review all files",
          "Review this directory"
        }) {
      assertThat(matches("deep_code_review", p)).as(p).isTrue();
    }
    assertThat(matches("deep_code_review", "review it")).isFalse();
    assertThat(matches("deep_code_review", "list directory")).isFalse();
  }

  @Test
  void generateWithPlan() throws Exception {
    when(generate.generateWithPlan("r", "d")).thenReturn("gen");
    assertThat(call("generate_with_plan", args("ref", "r", "description", "d"))).isEqualTo("gen");
    for (String p :
        new String[] {
          "generate_with_plan",
          "generate with a plan",
          "implement with a plan",
          "implement this feature",
          "create with a plan"
        }) {
      assertThat(matches("generate_with_plan", p)).as(p).isTrue();
    }
    assertThat(matches("generate_with_plan", "implement")).isFalse();
  }

  @Test
  void createApp() throws Exception {
    when(create.createApp("d", "b", "react", null)).thenReturn("created");
    assertThat(call("create_app", args("description", "d", "baseName", "b", "type", "react")))
        .isEqualTo("created");
    when(create.createApp("d", "", "react+backend", 9000)).thenReturn("with port");
    ObjectNode withPort = args("description", "d", "type", "react+backend");
    withPort.put("port", 9000);
    assertThat(call("create_app", withPort)).isEqualTo("with port");
    when(create.createApp("d", "", "backend", 9001)).thenReturn("text port");
    assertThat(call("create_app", args("description", "d", "type", "backend", "port", "9001")))
        .isEqualTo("text port");
    assertThatThrownBy(
            () -> call("create_app", args("description", "d", "type", "backend", "port", "x")))
        .hasMessageContaining("Not a whole number: x");
    for (String p :
        new String[] {
          "create_app",
          "create a new app",
          "scaffold it",
          "bootstrap a project",
          "a new react app",
          "new react native app",
          "new backend",
          "new spring boot service",
          "new application"
        }) {
      assertThat(matches("create_app", p)).as(p).isTrue();
    }
    assertThat(matches("create_app", "hello")).isFalse();
  }

  @Test
  void enhanceApp() throws Exception {
    when(enhance.enhanceApp("shop", "add search")).thenReturn("enhanced");
    assertThat(call("enhance_app", args("name", "shop", "description", "add search")))
        .isEqualTo("enhanced");
    assertThat(matches("enhance_app", "use enhance_app on shop")).isTrue();
    assertThat(matches("enhance_app", "enhance my app")).isFalse();
  }

  @Test
  void intArg() {
    JsonNodeFactory f = JsonNodeFactory.instance;
    assertThat(GitAgentMcpTools.intArg(f.numberNode(8181))).isEqualTo(8181);
    assertThat(GitAgentMcpTools.intArg(f.textNode(" 8182 "))).isEqualTo(8182);
    assertThat(GitAgentMcpTools.intArg(f.objectNode().path("port"))).isNull();
    assertThat(GitAgentMcpTools.intArg(f.nullNode())).isNull();
    assertThat(GitAgentMcpTools.intArg(f.textNode(""))).isNull();
    assertThatThrownBy(() -> GitAgentMcpTools.intArg(f.textNode("8.5")))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void missingArgs_passedAsEmptyStrings() throws Exception {
    when(fix.fixIssue("", "")).thenReturn("empty");
    assertThat(call("fix_issue", JsonNodeFactory.instance.objectNode())).isEqualTo("empty");
    verify(fix).fixIssue("", "");
  }

  @Test
  void calls_areRecordedInTracker() throws Exception {
    when(review.reviewFile("demo:main:A.java")).thenReturn("## Review\nbody");
    when(fix.fixIssue("r", "d")).thenThrow(new IllegalArgumentException("bad ref"));
    call("review_file", args("ref", "demo:main:A.java"));
    assertThatThrownBy(() -> call("fix_issue", args("ref", "r", "description", "d")))
        .hasMessage("bad ref");
    assertThat(tracker.recent())
        .extracting(ToolRun::tool, ToolRun::outcome, ToolRun::args)
        .containsExactly(
            org.assertj.core.groups.Tuple.tuple(
                "fix_issue", ToolRun.ERROR, "ref=r · description=d"),
            org.assertj.core.groups.Tuple.tuple("review_file", ToolRun.OK, "ref=demo:main:A.java"));
  }
}

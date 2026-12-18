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
package com.lantz.gitagent.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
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
import com.lantz.mcp.api.ToolParameter;
import com.lantz.mcpserver.config.McpToolProvider;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Callable;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

/**
 * Implements {@link McpToolProvider} for the git-agent service.
 *
 * <p>Registers one tool per tool class. Add entries here as new tools are implemented. Every call
 * is recorded in the {@link ToolRunTracker} for the status page.
 */
@Component
public class GitAgentMcpTools implements McpToolProvider {

  private final ReviewFileTool reviewFileTool;
  private final DocumentFileTool documentFileTool;
  private final AddUnitTestsTool addUnitTestsTool;
  private final FixIssueTool fixIssueTool;
  private final DeepCodeReviewTool deepCodeReviewTool;
  private final GenerateWithPlanTool generateWithPlanTool;
  private final CreateAppTool createAppTool;
  private final EnhanceAppTool enhanceAppTool;
  private final ToolRunTracker tracker;
  private final IssueQueue issueQueue;
  private final List<ToolDefinition> tools;

  /**
   * Creates the provider, wiring each tool bean and building the immutable list of {@link
   * ToolDefinition}s returned by {@link #toolDefinitions()}.
   *
   * @param reviewFileTool backs the {@code review_file} tool
   * @param documentFileTool backs the {@code document_file} tool
   * @param addUnitTestsTool backs the {@code add_unit_tests} tool
   * @param fixIssueTool backs the {@code fix_issue} tool
   * @param deepCodeReviewTool backs the {@code deep_code_review} tool
   * @param generateWithPlanTool backs the {@code generate_with_plan} tool
   * @param createAppTool backs the {@code create_app} tool
   * @param enhanceAppTool backs the {@code enhance_app} tool
   * @param tracker records each tool call for the status page
   * @param repoReadTools backs the read-only {@code git_ls_tree} and {@code git_cat_file} tools
   *     (not tracked: Spock's file picker calls them often)
   * @param applyChangeTool backs {@code git_apply_files}
   * @param issueQueue when on, a write-back tool call files an issue for git-agent's queue instead
   *     of running at once
   * @param pullScanner backs {@code revise_pr}
   * @param pullTools backs {@code git_list_pulls} and {@code git_close_pull} (Spock)
   */
  public GitAgentMcpTools(
      ReviewFileTool reviewFileTool,
      DocumentFileTool documentFileTool,
      AddUnitTestsTool addUnitTestsTool,
      FixIssueTool fixIssueTool,
      DeepCodeReviewTool deepCodeReviewTool,
      GenerateWithPlanTool generateWithPlanTool,
      CreateAppTool createAppTool,
      EnhanceAppTool enhanceAppTool,
      ToolRunTracker tracker,
      RepoReadTools repoReadTools,
      ApplyChangeTool applyChangeTool,
      IssueQueue issueQueue,
      PullScanner pullScanner,
      PullTools pullTools) {
    this.issueQueue = issueQueue;
    this.reviewFileTool = reviewFileTool;
    this.documentFileTool = documentFileTool;
    this.addUnitTestsTool = addUnitTestsTool;
    this.fixIssueTool = fixIssueTool;
    this.deepCodeReviewTool = deepCodeReviewTool;
    this.generateWithPlanTool = generateWithPlanTool;
    this.createAppTool = createAppTool;
    this.enhanceAppTool = enhanceAppTool;
    this.tracker = tracker;
    List<ToolDefinition> all =
        new ArrayList<>(
            List.of(
                buildReviewFileTool(),
                buildDocumentFileTool(),
                buildAddUnitTestsTool(),
                buildFixIssueTool(),
                buildDeepCodeReviewTool(),
                buildGenerateWithPlanTool(),
                buildCreateAppTool(),
                buildEnhanceAppTool()));
    all.addAll(repoReadTools.definitions());
    all.add(buildApplyChangeTool(applyChangeTool));
    all.add(buildRevisePrTool(pullScanner));
    all.add(buildListPullsTool(pullTools));
    all.add(buildClosePullTool(pullTools));
    this.tools = List.copyOf(all);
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

  /**
   * A write-back tool call: filed as an issue for git-agent's queue when the pull-request flow is
   * on (the answer links the issue, and the pull request follows), else run at once as before.
   */
  private ArrayNode writeBack(
      String tool, JsonNode args, String ref, String description, Callable<String> direct)
      throws Exception {
    return run(
        tool, args, issueQueue.enabled() ? () -> issueQueue.file(tool, ref, description) : direct);
  }

  /** Runs one tool call under the tracker and wraps its report as a single MCP text block. */
  private ArrayNode run(String tool, JsonNode args, Callable<String> body) throws Exception {
    String result = tracker.track(tool, args, body);
    JsonNodeFactory f = JsonNodeFactory.instance;
    ArrayNode content = f.arrayNode();
    content.add(f.objectNode().put("type", "text").put("text", result));
    return content;
  }

  private ToolDefinition buildApplyChangeTool(ApplyChangeTool applyChangeTool) {
    return ToolDefinition.of(
        "git_apply_files",
        "Commits whole-file changes the user already reviewed to a new proposal branch "
            + "git-agent/apply/<branch>/<run>, after checking each file is unchanged since it was "
            + "read (its blob id), then runs the build check. No model edits the files. Answers "
            + "JSON {branch, commit, build, files[]} or {error[, conflicts[]]}. The source branch "
            + "is never modified.",
        List.of(
            new ToolParameter("ref", "repo:branch to start from, e.g. spock:master"),
            new ToolParameter(
                "files",
                "JSON array of {path, content, base}: the whole new content of each file and the"
                    + " blob id it was based on (omit base for a new file)"),
            new ToolParameter("message", "Commit message", true)),
        prompt -> prompt.toLowerCase(Locale.ROOT).contains("git_apply_files"),
        (args, memoryKey) ->
            run(
                "git_apply_files",
                summaryArgs(args),
                () ->
                    applyChangeTool.apply(
                        args.path("ref").asText(),
                        args.path("files").asText(),
                        args.path("message").asText(""))));
  }

  /** The arguments shown on the status page: the ref and paths, not the files' content. */
  private static JsonNode summaryArgs(JsonNode args) {
    com.fasterxml.jackson.databind.node.ObjectNode out =
        JsonNodeFactory.instance.objectNode().put("ref", args.path("ref").asText());
    try {
      JsonNode files =
          new com.fasterxml.jackson.databind.ObjectMapper().readTree(args.path("files").asText(""));
      ArrayNode paths = out.putArray("files");
      if (files != null && files.isArray()) files.forEach(f -> paths.add(f.path("path").asText()));
    } catch (java.io.IOException e) {
      out.put("files", "(not JSON)");
    }
    return out;
  }

  // Spock's pull requests dialog; named like the other plumbing tools so chat keyword matching
  // never picks them.
  private ToolDefinition buildListPullsTool(PullTools pullTools) {
    return ToolDefinition.of(
        "git_list_pulls",
        "Lists git-agent's open pull requests as JSON {pulls:[{repo, number, title, base, branch,"
            + " checks, labels[], url}], errors?}: every repo, or the one named.",
        List.of(new ToolParameter("repo", "One repo, e.g. spock; blank for all", true)),
        prompt -> false,
        (args, memoryKey) ->
            run("git_list_pulls", args, () -> pullTools.listPulls(args.path("repo").asText(""))));
  }

  private ToolDefinition buildClosePullTool(PullTools pullTools) {
    return ToolDefinition.of(
        "git_close_pull",
        "Closes one of git-agent's open pull requests without merging and deletes its fork branch."
            + " Answers JSON {repo, number, closed, branchDeleted} or {error}.",
        List.of(
            new ToolParameter("repo", "The repo, e.g. spock"),
            new ToolParameter("pr", "The pull request's number")),
        prompt -> false,
        (args, memoryKey) ->
            run(
                "git_close_pull",
                args,
                () -> pullTools.closePull(args.path("repo").asText(), args.path("pr").asInt())));
  }

  private ToolDefinition buildRevisePrTool(PullScanner pullScanner) {
    return ToolDefinition.of(
        "revise_pr",
        "Asks git-agent to revise one of its open pull requests: posts a /git-agent comment with"
            + " the instructions, which git-agent answers on the pull request (a new commit and a"
            + " reply) when it gets to it, after any waiting issues. Use this when the user wants"
            + " changes to a pull request git-agent opened.",
        List.of(
            new ToolParameter("repo", "The repo, as in a ref, e.g. spock"),
            new ToolParameter("pr", "The pull request's number"),
            new ToolParameter("instructions", "What to change")),
        prompt -> prompt.toLowerCase(Locale.ROOT).contains("revise_pr"),
        (args, memoryKey) ->
            run(
                "revise_pr",
                args,
                () ->
                    pullScanner.request(
                        args.path("repo").asText(),
                        args.path("pr").asInt(),
                        args.path("instructions").asText())));
  }

  private ToolDefinition buildAddUnitTestsTool() {
    return ToolDefinition.of(
        "add_unit_tests",
        "Generates a complete JUnit 5 + Mockito test class for each Java source file identified "
            + "by the ref (single file, directory, or whole repo). Skips files that already have a "
            + "corresponding test class. Compiles the generated tests and repairs failures once. "
            + "Commits all new test files to a proposal branch — the source branch is never "
            + "modified. Can take many minutes. "
            + "Use this when the user asks to add tests, generate unit tests, or write tests for a class.",
        List.of(
            new ToolParameter(
                "ref",
                "Git reference in the form repo:branch:path. "
                    + "Path may be a .java file, a directory, or omitted for the whole repo. "
                    + "src/test/ is always excluded. "
                    + "Examples: Ai-router:main:src/main/java/com/lantz/airouter/service/ClusterService.java  "
                    + "or Ai-router:main:src/main/java/com/lantz/airouter/service")),
        prompt -> {
          String lower = prompt.toLowerCase(Locale.ROOT);
          return lower.contains("add_unit_tests")
              || lower.contains("add unit tests")
              || lower.contains("generate unit tests")
              || lower.contains("write tests")
              || lower.contains("write unit tests");
        },
        (args, memoryKey) -> {
          String ref = args.path("ref").asText();
          return writeBack(
              "add_unit_tests", args, ref, "", () -> addUnitTestsTool.addUnitTests(ref));
        });
  }

  private ToolDefinition buildDocumentFileTool() {
    return ToolDefinition.of(
        "document_file",
        "Adds or updates Javadoc for all public classes, methods, and fields in a Java source file "
            + "or every .java file under a directory (recursive, excluding src/test/). "
            + "Files where the model changed anything other than comments are rejected and listed. "
            + "Commits the changes to a proposal branch — the source branch is never modified. "
            + "Use this when the user asks to add documentation, add Javadoc, or document a file or directory.",
        List.of(
            new ToolParameter(
                "ref",
                "Git reference in the form repo:branch:path. "
                    + "Path may be a .java file, a directory, or omitted for the whole repo. "
                    + "Examples: Ai-router:main:src/main/java/com/lantz/airouter/service/ClusterService.java  "
                    + "or Ai-router:main:src/main/java/com/lantz/airouter/service")),
        prompt -> {
          String lower = prompt.toLowerCase(Locale.ROOT);
          return lower.contains("document_file")
              || lower.contains("add javadoc")
              || lower.contains("add documentation")
              || (lower.contains("document") && lower.contains(":"));
        },
        (args, memoryKey) -> {
          String ref = args.path("ref").asText();
          return writeBack(
              "document_file", args, ref, "", () -> documentFileTool.documentFile(ref));
        });
  }

  private ToolDefinition buildReviewFileTool() {
    return ToolDefinition.of(
        "review_file",
        "Performs a full Coder + dual-Critic review of a source file in a git repository. "
            + "The Coder produces a revised version of the file; both Critics review the diff. "
            + "Returns a markdown report with the unified diff and all findings; with the "
            + "pull-request flow on, it also files them as a review issue in the repo, where "
            + "ticking findings (or commenting /git-agent fix N) turns them into fix pull requests. "
            + "Use this when the user asks to review, critique, or improve a specific file in a repo.",
        List.of(
            new ToolParameter(
                "ref",
                "Git reference in the form repo:branch:filepath. "
                    + "Example: Ai-router:main:src/main/java/com/lantz/airouter/service/ClusterService.java")),
        prompt -> {
          String lower = prompt.toLowerCase(Locale.ROOT);
          return (lower.contains("review") || lower.contains("critique")) && lower.contains(":");
        },
        (args, memoryKey) -> {
          String ref = args.path("ref").asText();
          return run("review_file", args, () -> reviewFileTool.reviewFile(ref));
        });
  }

  private ToolDefinition buildFixIssueTool() {
    return ToolDefinition.of(
        "fix_issue",
        "Applies a described fix to a single source file, compiles it (retrying once on a build "
            + "failure) and commits the result to a proposal branch — the source branch is never "
            + "modified. With the pull-request flow on, the call files an issue and answers with "
            + "its link; git-agent then works it into a pull request with you as reviewer. "
            + "Use this when the user describes a bug or problem in a specific file and wants it fixed.",
        List.of(
            new ToolParameter(
                "ref",
                "Git reference in the form repo:branch:filepath. "
                    + "Example: Ai-router:main:src/main/java/com/lantz/airouter/service/ClusterService.java"),
            new ToolParameter("description", "Plain-English description of the issue to fix.")),
        prompt -> {
          String lower = prompt.toLowerCase(Locale.ROOT);
          return lower.contains("fix_issue")
              || lower.contains("fix the issue")
              || lower.contains("fix this bug")
              || lower.contains("fix the bug");
        },
        (args, memoryKey) -> {
          String ref = args.path("ref").asText();
          String description = args.path("description").asText();
          return writeBack(
              "fix_issue", args, ref, description, () -> fixIssueTool.fixIssue(ref, description));
        });
  }

  private ToolDefinition buildDeepCodeReviewTool() {
    return ToolDefinition.of(
        "deep_code_review",
        "Runs a full Coder + dual-Critic review on every .java source file identified by the ref "
            + "(single file, directory, or whole repo — excluding src/test/). "
            + "Reviews at most 25 files per call (the rest are listed — call again with a narrower "
            + "path). Returns an aggregated markdown report, also filed as a review issue in the repo"
            + " when the pull-request flow is on (picked findings become fix pull requests)."
            + " Read-only — no changes are committed. "
            + "Can take a long time. "
            + "Use this when the user asks to review a package, directory, or the whole project.",
        List.of(
            new ToolParameter(
                "ref",
                "Git reference in the form repo:branch:path. "
                    + "Path may be a .java file, a directory, or omitted for the whole repo. "
                    + "Examples: Ai-router:main:src/main/java/com/lantz/airouter/service  "
                    + "or Ai-router:main")),
        prompt -> {
          String lower = prompt.toLowerCase(Locale.ROOT);
          return lower.contains("deep_code_review")
              || lower.contains("review the project")
              || lower.contains("review the package")
              || lower.contains("review all")
              || (lower.contains("review") && lower.contains("directory"));
        },
        (args, memoryKey) -> {
          String ref = args.path("ref").asText();
          return run("deep_code_review", args, () -> deepCodeReviewTool.deepCodeReview(ref));
        });
  }

  private ToolDefinition buildCreateAppTool() {
    return ToolDefinition.of(
        "create_app",
        "Scaffolds a new application from a plain-English description and commits it to a local "
            + "git repository under {workspace}/new/. Supports three component types — "
            + "react (Vite + TypeScript), react-native (Expo + TypeScript), and backend "
            + "(Spring Boot 4 / Java / Gradle) — or any combination. "
            + "For combinations, the web and mobile apps share one repo suffixed -app (with a "
            + "shared TypeScript core) and the backend gets its own, suffixed -api; "
            + "a backend with a frontend shares one OpenAPI contract (openapi.yaml). Each app is "
            + "built, and build errors are repaired before the commit. Returns local paths, build "
            + "results and push instructions for each created repo. Generates one file per model "
            + "call, so it can take an hour or more. "
            + "To have git-agent create the repos on Forgejo and open a pull request into each, "
            + "file the request as a New app issue in apps/app-requests instead. "
            + "Use this when the user wants to create, scaffold, or bootstrap a new application.",
        List.of(
            new ToolParameter(
                "description", "Plain-English description of what the application should do."),
            new ToolParameter(
                "type",
                "One or more component types separated by + or comma: "
                    + "react, react-native (or mobile), backend (or api). "
                    + "Examples: 'react', 'backend', 'react+backend', 'react+react-native+backend'."),
            new ToolParameter(
                "baseName",
                "Base git repository name (e.g. 'todo-app'). Used as-is for a single type; "
                    + "suffixed (-web, -mobile, -api) for combinations. Leave it out to have one "
                    + "chosen from the description.",
                true),
            new ToolParameter(
                "port",
                "Port the backend listens on (and the frontend's dev proxy targets), 1024–65535. "
                    + "Leave it out for the default ("
                    + "git-agent.create-app.default-port).",
                true,
                ToolParameter.Type.INTEGER)),
        prompt -> {
          String lower = prompt.toLowerCase(Locale.ROOT);
          return lower.contains("create_app")
              || lower.contains("create a new app")
              || lower.contains("scaffold")
              || lower.contains("bootstrap")
              || lower.contains("new react app")
              || lower.contains("new react native app")
              || lower.contains("new backend")
              || lower.contains("new spring boot")
              || lower.contains("new application");
        },
        (args, memoryKey) -> {
          String description = args.path("description").asText();
          String baseName = args.path("baseName").asText("");
          String type = args.path("type").asText();
          Integer port = intArg(args.path("port"));
          return run(
              "create_app", args, () -> createAppTool.createApp(description, baseName, type, port));
        });
  }

  private ToolDefinition buildEnhanceAppTool() {
    return ToolDefinition.of(
        "enhance_app",
        "Changes an app that create_app scaffolded under {workspace}/new/: adds what it missed or "
            + "redoes what it got wrong, from a plain-English change request. Plans the files to "
            + "change, create or delete, rewrites them, updates the shared OpenAPI contract when "
            + "the API changes, builds and repairs, then commits on the repo's current branch "
            + "(the report says how to undo it). The repos must have no uncommitted changes. "
            + "Takes many minutes. Use this when the user wants to fix or extend an app "
            + "create_app made.",
        List.of(
            new ToolParameter(
                "name",
                "The app: a repo create_app reported (e.g. 'shop-api'), or the base name of a "
                    + "set (e.g. 'shop' changes shop-api, shop-web and shop-mobile together)."),
            new ToolParameter(
                "description",
                "What to add or change, e.g. 'list a department's employees with their roles' or "
                    + "'use /api/employees instead of /api/employee'.")),
        prompt -> prompt.toLowerCase(Locale.ROOT).contains("enhance_app"),
        (args, memoryKey) -> {
          String name = args.path("name").asText();
          String description = args.path("description").asText();
          return run("enhance_app", args, () -> enhanceAppTool.enhanceApp(name, description));
        });
  }

  /** An integer argument sent as a number or a numeric string; {@code null} when absent. */
  static @Nullable Integer intArg(JsonNode node) {
    if (node.isIntegralNumber()) {
      return node.asInt();
    }
    String text = node.asText("").strip();
    if (text.matches("\\d{1,9}")) {
      return Integer.valueOf(text);
    }
    if (!text.isEmpty() && !node.isMissingNode() && !node.isNull()) {
      throw new IllegalArgumentException("Not a whole number: " + text);
    }
    return null;
  }

  private ToolDefinition buildGenerateWithPlanTool() {
    return ToolDefinition.of(
        "generate_with_plan",
        "Multi-stage code generation pipeline: (1) Planner produces a numbered implementation "
            + "plan; (2) a plan sanity check verifies coverage of the original requirement, with "
            + "one revision pass if gaps are found; (3) Coder implements the final plan, the build "
            + "is compiled (failures go back to the Coder), and both Critics review the diff in "
            + "parallel; (4) an Acceptance Agent classifies findings as "
            + "BLOCKER or SUGGESTION and issues an ACCEPT or REWORK verdict — on REWORK, "
            + "synthesised feedback goes back to the Coder (up to 3 total attempts). Results are "
            + "committed to a proposal branch — the source branch is never modified. "
            + "Use this when the user wants to implement a new feature or class from a description.",
        List.of(
            new ToolParameter(
                "ref",
                "Git reference in the form repo:branch:filepath — the target file to create or replace. "
                    + "Example: Ai-router:main:src/main/java/com/lantz/airouter/service/NewService.java"),
            new ToolParameter("description", "Plain-English description of what to implement.")),
        prompt -> {
          String lower = prompt.toLowerCase(Locale.ROOT);
          return lower.contains("generate_with_plan")
              || lower.contains("generate with a plan")
              || lower.contains("implement with a plan")
              || lower.contains("implement this feature")
              || lower.contains("create with a plan");
        },
        (args, memoryKey) -> {
          String ref = args.path("ref").asText();
          String description = args.path("description").asText();
          return writeBack(
              "generate_with_plan",
              args,
              ref,
              description,
              () -> generateWithPlanTool.generateWithPlan(ref, description));
        });
  }
}

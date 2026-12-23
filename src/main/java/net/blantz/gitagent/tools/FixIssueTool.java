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

import dev.langchain4j.model.ollama.OllamaChatModel;
import java.io.File;
import java.util.List;
import net.blantz.gitagent.config.GitAgentProperties;
import net.blantz.gitagent.git.GitRef;
import net.blantz.gitagent.git.GitRunner;
import net.blantz.gitagent.git.GitWorkspace;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

/**
 * MCP tool: {@code fix_issue}.
 *
 * <p>Applies a described fix to a single source file, compiles the result with {@link
 * BuildVerifier} (giving the Coder one retry with the compiler output if it fails), commits to a
 * proposal branch, and pushes it to origin — the source branch is never modified. A fix that still
 * does not compile is committed with a {@code [does-not-compile]} tag so the human can see why.
 */
@Component
public class FixIssueTool {

  private static final Logger log = LoggerFactory.getLogger(FixIssueTool.class);

  private static final String CODER_PROMPT_TEMPLATE =
      Prompts.text("fix-issue-tool/coder-prompt-template.txt");

  private final GitWorkspace workspace;
  private final GitRunner git;
  private final OllamaChatModel coderModel;
  private final BuildVerifier verifier;
  private final GitAgentProperties props;

  /**
   * Creates the tool.
   *
   * @param workspace manages the bare clone cache and per-run working trees
   * @param git wraps git command execution (add/commit)
   * @param coderModel Ollama chat model used to apply the described fix
   * @param verifier compiles the working tree before committing
   * @param props git-agent configuration (report size limits)
   */
  public FixIssueTool(
      GitWorkspace workspace,
      GitRunner git,
      @Qualifier("coderChatModel") OllamaChatModel coderModel,
      BuildVerifier verifier,
      GitAgentProperties props) {
    this.workspace = workspace;
    this.git = git;
    this.coderModel = coderModel;
    this.verifier = verifier;
    this.props = props;
  }

  /**
   * Applies a fix to the file identified by the given ref.
   *
   * @param ref {@code repo:branch:filepath}
   * @param description plain-English description of the issue to fix
   * @return proposal branch name, commit SHA, build status, and unified diff
   * @throws IllegalArgumentException if the ref is malformed or the file is not found
   */
  public String fixIssue(String ref, String description) {
    GitRef r = GitRef.parseWithPath(ref);
    if (description == null || description.isBlank()) {
      throw new IllegalArgumentException("description is required");
    }
    ProtectedPaths.check(List.of(r.path()), props.getProtectedPaths(), "fix_issue");
    log.info("FixIssueTool: repo={} branch={} file={}", r.repo(), r.branch(), r.path());

    String runId = GitWorkspace.newRunId();
    String proposalBranch = "git-agent/fix-issue/" + r.branch() + "/" + runId;
    File treeDir = workspace.checkout(r.repo(), r.branch(), "fix-issue/" + runId);
    try {
      File file = r.resolve(treeDir);
      if (!file.isFile()) {
        throw new IllegalArgumentException("File not found in branch: " + r.path());
      }
      workspace.startProposalBranch(treeDir, proposalBranch);
      return runPipeline(treeDir, file, r.repo(), r.path(), description, proposalBranch);
    } finally {
      workspace.remove(treeDir);
    }
  }

  /**
   * The repo map and related code for the prompts (git-agent#21); none in tests that don't set it.
   */
  private RepoContext repoContext;

  /**
   * Gives the prompts the repo map and related code (git-agent#21).
   *
   * @param repoContext the context source
   */
  @org.springframework.beans.factory.annotation.Autowired(required = false)
  public void setRepoContext(RepoContext repoContext) {
    this.repoContext = repoContext;
  }

  private String context(File tree, String repo, String query, java.util.Set<String> changing) {
    return repoContext == null ? "" : repoContext.section(tree, repo, query, changing);
  }

  private String runPipeline(
      File treeDir,
      File file,
      String repo,
      String filepath,
      String description,
      String proposalBranch) {
    String original = ToolSupport.read(file, filepath);
    // The repo map and the code related to the issue (git-agent#21), before the file it changes.
    String basePrompt =
        String.format(CODER_PROMPT_TEMPLATE, description)
            + context(treeDir, repo, description + " " + file.getName(), java.util.Set.of(filepath))
            + "\n\nFile to change: "
            + filepath
            + "\n\n";

    log.info("FixIssueTool: calling Coder for fix…");
    // A long file is changed with edit blocks, not rewritten whole (git-agent#16).
    String revised =
        ToolSupport.changeFile(
            coderModel, basePrompt + original, filepath, original, props.getEditMinLines());
    if (revised.isBlank()) {
      return "No changes — the Coder returned no content, so nothing was committed.";
    }
    ToolSupport.writeCode(treeDir, file, revised, filepath);
    if (git.run(treeDir, "diff", "--", filepath).isBlank()) {
      return "No changes — Coder produced identical content. The issue may already be fixed.";
    }

    BuildVerifier.Result build = verifier.verify(treeDir);
    if (!build.ok()) {
      log.info("FixIssueTool: build failed — retrying Coder with compiler output");
      // The current file is the previous revision: edit blocks apply to it.
      String retryPrompt =
          basePrompt
              + revised
              + "\n\nThe file above is your previous revision. "
              + BuildVerifier.coderFeedback(build);
      String retried =
          ToolSupport.changeFile(
              coderModel, retryPrompt, filepath, revised, props.getEditMinLines());
      if (!retried.isBlank()) {
        ToolSupport.writeCode(treeDir, file, retried, filepath);
        build = verifier.verify(treeDir);
      }
    }

    git.run(treeDir, "add", "--", filepath);
    String diff = git.run(treeDir, "diff", "--cached", "--unified=5");
    if (diff.isBlank()) {
      return "No changes — Coder produced identical content. The issue may already be fixed.";
    }
    git.run(
        treeDir, ToolSupport.commitArgs("Fix: ", description, " [git-agent]" + build.failureTag()));
    String sha = git.run(treeDir, "rev-parse", "HEAD").strip();
    workspace.pushProposalBranch(treeDir, proposalBranch);

    return "## Fix applied\n\n**Issue:** "
        + description
        + "\n**Proposal branch:** `"
        + proposalBranch
        + "`\n**Commit:** `"
        + sha
        + "`\n"
        + build.summary()
        + "\n\n"
        + ToolSupport.acceptDiscard(proposalBranch)
        + "\n---\n\n### Changes\n\n"
        + ToolSupport.diffBlock(diff, props.getReportMaxDiffLines(), "the proposal branch")
        + "\n"
        + BuildVerifier.failureSection(build);
  }
}

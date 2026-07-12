package com.lantz.gitagent.tools;

import com.lantz.gitagent.git.GitRunner;
import com.lantz.gitagent.git.GitWorkspace;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.ollama.OllamaChatModel;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

/**
 * MCP tool: {@code fix_issue}.
 *
 * <p>Applies a described fix to a single source file, commits the result to a proposal branch, and
 * pushes it to origin — the source branch is never modified.
 */
@Component
public class FixIssueTool {

  private static final Logger log = LoggerFactory.getLogger(FixIssueTool.class);
  private static final DateTimeFormatter TIMESTAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

  private static final String CODER_PROMPT_TEMPLATE =
      "You are a senior software engineer. "
          + "Fix the following issue in the provided file: %s\n\n"
          + "Rules:\n"
          + "  - Apply the minimal change needed to fix the described issue.\n"
          + "  - Do not refactor unrelated code.\n"
          + "  - Output ONLY the complete revised file — no explanation, no markdown fences.";

  private final GitWorkspace workspace;
  private final GitRunner git;
  private final OllamaChatModel coderModel;

  /**
   * Creates the tool with its git workspace, git runner, and coder model dependencies.
   *
   * @param workspace manages the bare clone cache and ephemeral working trees
   * @param git wraps git command execution (add/commit/push)
   * @param coderModel Ollama chat model used to apply the described fix
   */
  public FixIssueTool(
      GitWorkspace workspace,
      GitRunner git,
      @Qualifier("coderChatModel") OllamaChatModel coderModel) {
    this.workspace = workspace;
    this.git = git;
    this.coderModel = coderModel;
  }

  /**
   * Applies a fix to the file identified by the given ref.
   *
   * @param ref {@code repo:branch:filepath}
   * @param description plain-English description of the issue to fix
   * @return proposal branch name, commit SHA, and unified diff
   * @throws IllegalArgumentException if the ref is malformed or the file is not found
   */
  public String fixIssue(String ref, String description) {
    String[] parts = ref.split(":", 3);
    if (parts.length != 3) {
      throw new IllegalArgumentException("ref must be repo:branch:filepath, got: " + ref);
    }
    String repo = parts[0];
    String branch = parts[1];
    String filepath = parts[2];

    log.info("FixIssueTool: repo={} branch={} file={}", repo, branch, filepath);

    String timestamp = LocalDateTime.now().format(TIMESTAMP);
    String proposalBranch = "git-agent/fix-issue/" + branch + "/" + timestamp;
    String label = "fix-issue/" + timestamp;

    File bareDir = workspace.bareRepo(repo);
    workspace.createProposalBranch(bareDir, branch, proposalBranch);
    File treeDir = workspace.checkoutWorkingTree(bareDir, repo, proposalBranch, label);

    try {
      return runPipeline(treeDir, filepath, description, proposalBranch);
    } finally {
      workspace.removeWorkingTree(bareDir, treeDir);
    }
  }

  private String runPipeline(
      File treeDir, String filepath, String description, String proposalBranch) {

    File sourceFile = new File(treeDir, filepath);
    if (!sourceFile.exists()) {
      throw new IllegalArgumentException("File not found in branch: " + filepath);
    }

    String original;
    try {
      original = Files.readString(sourceFile.toPath());
    } catch (IOException e) {
      throw new RuntimeException("Failed to read " + filepath, e);
    }

    log.info("FixIssueTool: calling Coder for fix…");
    String prompt =
        String.format(CODER_PROMPT_TEMPLATE, description)
            + "\n\nFile: "
            + filepath
            + "\n\n"
            + original;
    String revised = coderModel.chat(UserMessage.from(prompt)).aiMessage().text();

    try {
      Files.writeString(sourceFile.toPath(), revised);
    } catch (IOException e) {
      throw new RuntimeException("Failed to write revised " + filepath, e);
    }

    git.run(treeDir, "add", filepath);
    String diff = git.run(treeDir, "diff", "--cached", "--unified=5");

    if (diff.isBlank()) {
      return "No changes — Coder produced identical content. The issue may already be fixed.";
    }

    git.run(treeDir, "commit", "-m", "Fix: " + description + " [git-agent]");
    String sha = git.run(treeDir, "rev-parse", "HEAD").strip();

    workspace.pushProposalBranch(treeDir, proposalBranch);

    return formatResult(proposalBranch, sha, description, diff);
  }

  private static String formatResult(
      String proposalBranch, String sha, String description, String diff) {
    return """
        ## Fix applied

        **Issue:** %s
        **Proposal branch:** `%s`
        **Commit:** `%s`

        To accept:
        ```
        git merge %s
        ```
        To discard:
        ```
        git push origin --delete %s
        ```

        ---

        ### Changes

        ```diff
        %s
        ```
        """
        .formatted(description, proposalBranch, sha, proposalBranch, proposalBranch, diff.strip());
  }
}

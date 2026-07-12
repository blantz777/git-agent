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
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

/**
 * MCP tool: {@code review_file}.
 *
 * <p>Checks out the target branch into an ephemeral working tree, asks the Coder to produce a
 * revised version of the file, generates a {@code git diff} within the working tree, then runs both
 * Critics in parallel with the original file and diff as context.
 *
 * <p>Read-only: the working tree is deleted after the review. No proposal branch is created.
 */
@Component
public class ReviewFileTool {

  private static final Logger log = LoggerFactory.getLogger(ReviewFileTool.class);
  private static final DateTimeFormatter TIMESTAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

  private static final String CODER_SYSTEM =
      "You are a senior software engineer performing a code review. "
          + "Return the complete revised file with all improvements applied. "
          + "Fix bugs, improve code quality, apply SOLID/DRY principles where appropriate. "
          + "Output ONLY the file content — no explanation, no markdown fences, no commentary.";

  private static final String CRITIC1_SYSTEM =
      "You are a code reviewer focused on correctness. "
          + "You will be given the file path, the original file for context, and a unified diff of proposed changes. "
          + "Review the diff for bugs, logic errors, edge cases, and null-safety risks. "
          + "Be specific: cite the +/- line from the diff. "
          + "Format your response as a numbered list of findings, or 'No issues found.' if clean.";

  private static final String CRITIC2_SYSTEM =
      "You are a code reviewer focused on design quality. "
          + "You will be given the file path, the original file for context, and a unified diff of proposed changes. "
          + "Review the diff for SOLID/DRY violations, security issues, and performance concerns. "
          + "Be specific: cite the +/- line from the diff. "
          + "Format your response as a numbered list of findings, or 'No issues found.' if clean.";

  private final GitWorkspace workspace;
  private final GitRunner git;
  private final OllamaChatModel coderModel;
  private final OllamaChatModel critic1Model;
  private final OllamaChatModel critic2Model;

  /**
   * Creates the tool with its git workspace, git runner, coder model, and both critic model
   * dependencies.
   *
   * @param workspace manages the bare clone cache and ephemeral working trees
   * @param git wraps git command execution, used to produce the file's diff
   * @param coderModel Ollama chat model used to produce a revised version of the file
   * @param critic1Model Ollama chat model used for the correctness/bugs review
   * @param critic2Model Ollama chat model used for the design-quality/security review
   */
  public ReviewFileTool(
      GitWorkspace workspace,
      GitRunner git,
      @Qualifier("coderChatModel") OllamaChatModel coderModel,
      @Qualifier("critic1ChatModel") OllamaChatModel critic1Model,
      @Qualifier("critic2ChatModel") OllamaChatModel critic2Model) {
    this.workspace = workspace;
    this.git = git;
    this.coderModel = coderModel;
    this.critic1Model = critic1Model;
    this.critic2Model = critic2Model;
  }

  /**
   * Runs the full review pipeline for the given git ref.
   *
   * @param ref {@code repo:branch:filepath}
   * @return markdown report containing the diff, and both Critic findings
   * @throws IllegalArgumentException if the ref is malformed
   */
  public String reviewFile(String ref) {
    String[] parts = ref.split(":", 3);
    if (parts.length != 3) {
      throw new IllegalArgumentException("ref must be repo:branch:filepath, got: " + ref);
    }
    String repo = parts[0];
    String branch = parts[1];
    String filepath = parts[2];

    log.info("ReviewFileTool: repo={} branch={} file={}", repo, branch, filepath);

    File bareDir = workspace.bareRepo(repo);
    String label = "review-file/" + LocalDateTime.now().format(TIMESTAMP);
    File treeDir = workspace.checkoutWorkingTree(bareDir, repo, branch, label);

    try {
      return runPipeline(treeDir, branch, filepath);
    } finally {
      workspace.removeWorkingTree(bareDir, treeDir);
    }
  }

  private String runPipeline(File treeDir, String branch, String filepath) {
    File sourceFile = new File(treeDir, filepath);
    if (!sourceFile.exists()) {
      throw new IllegalArgumentException("File not found in branch: " + filepath);
    }

    // 1. Read original content from the checked-out file
    String original;
    try {
      original = Files.readString(sourceFile.toPath());
    } catch (IOException e) {
      throw new RuntimeException("Failed to read " + filepath, e);
    }
    log.info("ReviewFileTool: read {} bytes from working tree", original.length());

    // 2. Coder → revised content
    log.info("ReviewFileTool: calling Coder…");
    String revised =
        coderModel
            .chat(UserMessage.from(CODER_SYSTEM + "\n\nFile: " + filepath + "\n\n" + original))
            .aiMessage()
            .text();

    // 3. Write revised content to the working tree file and run git diff
    String diff;
    try {
      Files.writeString(sourceFile.toPath(), revised);
      diff = git.run(treeDir, "diff", "--unified=5", filepath);
    } catch (IOException e) {
      throw new RuntimeException("Failed to write revised content", e);
    }

    if (diff.isBlank()) {
      log.info("ReviewFileTool: Coder produced no changes");
      diff = "(Coder produced no changes to this file.)";
    }

    // 4. Critics in parallel — filepath + original + diff
    String criticPrompt = buildCriticPrompt(filepath, original, diff);
    log.info("ReviewFileTool: running Critics in parallel…");
    CompletableFuture<String> c1 =
        CompletableFuture.supplyAsync(
            () ->
                critic1Model
                    .chat(UserMessage.from(CRITIC1_SYSTEM + "\n\n" + criticPrompt))
                    .aiMessage()
                    .text());
    CompletableFuture<String> c2 =
        CompletableFuture.supplyAsync(
            () ->
                critic2Model
                    .chat(UserMessage.from(CRITIC2_SYSTEM + "\n\n" + criticPrompt))
                    .aiMessage()
                    .text());

    try {
      return formatReport(filepath, branch, diff, c1.get(), c2.get());
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new RuntimeException("Critic review interrupted", e);
    } catch (ExecutionException e) {
      throw new RuntimeException("Critic review failed", e);
    }
  }

  private static String buildCriticPrompt(String filepath, String original, String diff) {
    return "File: "
        + filepath
        + "\n\n"
        + "=== Original file ===\n"
        + original
        + "\n\n"
        + "=== Proposed diff ===\n"
        + diff;
  }

  private static String formatReport(
      String filepath, String branch, String diff, String critic1, String critic2) {
    return """
        ## Review: `%s` @ `%s`

        ---

        ### Unified Diff (Coder improvements)

        ```diff
        %s
        ```

        ---

        ### Critic 1 — Correctness & Bugs

        %s

        ---

        ### Critic 2 — Design Quality & Security

        %s
        """
        .formatted(filepath, branch, diff.strip(), critic1.strip(), critic2.strip());
  }
}

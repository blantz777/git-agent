package com.lantz.gitagent.tools;

import com.lantz.gitagent.git.GitRunner;
import com.lantz.gitagent.git.GitWorkspace;
import com.lantz.gitagent.util.FileWalker;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.ollama.OllamaChatModel;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

/**
 * MCP tool: {@code deep_code_review}.
 *
 * <p>Runs the full Coder + dual-Critic review pipeline on every {@code .java} file identified by
 * the ref (single file, directory, or whole repo — excluding {@code src/test/}). Returns an
 * aggregated markdown report. Read-only — no proposal branch is created.
 */
@Component
public class DeepCodeReviewTool {

  private static final Logger log = LoggerFactory.getLogger(DeepCodeReviewTool.class);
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
   * @param git wraps git command execution, used to produce the per-file diff
   * @param coderModel Ollama chat model used to produce a revised version of each file
   * @param critic1Model Ollama chat model used for the correctness/bugs review
   * @param critic2Model Ollama chat model used for the design-quality/security review
   */
  public DeepCodeReviewTool(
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
   * Reviews the file or directory identified by the given ref.
   *
   * @param ref {@code repo:branch:path} — path may be a {@code .java} file, a directory, or omitted
   *     for the whole repo; {@code src/test/} is always excluded
   * @return aggregated markdown review report
   * @throws IllegalArgumentException if the ref is malformed or no source files are found
   */
  public String deepCodeReview(String ref) {
    String[] parts = ref.split(":", 3);
    if (parts.length < 2) {
      throw new IllegalArgumentException(
          "ref must be repo:branch or repo:branch:path, got: " + ref);
    }
    String repo = parts[0];
    String branch = parts[1];
    String path = parts.length == 3 ? parts[2] : "";

    log.info("DeepCodeReviewTool: repo={} branch={} path='{}'", repo, branch, path);

    String label = "deep-code-review/" + LocalDateTime.now().format(TIMESTAMP);
    File bareDir = workspace.bareRepo(repo);
    File treeDir = workspace.checkoutWorkingTree(bareDir, repo, branch, label);

    try {
      return runPipeline(treeDir, branch, path);
    } finally {
      workspace.removeWorkingTree(bareDir, treeDir);
    }
  }

  private String runPipeline(File treeDir, String branch, String path) {
    List<File> files = FileWalker.resolveJavaFiles(treeDir, path);
    if (files.isEmpty()) {
      throw new IllegalArgumentException("No .java source files found at path: " + path);
    }
    log.info("DeepCodeReviewTool: reviewing {} file(s)", files.size());

    StringBuilder report = new StringBuilder();
    report.append("# Deep Code Review @ `").append(branch).append("`\n\n");
    report.append("**Files reviewed:** ").append(files.size()).append("\n\n---\n\n");

    for (File file : files) {
      String relPath = FileWalker.repoRelativePath(treeDir, file);
      log.info("DeepCodeReviewTool: reviewing {}", relPath);
      report.append(reviewOneFile(treeDir, file, relPath));
      report.append("\n\n---\n\n");
    }

    return report.toString().strip();
  }

  private String reviewOneFile(File treeDir, File file, String relPath) {
    String original;
    try {
      original = Files.readString(file.toPath());
    } catch (IOException e) {
      return "### `" + relPath + "`\n\n_Error reading file: " + e.getMessage() + "_\n";
    }

    // Coder → revised content
    String revised =
        coderModel
            .chat(UserMessage.from(CODER_SYSTEM + "\n\nFile: " + relPath + "\n\n" + original))
            .aiMessage()
            .text();

    // Write revised, run git diff, restore original
    String diff;
    try {
      Files.writeString(file.toPath(), revised);
      diff = git.run(treeDir, "diff", "--unified=5", relPath);
      Files.writeString(file.toPath(), original); // restore — read-only tool
    } catch (IOException e) {
      throw new RuntimeException("Failed during diff for " + relPath, e);
    }

    if (diff.isBlank()) {
      return "### `" + relPath + "`\n\nCoder produced no suggested changes.\n";
    }

    // Critics in parallel
    String criticPrompt = buildCriticPrompt(relPath, original, diff);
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

    String critic1Result;
    String critic2Result;
    try {
      critic1Result = c1.get();
      critic2Result = c2.get();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new RuntimeException("Critic review interrupted for " + relPath, e);
    } catch (ExecutionException e) {
      throw new RuntimeException("Critic review failed for " + relPath, e);
    }

    return """
        ### `%s`

        #### Unified Diff (Coder improvements)

        ```diff
        %s
        ```

        #### Critic 1 — Correctness & Bugs

        %s

        #### Critic 2 — Design Quality & Security

        %s
        """
        .formatted(relPath, diff.strip(), critic1Result.strip(), critic2Result.strip());
  }

  private static String buildCriticPrompt(String filepath, String original, String diff) {
    return "File: "
        + filepath
        + "\n\n=== Original file ===\n"
        + original
        + "\n\n=== Proposed diff ===\n"
        + diff;
  }
}

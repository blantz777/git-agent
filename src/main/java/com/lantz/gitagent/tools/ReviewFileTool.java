package com.lantz.gitagent.tools;

import com.lantz.gitagent.git.GitRunner;
import com.lantz.gitagent.git.GitWorkspace;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.ollama.OllamaChatModel;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

/**
 * MCP tool: {@code review_file}.
 *
 * <p>Fetches a file via {@code git show}, asks the Coder to produce a fully revised version,
 * generates a unified diff, then runs both Critics in parallel on the diff. Read-only — no working
 * tree or proposal branch is created.
 */
@Component
public class ReviewFileTool {

  private static final Logger log = LoggerFactory.getLogger(ReviewFileTool.class);

  private static final String CODER_SYSTEM =
      "You are a senior software engineer performing a code review. "
          + "Return the complete revised file with all improvements applied. "
          + "Fix bugs, improve code quality, apply SOLID/DRY principles where appropriate. "
          + "Output ONLY the file content — no explanation, no markdown fences, no commentary.";

  private static final String CRITIC1_SYSTEM =
      "You are a code reviewer focused on correctness. "
          + "Review the following unified diff for bugs, logic errors, edge cases, and null-safety risks. "
          + "Be specific: cite the +/- line from the diff. "
          + "Format your response as a numbered list of findings, or 'No issues found.' if clean.";

  private static final String CRITIC2_SYSTEM =
      "You are a code reviewer focused on design quality. "
          + "Review the following unified diff for SOLID/DRY violations, security issues, and performance concerns. "
          + "Be specific: cite the +/- line from the diff. "
          + "Format your response as a numbered list of findings, or 'No issues found.' if clean.";

  private final GitWorkspace workspace;
  private final GitRunner git;
  private final OllamaChatModel coderModel;
  private final OllamaChatModel critic1Model;
  private final OllamaChatModel critic2Model;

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
   * @return markdown report containing the diff, Coder rationale, and both Critic findings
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

    // 1. Fetch original file content
    byte[] originalBytes = git.runBytes(bareDir, "show", branch + ":" + filepath);
    String original = new String(originalBytes);
    log.info("ReviewFileTool: fetched {} bytes", originalBytes.length);

    // 2. Coder → revised content
    log.info("ReviewFileTool: calling Coder…");
    String revised =
        coderModel.chat(UserMessage.from(CODER_SYSTEM + "\n\n" + original)).aiMessage().text();

    // 3. Diff original vs revised (temp files; git diff --no-index exits 1 when files differ)
    String diff = diffNoIndex(original, revised);

    if (diff.isBlank()) {
      log.info("ReviewFileTool: Coder produced no changes");
      diff = "(Coder produced no changes to this file.)";
    }

    // 4. Critics in parallel on the diff
    String diffForCritics = diff;
    log.info("ReviewFileTool: running Critics in parallel…");
    CompletableFuture<String> c1 =
        CompletableFuture.supplyAsync(
            () ->
                critic1Model
                    .chat(UserMessage.from(CRITIC1_SYSTEM + "\n\n" + diffForCritics))
                    .aiMessage()
                    .text());
    CompletableFuture<String> c2 =
        CompletableFuture.supplyAsync(
            () ->
                critic2Model
                    .chat(UserMessage.from(CRITIC2_SYSTEM + "\n\n" + diffForCritics))
                    .aiMessage()
                    .text());

    String critic1Result;
    String critic2Result;
    try {
      critic1Result = c1.get();
      critic2Result = c2.get();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new RuntimeException("Critic review interrupted", e);
    } catch (ExecutionException e) {
      throw new RuntimeException("Critic review failed", e);
    }

    return formatReport(filepath, branch, diff, critic1Result, critic2Result);
  }

  /**
   * Runs {@code git diff --no-index} on two strings written to temp files. git exits 1 when the
   * files differ (not an error) and exits 2 on actual errors, so we run via ProcessBuilder directly
   * rather than through {@link GitRunner}.
   */
  private String diffNoIndex(String original, String revised) {
    File tmpDir = workspace.createTempDir("review-diff-");
    try {
      File origFile = new File(tmpDir, "original");
      File revFile = new File(tmpDir, "revised");
      Files.writeString(origFile.toPath(), original);
      Files.writeString(revFile.toPath(), revised);

      ProcessBuilder pb =
          new ProcessBuilder(
                  "git",
                  "diff",
                  "--unified=5",
                  "--no-index",
                  origFile.getAbsolutePath(),
                  revFile.getAbsolutePath())
              .directory(tmpDir);

      Process p = pb.start();
      String out = new String(p.getInputStream().readAllBytes());
      int exit = p.waitFor();
      if (exit > 1) {
        String err = new String(p.getErrorStream().readAllBytes());
        throw new RuntimeException("git diff --no-index failed (exit " + exit + "): " + err);
      }
      return out;
    } catch (IOException | InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new RuntimeException("diff failed", e);
    } finally {
      deleteTempDir(tmpDir);
    }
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

  private static void deleteTempDir(File dir) {
    if (dir == null || !dir.exists()) return;
    File[] files = dir.listFiles();
    if (files != null) {
      for (File f : files) f.delete();
    }
    dir.delete();
  }
}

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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

/**
 * MCP tool: {@code document_file}.
 *
 * <p>Adds or updates Javadoc for all public classes, methods, and fields in a source file or every
 * {@code .java} file under a directory (recursive, excluding {@code src/test/}). Commits the result
 * to a proposal branch and pushes it to origin — the source branch is never modified.
 */
@Component
public class DocumentFileTool {

  private static final Logger log = LoggerFactory.getLogger(DocumentFileTool.class);
  private static final DateTimeFormatter TIMESTAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

  private static final String CODER_PROMPT =
      "You are a Java documentation expert. "
          + "Add or update Javadoc for all public classes, methods, and fields in this file. "
          + "Rules:\n"
          + "  - Preserve ALL existing code exactly — do not change any logic.\n"
          + "  - Write clear, concise Javadoc describing purpose and parameters.\n"
          + "  - Do not add @author or @version tags.\n"
          + "  - Output ONLY the complete file content — no explanation, no markdown fences.";

  private final GitWorkspace workspace;
  private final GitRunner git;
  private final OllamaChatModel coderModel;

  /**
   * Creates the tool with its git workspace, git runner, and coder model dependencies.
   *
   * @param workspace manages the bare clone cache and ephemeral working trees
   * @param git wraps git command execution (add/commit/push)
   * @param coderModel Ollama chat model used to add or update Javadoc in each file
   */
  public DocumentFileTool(
      GitWorkspace workspace,
      GitRunner git,
      @Qualifier("coderChatModel") OllamaChatModel coderModel) {
    this.workspace = workspace;
    this.git = git;
    this.coderModel = coderModel;
  }

  /**
   * Documents the file or directory identified by the given ref.
   *
   * @param ref {@code repo:branch:path} — path may be a {@code .java} file or a directory; omitting
   *     the path (i.e. {@code repo:branch}) documents the whole repo source tree
   * @return proposal branch name, commit SHA, and unified diff
   * @throws IllegalArgumentException if the ref is malformed or the path is not found
   */
  public String documentFile(String ref) {
    String[] parts = ref.split(":", 3);
    if (parts.length < 2) {
      throw new IllegalArgumentException(
          "ref must be repo:branch or repo:branch:path, got: " + ref);
    }
    String repo = parts[0];
    String branch = parts[1];
    String path = parts.length == 3 ? parts[2] : "";

    log.info("DocumentFileTool: repo={} branch={} path='{}'", repo, branch, path);

    String timestamp = LocalDateTime.now().format(TIMESTAMP);
    String proposalBranch = "git-agent/document-file/" + branch + "/" + timestamp;
    String label = "document-file/" + timestamp;

    File bareDir = workspace.bareRepo(repo);
    workspace.createProposalBranch(bareDir, branch, proposalBranch);
    File treeDir = workspace.checkoutWorkingTree(bareDir, repo, proposalBranch, label);

    try {
      return runPipeline(treeDir, path, proposalBranch);
    } finally {
      workspace.removeWorkingTree(bareDir, treeDir);
    }
  }

  private String runPipeline(File treeDir, String path, String proposalBranch) {

    List<File> files = FileWalker.resolveJavaFiles(treeDir, path);
    if (files.isEmpty()) {
      throw new IllegalArgumentException("No .java files found at path: " + path);
    }
    log.info("DocumentFileTool: {} file(s) to document", files.size());

    // Document each file and stage it
    for (File file : files) {
      String relPath = FileWalker.repoRelativePath(treeDir, file);
      log.info("DocumentFileTool: documenting {}", relPath);

      String original;
      try {
        original = Files.readString(file.toPath());
      } catch (IOException e) {
        throw new RuntimeException("Failed to read " + relPath, e);
      }

      String documented =
          coderModel
              .chat(UserMessage.from(CODER_PROMPT + "\n\nFile: " + relPath + "\n\n" + original))
              .aiMessage()
              .text();

      try {
        Files.writeString(file.toPath(), documented);
      } catch (IOException e) {
        throw new RuntimeException("Failed to write " + relPath, e);
      }

      git.run(treeDir, "add", relPath);
    }

    // Capture diff of staged changes before committing
    String diff = git.run(treeDir, "diff", "--cached", "--unified=5");
    if (diff.isBlank()) {
      return "No changes — Coder produced identical content for all files.";
    }

    // Commit
    String subject =
        files.size() == 1
            ? "Add Javadoc to " + FileWalker.repoRelativePath(treeDir, files.get(0))
            : "Add Javadoc to " + files.size() + " files";
    git.run(treeDir, "commit", "-m", subject + " [git-agent]");
    String sha = git.run(treeDir, "rev-parse", "HEAD").strip();

    // Push proposal branch to origin
    workspace.pushProposalBranch(treeDir, proposalBranch);

    return formatResult(proposalBranch, sha, diff);
  }

  private static String formatResult(String proposalBranch, String sha, String diff) {
    return """
        ## Javadoc added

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
        .formatted(proposalBranch, sha, proposalBranch, proposalBranch, diff.strip());
  }
}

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
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

/**
 * MCP tool: {@code add_unit_tests}.
 *
 * <p>Generates a complete JUnit 5 + Mockito test class for each {@code .java} source file
 * identified by the ref (single file, directory, or whole repo — excluding {@code src/test/}).
 * Skips source files that already have a corresponding test class. Commits all new test files to a
 * proposal branch and pushes it to origin — the source branch is never modified.
 */
@Component
public class AddUnitTestsTool {

  private static final Logger log = LoggerFactory.getLogger(AddUnitTestsTool.class);
  private static final DateTimeFormatter TIMESTAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

  private static final String CODER_PROMPT =
      "You are a Java testing expert. "
          + "Generate a complete, compilable unit test class for the following source file. "
          + "Rules:\n"
          + "  - Use JUnit 5 and Mockito.\n"
          + "  - Test all public methods with meaningful assertions.\n"
          + "  - Mock all external dependencies.\n"
          + "  - Do not test private methods directly.\n"
          + "  - Output ONLY the Java source — no explanation, no markdown fences.";

  private final GitWorkspace workspace;
  private final GitRunner git;
  private final OllamaChatModel coderModel;

  /**
   * Creates the tool with its git workspace, git runner, and coder model dependencies.
   *
   * @param workspace manages the bare clone cache and ephemeral working trees
   * @param git wraps git command execution (add/commit/push)
   * @param coderModel Ollama chat model used to generate each test class
   */
  public AddUnitTestsTool(
      GitWorkspace workspace,
      GitRunner git,
      @Qualifier("coderChatModel") OllamaChatModel coderModel) {
    this.workspace = workspace;
    this.git = git;
    this.coderModel = coderModel;
  }

  /**
   * Generates unit tests for the file or directory identified by the given ref.
   *
   * @param ref {@code repo:branch:path} — path may be a {@code .java} file, a directory, or omitted
   *     for the whole repo; {@code src/test/} is always excluded
   * @return proposal branch name, commit SHA, and list of generated test files
   * @throws IllegalArgumentException if the ref is malformed or no source files are found
   */
  public String addUnitTests(String ref) {
    String[] parts = ref.split(":", 3);
    if (parts.length < 2) {
      throw new IllegalArgumentException(
          "ref must be repo:branch or repo:branch:path, got: " + ref);
    }
    String repo = parts[0];
    String branch = parts[1];
    String path = parts.length == 3 ? parts[2] : "";

    log.info("AddUnitTestsTool: repo={} branch={} path='{}'", repo, branch, path);

    String timestamp = LocalDateTime.now().format(TIMESTAMP);
    String proposalBranch = "git-agent/add-unit-tests/" + branch + "/" + timestamp;
    String label = "add-unit-tests/" + timestamp;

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
    List<File> sourceFiles = FileWalker.resolveJavaFiles(treeDir, path);
    if (sourceFiles.isEmpty()) {
      throw new IllegalArgumentException("No .java source files found at path: " + path);
    }

    List<String> generated = new ArrayList<>();
    List<String> skipped = new ArrayList<>();

    for (File sourceFile : sourceFiles) {
      String sourceRelPath = FileWalker.repoRelativePath(treeDir, sourceFile);
      File testFile = deriveTestFile(treeDir, sourceFile);
      String testRelPath = FileWalker.repoRelativePath(treeDir, testFile);

      if (testFile.exists()) {
        log.info("AddUnitTestsTool: skipping {} — test file already exists", sourceRelPath);
        skipped.add(testRelPath);
        continue;
      }

      log.info("AddUnitTestsTool: generating tests for {}", sourceRelPath);

      String sourceContent;
      try {
        sourceContent = Files.readString(sourceFile.toPath());
      } catch (IOException e) {
        throw new RuntimeException("Failed to read " + sourceRelPath, e);
      }

      String testContent =
          coderModel
              .chat(
                  UserMessage.from(
                      CODER_PROMPT + "\n\nFile: " + sourceRelPath + "\n\n" + sourceContent))
              .aiMessage()
              .text();

      try {
        testFile.getParentFile().mkdirs();
        Files.writeString(testFile.toPath(), testContent);
      } catch (IOException e) {
        throw new RuntimeException("Failed to write " + testRelPath, e);
      }

      git.run(treeDir, "add", testRelPath);
      generated.add(testRelPath);
    }

    if (generated.isEmpty()) {
      return "No new test files generated — all source files already have corresponding tests.";
    }

    // Capture staged diff before committing
    String diff = git.run(treeDir, "diff", "--cached", "--unified=5");

    String subject =
        generated.size() == 1
            ? "Add unit tests for " + generated.get(0)
            : "Add unit tests for " + generated.size() + " classes";
    git.run(treeDir, "commit", "-m", subject + " [git-agent]");
    String sha = git.run(treeDir, "rev-parse", "HEAD").strip();

    workspace.pushProposalBranch(treeDir, proposalBranch);

    return formatResult(proposalBranch, sha, generated, skipped, diff);
  }

  /**
   * Derives the test file path from a source file path.
   *
   * <p>Example: {@code src/main/java/com/lantz/Foo.java} → {@code
   * src/test/java/com/lantz/FooTest.java}
   */
  private static File deriveTestFile(File treeDir, File sourceFile) {
    String rel = FileWalker.repoRelativePath(treeDir, sourceFile);
    String testRel = rel.replace("src/main/", "src/test/");
    if (testRel.equals(rel)) {
      // Source file is not under src/main/ — place test alongside with Test suffix
      testRel = rel.replace(".java", "Test.java");
    } else {
      testRel = testRel.replace(".java", "Test.java");
    }
    return new File(treeDir, testRel);
  }

  private static String formatResult(
      String proposalBranch,
      String sha,
      List<String> generated,
      List<String> skipped,
      String diff) {
    StringBuilder sb = new StringBuilder();
    sb.append("## Unit tests generated\n\n");
    sb.append("**Proposal branch:** `").append(proposalBranch).append("`\n");
    sb.append("**Commit:** `").append(sha).append("`\n\n");
    sb.append("To accept:\n```\ngit merge ").append(proposalBranch).append("\n```\n");
    sb.append("To discard:\n```\ngit push origin --delete ")
        .append(proposalBranch)
        .append("\n```\n\n");

    sb.append("**Generated (").append(generated.size()).append("):**\n");
    generated.forEach(f -> sb.append("- `").append(f).append("`\n"));

    if (!skipped.isEmpty()) {
      sb.append("\n**Skipped — test already exists (").append(skipped.size()).append("):**\n");
      skipped.forEach(f -> sb.append("- `").append(f).append("`\n"));
    }

    sb.append("\n---\n\n### Changes\n\n```diff\n").append(diff.strip()).append("\n```\n");
    return sb.toString();
  }
}

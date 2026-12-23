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
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import net.blantz.gitagent.config.GitAgentProperties;
import net.blantz.gitagent.git.FileWalker;
import net.blantz.gitagent.git.GitRef;
import net.blantz.gitagent.git.GitRunner;
import net.blantz.gitagent.git.GitWorkspace;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

/**
 * MCP tool: {@code add_unit_tests}.
 *
 * <p>Generates a JUnit 5 + Mockito test class for each {@code .java} source file identified by the
 * ref (single file, directory, or whole repo — excluding {@code src/test/}), skipping source files
 * that already have a test class. The generated tests are compiled with {@link BuildVerifier}; each
 * test class named in the compiler output is regenerated once with that output as feedback. The
 * result is committed to a proposal branch and pushed — tagged {@code [does-not-compile]} if the
 * build still fails. The source branch is never modified.
 */
@Component
public class AddUnitTestsTool {

  private static final Logger log = LoggerFactory.getLogger(AddUnitTestsTool.class);

  private static final String CODER_PROMPT = Prompts.text("add-unit-tests-tool/coder-prompt.txt");

  private final GitWorkspace workspace;
  private final GitRunner git;
  private final OllamaChatModel coderModel;
  private final BuildVerifier verifier;
  private final GitAgentProperties props;
  private final SkillLibrary skills;

  /**
   * Creates the tool.
   *
   * @param workspace manages the bare clone cache and per-run working trees
   * @param git wraps git command execution (add/commit)
   * @param coderModel Ollama chat model used to generate each test class
   * @param verifier compiles the working tree before committing
   * @param props git-agent configuration (report size limits)
   * @param skills the skills added to the coder prompt ({@code git-agent.tool-skills})
   */
  public AddUnitTestsTool(
      GitWorkspace workspace,
      GitRunner git,
      @Qualifier("coderChatModel") OllamaChatModel coderModel,
      BuildVerifier verifier,
      GitAgentProperties props,
      SkillLibrary skills) {
    this.workspace = workspace;
    this.git = git;
    this.coderModel = coderModel;
    this.verifier = verifier;
    this.props = props;
    this.skills = skills;
  }

  /**
   * Generates unit tests for the file or directory identified by the given ref.
   *
   * @param ref {@code repo:branch:path} — path may be a {@code .java} file, a directory, or omitted
   *     for the whole repo; {@code src/test/} is always excluded
   * @return proposal branch name, commit SHA, build status, and list of generated test files
   * @throws IllegalArgumentException if the ref is malformed or no source files are found
   */
  public String addUnitTests(String ref) {
    GitRef r = GitRef.parse(ref);
    log.info("AddUnitTestsTool: repo={} branch={} path='{}'", r.repo(), r.branch(), r.path());

    String runId = GitWorkspace.newRunId();
    String proposalBranch = "git-agent/add-unit-tests/" + r.branch() + "/" + runId;
    File treeDir = workspace.checkout(r.repo(), r.branch(), "add-unit-tests/" + runId);
    try {
      List<File> sources = FileWalker.resolveJavaFiles(treeDir, r.path());
      if (sources.isEmpty()) {
        throw new IllegalArgumentException("No .java source files found at path: " + r.path());
      }
      workspace.startProposalBranch(treeDir, proposalBranch);
      return runPipeline(treeDir, sources, proposalBranch);
    } finally {
      workspace.remove(treeDir);
    }
  }

  private String runPipeline(File treeDir, List<File> sources, String proposalBranch) {
    // test rel path → source rel path, for files generated in this run
    Map<String, String> generated = new LinkedHashMap<>();
    List<String> skipped = new ArrayList<>();
    List<String> empty = new ArrayList<>();

    for (File source : sources) {
      String sourceRel = FileWalker.repoRelativePath(treeDir, source);
      if (source.getName().endsWith("Test.java")) {
        // A test class living outside src/test/ (e.g. generated alongside a root-level source by
        // an earlier run) — never generate FooTestTest.
        skipped.add(sourceRel);
        continue;
      }
      String testRel = deriveTestPath(sourceRel);
      File testFile = new File(treeDir, testRel);
      if (testFile.exists()) {
        log.info("AddUnitTestsTool: skipping {} — test file already exists", sourceRel);
        skipped.add(testRel);
        continue;
      }
      log.info("AddUnitTestsTool: generating tests for {}", sourceRel);
      String content = generate(treeDir, sourceRel, null);
      if (content.isBlank()) {
        log.warn("AddUnitTestsTool: Coder returned nothing for {}", sourceRel);
        empty.add(sourceRel);
        continue;
      }
      ToolSupport.write(testFile, content, testRel);
      generated.put(testRel, sourceRel);
    }

    if (generated.isEmpty()) {
      return empty.isEmpty()
          ? "No new test files generated — all source files already have corresponding tests."
          : "No test files generated — the Coder returned no content for: " + empty;
    }

    BuildVerifier.Result build = verifier.verify(treeDir);
    if (!build.ok()) {
      List<String> broken = failingFiles(generated.keySet(), build.output());
      log.info("AddUnitTestsTool: build failed — regenerating {} test file(s)", broken.size());
      for (String testRel : broken) {
        String feedback =
            BuildVerifier.coderFeedback(build)
                + "\n\nPrevious version of "
                + testRel
                + ":\n"
                + ToolSupport.read(new File(treeDir, testRel), testRel);
        ToolSupport.write(
            new File(treeDir, testRel),
            generate(treeDir, Objects.requireNonNull(generated.get(testRel), testRel), feedback),
            testRel);
      }
      if (!broken.isEmpty()) {
        build = verifier.verify(treeDir);
      }
    }

    for (String testRel : generated.keySet()) {
      git.run(treeDir, "add", "--", testRel);
    }
    String diff = git.run(treeDir, "diff", "--cached", "--unified=5");
    List<String> testPaths = List.copyOf(generated.keySet());
    String subject =
        testPaths.size() == 1
            ? "Add unit tests for " + testPaths.get(0)
            : "Add unit tests for " + testPaths.size() + " classes";
    git.run(treeDir, "commit", "-m", subject + " [git-agent]" + build.failureTag());
    String sha = git.run(treeDir, "rev-parse", "HEAD").strip();
    workspace.pushProposalBranch(treeDir, proposalBranch);

    return formatResult(proposalBranch, sha, testPaths, skipped, empty, diff, build);
  }

  private String generate(File treeDir, String sourceRel, @Nullable String feedback) {
    String source = ToolSupport.read(new File(treeDir, sourceRel), sourceRel);
    String prompt =
        CODER_PROMPT
            + skills.forTool("add_unit_tests")
            + "\n\nFile: "
            + sourceRel
            + "\n\n"
            + source
            + (feedback == null ? "" : "\n\n" + feedback)
            + "\n\nOutput ONLY the Java source of the test class.";
    return ToolSupport.chatFile(coderModel, prompt, sourceRel);
  }

  /** Returns the generated test files that the build output names. */
  static List<String> failingFiles(Iterable<String> testPaths, String buildOutput) {
    List<String> failing = new ArrayList<>();
    for (String testRel : testPaths) {
      if (buildOutput.contains(testRel)) {
        failing.add(testRel);
      }
    }
    return failing;
  }

  /**
   * Derives the test file path from a source file path.
   *
   * <p>{@code src/main/java/net/blantz/Foo.java} → {@code src/test/java/net/blantz/FooTest.java}; a
   * source outside {@code src/main/} gets its test alongside it.
   */
  static String deriveTestPath(String sourceRel) {
    String base = sourceRel.substring(0, sourceRel.length() - ".java".length()) + "Test.java";
    if (base.startsWith("src/main/")) {
      return "src/test/" + base.substring("src/main/".length());
    }
    return base.replace("/src/main/", "/src/test/");
  }

  private String formatResult(
      String proposalBranch,
      String sha,
      List<String> generated,
      List<String> skipped,
      List<String> empty,
      String diff,
      BuildVerifier.Result build) {
    StringBuilder sb = new StringBuilder();
    sb.append("## Unit tests generated\n\n");
    sb.append("**Proposal branch:** `").append(proposalBranch).append("`\n");
    sb.append("**Commit:** `").append(sha).append("`\n");
    sb.append(build.summary()).append("\n\n");
    sb.append(ToolSupport.acceptDiscard(proposalBranch)).append('\n');

    sb.append("**Generated (").append(generated.size()).append("):**\n");
    generated.forEach(f -> sb.append("- `").append(f).append("`\n"));

    if (!skipped.isEmpty()) {
      sb.append("\n**Skipped — test already exists (").append(skipped.size()).append("):**\n");
      skipped.forEach(f -> sb.append("- `").append(f).append("`\n"));
    }

    if (!empty.isEmpty()) {
      sb.append("\n**No tests — Coder returned no content (").append(empty.size()).append("):**\n");
      empty.forEach(f -> sb.append("- `").append(f).append("`\n"));
    }

    sb.append("\n---\n\n### Changes\n\n")
        .append(ToolSupport.diffBlock(diff, props.getReportMaxDiffLines(), "the proposal branch"))
        .append('\n')
        .append(BuildVerifier.failureSection(build));
    return sb.toString();
  }
}

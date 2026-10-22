package com.lantz.gitagent.tools;

import com.lantz.gitagent.config.GitAgentProperties;
import com.lantz.gitagent.git.GitRef;
import com.lantz.gitagent.git.GitWorkspace;
import java.io.File;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * MCP tool: {@code review_file}.
 *
 * <p>Clones the target branch into a per-run working tree, runs the {@link ReviewPipeline} on the
 * file, and returns the Coder's diff with both Critics' findings.
 *
 * <p>Read-only: the working tree is deleted after the review. No proposal branch is created.
 */
@Component
public class ReviewFileTool {

  private static final Logger log = LoggerFactory.getLogger(ReviewFileTool.class);

  private final GitWorkspace workspace;
  private final ReviewPipeline pipeline;
  private final GitAgentProperties props;

  /**
   * Creates the tool.
   *
   * @param workspace manages the bare clone cache and per-run working trees
   * @param pipeline the shared Coder + dual-Critic review
   * @param props git-agent configuration (report size limits)
   */
  public ReviewFileTool(GitWorkspace workspace, ReviewPipeline pipeline, GitAgentProperties props) {
    this.workspace = workspace;
    this.pipeline = pipeline;
    this.props = props;
  }

  /**
   * Runs the full review pipeline for the given git ref.
   *
   * @param ref {@code repo:branch:filepath}
   * @return markdown report containing the diff, and both Critic findings
   * @throws IllegalArgumentException if the ref is malformed or the file does not exist
   */
  public String reviewFile(String ref) {
    GitRef r = GitRef.parseWithPath(ref);
    log.info("ReviewFileTool: repo={} branch={} file={}", r.repo(), r.branch(), r.path());

    File treeDir =
        workspace.checkout(r.repo(), r.branch(), "review-file/" + GitWorkspace.newRunId());
    try {
      File file = r.resolve(treeDir);
      if (!file.isFile()) {
        throw new IllegalArgumentException("File not found in branch: " + r.path());
      }
      ReviewPipeline.FileReview review = pipeline.review(treeDir, file, r.path());
      return formatReport(r.path(), r.branch(), review, props.getReportMaxDiffLines());
    } finally {
      workspace.remove(treeDir);
    }
  }

  static String formatReport(
      String filepath, String branch, ReviewPipeline.FileReview review, int maxDiffLines) {
    StringBuilder sb = new StringBuilder();
    sb.append("## Review: `").append(filepath).append("` @ `").append(branch).append("`\n\n");
    if (!review.changed()) {
      sb.append("The Coder proposed no changes to this file, so the Critics were not run.\n");
      return sb.toString();
    }
    sb.append("---\n\n### Unified Diff (Coder improvements)\n\n")
        .append(ToolSupport.diffBlock(review.diff(), maxDiffLines, "a local review of the file"))
        .append("\n\n---\n\n### Critic 1 — Correctness & Bugs\n\n")
        .append(review.critic1())
        .append("\n\n---\n\n### Critic 2 — Design Quality & Security\n\n")
        .append(review.critic2())
        .append('\n');
    return sb.toString();
  }
}

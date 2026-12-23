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
package net.blantz.gitagent.review;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import net.blantz.gitagent.config.GitAgentProperties;
import net.blantz.gitagent.git.FileWalker;
import net.blantz.gitagent.git.GitRef;
import net.blantz.gitagent.git.GitWorkspace;
import net.blantz.gitagent.pulls.ReviewIssue;
import net.blantz.gitagent.pulls.ReviewIssues;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * MCP tool: {@code deep_code_review}.
 *
 * <p>Runs the {@link ReviewPipeline} on every {@code .java} file identified by the ref (single
 * file, directory, or whole repo — excluding {@code src/test/}) and returns an aggregated markdown
 * report. At most {@code git-agent.deep-review-max-files} files are reviewed per call; the rest are
 * listed so the caller can narrow the path. A failure on one file (e.g. it is too large for the
 * model's context window) is reported in that file's section and the review carries on. Read-only —
 * no proposal branch is created. With the pull-request flow on, the report is also filed as a
 * review issue whose findings can be picked for fixing ({@link ReviewIssues}, git-agent#9).
 */
@Component
public class DeepCodeReviewTool {

  private static final Logger log = LoggerFactory.getLogger(DeepCodeReviewTool.class);

  private final GitWorkspace workspace;
  private final ReviewPipeline pipeline;
  private final GitAgentProperties props;
  private final ReviewIssues reviewIssues;

  /**
   * Creates the tool.
   *
   * @param workspace manages the bare clone cache and per-run working trees
   * @param pipeline the shared Coder + dual-Critic review
   * @param props git-agent configuration (file cap, report size limits)
   * @param reviewIssues files the review as an issue when the pull-request flow is on
   */
  public DeepCodeReviewTool(
      GitWorkspace workspace,
      ReviewPipeline pipeline,
      GitAgentProperties props,
      ReviewIssues reviewIssues) {
    this.workspace = workspace;
    this.pipeline = pipeline;
    this.props = props;
    this.reviewIssues = reviewIssues;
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
    GitRef r = GitRef.parse(ref);
    log.info("DeepCodeReviewTool: repo={} branch={} path='{}'", r.repo(), r.branch(), r.path());

    File treeDir =
        workspace.checkout(r.repo(), r.branch(), "deep-code-review/" + GitWorkspace.newRunId());
    try {
      return runPipeline(treeDir, r);
    } finally {
      workspace.remove(treeDir);
    }
  }

  private String runPipeline(File treeDir, GitRef r) {
    List<File> files = FileWalker.resolveJavaFiles(treeDir, r.path());
    if (files.isEmpty()) {
      throw new IllegalArgumentException("No .java source files found at path: " + r.path());
    }
    int cap = Math.max(1, props.getDeepReviewMaxFiles());
    List<File> reviewed = files.subList(0, Math.min(cap, files.size()));
    List<File> notReviewed = files.subList(reviewed.size(), files.size());
    log.info("DeepCodeReviewTool: reviewing {} of {} file(s)", reviewed.size(), files.size());

    StringBuilder report = new StringBuilder();
    report.append("# Deep Code Review @ `").append(r.branch()).append("`\n\n");
    report.append("**Files reviewed:** ").append(reviewed.size());
    if (!notReviewed.isEmpty()) {
      report.append(" of ").append(files.size());
    }
    report.append("\n\n---\n\n");

    List<ReviewIssue.FileFindings> findings = new ArrayList<>();
    for (File file : reviewed) {
      String relPath = FileWalker.repoRelativePath(treeDir, file);
      log.info("DeepCodeReviewTool: reviewing {}", relPath);
      report.append(reviewOneFile(treeDir, file, relPath, findings)).append("\n\n---\n\n");
    }

    if (!notReviewed.isEmpty()) {
      report
          .append("## Not reviewed (over the ")
          .append(cap)
          .append("-file limit)\n\nCall again with a narrower path to review these:\n\n");
      for (File file : notReviewed) {
        report.append("- `").append(FileWalker.repoRelativePath(treeDir, file)).append("`\n");
      }
    }
    String text = report.toString().strip();
    return ReviewFileTool.withIssue(
        reviewIssues, "deep_code_review", r, findings, text, props.getPulls().getTrigger());
  }

  private String reviewOneFile(
      File treeDir, File file, String relPath, List<ReviewIssue.FileFindings> findings) {
    ReviewPipeline.FileReview review;
    try {
      review = pipeline.review(treeDir, file, relPath);
    } catch (RuntimeException e) {
      log.warn("DeepCodeReviewTool: review of {} failed: {}", relPath, e.getMessage());
      return "### `" + relPath + "`\n\n_Review failed: " + e.getMessage() + "_\n";
    }
    if (!review.changed()) {
      return "### `" + relPath + "`\n\nCoder produced no suggested changes.\n";
    }
    ReviewReport.Findings found = ReviewReport.currentFindings(review);
    findings.add(new ReviewIssue.FileFindings(relPath, found.correctness(), found.design()));
    return "### `"
        + relPath
        + "`\n\n"
        + ReviewReport.body(
                review, props.getReportMaxDiffLines(), "review_file on this file", "####")
            .strip()
        + "\n";
  }
}

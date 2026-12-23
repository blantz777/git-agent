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
import java.util.List;
import net.blantz.gitagent.config.GitAgentProperties;
import net.blantz.gitagent.git.GitRef;
import net.blantz.gitagent.git.GitWorkspace;
import net.blantz.gitagent.pulls.ReviewIssue;
import net.blantz.gitagent.pulls.ReviewIssues;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * MCP tool: {@code review_file}.
 *
 * <p>Clones the target branch into a per-run working tree, runs the {@link ReviewPipeline} on the
 * file, and returns the Coder's diff with both Critics' findings.
 *
 * <p>Read-only: the working tree is deleted after the review. No proposal branch is created. With
 * the pull-request flow on, the report is also filed as a review issue whose findings can be picked
 * for fixing ({@link ReviewIssues}, git-agent#9).
 */
@Component
public class ReviewFileTool {

  private static final Logger log = LoggerFactory.getLogger(ReviewFileTool.class);

  private final GitWorkspace workspace;
  private final ReviewPipeline pipeline;
  private final GitAgentProperties props;
  private final ReviewIssues reviewIssues;

  /**
   * Creates the tool.
   *
   * @param workspace manages the bare clone cache and per-run working trees
   * @param pipeline the shared Coder + dual-Critic review
   * @param props git-agent configuration (report size limits)
   * @param reviewIssues files the review as an issue when the pull-request flow is on
   */
  public ReviewFileTool(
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
      String report = formatReport(r.path(), r.branch(), review, props.getReportMaxDiffLines());
      if (!review.changed()) {
        return report;
      }
      ReviewReport.Findings found = ReviewReport.currentFindings(review);
      return withIssue(
          reviewIssues,
          "review_file",
          r,
          List.of(new ReviewIssue.FileFindings(r.path(), found.correctness(), found.design())),
          report,
          props.getPulls().getTrigger());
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
    sb.append(ReviewReport.body(review, maxDiffLines, "a local review of the file", "###"));
    return sb.toString().strip() + "\n";
  }

  /**
   * A review's report, filed as a review issue first when they are on: the report then starts with
   * the issue's link, or says why it couldn't be filed.
   *
   * @param issues the review issues
   * @param tool the review tool
   * @param ref what was reviewed
   * @param findings each file's findings in the current version
   * @param report the report
   * @param trigger the comment prefix that asks git-agent for something
   * @return the report to answer with
   */
  static String withIssue(
      ReviewIssues issues,
      String tool,
      GitRef ref,
      List<ReviewIssue.FileFindings> findings,
      String report,
      String trigger) {
    if (issues == null || !issues.enabled() || findings.isEmpty()) {
      return report;
    }
    String full = ref.repo() + ":" + ref.branch() + (ref.path().isEmpty() ? "" : ":" + ref.path());
    try {
      String url = issues.file(tool, full, ref.repo(), ref.branch(), findings, report);
      return "**Review issue:** "
          + url
          + " (tick findings there, or comment `"
          + trigger
          + " fix 1, 4`, and git-agent fixes each file's picks in a pull request of its own)\n\n"
          + report;
    } catch (RuntimeException e) {
      log.warn("{}: couldn't file the review issue: {}", tool, e.getMessage());
      return "_The review issue couldn't be filed: " + e.getMessage() + "_\n\n" + report;
    }
  }
}

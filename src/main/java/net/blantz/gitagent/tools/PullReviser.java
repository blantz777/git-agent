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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.blantz.gitagent.config.GitAgentProperties;
import net.blantz.gitagent.forgejo.ForgejoClient.PullInfo;
import net.blantz.gitagent.git.GitRef;
import net.blantz.gitagent.git.GitRunner;
import net.blantz.gitagent.git.GitWorkspace;
import net.blantz.gitagent.util.LlmText;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

/**
 * Changes one of git-agent's pull requests as asked (a review, a {@code /git-agent} comment, a
 * failed check's output): it clones the pull request's branch from git-agent's fork, merges the
 * base branch in if it moved (a conflict is left to you, labelled needs-you), lets the planner pick
 * the files, has the coder rewrite each, runs the build check (one retry with its errors), and
 * pushes one new commit to the same branch: no force push, so a reviewer sees only what changed.
 */
@Component
public class PullReviser {

  /** Files one revision may rewrite. */
  static final int MAX_FILES = 10;

  private static final Logger log = LoggerFactory.getLogger(PullReviser.class);
  private static final Pattern PLANNED_PATH =
      Pattern.compile("(?m)^\\s*(?:\\d+[.)]|[-*])\\s*`?([\\w./-]+\\.[\\w]+)`?");

  private static final String PLAN_PROMPT =
      """
      You revise a pull request. Below are what was asked, the pull request's title and \
      description, and its changes so far (a diff against its base branch).

      What was asked:
      %s

      Pull request: %s

      %s

      Its changes so far:
      %s
      %s

      List the files to change for what was asked, one per line as "1. path/to/File.java — what \
      to change", paths relative to the repo root. Normally these are files the pull request \
      already changes or that the request names. List nothing else.
      """;

  private static final String CODE_PROMPT =
      """
      You revise a file of a pull request.

      What was asked:
      %s

      The pull request's changes so far:
      %s

      Change only what the request needs. Answer with the complete new content of %s, nothing \
      else. Its current content%s:

      %s
      """;

  /**
   * What a revision did.
   *
   * @param pushed whether a commit was pushed to the pull request's branch
   * @param summary what happened, as Markdown for the reply
   */
  public record Outcome(boolean pushed, String summary, boolean needsYou) {

    /**
     * An outcome that doesn't wait on you.
     *
     * @param pushed whether a commit was pushed to the pull request's branch
     * @param summary what happened, as Markdown for the reply
     */
    public Outcome(boolean pushed, String summary) {
      this(pushed, summary, false);
    }
  }

  /** The commit-message line naming what a revision answered. */
  static final String ANSWERED = "git-agent-answered: ";

  private final GitWorkspace workspace;
  private final GitRunner git;
  private final OllamaChatModel planner;
  private final OllamaChatModel coder;
  private final BuildVerifier verifier;
  private final GitAgentProperties props;

  /**
   * Creates the reviser.
   *
   * @param workspace clones the fork's branch
   * @param git runs git
   * @param planner picks the files
   * @param coder rewrites them
   * @param verifier the build check
   * @param props report limits
   */
  public PullReviser(
      GitWorkspace workspace,
      GitRunner git,
      @Qualifier("plannerChatModel") OllamaChatModel planner,
      @Qualifier("coderChatModel") OllamaChatModel coder,
      BuildVerifier verifier,
      GitAgentProperties props) {
    this.workspace = workspace;
    this.git = git;
    this.planner = planner;
    this.coder = coder;
    this.verifier = verifier;
    this.props = props;
  }

  /**
   * The repo map and related code for the prompts (git-agent#21); none in tests that don't set it.
   */
  private RepoContext repoContext;

  /**
   * Gives the prompts the repo map and related code (git-agent#21).
   *
   * @param repoContext the context source
   */
  @org.springframework.beans.factory.annotation.Autowired(required = false)
  public void setRepoContext(RepoContext repoContext) {
    this.repoContext = repoContext;
  }

  private String context(File tree, String repo, String query, java.util.Set<String> changing) {
    return repoContext == null ? "" : repoContext.section(tree, repo, query, changing);
  }

  /**
   * Revises a pull request.
   *
   * @param repo git-agent's name for the repo ({@code git-agent.repos} key)
   * @param pr the pull request
   * @param request what was asked, or a failed check's output with what to do about it
   * @param what a few words for the commit subject, such as "review 41"
   * @param answers the marker key of what this answers, such as {@code comment:12}; each commit
   *     carries it as a {@code git-agent-answered:} line, so a revision whose reply was never
   *     posted is recognised instead of being made again (git-agent#17)
   * @return what happened
   */
  public Outcome revise(String repo, PullInfo pr, String request, String what, String answers) {
    File tree = workspace.checkoutFork(repo, pr.branch(), "revise-pr/" + GitWorkspace.newRunId());
    try {
      String trailer = ANSWERED + answers;
      String earlier =
          git.run(tree, "log", "-1", "--format=%h", "--grep=^" + trailer + "$", "HEAD").strip();
      if (!earlier.isEmpty()) {
        return new Outcome(
            true,
            "**Commit:** `"
                + earlier
                + "`, pushed earlier: the reply to it couldn't be posted then, so nothing was"
                + " changed again.");
      }
      git.run(tree, "fetch", "--quiet", "upstream", pr.base());
      String base = git.run(tree, "rev-parse", "FETCH_HEAD").strip();
      if (!git.test(
          tree,
          "merge",
          "--quiet",
          "--no-edit",
          "-m",
          "Merge " + pr.base() + " into " + pr.branch() + " [git-agent]",
          "-m",
          trailer,
          base)) {
        git.test(tree, "merge", "--abort");
        return new Outcome(
            false,
            "The base branch `"
                + pr.base()
                + "` has moved and conflicts with this pull request, so git-agent changed"
                + " nothing. Merge `"
                + pr.base()
                + "` into it yourself, then ask again.",
            true); // git-agent#17: a conflict is yours to resolve, so the PR gets needs-you
      }
      boolean merged = !"0".equals(git.run(tree, "rev-list", "--count", "@{u}..HEAD").strip());
      String diff =
          LlmText.truncateLines(
              git.run(tree, "diff", base + "...HEAD"), props.getReportMaxDiffLines(), "the PR");
      String plan =
          ToolSupport.chatProse(
              planner,
              String.format(
                  PLAN_PROMPT,
                  request,
                  pr.title(),
                  pr.body(),
                  diff,
                  // The repo map and related code, so it can name files the diff doesn't
                  // (git-agent#21).
                  context(tree, repo, request, java.util.Set.of())));
      List<String> paths = paths(tree, plan);
      if (paths.isEmpty()) {
        return new Outcome(
            false,
            "git-agent couldn't tell which files to change. The planner answered:\n\n> "
                + LlmText.truncateLines(plan.strip(), 20, "the answer").replace("\n", "\n> "));
      }
      List<String> protectedPaths = ProtectedPaths.refused(paths, props.getProtectedPaths());
      if (!protectedPaths.isEmpty()) {
        return new Outcome(false, ProtectedPaths.message(protectedPaths, "This revision"), true);
      }
      List<String> written = write(tree, paths, request, diff, "");
      BuildVerifier.Result build = verifier.verify(tree);
      if (!build.ok() && !written.isEmpty()) {
        log.info("PullReviser: build failed — retrying with its output");
        write(tree, written, request, diff, "\n\n" + BuildVerifier.coderFeedback(build));
        build = verifier.verify(tree);
      }
      git.run(tree, "add", "-A");
      // The build ran in the clone too: a protected file it changed is never committed.
      List<String> staged =
          ProtectedPaths.refused(
              git.run(tree, "diff", "--cached", "--name-only").lines().toList(),
              props.getProtectedPaths());
      if (!staged.isEmpty()) {
        return new Outcome(
            false,
            ProtectedPaths.message(staged, "This revision (or its build check)")
                + " Nothing was pushed.",
            true);
      }
      boolean changed = !git.test(tree, "diff", "--cached", "--quiet");
      if (!changed && !merged) {
        return new Outcome(false, "The revision made no change, so nothing was committed.");
      }
      if (changed) {
        git.run(
            tree,
            "commit",
            "--quiet",
            "-m",
            "Revise: " + what + " [git-agent]" + build.failureTag(),
            "-m",
            trailer);
      }
      String sha = git.run(tree, "rev-parse", "--short", "HEAD").strip();
      git.run(tree, "push", "--quiet", "origin", "HEAD:refs/heads/" + pr.branch());
      StringBuilder summary = new StringBuilder();
      if (merged) {
        summary.append("Merged `").append(pr.base()).append("` in first.  \n");
      }
      if (changed) {
        summary.append("**Changed:** ");
        written.forEach(p -> summary.append('`').append(p).append("` "));
        summary.append("  \n");
      }
      summary.append(build.summary()).append("  \n**Commit:** `").append(sha).append('`');
      summary.append(BuildVerifier.failureSection(build));
      return new Outcome(true, summary.toString());
    } finally {
      workspace.remove(tree);
    }
  }

  // The planner's paths that stay inside the clone, each once, at most MAX_FILES.
  private static List<String> paths(File tree, String plan) {
    Set<String> paths = new LinkedHashSet<>();
    Matcher m = PLANNED_PATH.matcher(plan);
    while (m.find() && paths.size() < MAX_FILES) {
      try {
        GitRef.resolveInside(tree, m.group(1));
        paths.add(m.group(1));
      } catch (IllegalArgumentException e) {
        log.warn("PullReviser: skipping path outside the repo: {}", m.group(1));
      }
    }
    return new ArrayList<>(paths);
  }

  // Rewrites each file; answers the ones the coder wrote.
  private List<String> write(
      File tree, List<String> paths, String request, String diff, String feedback) {
    List<String> written = new ArrayList<>();
    for (String path : paths) {
      File file = GitRef.resolveInside(tree, path);
      boolean exists = file.isFile();
      String current = exists ? ToolSupport.read(file, path) : "";
      String content =
          ToolSupport.changeFile(
              coder,
              String.format(
                      CODE_PROMPT, request, diff, path, exists ? "" : " (a new file)", current)
                  + feedback,
              path,
              current,
              props.getEditMinLines());
      if (!content.isBlank()) {
        file.getParentFile().mkdirs();
        ToolSupport.writeCode(tree, file, content, path);
        written.add(path);
      }
    }
    return written;
  }
}

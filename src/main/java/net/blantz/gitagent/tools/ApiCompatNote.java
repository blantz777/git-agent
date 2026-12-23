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

import java.io.File;
import java.nio.file.Files;
import java.util.Map;
import net.blantz.gitagent.config.GitAgentProperties;
import net.blantz.gitagent.git.GitWorkspace;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Writes the "API compatibility" section of a pull request into a shared library
 * (cluster-build#81): the proposal's public API compared with the base branch's, and the lines in
 * the dependent repos that a break would hit.
 *
 * <p>A note, never a gate: the pull request is opened whatever the verdict, and when the check
 * itself cannot be made the note says so. Both branches are compiled like every other build check
 * (in the sandbox when that is on); the comparison only reads the class files.
 */
@Component
public class ApiCompatNote {

  /** The section's heading in the pull request. */
  static final String HEADING = "## API compatibility";

  /** What replaces an earlier section when a revision leaves the public API unchanged. */
  static final String UNCHANGED_NOW =
      "After the latest revision the public API is the same as the base branch's.";

  private static final String CLASSES = "build/classes/java/main";
  private static final int MOST_REPORT = 6000;
  private static final int MOST_REASON = 300;
  private static final Logger log = LoggerFactory.getLogger(ApiCompatNote.class);

  private final GitAgentProperties props;
  private final GitWorkspace workspace;
  private final BuildVerifier verifier;
  private final ApiCompatChecker checker;

  /**
   * Creates the note writer.
   *
   * @param props the {@code git-agent.api-compat.*} settings
   * @param workspace checks the two branches out
   * @param verifier compiles them
   * @param checker compares the compiled classes
   */
  public ApiCompatNote(
      GitAgentProperties props,
      GitWorkspace workspace,
      BuildVerifier verifier,
      ApiCompatChecker checker) {
    this.props = props;
    this.workspace = workspace;
    this.verifier = verifier;
    this.checker = checker;
  }

  /**
   * Whether pull requests into a repo get the section: the check is on and the repo is a listed
   * library.
   *
   * @param repo the repo's name ({@code git-agent.repos} key)
   * @return whether {@link #note} checks it
   */
  public boolean applies(String repo) {
    GitAgentProperties.ApiCompat cfg = props.getApiCompat();
    return cfg.isEnabled() && cfg.getLibraries().stream().anyMatch(repo::equalsIgnoreCase);
  }

  /**
   * A pull request's description after a revision: its section replaced by one for the branch as it
   * is now, so the note never describes a proposal that has since changed.
   *
   * @param repo the repo's name ({@code git-agent.repos} key)
   * @param branch the proposal branch, in git-agent's fork, with the revision pushed
   * @param base the branch the pull request goes into
   * @param body the description as it is
   * @return the description to set; {@code body} itself when the repo is not checked
   */
  public String refreshed(String repo, String branch, String base, String body) {
    return applies(repo) ? withSection(body, note(repo, branch, base)) : body;
  }

  /**
   * Puts a section into a description in place of the one it has.
   *
   * @param body the description
   * @param section the new section as {@link #note} returns it; the empty string when the public
   *     API is now unchanged
   * @return the description with the section where the old one was, or above the closing lines
   *     ({@code Closes #n}, git-agent's marker) when it had none; an unchanged API replaces an old
   *     section by a line saying so, and adds nothing to a description that had none
   */
  static String withSection(String body, String section) {
    int start = body.indexOf(HEADING);
    String fresh = section.strip();
    if (start < 0) {
      if (fresh.isEmpty()) {
        return body;
      }
      int closing = firstOf(body, 0, "\n\nCloses #", "\n\n<!-- git-agent");
      return closing < 0
          ? body.stripTrailing() + "\n\n" + fresh
          : body.substring(0, closing).stripTrailing() + "\n\n" + fresh + body.substring(closing);
    }
    if (fresh.isEmpty()) {
      fresh = HEADING + "\n\n" + UNCHANGED_NOW;
    }
    int end =
        firstOf(body, start + HEADING.length(), "\n\nCloses #", "\n\n<!-- git-agent", "\n\n## ");
    return body.substring(0, start) + fresh + (end < 0 ? "" : body.substring(end));
  }

  /** The first place at or after {@code from} where any of the marks starts, or -1. */
  private static int firstOf(String text, int from, String... marks) {
    int first = -1;
    for (String mark : marks) {
      int at = text.indexOf(mark, from);
      if (at >= 0 && (first < 0 || at < first)) {
        first = at;
      }
    }
    return first;
  }

  /**
   * The section for a pull request.
   *
   * @param repo the repo's name ({@code git-agent.repos} key)
   * @param branch the proposal branch, in git-agent's fork
   * @param base the branch the pull request goes into
   * @return the section, starting with a blank line; the empty string when the check is off, the
   *     repo is not a listed library, or the public API is unchanged
   */
  public String note(String repo, String branch, String base) {
    if (!applies(repo)) {
      return "";
    }
    String run = GitWorkspace.newRunId();
    File before = null;
    File after = null;
    try {
      before = workspace.checkout(repo, base, "api-compat/" + run + "-base");
      after = workspace.checkoutFork(repo, branch, "api-compat/" + run + "-head");
      String failed = build(before, "the base branch " + base);
      if (failed == null) {
        failed = build(after, "the proposal");
      }
      if (failed != null) {
        return unchecked(failed);
      }
      String report =
          checker.compare(repo, before.toPath().resolve(CLASSES), after.toPath().resolve(CLASSES));
      return section(report, branch, base);
    } catch (RuntimeException e) {
      log.warn("ApiCompatNote: {} {} could not be checked", repo, branch, e);
      return unchecked(String.valueOf(e.getMessage()));
    } finally {
      remove(after);
      remove(before);
    }
  }

  private void remove(@Nullable File tree) {
    if (tree != null) {
      workspace.remove(tree);
    }
  }

  /** Compiles a tree; {@code null} when its classes are there afterwards, else why not. */
  private @Nullable String build(File tree, String what) {
    GitAgentProperties.ApiCompat cfg = props.getApiCompat();
    verifier.linkIncludedBuilds(tree);
    BuildVerifier.Result built = verifier.run(tree, cfg.getCommand(), cfg.getTimeout(), Map.of());
    if (!built.ok()) {
      return what + " did not compile";
    }
    return Files.isDirectory(tree.toPath().resolve(CLASSES))
        ? null
        : what + " has no " + CLASSES + " after its build";
  }

  private static String unchecked(String why) {
    String line = why.strip().lines().findFirst().orElse("no reason given");
    return "\n\n"
        + HEADING
        + "\n\nNot checked: "
        + (line.length() > MOST_REASON ? line.substring(0, MOST_REASON) + "…" : line);
  }

  /**
   * A report as a section of the pull request.
   *
   * @param report api-compat-mcp's report: a first line naming the two sides, the differences, and
   *     a last line with the verdict
   * @param branch the proposal branch
   * @param base the base branch
   * @return the section; the empty string for the verdict {@code SAME}
   */
  static String section(String report, String branch, String base) {
    String text = report.strip();
    String verdict = text.substring(text.lastIndexOf('\n') + 1);
    if (verdict.startsWith("Verdict: SAME")) {
      return "";
    }
    final String summary;
    if (verdict.startsWith("Verdict: BREAKS_REACH_DEPENDENTS")) {
      summary =
          "**This change breaks code in other repos that use this library.** Before merging,"
              + " change those callers in the same change, keep the old members beside the new"
              + " ones, or bump the library's version.";
    } else if (verdict.startsWith("Verdict: BREAKS_UNUSED")) {
      summary =
          "This change breaks the library's public API. No use of what breaks was found in the"
              + " repos searched.";
    } else if (verdict.startsWith("Verdict: COMPATIBLE")) {
      summary = "No break in the public API: additions and changed behaviour only.";
    } else {
      summary = "The comparison's result:";
    }
    // The first line names two scratch folders; the branches say more.
    int firstEnd = text.indexOf('\n');
    String first = firstEnd < 0 ? text : text.substring(0, firstEnd);
    int searched = first.indexOf("; dependents searched:");
    String body =
        "`"
            + base
            + "` against `"
            + branch
            + "`"
            + (searched < 0 ? "" : first.substring(searched))
            + (firstEnd < 0 ? "" : text.substring(firstEnd));
    if (body.length() > MOST_REPORT) {
      body = body.substring(0, MOST_REPORT) + "\n… (cut)\n" + verdict;
    }
    return "\n\n"
        + HEADING
        + "\n\n"
        + summary
        + "\n\n<details><summary>Report</summary>\n\n```\n"
        + body.replace("```", "'''")
        + "\n```\n\n</details>";
  }
}

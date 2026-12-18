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
package com.lantz.gitagent.tools;

import com.lantz.gitagent.config.GitAgentProperties;
import com.lantz.gitagent.git.GitWorkspace;
import com.lantz.gitagent.sandbox.TartSandbox;
import com.lantz.gitagent.util.LlmText;
import com.lantz.gitagent.util.ProcessRunner;
import java.io.File;
import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Compiles a working tree with the configured {@code git-agent.verify.command} so write-back tools
 * can catch generated code that does not build before they commit it.
 *
 * <p>The command runs through {@code sh -c} in the working tree root. Verification is skipped (not
 * failed) when it is disabled or when the command starts with {@code ./} and that file is not in
 * the repo — e.g. a repo without a Gradle wrapper.
 */
@Component
public class BuildVerifier {

  private static final Logger log = LoggerFactory.getLogger(BuildVerifier.class);

  /** Lines of build output kept for reports and coder feedback. */
  static final int OUTPUT_TAIL_LINES = 80;

  private final GitAgentProperties props;
  private final @Nullable GitWorkspace workspace;
  private final @Nullable TartSandbox sandbox;
  private final AtomicBoolean warnedHost = new AtomicBoolean();

  /** {@code includeBuild '../name'} / {@code includeBuild("../name")} in a settings file. */
  private static final Pattern INCLUDE_SIBLING =
      Pattern.compile("includeBuild\\s*\\(?\\s*['\"]\\.\\./([A-Za-z0-9._-]+)['\"]");

  /**
   * Creates the verifier without included-build support (tests).
   *
   * @param props git-agent configuration providing the verify settings
   */
  public BuildVerifier(GitAgentProperties props) {
    this(props, null);
  }

  /**
   * Creates the verifier.
   *
   * @param props git-agent configuration providing the verify settings
   * @param workspace provides the shared clones of included builds (e.g. {@code build-logic}); may
   *     be {@code null}, in which case none are provided
   */
  public BuildVerifier(GitAgentProperties props, @Nullable GitWorkspace workspace) {
    this(props, workspace, null);
  }

  /**
   * Creates the verifier.
   *
   * @param props git-agent configuration providing the verify settings
   * @param workspace provides the shared clones of included builds (e.g. {@code build-logic}); may
   *     be {@code null}, in which case none are provided
   * @param sandbox runs builds in a throwaway VM when {@code git-agent.sandbox.enabled}; may be
   *     {@code null}, in which case builds run on the host
   */
  @Autowired
  public BuildVerifier(
      GitAgentProperties props, @Nullable GitWorkspace workspace, @Nullable TartSandbox sandbox) {
    this.props = props;
    this.workspace = workspace;
    this.sandbox = sandbox;
  }

  /**
   * Returns whether builds run in the sandbox VM (git-agent#12): it is switched on. When it is on
   * but Tart can't be run, builds fail rather than run on the host.
   *
   * @return whether they do
   */
  public boolean sandboxed() {
    return sandbox != null && sandbox.enabled();
  }

  /** Verification outcome. */
  public enum Status {
    /** The command exited zero. */
    PASSED,
    /** The command exited non-zero or timed out. */
    FAILED,
    /** Verification did not run. */
    SKIPPED
  }

  /**
   * Result of one verification run.
   *
   * @param status outcome
   * @param output the last {@value #OUTPUT_TAIL_LINES} lines of build output, or the skip reason
   */
  public record Result(Status status, String output, boolean checkStage) {

    /**
     * A result of the compile stage (or a skip).
     *
     * @param status outcome
     * @param output the build output, or the skip reason
     */
    public Result(Status status, String output) {
      this(status, output, false);
    }

    /**
     * The commit-subject tag for this result: none when it passed, {@code [check-fails]} when it
     * compiles but the tests, PMD or coverage failed, {@code [does-not-compile]} otherwise.
     *
     * @return the tag with a leading space, or empty
     */
    public String failureTag() {
      if (ok()) {
        return "";
      }
      return checkStage ? " [check-fails]" : " [does-not-compile]";
    }

    /**
     * Returns {@code true} unless the build ran and failed.
     *
     * @return whether the result is acceptable to commit without a warning
     */
    public boolean ok() {
      return status != Status.FAILED;
    }

    /**
     * Returns a one-line markdown summary for tool reports.
     *
     * @return the summary line
     */
    public String summary() {
      return switch (status) {
        case PASSED -> "**Build check:** passed";
        case FAILED ->
            checkStage
                ? "**Build check:** compiles, but the repo's check FAILED (tests, PMD or coverage)"
                    + " — see build output below"
                : "**Build check:** FAILED — see build output below";
        case SKIPPED -> "**Build check:** skipped (" + output + ")";
      };
    }
  }

  /**
   * Runs the verification command in {@code treeDir}.
   *
   * @param treeDir working tree root
   * @return the verification result
   */
  public Result verify(File treeDir) {
    Result result = check(treeDir);
    // The run's record keeps each build's output (git-agent#18).
    com.lantz.gitagent.status.RunRecords.build(
        result.status().name(), result.checkStage(), result.output());
    return result;
  }

  private Result check(File treeDir) {
    GitAgentProperties.Verify cfg = props.getVerify();
    if (!cfg.isEnabled()) {
      return new Result(Status.SKIPPED, "disabled by git-agent.verify.enabled");
    }
    String command = cfg.getCommand().strip();
    if (command.startsWith("./")) {
      String exe = command.split("\\s+", 2)[0];
      if (!new File(treeDir, exe).isFile()) {
        return new Result(Status.SKIPPED, exe + " not found in repo");
      }
    }
    linkIncludedBuilds(treeDir);
    Result compiled = run(treeDir, command, cfg.getTimeout(), Map.of());
    String check = cfg.getCheckCommand() == null ? "" : cfg.getCheckCommand().strip();
    if (!compiled.ok() || check.isEmpty()) {
      return compiled;
    }
    // Then what CI runs: the tests, PMD and the coverage gate (git-agent#14). A change that only
    // compiles used to be pushed, and CI found the failing test an hour later.
    Result checked = run(treeDir, check, cfg.getTimeout(), Map.of());
    return new Result(checked.status(), checked.output(), true);
  }

  /**
   * Runs {@code command} through {@code sh -c} in {@code treeDir}, without the verify settings'
   * enable switch or wrapper check: the build check of generated apps ({@code create_app}, {@code
   * enhance_app}).
   *
   * @param treeDir working tree root
   * @param command shell command
   * @param timeout maximum run time
   * @param env environment variables added to the inherited environment
   * @return the result: passed, or failed with the end of the build output
   */
  public Result run(File treeDir, String command, Duration timeout, Map<String, String> env) {
    log.info(
        "BuildVerifier: running '{}' in {}{}", command, treeDir, sandboxed() ? " (sandbox)" : "");
    try {
      ProcessRunner.Result r;
      if (sandboxed()) {
        final TartSandbox box = Objects.requireNonNull(sandbox, "sandboxed() checked it");
        if (!box.tartAvailable()) {
          log.warn(
              "BuildVerifier: git-agent.sandbox.enabled but '{}' can't be run; the build fails"
                  + " instead of running on the host",
              props.getSandbox().getTart());
          return new Result(
              Status.FAILED,
              "Sandbox: Tart ('"
                  + props.getSandbox().getTart()
                  + "') can't be run, so the build didn't run (git-agent.sandbox.enabled)");
        }
        r = box.run(treeDir, command, env, timeout);
      } else {
        if (warnedHost.compareAndSet(false, true)) {
          log.warn(
              "BuildVerifier: builds run on the host as the service's user, with its home folder"
                  + " and network (git-agent.sandbox.enabled=false)");
        }
        r = ProcessRunner.run(List.of("sh", "-c", command), treeDir, env, timeout);
      }
      String output = condense(r.stdoutText() + "\n" + r.stderr());
      if (r.timedOut()) {
        return new Result(Status.FAILED, "Timed out after " + timeout + "\n" + output);
      }
      log.info("BuildVerifier: exit={}", r.exitCode());
      return new Result(r.exitCode() == 0 ? Status.PASSED : Status.FAILED, output);
    } catch (IOException e) {
      return new Result(Status.FAILED, "Could not run build: " + e.getMessage());
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return new Result(Status.FAILED, "Build interrupted");
    }
  }

  /**
   * Makes the sibling builds a working clone's settings file includes ({@code includeBuild
   * '../build-logic'}) exist next to it: a symlink to the shared clone of that repo. A clone lives
   * alone under {@code work/}, so without this Gradle fails before compiling anything. Names that
   * aren't registered repos, or that can't be provided, are left for the build to report.
   */
  void linkIncludedBuilds(File treeDir) {
    if (workspace == null) return;
    for (String name : includedSiblings(treeDir)) {
      if (!workspace.repoNames().contains(name)) continue;
      Path link = treeDir.getAbsoluteFile().getParentFile().toPath().resolve(name);
      try {
        File target = workspace.includedBuild(name, props.getVerify().getIncludedBranch());
        if (!Files.exists(link, LinkOption.NOFOLLOW_LINKS)) {
          Files.createSymbolicLink(link, target.toPath());
        }
      } catch (FileAlreadyExistsException e) {
        // Another run linked it first: same target.
      } catch (IOException | RuntimeException e) {
        log.warn("BuildVerifier: could not provide included build {} — {}", name, e.getMessage());
      }
    }
  }

  /** The {@code ../name} builds a clone's settings.gradle(.kts) includes. */
  static List<String> includedSiblings(File treeDir) {
    List<String> names = new ArrayList<>();
    for (String file : List.of("settings.gradle", "settings.gradle.kts")) {
      Path settings = treeDir.toPath().resolve(file);
      if (!Files.isRegularFile(settings)) continue;
      try {
        Matcher m = INCLUDE_SIBLING.matcher(Files.readString(settings));
        while (m.find()) {
          if (!names.contains(m.group(1))) names.add(m.group(1));
        }
      } catch (IOException e) {
        log.warn("BuildVerifier: could not read {} — {}", settings, e.getMessage());
      }
    }
    return names;
  }

  /**
   * Formats a failed result as a markdown section for a tool report; returns {@code ""} for a
   * result that did not fail.
   *
   * @param result verification result
   * @return the markdown section, or empty
   */
  static String failureSection(Result result) {
    if (result.ok()) {
      return "";
    }
    return "\n\n---\n\n### Build output\n\n```\n" + result.output().strip() + "\n```\n";
  }

  /** At most this many failure lines from before the tail are kept. */
  static final int KEY_LINES = 60;

  // A line that says what failed: compiler errors, vitest's FAIL headers, × results, → reasons,
  // Gradle's FAILED tests.
  private static final Pattern KEY_LINE =
      Pattern.compile("(?i)error|^\\s*FAIL\\b|^\\s*[×✗]|^\\s*→|FAILED");

  // A test run's summary, which BuildScore counts failures by: vitest's "Test Files  8 failed |
  // 15 passed (23)" and "Tests  57 failed | 392 passed (449)", Gradle's "84 tests completed, 25
  // failed".
  private static final Pattern SUMMARY_LINE =
      Pattern.compile("^\\s*Test(?:s| Files)\\s+\\d+ failed|\\d+ tests? completed, \\d+ failed");

  /**
   * The end of a build's output, preceded by the lines before it that say what failed. A test run's
   * last lines are often one Testing Library DOM dump, so the tail alone hid every failure's name
   * and message from the repairs (run 30). Test summaries before the tail are always kept: vitest
   * writes its summary on stdout, which comes before the failures on stderr (run 35).
   *
   * @param text the whole output
   * @return at most {@value #KEY_LINES} failure lines and the test summaries, then the last {@value
   *     #OUTPUT_TAIL_LINES}
   */
  static String condense(String text) {
    List<String> lines = text.stripTrailing().lines().dropWhile(String::isBlank).toList();
    if (lines.size() <= OUTPUT_TAIL_LINES) {
      return String.join("\n", lines);
    }
    List<String> tail = lines.subList(lines.size() - OUTPUT_TAIL_LINES, lines.size());
    List<String> key =
        lines.subList(0, lines.size() - OUTPUT_TAIL_LINES).stream()
            .filter(l -> KEY_LINE.matcher(l).find())
            .distinct()
            .limit(KEY_LINES)
            .toList();
    List<String> out = new ArrayList<>(key);
    lines.subList(0, lines.size() - OUTPUT_TAIL_LINES).stream()
        .filter(l -> SUMMARY_LINE.matcher(l).find() && !key.contains(l))
        .forEach(out::add);
    out.add("…");
    out.addAll(tail);
    return String.join("\n", out);
  }

  /**
   * Returns the coder feedback block for a failed build.
   *
   * @param result a failed verification result
   * @return feedback text to append to a coder prompt
   */
  static String coderFeedback(Result result) {
    String what =
        result.checkStage()
            ? "The previous version compiles, but the repo's check failed: its tests, PMD rules or"
                + " coverage gate. Fix what the output names; change a test only when it tests"
                + " behaviour the change was meant to alter. Build output:\n"
            : "The previous version failed to compile. Build output:\n";
    return what + LlmText.truncateLines(result.output(), OUTPUT_TAIL_LINES, "the build log");
  }
}

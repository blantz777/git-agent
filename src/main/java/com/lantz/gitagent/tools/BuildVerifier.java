package com.lantz.gitagent.tools;

import com.lantz.gitagent.config.GitAgentProperties;
import com.lantz.gitagent.util.LlmText;
import com.lantz.gitagent.util.ProcessRunner;
import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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

  /**
   * Creates the verifier.
   *
   * @param props git-agent configuration providing {@code git-agent.verify.*}
   */
  public BuildVerifier(GitAgentProperties props) {
    this.props = props;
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
  public record Result(Status status, String output) {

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
        case FAILED -> "**Build check:** FAILED — see build output below";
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
    log.info("BuildVerifier: running '{}' in {}", command, treeDir);
    try {
      ProcessRunner.Result r =
          ProcessRunner.run(List.of("sh", "-c", command), treeDir, Map.of(), cfg.getTimeout());
      String output = tail(r.stdoutText() + "\n" + r.stderr());
      if (r.timedOut()) {
        return new Result(Status.FAILED, "Timed out after " + cfg.getTimeout() + "\n" + output);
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

  private static String tail(String text) {
    List<String> lines = text.strip().lines().toList();
    if (lines.size() <= OUTPUT_TAIL_LINES) {
      return String.join("\n", lines);
    }
    return "…\n" + String.join("\n", lines.subList(lines.size() - OUTPUT_TAIL_LINES, lines.size()));
  }

  /**
   * Returns the coder feedback block for a failed build.
   *
   * @param result a failed verification result
   * @return feedback text to append to a coder prompt
   */
  static String coderFeedback(Result result) {
    return "The previous version failed to compile. Build output:\n"
        + LlmText.truncateLines(result.output(), OUTPUT_TAIL_LINES, "the build log");
  }
}

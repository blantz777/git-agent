package com.lantz.gitagent.git;

import com.lantz.gitagent.config.GitAgentProperties;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** ProcessBuilder wrapper for git commands. Sets GIT_SSH_COMMAND to use the agent SSH key. */
@Component
public class GitRunner {

  private static final Logger log = LoggerFactory.getLogger(GitRunner.class);

  private final GitAgentProperties props;

  /**
   * Creates the runner with the git-agent configuration used to set the SSH key and commit-identity
   * environment variables on every git invocation.
   *
   * @param props git-agent configuration providing the SSH key path and commit name/email
   */
  public GitRunner(GitAgentProperties props) {
    this.props = props;
  }

  /**
   * Runs a git command in the given working directory and returns stdout.
   *
   * @param workDir directory in which to run git
   * @param args git subcommand and arguments
   * @return trimmed stdout
   * @throws GitException if the process exits non-zero
   */
  public String run(File workDir, String... args) {
    return new String(runBytes(workDir, args));
  }

  /**
   * Runs a git command and returns stdout as raw bytes (binary-safe, e.g. for git show).
   *
   * @param workDir directory in which to run git
   * @param args git subcommand and arguments
   * @return raw stdout bytes
   * @throws GitException if the process exits non-zero
   */
  public byte[] runBytes(File workDir, String... args) {
    List<String> cmd = new ArrayList<>();
    cmd.add("git");
    cmd.addAll(List.of(args));

    log.debug("GitRunner: dir={} cmd={}", workDir, cmd);

    ProcessBuilder pb = new ProcessBuilder(cmd).directory(workDir);
    var env = pb.environment();
    env.put("GIT_SSH_COMMAND", "ssh -i " + props.getSshKey() + " -o StrictHostKeyChecking=no");
    env.put("GIT_AUTHOR_NAME", props.getCommitName());
    env.put("GIT_AUTHOR_EMAIL", props.getCommitEmail());
    env.put("GIT_COMMITTER_NAME", props.getCommitName());
    env.put("GIT_COMMITTER_EMAIL", props.getCommitEmail());

    try {
      Process process = pb.start();
      byte[] stdout = process.getInputStream().readAllBytes();
      String stderr = new String(process.getErrorStream().readAllBytes());
      int exitCode = process.waitFor();

      if (exitCode != 0) {
        log.warn("GitRunner: exit={} stderr={}", exitCode, stderr.strip());
        throw new GitException(
            "git " + args[0] + " failed (exit " + exitCode + "): " + stderr.strip());
      }
      return stdout;
    } catch (IOException | InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new GitException("git " + args[0] + " error: " + e.getMessage(), e);
    }
  }

  /** Unchecked exception wrapping a non-zero git exit or IO failure. */
  public static class GitException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates the exception with a message describing the git failure.
     *
     * @param message description of the failure (e.g. the non-zero exit code and stderr)
     */
    public GitException(String message) {
      super(message);
    }

    /**
     * Creates the exception with a message and an underlying cause.
     *
     * @param message description of the failure
     * @param cause the underlying exception (e.g. an {@link IOException} or {@code
     *     InterruptedException} from the git process)
     */
    public GitException(String message, Throwable cause) {
      super(message, cause);
    }
  }
}

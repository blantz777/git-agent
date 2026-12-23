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

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import net.blantz.gitagent.git.GitRef;
import net.blantz.gitagent.git.GitRunner;
import net.blantz.gitagent.git.GitWorkspace;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * {@code git_apply_files}: commits whole-file changes a user reviewed (in Spock) to a proposal
 * branch {@code git-agent/apply/<branch>/<run>}, after checking that each file is still what the
 * user saw (its blob id). Runs the build check and reports it; no model touches the files, so what
 * is committed is exactly what was reviewed. The source branch is never modified.
 *
 * <p>Answers JSON: {@code {branch, commit, build, buildOutput?, files[]}}, or {@code {error}} — and
 * {@code {error, conflicts[]}} when a file changed on the branch since it was read.
 */
@Component
public class ApplyChangeTool {

  private static final Logger log = LoggerFactory.getLogger(ApplyChangeTool.class);
  private static final ObjectMapper JSON = new ObjectMapper();

  /** Most files one apply may change. */
  static final int MAX_FILES = 50;

  /** Build output kept in the answer. */
  static final int MAX_BUILD_OUTPUT = 4_000;

  private final GitWorkspace workspace;
  private final GitRunner git;
  private final BuildVerifier verifier;
  private final net.blantz.gitagent.forgejo.@Nullable PullRequests pulls;
  private final @Nullable ApiCompatNote apiCompat;

  /** One file to write: its path, new content, and the blob it was based on (or null if new). */
  record Change(String path, String content, @Nullable String base) {}

  /**
   * Creates the tool.
   *
   * @param workspace checks out the branch and pushes the proposal branch
   * @param git runs git in the working clone
   * @param verifier the build check
   */
  public ApplyChangeTool(GitWorkspace workspace, GitRunner git, BuildVerifier verifier) {
    this(workspace, git, verifier, null);
  }

  /**
   * Creates the tool; with the pull-request flow on, an apply pushes to git-agent's fork and opens
   * a pull request.
   *
   * @param workspace the bare cache and working clones
   * @param git runs git
   * @param verifier the build check
   * @param pulls opens the pull request, or null for none
   */
  public ApplyChangeTool(
      GitWorkspace workspace,
      GitRunner git,
      BuildVerifier verifier,
      net.blantz.gitagent.forgejo.@Nullable PullRequests pulls) {
    this(workspace, git, verifier, pulls, null);
  }

  /**
   * Creates the tool.
   *
   * @param workspace checks out the working clone
   * @param git runs git in it
   * @param verifier the build check
   * @param pulls opens the pull request, or {@code null} to leave a proposal branch only
   * @param apiCompat writes a library pull request's compatibility section, or {@code null}
   */
  @org.springframework.beans.factory.annotation.Autowired
  public ApplyChangeTool(
      GitWorkspace workspace,
      GitRunner git,
      BuildVerifier verifier,
      net.blantz.gitagent.forgejo.@Nullable PullRequests pulls,
      @Nullable ApiCompatNote apiCompat) {
    this.workspace = workspace;
    this.git = git;
    this.verifier = verifier;
    this.pulls = pulls;
    this.apiCompat = apiCompat;
  }

  /**
   * Applies the changes to a proposal branch.
   *
   * @param ref {@code repo:branch} to start from
   * @param filesJson JSON array of {@code {path, content, base}}; {@code base} is the blob id the
   *     change was made against, or absent for a new file
   * @param message the commit message, or blank for a default
   * @return the JSON answer
   */
  public String apply(String ref, String filesJson, String message) {
    try {
      return run(GitRef.parse(ref), parse(filesJson), message).toString();
    } catch (IllegalArgumentException e) {
      return JSON.createObjectNode().put("error", e.getMessage()).toString();
    }
  }

  private ObjectNode run(GitRef r, List<Change> changes, String message) {
    String runId = GitWorkspace.newRunId();
    String proposalBranch = "git-agent/apply/" + r.branch() + "/" + runId;
    log.info(
        "ApplyChangeTool: {}:{} {} file(s) → {}",
        r.repo(),
        r.branch(),
        changes.size(),
        proposalBranch);
    File treeDir = workspace.checkout(r.repo(), r.branch(), "apply/" + runId);
    try {
      List<String> conflicts = conflicts(treeDir, changes);
      if (!conflicts.isEmpty()) {
        ObjectNode out =
            JSON.createObjectNode()
                .put(
                    "error",
                    "Changed on "
                        + r.branch()
                        + " since you read "
                        + (conflicts.size() == 1 ? "it" : "them")
                        + ": "
                        + String.join(", ", conflicts)
                        + ". Reload the file(s) and review the change again.");
        ArrayNode list = out.putArray("conflicts");
        conflicts.forEach(list::add);
        return out;
      }
      workspace.startProposalBranch(treeDir, proposalBranch);
      for (Change change : changes) {
        ToolSupport.write(
            GitRef.resolveInside(treeDir, change.path()), change.content(), change.path());
        git.run(treeDir, "add", "--", change.path());
      }
      if (git.run(treeDir, "diff", "--cached", "--name-only").isBlank()) {
        return JSON.createObjectNode()
            .put("error", "No changes: the files already have this content.");
      }
      BuildVerifier.Result build = verifier.verify(treeDir);
      String subject =
          message == null || message.isBlank() ? "Apply reviewed change" : message.strip();
      git.run(treeDir, "commit", "-m", subject + " [git-agent apply]" + build.failureTag());
      String sha = git.run(treeDir, "rev-parse", "HEAD").strip();
      boolean viaPull = pulls != null && pulls.enabled();
      if (viaPull) {
        workspace.pushProposalBranch(treeDir, proposalBranch);
      } else {
        workspace.pushToOrigin(treeDir, proposalBranch);
      }
      ObjectNode out =
          JSON.createObjectNode()
              .put("branch", proposalBranch)
              .put("commit", sha)
              .put("build", build.status().name().toLowerCase(Locale.ROOT));
      if (viaPull) {
        openPull(out, r, proposalBranch, subject, build, changes);
      }
      if (build.status() != BuildVerifier.Status.PASSED) {
        String output = build.output() == null ? "" : build.output();
        out.put(
            "buildOutput",
            output.length() > MAX_BUILD_OUTPUT
                ? "…" + output.substring(output.length() - MAX_BUILD_OUTPUT)
                : output);
      }
      ArrayNode files = out.putArray("files");
      changes.forEach(c -> files.add(c.path()));
      return out;
    } finally {
      workspace.remove(treeDir);
    }
  }

  // The pull request for an apply: its number and link, or why Forgejo refused it.
  private void openPull(
      ObjectNode out,
      GitRef r,
      String branch,
      String subject,
      BuildVerifier.Result build,
      List<Change> changes) {
    StringBuilder body = new StringBuilder(subject).append("\n\nApplied from Spock:\n");
    changes.forEach(c -> body.append("- `").append(c.path()).append("`\n"));
    body.append('\n').append(build.summary());
    if (apiCompat != null) {
      // For a shared library: what the change does to the apps built on it (cluster-build#81).
      body.append(apiCompat.note(r.repo(), branch, r.branch()));
    }
    try {
      net.blantz.gitagent.forgejo.ForgejoClient.Pull pull =
          Objects.requireNonNull(pulls, "viaPull checked it")
              .open(r.repo(), branch, r.branch(), subject, body.toString());
      out.put("pr", pull.number()).put("url", pull.url());
    } catch (net.blantz.gitagent.forgejo.ForgejoException | IllegalArgumentException e) {
      log.warn("ApplyChangeTool: no pull request for {}: {}", branch, e.getMessage());
      out.put("prError", e.getMessage());
    }
  }

  /** Paths whose blob on the branch is not the one the change was based on. */
  private List<String> conflicts(File treeDir, List<Change> changes) {
    List<String> out = new ArrayList<>();
    for (Change change : changes) {
      String spec = "HEAD:" + change.path();
      boolean exists = git.test(treeDir, "cat-file", "-e", spec);
      String current = exists ? git.run(treeDir, "rev-parse", spec).strip() : null;
      boolean stale = change.base() == null ? exists : !change.base().equals(current);
      if (stale) out.add(change.path());
    }
    return out;
  }

  /** Parses and checks the files argument: a non-empty array of unique, safe paths with content. */
  static List<Change> parse(String filesJson) {
    JsonNode files;
    try {
      files = JSON.readTree(filesJson == null ? "" : filesJson);
    } catch (IOException e) {
      throw new IllegalArgumentException("files must be a JSON array of {path, content, base}", e);
    }
    if (!files.isArray() || files.isEmpty()) {
      throw new IllegalArgumentException(
          "files must be a non-empty JSON array of {path, content, base}");
    }
    if (files.size() > MAX_FILES) {
      throw new IllegalArgumentException("At most " + MAX_FILES + " files per apply");
    }
    Map<String, Change> byPath = new LinkedHashMap<>();
    for (JsonNode f : files) {
      String path = f.path("path").asText("").strip();
      if (path.isEmpty() || !f.path("content").isTextual()) {
        throw new IllegalArgumentException("Each file needs a path and text content");
      }
      // Rejects absolute paths, ".." escapes and paths into .git before anything is written.
      GitRef.resolveInside(new File("/repo"), path);
      if (path.startsWith("-")) throw new IllegalArgumentException("Invalid path: " + path);
      String base = f.path("base").isTextual() ? f.path("base").asText().strip() : null;
      if (byPath.put(
              path,
              new Change(
                  path, f.path("content").asText(), base == null || base.isEmpty() ? null : base))
          != null) {
        throw new IllegalArgumentException("The same path appears twice: " + path);
      }
    }
    return List.copyOf(byPath.values());
  }
}

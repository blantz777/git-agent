package com.lantz.gitagent.tools;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.lantz.gitagent.git.GitRef;
import com.lantz.gitagent.git.GitRunner;
import com.lantz.gitagent.git.GitWorkspace;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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

  /** One file to write: its path, new content, and the blob it was based on (or null if new). */
  record Change(String path, String content, String base) {}

  /**
   * Creates the tool.
   *
   * @param workspace checks out the branch and pushes the proposal branch
   * @param git runs git in the working clone
   * @param verifier the build check
   */
  public ApplyChangeTool(GitWorkspace workspace, GitRunner git, BuildVerifier verifier) {
    this.workspace = workspace;
    this.git = git;
    this.verifier = verifier;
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

  /**
   * Deletes a proposal branch (Spock's "Discard branch"): only {@code git-agent/…} branches.
   *
   * @param ref {@code repo:git-agent/…}
   * @return JSON {@code {branch, deleted}} ({@code deleted} false when it was already gone), or
   *     {@code {error}}
   */
  public String discard(String ref) {
    try {
      GitRef r = GitRef.parse(ref);
      boolean deleted = workspace.deleteProposalBranch(r.repo(), r.branch());
      return JSON.createObjectNode().put("branch", r.branch()).put("deleted", deleted).toString();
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
      git.run(
          treeDir,
          "commit",
          "-m",
          subject + " [git-agent apply]" + (build.ok() ? "" : " [does-not-compile]"));
      String sha = git.run(treeDir, "rev-parse", "HEAD").strip();
      workspace.pushProposalBranch(treeDir, proposalBranch);
      ObjectNode out =
          JSON.createObjectNode()
              .put("branch", proposalBranch)
              .put("commit", sha)
              .put("build", build.status().name().toLowerCase());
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
    if (files == null || !files.isArray() || files.isEmpty()) {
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

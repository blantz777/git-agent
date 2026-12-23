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
import java.util.List;
import net.blantz.gitagent.config.GitAgentProperties;
import net.blantz.gitagent.git.FileWalker;
import net.blantz.gitagent.git.GitRef;
import net.blantz.gitagent.git.GitRunner;
import net.blantz.gitagent.git.GitWorkspace;
import net.blantz.gitagent.util.JavaSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

/**
 * MCP tool: {@code document_file}.
 *
 * <p>Adds or updates Javadoc for all public classes, methods, and fields in a source file or every
 * {@code .java} file under a directory (recursive, excluding {@code src/test/}). Each rewrite is
 * checked with {@link JavaSource#sameCode}: if the Coder changed anything other than comments and
 * whitespace, that file is left untouched and listed as rejected. Accepted files are committed to a
 * proposal branch and pushed to origin — the source branch is never modified.
 */
@Component
public class DocumentFileTool {

  private static final Logger log = LoggerFactory.getLogger(DocumentFileTool.class);

  private static final String CODER_PROMPT = Prompts.text("document-file-tool/coder-prompt.txt");

  private final GitWorkspace workspace;
  private final GitRunner git;
  private final OllamaChatModel coderModel;
  private final GitAgentProperties props;

  /**
   * Creates the tool.
   *
   * @param workspace manages the bare clone cache and per-run working trees
   * @param git wraps git command execution (add/commit)
   * @param coderModel Ollama chat model used to add or update Javadoc in each file
   * @param props git-agent configuration (report size limits)
   */
  public DocumentFileTool(
      GitWorkspace workspace,
      GitRunner git,
      @Qualifier("coderChatModel") OllamaChatModel coderModel,
      GitAgentProperties props) {
    this.workspace = workspace;
    this.git = git;
    this.coderModel = coderModel;
    this.props = props;
  }

  /**
   * Documents the file or directory identified by the given ref.
   *
   * @param ref {@code repo:branch:path} — path may be a {@code .java} file or a directory; omitting
   *     the path (i.e. {@code repo:branch}) documents the whole repo source tree
   * @return proposal branch name, commit SHA, and unified diff
   * @throws IllegalArgumentException if the ref is malformed or the path is not found
   */
  public String documentFile(String ref) {
    GitRef r = GitRef.parse(ref);
    log.info("DocumentFileTool: repo={} branch={} path='{}'", r.repo(), r.branch(), r.path());

    String runId = GitWorkspace.newRunId();
    String proposalBranch = "git-agent/document-file/" + r.branch() + "/" + runId;
    File treeDir = workspace.checkout(r.repo(), r.branch(), "document-file/" + runId);
    try {
      List<File> files = FileWalker.resolveJavaFiles(treeDir, r.path());
      if (files.isEmpty()) {
        throw new IllegalArgumentException("No .java files found at path: " + r.path());
      }
      workspace.startProposalBranch(treeDir, proposalBranch);
      return runPipeline(treeDir, files, proposalBranch);
    } finally {
      workspace.remove(treeDir);
    }
  }

  private String runPipeline(File treeDir, List<File> files, String proposalBranch) {
    log.info("DocumentFileTool: {} file(s) to document", files.size());
    List<String> documented = new ArrayList<>();
    List<String> rejected = new ArrayList<>();

    for (File file : files) {
      String relPath = FileWalker.repoRelativePath(treeDir, file);
      log.info("DocumentFileTool: documenting {}", relPath);
      String original = ToolSupport.read(file, relPath);
      String revised =
          ToolSupport.chatCode(
              coderModel, CODER_PROMPT + "\n\nFile: " + relPath + "\n\n" + original);
      if (revised.isBlank() || !JavaSource.sameCode(original, revised)) {
        log.warn("DocumentFileTool: rejecting {} — Coder changed code, not just comments", relPath);
        rejected.add(relPath);
        continue;
      }
      ToolSupport.write(file, revised, relPath);
      git.run(treeDir, "add", "--", relPath);
      documented.add(relPath);
    }

    String diff = git.run(treeDir, "diff", "--cached", "--unified=5");
    if (diff.isBlank()) {
      return "No changes committed — Coder produced identical content"
          + (rejected.isEmpty() ? "" : " or changed code")
          + " for all files."
          + rejectedSection(rejected);
    }

    String subject =
        documented.size() == 1
            ? "Add Javadoc to " + documented.get(0)
            : "Add Javadoc to " + documented.size() + " files";
    git.run(treeDir, "commit", "-m", subject + " [git-agent]");
    String sha = git.run(treeDir, "rev-parse", "HEAD").strip();
    workspace.pushProposalBranch(treeDir, proposalBranch);

    return "## Javadoc added\n\n**Proposal branch:** `"
        + proposalBranch
        + "`\n**Commit:** `"
        + sha
        + "`\n\n"
        + ToolSupport.acceptDiscard(proposalBranch)
        + rejectedSection(rejected)
        + "\n---\n\n### Changes\n\n"
        + ToolSupport.diffBlock(diff, props.getReportMaxDiffLines(), "the proposal branch")
        + "\n";
  }

  private static String rejectedSection(List<String> rejected) {
    if (rejected.isEmpty()) {
      return "";
    }
    StringBuilder sb =
        new StringBuilder("\n\n**Rejected — Coder changed code, not just comments (")
            .append(rejected.size())
            .append("):**\n");
    rejected.forEach(f -> sb.append("- `").append(f).append("`\n"));
    return sb.toString();
  }
}

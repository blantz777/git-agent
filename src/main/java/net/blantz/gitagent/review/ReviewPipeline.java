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

import dev.langchain4j.model.ollama.OllamaChatModel;
import java.io.File;
import net.blantz.gitagent.git.GitRunner;
import net.blantz.gitagent.tools.Prompts;
import net.blantz.gitagent.tools.ToolSupport;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

/**
 * The Coder + dual-Critic review of one file, shared by {@code review_file} and {@code
 * deep_code_review}.
 *
 * <p>The Coder rewrites the file; the rewrite is written into the working tree only long enough to
 * produce a {@code git diff}, then the original is restored. Both Critics review that diff in
 * parallel with the original file as context. Nothing is staged or committed.
 */
@Component
class ReviewPipeline {

  static final String CODER_SYSTEM = Prompts.text("review-pipeline/coder-system.txt");

  static final String CRITIC1_SYSTEM =
      Prompts.text(
          "review-pipeline/critic1-system.txt",
          java.util.Map.of("TWO_PARTS", ReviewReport.TWO_PARTS));

  static final String CRITIC2_SYSTEM =
      Prompts.text(
          "review-pipeline/critic2-system.txt",
          java.util.Map.of("TWO_PARTS", ReviewReport.TWO_PARTS));

  /**
   * Outcome of reviewing one file.
   *
   * @param diff unified diff of the Coder's rewrite; empty if it changed nothing
   * @param critic1 correctness findings, or empty if there was no diff
   * @param critic2 design findings, or empty if there was no diff
   */
  record FileReview(String diff, String critic1, String critic2) {

    boolean changed() {
      return !diff.isBlank();
    }
  }

  private final GitRunner git;
  private final OllamaChatModel coderModel;
  private final OllamaChatModel critic1Model;
  private final OllamaChatModel critic2Model;

  ReviewPipeline(
      GitRunner git,
      @Qualifier("coderChatModel") OllamaChatModel coderModel,
      @Qualifier("critic1ChatModel") OllamaChatModel critic1Model,
      @Qualifier("critic2ChatModel") OllamaChatModel critic2Model) {
    this.git = git;
    this.coderModel = coderModel;
    this.critic1Model = critic1Model;
    this.critic2Model = critic2Model;
  }

  /**
   * Reviews {@code file}.
   *
   * @param treeDir working tree root
   * @param file the file to review, inside {@code treeDir}
   * @param relPath {@code file}'s repo-relative path
   * @return the diff and both critics' findings
   */
  FileReview review(File treeDir, File file, String relPath) {
    String original = ToolSupport.read(file, relPath);
    String revised =
        ToolSupport.chatCode(coderModel, CODER_SYSTEM + "\n\nFile: " + relPath + "\n\n" + original);

    if (revised.isBlank()) {
      return new FileReview("", "", "");
    }
    String diff;
    ToolSupport.write(file, revised, relPath);
    try {
      diff = git.run(treeDir, "diff", "--unified=5", "--", relPath);
    } finally {
      ToolSupport.write(file, original, relPath);
    }
    if (diff.isBlank()) {
      return new FileReview("", "", "");
    }

    String context =
        "File: "
            + relPath
            + "\n\n=== Original file ===\n"
            + original
            + "\n\n=== Proposed diff ===\n"
            + diff;
    String[] findings =
        ToolSupport.critics(
            critic1Model,
            CRITIC1_SYSTEM + "\n\n" + context,
            critic2Model,
            CRITIC2_SYSTEM + "\n\n" + context);
    return new FileReview(diff, findings[0], findings[1]);
  }
}

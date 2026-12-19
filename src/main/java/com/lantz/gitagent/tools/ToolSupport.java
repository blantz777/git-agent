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

import com.lantz.gitagent.util.LlmText;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.ollama.OllamaChatModel;
import dev.langchain4j.model.output.FinishReason;
import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Helpers shared by the tool classes: model calls, file IO, and report fragments. */
public final class ToolSupport {

  private static final Logger log = LoggerFactory.getLogger(ToolSupport.class);

  private ToolSupport() {}

  /** How many times an answer cut off at the output limit is asked to carry on (git-agent#33). */
  static final int MAX_CONTINUATIONS = 2;

  private static final String CONTINUE =
      "Your answer was cut off at the output limit. Carry on exactly where it stopped: no"
          + " repetition of what you already wrote, no preamble, no apology.";

  /**
   * Sends a single user message and returns the raw response text. An answer the model stopped at
   * its output limit (Ollama's {@code done_reason} "length") is not taken as the whole answer: the
   * model is asked to carry on, up to {@link #MAX_CONTINUATIONS} times, and the pieces are joined.
   * Every tool's model call goes through here, so none of them acts on half an answer.
   *
   * @throws IllegalStateException when the answer is still cut off after the continuations
   */
  static String chat(OllamaChatModel model, String prompt) {
    ChatResponse response = model.chat(UserMessage.from(prompt));
    StringBuilder text = new StringBuilder(orEmpty(response.aiMessage().text()));
    int asked = 0;
    while (response.finishReason() == FinishReason.LENGTH) {
      if (asked == MAX_CONTINUATIONS) {
        throw new IllegalStateException(
            "The model's answer was still cut off at its output limit after "
                + MAX_CONTINUATIONS
                + " continuations ("
                + text.length()
                + " characters), so it was not used.");
      }
      asked++;
      log.warn("ToolSupport: answer cut off at {} characters; asking for the rest", text.length());
      response =
          model.chat(
              UserMessage.from(prompt),
              AiMessage.from(text.toString()),
              UserMessage.from(CONTINUE));
      text.append(orEmpty(response.aiMessage().text()));
    }
    return text.toString();
  }

  private static String orEmpty(@Nullable String text) {
    return text == null ? "" : text;
  }

  /** Sends a prompt whose answer is prose (plan, review, verdict); reasoning blocks removed. */
  static String chatProse(OllamaChatModel model, String prompt) {
    return LlmText.prose(chat(model, prompt));
  }

  /** Sends a prompt whose answer is a single file; reasoning blocks and fences removed. */
  public static String chatCode(OllamaChatModel model, String prompt) {
    return LlmText.code(chat(model, prompt));
  }

  /**
   * Sends a prompt whose answer is a whole file and refuses an answer the model stopped at its
   * output limit (Ollama's {@code done_reason} "length", git-agent#16), so a cut-off file is never
   * written. Reasoning blocks and fences are removed from a complete answer.
   *
   * @param model the coder
   * @param prompt the prompt
   * @param relPath the file the answer is for, named in the error
   * @return the file's content
   * @throws IllegalStateException when the answer was cut off
   */
  static String chatFile(OllamaChatModel model, String prompt, String relPath) {
    ChatResponse response = model.chat(UserMessage.from(prompt));
    if (response.finishReason() == FinishReason.LENGTH) {
      throw new IllegalStateException(
          "The coder's answer for "
              + relPath
              + " was cut off at its output limit (ollama.coder-num-predict), so nothing was"
              + " written: the file is probably too long to rewrite whole.");
    }
    String text = response.aiMessage().text();
    return LlmText.code(text == null ? "" : text);
  }

  /**
   * Changes a file with the coder (git-agent#16): a new or short file is written whole ({@link
   * #chatFile}); one of {@code editMinLines} lines or more is changed with search/replace edit
   * blocks ({@link EditBlocks}), since a whole rewrite of a long file runs into the coder's output
   * cap. The prompt is the tool's own, asking for the whole file; for edit blocks a note follows it
   * that overrides that. Edits that can't be applied are logged; when none can, or the answer has
   * none, the call fails with the reason, so nothing half-written is committed.
   *
   * @param model the coder
   * @param prompt the tool's prompt (with the file's content)
   * @param relPath the file's path, for messages
   * @param current the file's content now ({@code ""} or null for a new file)
   * @param editMinLines the length from which edit blocks are used; 0 or less: never
   * @return the file's new content ({@code ""} when the coder wrote nothing, whole-file mode)
   * @throws IllegalStateException if the answer was cut off, or had no edit that applies
   */
  static String changeFile(
      OllamaChatModel model, String prompt, String relPath, String current, int editMinLines) {
    long lines = current == null ? 0 : current.lines().count();
    if (editMinLines <= 0 || lines < editMinLines) {
      return chatFile(model, prompt, relPath);
    }
    String note =
        "\n\n"
            + relPath
            + " has "
            + lines
            + " lines, too long to write out whole. Do not answer with the complete file: change"
            + " only what is needed, with edit blocks.\n"
            + EditBlocks.PROMPT_FORMAT;
    ChatResponse response = model.chat(UserMessage.from(prompt + note));
    if (response.finishReason() == FinishReason.LENGTH) {
      throw new IllegalStateException(
          "The coder's edits for " + relPath + " were cut off at its output limit.");
    }
    String text = response.aiMessage().text();
    List<EditBlocks.Edit> edits = EditBlocks.parse(LlmText.prose(text == null ? "" : text));
    if (edits.isEmpty()) {
      throw new IllegalStateException(
          "The coder answered with no edit blocks for " + relPath + " (" + lines + " lines).");
    }
    EditBlocks.Result result = EditBlocks.apply(current, edits);
    if (!result.ok()) {
      if (result.content().equals(current)) {
        throw new IllegalStateException(
            "None of the coder's edits to "
                + relPath
                + " could be applied: "
                + String.join("; ", result.problems()));
      }
      log.warn(
          "ToolSupport: {} of {} edits to {} skipped: {}",
          result.problems().size(),
          edits.size(),
          relPath,
          result.problems());
    }
    return result.content();
  }

  /**
   * Runs both critic prompts in parallel and returns their cleaned responses.
   *
   * @return {@code [critic1, critic2]}
   */
  public static String[] critics(
      OllamaChatModel critic1, String prompt1, OllamaChatModel critic2, String prompt2) {
    CompletableFuture<String> c1 =
        CompletableFuture.supplyAsync(
            com.lantz.gitagent.status.RunRecords.carry(() -> chatProse(critic1, prompt1)));
    CompletableFuture<String> c2 =
        CompletableFuture.supplyAsync(
            com.lantz.gitagent.status.RunRecords.carry(() -> chatProse(critic2, prompt2)));
    try {
      return new String[] {c1.get(), c2.get()};
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Critic review interrupted", e);
    } catch (ExecutionException e) {
      throw new IllegalStateException(
          "Critic review failed: " + Objects.requireNonNullElse(e.getCause(), e).getMessage(), e);
    }
  }

  public static String read(File file, String relPath) {
    try {
      return Files.readString(file.toPath());
    } catch (IOException e) {
      throw new UncheckedIOException("Failed to read " + relPath, e);
    }
  }

  /**
   * Writes a file the coder changed in a repo: in an API that uses springdoc, a controller keeps
   * its OpenAPI annotations ({@link OpenApiAnnotations#documented}, git-agent#3).
   *
   * @param tree the repo's working tree
   * @param file the file
   * @param content the coder's content
   * @param relPath its path in the repo
   */
  static void writeCode(File tree, File file, String content, String relPath) {
    write(file, OpenApiAnnotations.documented(tree, relPath, content), relPath);
  }

  public static void write(File file, String content, String relPath) {
    try {
      Files.createDirectories(file.toPath().getParent());
      Files.writeString(file.toPath(), content);
    } catch (IOException e) {
      throw new UncheckedIOException("Failed to write " + relPath, e);
    }
  }

  /** Longest description part of a commit subject, in characters (git-agent#17). */
  static final int SUBJECT_MAX = 72;

  /**
   * The {@code git commit} arguments for a job described in free text: the subject is the prefix
   * and the description's first line, cut to {@link #SUBJECT_MAX} characters, then the tags; the
   * whole description is the body when the subject doesn't already say all of it.
   *
   * @param prefix such as {@code "Fix: "}
   * @param description the job's description
   * @param tags such as {@code " [git-agent]"}
   * @return the arguments, starting with {@code commit}
   */
  static String[] commitArgs(String prefix, String description, String tags) {
    String text = description.strip();
    String first = text.lines().findFirst().orElse("").strip();
    String line =
        first.length() > SUBJECT_MAX ? first.substring(0, SUBJECT_MAX - 1).strip() + "…" : first;
    String subject = prefix + line + tags;
    return line.equals(text)
        ? new String[] {"commit", "-m", subject}
        : new String[] {"commit", "-m", subject, "-m", text};
  }

  /** Markdown instructions for merging or discarding a proposal branch. */
  static String acceptDiscard(String proposalBranch) {
    return "To accept:\n```\ngit fetch origin && git merge origin/"
        + proposalBranch
        + "\n```\nTo discard:\n```\ngit push origin --delete "
        + proposalBranch
        + "\n```\n";
  }

  /** A fenced diff block, truncated to {@code maxLines}. */
  public static String diffBlock(String diff, int maxLines, String where) {
    return "```diff\n" + LlmText.truncateLines(diff.strip(), maxLines, where) + "\n```";
  }
}

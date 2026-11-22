package com.lantz.gitagent.tools;

import com.lantz.gitagent.util.LlmText;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.ollama.OllamaChatModel;
import dev.langchain4j.model.output.FinishReason;
import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;

/** Helpers shared by the tool classes: model calls, file IO, and report fragments. */
final class ToolSupport {

  private ToolSupport() {}

  /** Sends a single user message and returns the raw response text. */
  static String chat(OllamaChatModel model, String prompt) {
    String text = model.chat(UserMessage.from(prompt)).aiMessage().text();
    return text == null ? "" : text;
  }

  /** Sends a prompt whose answer is prose (plan, review, verdict); reasoning blocks removed. */
  static String chatProse(OllamaChatModel model, String prompt) {
    return LlmText.prose(chat(model, prompt));
  }

  /** Sends a prompt whose answer is a single file; reasoning blocks and fences removed. */
  static String chatCode(OllamaChatModel model, String prompt) {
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
   * Runs both critic prompts in parallel and returns their cleaned responses.
   *
   * @return {@code [critic1, critic2]}
   */
  static String[] critics(
      OllamaChatModel critic1, String prompt1, OllamaChatModel critic2, String prompt2) {
    CompletableFuture<String> c1 = CompletableFuture.supplyAsync(() -> chatProse(critic1, prompt1));
    CompletableFuture<String> c2 = CompletableFuture.supplyAsync(() -> chatProse(critic2, prompt2));
    try {
      return new String[] {c1.get(), c2.get()};
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Critic review interrupted", e);
    } catch (ExecutionException e) {
      throw new IllegalStateException("Critic review failed: " + e.getCause().getMessage(), e);
    }
  }

  static String read(File file, String relPath) {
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

  static void write(File file, String content, String relPath) {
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
  static String diffBlock(String diff, int maxLines, String where) {
    return "```diff\n" + LlmText.truncateLines(diff.strip(), maxLines, where) + "\n```";
  }
}

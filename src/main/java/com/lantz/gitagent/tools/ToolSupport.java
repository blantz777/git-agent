package com.lantz.gitagent.tools;

import com.lantz.gitagent.util.LlmText;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.ollama.OllamaChatModel;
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

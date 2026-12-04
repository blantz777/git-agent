package com.lantz.gitagent.status;

import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.listener.ChatModelErrorContext;
import dev.langchain4j.model.chat.listener.ChatModelListener;
import dev.langchain4j.model.chat.listener.ChatModelRequestContext;
import dev.langchain4j.model.chat.listener.ChatModelResponseContext;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.TokenUsage;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * Hands every model call of git-agent's beans to {@link RunRecords} (git-agent#18): the prompt (the
 * last user message, which holds the whole task), the answer, Ollama's token counts, the time and
 * the finish reason. LangChain4j calls it on the calling thread, which is the run's.
 */
public final class RunRecordingListener implements ChatModelListener {

  /** A listener for a model whose role isn't known. */
  public static final RunRecordingListener INSTANCE = new RunRecordingListener("unknown");

  private static final String START = "runRecordStartNanos";

  /** The model bean's role, the {@code role} tag of {@code gitagent.model.*} (Ai-router#1). */
  private final String role;

  private RunRecordingListener(final String role) {
    this.role = role;
  }

  /**
   * A listener for one model bean.
   *
   * @param role its role: {@code planner}, {@code coder}, {@code repair}, {@code escalation},
   *     {@code critic1}, {@code critic2}
   * @return the listener
   */
  public static RunRecordingListener forRole(final String role) {
    return new RunRecordingListener(role);
  }

  @Override
  public void onRequest(final ChatModelRequestContext context) {
    context.attributes().put(START, System.nanoTime());
  }

  @Override
  public void onResponse(final ChatModelResponseContext context) {
    final ChatResponse response = context.chatResponse();
    final TokenUsage usage = response.tokenUsage();
    final long millis = millis(context.attributes().get(START));
    AgentMeters.modelCall(role, true, millis);
    RunRecords.call(
        response.modelName() != null ? response.modelName() : context.chatRequest().modelName(),
        prompt(context.chatRequest().messages()),
        response.aiMessage() == null ? "" : response.aiMessage().text(),
        usage == null ? null : usage.inputTokenCount(),
        usage == null ? null : usage.outputTokenCount(),
        millis,
        response.finishReason() == null ? null : response.finishReason().name());
  }

  @Override
  public void onError(final ChatModelErrorContext context) {
    final long millis = millis(context.attributes().get(START));
    AgentMeters.modelCall(role, false, millis);
    RunRecords.call(
        context.chatRequest().modelName(),
        prompt(context.chatRequest().messages()),
        "ERROR: " + context.error(),
        null,
        null,
        millis,
        "ERROR");
  }

  /** The text of the last user message. */
  static String prompt(final List<ChatMessage> messages) {
    for (int i = messages.size() - 1; i >= 0; i--) {
      if (messages.get(i) instanceof UserMessage u && u.hasSingleText()) return u.singleText();
    }
    return "";
  }

  private static long millis(final @Nullable Object start) {
    return start instanceof Long nanos ? (System.nanoTime() - nanos) / 1_000_000 : 0;
  }
}

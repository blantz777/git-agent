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

/**
 * Hands every model call of git-agent's beans to {@link RunRecords} (git-agent#18): the prompt (the
 * last user message, which holds the whole task), the answer, Ollama's token counts, the time and
 * the finish reason. LangChain4j calls it on the calling thread, which is the run's.
 */
public final class RunRecordingListener implements ChatModelListener {

  /** The one listener every model bean shares. */
  public static final RunRecordingListener INSTANCE = new RunRecordingListener();

  private static final String START = "runRecordStartNanos";

  private RunRecordingListener() {}

  @Override
  public void onRequest(final ChatModelRequestContext context) {
    context.attributes().put(START, System.nanoTime());
  }

  @Override
  public void onResponse(final ChatModelResponseContext context) {
    final ChatResponse response = context.chatResponse();
    final TokenUsage usage = response.tokenUsage();
    RunRecords.call(
        response.modelName() != null ? response.modelName() : context.chatRequest().modelName(),
        prompt(context.chatRequest().messages()),
        response.aiMessage() == null ? "" : response.aiMessage().text(),
        usage == null ? null : usage.inputTokenCount(),
        usage == null ? null : usage.outputTokenCount(),
        millis(context.attributes().get(START)),
        response.finishReason() == null ? null : response.finishReason().name());
  }

  @Override
  public void onError(final ChatModelErrorContext context) {
    RunRecords.call(
        context.chatRequest().modelName(),
        prompt(context.chatRequest().messages()),
        "ERROR: " + context.error(),
        null,
        null,
        millis(context.attributes().get(START)),
        "ERROR");
  }

  /** The text of the last user message. */
  static String prompt(final List<ChatMessage> messages) {
    for (int i = messages.size() - 1; i >= 0; i--) {
      if (messages.get(i) instanceof UserMessage u && u.hasSingleText()) return u.singleText();
    }
    return "";
  }

  private static long millis(final Object start) {
    return start instanceof Long nanos ? (System.nanoTime() - nanos) / 1_000_000 : 0;
  }
}

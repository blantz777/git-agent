package com.lantz.gitagent.status;

import static org.assertj.core.api.Assertions.assertThat;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ImageContent;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.TextContent;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.ModelProvider;
import dev.langchain4j.model.chat.listener.ChatModelErrorContext;
import dev.langchain4j.model.chat.listener.ChatModelRequestContext;
import dev.langchain4j.model.chat.listener.ChatModelResponseContext;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.FinishReason;
import dev.langchain4j.model.output.TokenUsage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RunRecordingListenerTest {

  @TempDir Path root;

  @Test
  void recordsTheCallInTheRun() throws Exception {
    RunRecords records = new RunRecords(root, Duration.ofDays(1), Clock.systemUTC());
    ChatRequest req =
        ChatRequest.builder()
            .modelName("qwen")
            .messages(
                SystemMessage.from("s"), UserMessage.from("first"), UserMessage.from("the task"))
            .build();
    Map<Object, Object> attrs = new HashMap<>();
    records.record(
        1,
        "t",
        Map.of(),
        () -> {
          RunRecordingListener.INSTANCE.onRequest(
              new ChatModelRequestContext(req, ModelProvider.OLLAMA, attrs));
          RunRecordingListener.INSTANCE.onResponse(
              new ChatModelResponseContext(
                  ChatResponse.builder()
                      .aiMessage(AiMessage.from("answer"))
                      .tokenUsage(new TokenUsage(10, 2))
                      .finishReason(FinishReason.STOP)
                      .build(),
                  req,
                  ModelProvider.OLLAMA,
                  attrs));
          RunRecordingListener.INSTANCE.onResponse(
              new ChatModelResponseContext(
                  ChatResponse.builder().aiMessage(AiMessage.from("x")).build(),
                  req,
                  ModelProvider.OLLAMA,
                  new HashMap<>()));
          RunRecordingListener.INSTANCE.onError(
              new ChatModelErrorContext(
                  new IllegalStateException("down"), req, ModelProvider.OLLAMA, attrs));
          return "ok";
        });
    Path dir;
    try (var dirs = Files.list(root)) {
      dir = dirs.findFirst().orElseThrow();
    }
    assertThat(Files.readString(dir.resolve("001-qwen.prompt.txt"))).isEqualTo("the task");
    assertThat(Files.readString(dir.resolve("001-qwen.answer.txt"))).isEqualTo("answer");
    assertThat(Files.readString(dir.resolve("calls.jsonl")))
        .contains("\"prompt_tokens\":10")
        .contains("\"finish_reason\":\"STOP\"");
    assertThat(Files.readString(dir.resolve("003-qwen.answer.txt"))).startsWith("ERROR: ");
  }

  @Test
  void promptIsTheLastSingleTextUserMessage() {
    assertThat(RunRecordingListener.prompt(List.of(SystemMessage.from("s")))).isEmpty();
    assertThat(
            RunRecordingListener.prompt(
                List.of(
                    UserMessage.from("text only"),
                    UserMessage.from(
                        List.of(TextContent.from("t"), ImageContent.from("aW1n", "image/png"))))))
        .isEqualTo("text only");
  }
}

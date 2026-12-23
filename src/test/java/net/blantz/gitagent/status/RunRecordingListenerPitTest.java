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
package net.blantz.gitagent.status;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.ModelProvider;
import dev.langchain4j.model.chat.listener.ChatModelErrorContext;
import dev.langchain4j.model.chat.listener.ChatModelRequestContext;
import dev.langchain4j.model.chat.listener.ChatModelResponseContext;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.TokenUsage;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** What {@link RunRecordingListener} records: durations, names, tokens, meters. */
class RunRecordingListenerPitTest {

  @TempDir Path root;

  private final SimpleMeterRegistry registry = new SimpleMeterRegistry();

  @BeforeEach
  void add() {
    Metrics.addRegistry(registry);
  }

  @AfterEach
  void remove() {
    Metrics.removeRegistry(registry);
  }

  private List<JsonNode> calls() throws Exception {
    Path dir;
    try (var dirs = Files.list(root)) {
      dir = dirs.findFirst().orElseThrow();
    }
    ObjectMapper mapper = new ObjectMapper();
    return Files.readAllLines(dir.resolve("calls.jsonl")).stream()
        .map(
            l -> {
              try {
                return mapper.readTree(l);
              } catch (Exception e) {
                throw new IllegalStateException(e);
              }
            })
        .toList();
  }

  private Path runDir() throws Exception {
    try (var dirs = Files.list(root)) {
      return dirs.findFirst().orElseThrow();
    }
  }

  @Test
  void recordsDurationsModelNamesTokensAndMeters() throws Exception {
    RunRecords records = new RunRecords(root, Duration.ofDays(1), Clock.systemUTC());
    ChatRequest req =
        ChatRequest.builder().modelName("req-model").messages(UserMessage.from("task")).build();
    RunRecordingListener listener = RunRecordingListener.forRole("pit-coder");
    records.record(
        1,
        "t",
        Map.of(),
        () -> {
          Map<Object, Object> attrs = new HashMap<>();
          listener.onRequest(new ChatModelRequestContext(req, ModelProvider.OLLAMA, attrs));
          // Pretend the request went out 3 s ago.
          attrs.replaceAll((k, v) -> System.nanoTime() - 3_000_000_000L);
          listener.onResponse(
              new ChatModelResponseContext(
                  ChatResponse.builder()
                      .modelName("resp-model")
                      .aiMessage(AiMessage.from("a"))
                      .tokenUsage(new TokenUsage(10, 2))
                      .build(),
                  req,
                  ModelProvider.OLLAMA,
                  attrs));
          // No answer message, no usage, no model name in the response.
          listener.onResponse(
              new ChatModelResponseContext(
                  org.mockito.Mockito.mock(ChatResponse.class), req, ModelProvider.OLLAMA, attrs));
          listener.onError(
              new ChatModelErrorContext(
                  new IllegalStateException("down"), req, ModelProvider.OLLAMA, attrs));
          return "ok";
        });

    List<JsonNode> calls = calls();
    assertThat(calls).hasSize(3);
    assertThat(calls.get(0).path("model").asText()).isEqualTo("resp-model");
    assertThat(calls.get(0).path("prompt_tokens").asInt()).isEqualTo(10);
    assertThat(calls.get(0).path("answer_tokens").asInt()).isEqualTo(2);
    assertThat(calls.get(1).path("model").asText()).isEqualTo("req-model");
    assertThat(calls.get(1).has("prompt_tokens")).isFalse();
    assertThat(calls.get(1).has("answer_tokens")).isFalse();
    assertThat(calls.get(1).path("finish_reason").isNull()).isTrue();
    assertThat(Files.readString(runDir().resolve("002-req-model.answer.txt"))).isEmpty();
    for (JsonNode call : calls) {
      assertThat(call.path("millis").asLong()).isBetween(3000L, 60_000L);
    }
    assertThat(
            registry
                .find("gitagent.model.calls")
                .tags("role", "pit-coder", "outcome", "ok")
                .counter()
                .count())
        .isEqualTo(2);
    assertThat(
            registry
                .find("gitagent.model.calls")
                .tags("role", "pit-coder", "outcome", "error")
                .counter()
                .count())
        .isEqualTo(1);
  }

  @Test
  void aResponseWithoutAStartTimeTookNoTime() throws Exception {
    RunRecords records = new RunRecords(root, Duration.ofDays(1), Clock.systemUTC());
    ChatRequest req =
        ChatRequest.builder().modelName("m").messages(UserMessage.from("task")).build();
    records.record(
        1,
        "t",
        Map.of(),
        () -> {
          RunRecordingListener.INSTANCE.onResponse(
              new ChatModelResponseContext(
                  ChatResponse.builder().aiMessage(AiMessage.from("a")).build(),
                  req,
                  ModelProvider.OLLAMA,
                  new HashMap<>()));
          return "ok";
        });
    assertThat(calls().get(0).path("millis").asLong()).isZero();
  }
}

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

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class OllamaConfigTest {

  private OllamaConfig config(String criticBaseUrl) {
    OllamaConfig c = new OllamaConfig();
    ReflectionTestUtils.setField(c, "baseUrl", "http://127.0.0.1:1");
    ReflectionTestUtils.setField(c, "criticBaseUrl", criticBaseUrl);
    ReflectionTestUtils.setField(c, "plannerModel", "p");
    ReflectionTestUtils.setField(c, "plannerNumCtx", 1024);
    ReflectionTestUtils.setField(c, "coderModel", "c");
    ReflectionTestUtils.setField(c, "coderNumCtx", 1024);
    ReflectionTestUtils.setField(c, "coderNumPredict", 512);
    ReflectionTestUtils.setField(c, "criticModel", "k");
    ReflectionTestUtils.setField(c, "criticNumCtx", 1024);
    ReflectionTestUtils.setField(c, "escalationBaseUrl", "http://127.0.0.1:3");
    ReflectionTestUtils.setField(c, "escalationModel", "e");
    ReflectionTestUtils.setField(c, "escalationNumCtx", 2048);
    ReflectionTestUtils.setField(c, "timeout", Duration.ofSeconds(1));
    return c;
  }

  @Test
  void beans_build_forBlankNullAndExplicitCriticUrl() {
    for (String critic : new String[] {null, " ", "http://127.0.0.1:2"}) {
      OllamaConfig c = config(critic);
      assertThat(c.plannerChatModel()).isNotNull();
      assertThat(c.coderChatModel()).isNotNull();
      assertThat(c.repairCoderChatModel()).isNotNull();
      assertThat(c.escalationChatModel().defaultRequestParameters().modelName()).isEqualTo("e");
      assertThat(c.critic1ChatModel()).isNotNull();
      assertThat(c.critic2ChatModel()).isNotNull();
    }
    OllamaConfig other = config(null);
    ReflectionTestUtils.setField(other, "coderRepairModel", "qwen3-coder");
    assertThat(other.repairCoderChatModel().defaultRequestParameters().modelName())
        .isEqualTo("qwen3-coder");
    ReflectionTestUtils.setField(other, "coderRepairModel", " ");
    assertThat(other.repairCoderChatModel().defaultRequestParameters().modelName()).isEqualTo("c");
    // A timed-out repair isn't retried: the same long answer would time out again.
    assertThat(ReflectionTestUtils.getField(other.repairCoderChatModel(), "maxRetries"))
        .isEqualTo(0);
    OllamaConfig noThink = config(null);
    ReflectionTestUtils.setField(noThink, "coderRepairThink", false);
    assertThat(noThink.repairCoderChatModel().defaultRequestParameters().maxOutputTokens())
        .isEqualTo(noThink.coderChatModel().defaultRequestParameters().maxOutputTokens());
    assertThat((String) ReflectionTestUtils.invokeMethod(config(null), "effectiveCriticBaseUrl"))
        .isEqualTo("http://127.0.0.1:1");
    assertThat((String) ReflectionTestUtils.invokeMethod(config(""), "effectiveCriticBaseUrl"))
        .isEqualTo("http://127.0.0.1:1");
    assertThat(
            (String)
                ReflectionTestUtils.invokeMethod(config("http://x:2"), "effectiveCriticBaseUrl"))
        .isEqualTo("http://x:2");
    // Critic 2 follows the critic URL unless it has its own (Ai-router#20).
    OllamaConfig split = config("http://x:2");
    assertThat((String) ReflectionTestUtils.invokeMethod(split, "effectiveCritic2BaseUrl"))
        .isEqualTo("http://x:2");
    ReflectionTestUtils.setField(split, "critic2BaseUrl", " ");
    assertThat((String) ReflectionTestUtils.invokeMethod(split, "effectiveCritic2BaseUrl"))
        .isEqualTo("http://x:2");
    ReflectionTestUtils.setField(split, "critic2BaseUrl", "http://y:3");
    assertThat((String) ReflectionTestUtils.invokeMethod(split, "effectiveCritic2BaseUrl"))
        .isEqualTo("http://y:3");
    assertThat(split.critic2ChatModel()).isNotNull();
  }

  @Test
  void aThinkingRepairGetsRoomForItsThinkingInTheAnswer() {
    OllamaConfig think = config(null);
    ReflectionTestUtils.setField(think, "coderRepairThink", true);
    ReflectionTestUtils.setField(think, "coderRepairNumPredict", 9000);
    assertThat(think.repairCoderChatModel().defaultRequestParameters().maxOutputTokens())
        .isEqualTo(9000);
    assertThat(think.coderChatModel().defaultRequestParameters().maxOutputTokens()).isEqualTo(512);
  }

  @Test
  void everyCallIsBackgroundWorkInTheRoutersNodeGates() throws Exception {
    // Ai-router#2 step 5: the router's pass-through queues a request by this header.
    java.util.List<String> priorities = new java.util.concurrent.CopyOnWriteArrayList<>();
    com.sun.net.httpserver.HttpServer server =
        com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/",
        exchange -> {
          priorities.add(exchange.getRequestHeaders().getFirst("X-Cluster-Priority"));
          exchange.getRequestBody().readAllBytes();
          byte[] out =
              ("{\"model\":\"p\",\"message\":{\"role\":\"assistant\",\"content\":\"ok\"},"
                      + "\"done\":true}")
                  .getBytes(java.nio.charset.StandardCharsets.UTF_8);
          exchange.sendResponseHeaders(200, out.length);
          exchange.getResponseBody().write(out);
          exchange.close();
        });
    server.start();
    try {
      String url = "http://127.0.0.1:" + server.getAddress().getPort();
      OllamaConfig c = config(url);
      ReflectionTestUtils.setField(c, "baseUrl", url);
      ReflectionTestUtils.setField(c, "escalationBaseUrl", url);
      for (dev.langchain4j.model.ollama.OllamaChatModel model :
          java.util.List.of(
              c.plannerChatModel(),
              c.coderChatModel(),
              c.repairCoderChatModel(),
              c.escalationChatModel(),
              c.critic1ChatModel(),
              c.critic2ChatModel())) {
        assertThat(model.chat("hi")).isEqualTo("ok");
      }
      assertThat(priorities).hasSize(6).containsOnly("background");
    } finally {
      server.stop(0);
    }
  }
}

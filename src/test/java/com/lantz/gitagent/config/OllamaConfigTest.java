package com.lantz.gitagent.config;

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
  }
}

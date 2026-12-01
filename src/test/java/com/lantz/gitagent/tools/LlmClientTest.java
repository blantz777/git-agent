package com.lantz.gitagent.tools;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;

class LlmClientTest {

  @Test
  void aDescriptionThatCallsAChatCompletionsApiWantsTheClient() {
    assertThat(LlmClient.wanted("calls an OpenAI-compatible chat completions API")).isTrue();
    assertThat(LlmClient.wanted("Summarize each note with an LLM")).isTrue();
    assertThat(LlmClient.wanted("uses a large language model")).isTrue();
    assertThat(LlmClient.wanted("A task tracker with completion dates")).isFalse();
    assertThat(LlmClient.wanted("A shop for llamas")).isFalse();
    assertThat(LlmClient.wanted(null)).isFalse();
  }

  @Test
  void filesAreTheClientItsConfigAndItsTestInTheAppsPackage() {
    Map<String, String> files = LlmClient.files("com.example.shop", null);
    assertThat(files)
        .containsOnlyKeys(
            "src/main/java/com/example/shop/llm/ChatCompletionsClient.java",
            "src/main/java/com/example/shop/llm/LlmClientConfig.java",
            "src/test/java/com/example/shop/llm/ChatCompletionsClientTest.java");
    assertThat(files.values())
        .allSatisfy(text -> assertThat(text).startsWith("package com.example.shop.llm;"))
        .noneSatisfy(text -> assertThat(text).contains("{{"));
    assertThat(files.get("src/main/java/com/example/shop/llm/LlmClientConfig.java"))
        .contains("@Value(\"${app.llm.base-url:http://localhost:8080/v1}\")")
        .contains("@Value(\"${app.llm.model:default}\")")
        .contains("@Value(\"${app.llm.timeout:PT2M}\")");
  }

  @Test
  void theConfigReadsThePropertiesTheDescriptionNames() {
    String description =
        "calls an OpenAI-compatible chat completions API: base URL from the property"
            + " meetings.llm.base-url (default http://defiant.blantz.net:8080/v1), model from"
            + " meetings.llm.model (default brainiac), a request timeout of 3 minutes, and";
    String config =
        LlmClient.files("com.example.m", description)
            .get("src/main/java/com/example/m/llm/LlmClientConfig.java");
    assertThat(config)
        .contains("@Value(\"${meetings.llm.base-url:http://defiant.blantz.net:8080/v1}\")")
        .contains("@Value(\"${meetings.llm.model:brainiac}\")")
        .contains("@Value(\"${meetings.llm.timeout:PT3M}\")");
    assertThat(
            LlmClient.files("com.example.m", "a timeout of 90 seconds")
                .get("src/main/java/com/example/m/llm/LlmClientConfig.java"))
        .contains("${app.llm.timeout:PT90S}");
    assertThat(LlmClient.notes("com.example.m", description))
        .contains("meetings.llm.base-url, meetings.llm.model and meetings.llm.timeout");
  }

  @Test
  void coversTheClientUnderAnyFolderAndNotesNameIt() {
    assertThat(LlmClient.covers("src/main/java/p/ai/ChatCompletionsClient.java")).isTrue();
    assertThat(LlmClient.covers("src/test/java/p/ChatCompletionsClientTest.java")).isTrue();
    assertThat(LlmClient.covers("src/main/java/p/config/LlmClientConfig.java")).isTrue();
    assertThat(LlmClient.covers("src/main/java/p/ai/LlmService.java")).isFalse();
    assertThat(LlmClient.notes("com.example.shop", null))
        .contains("com.example.shop.llm.ChatCompletionsClient")
        .contains("com.example.shop.llm.LlmClientConfig")
        .contains("never mock RestClient");
  }
}

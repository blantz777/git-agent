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
  void filesAreTheClientAndItsTestInTheAppsPackage() {
    Map<String, String> files = LlmClient.files("com.example.shop");
    assertThat(files)
        .containsOnlyKeys(
            "src/main/java/com/example/shop/llm/ChatCompletionsClient.java",
            "src/test/java/com/example/shop/llm/ChatCompletionsClientTest.java");
    assertThat(files.values())
        .allSatisfy(text -> assertThat(text).startsWith("package com.example.shop.llm;"))
        .noneSatisfy(text -> assertThat(text).contains("{{"));
  }

  @Test
  void coversTheClientUnderAnyFolderAndNotesNameIt() {
    assertThat(LlmClient.covers("src/main/java/p/ai/ChatCompletionsClient.java")).isTrue();
    assertThat(LlmClient.covers("src/test/java/p/ChatCompletionsClientTest.java")).isTrue();
    assertThat(LlmClient.covers("src/main/java/p/ai/LlmService.java")).isFalse();
    assertThat(LlmClient.notes("com.example.shop"))
        .contains("com.example.shop.llm.ChatCompletionsClient")
        .contains("never mock RestClient");
  }
}

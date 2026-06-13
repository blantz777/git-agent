package com.lantz.gitagent.config;

import dev.langchain4j.model.ollama.OllamaChatModel;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class OllamaConfig {

  @Value("${ollama.base-url}")
  private String baseUrl;

  @Value("${ollama.coder-model}")
  private String coderModel;

  @Value("${ollama.coder-num-ctx}")
  private int coderNumCtx;

  @Value("${ollama.critic-model}")
  private String criticModel;

  @Value("${ollama.critic-num-ctx}")
  private int criticNumCtx;

  @Value("${ollama.timeout:PT10M}")
  private Duration timeout;

  @Bean
  public OllamaChatModel coderChatModel() {
    return OllamaChatModel.builder()
        .baseUrl(baseUrl)
        .modelName(coderModel)
        .numCtx(coderNumCtx)
        .timeout(timeout)
        .build();
  }

  @Bean
  public OllamaChatModel critic1ChatModel() {
    return OllamaChatModel.builder()
        .baseUrl(baseUrl)
        .modelName(criticModel)
        .numCtx(criticNumCtx)
        .timeout(timeout)
        .build();
  }

  @Bean
  public OllamaChatModel critic2ChatModel() {
    return OllamaChatModel.builder()
        .baseUrl(baseUrl)
        .modelName(criticModel)
        .numCtx(criticNumCtx)
        .timeout(timeout)
        .build();
  }
}

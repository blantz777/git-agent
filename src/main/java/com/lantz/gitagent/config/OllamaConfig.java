package com.lantz.gitagent.config;

import dev.langchain4j.model.ollama.OllamaChatModel;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class OllamaConfig {

  /** Base URL for Planner, Coder, Sanity-Check, and Acceptance models (co-located on M2 Ultra). */
  @Value("${ollama.base-url}")
  private String baseUrl;

  /**
   * Base URL for Critic models — defaults to {@code ollama.base-url} when not set, so a single node
   * deployment works without extra configuration. Set to the M2 Max address in production.
   */
  @Value("${ollama.critic-base-url:}")
  private String criticBaseUrl;

  @Value("${ollama.planner-model}")
  private String plannerModel;

  @Value("${ollama.planner-num-ctx}")
  private int plannerNumCtx;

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
  public OllamaChatModel plannerChatModel() {
    return OllamaChatModel.builder()
        .baseUrl(baseUrl)
        .modelName(plannerModel)
        .numCtx(plannerNumCtx)
        .timeout(timeout)
        .build();
  }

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
        .baseUrl(effectiveCriticBaseUrl())
        .modelName(criticModel)
        .numCtx(criticNumCtx)
        .timeout(timeout)
        .build();
  }

  @Bean
  public OllamaChatModel critic2ChatModel() {
    return OllamaChatModel.builder()
        .baseUrl(effectiveCriticBaseUrl())
        .modelName(criticModel)
        .numCtx(criticNumCtx)
        .timeout(timeout)
        .build();
  }

  private String effectiveCriticBaseUrl() {
    return (criticBaseUrl == null || criticBaseUrl.isBlank()) ? baseUrl : criticBaseUrl;
  }
}

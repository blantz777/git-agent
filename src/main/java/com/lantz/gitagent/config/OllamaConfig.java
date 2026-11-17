package com.lantz.gitagent.config;

import dev.langchain4j.model.ollama.OllamaChatModel;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Defines the four {@link OllamaChatModel} beans used across git-agent's tool pipelines: the
 * planner (plan / sanity-check / acceptance), the coder, and two critics that run in parallel.
 * Model names, context windows, and timeout are bound from {@code ollama.*} properties; critics can
 * be pointed at a separate Ollama endpoint via {@code ollama.critic-base-url} while planner/coder
 * always use {@code ollama.base-url}.
 */
@Configuration
public class OllamaConfig {

  /**
   * Creates the configuration class; Spring populates the {@code @Value} fields before any
   * {@code @Bean} method runs.
   */
  public OllamaConfig() {}

  /**
   * Base URL for Planner, Coder, Sanity-Check, and Acceptance models (all on one node; defaults to
   * {@code cluster.ollama.ultra64.url}).
   */
  @Value("${ollama.base-url}")
  private String baseUrl;

  /**
   * Base URL for Critic models — defaults to {@code ollama.base-url} when not set, so a single node
   * deployment works without extra configuration. In the cluster it is {@code
   * cluster.ollama.m2max.url} (the critic node).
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

  /**
   * Most tokens one coder answer may have. A file is a few thousand tokens; an answer that loops
   * (repeating lines until the timeout) is cut here instead of costing the whole timeout and a
   * retry: run 11 lost 30 minutes to three coder calls that ran into the 10-minute timeout.
   */
  @Value("${ollama.coder-num-predict:12000}")
  private int coderNumPredict;

  @Value("${ollama.critic-model}")
  private String criticModel;

  @Value("${ollama.critic-num-ctx}")
  private int criticNumCtx;

  @Value("${ollama.coder-repair-think:true}")
  private boolean coderRepairThink;

  @Value("${ollama.coder-repair-num-predict:24000}")
  private int coderRepairNumPredict;

  @Value("${ollama.timeout:PT10M}")
  private Duration timeout;

  /**
   * Creates the planner model bean, used for plan generation, plan sanity-checking, and the
   * acceptance verdict in {@code generate_with_plan}, and for the architecture plan in {@code
   * create_app}.
   *
   * @return a configured {@link OllamaChatModel} pointed at {@code ollama.base-url}
   */
  @Bean
  public OllamaChatModel plannerChatModel() {
    return OllamaChatModel.builder()
        .baseUrl(baseUrl)
        .modelName(plannerModel)
        .numCtx(plannerNumCtx)
        .timeout(timeout)
        .truncate(false)
        .build();
  }

  /**
   * Creates the coder model bean, used for code generation, review revisions, documentation, test
   * generation, and fixes across all write-back and read-only tools. Thinking is disabled: the
   * coder's output is used as-is (code, docs, tests), and qwen3.8 otherwise reasons by default,
   * which only adds latency here. Harmless on non-thinking models.
   *
   * @return a configured {@link OllamaChatModel} pointed at {@code ollama.base-url}
   */
  @Bean
  public OllamaChatModel coderChatModel() {
    return OllamaChatModel.builder()
        .baseUrl(baseUrl)
        .modelName(coderModel)
        .numCtx(coderNumCtx)
        .numPredict(coderNumPredict)
        .timeout(timeout)
        .think(false)
        .truncate(false)
        .build();
  }

  /**
   * Creates the coder model bean create_app's repair rounds rewrite files with: the coder's model
   * and context, with thinking on ({@code ollama.coder-repair-think}, default true) and room for it
   * in the answer ({@code ollama.coder-repair-num-predict}, default 24000; Ollama counts thinking
   * against {@code num_predict}). A repair is "here's the error, fix the file", where reasoning
   * should pay; first-pass files stay on {@link #coderChatModel()} without it. Same {@code
   * num_ctx}, so Ollama doesn't reload the model between the two.
   *
   * @return a configured {@link OllamaChatModel} pointed at {@code ollama.base-url}
   */
  @Bean
  public OllamaChatModel repairCoderChatModel() {
    return OllamaChatModel.builder()
        .baseUrl(baseUrl)
        .modelName(coderModel)
        .numCtx(coderNumCtx)
        .numPredict(coderRepairThink ? coderRepairNumPredict : coderNumPredict)
        .timeout(timeout)
        .think(coderRepairThink)
        .truncate(false)
        .build();
  }

  /**
   * Creates the first critic model bean. Runs in parallel with {@link #critic2ChatModel()} to
   * review proposed diffs for correctness, bugs, and edge cases.
   *
   * @return a configured {@link OllamaChatModel} pointed at the effective critic base URL
   */
  @Bean
  public OllamaChatModel critic1ChatModel() {
    return OllamaChatModel.builder()
        .baseUrl(effectiveCriticBaseUrl())
        .modelName(criticModel)
        .numCtx(criticNumCtx)
        .timeout(timeout)
        .truncate(false)
        .build();
  }

  /**
   * Creates the second critic model bean. Runs in parallel with {@link #critic1ChatModel()} to
   * review proposed diffs for design quality, security, and performance.
   *
   * @return a configured {@link OllamaChatModel} pointed at the effective critic base URL
   */
  @Bean
  public OllamaChatModel critic2ChatModel() {
    return OllamaChatModel.builder()
        .baseUrl(effectiveCriticBaseUrl())
        .modelName(criticModel)
        .numCtx(criticNumCtx)
        .timeout(timeout)
        .truncate(false)
        .build();
  }

  private String effectiveCriticBaseUrl() {
    return (criticBaseUrl == null || criticBaseUrl.isBlank()) ? baseUrl : criticBaseUrl;
  }
}

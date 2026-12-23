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
 * always use {@code ollama.base-url}; create_app's escalation model has its own endpoint ({@code
 * ollama.escalation-base-url}). One field per bound property, hence the many fields.
 */
@Configuration
@SuppressWarnings("PMD.TooManyFields")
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
  /**
   * The router's node gates (Ai-router#2) put a request in line by this header; git-agent's calls
   * are background work, behind chats. A node reached directly ignores it.
   */
  static final java.util.Map<String, String> PRIORITY =
      java.util.Map.of("X-Cluster-Priority", "background");

  @Value("${ollama.base-url}")
  private String baseUrl;

  /**
   * Base URL for Critic models — defaults to {@code ollama.base-url} when not set, so a single node
   * deployment works without extra configuration. In the cluster it is {@code
   * cluster.ollama.m2max.url} (the critic node).
   */
  @Value("${ollama.critic-base-url:}")
  private String criticBaseUrl;

  /**
   * Base URL for Critic 2 — defaults to the critic base URL. In the cluster it is ultra64, which
   * keeps the same model loaded for the planner, so the two critics run at the same time instead of
   * queueing for the M2 Max's one slot (Ai-router#20).
   */
  @Value("${ollama.critic2-base-url:}")
  private String critic2BaseUrl;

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

  @Value("${ollama.coder-repair-model:}")
  private String coderRepairModel;

  @Value("${ollama.coder-repair-think:true}")
  private boolean coderRepairThink;

  @Value("${ollama.coder-repair-num-predict:12000}")
  private int coderRepairNumPredict;

  @Value("${ollama.escalation-base-url:http://defiant.blantz.net:11434}")
  private String escalationBaseUrl;

  @Value("${ollama.escalation-model:gpt-oss:120b}")
  private String escalationModel;

  @Value("${ollama.escalation-num-ctx:32768}")
  private int escalationNumCtx;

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
        .customHeaders(PRIORITY)
        .baseUrl(baseUrl)
        .modelName(plannerModel)
        .numCtx(plannerNumCtx)
        .timeout(timeout)
        .truncate(false)
        .listeners(
            java.util.List.of(net.blantz.gitagent.status.RunRecordingListener.forRole("planner")))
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
        .customHeaders(PRIORITY)
        .baseUrl(baseUrl)
        .modelName(coderModel)
        .numCtx(coderNumCtx)
        .numPredict(coderNumPredict)
        .timeout(timeout)
        .think(false)
        .truncate(false)
        .listeners(
            java.util.List.of(net.blantz.gitagent.status.RunRecordingListener.forRole("coder")))
        .build();
  }

  /**
   * Creates the coder model bean create_app's repair rounds rewrite files with: the coder's model
   * (or {@code ollama.coder-repair-model}, on the same host) and context, with thinking on ({@code
   * ollama.coder-repair-think}, default true) and room for it in the answer ({@code
   * ollama.coder-repair-num-predict}, default 12000; Ollama counts thinking against {@code
   * num_predict}). A repair is "here's the error, fix the file", where reasoning should pay;
   * first-pass files stay on {@link #coderChatModel()} without it. Same {@code num_ctx}, so Ollama
   * doesn't reload the model between the two. A failed call isn't retried: in run 26 four thinking
   * repairs ran into the timeout and each retry did the same, 30 minutes a call; create_app falls
   * back to the plain coder instead.
   *
   * @return a configured {@link OllamaChatModel} pointed at {@code ollama.base-url}
   */
  @Bean
  public OllamaChatModel repairCoderChatModel() {
    return OllamaChatModel.builder()
        .customHeaders(PRIORITY)
        .baseUrl(baseUrl)
        .modelName(
            coderRepairModel == null || coderRepairModel.isBlank() ? coderModel : coderRepairModel)
        .numCtx(coderNumCtx)
        .numPredict(coderRepairThink ? coderRepairNumPredict : coderNumPredict)
        .timeout(timeout)
        .think(coderRepairThink)
        .truncate(false)
        .maxRetries(0)
        .listeners(
            java.util.List.of(net.blantz.gitagent.status.RunRecordingListener.forRole("repair")))
        .build();
  }

  /**
   * Creates the model create_app escalates to: it diagnoses a repair round that follows one which
   * made the build worse ({@code ollama.escalation-*}; the cluster's strongest model, gpt-oss:120b
   * on defiant). Its {@code num_ctx} is the router's for that model, so Ollama doesn't reload it.
   *
   * @return a configured {@link OllamaChatModel} pointed at {@code ollama.escalation-base-url}
   */
  @Bean
  public OllamaChatModel escalationChatModel() {
    return OllamaChatModel.builder()
        .customHeaders(PRIORITY)
        .baseUrl(escalationBaseUrl)
        .modelName(escalationModel)
        .numCtx(escalationNumCtx)
        .timeout(timeout)
        .truncate(false)
        .listeners(
            java.util.List.of(
                net.blantz.gitagent.status.RunRecordingListener.forRole("escalation")))
        .build();
  }

  /**
   * Creates the first critic model bean. Runs in parallel with {@link #critic2ChatModel()} to
   * review proposed diffs for correctness, bugs, and edge cases. It runs on the escalation model
   * ({@code ollama.escalation-*}, gpt-oss:120b on defiant): the nightly evals' planted bug was
   * found in 49 of 51 tries on it and 27 of 51 on the shared critic model (git-agent#35).
   *
   * @return a configured {@link OllamaChatModel} pointed at {@code ollama.escalation-base-url}
   */
  @Bean
  public OllamaChatModel critic1ChatModel() {
    return OllamaChatModel.builder()
        .customHeaders(PRIORITY)
        .baseUrl(escalationBaseUrl)
        .modelName(escalationModel)
        .numCtx(escalationNumCtx)
        .timeout(timeout)
        .truncate(false)
        .listeners(
            java.util.List.of(net.blantz.gitagent.status.RunRecordingListener.forRole("critic1")))
        .build();
  }

  /**
   * Creates the second critic model bean. Runs in parallel with {@link #critic1ChatModel()} to
   * review proposed diffs for design quality, security, and performance.
   *
   * @return a configured {@link OllamaChatModel} pointed at the effective critic-2 base URL
   */
  @Bean
  public OllamaChatModel critic2ChatModel() {
    return OllamaChatModel.builder()
        .customHeaders(PRIORITY)
        .baseUrl(effectiveCritic2BaseUrl())
        .modelName(criticModel)
        .numCtx(criticNumCtx)
        .timeout(timeout)
        .truncate(false)
        .listeners(
            java.util.List.of(net.blantz.gitagent.status.RunRecordingListener.forRole("critic2")))
        .build();
  }

  private String effectiveCriticBaseUrl() {
    return (criticBaseUrl == null || criticBaseUrl.isBlank()) ? baseUrl : criticBaseUrl;
  }

  private String effectiveCritic2BaseUrl() {
    return (critic2BaseUrl == null || critic2BaseUrl.isBlank())
        ? effectiveCriticBaseUrl()
        : critic2BaseUrl;
  }
}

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
package net.blantz.gitagent.config;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Checks that each configured Ollama endpoint is reachable and has the configured models pulled.
 *
 * <p>Exposed as the {@code ollama} component of {@code /actuator/health}, and run once at startup
 * so a wrong URL or missing model shows up in the log immediately instead of on the first tool
 * call. Startup never fails on it — a node that is down now may be up by the time it is needed.
 */
@Component("ollama")
public class OllamaHealthIndicator implements HealthIndicator {

  private static final Logger log = LoggerFactory.getLogger(OllamaHealthIndicator.class);
  private static final ObjectMapper MAPPER = new ObjectMapper();

  /** Endpoint base URL → models that must be present there. */
  private final Map<String, Set<String>> expected = new LinkedHashMap<>();

  private final HttpClient http;

  /**
   * Creates the indicator from the same {@code ollama.*} properties {@link OllamaConfig} uses.
   *
   * @param baseUrl planner/coder endpoint
   * @param criticBaseUrl critic endpoint; blank means {@code baseUrl}
   * @param plannerModel planner model name
   * @param coderModel coder model name
   * @param criticModel critic model name
   */
  public OllamaHealthIndicator(
      @Value("${ollama.base-url}") String baseUrl,
      @Value("${ollama.critic-base-url:}") String criticBaseUrl,
      @Value("${ollama.planner-model}") String plannerModel,
      @Value("${ollama.coder-model}") String coderModel,
      @Value("${ollama.critic-model}") String criticModel) {
    String critic = criticBaseUrl == null || criticBaseUrl.isBlank() ? baseUrl : criticBaseUrl;
    final Set<String> local = expected.computeIfAbsent(trim(baseUrl), k -> new LinkedHashSet<>());
    local.add(plannerModel);
    local.add(coderModel);
    expected.computeIfAbsent(trim(critic), k -> new LinkedHashSet<>()).add(criticModel);
    this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
  }

  @Override
  public Health health() {
    List<String> problems = new ArrayList<>();
    Health.Builder builder = Health.up();
    for (Map.Entry<String, Set<String>> e : expected.entrySet()) {
      String status = check(e.getKey(), e.getValue());
      builder.withDetail(e.getKey(), status);
      if (!"ok".equals(status)) {
        problems.add(e.getKey() + ": " + status);
      }
    }
    return problems.isEmpty() ? builder.build() : builder.down().build();
  }

  /** Logs a warning at startup for each endpoint that is unreachable or missing a model. */
  @EventListener(ApplicationReadyEvent.class)
  public void checkAtStartup() {
    for (Map.Entry<String, Set<String>> e : expected.entrySet()) {
      String status = check(e.getKey(), e.getValue());
      if ("ok".equals(status)) {
        log.info("Ollama {} OK — models {}", e.getKey(), e.getValue());
      } else {
        log.warn("Ollama {} not ready: {}", e.getKey(), status);
      }
    }
  }

  /** Returns {@code "ok"} or a description of what is wrong. Package-private for tests. */
  String check(String baseUrl, Set<String> models) {
    try {
      HttpRequest req =
          HttpRequest.newBuilder(URI.create(baseUrl + "/api/tags"))
              .timeout(Duration.ofSeconds(5))
              .GET()
              .build();
      HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
      if (resp.statusCode() != 200) {
        return "HTTP " + resp.statusCode();
      }
      Set<String> present = new HashSet<>();
      for (JsonNode m : MAPPER.readTree(resp.body()).path("models")) {
        present.add(withTag(m.path("name").asText()));
      }
      List<String> missing = new ArrayList<>();
      for (String model : models) {
        if (!present.contains(withTag(model))) {
          missing.add(model);
        }
      }
      return missing.isEmpty() ? "ok" : "missing models " + missing;
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return "unreachable (interrupted)";
    } catch (Exception e) {
      return "unreachable (" + e.getClass().getSimpleName() + ": " + e.getMessage() + ")";
    }
  }

  /** Ollama treats an untagged name as {@code :latest}. */
  static String withTag(String model) {
    return model.contains(":") ? model : model + ":latest";
  }

  private static String trim(String url) {
    return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
  }
}

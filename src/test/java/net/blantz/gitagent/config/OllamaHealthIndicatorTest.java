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

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.Status;

class OllamaHealthIndicatorTest {

  private HttpServer server;

  /** Path prefix → [status, body]. */
  private final Map<String, Object[]> routes = new ConcurrentHashMap<>();

  @BeforeEach
  void start() throws IOException {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/",
        ex -> {
          Object[] route = routes.get(ex.getRequestURI().getPath());
          int status = route == null ? 404 : (int) route[0];
          byte[] body =
              (route == null ? "not found" : (String) route[1]).getBytes(StandardCharsets.UTF_8);
          ex.sendResponseHeaders(status, body.length);
          try (OutputStream os = ex.getResponseBody()) {
            os.write(body);
          }
        });
    server.start();
  }

  @AfterEach
  void stop() {
    server.stop(0);
  }

  private String url(String prefix) {
    return "http://127.0.0.1:" + server.getAddress().getPort() + prefix;
  }

  private void tags(String prefix, String... models) {
    StringBuilder sb = new StringBuilder("{\"models\":[");
    for (int i = 0; i < models.length; i++) {
      sb.append(i == 0 ? "" : ",").append("{\"name\":\"").append(models[i]).append("\"}");
    }
    routes.put(prefix + "/api/tags", new Object[] {200, sb.append("]}").toString()});
  }

  private static int closedPort() throws IOException {
    try (ServerSocket s = new ServerSocket(0)) {
      return s.getLocalPort();
    }
  }

  @Test
  void health_allModelsPresent_up() {
    tags("/a", "planner:1b", "coder:2b", "critic:3b");
    OllamaHealthIndicator ind =
        new OllamaHealthIndicator(url("/a"), "", "planner:1b", "coder:2b", "critic:3b");
    Health h = ind.health();
    assertThat(h.getStatus()).isEqualTo(Status.UP);
    assertThat(h.getDetails()).containsEntry(url("/a"), "ok").hasSize(1);
  }

  @Test
  void health_criticBaseUrlBlankOrNull_usesBaseUrl_trailingSlashTrimmed() {
    tags("/a", "p:1", "c:1", "k:1");
    OllamaHealthIndicator blank =
        new OllamaHealthIndicator(url("/a") + "/", "  ", "p:1", "c:1", "k:1");
    assertThat(blank.health().getDetails()).containsOnlyKeys(url("/a"));
    OllamaHealthIndicator nul = new OllamaHealthIndicator(url("/a"), null, "p:1", "c:1", "k:1");
    assertThat(nul.health().getStatus()).isEqualTo(Status.UP);
  }

  @Test
  void health_missingModel_down() {
    tags("/a", "planner:1b");
    tags("/b", "other:1");
    OllamaHealthIndicator ind =
        new OllamaHealthIndicator(url("/a"), url("/b"), "planner:1b", "coder:2b", "critic:3b");
    Health h = ind.health();
    assertThat(h.getStatus()).isEqualTo(Status.DOWN);
    assertThat(h.getDetails())
        .containsEntry(url("/a"), "missing models [coder:2b]")
        .containsEntry(url("/b"), "missing models [critic:3b]");
  }

  @Test
  void check_latestNormalisation() {
    tags("/a", "llama3:latest", "mistral");
    OllamaHealthIndicator ind = new OllamaHealthIndicator(url("/a"), "", "x", "y", "z");
    assertThat(ind.check(url("/a"), new LinkedHashSet<>(List.of("llama3", "mistral:latest"))))
        .isEqualTo("ok");
    assertThat(ind.check(url("/a"), Set.of("mistral:7b"))).isEqualTo("missing models [mistral:7b]");
  }

  @Test
  void withTag() {
    assertThat(OllamaHealthIndicator.withTag("a")).isEqualTo("a:latest");
    assertThat(OllamaHealthIndicator.withTag("a:1b")).isEqualTo("a:1b");
  }

  @Test
  void check_non200() {
    routes.put("/a/api/tags", new Object[] {500, "boom"});
    OllamaHealthIndicator ind = new OllamaHealthIndicator(url("/a"), "", "x", "y", "z");
    assertThat(ind.check(url("/a"), Set.of("x"))).isEqualTo("HTTP 500");
    assertThat(ind.health().getStatus()).isEqualTo(Status.DOWN);
  }

  @Test
  void check_badJson_unreachableWithReason() {
    routes.put("/a/api/tags", new Object[] {200, "not json"});
    OllamaHealthIndicator ind = new OllamaHealthIndicator(url("/a"), "", "x", "y", "z");
    assertThat(ind.check(url("/a"), Set.of("x"))).startsWith("unreachable (");
  }

  @Test
  void check_closedPort_unreachable() throws IOException {
    String dead = "http://127.0.0.1:" + closedPort();
    OllamaHealthIndicator ind = new OllamaHealthIndicator(dead, "", "x", "y", "z");
    assertThat(ind.check(dead, Set.of("x"))).startsWith("unreachable (");
    Health h = ind.health();
    assertThat(h.getStatus()).isEqualTo(Status.DOWN);
    assertThat((String) h.getDetails().get(dead)).startsWith("unreachable (");
  }

  @Test
  void check_interrupted() {
    tags("/a", "x");
    OllamaHealthIndicator ind = new OllamaHealthIndicator(url("/a"), "", "x", "x", "x");
    Thread.currentThread().interrupt();
    try {
      assertThat(ind.check(url("/a"), Set.of("x"))).isEqualTo("unreachable (interrupted)");
      assertThat(Thread.currentThread().isInterrupted()).isTrue();
    } finally {
      Thread.interrupted();
    }
  }

  @Test
  void checkAtStartup_okAndNotReady_doesNotThrow() throws IOException {
    tags("/a", "p", "c");
    String dead = "http://127.0.0.1:" + closedPort();
    OllamaHealthIndicator ind = new OllamaHealthIndicator(url("/a"), dead, "p", "c", "k");
    ind.checkAtStartup();
    assertThat(ind.health().getDetails()).containsEntry(url("/a"), "ok").containsKey(dead);
  }

  @Test
  void checkAtStartup_logsOkAtInfoAndAProblemAtWarn() throws IOException {
    tags("/a", "p", "c");
    String dead = "http://127.0.0.1:" + closedPort();
    OllamaHealthIndicator ind = new OllamaHealthIndicator(url("/a"), dead, "p", "c", "k");
    Logger logger = (Logger) LoggerFactory.getLogger(OllamaHealthIndicator.class);
    Level before = logger.getLevel();
    ListAppender<ILoggingEvent> appender = new ListAppender<>();
    appender.start();
    logger.setLevel(Level.INFO);
    logger.addAppender(appender);
    try {
      ind.checkAtStartup();
    } finally {
      logger.detachAppender(appender);
      logger.setLevel(before);
    }
    assertThat(appender.list).hasSize(2);
    assertThat(appender.list)
        .filteredOn(e -> e.getLevel() == Level.INFO)
        .extracting(ILoggingEvent::getFormattedMessage)
        .singleElement()
        .asString()
        .startsWith("Ollama " + url("/a") + " OK");
    assertThat(appender.list)
        .filteredOn(e -> e.getLevel() == Level.WARN)
        .extracting(ILoggingEvent::getFormattedMessage)
        .singleElement()
        .asString()
        .startsWith("Ollama " + dead + " not ready: ");
  }
}

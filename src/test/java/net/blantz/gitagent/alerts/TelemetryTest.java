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
package net.blantz.gitagent.alerts;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class TelemetryTest {

  private HttpServer server;
  private Telemetry telemetry;
  private final AtomicReference<String> answer = new AtomicReference<>("{}");
  private final AtomicReference<Integer> status = new AtomicReference<>(200);
  private final List<String> queries = new ArrayList<>();

  @BeforeEach
  void start() throws IOException {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/",
        ex -> {
          queries.add(ex.getRequestURI().getRawQuery());
          final byte[] body = answer.get().getBytes(StandardCharsets.UTF_8);
          ex.sendResponseHeaders(status.get(), body.length);
          ex.getResponseBody().write(body);
          ex.close();
        });
    server.start();
    final String url = "http://127.0.0.1:" + server.getAddress().getPort();
    telemetry = new Telemetry(url + "/", url);
  }

  @AfterEach
  void stop() {
    server.stop(0);
  }

  @Test
  void logsOldestFirstFoldedMaskedAndCut() throws IOException {
    final String longLine = "x".repeat(600);
    answer.set(
        """
        {"data":{"result":[
          {"values":[["3000000000","same"],["2000000000","same"],["1000000000","first Bearer abcdefgh123"]]},
          {"values":[["4000000000","password=hunter22secret"],["5000000000","%s"],["6000000000","last"],["7000000000","last"]]}
        ]}}
        """
            .formatted(longLine));
    final List<String> lines =
        telemetry.logs(
            "{service=\"ai-router\"}", Instant.ofEpochSecond(0), Instant.ofEpochSecond(9), 50);
    assertThat(lines).hasSize(5);
    assertThat(lines.get(0)).endsWith("  first Bearer ***");
    assertThat(lines.get(1)).endsWith("  same  (×2)");
    assertThat(lines.get(2)).endsWith("  password=***");
    assertThat(lines.get(3)).hasSize(10 + Telemetry.MAX_LINE + 2).endsWith(" …");
    assertThat(lines.get(4)).endsWith("  last  (×2)");
    assertThat(queries.getFirst())
        .contains("direction=backward", "limit=50", "start=0000000000", "end=9000000000")
        .contains("query=%7Bservice%3D%22ai-router%22%7D");
  }

  @Test
  void aLineOfExactlyTheMaximumIsKeptWhole() {
    final String whole = "y".repeat(Telemetry.MAX_LINE);
    assertThat(Telemetry.clean(whole)).isEqualTo(whole);
    assertThat(Telemetry.clean(whole + "z")).isEqualTo(whole + " …");
  }

  @Test
  void aValueOfAQuadrillionIsNoLongerWrittenInFull() {
    assertThat(Telemetry.number("999999999999999")).isEqualTo("999999999999999");
    assertThat(Telemetry.number("1000000000000000")).isEqualTo("1.00e+15");
  }

  @Test
  void distinctLinesCarryNoRepeatCount() throws IOException {
    answer.set(
        """
        {"data":{"result":[{"values":[["1000000000","a"],["2000000000","b"],["3000000000","c"]]}]}}
        """);
    assertThat(telemetry.logs("{x=\"y\"}", Instant.EPOCH, Instant.ofEpochSecond(9), 5))
        .hasSize(3)
        .allSatisfy(line -> assertThat(line).doesNotContain("×"));
  }

  @Test
  void seriesAsText() throws IOException {
    answer.set(
        """
        {"data":{"result":[
          {"metric":{"job":"spock"},"values":[[1,"1"],[2,"0.98712345"],[3,"NaN"],[4,"text"]]}
        ]}}
        """);
    final String text =
        telemetry.series(
            "up", Instant.ofEpochSecond(0), Instant.ofEpochSecond(3600), Duration.ofMinutes(5));
    assertThat(text).isEqualTo("{job=spock}: 1 0.987 NaN text");
    assertThat(queries.getFirst()).contains("query=up", "start=0", "end=3600", "step=300");
    answer.set("{\"data\":{\"result\":[]}}");
    assertThat(telemetry.series("up", Instant.EPOCH, Instant.EPOCH, Duration.ofMinutes(1)))
        .isEqualTo("(no data)");
    assertThat(Telemetry.number("1e20")).isEqualTo("1.00e+20");
  }

  @Test
  void aFailedReadIsAnIoException() {
    status.set(500);
    assertThatThrownBy(() -> telemetry.logs("{x=\"y\"}", Instant.EPOCH, Instant.EPOCH, 1))
        .isInstanceOf(IOException.class)
        .hasMessage("HTTP 500 from /loki/api/v1/query_range");
  }

  @Test
  void anInterruptedReadIsAnIoException() {
    Thread.currentThread().interrupt();
    try {
      assertThatThrownBy(
              () -> telemetry.series("up", Instant.EPOCH, Instant.EPOCH, Duration.ofMinutes(1)))
          .isInstanceOf(IOException.class);
      assertThat(Thread.currentThread().isInterrupted()).isTrue();
    } finally {
      Thread.interrupted();
    }
  }
}

package com.lantz.gitagent.forgejo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Edge cases of {@link ForgejoClient} against a local stub server. */
class ForgejoClientPitTest {

  private HttpServer server;
  private final Map<String, String[]> answers = new ConcurrentHashMap<>();
  private ForgejoClient client;

  @BeforeEach
  void start() throws IOException {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/",
        exchange -> {
          exchange.getRequestBody().readAllBytes();
          String key = exchange.getRequestMethod() + " " + exchange.getRequestURI();
          String[] answer = answers.getOrDefault(key, new String[] {"404", "{\"message\":\"no\"}"});
          byte[] out = answer[1].getBytes(StandardCharsets.UTF_8);
          exchange.sendResponseHeaders(
              Integer.parseInt(answer[0]), out.length == 0 ? -1 : out.length);
          if (out.length > 0) {
            exchange.getResponseBody().write(out);
          }
          exchange.close();
        });
    server.start();
    client =
        new ForgejoClient(
            "http://127.0.0.1:" + server.getAddress().getPort() + "/",
            () -> "tok",
            "ai",
            "git-agent");
  }

  @AfterEach
  void stop() {
    server.stop(0);
  }

  private void answer(String request, int status, String json) {
    answers.put(request, new String[] {Integer.toString(status), json});
  }

  @Test
  void anErrorOfExactly300CharactersIsKeptWhole() {
    answer("POST /api/v1/repos/ai/spock/issues/7/comments", 500, "y".repeat(300));
    assertThatThrownBy(() -> client.comment("spock", 7, "x"))
        .hasMessageEndingWith(": " + "y".repeat(300));
  }

  @Test
  void deletingAnAppsBranchThatIsGoneIsFalseAndOtherFailuresThrow() {
    assertThat(client.deleteBranch("vet-api", "gone")).isFalse();
    answer("DELETE /api/v1/repos/git-agent/spock/branches/b", 500, "{}");
    assertThatThrownBy(() -> client.deleteForkBranch("spock", "b"))
        .isInstanceOf(ForgejoException.class)
        .hasMessageContaining("500");
  }

  @Test
  void aPullWithoutABodyHasAnEmptyOne() {
    answer(
        "GET /api/v1/repos/ai/spock/pulls?state=open&limit=50",
        200,
        """
        [{"number": 8, "title": "fix", "body": null, "html_url": "u8",
          "user": {"login": "git-agent"},
          "head": {"ref": "b", "sha": "abc"}, "base": {"ref": "master"}, "labels": []}]
        """);
    assertThat(client.openPulls("spock")).singleElement().extracting("body").isEqualTo("");
  }

  @Test
  void anInterruptedCallFailsAndKeepsTheInterrupt() {
    Thread.currentThread().interrupt();
    try {
      assertThatThrownBy(() -> client.comment("spock", 7, "x"))
          .isInstanceOf(ForgejoException.class)
          .hasMessageEndingWith(": interrupted");
    } finally {
      assertThat(Thread.interrupted()).isTrue();
    }
  }
}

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
package net.blantz.gitagent.forgejo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ForgejoClientTest {

  /** One request the stub server saw. */
  record Seen(String method, String path, String auth, String body) {}

  private HttpServer server;
  private final List<Seen> seen = new CopyOnWriteArrayList<>();
  private final Map<String, String[]> answers = new ConcurrentHashMap<>();
  private ForgejoClient client;

  @BeforeEach
  void start() throws IOException {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/",
        exchange -> {
          String body =
              new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
          String key = exchange.getRequestMethod() + " " + exchange.getRequestURI();
          seen.add(
              new Seen(
                  exchange.getRequestMethod(),
                  exchange.getRequestURI().toString(),
                  exchange.getRequestHeaders().getFirst("Authorization"),
                  body));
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
  void openIssuesWithALabel() {
    answer(
        "GET /api/v1/repos/ai/spock/issues?state=open&type=issues&labels=git-agent&limit=50",
        200,
        """
        [{"number": 7, "title": "Fix the null", "body": "### Tool\\n\\nfix_issue",
          "html_url": "https://f/ai/spock/issues/7",
          "labels": [{"name": "git-agent"}, {"name": "in-progress"}]},
         {"number": 3, "title": "Older", "body": null, "html_url": "u", "labels": []}]
        """);

    List<ForgejoClient.Issue> issues = client.openIssues("spock", "git-agent");

    assertThat(issues).hasSize(2);
    assertThat(issues.get(0))
        .isEqualTo(
            new ForgejoClient.Issue(
                "spock",
                7,
                "Fix the null",
                "### Tool\n\nfix_issue",
                List.of("git-agent", "in-progress"),
                "https://f/ai/spock/issues/7"));
    assertThat(issues.get(1).body()).isEmpty();
    assertThat(issues.get(0).has("in-progress")).isTrue();
    assertThat(issues.get(1).has("in-progress")).isFalse();
    assertThat(seen.get(0).auth()).isEqualTo("token tok");
  }

  @Test
  void aRepoAndAPullRequestBetweenItsOwnBranches() {
    answer("POST /api/v1/orgs/ai/repos", 201, "{\"html_url\": \"https://f/ai/vet-api\"}");
    answer(
        "POST /api/v1/repos/ai/vet-api/pulls",
        201,
        "{\"number\": 1, \"html_url\": \"https://f/ai/vet-api/pulls/1\"}");

    assertThat(client.createRepo("vet-api", "From a request", "master"))
        .isEqualTo("https://f/ai/vet-api");
    assertThat(client.createPullInRepo("vet-api", "create-app", "main", "t", "b"))
        .isEqualTo(new ForgejoClient.Pull(1, "https://f/ai/vet-api/pulls/1"));

    assertThat(seen.get(0).body())
        .contains("\"name\":\"vet-api\"")
        .contains("\"private\":true")
        .contains("\"default_branch\":\"master\"")
        .contains("\"auto_init\":false");
    assertThat(seen.get(1).body())
        .contains("\"head\":\"create-app\"")
        .contains("\"base\":\"main\"");
  }

  @Test
  void anIssuesStateAndEditingItsText() {
    answer(
        "GET /api/v1/repos/ai/spock/issues/12",
        200,
        "{\"number\": 12, \"state\": \"open\", \"labels\": [{\"name\": \"pr-open\"}]}");
    answer("GET /api/v1/repos/ai/spock/issues/13", 200, "{\"number\": 13, \"state\": \"closed\"}");
    answer("PATCH /api/v1/repos/ai/spock/issues/12", 201, "{}");

    assertThat(client.issueState("spock", 12))
        .isEqualTo(new ForgejoClient.IssueState(true, List.of("pr-open")));
    assertThat(client.issueState("spock", 13).open()).isFalse();
    client.editIssueBody("spock", 12, "new text");

    assertThat(seen.get(2).method()).isEqualTo("PATCH");
    assertThat(seen.get(2).body()).isEqualTo("{\"body\":\"new text\"}");
  }

  @Test
  void createIssueThenItsLabelsByName() {
    answer(
        "POST /api/v1/repos/ai/spock/issues",
        201,
        "{\"number\": 12, \"title\": \"t\", \"body\": \"b\", \"html_url\": \"u12\", \"labels\": []}");
    answer("PUT /api/v1/repos/ai/spock/issues/12/labels", 200, "[]");

    ForgejoClient.Issue issue = client.createIssue("spock", "t", "b", List.of("git-agent"));

    assertThat(issue.number()).isEqualTo(12);
    assertThat(issue.url()).isEqualTo("u12");
    assertThat(issue.labels()).containsExactly("git-agent");
    // Creating an issue takes label ids, so the names are set afterwards.
    assertThat(seen.get(0).body()).isEqualTo("{\"title\":\"t\",\"body\":\"b\"}");
    assertThat(seen.get(1).path()).isEqualTo("/api/v1/repos/ai/spock/issues/12/labels");
    assertThat(seen.get(1).body()).isEqualTo("{\"labels\":[\"git-agent\"]}");
    assertThat(client.createIssue("spock", "t", "b", List.of()).labels()).isEmpty();
    assertThat(seen).hasSize(3);
  }

  @Test
  void labelsAndComments() {
    answer("PUT /api/v1/repos/ai/spock/issues/7/labels", 200, "[]");
    answer("POST /api/v1/repos/ai/spock/issues/7/comments", 201, "{\"id\": 1}");

    client.setLabels("spock", 7, List.of("git-agent", "pr-open"));
    client.comment("spock", 7, "Working on it");

    assertThat(seen.get(0).body()).isEqualTo("{\"labels\":[\"git-agent\",\"pr-open\"]}");
    assertThat(seen.get(1).body()).isEqualTo("{\"body\":\"Working on it\"}");
  }

  @Test
  void createPullFromTheFork() {
    answer(
        "POST /api/v1/repos/ai/spock/pulls",
        201,
        "{\"number\": 4, \"html_url\": \"https://f/ai/spock/pulls/4\"}");

    ForgejoClient.Pull pull =
        client.createPull("spock", "git-agent/fix-issue/master/1", "master", "Title", "Body");

    assertThat(pull).isEqualTo(new ForgejoClient.Pull(4, "https://f/ai/spock/pulls/4"));
    assertThat(seen.get(0).body())
        .contains("\"head\":\"git-agent:git-agent/fix-issue/master/1\"")
        .contains("\"base\":\"master\"")
        .contains("\"title\":\"Title\"");
  }

  @Test
  void requestAReview() {
    answer("POST /api/v1/repos/ai/spock/pulls/4/requested_reviewers", 201, "[]");

    client.requestReview("spock", 4, List.of("brian"));
    client.requestReview("spock", 4, List.of());

    assertThat(seen).hasSize(1);
    assertThat(seen.get(0).body()).isEqualTo("{\"reviewers\":[\"brian\"]}");
  }

  @Test
  void gitAgentsOpenPulls() {
    answer(
        "GET /api/v1/repos/ai/spock/pulls?state=open&limit=50",
        200,
        """
        [{"number": 8, "title": "fix", "body": "report", "html_url": "u8",
          "user": {"login": "git-agent"},
          "head": {"ref": "git-agent/fix-issue/master/1", "sha": "abc"},
          "base": {"ref": "master"}, "labels": [{"name": "git-agent"}]},
         {"number": 9, "title": "mine", "body": null, "html_url": "u9",
          "user": {"login": "brian"},
          "head": {"ref": "brian-patch", "sha": "def"}, "base": {"ref": "master"}, "labels": []}]
        """);

    assertThat(client.openPulls("spock"))
        .containsExactly(
            new ForgejoClient.PullInfo(
                "spock",
                8,
                "fix",
                "report",
                "git-agent/fix-issue/master/1",
                "abc",
                "master",
                List.of("git-agent"),
                "u8"));
  }

  @Test
  void closedPullsBranchesAndTheirCleanup() {
    answer(
        "GET /api/v1/repos/ai/spock/pulls?state=closed&limit=20",
        200,
        """
        [{"number": 8, "user": {"login": "git-agent"}, "head": {"ref": "refs/pull/8/head"}},
         {"number": 7, "user": {"login": "git-agent"}, "head": {"ref": "git-agent/doc/master/2"}},
         {"number": 6, "user": {"login": "brian"}, "head": {"ref": "brian-patch"}}]
        """);
    answer("DELETE /api/v1/repos/git-agent/spock/branches/git-agent%2Fdoc%2Fmaster%2F2", 204, "");

    assertThat(client.closedPullBranches("spock")).containsExactly("git-agent/doc/master/2");
    assertThat(client.deleteForkBranch("spock", "git-agent/doc/master/2")).isTrue();
    // Gone already: nothing to delete.
    assertThat(client.deleteForkBranch("spock", "git-agent/gone")).isFalse();
    // An app's branch is in the organization's repo itself.
    answer("DELETE /api/v1/repos/ai/vet-api/branches/git-agent%2Fenhance%2F3", 204, "");
    assertThat(client.deleteBranch("vet-api", "git-agent/enhance/3")).isTrue();
  }

  @Test
  void theOrganizationsReposPageByPageAndClosingAnIssue() {
    StringBuilder full = new StringBuilder("[");
    for (int i = 0; i < ForgejoClient.PAGE; i++) {
      full.append(i == 0 ? "" : ",").append("{\"name\": \"r").append(i).append("\"}");
    }
    answer("GET /api/v1/orgs/ai/repos?limit=50&page=1", 200, full.append(']').toString());
    answer("GET /api/v1/orgs/ai/repos?limit=50&page=2", 200, "[{\"name\": \"last\"}]");
    answer("PATCH /api/v1/repos/ai/app-requests/issues/3", 201, "{\"number\": 3}");

    List<String> repos = client.orgRepos();
    client.closeIssue("app-requests", 3);

    assertThat(repos).hasSize(ForgejoClient.PAGE + 1).startsWith("r0").endsWith("last");
    assertThat(seen.get(2).body()).isEqualTo("{\"state\":\"closed\"}");
  }

  @Test
  void aCommitsChecks() {
    answer(
        "GET /api/v1/repos/ai/spock/commits/abc/status",
        200,
        """
        {"state": "failure", "statuses": [
          {"context": "check / check (pull_request)", "status": "failure",
           "target_url": "/ai/spock/actions/runs/9/jobs/0", "description": "Failing after 3m"}]}
        """);
    answer(
        "GET /api/v1/repos/ai/spock/commits/def/status",
        200,
        "{\"state\": \"\", \"statuses\": null}");

    assertThat(client.checks("spock", "abc")).isEqualTo("failure");
    assertThat(client.checks("spock", "def")).isEmpty();
  }

  @Test
  void reviewsTheirCommentsAndIssueComments() {
    answer(
        "GET /api/v1/repos/ai/spock/pulls/8/reviews",
        200,
        """
        [{"id": 2, "state": "REQUEST_REVIEW", "body": "", "user": {"login": "brian"},
          "dismissed": false},
         {"id": 3, "state": "REQUEST_CHANGES", "body": "Shorter, please",
          "user": {"login": "brian"}, "dismissed": false}]
        """);
    answer(
        "GET /api/v1/repos/ai/spock/pulls/8/reviews/3/comments",
        200,
        """
        [{"path": "src/A.java", "position": 12, "body": "Too long"},
         {"path": "src/B.java", "position": 0, "original_position": 4, "body": "Why?"}]
        """);
    answer(
        "GET /api/v1/repos/ai/spock/issues/8/comments?limit=100",
        200,
        "[{\"id\": 140, \"user\": {\"login\": \"brian\"}, \"body\": \"/git-agent rename it\"}]");

    assertThat(client.reviews("spock", 8))
        .containsExactly(
            new ForgejoClient.Review(2, "REQUEST_REVIEW", "", "brian", false),
            new ForgejoClient.Review(3, "REQUEST_CHANGES", "Shorter, please", "brian", false));
    assertThat(client.reviewComments("spock", 8, 3))
        .containsExactly(
            new ForgejoClient.LineComment("src/A.java", 12, "Too long"),
            new ForgejoClient.LineComment("src/B.java", 4, "Why?"));
    assertThat(client.comments("spock", 8))
        .containsExactly(new ForgejoClient.Comment(140, "brian", "/git-agent rename it"));
  }

  @Test
  void closeAPull() {
    answer("PATCH /api/v1/repos/ai/spock/pulls/8", 201, "{\"number\": 8}");

    client.closePull("spock", 8);

    assertThat(seen.get(0).body()).isEqualTo("{\"state\":\"closed\"}");
  }

  @Test
  void failuresSayWhatFailed() {
    answer("POST /api/v1/repos/ai/spock/issues/7/comments", 403, "{\"message\": \"forbidden\"}");

    assertThatThrownBy(() -> client.comment("spock", 7, "x"))
        .isInstanceOf(ForgejoException.class)
        .hasMessageContaining("POST /repos/ai/spock/issues/7/comments")
        .hasMessageContaining("403")
        .hasMessageContaining("forbidden")
        .extracting(e -> ((ForgejoException) e).status())
        .isEqualTo(403);
    assertThatThrownBy(() -> client.openIssues("gone", "git-agent"))
        .isInstanceOf(ForgejoException.class)
        .hasMessageContaining("404");
  }

  @Test
  void anEmptyAnswerAndALongError() {
    answer("PUT /api/v1/repos/ai/spock/issues/7/labels", 204, "");
    answer("POST /api/v1/repos/ai/spock/issues/7/comments", 500, "x".repeat(400));

    client.setLabels("spock", 7, List.of());

    assertThatThrownBy(() -> client.comment("spock", 7, "x"))
        .hasMessageEndingWith("x".repeat(300) + "…");
  }

  @Test
  void unreachableServer() {
    ForgejoClient down = new ForgejoClient("http://127.0.0.1:1", () -> "tok", "ai", "git-agent");

    assertThatThrownBy(() -> down.openIssues("spock", "git-agent"))
        .isInstanceOf(ForgejoException.class)
        .hasMessageContaining("GET /repos/ai/spock/issues")
        .extracting(e -> ((ForgejoException) e).status())
        .isEqualTo(0);
  }

  @Test
  void noTokenNoCall() {
    ForgejoClient none = new ForgejoClient("http://127.0.0.1:1", () -> "", "ai", "git-agent");

    assertThat(none.configured()).isFalse();
    assertThat(client.configured()).isTrue();
    assertThatThrownBy(() -> none.comment("spock", 1, "x"))
        .isInstanceOf(ForgejoException.class)
        .hasMessageContaining("no Forgejo token");
    assertThat(seen).isEmpty();
  }

  @Test
  void tokenFromAFile(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws IOException {
    java.nio.file.Path file = dir.resolve("token");
    java.nio.file.Files.writeString(file, " secret\n");

    assertThat(ForgejoClient.tokenFile(file.toString()).get()).isEqualTo("secret");
    assertThat(ForgejoClient.tokenFile(dir.resolve("missing").toString()).get()).isEmpty();
    assertThat(ForgejoClient.tokenFile("").get()).isEmpty();
    assertThat(ForgejoClient.tokenFile(null).get()).isEmpty();
    assertThat(ForgejoClient.tokenFile("~/").get()).isEmpty();
  }
}

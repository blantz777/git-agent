package com.lantz.gitagent.forgejo;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * The few Forgejo API calls git-agent's pull-request flow needs, as git-agent's own user: the
 * issues that are its queue, their labels and comments, and the pull requests it opens from its
 * fork ({@code <fork owner>/<repo>}) into the organization's repo ({@code <org>/<repo>}).
 */
public class ForgejoClient {

  private static final ObjectMapper JSON = new ObjectMapper();
  private static final Duration TIMEOUT = Duration.ofSeconds(30);

  /**
   * An issue (or a pull request, which Forgejo lists as an issue too).
   *
   * @param repo the repo's name in the organization
   * @param number its number
   * @param title its title
   * @param body its text, or {@code ""}
   * @param labels its label names
   * @param url its page
   */
  public record Issue(
      String repo, int number, String title, String body, List<String> labels, String url) {

    /**
     * Whether it has a label.
     *
     * @param label the label name
     * @return whether it has it
     */
    public boolean has(String label) {
      return labels.contains(label);
    }
  }

  /**
   * A pull request git-agent opened.
   *
   * @param number its number
   * @param url its page
   */
  public record Pull(int number, String url) {}

  private final String api;
  private final Supplier<String> token;
  private final String org;
  private final String forkOwner;
  private final HttpClient http;

  /**
   * Creates the client.
   *
   * @param url Forgejo's base URL, such as {@code http://synology.blantz.net:3000}
   * @param token git-agent's API token, read when a call is made ({@code ""} for none)
   * @param org the organization that owns the repos
   * @param forkOwner the user that owns git-agent's forks
   */
  public ForgejoClient(String url, Supplier<String> token, String org, String forkOwner) {
    this.api = url.replaceAll("/+$", "") + "/api/v1";
    this.token = token;
    this.org = org;
    this.forkOwner = forkOwner;
    this.http = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();
  }

  /**
   * A token read from a file each time it's needed, so a token added or replaced later is used
   * without a restart.
   *
   * @param path the file ({@code ~/} is the home folder), or blank
   * @return the token, or {@code ""} when there is no file
   */
  public static Supplier<String> tokenFile(String path) {
    return () -> {
      if (path == null || path.isBlank()) {
        return "";
      }
      Path file = Path.of(path.replaceFirst("^~/", System.getProperty("user.home") + "/"));
      try {
        return Files.isRegularFile(file) ? Files.readString(file).strip() : "";
      } catch (IOException e) {
        return "";
      }
    };
  }

  /**
   * Whether there is a token to call with.
   *
   * @return whether calls can be made
   */
  public boolean configured() {
    return !token.get().isBlank();
  }

  /**
   * The open issues of a repo that have a label, newest first as Forgejo lists them.
   *
   * @param repo the repo's name in the organization
   * @param label the label
   * @return the issues (pull requests left out)
   */
  public List<Issue> openIssues(String repo, String label) {
    JsonNode list =
        call(
            "GET",
            repoPath(repo)
                + "/issues?state=open&type=issues&labels="
                + URLEncoder.encode(label, StandardCharsets.UTF_8)
                + "&limit=50",
            null);
    List<Issue> issues = new ArrayList<>();
    list.forEach(node -> issues.add(issue(repo, node)));
    return issues;
  }

  /**
   * Files an issue, then gives it its labels (Forgejo takes label names only when setting them on
   * an existing issue; creating one wants their ids).
   *
   * @param repo the repo's name in the organization
   * @param title the title
   * @param body the text
   * @param labels label names
   * @return the new issue, with its labels
   */
  public Issue createIssue(String repo, String title, String body, List<String> labels) {
    ObjectNode request = JSON.createObjectNode().put("title", title).put("body", body);
    Issue created = issue(repo, call("POST", repoPath(repo) + "/issues", request));
    if (labels.isEmpty()) {
      return created;
    }
    setLabels(repo, created.number(), labels);
    return new Issue(
        repo,
        created.number(),
        created.title(),
        created.body(),
        List.copyOf(labels),
        created.url());
  }

  /**
   * Replaces an issue's labels.
   *
   * @param repo the repo's name in the organization
   * @param number the issue
   * @param labels the label names it should have
   */
  public void setLabels(String repo, int number, List<String> labels) {
    ObjectNode request = JSON.createObjectNode();
    labels.forEach(request.putArray("labels")::add);
    call("PUT", repoPath(repo) + "/issues/" + number + "/labels", request);
  }

  /**
   * Comments on an issue or pull request.
   *
   * @param repo the repo's name in the organization
   * @param number the issue
   * @param body the comment (Markdown)
   */
  public void comment(String repo, int number, String body) {
    call(
        "POST",
        repoPath(repo) + "/issues/" + number + "/comments",
        JSON.createObjectNode().put("body", body));
  }

  /**
   * Opens a pull request from a branch of git-agent's fork into the organization's repo.
   *
   * @param repo the repo's name
   * @param branch the branch in the fork
   * @param base the branch to merge into
   * @param title the title
   * @param body the description (Markdown)
   * @return the pull request
   */
  public Pull createPull(String repo, String branch, String base, String title, String body) {
    ObjectNode request =
        JSON.createObjectNode()
            .put("head", forkOwner + ":" + branch)
            .put("base", base)
            .put("title", title)
            .put("body", body);
    JsonNode pull = call("POST", repoPath(repo) + "/pulls", request);
    return new Pull(pull.path("number").asInt(), pull.path("html_url").asText());
  }

  /**
   * Asks people to review a pull request, so it waits on their approval in Forgejo.
   *
   * @param repo the repo's name in the organization
   * @param number the pull request
   * @param reviewers user names; none makes no call
   */
  public void requestReview(String repo, int number, List<String> reviewers) {
    if (reviewers.isEmpty()) {
      return;
    }
    ObjectNode request = JSON.createObjectNode();
    reviewers.forEach(request.putArray("reviewers")::add);
    call("POST", repoPath(repo) + "/pulls/" + number + "/requested_reviewers", request);
  }

  private String repoPath(String repo) {
    return "/repos/" + org + "/" + repo;
  }

  private static Issue issue(String repo, JsonNode node) {
    List<String> labels = new ArrayList<>();
    node.path("labels").forEach(label -> labels.add(label.path("name").asText()));
    return new Issue(
        repo,
        node.path("number").asInt(),
        node.path("title").asText(),
        node.path("body").isTextual() ? node.path("body").asText() : "",
        List.copyOf(labels),
        node.path("html_url").asText());
  }

  private JsonNode call(String method, String path, JsonNode body) {
    String what = method + " " + path.replaceFirst("\\?.*", "");
    String key = token.get();
    if (key.isBlank()) {
      throw new ForgejoException(what + ": no Forgejo token", 0, null);
    }
    HttpRequest request =
        HttpRequest.newBuilder(URI.create(api + path))
            .timeout(TIMEOUT)
            .header("Authorization", "token " + key)
            .header("Content-Type", "application/json")
            .header("Accept", "application/json")
            .method(
                method,
                body == null
                    ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofString(body.toString()))
            .build();
    HttpResponse<String> response;
    try {
      response = http.send(request, HttpResponse.BodyHandlers.ofString());
    } catch (IOException e) {
      throw new ForgejoException(what + ": " + e, 0, e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new ForgejoException(what + ": interrupted", 0, e);
    }
    if (response.statusCode() / 100 != 2) {
      throw new ForgejoException(
          what + " → " + response.statusCode() + ": " + abbreviated(response.body()),
          response.statusCode(),
          null);
    }
    try {
      return response.body().isBlank() ? JSON.createObjectNode() : JSON.readTree(response.body());
    } catch (IOException e) {
      throw new ForgejoException(what + ": unreadable answer", response.statusCode(), e);
    }
  }

  private static String abbreviated(String text) {
    String flat = text.replaceAll("\\s+", " ").strip();
    return flat.length() > 300 ? flat.substring(0, 300) + "…" : flat;
  }
}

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
import org.jspecify.annotations.Nullable;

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
   * @param author who opened it, or {@code ""} when not known
   */
  public record Issue(
      String repo,
      int number,
      String title,
      String body,
      List<String> labels,
      String url,
      String author) {

    /**
     * An issue whose author isn't known.
     *
     * @param repo the repo's name in the organization
     * @param number the issue number
     * @param title its title
     * @param body its text
     * @param labels its label names
     * @param url its web page
     */
    public Issue(
        String repo, int number, String title, String body, List<String> labels, String url) {
      this(repo, number, title, body, labels, url, "");
    }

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

  /**
   * An open pull request git-agent opened.
   *
   * @param repo the repo's name in the organization
   * @param number its number
   * @param title its title
   * @param body its description, or {@code ""}
   * @param branch the branch in git-agent's fork
   * @param sha the branch's newest commit
   * @param base the branch it merges into
   * @param labels its label names
   * @param url its page
   */
  public record PullInfo(
      String repo,
      int number,
      String title,
      String body,
      String branch,
      String sha,
      String base,
      List<String> labels,
      String url) {}

  /**
   * A submitted review.
   *
   * @param id its id
   * @param state {@code APPROVED}, {@code REQUEST_CHANGES}, {@code COMMENT}, {@code REQUEST_REVIEW}
   * @param body its overall text
   * @param author who wrote it
   * @param dismissed whether it was dismissed
   */
  public record Review(long id, String state, String body, String author, boolean dismissed) {}

  /**
   * A review's comment on a line.
   *
   * @param path the file
   * @param line the line it's on
   * @param body the comment
   */
  public record LineComment(String path, int line, String body) {}

  /**
   * A comment on an issue or pull request.
   *
   * @param id its id
   * @param author who wrote it
   * @param body its text
   */
  public record Comment(long id, String author, String body) {}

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
        created.url(),
        created.author());
  }

  /**
   * Whether an issue is open, and its labels.
   *
   * @param open whether it is open
   * @param labels its label names
   */
  public record IssueState(boolean open, List<String> labels) {}

  /**
   * An issue's state and labels.
   *
   * @param repo the repo's name in the organization
   * @param number the issue
   * @return its state
   */
  public IssueState issueState(String repo, int number) {
    JsonNode node = call("GET", repoPath(repo) + "/issues/" + number, null);
    List<String> labels = new ArrayList<>();
    node.path("labels").forEach(label -> labels.add(label.path("name").asText()));
    return new IssueState("open".equals(node.path("state").asText()), List.copyOf(labels));
  }

  /**
   * Replaces an issue's text.
   *
   * @param repo the repo's name in the organization
   * @param number the issue
   * @param body the new text
   */
  public void editIssueBody(String repo, int number, String body) {
    call("PATCH", repoPath(repo) + "/issues/" + number, JSON.createObjectNode().put("body", body));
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
   * Opens a pull request between two branches of the organization's own repo (an app's first
   * version into its {@code main}, git-agent#8).
   *
   * @param repo the repo's name in the organization
   * @param branch the branch with the change
   * @param base the branch to merge into
   * @param title the title
   * @param body the description (Markdown)
   * @return the pull request
   */
  public Pull createPullInRepo(String repo, String branch, String base, String title, String body) {
    ObjectNode request =
        JSON.createObjectNode()
            .put("head", branch)
            .put("base", base)
            .put("title", title)
            .put("body", body);
    JsonNode pull = call("POST", repoPath(repo) + "/pulls", request);
    return new Pull(pull.path("number").asInt(), pull.path("html_url").asText());
  }

  /**
   * Creates an empty private repo in the organization (git-agent's token needs {@code
   * write:organization}).
   *
   * @param name the repo's name
   * @param description its description
   * @param defaultBranch its default branch, the first one pushed
   * @return its page
   */
  public String createRepo(String name, String description, String defaultBranch) {
    ObjectNode request =
        JSON.createObjectNode()
            .put("name", name)
            .put("description", description)
            .put("private", true)
            .put("default_branch", defaultBranch)
            .put("auto_init", false);
    return call("POST", "/orgs/" + org + "/repos", request).path("html_url").asText();
  }

  /** The most repos asked for per page of {@link #orgRepos}. */
  static final int PAGE = 50;

  /**
   * The names of the organization's repos, every page.
   *
   * @return the names, as Forgejo lists them
   */
  public List<String> orgRepos() {
    List<String> names = new ArrayList<>();
    for (int page = 1; ; page++) {
      JsonNode list = call("GET", "/orgs/" + org + "/repos?limit=" + PAGE + "&page=" + page, null);
      list.forEach(r -> names.add(r.path("name").asText()));
      if (list.size() < PAGE) {
        return names;
      }
    }
  }

  /**
   * Closes an issue.
   *
   * @param repo the repo's name in the organization
   * @param number the issue
   */
  public void closeIssue(String repo, int number) {
    call(
        "PATCH",
        repoPath(repo) + "/issues/" + number,
        JSON.createObjectNode().put("state", "closed"));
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

  /**
   * Closes a pull request without merging it.
   *
   * @param repo the repo's name in the organization
   * @param number the pull request
   */
  public void closePull(String repo, int number) {
    call(
        "PATCH",
        repoPath(repo) + "/pulls/" + number,
        JSON.createObjectNode().put("state", "closed"));
  }

  /**
   * The open pull requests git-agent opened in a repo.
   *
   * @param repo the repo's name in the organization
   * @return the pull requests
   */
  public List<PullInfo> openPulls(String repo) {
    List<PullInfo> pulls = new ArrayList<>();
    call("GET", repoPath(repo) + "/pulls?state=open&limit=50", null)
        .forEach(
            p -> {
              if (forkOwner.equals(p.path("user").path("login").asText())) {
                List<String> labels = new ArrayList<>();
                p.path("labels").forEach(l -> labels.add(l.path("name").asText()));
                pulls.add(
                    new PullInfo(
                        repo,
                        p.path("number").asInt(),
                        p.path("title").asText(),
                        p.path("body").isTextual() ? p.path("body").asText() : "",
                        p.path("head").path("ref").asText(),
                        p.path("head").path("sha").asText(),
                        p.path("base").path("ref").asText(),
                        List.copyOf(labels),
                        p.path("html_url").asText()));
              }
            });
    return pulls;
  }

  /**
   * The fork branches of git-agent's recently closed or merged pull requests that still exist
   * (Forgejo shows a deleted branch as {@code refs/pull/N/head}).
   *
   * @param repo the repo's name in the organization
   * @return the branch names
   */
  public List<String> closedPullBranches(String repo) {
    return closedPulls(repo).stream().map(ClosedPull::branch).toList();
  }

  /**
   * A closed pull request of git-agent's.
   *
   * @param branch its fork branch
   * @param merged whether it was merged (else closed unmerged)
   */
  public record ClosedPull(String branch, boolean merged) {}

  /**
   * git-agent's most recently closed pull requests in a repo, with whether each was merged.
   *
   * @param repo the repo's name
   * @return their branches and outcomes, newest first
   */
  public List<ClosedPull> closedPulls(String repo) {
    List<ClosedPull> pulls = new ArrayList<>();
    call("GET", repoPath(repo) + "/pulls?state=closed&limit=20", null)
        .forEach(
            p -> {
              String ref = p.path("head").path("ref").asText();
              if (forkOwner.equals(p.path("user").path("login").asText())
                  && !ref.startsWith("refs/")) {
                pulls.add(new ClosedPull(ref, p.path("merged").asBoolean(false)));
              }
            });
    return pulls;
  }

  /**
   * Deletes a branch of git-agent's fork.
   *
   * @param repo the repo's name
   * @param branch the branch
   * @return whether it was deleted ({@code false} when it was already gone)
   */
  public boolean deleteForkBranch(String repo, String branch) {
    return deleteBranchOf(forkOwner, repo, branch);
  }

  /**
   * Deletes a branch of the organization's own repo (an app's pull request branch, git-agent#11).
   *
   * @param repo the repo's name in the organization
   * @param branch the branch
   * @return whether it was deleted ({@code false} when it was already gone)
   */
  public boolean deleteBranch(String repo, String branch) {
    return deleteBranchOf(org, repo, branch);
  }

  private boolean deleteBranchOf(String owner, String repo, String branch) {
    try {
      call(
          "DELETE",
          "/repos/"
              + owner
              + "/"
              + repo
              + "/branches/"
              + URLEncoder.encode(branch, StandardCharsets.UTF_8),
          null);
      return true;
    } catch (ForgejoException e) {
      if (e.status() == 404) {
        return false;
      }
      throw e;
    }
  }

  /**
   * The combined state of a commit's checks.
   *
   * @param repo the repo's name in the organization
   * @param sha the commit
   * @return {@code success}, {@code pending}, {@code failure}, {@code error}, or {@code ""} for
   *     none
   */
  public String checks(String repo, String sha) {
    return call("GET", repoPath(repo) + "/commits/" + sha + "/status", null).path("state").asText();
  }

  /**
   * A pull request's reviews, oldest first.
   *
   * @param repo the repo's name in the organization
   * @param number the pull request
   * @return the reviews
   */
  public List<Review> reviews(String repo, int number) {
    List<Review> reviews = new ArrayList<>();
    call("GET", repoPath(repo) + "/pulls/" + number + "/reviews", null)
        .forEach(
            r ->
                reviews.add(
                    new Review(
                        r.path("id").asLong(),
                        r.path("state").asText(),
                        r.path("body").asText(),
                        r.path("user").path("login").asText(),
                        r.path("dismissed").asBoolean())));
    return reviews;
  }

  /**
   * A review's comments on lines.
   *
   * @param repo the repo's name in the organization
   * @param number the pull request
   * @param review the review's id
   * @return the comments
   */
  public List<LineComment> reviewComments(String repo, int number, long review) {
    List<LineComment> comments = new ArrayList<>();
    call("GET", repoPath(repo) + "/pulls/" + number + "/reviews/" + review + "/comments", null)
        .forEach(
            c -> {
              int line = c.path("position").asInt();
              comments.add(
                  new LineComment(
                      c.path("path").asText(),
                      line > 0 ? line : c.path("original_position").asInt(),
                      c.path("body").asText()));
            });
    return comments;
  }

  /**
   * The comments on an issue or pull request, oldest first.
   *
   * @param repo the repo's name in the organization
   * @param number the issue or pull request
   * @return the comments
   */
  public List<Comment> comments(String repo, int number) {
    List<Comment> comments = new ArrayList<>();
    call("GET", repoPath(repo) + "/issues/" + number + "/comments?limit=100", null)
        .forEach(
            c ->
                comments.add(
                    new Comment(
                        c.path("id").asLong(),
                        c.path("user").path("login").asText(),
                        c.path("body").asText())));
    return comments;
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
        node.path("html_url").asText(),
        node.path("user").path("login").asText());
  }

  private JsonNode call(String method, String path, @Nullable JsonNode body) {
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

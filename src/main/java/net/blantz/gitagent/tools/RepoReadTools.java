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

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;
import net.blantz.gitagent.git.GitRef;
import net.blantz.gitagent.git.GitWorkspace;
import net.blantz.mcp.api.ToolDefinition;
import net.blantz.mcp.api.ToolParameter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Read-only repo access for clients such as Spock: {@code git_ls_tree} lists a branch's files, and
 * {@code git_cat_file} returns one file with its blob id. They read git-agent's bare cache (no
 * working clone) and answer with a JSON object in a text block — {@code {"error": "…"}} when the
 * ref is bad. Named after git's plumbing commands so that a chat prompt never matches them by
 * keyword.
 */
@Component
public class RepoReadTools {

  private static final Logger log = LoggerFactory.getLogger(RepoReadTools.class);
  private static final ObjectMapper JSON = new ObjectMapper();

  private final GitWorkspace workspace;

  /**
   * Creates the tools.
   *
   * @param workspace reads branches from the bare repo caches
   */
  public RepoReadTools(GitWorkspace workspace) {
    this.workspace = workspace;
  }

  /**
   * The tool definitions.
   *
   * @return {@code git_ls_tree} and {@code git_cat_file}
   */
  public List<ToolDefinition> definitions() {
    return List.of(
        ToolDefinition.of(
            "git_ls_tree",
            "Lists the files of a branch, optionally under a directory, as JSON "
                + "{repo, branch, path, files[], truncated}. With no ref, lists the repos git-agent "
                + "knows as {repos[]}. Read-only.",
            List.of(
                new ToolParameter(
                    "ref",
                    "repo:branch or repo:branch:directory, e.g. Ai-router:master:src; omit to list"
                        + " the repos")),
            prompt -> prompt.toLowerCase(Locale.ROOT).contains("git_ls_tree"),
            (args, key) ->
                text(
                    args.path("ref").asText().isBlank() ? repos() : answer(args, this::listFiles))),
        ToolDefinition.of(
            "git_cat_file",
            "Returns one file of a branch as JSON {repo, branch, path, blob, content}. The blob id "
                + "is the base to check against before applying a change. Read-only.",
            List.of(
                new ToolParameter(
                    "ref",
                    "repo:branch:path, e.g. Ai-router:master:src/main/resources/mcp.properties")),
            prompt -> prompt.toLowerCase(Locale.ROOT).contains("git_cat_file"),
            (args, key) -> text(answer(args, this::readFile))));
  }

  private String repos() {
    ObjectNode out = JSON.createObjectNode();
    ArrayNode repos = out.putArray("repos");
    workspace.repoNames().forEach(repos::add);
    return out.toString();
  }

  ObjectNode listFiles(GitRef ref) {
    GitWorkspace.Listing listing = workspace.listFiles(ref);
    ObjectNode out = base(ref).put("truncated", listing.truncated());
    ArrayNode files = out.putArray("files");
    listing.paths().forEach(files::add);
    return out;
  }

  ObjectNode readFile(GitRef ref) {
    GitWorkspace.FileAt file = workspace.readFile(ref);
    return base(ref)
        .put("path", file.path())
        .put("blob", file.blob())
        .put("content", file.content());
  }

  private static ObjectNode base(GitRef ref) {
    return JSON.createObjectNode()
        .put("repo", ref.repo())
        .put("branch", ref.branch())
        .put("path", ref.path());
  }

  /** Parses the ref and runs the read; a bad ref, repo, branch or path becomes {"error": …}. */
  static String answer(JsonNode args, Function<GitRef, ObjectNode> read) {
    ObjectNode out;
    try {
      out = read.apply(GitRef.parse(args.path("ref").asText()));
    } catch (IllegalArgumentException e) {
      out = JSON.createObjectNode().put("error", e.getMessage());
    } catch (RuntimeException e) {
      log.warn("RepoReadTools: read failed — {}", e.getMessage());
      out = JSON.createObjectNode().put("error", "Read failed: " + e.getMessage());
    }
    return out.toString();
  }

  private static ArrayNode text(String body) {
    JsonNodeFactory f = JsonNodeFactory.instance;
    ArrayNode content = f.arrayNode();
    content.add(f.objectNode().put("type", "text").put("text", body));
    return content;
  }
}

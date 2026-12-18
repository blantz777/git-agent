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
package com.lantz.gitagent.tools;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lantz.gitagent.config.GitAgentProperties;
import com.lantz.gitagent.git.GitRunner;
import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * What the planner and coder are shown of the repo beyond the file they change (git-agent#21):
 *
 * <ul>
 *   <li>{@link #map}: the repo's tracked files with each source file's declarations (types and
 *       their public and protected members; TypeScript/JavaScript exports; Python definitions),
 *       main sources first and tests last, cut at {@code git-agent.context.map-chars}; as Aider's
 *       repo map does, so a plan names files and methods that exist.
 *   <li>{@link #related}: the router's code search ({@code /api/code/search}, which answers this
 *       host) for the task, tests included, the files being changed left out: callers, tests and
 *       neighbours, each with its summary and code, cut at {@code related-chars}. The index is of
 *       the working copies on defiant, so it can be a commit or two behind the branch; a failed or
 *       empty search adds nothing.
 * </ul>
 *
 * <p>Before the planner plans, {@link #lookups} lets it ask for what the map and related code
 * didn't show (git-agent#22): its answer may name files to {@code READ} and code to {@code SEARCH}
 * for; they are answered from the clone and the code search, and it is asked again, for at most
 * {@code lookup-rounds} rounds and {@code lookup-chars} characters in all.
 *
 * <p>{@code git-agent.context.enabled=false} turns all of it off.
 */
@Component
public class RepoContext {

  private static final Logger log = LoggerFactory.getLogger(RepoContext.class);

  /** Requests the planner may make per lookup round. */
  static final int MAX_LOOKUPS = 4;

  private static final Pattern LOOKUP =
      Pattern.compile("^\\W*(READ|SEARCH)\\W+(.+?)\\W*$", Pattern.MULTILINE);

  /** Declarations listed per file at most. */
  static final int MAX_DECLS = 12;

  private static final Pattern JAVA_TYPE =
      Pattern.compile(
          "^\\s*(?:public |protected |private )?(?:abstract |final |sealed |static |non-sealed )*"
              + "(class|interface|record|enum|@interface)\\s+(\\w+)");
  private static final Pattern JAVA_MEMBER =
      Pattern.compile(
          "^\\s*(?:public|protected)\\s+(?!class|interface|record|enum)[^=;{]*?\\([^)]*\\)");
  private static final Pattern SCRIPT_EXPORT =
      Pattern.compile(
          "^export\\s+(?:default\\s+)?(?:async\\s+)?(function\\*?|const|let|class|interface|type|enum)"
              + "\\s+(\\w+)");
  private static final Pattern PYTHON_DEF = Pattern.compile("^(?:async\\s+)?(def|class)\\s+(\\w+)");
  private static final Pattern KOTLIN_DECL =
      Pattern.compile(
          "^\\s*(?:public |internal |open |data |abstract )*(class|interface|object|fun)\\s+(\\w+)");

  private final GitRunner git;
  private final GitAgentProperties props;
  private final ObjectMapper mapper = new ObjectMapper();
  private final HttpClient http =
      HttpClient.newBuilder().connectTimeout(java.time.Duration.ofSeconds(5)).build();

  /**
   * Creates the context source.
   *
   * @param git runs {@code git ls-files} in a clone
   * @param props {@code git-agent.context.*}
   */
  public RepoContext(GitRunner git, GitAgentProperties props) {
    this.git = git;
    this.props = props;
  }

  /**
   * Both parts as one prompt section, empty when off or when there is nothing.
   *
   * @param tree the clone
   * @param repo the repo's name (code search's)
   * @param query what the task is about
   * @param changing the files the task changes (left out of the related code)
   * @return the section, starting with a blank line, or {@code ""}
   */
  public String section(File tree, String repo, String query, Set<String> changing) {
    if (!props.getContext().isEnabled()) {
      return "";
    }
    StringBuilder sb = new StringBuilder();
    String map = map(tree);
    if (!map.isEmpty()) {
      sb.append("\n\nThe repository's files and their declarations (for reference):\n").append(map);
    }
    String related = related(repo, query, changing);
    if (!related.isEmpty()) {
      sb.append("\n\nRelated code elsewhere in the repository (for reference; it may be a commit")
          .append(" behind):\n")
          .append(related);
    }
    return sb.toString();
  }

  /**
   * The repo map: tracked files, each source file with its declarations, cut at {@code map-chars}.
   *
   * @param tree the clone
   * @return the map, or {@code ""} when git can't list the files
   */
  public String map(File tree) {
    List<String> files;
    try {
      files = new ArrayList<>(git.run(tree, "ls-files").lines().filter(l -> !l.isBlank()).toList());
    } catch (RuntimeException e) {
      log.warn("RepoContext: can't list {} -- {}", tree, e.toString());
      return "";
    }
    files.sort(Comparator.comparingInt(RepoContext::rank).thenComparing(Comparator.naturalOrder()));
    int limit = props.getContext().getMapChars();
    StringBuilder sb = new StringBuilder();
    int shown = 0;
    for (String path : files) {
      StringBuilder entry = new StringBuilder(path).append('\n');
      for (String d : declarations(new File(tree, path), path)) {
        entry.append("  ").append(d).append('\n');
      }
      if (sb.length() + entry.length() > limit) {
        break;
      }
      sb.append(entry);
      shown++;
    }
    if (shown < files.size()) {
      sb.append("… ").append(files.size() - shown).append(" more files not shown\n");
    }
    return sb.toString();
  }

  /** Main sources first, then the rest, tests and docs last. */
  static int rank(String path) {
    if (path.contains("/test/")
        || path.contains("/tests/")
        || path.matches(".*\\.(test|spec)\\.\\w+$")) {
      return 2;
    }
    if (path.contains("/src/main/") || path.startsWith("src/")) {
      return 0;
    }
    return 1;
  }

  /** A source file's declarations, at most {@link #MAX_DECLS}; none for other files. */
  static List<String> declarations(File file, String path) {
    List<String> out = new ArrayList<>();
    Pattern[] patterns;
    if (path.endsWith(".java")) {
      patterns = new Pattern[] {JAVA_TYPE, JAVA_MEMBER};
    } else if (path.matches(".*\\.(ts|tsx|js|jsx|mjs)$")) {
      patterns = new Pattern[] {SCRIPT_EXPORT};
    } else if (path.endsWith(".py")) {
      patterns = new Pattern[] {PYTHON_DEF};
    } else if (path.matches(".*\\.(kt|kts)$")) {
      patterns = new Pattern[] {KOTLIN_DECL};
    } else {
      return out;
    }
    List<String> lines;
    try {
      lines = Files.readAllLines(file.toPath(), StandardCharsets.UTF_8);
    } catch (IOException | RuntimeException e) {
      return out;
    }
    for (String line : lines) {
      for (Pattern p : patterns) {
        Matcher m = p.matcher(line);
        if (m.find()) {
          out.add(m.group().strip().replaceAll("\\s+", " "));
          break;
        }
      }
      if (out.size() >= MAX_DECLS) {
        out.add("…");
        break;
      }
    }
    return out;
  }

  /**
   * The code search's hits for a task, the files being changed left out, cut at {@code
   * related-chars}.
   *
   * @param repo the repo's name
   * @param query what the task is about
   * @param changing paths left out
   * @return Markdown, or {@code ""} when off, failing or empty
   */
  public String related(String repo, String query, Set<String> changing) {
    GitAgentProperties.Context cfg = props.getContext();
    if (!cfg.isEnabled() || query == null || query.isBlank()) {
      return "";
    }
    String url =
        cfg.getRouterUrl().replaceAll("/+$", "")
            + "/api/code/search?q="
            + URLEncoder.encode(
                query.length() > 1500 ? query.substring(0, 1500) : query, StandardCharsets.UTF_8)
            + "&repo="
            + URLEncoder.encode(repo, StandardCharsets.UTF_8)
            + "&tests=true&limit="
            + cfg.getRelatedLimit();
    JsonNode hits;
    try {
      HttpResponse<String> response =
          http.send(
              HttpRequest.newBuilder(URI.create(url)).timeout(cfg.getTimeout()).GET().build(),
              HttpResponse.BodyHandlers.ofString());
      if (response.statusCode() != 200) {
        log.warn("RepoContext: code search answered HTTP {}", response.statusCode());
        return "";
      }
      hits = mapper.readTree(response.body());
    } catch (IOException | IllegalArgumentException e) {
      log.warn("RepoContext: code search failed -- {}", e.toString());
      return "";
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return "";
    }
    StringBuilder sb = new StringBuilder();
    for (JsonNode h : hits) {
      String path = h.path("path").asText();
      if (changing.contains(path)) {
        continue;
      }
      StringBuilder entry =
          new StringBuilder("### ")
              .append(path)
              .append(" — ")
              .append(h.path("symbol").asText())
              .append(" (lines ")
              .append(h.path("startLine").asInt())
              .append('-')
              .append(h.path("endLine").asInt())
              .append(")\n");
      String summary = h.path("summary").asText("");
      if (!summary.isBlank()) {
        entry.append(summary.strip()).append('\n');
      }
      entry.append("```\n").append(h.path("code").asText("").strip()).append("\n```\n");
      if (sb.length() + entry.length() > cfg.getRelatedChars()) {
        break;
      }
      sb.append(entry);
    }
    return sb.toString();
  }

  /**
   * Lets the planner ask for files and code searches before it plans (git-agent#22).
   *
   * @param tree the clone
   * @param repo the repo's name (code search's)
   * @param task the task, as the planner will see it
   * @param shown what the planner is already shown (target file, map, related code)
   * @param shownPaths paths whose content is already shown (not read again, left out of searches)
   * @param ask sends a prompt to the planner and returns its answer
   * @return a prompt section with what was read and found, starting with a blank line, or {@code
   *     ""} when off or when nothing was asked for
   */
  public String lookups(
      File tree,
      String repo,
      String task,
      String shown,
      Set<String> shownPaths,
      UnaryOperator<String> ask) {
    GitAgentProperties.Context cfg = props.getContext();
    if (!cfg.isEnabled() || cfg.getLookupRounds() <= 0) {
      return "";
    }
    Set<String> seen = new LinkedHashSet<>(shownPaths);
    Set<String> asked = new LinkedHashSet<>();
    StringBuilder found = new StringBuilder();
    for (int round = 1; round <= cfg.getLookupRounds(); round++) {
      String answer;
      try {
        answer =
            ask.apply(
                Prompts.text(
                    "repo-context/lookup.txt",
                    Map.of(
                        "TASK",
                        task,
                        "SHOWN",
                        shown + (found.isEmpty() ? "" : "\n\n" + found),
                        "MAX",
                        String.valueOf(MAX_LOOKUPS))));
      } catch (RuntimeException e) {
        log.warn("RepoContext: lookup round {} failed -- {}", round, e.toString());
        break;
      }
      List<String[]> requests = requests(answer);
      requests.removeIf(r -> !asked.add(r[0] + " " + r[1]));
      if (requests.isEmpty()) {
        break;
      }
      log.info(
          "RepoContext: lookup round {} -- {}",
          round,
          requests.stream().map(r -> r[0] + " " + r[1]).toList());
      boolean full = false;
      for (String[] r : requests) {
        String entry =
            "READ".equals(r[0]) ? readEntry(tree, r[1], seen) : searchEntry(repo, r[1], seen);
        int room = cfg.getLookupChars() - found.length();
        if (entry.length() > room) {
          if (room > 200) {
            found.append(entry, 0, room - 20).append("\n… (cut here)\n");
          }
          full = true;
          break;
        }
        found.append(entry);
      }
      if (full) {
        break;
      }
    }
    return found.isEmpty()
        ? ""
        : "\n\nFiles and code search results the planner asked for:\n" + found;
  }

  /** The READ and SEARCH lines of an answer, at most {@link #MAX_LOOKUPS}; none for NONE. */
  static List<String[]> requests(String answer) {
    List<String[]> out = new ArrayList<>();
    if (answer == null) {
      return out;
    }
    Matcher m = LOOKUP.matcher(answer);
    while (m.find() && out.size() < MAX_LOOKUPS) {
      out.add(new String[] {m.group(1), m.group(2).strip()});
    }
    return out;
  }

  /** A file's content for the planner, or why it can't be shown. */
  static String readEntry(File tree, String path, Set<String> seen) {
    String rel = path.replace('\\', '/').replaceAll("^\\./", "").replaceAll("^/+", "");
    if (!seen.add(rel)) {
      return "";
    }
    File file = new File(tree, rel);
    try {
      String root = tree.getCanonicalPath() + File.separator;
      if (!file.getCanonicalPath().startsWith(root)) {
        return "### READ " + rel + "\n(outside the repository)\n";
      }
    } catch (IOException e) {
      return "### READ " + rel + "\n(can't be read)\n";
    }
    if (!file.isFile()) {
      return "### READ " + rel + "\n(no such file)\n";
    }
    try {
      return "### " + rel + "\n```\n" + Files.readString(file.toPath()).strip() + "\n```\n";
    } catch (IOException | RuntimeException e) {
      return "### READ " + rel + "\n(can't be read)\n";
    }
  }

  private String searchEntry(String repo, String words, Set<String> seen) {
    String hits = related(repo, words, seen);
    return "## SEARCH " + words + "\n" + (hits.isEmpty() ? "(nothing found)\n" : hits);
  }
}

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

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Reads a planner's answer: the files a plan lists, a repair plan's actions, and the order files
 * are written in. Model-free; split from {@link AppGenerator} (git-agent#38).
 */
final class PlanText {

  private PlanText() {}

  /**
   * {@code 3. path/to/file.ext — description} (or {@code path: description}), with optional
   * backticks or bold around the path.
   */
  /** Top-level folders that hold another part of the app, never this repo's own files. */
  private static final Set<String> OTHER_PARTS =
      Set.of("frontend", "backend", "web", "client", "ui", "server", "api", "mobile");

  private static final Pattern PLAN_LINE =
      Pattern.compile("^\\s*\\d+[.)]\\s+[`*]*([\\w@.+/\\[\\]()-]+?)[`*]*:?(?:\\s+.*)?$");

  /** {@code 3. DELETE path — why}. */
  private static final Pattern DELETE_LINE =
      Pattern.compile(
          "^\\s*\\d+[.)]\\s+[`*]*DELETE[`*]*:?\\s+[`*]*([\\w@.+/\\[\\]()-]+?)[`*]*:?(?:\\s+.*)?$",
          Pattern.CASE_INSENSITIVE);

  /**
   * Orders planned files so each is written after the files it uses: under {@code src/}, types and
   * models, then API clients, services and utilities, hooks and state, shared components, pages,
   * then {@code App} and the entry point ({@code main}, {@code index}); tests after everything.
   * Other files keep the plan's order, first. In run 11 the plan had {@code App.tsx} sixth, before
   * every page it renders, and the hooks last, after the pages using them: both were guessed.
   *
   * @param paths the planned paths
   * @return the same paths, reordered (stable)
   */
  static List<String> generationOrder(List<String> paths) {
    List<String> sorted = new ArrayList<>(paths);
    sorted.sort(Comparator.comparingInt(PlanText::generationRank));
    return sorted;
  }

  static int generationRank(String path) {
    if (RepairHints.isTestFile(path)) {
      return 9;
    }
    if (path.startsWith("src/main/java/") || path.startsWith("src/main/kotlin/")) {
      return jvmRank(path);
    }
    if (!path.startsWith("src/") || path.startsWith("src/main/")) {
      return 0;
    }
    String rest = path.substring(4);
    int slash = rest.indexOf('/');
    if (slash < 0) {
      if (!AppGenerator.SCRIPT_EXTENSIONS.contains(AppGenerator.extension(rest))) {
        return 1;
      }
      return switch (rest.substring(0, rest.indexOf('.'))) {
        case "App" -> 7;
        case "main", "index" -> 8;
        default -> 1;
      };
    }
    return switch (rest.substring(0, slash).toLowerCase(Locale.ROOT)) {
      case "types", "models", "model", "interfaces" -> 1;
      case "api", "services", "service", "client", "lib", "utils", "util", "config", "constants" ->
          2;
      case "hooks", "context", "contexts", "store", "state" -> 3;
      case "components", "ui" -> 4;
      default -> 5;
    };
  }

  /**
   * Ranks a Java or Kotlin source by its package's last folder: entities, DTOs and enums, then
   * repositories, exceptions, config and utilities, then services (an interface before its {@code
   * Impl}, which the stable sort keeps from the plan's alphabetical order), then controllers, then
   * seeders, then the application class. In run 12 the plan listed every package alphabetically, so
   * the controllers came before the services they call and guessed every method name ({@code
   * getAllDepartments} for {@code listAll}), and the seeder guessed the entities' constructors.
   */
  private static int jvmRank(String path) {
    String name = path.substring(path.lastIndexOf('/') + 1);
    String stem = name.contains(".") ? name.substring(0, name.lastIndexOf('.')) : name;
    if (stem.endsWith("Application")) {
      return 8;
    }
    String dir = path.substring(0, path.lastIndexOf('/'));
    String pkg = dir.substring(dir.lastIndexOf('/') + 1).toLowerCase(Locale.ROOT);
    return switch (pkg) {
      case "entity", "entities", "model", "models", "domain", "dto", "dtos", "enums", "types" -> 1;
      case "repository",
          "repositories",
          "repo",
          "exception",
          "exceptions",
          "config",
          "configuration",
          "util",
          "utils",
          "mapper",
          "mappers",
          "security" ->
          2;
      case "service", "services", "impl" -> 3;
      case "controller", "controllers", "web", "rest", "api", "resource", "resources", "handler" ->
          4;
      case "seed", "seeder", "bootstrap", "init", "data", "loader" -> 6;
      default -> 5;
    };
  }

  /**
   * Extracts the file paths from a numbered plan. Lines whose first token does not look like a file
   * path (no {@code .} or {@code /}, or ending in {@code /}) are ignored.
   *
   * @param plan the numbered file list
   * @return distinct paths in plan order
   */
  static List<String> parsePlanPaths(String plan) {
    return parsePlanPaths(plan, null);
  }

  /**
   * Extracts the file paths from a numbered plan for one repo: a leading {@code <repoName>/} is
   * dropped, and a path in another part's folder ({@code frontend/}, {@code backend/}, …) is left
   * out (see {@link #inRepo}).
   *
   * @param plan the numbered file list
   * @param repoName the repo the plan is for, or {@code null} to keep paths as written
   * @return distinct paths in plan order
   */
  static List<String> parsePlanPaths(String plan, @Nullable String repoName) {
    List<String> paths = new ArrayList<>();
    for (String line : plan.lines().toList()) {
      Matcher m = PLAN_LINE.matcher(line);
      if (!m.matches()) {
        continue;
      }
      String path = inRepo(m.group(1), repoName);
      if (path == null) {
        continue;
      }
      boolean looksLikeFile =
          !path.endsWith("/")
              && (path.contains(".") || path.contains("/") || isKnownBareName(path));
      if (looksLikeFile && !paths.contains(path)) {
        paths.add(path);
      }
    }
    return paths;
  }

  /**
   * Maps a planned path to the repo: drops a leading {@code ./} and {@code <repoName>/}, and
   * returns {@code null} for a path in a folder named after another part of the app ({@code
   * frontend/}, {@code backend/}, {@code web/}, …). The planner did both in the 2026-11-13 run: the
   * backend repo's files went under {@code hr-payroll-tracker-api/}, next to a {@code frontend/}
   * folder, and Gradle found no build at the root.
   *
   * @param path the path as planned
   * @param repoName the repo, or {@code null} to keep the path as written
   * @return the repo-relative path, or {@code null} if it belongs to another part
   */
  static @Nullable String inRepo(String path, @Nullable String repoName) {
    if (repoName == null) {
      return path;
    }
    String p = path;
    while (p.startsWith("./")) {
      p = p.substring(2);
    }
    if (p.startsWith(repoName + "/")) {
      p = p.substring(repoName.length() + 1);
    }
    int slash = p.indexOf('/');
    if (slash > 0 && OTHER_PARTS.contains(p.substring(0, slash).toLowerCase(Locale.ROOT))) {
      return null;
    }
    return p.isEmpty() ? null : p;
  }

  private static boolean isKnownBareName(String path) {
    return Set.of("Dockerfile", "Makefile", "gradlew", "LICENSE", "Procfile").contains(path);
  }

  /**
   * Reads a change or repair plan: {@code N. path — what} writes a file, {@code N. DELETE path —
   * why} deletes one. Binary paths and the files git-agent provides are left out.
   *
   * @param plan the numbered list
   * @return the actions in plan order, one per path
   */
  static List<AppGenerator.Action> parseActions(String plan) {
    return parseActions(plan, null);
  }

  /**
   * Reads a change or repair plan for one repo; paths are mapped as by {@link #inRepo}.
   *
   * @param plan the numbered list
   * @param repoName the repo the plan is for, or {@code null} to keep paths as written
   * @return the actions in plan order, one per path
   */
  static List<AppGenerator.Action> parseActions(String plan, @Nullable String repoName) {
    Map<String, AppGenerator.Action> actions = new LinkedHashMap<>();
    for (String line : plan.lines().toList()) {
      Matcher d = DELETE_LINE.matcher(line);
      if (d.matches()) {
        String p = inRepo(d.group(1), repoName);
        if (p != null) {
          actions.putIfAbsent(p, new AppGenerator.Action(p, true));
        }
        continue;
      }
      for (String p : parsePlanPaths(line, repoName)) {
        actions.putIfAbsent(p, new AppGenerator.Action(p, false));
      }
    }
    return actions.values().stream()
        .filter(a -> !AppGenerator.isBinary(a.path()) && !AppGenerator.PROVIDED.contains(a.path()))
        .toList();
  }

  /**
   * Returns the plan line naming {@code path}, or {@code path} itself if none does.
   *
   * @param plan the numbered list
   * @param path the path
   * @return the line, stripped
   */
  static String planLine(String plan, String path) {
    return plan.lines().filter(l -> l.contains(path)).findFirst().map(String::strip).orElse(path);
  }
}

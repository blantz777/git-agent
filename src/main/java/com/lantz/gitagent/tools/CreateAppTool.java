package com.lantz.gitagent.tools;

import com.lantz.gitagent.config.GitAgentProperties;
import com.lantz.gitagent.git.GitRef;
import com.lantz.gitagent.git.GitRunner;
import com.lantz.gitagent.git.GitWorkspace;
import com.lantz.gitagent.util.LlmText;
import dev.langchain4j.model.ollama.OllamaChatModel;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

/**
 * MCP tool: {@code create_app}.
 *
 * <p>Scaffolds a new application from a plain-English description. Supports three component types —
 * React (Vite + TypeScript), React Native (Expo + TypeScript), and Spring Boot backend — or any
 * combination thereof. Each component is placed in its own git repository under {@code
 * {workspace}/new/}.
 *
 * <p>Pipeline per component:
 *
 * <ol>
 *   <li><b>Plan</b> — Planner designs the complete file tree and architecture as a numbered list.
 *   <li><b>Generate</b> — Coder produces each planned file in its own call, seeing the plan and the
 *       files generated so far (up to {@value #CONTEXT_BUDGET_CHARS} characters). Binary files
 *       (jars, images) are skipped. If no file paths can be read from the plan, falls back to one
 *       call producing every file in a {@code === FILE: path ===} / {@code === END ===} format.
 *   <li><b>Write</b> — Files are written to {@code {workspace}/new/{repoName}/}; paths that would
 *       escape the repo directory are skipped.
 *   <li><b>Commit</b> — {@code git init} + {@code git add .} + initial commit.
 * </ol>
 *
 * <p>Repo names are validated and an existing {@code new/{repoName}} directory is never reused. The
 * caller receives the local path for each repo and the commands needed to push to a remote (built
 * from {@code git-agent.new-repo-url-template}).
 */
@Component
public class CreateAppTool {

  private static final Logger log = LoggerFactory.getLogger(CreateAppTool.class);

  /** Delimiter the Coder is instructed to use before each file path. */
  static final String FILE_MARKER = "=== FILE: ";

  /** Delimiter the Coder is instructed to use after each file's content. */
  static final String END_MARKER = "=== END ===";

  /** Maximum characters of previously generated files included in each per-file prompt. */
  static final int CONTEXT_BUDGET_CHARS = 40_000;

  private static final Pattern REPO_NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,99}");

  /**
   * {@code 3. path/to/file.ext — description} (or {@code path: description}), with optional
   * backticks or bold around the path.
   */
  private static final Pattern PLAN_LINE =
      Pattern.compile("^\\s*\\d+[.)]\\s+[`*]*([\\w@.+/\\[\\]()-]+?)[`*]*:?(?:\\s+.*)?$");

  private static final Set<String> BINARY_EXTENSIONS =
      Set.of(
          "jar",
          "png",
          "jpg",
          "jpeg",
          "gif",
          "ico",
          "webp",
          "ttf",
          "otf",
          "woff",
          "woff2",
          "zip",
          "keystore",
          "jks");

  // ── AppType ───────────────────────────────────────────────────────────────

  /** A component type that can be scaffolded, with its repo suffix and tech-stack label. */
  enum AppType {
    REACT("web", "React (Vite + TypeScript)"),
    REACT_NATIVE("mobile", "React Native (Expo + TypeScript)"),
    BACKEND("api", "Spring Boot 3 (Java 21 / Gradle)");

    final String suffix;
    final String label;

    AppType(String suffix, String label) {
      this.suffix = suffix;
      this.label = label;
    }
  }

  // ── Prompts ───────────────────────────────────────────────────────────────

  private static final String PLANNER_PREAMBLE =
      "/think You are a senior software architect. "
          + "Design the complete file structure for a %s application.\n\n"
          + "App description: %s\n"
          + "Repo name: %s\n\n"
          + "Produce a numbered list of every file to create, with a one-line description of each. "
          + "Include all configuration files, source files, and root files needed to run the app. "
          + "Do not list files that belong in .gitignore (node_modules, .gradle, build/, dist/, etc.). "
          + "Output ONLY the numbered file list — no preamble, no closing remarks.";

  private static final String FILE_CODER_PREAMBLE =
      "You are a senior software engineer generating one file of a new application.\n\n"
          + "App description: %s\n"
          + "Repo name: %s\n"
          + "Tech stack: %s\n\n"
          + "Complete file plan:\n%s\n\n"
          + "%s"
          + "Now write the complete content of: %s\n"
          + "Use realistic, working code consistent with the plan and the files above — not "
          + "placeholders or TODO stubs. Output ONLY the file content — no explanation, no "
          + "markdown fences.";

  private static final String CODER_PREAMBLE =
      "You are a senior software engineer. "
          + "Generate all source files for the following application.\n\n"
          + "App description: %s\n"
          + "Repo name: %s\n"
          + "Tech stack: %s\n\n"
          + "File plan:\n%s\n\n"
          + "Output each file using this exact format — no other text outside the blocks:\n"
          + "=== FILE: path/to/file.ext ===\n"
          + "<complete file content>\n"
          + "=== END ===\n\n"
          + "Generate ALL files listed in the plan. "
          + "Use realistic, working code — not placeholders or TODO stubs. "
          + "Include a .gitignore appropriate for the stack.";

  private static final Map<AppType, String> TECH_NOTES =
      Map.of(
          AppType.REACT,
              "Vite 5 + React 18 + TypeScript. Functional components and React hooks. "
                  + "Use @/ path alias for src/. Style with plain CSS modules.",
          AppType.REACT_NATIVE,
              "Expo SDK (latest stable) + TypeScript. Functional components and React hooks. "
                  + "Use Expo Router for navigation. Target both iOS and Android.",
          AppType.BACKEND,
              "Spring Boot 3.x with Java 21. Gradle (Kotlin DSL, build.gradle.kts). "
                  + "Standard Maven-style package layout. Include application.properties.");

  // ── Fields ────────────────────────────────────────────────────────────────

  private final GitRunner git;
  private final GitAgentProperties props;
  private final OllamaChatModel plannerModel;
  private final OllamaChatModel coderModel;

  /**
   * Creates the tool with its git runner, configuration properties, and planner/coder model
   * dependencies.
   *
   * @param git wraps git command execution, used for {@code init}/{@code add}/{@code commit} on
   *     each scaffolded repo
   * @param props git-agent configuration, used to resolve the {@code {workspace}/new/} directory
   * @param plannerModel Ollama chat model used to design the file tree for each component
   * @param coderModel Ollama chat model used to generate all files for each component
   */
  public CreateAppTool(
      GitRunner git,
      GitAgentProperties props,
      @Qualifier("plannerChatModel") OllamaChatModel plannerModel,
      @Qualifier("coderChatModel") OllamaChatModel coderModel) {
    this.git = git;
    this.props = props;
    this.plannerModel = plannerModel;
    this.coderModel = coderModel;
  }

  // ── Public API ────────────────────────────────────────────────────────────

  /**
   * Scaffolds one or more application repos from a description.
   *
   * @param description plain-English description of what the app does
   * @param baseName base git repo name; suffixed per component when multiple types are requested
   * @param typeSpec one or more of {@code react}, {@code react-native}, {@code backend}, separated
   *     by {@code ,} or {@code +}
   * @return markdown summary of created repos and push instructions
   */
  public String createApp(String description, String baseName, String typeSpec) {
    if (description == null || description.isBlank()) {
      throw new IllegalArgumentException("description is required");
    }
    String name = baseName == null ? "" : baseName.strip();
    if (!REPO_NAME.matcher(name).matches()) {
      throw new IllegalArgumentException(
          "Invalid baseName '"
              + baseName
              + "': use letters, digits, '.', '_' or '-', starting with a letter or digit");
    }
    List<AppType> types = parseTypes(typeSpec == null ? "" : typeSpec);
    boolean multi = types.size() > 1;

    // Check every target first so a combination never half-overwrites an earlier scaffold.
    for (AppType type : types) {
      File dir = repoDir(multi ? name + "-" + type.suffix : name);
      if (dir.exists()) {
        throw new IllegalArgumentException(
            "Directory already exists: " + dir + " — choose another baseName or remove it");
      }
    }

    StringBuilder result = new StringBuilder();
    result.append("# App scaffolded: ").append(name).append("\n\n");

    for (AppType type : types) {
      String repoName = multi ? name + "-" + type.suffix : name;
      log.info("CreateAppTool: scaffolding {} → {}", type.label, repoName);

      ScaffoldResult scaffolded = scaffold(repoName, description, type);

      result.append("## ").append(repoName).append(" (").append(type.label).append(")\n\n");
      result.append("**Local path:** `").append(scaffolded.path()).append("`  \n");
      result.append("**Files written:** ").append(scaffolded.fileCount()).append("\n");
      if (!scaffolded.skipped().isEmpty()) {
        result.append("**Not generated (binary or failed):** ");
        scaffolded.skipped().forEach(f -> result.append('`').append(f).append("` "));
        result.append('\n');
      }
      result.append("\nPush to a new remote:\n");
      result.append("```bash\n");
      result.append("cd ").append(scaffolded.path()).append("\n");
      result
          .append("git remote add origin ")
          .append(props.getNewRepoUrlTemplate().replace("{name}", repoName))
          .append('\n');
      result.append("git push -u origin main\n");
      result.append("```\n\n");
    }

    return result.toString().strip();
  }

  // ── Parsing helpers (package-private for testing) ─────────────────────────

  /**
   * Parses a type specification string into an ordered list of {@link AppType} values.
   *
   * <p>Accepts comma or {@code +} separated tokens: {@code react}, {@code react-native} (also
   * {@code reactnative} or {@code mobile}), {@code backend} (also {@code api} or {@code server}).
   *
   * @param typeSpec raw type string from the MCP caller
   * @return non-empty list of distinct {@link AppType} values
   * @throws IllegalArgumentException if no valid type token is found
   */
  static List<AppType> parseTypes(String typeSpec) {
    List<AppType> result = new ArrayList<>();
    for (String part : typeSpec.split("[,+]")) {
      switch (part.strip().toLowerCase()) {
        case "react" -> {
          if (!result.contains(AppType.REACT)) result.add(AppType.REACT);
        }
        case "react-native", "reactnative", "mobile" -> {
          if (!result.contains(AppType.REACT_NATIVE)) result.add(AppType.REACT_NATIVE);
        }
        case "backend", "api", "server", "spring" -> {
          if (!result.contains(AppType.BACKEND)) result.add(AppType.BACKEND);
        }
        default -> log.warn("CreateAppTool: unknown type token '{}' — ignored", part.strip());
      }
    }
    if (result.isEmpty()) {
      throw new IllegalArgumentException(
          "No valid type in \""
              + typeSpec
              + "\". Use: react, react-native, backend, or combinations like react+backend.");
    }
    return result;
  }

  /**
   * Parses LLM-generated output into a map of {@code relativePath → content}.
   *
   * <p>Expects the format:
   *
   * <pre>
   * === FILE: path/to/file.ext ===
   * &lt;content&gt;
   * === END ===
   * </pre>
   *
   * <p>The trailing {@code ===} on the file-path line is optional. Lines between blocks are
   * ignored, and markdown fences around a file's content are removed. An empty or null input
   * returns an empty map.
   *
   * @param generated raw LLM output
   * @return ordered map of path → content (insertion order preserved)
   */
  static Map<String, String> parseFiles(String generated) {
    Map<String, String> files = new LinkedHashMap<>();
    if (generated == null || generated.isBlank()) return files;

    String[] sections = generated.split("=== FILE: ", -1);
    for (int i = 1; i < sections.length; i++) {
      String section = sections[i];
      int newline = section.indexOf('\n');
      if (newline < 0) continue;

      // Strip optional trailing " ===" from the path line
      String path = section.substring(0, newline).replaceAll("\\s*===\\s*$", "").strip();
      if (path.isEmpty()) continue;

      String body = section.substring(newline + 1);
      int endIdx = body.indexOf(END_MARKER);
      String content = LlmText.code(endIdx >= 0 ? body.substring(0, endIdx) : body);

      files.put(path, content);
    }
    return files;
  }

  // ── Private helpers ───────────────────────────────────────────────────────

  /**
   * Extracts the file paths from a numbered plan. Lines whose first token does not look like a file
   * path (no {@code .} or {@code /}, or ending in {@code /}) are ignored.
   *
   * @param plan the Planner's numbered file list
   * @return distinct paths in plan order
   */
  static List<String> parsePlanPaths(String plan) {
    List<String> paths = new ArrayList<>();
    for (String line : plan.lines().toList()) {
      Matcher m = PLAN_LINE.matcher(line);
      if (!m.matches()) {
        continue;
      }
      String path = m.group(1);
      boolean looksLikeFile =
          !path.endsWith("/")
              && (path.contains(".") || path.contains("/") || isKnownBareName(path));
      if (looksLikeFile && !paths.contains(path)) {
        paths.add(path);
      }
    }
    return paths;
  }

  private static boolean isKnownBareName(String path) {
    return Set.of("Dockerfile", "Makefile", "gradlew", "LICENSE", "Procfile").contains(path);
  }

  static boolean isBinary(String path) {
    int dot = path.lastIndexOf('.');
    return dot >= 0 && BINARY_EXTENSIONS.contains(path.substring(dot + 1).toLowerCase(Locale.ROOT));
  }

  private File repoDir(String repoName) {
    return GitRef.resolveInside(new File(props.getWorkspace(), "new"), repoName);
  }

  private ScaffoldResult scaffold(String repoName, String description, AppType type) {
    File repoDir = repoDir(repoName);

    // Stage 1: Plan
    log.info("CreateAppTool: planning {}", repoName);
    String plan =
        ToolSupport.chatProse(
            plannerModel, String.format(PLANNER_PREAMBLE, type.label, description, repoName));

    // Stage 2: Generate files — one call per planned file, or a single call as a fallback
    Map<String, String> files = new LinkedHashMap<>();
    List<String> skipped = new ArrayList<>();
    List<String> paths = parsePlanPaths(plan);
    if (paths.isEmpty()) {
      log.warn("CreateAppTool: no file paths in plan — falling back to single-call generation");
      String generated =
          ToolSupport.chat(
              coderModel,
              String.format(CODER_PREAMBLE, description, repoName, TECH_NOTES.get(type), plan));
      files.putAll(parseFiles(LlmText.prose(generated)));
    } else {
      for (String path : paths) {
        if (isBinary(path)) {
          skipped.add(path);
          continue;
        }
        log.info("CreateAppTool: generating {}/{}", repoName, path);
        String content =
            ToolSupport.chatCode(
                coderModel,
                String.format(
                    FILE_CODER_PREAMBLE,
                    description,
                    repoName,
                    TECH_NOTES.get(type),
                    plan,
                    priorFilesContext(files),
                    path));
        if (content.isBlank()) {
          skipped.add(path);
        } else {
          files.put(path, content);
        }
      }
    }

    // Stage 3: Write files
    if (!repoDir.mkdirs()) {
      throw new IllegalStateException("Cannot create " + repoDir);
    }
    int written = writeFiles(files, repoDir);
    log.info("CreateAppTool: wrote {} files to {}", written, repoDir);
    if (written == 0) {
      GitWorkspace.deleteTree(repoDir.toPath());
      throw new IllegalStateException(
          "The Coder produced no usable files for " + repoName + " — nothing was created");
    }

    // Stage 4: Git init + commit
    git.run(repoDir, "init", "--quiet", "-b", "main");
    git.run(repoDir, "add", ".");
    git.run(
        repoDir,
        "commit",
        "--quiet",
        "-m",
        "chore: initial scaffold — " + description + " [git-agent]");

    return new ScaffoldResult(repoDir.getAbsolutePath(), written, skipped);
  }

  /** Previously generated files, oldest first, until {@link #CONTEXT_BUDGET_CHARS} is reached. */
  static String priorFilesContext(Map<String, String> files) {
    if (files.isEmpty()) {
      return "";
    }
    StringBuilder sb = new StringBuilder("Files generated so far:\n\n");
    int used = 0;
    for (Map.Entry<String, String> e : files.entrySet()) {
      int size = e.getKey().length() + e.getValue().length();
      if (used + size > CONTEXT_BUDGET_CHARS) {
        sb.append("(remaining files omitted for length)\n\n");
        break;
      }
      sb.append(FILE_MARKER).append(e.getKey()).append(" ===\n").append(e.getValue());
      sb.append(END_MARKER).append("\n\n");
      used += size;
    }
    return sb.toString();
  }

  private static int writeFiles(Map<String, String> files, File baseDir) {
    int written = 0;
    for (Map.Entry<String, String> entry : files.entrySet()) {
      String relPath = entry.getKey();
      String content = entry.getValue();
      try {
        Path target;
        try {
          target = GitRef.resolveInside(baseDir, relPath).toPath();
        } catch (IllegalArgumentException e) {
          log.warn("CreateAppTool: skipping path outside repo root: {}", relPath);
          continue;
        }
        Files.createDirectories(target.getParent());
        Files.writeString(target, content.endsWith("\n") ? content : content + "\n");
        written++;
      } catch (IOException e) {
        log.warn("CreateAppTool: failed to write {}: {}", relPath, e.getMessage());
      }
    }
    return written;
  }

  // ── Result type ───────────────────────────────────────────────────────────

  private record ScaffoldResult(String path, int fileCount, List<String> skipped) {}
}

package com.lantz.gitagent.tools;

import com.lantz.gitagent.config.GitAgentProperties;
import com.lantz.gitagent.git.GitRunner;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.ollama.OllamaChatModel;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
 *   <li><b>Plan</b> — Planner designs the complete file tree and architecture.
 *   <li><b>Generate</b> — Coder produces all files in a structured {@code === FILE: path ===} /
 *       {@code === END ===} format.
 *   <li><b>Write</b> — Files are written to {@code {workspace}/new/{repoName}/}.
 *   <li><b>Commit</b> — {@code git init} + {@code git add .} + initial commit.
 * </ol>
 *
 * <p>The caller receives the local path for each repo and the commands needed to push to a remote.
 */
@Component
public class CreateAppTool {

  private static final Logger log = LoggerFactory.getLogger(CreateAppTool.class);

  /** Delimiter the Coder is instructed to use before each file path. */
  static final String FILE_MARKER = "=== FILE: ";

  /** Delimiter the Coder is instructed to use after each file's content. */
  static final String END_MARKER = "=== END ===";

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
    List<AppType> types = parseTypes(typeSpec);
    boolean multi = types.size() > 1;

    StringBuilder result = new StringBuilder();
    result.append("# App scaffolded: ").append(baseName).append("\n\n");

    for (AppType type : types) {
      String repoName = multi ? baseName + "-" + type.suffix : baseName;
      log.info("CreateAppTool: scaffolding {} → {}", type.label, repoName);

      ScaffoldResult scaffolded = scaffold(repoName, description, type);

      result.append("## ").append(repoName).append(" (").append(type.label).append(")\n\n");
      result.append("**Local path:** `").append(scaffolded.path()).append("`  \n");
      result.append("**Files written:** ").append(scaffolded.fileCount()).append("\n\n");
      result.append("Push to a new remote:\n");
      result.append("```bash\n");
      result.append("cd ").append(scaffolded.path()).append("\n");
      result.append("git remote add origin git@gitserver:brian/").append(repoName).append(".git\n");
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
   * ignored. An empty or null input returns an empty map.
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
      String content = (endIdx >= 0 ? body.substring(0, endIdx) : body).stripTrailing();

      files.put(path, content);
    }
    return files;
  }

  // ── Private helpers ───────────────────────────────────────────────────────

  private ScaffoldResult scaffold(String repoName, String description, AppType type) {
    File repoDir = new File(props.getWorkspace(), "new/" + repoName);
    repoDir.mkdirs();

    // Stage 1: Plan
    log.info("CreateAppTool: planning {}", repoName);
    String planPrompt = String.format(PLANNER_PREAMBLE, type.label, description, repoName);
    String plan = chat(plannerModel, planPrompt);

    // Stage 2: Generate files
    log.info("CreateAppTool: generating files for {}", repoName);
    String codePrompt =
        String.format(CODER_PREAMBLE, description, repoName, TECH_NOTES.get(type), plan);
    String generated = chat(coderModel, codePrompt);

    // Stage 3: Write files
    Map<String, String> files = parseFiles(generated);
    int written = writeFiles(files, repoDir);
    log.info("CreateAppTool: wrote {} files to {}", written, repoDir);

    if (written == 0) {
      log.warn(
          "CreateAppTool: no files parsed from LLM output — raw output length={}",
          generated.length());
    }

    // Stage 4: Git init + commit
    git.run(repoDir, "init", "-b", "main");
    git.run(repoDir, "add", ".");
    git.run(repoDir, "commit", "-m", "chore: initial scaffold — " + description + " [git-agent]");

    return new ScaffoldResult(repoDir.getAbsolutePath(), written);
  }

  private static int writeFiles(Map<String, String> files, File baseDir) {
    int written = 0;
    for (Map.Entry<String, String> entry : files.entrySet()) {
      String relPath = entry.getKey();
      String content = entry.getValue();
      try {
        Path target = baseDir.toPath().resolve(relPath).normalize();
        if (!target.startsWith(baseDir.toPath())) {
          log.warn("CreateAppTool: skipping path outside repo root: {}", relPath);
          continue;
        }
        Files.createDirectories(target.getParent());
        Files.writeString(target, content + "\n");
        written++;
      } catch (IOException e) {
        log.warn("CreateAppTool: failed to write {}: {}", relPath, e.getMessage());
      }
    }
    return written;
  }

  private static String chat(OllamaChatModel model, String prompt) {
    return model.chat(UserMessage.from(prompt)).aiMessage().text();
  }

  // ── Result type ───────────────────────────────────────────────────────────

  private record ScaffoldResult(String path, int fileCount) {}
}

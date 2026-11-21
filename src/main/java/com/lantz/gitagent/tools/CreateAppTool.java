package com.lantz.gitagent.tools;

import com.lantz.gitagent.config.GitAgentProperties;
import com.lantz.gitagent.git.GitRef;
import com.lantz.gitagent.git.GitRunner;
import com.lantz.gitagent.git.GitWorkspace;
import com.lantz.gitagent.util.LlmText;
import dev.langchain4j.model.ollama.OllamaChatModel;
import java.io.File;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
 * <p>Pipeline:
 *
 * <ol>
 *   <li><b>Name and port</b> — the request may name the repo and the backend's port; otherwise the
 *       planner suggests a name and the port is {@code git-agent.create-app.default-port}.
 *   <li><b>Contract</b> — for a backend with a frontend, the planner writes one OpenAPI contract
 *       ({@value AppGenerator#CONTRACT_FILE}) that both repos get and every prompt carries.
 *   <li><b>Plan</b> — per component, the planner lists every file to create.
 *   <li><b>Generate</b> — the coder writes each planned file in its own call, seeing the plan, the
 *       contract, the declarations of every file written so far and the full text of as many as
 *       fit. Binary files are skipped. If no file paths can be read from the plan, one call
 *       produces every file in a {@code === FILE: path ===} / {@code === END ===} format.
 *   <li><b>Provide</b> — git-agent adds the Gradle wrapper (backend), the contract and the build
 *       folders to {@code .gitignore}.
 *   <li><b>Build and repair</b> — the app is built; on failure the planner names the files to fix,
 *       create or delete and the coder rewrites them, up to {@code
 *       git-agent.create-app.repair-rounds} rounds ({@link AppGenerator#buildAndRepair}).
 *   <li><b>Commit</b> — {@code git init} + initial commit, tagged {@code [does-not-compile]} if the
 *       build still fails.
 * </ol>
 *
 * <p>Repo names are validated and an existing {@code new/{repoName}} directory is never reused (a
 * name the planner chose gets a {@code -2}, {@code -3}, … suffix instead).
 */
@Component
public class CreateAppTool {

  private static final Logger log = LoggerFactory.getLogger(CreateAppTool.class);

  /** Delimiter the Coder is instructed to use before each file path. */
  static final String FILE_MARKER = AppGenerator.FILE_MARKER;

  /** Delimiter the Coder is instructed to use after each file's content. */
  static final String END_MARKER = AppGenerator.END_MARKER;

  // ── AppType ───────────────────────────────────────────────────────────────

  /** A component type that can be scaffolded, with its repo suffix and tech-stack label. */
  enum AppType {
    REACT("app", "React (Vite + TypeScript)"),
    REACT_NATIVE("app", "React Native (Expo + TypeScript)"),
    BACKEND("api", "Spring Boot 3 (Java / Gradle)");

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
          + "Repo name: %s\n"
          + "Tech stack: %s\n\n"
          + "%s"
          + "Produce a numbered list of every file to create, with a one-line description of each. "
          + "Include all configuration files, source files, tests and root files needed to build "
          + "and run the app, and every class, component, module or helper another file imports. "
          + "Do not list files that belong in .gitignore (node_modules, .gradle, build/, dist/, etc.), "
          + "and do not list gradlew, gradle/wrapper files or openapi.yaml: they are added for you. "
          + "Paths are relative to the repo root: do not start them with the repo name. This repo holds only the part of the app named in the tech stack; a frontend or backend that the description also mentions is a separate repo, so do not add a folder for it. "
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

  // ── Fields ────────────────────────────────────────────────────────────────

  private final GitRunner git;
  private final GitAgentProperties props;
  private final AppGenerator generator;
  private final OllamaChatModel plannerModel;
  private final OllamaChatModel coderModel;

  /**
   * Creates the tool.
   *
   * @param git runs {@code init}/{@code add}/{@code commit} on each scaffolded repo
   * @param props git-agent configuration: the workspace and {@code git-agent.create-app.*}
   * @param generator writes files, the contract and the provided files, and runs the build check
   * @param plannerModel designs the file tree for each component
   * @param coderModel generates the files in the single-call fallback
   */
  public CreateAppTool(
      GitRunner git,
      GitAgentProperties props,
      AppGenerator generator,
      @Qualifier("plannerChatModel") OllamaChatModel plannerModel,
      @Qualifier("coderChatModel") OllamaChatModel coderModel) {
    this.git = git;
    this.props = props;
    this.generator = generator;
    this.plannerModel = plannerModel;
    this.coderModel = coderModel;
  }

  // ── Public API ────────────────────────────────────────────────────────────

  /**
   * Scaffolds one or more application repos from a description, with the default port.
   *
   * @param description plain-English description of what the app does
   * @param baseName base git repo name, or blank to have one chosen
   * @param typeSpec one or more of {@code react}, {@code react-native}, {@code backend}, separated
   *     by {@code ,} or {@code +}
   * @return markdown summary of created repos and push instructions
   */
  public String createApp(String description, String baseName, String typeSpec) {
    return createApp(description, baseName, typeSpec, null);
  }

  /**
   * Scaffolds one or more application repos from a description.
   *
   * @param description plain-English description of what the app does
   * @param baseName base git repo name; blank to have the planner choose one; suffixed per
   *     component when multiple types are requested
   * @param typeSpec one or more of {@code react}, {@code react-native}, {@code backend}, separated
   *     by {@code ,} or {@code +}
   * @param port the backend's port, or {@code null}/{@code 0} for {@code
   *     git-agent.create-app.default-port}
   * @return markdown summary of created repos, build results and push instructions
   */
  public String createApp(String description, String baseName, String typeSpec, Integer port) {
    if (description == null || description.isBlank()) {
      throw new IllegalArgumentException("description is required");
    }
    List<AppType> types = parseTypes(typeSpec == null ? "" : typeSpec);
    int backendPort = port == null || port == 0 ? props.getCreateApp().getDefaultPort() : port;
    if (backendPort < 1024 || backendPort > 65_535) {
      throw new IllegalArgumentException("Invalid port " + port + ": use 1024–65535");
    }
    boolean chosen = baseName == null || baseName.isBlank();
    String name = chosen ? "" : baseName.strip();
    if (!chosen && !AppGenerator.REPO_NAME.matcher(name).matches()) {
      throw new IllegalArgumentException(
          "Invalid baseName '"
              + baseName
              + "': use letters, digits, '.', '_' or '-', starting with a letter or digit");
    }
    boolean multi = types.size() > 1;
    if (chosen) {
      name = freeName(generator.suggestName(description), types);
    } else {
      // Check every target first so a combination never half-overwrites an earlier scaffold.
      for (AppType type : types) {
        File dir = repoDir(repoName(name, type, multi));
        if (dir.exists()) {
          throw new IllegalArgumentException(
              "Directory already exists: " + dir + " — choose another baseName or remove it");
        }
      }
    }

    // One domain model for every repo, so the web app, the mobile app and the API agree on the
    // CRUD. Every type has templates (CrudBackend, CrudWeb, CrudMobile).
    DomainModel model =
        props.getCreateApp().isCrudTemplates() ? generator.domainModel(description) : null;
    boolean pair = types.contains(AppType.BACKEND) && multi;
    String contract =
        pair ? generator.contract(contractDescription(description, model), backendPort) : "";

    StringBuilder result = new StringBuilder();
    result.append("# App scaffolded: ").append(name).append("\n\n");
    if (chosen) {
      result.append("**Name:** chosen from the description (no baseName given)  \n");
    }
    result.append("**Backend port:** ").append(backendPort).append("  \n");
    if (pair) {
      result.append(
          contract.isBlank()
              ? "**API contract:** none — the planner's contract wasn't valid OpenAPI twice\n"
              : "**API contract:** `" + AppGenerator.CONTRACT_FILE + "` in each repo\n");
    }
    result.append(
        model == null
            ? props.getCreateApp().isCrudTemplates()
                ? "**CRUD templates:** not used — the entities couldn't be read from the"
                    + " description; the coder wrote every file\n"
                : ""
            : "**CRUD templates:** written by git-agent for "
                + model.entities().size()
                + " entities ("
                + String.join(
                    ", ", model.entities().stream().map(DomainModel.Entity::name).toList())
                + "); the coder wrote the rules and pages beyond them\n");
    result.append('\n');

    List<AppGenerator.Spec> specs = new ArrayList<>();
    for (AppType type : types) {
      String repoName = repoName(name, type, multi);
      specs.add(
          new AppGenerator.Spec(
              description,
              repoName,
              type,
              backendPort,
              contract,
              AppGenerator.javaPackage(repoName),
              // Run 68: the mobile app was given no model (left from before CrudMobile), so the
              // coder wrote all of it, with its own copies of the core's types and services.
              model));
    }
    List<ScaffoldResult> scaffolded = scaffoldAll(specs);
    for (int i = 0; i < specs.size(); i++) {
      appendRepoReport(result, specs.get(i), scaffolded.get(i));
    }

    return result.toString().strip();
  }

  /**
   * The description the contract is written from: with a domain model, the CRUD endpoints it fixes,
   * so the contract adds only what the app has beyond them.
   *
   * @param description what the app does
   * @param model its entities, or null
   * @return the description for the contract
   */
  static String contractDescription(String description, DomainModel model) {
    if (model == null) {
      return description;
    }
    return description
        + "\n\nEvery entity's CRUD is fixed: GET /api/<plural> (filters ?<ref>Id=), POST"
        + " /api/<plural> (201), GET, PUT and DELETE /api/<plural>/{id} (DELETE answers 204);"
        + " the JSON has id, the fields, and <ref>Id for each reference; errors are"
        + " {\"status\", \"message\"}. The entities:\n"
        + model.summary();
  }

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

  /**
   * Extracts the file paths from a numbered plan; see {@link AppGenerator#parsePlanPaths}.
   *
   * @param plan the Planner's numbered file list
   * @return distinct paths in plan order
   */
  static List<String> parsePlanPaths(String plan) {
    return AppGenerator.parsePlanPaths(plan);
  }

  static boolean isBinary(String path) {
    return AppGenerator.isBinary(path);
  }

  // ── Private helpers ───────────────────────────────────────────────────────

  static String repoName(String name, AppType type, boolean multi) {
    // A name that already ends in the suffix ("vet-clinic-app") isn't given it twice.
    return !multi || name.endsWith("-" + type.suffix) ? name : name + "-" + type.suffix;
  }

  /** {@code name}, or {@code name-2}, {@code name-3}, … : the first whose repos are all free. */
  private String freeName(String name, List<AppType> types) {
    boolean multi = types.size() > 1;
    for (int n = 1; n < 100; n++) {
      String candidate = n == 1 ? name : name + "-" + n;
      if (types.stream().noneMatch(t -> repoDir(repoName(candidate, t, multi)).exists())) {
        return candidate;
      }
    }
    throw new IllegalStateException("No free repo name for " + name);
  }

  private File repoDir(String repoName) {
    return GitRef.resolveInside(new File(props.getWorkspace(), "new"), repoName);
  }

  /**
   * Scaffolds each repo, all at the same time when {@code git-agent.create-app.parallel-types} is
   * on: while one app builds (npm, Gradle, layer checks), the other's files are written. The web
   * app and the API share only the contract, which is written first.
   */
  private List<ScaffoldResult> scaffoldAll(List<AppGenerator.Spec> specs) {
    Map<String, AppType> repos = new LinkedHashMap<>();
    specs.forEach(spec -> repos.put(spec.repoName(), spec.type()));
    // The web and mobile apps share one workspace repo (git-agent#5): they are scaffolded one after
    // the other (they share its node_modules) and committed together. Repos run in parallel.
    Map<String, List<AppGenerator.Spec>> groups = new LinkedHashMap<>();
    specs.forEach(
        spec -> groups.computeIfAbsent(spec.repoName(), k -> new ArrayList<>()).add(spec));
    java.util.function.Function<List<AppGenerator.Spec>, List<ScaffoldResult>> repo =
        group -> {
          List<ScaffoldResult> results =
              group.stream()
                  .map(spec -> scaffold(spec, AppDocs.sibling(spec.type(), repos)))
                  .toList();
          commit(group.get(0), results);
          return results;
        };
    List<List<ScaffoldResult>> done = new ArrayList<>();
    if (groups.size() == 1 || !props.getCreateApp().isParallelTypes()) {
      groups.values().forEach(group -> done.add(repo.apply(group)));
    } else {
      try (var pool = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
        List<java.util.concurrent.Future<List<ScaffoldResult>>> futures =
            groups.values().stream().map(group -> pool.submit(() -> repo.apply(group))).toList();
        for (java.util.concurrent.Future<List<ScaffoldResult>> future : futures) {
          done.add(future.get());
        }
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException("Interrupted while scaffolding", e);
      } catch (java.util.concurrent.ExecutionException e) {
        throw new IllegalStateException(e.getCause().getMessage(), e);
      }
    }
    // Back in the order the apps were asked for.
    Map<AppGenerator.Spec, ScaffoldResult> bySpec = new java.util.IdentityHashMap<>();
    List<List<AppGenerator.Spec>> grouped = new ArrayList<>(groups.values());
    for (int g = 0; g < grouped.size(); g++) {
      for (int i = 0; i < grouped.get(g).size(); i++) {
        bySpec.put(grouped.get(g).get(i), done.get(g).get(i));
      }
    }
    return specs.stream().map(bySpec::get).toList();
  }

  // One commit per repo: every app in it scaffolded and built.
  private void commit(AppGenerator.Spec first, List<ScaffoldResult> results) {
    File root = repoDir(first.repoName());
    boolean ok = results.stream().allMatch(r -> r.build().result().ok());
    git.run(root, "init", "--quiet", "-b", "main");
    git.run(root, "add", ".");
    git.run(
        root,
        "commit",
        "--quiet",
        "-m",
        "chore: initial scaffold — "
            + first.description()
            + " [git-agent]"
            + (ok ? "" : " [does-not-compile]"));
  }

  private ScaffoldResult scaffold(AppGenerator.Spec spec, String sibling) {
    log.info("CreateAppTool: scaffolding {} → {}", spec.type().label, spec.repoName());
    String repoName = spec.repoName();
    // A frontend is one app folder of the repo's npm workspace (git-agent#5); the API is its own
    // repo. Everything below works in repoDir, the app's folder, as for a single app.
    File root = repoDir(repoName);
    File repoDir =
        Workspace.isFrontend(spec.type()) ? new File(root, Workspace.appDir(spec.type())) : root;
    String contractBlock =
        spec.contract().isBlank()
            ? ""
            : "The REST API is fixed by this OpenAPI contract (openapi.yaml, already in the repo):\n"
                + spec.contract().strip()
                + "\n\n";

    // Stage 1: Plan
    log.info("CreateAppTool: planning {}", repoName);
    String plan =
        ToolSupport.chatProse(
            plannerModel,
            String.format(
                PLANNER_PREAMBLE,
                spec.type().label,
                spec.description(),
                repoName,
                generator.techNotes(spec),
                contractBlock));

    // Stage 2: Write the scaffold, then generate the plan's files layer by layer, compiling and
    // repairing each layer before the next (one call per planned file; a single call as fallback)
    Map<String, String> files = new LinkedHashMap<>(generator.starterFiles(spec));
    int scaffolded = files.size();
    if (!repoDir.mkdirs()) {
      throw new IllegalStateException("Cannot create " + repoDir);
    }
    if (Workspace.isFrontend(spec.type()) && !new File(root, "package.json").exists()) {
      AppGenerator.writeFiles(
          Workspace.rootFiles(repoName, props.getCreateApp().getWebCoverageMinimum()), root);
      Map<String, String> core = new LinkedHashMap<>();
      generator.coreFiles(spec).forEach((p, t) -> core.put(Workspace.CORE_DIR + "/" + p, t));
      if (core.isEmpty()) {
        core.put(Workspace.CORE_DIR + "/src/index.ts", "export {};\n");
      }
      AppGenerator.writeFiles(core, root);
    }
    AppGenerator.writeFiles(files, repoDir);
    generator.addProvidedFiles(repoDir, spec.type(), spec.contract());
    List<String> skipped = new ArrayList<>();
    List<String> layerNotes = new ArrayList<>();
    List<String> paths =
        AppGenerator.generationOrder(
            AppGenerator.parsePlanPaths(plan, repoName).stream()
                .map(path -> Workspace.inApp(spec.type(), path))
                .filter(java.util.Objects::nonNull)
                .map(path -> generator.placed(spec, path))
                .distinct()
                .toList());
    if (paths.isEmpty() && spec.model() != null) {
      log.info("CreateAppTool: no files beyond the CRUD templates for {}", repoName);
    } else if (paths.isEmpty()) {
      log.warn("CreateAppTool: no file paths in plan — falling back to single-call generation");
      String generated =
          ToolSupport.chat(
              coderModel,
              String.format(
                  CODER_PREAMBLE, spec.description(), repoName, generator.techNotes(spec), plan));
      parseFiles(LlmText.prose(generated)).forEach(files::putIfAbsent);
      AppGenerator.PROVIDED.forEach(files::remove);
    } else {
      List<String> todo = new ArrayList<>();
      for (String path : paths) {
        if (AppGenerator.PROVIDED.contains(path)
            || AppDocs.covers(path)
            || files.containsKey(path) && !generator.rewritable(spec, path)
            || generator.scaffolded(spec, path)) {
          continue;
        }
        if (isBinary(path)) {
          skipped.add(path);
        } else {
          todo.add(path);
        }
      }
      List<String> layer = new ArrayList<>();
      for (int i = 0; i < todo.size(); i++) {
        String path = todo.get(i);
        String content = generate(spec, plan, files, path);
        if (content.isBlank()) {
          skipped.add(path);
        } else {
          files.put(path, content);
          AppGenerator.writeFiles(Map.of(path, content), repoDir);
          layer.add(path);
        }
        boolean layerEnds =
            i == todo.size() - 1
                || !AppGenerator.layerName(todo.get(i + 1)).equals(AppGenerator.layerName(path));
        if (layerEnds && !layer.isEmpty()) {
          Set<String> pending = new HashSet<>(todo.subList(i + 1, todo.size()));
          layerNotes.addAll(
              generator
                  .checkLayer(spec, plan, repoDir, files, List.copyOf(layer), pending)
                  .notes());
          layer.clear();
        }
      }
    }

    // Stage 3: Write files
    int written = AppGenerator.writeFiles(files, repoDir);
    log.info("CreateAppTool: wrote {} files to {}", written, repoDir);
    // The scaffold's files are always written; nothing beyond them means the coder produced
    // nothing.
    if (written <= scaffolded && spec.model() == null) {
      GitWorkspace.deleteTree(root.toPath());
      throw new IllegalStateException(
          "The Coder produced no usable files for " + repoName + " — nothing was created");
    }
    generator.addProvidedFiles(repoDir, spec.type(), spec.contract());

    // Stage 4: Build, repairing what fails
    AppGenerator.BuildOutcome build = generator.buildAndRepair(spec, plan, repoDir, files);

    // Stage 5: README.md and CLAUDE.md, from the files as built (no model)
    AppGenerator.writeFiles(AppDocs.fresh(spec, files, sibling), repoDir);

    // The repo is committed once every app in it is done (scaffoldAll).
    return new ScaffoldResult(root.getAbsolutePath(), written, skipped, layerNotes, build);
  }

  /**
   * Writes one planned file: a test from the code it covers (written and compiled by now), any
   * other file from the plan; asked once more when the answer is empty (run 18: one empty answer
   * left SalaryRecordServiceImpl unwritten and five repair rounds couldn't recover).
   */
  private String generate(
      AppGenerator.Spec spec, String plan, Map<String, String> files, String path) {
    log.info("CreateAppTool: generating {}/{}", spec.repoName(), path);
    // A templated file the coder fills in (an entity's rules, the custom routes): rewritten
    // from its current content, keeping what other files call.
    String current = files.get(path);
    String task =
        current != null
            ? "Rewrite "
                + path
                + " to do what the plan and the description ask of it, keeping its package,"
                + " names and signatures, which other files use. Now write the complete content"
                + " of: "
                + path
            : AppGenerator.isTestFile(path)
                ? AppGenerator.testTask(path, files)
                : "Now write the complete content of: " + path;
    String content = generator.writeFile(spec, plan, files, path, task, current);
    if (content.isBlank()) {
      log.warn("CreateAppTool: empty answer for {}/{}; asking again", spec.repoName(), path);
      content = generator.writeFile(spec, plan, files, path, task, current);
    }
    if (AppGenerator.runaway(content)) {
      // Run 52: a 10-line API module came back as 1,400 lines of aliases and helpers, cut off
      // at the coder's token limit; the repair rounds never recovered from it.
      log.warn(
          "CreateAppTool: {}/{} came back {} lines long; asking again for a short one",
          spec.repoName(),
          path,
          content.lines().count());
      String shorter = generator.writeFile(spec, plan, files, path, task + SHORTER, current);
      if (!shorter.isBlank() && shorter.lines().count() < content.lines().count()) {
        content = shorter;
      }
    }
    return content;
  }

  private static final String SHORTER =
      "\n\nKeep it short: write only what the plan and the other files use, well under 300"
          + " lines, with no aliases, wrappers or helpers nothing calls.";

  private void appendRepoReport(
      StringBuilder result, AppGenerator.Spec spec, ScaffoldResult scaffolded) {
    String repoName = spec.repoName();
    result.append("## ").append(repoName).append(" (").append(spec.type().label).append(")\n\n");
    result.append("**Local path:** `").append(scaffolded.path()).append("`  \n");
    result.append("**Files written:** ").append(scaffolded.fileCount()).append("  \n");
    if (!scaffolded.skipped().isEmpty()) {
      result.append("**Not generated (binary or failed):** ");
      scaffolded.skipped().forEach(f -> result.append('`').append(f).append("` "));
      result.append("  \n");
    }
    if (!scaffolded.layerNotes().isEmpty()) {
      result.append("**Layer checks** (compiled and repaired as each layer was written):\n");
      scaffolded.layerNotes().forEach(n -> result.append("- ").append(n).append('\n'));
      result.append('\n');
    }
    result.append(scaffolded.build().report());
    result.append(BuildVerifier.failureSection(scaffolded.build().result()));
    result.append("\nRun it:\n```bash\n").append("cd ").append(scaffolded.path()).append('\n');
    result.append(
        switch (spec.type()) {
          case BACKEND -> "./gradlew bootRun   # http://localhost:" + spec.port() + "\n";
          case REACT ->
              "cd "
                  + Workspace.appDir(spec.type())
                  + "\nnpm install && npm run dev   # http://localhost:5173\n";
          case REACT_NATIVE ->
              "cd "
                  + Workspace.appDir(spec.type())
                  + "\nnpm install && npx expo start --ios   # the iOS Simulator\n";
        });
    result.append("```\n\nPush to a new remote:\n```bash\n");
    result.append("cd ").append(scaffolded.path()).append('\n');
    result
        .append("git remote add origin ")
        .append(props.getNewRepoUrlTemplate().replace("{name}", repoName))
        .append('\n');
    result.append("git push -u origin main\n");
    result.append("```\n\n");
  }

  // ── Result type ───────────────────────────────────────────────────────────

  private record ScaffoldResult(
      String path,
      int fileCount,
      List<String> skipped,
      List<String> layerNotes,
      AppGenerator.BuildOutcome build) {}
}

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

import com.lantz.gitagent.config.GitAgentProperties;
import com.lantz.gitagent.git.GitRef;
import com.lantz.gitagent.git.GitRunner;
import com.lantz.gitagent.tools.CreateAppTool.AppType;
import dev.langchain4j.model.ollama.OllamaChatModel;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

/**
 * MCP tool: {@code enhance_app}.
 *
 * <p>Changes an app {@code create_app} scaffolded under {@code {workspace}/new/}: adds what it
 * missed or redoes what it got wrong, from a plain-English change request. {@code name} is one repo
 * ({@code company-admin-api}) or the base name of a set ({@code company-admin}: every {@code -api},
 * {@code -web} and {@code -mobile} repo of it).
 *
 * <p>Pipeline:
 *
 * <ol>
 *   <li><b>Check</b> — each repo must be a git repo with no uncommitted changes (so a manual edit
 *       is never mixed into the tool's commit).
 *   <li><b>Contract</b> — if the repos share {@value AppGenerator#CONTRACT_FILE}, the planner
 *       updates it first when the change needs the API to change, and every repo gets the new one.
 *   <li><b>Plan</b> — per repo, the planner lists the files to change, create or delete, seeing
 *       every file's declarations.
 *   <li><b>Write</b> — the coder rewrites each planned file from its current content.
 *   <li><b>Build and repair</b> — as in {@code create_app}.
 *   <li><b>Commit</b> — one commit on the repo's current branch, tagged {@code [does-not-compile]}
 *       if the build still fails; the report gives the command to undo it.
 * </ol>
 */
@Component
public class EnhanceAppTool {

  private static final Logger log = LoggerFactory.getLogger(EnhanceAppTool.class);

  private static final Pattern SCAFFOLD_SUBJECT =
      Pattern.compile("^chore: initial scaffold — (.*?)(?: \\[git-agent\\].*)?$");

  private static final Pattern PROPERTIES_PORT = Pattern.compile("server\\.port\\s*[=:]\\s*(\\d+)");

  private static final Pattern LOCALHOST_PORT = Pattern.compile("localhost:(\\d{4,5})");

  private static final String CHANGE_PLAN = Prompts.text("enhance-app-tool/change-plan.txt");

  // What a frontend workspace's shared core needs for a change (git-agent#23).
  private static final String CORE_PLAN = Prompts.text("enhance-app-tool/core-plan.txt");

  private static final Pattern APPLICATION_CLASS =
      Pattern.compile("src/main/java/(.+)/\\w+Application\\.java");

  private static final String CHANGE_TASK =
      "Change requested: %s\n\nPlanned change for this file: %s\n\nWrite the complete %s: %s";

  private final GitRunner git;
  private final GitAgentProperties props;
  private final AppGenerator generator;
  private final OllamaChatModel plannerModel;

  /**
   * Creates the tool.
   *
   * @param git runs git in the app's repos
   * @param props git-agent configuration: the workspace and {@code git-agent.create-app.*}
   * @param generator writes files and runs the build check
   * @param plannerModel plans the change
   */
  public EnhanceAppTool(
      GitRunner git,
      GitAgentProperties props,
      AppGenerator generator,
      @Qualifier("plannerChatModel") OllamaChatModel plannerModel) {
    this.git = git;
    this.props = props;
    this.generator = generator;
    this.plannerModel = plannerModel;
  }

  /**
   * Changes an app scaffolded by {@code create_app}.
   *
   * @param name a repo under {@code new/}, or the base name of a {@code -api}/{@code -web}/{@code
   *     -mobile} set
   * @param change what to add or redo
   * @return markdown report: per repo, the plan, the build result, the commit and how to undo it
   */
  public String enhanceApp(String name, String change) {
    if (change == null || change.isBlank()) {
      throw new IllegalArgumentException("description is required");
    }
    String base = name == null ? "" : name.strip();
    if (!AppGenerator.REPO_NAME.matcher(base).matches()) {
      throw new IllegalArgumentException(
          "Invalid name '" + name + "': give the repo name create_app reported, e.g. todo-demo");
    }
    return enhance(base, repos(base), change);
  }

  /**
   * Enhances the given repos as one app (git-agent#11: clones of an app's repos in the apps
   * organization), the backend first, then commits on each one's current branch.
   *
   * @param name the app's name for the report
   * @param repos the repos' folders
   * @param change what to add or redo
   * @return markdown report, as {@link #enhanceApp}'s
   */
  public String enhanceRepos(String name, List<File> repos, String change) {
    if (change == null || change.isBlank()) {
      throw new IllegalArgumentException("description is required");
    }
    List<File> sorted = new ArrayList<>(repos);
    sorted.sort(
        (a, b) -> Boolean.compare(!a.getName().endsWith("-api"), !b.getName().endsWith("-api")));
    return enhance(name, appFolders(sorted), change);
  }

  private String enhance(String base, List<File> repos, String change) {
    for (File repo : repos) {
      if (!new File(repoRoot(repo), ".git").exists()) {
        throw new IllegalArgumentException(repo + " is not a git repository");
      }
      if (!git.run(repo, "status", "--porcelain").isBlank()) {
        throw new IllegalArgumentException(
            repo + " has uncommitted changes — commit or discard them first");
      }
    }

    String contract = sharedContract(repos);
    String description = appDescription(repos.get(0));
    String updated =
        contract.isBlank() ? "" : generator.updateContract(description, change, contract);
    boolean contractChanged = !contract.isBlank() && !updated.strip().equals(contract.strip());

    StringBuilder report = new StringBuilder("# App enhanced: ").append(base).append("\n\n");
    report.append("**Change:** ").append(change.strip()).append("  \n");
    if (!contract.isBlank()) {
      report
          .append("**API contract:** ")
          .append(contractChanged ? "updated in each repo" : "unchanged")
          .append("  \n");
    }
    report.append('\n');
    java.util.Set<File> coresDone = new java.util.HashSet<>();
    for (File repo : repos) {
      File root = repoRoot(repo);
      if (!root.equals(repo) && coresDone.add(root)) {
        updateCore(root, description, change, contractChanged ? updated : contract, report);
      }
      Map<String, AppType> others = new LinkedHashMap<>();
      repos.stream()
          .filter(other -> !other.equals(repo))
          .forEach(other -> others.put(other.getName(), type(other, Map.of())));
      enhanceRepo(
          repo,
          description,
          change,
          contractChanged ? updated : contract,
          contractChanged,
          AppDocs.sibling(type(repo, Map.of()), others),
          report);
    }
    return report.toString().strip();
  }

  /** The repos {@code name} means: that repo, or every suffixed repo of that base name. */
  private List<File> repos(String name) {
    File newDir = new File(props.getWorkspace(), "new");
    File single = GitRef.resolveInside(newDir, name);
    if (single.isDirectory()) {
      return appFolders(List.of(single));
    }
    List<File> found = new ArrayList<>();
    // -api, the workspace's -app (git-agent#5), and the -web / -mobile repos made before it.
    for (String suffix : List.of("api", "app", "web", "mobile")) {
      File dir = GitRef.resolveInside(newDir, name + "-" + suffix);
      if (dir.isDirectory()) {
        found.add(dir);
      }
    }
    found = appFolders(found);
    // The backend first: its changes are what the frontends call.
    found.sort(
        (a, b) -> Boolean.compare(!a.getName().endsWith("-api"), !b.getName().endsWith("-api")));
    if (found.isEmpty()) {
      String[] names = newDir.list();
      throw new IllegalArgumentException(
          "No app named '"
              + name
              + "' under "
              + newDir
              + (names == null || names.length == 0
                  ? " (it is empty)"
                  : " — there are: " + String.join(", ", sorted(names))));
    }
    return found;
  }

  /**
   * The repos with each frontend workspace (git-agent#5: {@code apps/*} next to {@code
   * packages/core}) replaced by its app folders, which are changed and built as single apps.
   */
  static List<File> appFolders(List<File> repos) {
    List<File> out = new ArrayList<>();
    for (File repo : repos) {
      File apps = new File(repo, "apps");
      File[] dirs = apps.listFiles(d -> new File(d, "package.json").isFile());
      if (new File(repo, Workspace.CORE_DIR).isDirectory() && dirs != null && dirs.length > 0) {
        java.util.Arrays.sort(dirs);
        out.addAll(List.of(dirs));
      } else {
        out.add(repo);
      }
    }
    return out;
  }

  private static List<String> sorted(String... names) {
    List<String> list = new ArrayList<>(Arrays.asList(names));
    list.sort(String::compareTo);
    return list;
  }

  /** The contract file of the first repo that has one, or {@code ""}. */
  private static String sharedContract(List<File> repos) {
    for (File repo : repos) {
      Path file = repo.toPath().resolve(AppGenerator.CONTRACT_FILE);
      if (Files.isRegularFile(file)) {
        try {
          return Files.readString(file);
        } catch (IOException e) {
          log.warn("EnhanceAppTool: could not read {}: {}", file, e.getMessage());
        }
      }
    }
    return "";
  }

  /**
   * Returns the package of the repo's {@code *Application.java} under {@code src/main/java}, or the
   * package create_app would choose for the repo name.
   *
   * @param repoName the repo
   * @param files the repo's files
   * @return the Java package
   */
  static String javaPackage(String repoName, Map<String, String> files) {
    for (String path : files.keySet()) {
      Matcher m = APPLICATION_CLASS.matcher(path);
      if (m.matches()) {
        return m.group(1).replace('/', '.');
      }
    }
    return AppGenerator.javaPackage(repoName);
  }

  /** The description from create_app's first commit, or the repo name. */
  // The oldest scaffold commit's description: an app published through a pull request
  // (git-agent#8, before git-agent#11) starts with an empty "Start …" commit.
  private String appDescription(File repo) {
    return git.run(repo, "log", "--reverse", "--format=%s")
        .lines()
        .map(SCAFFOLD_SUBJECT::matcher)
        .filter(Matcher::matches)
        .map(m -> m.group(1))
        .findFirst()
        .orElse("the application in repo " + repo.getName());
  }

  private void enhanceRepo(
      File repo,
      String description,
      String change,
      String contract,
      boolean contractChanged,
      @Nullable String sibling,
      StringBuilder report) {
    Map<String, String> files = generator.readFiles(repo);
    AppType type = type(repo, files);
    int port = port(files, contract);
    File root = repoRoot(repo);
    Map<String, String> core = root.equals(repo) ? null : coreFiles(root);
    AppGenerator.Spec spec =
        new AppGenerator.Spec(
            description,
            repoName(repo),
            type,
            port,
            contract,
            javaPackage(repo.getName(), files),
            null,
            core);
    String head = git.run(repo, "rev-parse", "--short", "HEAD").strip();
    report.append("## ").append(repoName(repo)).append(" (").append(type.label).append(")\n\n");
    report.append("**Local path:** `").append(repo.getAbsolutePath()).append("`  \n");
    if (type == AppType.BACKEND) {
      files = migrateToBoot4(repo, spec, files, report);
    }

    String contractBlock =
        contract.isBlank()
            ? ""
            : "API contract (" + AppGenerator.CONTRACT_FILE + "):\n" + contract.strip() + "\n\n";
    String plan =
        ToolSupport.chatProse(
            plannerModel,
            String.format(
                CHANGE_PLAN,
                description,
                repoName(repo),
                generator.techNotes(
                        type,
                        port,
                        spec.javaPackage(),
                        AppGenerator.bootVersion(
                            files, props.getCreateApp().getSpringBootVersion()))
                    + (core == null || core.isEmpty() ? "" : "\n\n" + Workspace.notes(core, type)),
                contractBlock,
                change.strip(),
                AppGenerator.filesContext(files, "", AppGenerator.CONTEXT_BUDGET_CHARS, change)));
    List<AppGenerator.Action> actions =
        AppGenerator.parseActions(plan, repoName(repo)).stream()
            .map(
                a -> {
                  String path = Workspace.inApp(type, a.path());
                  return path == null ? null : new AppGenerator.Action(path, a.delete());
                })
            .filter(java.util.Objects::nonNull)
            .toList();
    log.info("EnhanceAppTool: {} — {} planned file(s)", repo.getName(), actions.size());

    if (actions.isEmpty() && !contractChanged) {
      report.append("No changes planned for this repo.\n\n");
      return;
    }

    if (contractChanged) {
      generator.addProvidedFiles(repo, type, contract);
    }
    List<String> changed = new ArrayList<>();
    for (AppGenerator.Action action : actions) {
      String path = action.path();
      if (action.delete()) {
        files.remove(path);
        if (AppGenerator.delete(repo, path)) {
          changed.add("DELETE " + path);
        }
        continue;
      }
      String current = files.get(path);
      String task =
          String.format(
              CHANGE_TASK,
              change.strip(),
              AppGenerator.planLine(plan, path),
              current == null ? "content of the new file" : "new content of",
              path);
      String content = generator.writeFile(spec, plan, files, path, task, current);
      if (!content.isBlank()) {
        files.put(path, content);
        if (AppGenerator.writeFiles(Map.of(path, content), repo) == 1) {
          changed.add(path);
        }
      }
    }

    AppGenerator.BuildOutcome build = generator.buildAndRepair(spec, plan, repo, files);
    if (git.run(repo, "status", "--porcelain").isBlank()) {
      report.append("The planned changes left every file as it was; nothing committed.\n\n");
      return;
    }
    // The docs' generated blocks follow the change (written whole if the app has none yet).
    AppGenerator.writeFiles(AppDocs.docs(spec, files, sibling), repo);
    git.run(repo, "add", "-A");
    git.run(
        repo,
        "commit",
        "--quiet",
        "-m",
        "feat: "
            + change.strip()
            + " [git-agent]"
            + (build.result().ok() ? "" : " [does-not-compile]"));
    String commit = git.run(repo, "rev-parse", "--short", "HEAD").strip();

    report.append("**Planned:**\n\n").append(plan.strip()).append("\n\n");
    if (!changed.isEmpty()) {
      report.append("**Written:** ");
      changed.forEach(f -> report.append('`').append(f).append("` "));
      report.append("  \n");
    }
    report.append(build.report());
    report.append("**Commit:** `").append(commit).append("` on the current branch  \n");
    report.append(BuildVerifier.failureSection(build.result()));
    report.append("\nSee or undo it:\n```bash\ncd ").append(repo.getAbsolutePath()).append('\n');
    report.append("git show --stat ").append(commit).append('\n');
    report.append("git reset --hard ").append(head).append("   # undo\n```\n\n");
  }

  /**
   * Changes a frontend workspace's shared core for the change, before its apps (git-agent#23): the
   * apps import {@code @app/core} and can't write it, so a new field has to reach its types (and
   * labels, samples, API modules) here. The planner lists the core files the change needs, the
   * coder rewrites each; the apps' builds check the core, and their commits include it.
   *
   * @param root the workspace repo
   * @param description what the app does
   * @param change what to add or redo
   * @param contract the API contract the apps will follow (updated if the change updated it)
   * @param report the report, which gets a section on the core
   */
  void updateCore(
      File root, String description, String change, String contract, StringBuilder report) {
    Map<String, String> core = coreFiles(root);
    if (core.isEmpty()) {
      return;
    }
    String contractBlock =
        contract.isBlank()
            ? ""
            : "API contract (" + AppGenerator.CONTRACT_FILE + "):\n" + contract.strip() + "\n\n";
    String plan =
        ToolSupport.chatProse(
            plannerModel,
            String.format(
                CORE_PLAN,
                description,
                contractBlock,
                change.strip(),
                AppGenerator.filesContext(core, "", AppGenerator.CONTEXT_BUDGET_CHARS, change)));
    List<String> paths =
        AppGenerator.parseActions(plan).stream()
            .filter(a -> !a.delete())
            .map(a -> a.path().replaceFirst("^" + Workspace.CORE_DIR + "/", ""))
            .filter(Workspace::inCore)
            .distinct()
            .toList();
    report.append("## ").append(root.getName()).append(": shared core (`");
    report.append(Workspace.CORE_DIR).append("`)\n\n");
    if (paths.isEmpty()) {
      report.append("No changes planned for the core.\n\n");
      return;
    }
    AppGenerator.Spec spec =
        new AppGenerator.Spec(description, root.getName(), AppType.REACT, 0, contract, null);
    File coreDir = new File(root, Workspace.CORE_DIR);
    List<String> written = new ArrayList<>();
    for (String path : paths) {
      String current = core.get(path);
      String task =
          String.format(
              CHANGE_TASK,
              change.strip(),
              AppGenerator.planLine(plan, path),
              current == null ? "content of the new file" : "new content of",
              path);
      String content = generator.writeCoreFile(spec, plan, core, path, task, current);
      if (!content.isBlank() && AppGenerator.writeFiles(Map.of(path, content), coreDir) == 1) {
        core.put(path, content);
        written.add(path);
      }
    }
    log.info("EnhanceAppTool: {} core — {} file(s) written", root.getName(), written.size());
    report.append("**Planned:**\n\n").append(plan.strip()).append("\n\n");
    report.append("**Written:** ");
    written.forEach(f -> report.append('`').append(f).append("` "));
    report.append(" \nChecked by each app's build below, and committed with it.\n\n");
  }

  /** A workspace's core files as they are, paths relative to the core's folder. */
  private Map<String, String> coreFiles(File root) {
    File coreDir = new File(root, Workspace.CORE_DIR);
    Map<String, String> core = new LinkedHashMap<>();
    if (coreDir.isDirectory()) {
      generator
          .readFiles(coreDir)
          .forEach(
              (p, t) -> {
                if (Workspace.inCore(p)) {
                  core.put(p, t);
                }
              });
    }
    return core;
  }

  /**
   * Moves a backend generated on Spring Boot 3 to the Boot version create_app now uses (4.x),
   * before the enhancement and in a commit of its own: {@link BootMigration} rewrites the build
   * file and the Java files, and the app is built with only the model-free fixes. A passing build
   * is committed; a failing one is undone, and the app is enhanced on Boot 3 as before.
   *
   * @param repo the app's repo
   * @param spec the app
   * @param files the app's files
   * @param report the report, which gets a line on what happened
   * @return the files to enhance: migrated, or as they were
   */
  Map<String, String> migrateToBoot4(
      File repo, AppGenerator.Spec spec, Map<String, String> files, StringBuilder report) {
    String target = props.getCreateApp().getSpringBootVersion();
    String from = AppGenerator.bootVersion(files, null);
    Map<String, String> migrated = BootMigration.migrate(files, target);
    if (migrated.isEmpty()) {
      return files;
    }
    Map<String, String> next = new LinkedHashMap<>(files);
    next.putAll(migrated);
    AppGenerator.writeFiles(migrated, repo);
    AppGenerator.BuildOutcome build = generator.buildWithoutModel(spec, repo, next);
    if (!build.result().ok()) {
      git.run(repo, "reset", "--hard", "--quiet");
      git.run(repo, "clean", "-fd", "--quiet");
      log.info(
          "EnhanceAppTool: {} stays on Spring Boot {}: {}", repo.getName(), from, build.notes());
      report
          .append("**Spring Boot:** stays on ")
          .append(from)
          .append(": the move to ")
          .append(target)
          .append(" didn't build without a model (")
          .append(String.join("; ", build.notes()))
          .append("), so it was undone.  \n");
      return generator.readFiles(repo);
    }
    git.run(repo, "add", "-A");
    git.run(
        repo,
        "commit",
        "--quiet",
        "-m",
        "build: Spring Boot " + from + " → " + target + " [git-agent]");
    String commit = git.run(repo, "rev-parse", "--short", "HEAD").strip();
    report
        .append("**Spring Boot:** moved from ")
        .append(from)
        .append(" to ")
        .append(target)
        .append(" in `")
        .append(commit)
        .append("` (")
        .append(migrated.size())
        .append(migrated.size() == 1 ? " file" : " files")
        .append("; ")
        .append(build.result().summary())
        .append(").  \n");
    return generator.readFiles(repo);
  }

  /** The repo a folder belongs to: itself, or for a workspace's app folder the repo around it. */
  static File repoRoot(File repo) {
    File parent = repo.getParentFile();
    return parent != null && "apps".equals(parent.getName()) && parent.getParentFile() != null
        ? parent.getParentFile()
        : repo;
  }

  /** A repo's name; for a workspace's app folder ({@code <repo>/apps/web}), the repo's. */
  static String repoName(File repo) {
    return repoRoot(repo).getName();
  }

  /** The repo's type: from its suffix, else from its build files. */
  static AppType type(File repo, Map<String, String> files) {
    // A workspace's app folder (git-agent#5): apps/web, apps/mobile.
    if ("apps".equals(repo.getParentFile() == null ? "" : repo.getParentFile().getName())) {
      return "mobile".equals(repo.getName()) ? AppType.REACT_NATIVE : AppType.REACT;
    }
    // The suffixes of repos made before the workspace (git-agent#5) and the API's.
    for (Map.Entry<String, AppType> s :
        Map.of("-api", AppType.BACKEND, "-web", AppType.REACT, "-mobile", AppType.REACT_NATIVE)
            .entrySet()) {
      if (repo.getName().endsWith(s.getKey())) {
        return s.getValue();
      }
    }
    if (files.containsKey("build.gradle.kts") || files.containsKey("build.gradle")) {
      return AppType.BACKEND;
    }
    String pkg = files.getOrDefault("package.json", "");
    return pkg.contains("\"expo\"") ? AppType.REACT_NATIVE : AppType.REACT;
  }

  /**
   * The backend port: application.properties, else the contract or Vite proxy, else the default.
   */
  private int port(Map<String, String> files, String contract) {
    String properties = files.getOrDefault("src/main/resources/application.properties", "");
    Matcher m = PROPERTIES_PORT.matcher(properties);
    if (m.find()) {
      return Integer.parseInt(m.group(1));
    }
    for (String text : List.of(contract, files.getOrDefault("vite.config.ts", ""))) {
      Matcher l = LOCALHOST_PORT.matcher(text);
      if (l.find()) {
        return Integer.parseInt(l.group(1));
      }
    }
    return props.getCreateApp().getDefaultPort();
  }
}

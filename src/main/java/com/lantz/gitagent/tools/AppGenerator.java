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

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.json.JsonReadFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.lantz.gitagent.config.GitAgentProperties;
import com.lantz.gitagent.git.GitRef;
import com.lantz.gitagent.git.GitRunner;
import com.lantz.gitagent.status.AgentMeters;
import com.lantz.gitagent.tools.CreateAppTool.AppType;
import com.lantz.gitagent.util.LlmText;
import dev.langchain4j.model.ollama.OllamaChatModel;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/**
 * The machinery {@code create_app} and {@code enhance_app} share: writing one file with the coder,
 * the shared OpenAPI contract, the files git-agent provides itself (Gradle wrapper, contract,
 * {@code .gitignore}), and the build check with repair rounds.
 *
 * <p>Why each part exists (from the 2026-11-12 company-admin run, where neither generated app
 * built): files are written one model call at a time, so names drift between files (controller vs
 * service methods, frontend vs backend paths, imports vs exports). Every coder prompt therefore
 * carries the declarations of all other files, the build runs before the commit, and its errors go
 * to the planner, which names the files to fix, create or delete, then to the coder.
 */
@Component
public class AppGenerator {

  private static final Logger log = LoggerFactory.getLogger(AppGenerator.class);

  /** Delimiter before a file path in multi-file output and in prompt context. */
  static final String FILE_MARKER = "=== FILE: ";

  /** Delimiter after a file's content in multi-file output and in prompt context. */
  static final String END_MARKER = "=== END ===";

  /** The shared API contract, at the root of each repo of a frontend + backend pair. */
  static final String CONTRACT_FILE = "openapi.yaml";

  /** Characters of other files' text and declarations included in one coder prompt. */
  static final int CONTEXT_BUDGET_CHARS = 40_000;

  /** Minimum context budget, whatever the contract and current file take. */
  static final int MIN_CONTEXT_CHARS = 8_000;

  /** Declaration lines kept per file in the outline section. */
  static final int OUTLINE_LINES = 40;

  /** A file larger than this is not read back into prompts ({@code enhance_app}). */
  static final int MAX_FILE_CHARS = 200_000;

  /** Valid repo names: letters, digits, {@code .}, {@code _}, {@code -}; no leading punctuation. */
  static final Pattern REPO_NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,99}");

  /** Files git-agent writes itself; the coder never writes them. */
  static final Set<String> PROVIDED =
      Set.of(
          "gradlew",
          "gradlew.bat",
          "gradle/wrapper/gradle-wrapper.jar",
          "gradle/wrapper/gradle-wrapper.properties",
          CONTRACT_FILE);

  /** Lines every generated repo's {@code .gitignore} must have: the builds run in the repo. */
  static final List<String> IGNORED =
      List.of(
          ".gradle/", "build/", "node_modules/", "dist/", ".expo/", "out/", ".idea/", ".DS_Store");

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

  /** Files never read back into prompts: lock files are long and say nothing about the code. */
  private static final Set<String> NOT_READ = Set.of("package-lock.json", "yarn.lock");

  /**
   * {@code 3. path/to/file.ext — description} (or {@code path: description}), with optional
   * backticks or bold around the path.
   */
  /** Top-level folders that hold another part of the app, never this repo's own files. */
  private static final Set<String> OTHER_PARTS =
      Set.of("frontend", "backend", "web", "client", "ui", "server", "api", "mobile");

  /**
   * A line holding nothing but one XML-style tag ({@code </parameter>}) or a lone {@code <} or
   * {@code >}: debris of the model's own markup.
   */
  private static final Pattern STRAY_TAG =
      Pattern.compile("^\\s*(?:</?[A-Za-z][\\w:-]*>|[<>])\\s*$");

  /**
   * Files that can start or end with a bare tag line. A JSX/TSX module can't: its JSX sits inside
   * an expression ending in {@code )} or {@code ;}.
   */
  private static final Set<String> MARKUP_EXTENSIONS =
      Set.of("html", "htm", "xml", "xhtml", "svg", "vue", "md", "mdx");

  private static final Pattern PLAN_LINE =
      Pattern.compile("^\\s*\\d+[.)]\\s+[`*]*([\\w@.+/\\[\\]()-]+?)[`*]*:?(?:\\s+.*)?$");

  /** {@code 3. DELETE path — why}. */
  private static final Pattern DELETE_LINE =
      Pattern.compile(
          "^\\s*\\d+[.)]\\s+[`*]*DELETE[`*]*:?\\s+[`*]*([\\w@.+/\\[\\]()-]+?)[`*]*:?(?:\\s+.*)?$",
          Pattern.CASE_INSENSITIVE);

  private static final Pattern GRADLE_VERSION = Pattern.compile("gradle-([0-9][0-9.]*)-");

  private static final String WRAPPER_RESOURCES = "create-app/";

  // ── Prompts ───────────────────────────────────────────────────────────────

  private static final String FILE_PROMPT =
      "You are a senior software engineer working on one file of an application.\n\n"
          + "App description: %s\n"
          + "Repo name: %s\n"
          + "Tech stack: %s\n\n"
          + "%s"
          + "Plan:\n%s\n\n"
          + "%s"
          + "%s"
          + "%s\n\n"
          + "%s";

  // How a whole-file answer must look (FILE_PROMPT's closing).
  private static final String WHOLE_FILE = Prompts.text("app-generator/whole-file.txt");

  // How an edit answer must look (FILE_PROMPT's closing for a repair by edits).
  private static final String EDITS =
      "Change only what the errors need in %s and keep the rest of it as it is.\n"
          + EditBlocks.PROMPT_FORMAT;

  private static final String CONTRACT_PROMPT = Prompts.text("app-generator/contract-prompt.txt");

  private static final String CONTRACT_UPDATE_PROMPT =
      "You maintain the OpenAPI contract shared by an application's backend and frontend.\n\n"
          + "App description: %s\n\n"
          + "Change requested: %s\n\n"
          + "Current contract (openapi.yaml):\n%s\n\n"
          + "If the change needs the API to change, output the complete updated contract as YAML "
          + "(no explanation, no markdown fences), keeping everything the change does not touch. "
          + "If the API does not need to change, output exactly: UNCHANGED";

  private static final String NAME_PROMPT =
      "Suggest a short git repository name for this application: two to four lowercase words "
          + "joined by hyphens, at most 30 characters. Output ONLY the name.\n\n"
          + "Application: %s";

  private static final String REPAIR_PLAN = Prompts.text("app-generator/repair-plan.txt");

  private static final String REPAIR_TASK =
      "The build failed. Build output (end):\n%s\n\n"
          + "Fix for this file: %s\n\n"
          + "Write the complete corrected content of: %s";

  private static final String TEST_REPAIR_TASK = Prompts.text("app-generator/test-repair-task.txt");

  /**
   * Most tests asked for per test file. Run 36's web app had 357 tests in 20 files, about 67000
   * tokens (over half an hour of the coder), and 104 of them failed.
   */
  static final int MAX_TESTS_PER_FILE = 6;

  private static final String TEST_TASK =
      Prompts.text(
          "app-generator/test-task.txt",
          java.util.Map.of("MAX_TESTS_PER_FILE", String.valueOf(MAX_TESTS_PER_FILE)));

  // ── Types ─────────────────────────────────────────────────────────────────

  /**
   * The app a file belongs to.
   *
   * @param description what the app does
   * @param repoName the repo's name
   * @param type its stack
   * @param port the backend's port
   * @param contract the shared OpenAPI contract, or {@code ""}
   * @param javaPackage the backend's package, or {@code null}
   * @param model the domain model the CRUD templates were written from, or {@code null}
   * @param core a frontend workspace's core as it is on disk (enhance_app, git-agent#23), paths
   *     relative to {@link Workspace#CORE_DIR}, or {@code null} for the templates' core
   * @param llmClient whether git-agent writes the backend's {@link LlmClient} (a new API whose
   *     description calls a chat completions API)
   */
  record Spec(
      String description,
      String repoName,
      AppType type,
      int port,
      String contract,
      @Nullable String javaPackage,
      @Nullable DomainModel model,
      @Nullable Map<String, String> core,
      boolean llmClient) {

    /** An app without git-agent's LLM client. */
    Spec(
        String description,
        String repoName,
        AppType type,
        int port,
        String contract,
        @Nullable String javaPackage,
        @Nullable DomainModel model,
        @Nullable Map<String, String> core) {
      this(description, repoName, type, port, contract, javaPackage, model, core, false);
    }

    /** An app whose CRUD the coder writes too (no domain model). */
    Spec(
        String description,
        String repoName,
        AppType type,
        int port,
        String contract,
        @Nullable String javaPackage) {
      this(description, repoName, type, port, contract, javaPackage, null, null);
    }

    /** An app written from a domain model, its core from the templates. */
    Spec(
        String description,
        String repoName,
        AppType type,
        int port,
        String contract,
        @Nullable String javaPackage,
        @Nullable DomainModel model) {
      this(description, repoName, type, port, contract, javaPackage, model, null);
    }

    /**
     * The base Java package of a backend.
     *
     * @return {@link #javaPackage}, which a backend always has
     */
    String backendPackage() {
      return Objects.requireNonNull(javaPackage, "a backend has a package");
    }
  }

  /**
   * One planned file action.
   *
   * @param path repo-relative path
   * @param delete {@code true} to delete the file, {@code false} to write it
   */
  record Action(String path, boolean delete) {}

  /**
   * The result of the build check and its repair rounds.
   *
   * @param result the last build's result
   * @param rounds repair rounds run
   * @param touched files written or deleted by the repairs (and kept), in order
   * @param notes one line per build: what it reached, and what each round did
   */
  record BuildOutcome(
      BuildVerifier.Result result,
      int rounds,
      List<String> touched,
      List<String> notes,
      String dependencies) {

    /**
     * An outcome without a dependencies line.
     *
     * @param result the last build's result
     * @param rounds repair rounds run
     * @param touched files the repairs touched
     * @param notes one line per build
     */
    BuildOutcome(
        BuildVerifier.Result result, int rounds, List<String> touched, List<String> notes) {
      this(result, rounds, touched, notes, "");
    }

    /**
     * Whether the build passed only after repair rounds dropped test cases or whole test files that
     * kept failing (git-agent#34): a pass, but not the pass the tests were written for. Every round
     * note that names a drop says "dropped ".
     *
     * @return true when the build passed and a round dropped tests
     */
    boolean passedWithTestsDropped() {
      return result.status() == BuildVerifier.Status.PASSED
          && notes.stream().anyMatch(n -> n.contains(DROPPED));
    }

    /**
     * The outcome label for the metrics and the report: the build's status, or {@code
     * PASSED_WITH_TESTS_DROPPED} so the pass rate counts only builds that kept their tests.
     *
     * @return the label
     */
    String outcomeLabel() {
      return passedWithTestsDropped() ? "PASSED_WITH_TESTS_DROPPED" : result.status().name();
    }

    /**
     * Returns the report lines: the build summary, the repairs, and the build output on failure.
     *
     * @return markdown
     */
    String report() {
      StringBuilder sb = new StringBuilder(result.summary());
      if (rounds > 0) {
        sb.append(" after ")
            .append(rounds)
            .append(rounds == 1 ? " repair round" : " repair rounds");
        if (!touched.isEmpty()) {
          sb.append(" (");
          touched.forEach(f -> sb.append('`').append(f).append("` "));
          sb.setLength(sb.length() - 1);
          sb.append(')');
        }
      }
      sb.append("  \n");
      if (passedWithTestsDropped()) {
        sb.append("\n**Passed with tests dropped:** the build is green because failing tests were")
            .append(" removed, so the app is less tested than its spec asked for.\n");
      }
      if (rounds > 0 && !notes.isEmpty()) {
        sb.append("\nRepair rounds:\n");
        notes.forEach(n -> sb.append("- ").append(n).append('\n'));
      }
      if (!dependencies.isEmpty()) {
        sb.append("\n**Optional dependencies:** ").append(dependencies).append('\n');
      }
      return sb.toString();
    }
  }

  /** What every repair note that drops a failing test says; {@link BuildOutcome} looks for it. */
  static final String DROPPED = "dropped ";

  // ── Fields ────────────────────────────────────────────────────────────────

  private final GitRunner git;
  private final GitAgentProperties props;
  private final BuildVerifier verifier;
  private final OllamaChatModel plannerModel;
  private final OllamaChatModel coderModel;
  private final OllamaChatModel repairCoderModel;
  private final OllamaChatModel escalationModel;
  private final ImportFixer importFixer;

  /**
   * Creates the generator.
   *
   * @param git runs git in generated repos
   * @param props git-agent configuration ({@code git-agent.create-app.*})
   * @param verifier runs the app builds
   * @param plannerModel designs plans, contracts and repairs
   * @param coderModel writes files
   */
  public AppGenerator(
      GitRunner git,
      GitAgentProperties props,
      BuildVerifier verifier,
      OllamaChatModel plannerModel,
      OllamaChatModel coderModel) {
    this(git, props, verifier, plannerModel, coderModel, coderModel, plannerModel);
  }

  /**
   * Creates the generator with a separate coder for repair rounds and a model to escalate to.
   *
   * @param git runs git in generated repos
   * @param props git-agent configuration ({@code git-agent.create-app.*})
   * @param verifier runs the app builds
   * @param plannerModel designs plans, contracts and repairs
   * @param coderModel writes files
   * @param repairCoderModel rewrites files in repair rounds (thinking on)
   * @param escalationModel diagnoses a round after one that made the build worse
   */
  @org.springframework.beans.factory.annotation.Autowired
  public AppGenerator(
      GitRunner git,
      GitAgentProperties props,
      BuildVerifier verifier,
      @Qualifier("plannerChatModel") OllamaChatModel plannerModel,
      @Qualifier("coderChatModel") OllamaChatModel coderModel,
      @Qualifier("repairCoderChatModel") OllamaChatModel repairCoderModel,
      @Qualifier("escalationChatModel") OllamaChatModel escalationModel) {
    this.git = git;
    this.props = props;
    this.verifier = verifier;
    this.plannerModel = plannerModel;
    this.coderModel = coderModel;
    this.repairCoderModel = repairCoderModel;
    this.escalationModel = escalationModel;
    this.importFixer = new ImportFixer(this::testClasspath);
  }

  // Milliseconds now, for the repair budget; tests replace it.
  private java.util.function.LongSupplier clock = System::currentTimeMillis;

  /**
   * Replaces the clock the repair budget reads ({@code git-agent.create-app.repair-minutes}).
   *
   * @param clock milliseconds now
   */
  void setClock(java.util.function.LongSupplier clock) {
    this.clock = clock;
  }

  // ── Stack ─────────────────────────────────────────────────────────────────

  /**
   * Returns the tech-stack notes given to the planner and coder for a type.
   *
   * @param type the app type
   * @param port the backend's port
   * @return the notes
   */
  String techNotes(Spec spec) {
    String notes =
        techNotes(spec.type(), spec.port(), spec.javaPackage())
            + (spec.llmClient()
                ? " " + LlmClient.notes(spec.backendPackage(), spec.description())
                : "");
    if (spec.model() == null) {
      // enhance_app's frontends: the workspace's core as it is (git-agent#23).
      return spec.core() == null || spec.core().isEmpty() || !Workspace.isFrontend(spec.type())
          ? notes
          : notes + "\n\n" + Workspace.notes(spec.core(), spec.type());
    }
    return notes
        + "\n\n"
        + switch (spec.type()) {
          case BACKEND -> CrudBackend.notes(spec.model(), spec.backendPackage());
          case REACT ->
              CrudWeb.notes(spec.model()) + "\n\n" + Workspace.notes(coreFiles(spec), spec.type());
          case REACT_NATIVE ->
              CrudMobile.notes(spec.model())
                  + "\n\n"
                  + Workspace.notes(coreFiles(spec), spec.type());
        };
  }

  String techNotes(AppType type, int port, @Nullable String javaPackage) {
    return techNotes(type, port, javaPackage, props.getCreateApp().getSpringBootVersion());
  }

  /**
   * The stack notes for an app on a given Spring Boot version: enhance_app passes the version in
   * the app's own build file, so an app generated on Boot 3.5 isn't told it is on Boot 4.
   *
   * @param type the app type
   * @param port the backend port
   * @param javaPackage the base Java package
   * @param bootVersion the app's Spring Boot version
   * @return the notes
   */
  String techNotes(
      AppType type, int port, @Nullable String javaPackage, @Nullable String bootVersion) {
    String scaffold = Scaffolds.notes(type, scaffoldValues("", port, javaPackage));
    return stackNotes(type, port, javaPackage, bootVersion)
        + (scaffold.isEmpty() ? "" : " " + scaffold);
  }

  private static final Pattern BOOT_PLUGIN_VERSION =
      Pattern.compile("org\\.springframework\\.boot[\"']\\)?\\s*version\\s*[\"']([^\"']+)[\"']");

  /**
   * Returns the Spring Boot version a backend's build file names.
   *
   * @param files the app's files, by path
   * @param fallback what to return when the build file names none
   * @return the version, or {@code fallback}
   */
  static @Nullable String bootVersion(Map<String, String> files, @Nullable String fallback) {
    for (String build : List.of("build.gradle.kts", "build.gradle")) {
      Matcher m = BOOT_PLUGIN_VERSION.matcher(files.getOrDefault(build, ""));
      if (m.find()) {
        return m.group(1);
      }
    }
    return fallback;
  }

  /**
   * Whether a Spring Boot version is on the Boot 4 line (or later).
   *
   * @param bootVersion a version such as {@code 4.2.0}
   * @return true from 4 on
   */
  static boolean isBoot4(@Nullable String bootVersion) {
    Matcher m = Pattern.compile("^(\\d+)\\.").matcher(bootVersion == null ? "" : bootVersion);
    return m.find() && Integer.parseInt(m.group(1)) >= 4;
  }

  /**
   * What changed in Spring Boot 4 that models trained on Boot 3 get wrong: the test slices moved to
   * their own packages, {@code @MockBean} is gone and JSON is Jackson 3.
   */
  static final String BOOT4_NOTES =
      " This is Spring Boot 4, not 3: @WebMvcTest and @AutoConfigureMockMvc are in"
          + " org.springframework.boot.webmvc.test.autoconfigure, @DataJpaTest is in"
          + " org.springframework.boot.data.jpa.test.autoconfigure, but MockMvc itself did not"
          + " move: MockMvcRequestBuilders (get, post, put, delete) is still in"
          + " org.springframework.test.web.servlet.request and MockMvcResultMatchers (status,"
          + " jsonPath) in org.springframework.test.web.servlet.result; mock a bean with @MockitoBean"
          + " (org.springframework.test.context.bean.override.mockito.MockitoBean), never"
          + " @MockBean; test the API with MockMvc, not TestRestTemplate. JSON is Jackson 3:"
          + " ObjectMapper is tools.jackson.databind.ObjectMapper and its exceptions are"
          + " tools.jackson.core.JacksonException (unchecked; there is no JsonProcessingException),"
          + " while the annotations (@JsonIgnore, @JsonFormat, ...) stay in"
          + " com.fasterxml.jackson.annotation. java.time values are ISO strings by default.";

  private String stackNotes(
      AppType type, int port, @Nullable String javaPackage, @Nullable String bootVersion) {
    GitAgentProperties.CreateApp cfg = props.getCreateApp();
    return switch (type) {
      case REACT ->
          "Vite 8 + React 19 + TypeScript (strict). Functional components and React hooks. Import"
              + " src/ modules with the @/ alias or relative paths. Use named exports (export"
              + " function Name) and import them by name. Every package you import is in package.json,"
              + " and every local module you import is a file in the plan. Style with CSS modules"
              + " unless the description names a UI library: a stylesheet imported as an object"
              + " (import styles from './Card.module.css') is named *.module.css, and in tests its"
              + " class names are the ones written in it. Keep styles short: src/index.css (under"
              + " 120 lines) styles the layout, colours, buttons, forms and tables for the whole"
              + " app; a component's .module.css holds only what is particular to it (under 40"
              + " lines), and a component with nothing particular has none. devDependencies hold only what"
              + " the build and the tests need: no linters or formatters; with @testing-library/react"
              + " 16 also list its peer @testing-library/dom (screen, waitFor and within come from"
              + " it). Interfaces and type aliases exist only at compile time: never use one as a"
              + " value (no instanceof, no new); a catch variable is unknown, so narrow it before"
              + " reading a field. React 19's types: there is no global JSX namespace, so write"
              + " no JSX.Element return types (leave them out, or import type { ReactNode } from"
              + " 'react'); useRef takes an argument (useRef<HTMLInputElement>(null)); a ref is"
              + " an ordinary prop, so no forwardRef; function components have no defaultProps"
              + " (use default parameter values). React Router 8: import everything from"
              + " react-router (BrowserRouter, Routes, Route, Link, NavLink, useNavigate,"
              + " useParams, MemoryRouter); there is no react-router-dom package, never import"
              + " or list it. TypeScript 7: a tsconfig has no baseUrl (removed) and its paths"
              + " start with ./ (\"@/*\": [\"./src/*\"]). A custom hook keeps a function argument (a fetcher, a"
              + " callback) in a useRef, never in a dependency array: callers pass a new arrow each"
              + " render. A test of a page that reads useParams renders it on its route: <MemoryRouter"
              + " initialEntries={['/items/1']}><Routes><Route path=\"/items/:id\" element={<Page"
              + " />} /></Routes></MemoryRouter>. Alerts and statuses take no accessible name from"
              + " their text: find them with getByText or getByRole('alert') plus"
              + " toHaveTextContent. A mock that stands in for a slow call resolves within 50 ms:"
              + " waitFor and findBy give up after 1000 ms. A form whose submit handler checks"
              + " the input itself is <form noValidate onSubmit={submit}>: jsdom, like a browser,"
              + " won't submit a form with an invalid required or min field, so its checks never"
              + " run. A test of a page that loads data awaits the loaded data (await"
              + " screen.findByText(...) or findByDisplayValue) before it types or clicks."
              + " The Vite dev server runs on"
              + " port 5173 and proxies /api to the backend at http://localhost:"
              + port
              + ".";
      case REACT_NATIVE ->
          "Expo SDK 58 + React Native + TypeScript (strict). Functional components and React"
              + " hooks; React Native components only (View, Text, FlatList, Pressable,"
              + " TextInput, StyleSheet), no HTML elements and no CSS files. Expo Router: a file"
              + " app/<name>.tsx is the screen at /<name>. Use default exports for screens, named"
              + " exports otherwise. Every package you import is in package.json, and every local"
              + " module you import is a file in the plan. Tests are Jest + the React Native"
              + " Testing Library in test/, with `await render(...)`. The backend API is at"
              + " http://localhost:"
              + port
              + "/api, which src/apiBase.ts already sets for @app/core.";
      case BACKEND ->
          "Spring Boot "
              + bootVersion
              + " with a Java "
              + cfg.getJavaVersion()
              + " toolchain. Gradle Kotlin DSL (build.gradle.kts, settings.gradle.kts) with the"
              + " plugins org.springframework.boot "
              + bootVersion
              + " and io.spring.dependency-management "
              + cfg.getDependencyManagementVersion()
              + ". build.gradle.kts, settings.gradle.kts and the Gradle "
              + gradleVersion()
              + " wrapper are added for you; the build has only spring-boot-starter-webmvc,"
              + " spring-boot-starter-validation, spring-boot-starter-data-jpa, H2 (runtime),"
              + " springdoc-openapi and the test starters spring-boot-starter-webmvc-test and"
              + " spring-boot-starter-data-jpa-test, plus Lombok (main and tests). Also there, for"
              + " when the app needs them: spring-boot-starter-restclient (inject RestClient.Builder"
              + " for HTTP calls to another service; RestClient.Builder has no timeout method, so"
              + " set one on a JdkClientHttpRequestFactory (setReadTimeout(Duration)) and pass it"
              + " to builder.requestFactory(...)), spring-boot-starter-cache (@EnableCaching,"
              + " @Cacheable), spring-boot-starter-aspectj (@Aspect), spring-boot-starter-mail"
              + " (JavaMailSender) and commons-lang3; the ones the app doesn't use are removed"
              + " after the build. Use no other library."
              + (isBoot4(bootVersion) ? BOOT4_NOTES : "")
              + " Use Lombok wherever it fits: @Data on entities, @RequiredArgsConstructor for"
              + " injected final fields, @Getter/@Setter, @Builder, @Slf4j; DTOs stay records."
              + " All Java code is"
              + " in package "
              + javaPackage
              + " and its subpackages: main code under src/main/java/"
              + Objects.requireNonNull(javaPackage, "a backend has a package").replace('.', '/')
              + "/ and tests under src/test/java/"
              + javaPackage.replace('.', '/')
              + "/. src/main/resources/application.properties sets server.port="
              + port
              + ". Controllers return DTOs, not JPA entities with lazy relations. Every class"
              + " you use is a file in the plan. Tests use JUnit 5 and spring-boot-starter-test;"
              + " MockMvc tests use the Spring-configured ObjectMapper (@Autowired), not new"
              + " ObjectMapper(). jsonPath matchers are Hamcrest's: is(...), hasSize(...),"
              + " instanceOf(String.class), closeTo(1.5, 0.001) for decimals; there is no"
              + " isString(), isList() or offset(). Keep each chained .andExpect(...) on one line"
              + " with its parentheses closed. A controller test's mocked service throws what"
              + " the real service throws (new ResponseStatusException(HttpStatus.NOT_FOUND, ...)"
              + " for a missing id), never a plain RuntimeException expected to become a 404;"
              + " stub only what the test calls (Mockito fails on unused stubs). A test checks a"
              + " ResponseStatusException's status, not message text, and verifies the repository"
              + " method the service really calls. One public class per file.";
    };
  }

  /**
   * Returns the Java package of a backend: {@code com.example.} plus the repo name without its
   * {@code -api}/{@code -web}/{@code -mobile} suffix, letters and digits only. Fixed by git-agent
   * and given to every planner and coder prompt: in the 2026-11-13 run the plan's folders said
   * {@code commanitymanager} while half the classes declared {@code companymanager}.
   *
   * @param repoName the repo
   * @return the package, e.g. {@code com.example.companymanager}
   */
  static String javaPackage(String repoName) {
    String base =
        repoName
            .toLowerCase(Locale.ROOT)
            .replaceAll("-(api|web|mobile)$", "")
            .replaceAll("[^a-z0-9]", "");
    if (base.isEmpty() || Character.isDigit(base.charAt(0))) {
      base = "app" + base;
    }
    return "com.example." + base;
  }

  /**
   * Returns the files git-agent writes for a new app instead of the coder: the stack's {@link
   * Scaffolds} (build files, config, entry point, test setup). A repair round may still change
   * them.
   *
   * @param spec the app
   * @return path → content; empty for a stack without a scaffold
   */
  Map<String, String> starterFiles(Spec spec) {
    Map<String, String> files =
        new LinkedHashMap<>(
            Scaffolds.files(
                spec.type(), scaffoldValues(spec.repoName(), spec.port(), spec.javaPackage())));
    files.putAll(crudFiles(spec));
    if (spec.llmClient()) {
      files.putAll(LlmClient.files(spec.backendPackage(), spec.description()));
    }
    return files;
  }

  /**
   * The CRUD files git-agent writes for an app with a domain model ({@link CrudBackend}, {@link
   * CrudWeb}); for the backend, the scaffold's {@code application.properties} with quoted names.
   *
   * @param spec the app
   * @return path → content; empty without a model
   */
  Map<String, String> crudFiles(Spec spec) {
    if (spec.model() == null) {
      return Map.of();
    }
    return switch (spec.type()) {
      case BACKEND -> {
        Map<String, String> files =
            new LinkedHashMap<>(CrudBackend.files(spec.model(), spec.backendPackage()));
        String properties = "src/main/resources/application.properties";
        String scaffold =
            Scaffolds.files(
                    spec.type(), scaffoldValues(spec.repoName(), spec.port(), spec.javaPackage()))
                .get(properties);
        if (scaffold != null) {
          files.put(properties, scaffold + CrudBackend.PROPERTIES);
        }
        yield files;
      }
      case REACT -> Workspace.split(CrudWeb.files(spec.model(), appTitle(spec.repoName()))).app();
      case REACT_NATIVE -> CrudMobile.files(spec.model(), appTitle(spec.repoName()));
    };
  }

  /**
   * The workspace core's templated files for a frontend (git-agent#5): the CRUD templates' types,
   * labels, formatting, API modules and test samples, paths relative to {@link Workspace#CORE_DIR}.
   *
   * @param spec the app
   * @return path → content; empty without a domain model or for the API
   */
  Map<String, String> coreFiles(Spec spec) {
    if (spec.core() != null) {
      return spec.core();
    }
    if (spec.model() == null || !Workspace.isFrontend(spec.type())) {
      return Map.of();
    }
    return Workspace.split(CrudWeb.files(spec.model(), appTitle(spec.repoName()))).core();
  }

  // "team-task-tracker-web" → "Team task tracker".
  static String appTitle(String repoName) {
    String base = repoName.replaceFirst("-(web|api|mobile)$", "");
    return DomainModel.words(DomainModel.camel(base));
  }

  /**
   * Whether the coder may rewrite this templated file: an entity's rules, the custom routes.
   *
   * @param spec the app
   * @param path the file's path
   * @return whether it is the coder's to fill in
   */
  boolean rewritable(Spec spec, String path) {
    return spec.model() != null
        && (CrudBackend.rewritable(path)
            || CrudWeb.rewritable(path)
            || CrudMobile.rewritable(path));
  }

  /**
   * Whether the scaffold already covers a planned file (the file itself, or a stand-in such as
   * {@code ShopApplication.java} or {@code vitest.config.ts}), so the coder skips it.
   *
   * @param spec the app
   * @param path the planned path
   * @return whether to skip it
   */
  boolean scaffolded(Spec spec, String path) {
    return Scaffolds.covers(
            spec.type(), scaffoldValues(spec.repoName(), spec.port(), spec.javaPackage()), path)
        || spec.llmClient() && LlmClient.covers(path)
        || crudCovers(templatedPaths(spec), path);
  }

  // The templated files a planned path may stand for: the app's and the core's.
  private Set<String> templatedPaths(Spec spec) {
    Set<String> paths = new HashSet<>(crudFiles(spec).keySet());
    paths.addAll(coreFiles(spec).keySet());
    return paths;
  }

  /**
   * Whether a planned file stands for a templated CRUD file under another folder or with an {@code
   * Impl} suffix ({@code service/impl/TaskServiceImpl.java} for {@code service/TaskService.java}),
   * so the app never has two of it. A file the coder may rewrite isn't covered.
   *
   * @param templated the templated files' paths
   * @param path the planned path
   * @return whether to skip it
   */
  static boolean crudCovers(Set<String> templated, String path) {
    if (CrudBackend.rewritable(path) || CrudWeb.rewritable(path) || CrudMobile.rewritable(path)) {
      return false;
    }
    String subject = testedPath(path);
    if (subject != null
        && Stream.of(subject, "src/" + subject)
            .flatMap(s -> Stream.of(s + ".tsx", s + ".ts"))
            .anyMatch(
                s ->
                    templated.contains(s) && !CrudMobile.rewritable(s) && !CrudWeb.rewritable(s))) {
      // A test of a templated file: the template's own tests cover it.
      return true;
    }
    String name = path.substring(path.lastIndexOf('/') + 1).replace("Impl.", ".");
    return templated.stream()
        .filter(
            t -> !CrudBackend.rewritable(t) && !CrudWeb.rewritable(t) && !CrudMobile.rewritable(t))
        .anyMatch(t -> t.substring(t.lastIndexOf('/') + 1).equals(name));
  }

  private static final Pattern TS_TEST = Pattern.compile("(.*)\\.test\\.tsx?");

  /**
   * The file a planned TypeScript test tests, without its extension: {@code
   * test/app/owners/[id].test.tsx}, {@code src/__tests__/app/owners/[id].test.tsx} and {@code
   * app/owners/[id].test.tsx} all test {@code app/owners/[id]} ({@code src/} is tried too, for
   * {@code src/__tests__/pages/X.test.tsx}). Run 69 planned the first beside the template's own
   * {@code test/owners.test.tsx}, and it never passed.
   *
   * @param path the planned path
   * @return the subject's path without its extension, or null if {@code path} isn't a TS test
   */
  static @Nullable String testedPath(String path) {
    Matcher m = TS_TEST.matcher(path);
    if (!m.matches()) {
      return null;
    }
    String subject = m.group(1);
    for (String dir : List.of("src/__tests__/", "__tests__/", "test/")) {
      if (subject.startsWith(dir)) {
        return subject.substring(dir.length());
      }
    }
    return subject;
  }

  /**
   * Where a planned file goes: an entity's rules class, or its test, planned under another folder
   * goes to the template's rules file (or beside it, under {@code src/test}). Run 48 planned {@code
   * service/ingredient/IngredientRules.java} next to the template's {@code
   * service/IngredientRules.java}: two beans named {@code ingredientRules}, and no context loads.
   *
   * @param templated the templated files' paths
   * @param path the planned path
   * @return the path to write; {@code path} itself for any other file
   */
  static String placed(Set<String> templated, String path) {
    String name = path.substring(path.lastIndexOf('/') + 1);
    boolean test = path.startsWith("src/test/java/") && name.endsWith("Test.java");
    String mainName = test ? name.replace("Test.java", ".java") : name;
    return templated.stream()
        .filter(CrudBackend::rewritable)
        .filter(t -> t.substring(t.lastIndexOf('/') + 1).equals(mainName))
        .map(
            t ->
                test
                    ? t.replace("src/main/java/", "src/test/java/").replace(".java", "Test.java")
                    : t)
        .findFirst()
        .orElse(path);
  }

  /**
   * Where a planned file of this app goes; see {@link #placed(Set, String)}.
   *
   * @param spec the app
   * @param path the planned path
   * @return the path to write
   */
  String placed(Spec spec, String path) {
    return spec.model() == null ? path : placed(crudFiles(spec).keySet(), path);
  }

  private static final String MODEL_PROMPT =
      Prompts.text(
          "app-generator/model-prompt.txt",
          java.util.Map.of("ICONS", String.join(", ", DomainModel.ICONS)));

  /**
   * Has the planner list the description's entities, with one retry naming what was wrong.
   *
   * @param description what the app does
   * @return the model, or null when neither answer was usable (the coder then writes the CRUD)
   */
  @Nullable DomainModel domainModel(String description) {
    String prompt = String.format(MODEL_PROMPT, description);
    String problem = null;
    for (int attempt = 0; attempt < 2; attempt++) {
      String ask =
          problem == null
              ? prompt
              : prompt
                  + "\n\nYour last answer couldn't be used: "
                  + problem
                  + ". Answer again with only the corrected JSON.";
      try {
        DomainModel model = DomainModel.parse(ToolSupport.chatProse(plannerModel, ask));
        log.info("AppGenerator: domain model\n{}", model.summary());
        return model;
      } catch (IllegalArgumentException e) {
        problem = e.getMessage();
        log.warn("AppGenerator: domain model not usable ({})", problem);
      }
    }
    return null;
  }

  private Scaffolds.Values scaffoldValues(String repoName, int port, @Nullable String javaPackage) {
    GitAgentProperties.CreateApp cfg = props.getCreateApp();
    return new Scaffolds.Values(
        repoName,
        port,
        javaPackage == null ? "" : javaPackage,
        cfg.getSpringBootVersion(),
        cfg.getDependencyManagementVersion(),
        cfg.getJavaVersion(),
        cfg.getCoverageMinimum(),
        cfg.getWebCoverageMinimum());
  }

  /**
   * Returns the shell command that builds an app of this type.
   *
   * @param type the app type
   * @return the command
   */
  String buildCommand(AppType type) {
    GitAgentProperties.CreateApp cfg = props.getCreateApp();
    return switch (type) {
      case REACT -> cfg.getWebBuildCommand();
      case REACT_NATIVE -> cfg.getMobileBuildCommand();
      case BACKEND -> cfg.getBackendBuildCommand();
    };
  }

  /**
   * Returns the version of the Gradle wrapper git-agent adds to generated backends (its own).
   *
   * @return the version, or {@code "9"} if the bundled wrapper can't be read
   */
  static String gradleVersion() {
    String props = resourceText(WRAPPER_RESOURCES + "gradle/wrapper/gradle-wrapper.properties");
    Matcher m = GRADLE_VERSION.matcher(props);
    return m.find() ? m.group(1) : "9";
  }

  // ── Files ─────────────────────────────────────────────────────────────────

  /**
   * Has the coder write one file.
   *
   * @param spec the app
   * @param plan the plan being carried out
   * @param files the project's other files (path → content)
   * @param path the file to write
   * @param task what to do, ending in the file's path
   * @param current the file's current content, or {@code null} for a new file
   * @return the file's content, cleaned; blank if the coder produced nothing
   */
  String writeFile(
      Spec spec,
      String plan,
      Map<String, String> files,
      String path,
      String task,
      @Nullable String current) {
    return writeFile(spec, plan, files, path, task, current, coderModel);
  }

  private String writeFile(
      Spec spec,
      String plan,
      Map<String, String> files,
      String path,
      String task,
      @Nullable String current,
      OllamaChatModel coder) {
    String prompt = filePrompt(spec, plan, files, path, task, current, WHOLE_FILE);
    return toCore(
        spec,
        path,
        clean(path, singleFile(path, LlmText.codeJoined(ToolSupport.chat(coder, prompt)))));
  }

  /**
   * Writes one file of a frontend workspace's core (git-agent#23): as {@link #writeFile}, without
   * the app's rewriting of core imports to {@code @app/core} (the core imports itself relatively).
   *
   * @param spec the core, as an app of the workspace without a core of its own
   * @param plan the core's change plan
   * @param core the core's files, paths relative to {@link Workspace#CORE_DIR}
   * @param path the file to write
   * @param task what to write
   * @param current its content, or {@code null} for a new file
   * @return the new content
   */
  String writeCoreFile(
      Spec spec,
      String plan,
      Map<String, String> core,
      String path,
      String task,
      @Nullable String current) {
    String prompt = filePrompt(spec, plan, core, path, task, current, WHOLE_FILE);
    return clean(path, singleFile(path, LlmText.codeJoined(ToolSupport.chat(coderModel, prompt))));
  }

  // What every coder answer gets, without a model: a frontend file's relative imports of the
  // core's modules go to @app/core (git-agent#5) and its client paths lose a doubled /api
  // (git-agent#29); a backend controller gets its OpenAPI annotations (git-agent#3).
  private String toCore(Spec spec, String path, String content) {
    if (spec.type() == AppType.BACKEND) {
      return path.endsWith(".java") ? OpenApiAnnotations.annotate(content) : content;
    }
    Map<String, String> core = coreFiles(spec);
    return core.isEmpty()
        ? content
        : Workspace.undoubledApiPaths(path, Workspace.coreImports(path, content, core.keySet()));
  }

  private String filePrompt(
      Spec spec,
      String plan,
      Map<String, String> files,
      String path,
      String task,
      @Nullable String current,
      String closing) {
    String contractBlock =
        spec.contract().isBlank()
            ? ""
            : "API contract ("
                + CONTRACT_FILE
                + ", shared by the backend and the frontend; follow its paths, methods and schemas"
                + " exactly):\n"
                + spec.contract().strip()
                + "\n\n";
    String currentBlock =
        current == null ? "" : "Current content of " + path + ":\n" + current.strip() + "\n\n";
    int budget =
        Math.max(
            MIN_CONTEXT_CHARS,
            CONTEXT_BUDGET_CHARS - spec.contract().length() - currentBlock.length());
    String context = filesContext(files, path, budget, task);
    return String.format(
        FILE_PROMPT,
        spec.description(),
        spec.repoName(),
        techNotes(spec),
        contractBlock,
        plan.strip(),
        context,
        currentBlock,
        task,
        String.format(closing, path));
  }

  // A task's closing request for the whole file, which an edit answer replaces.
  private static final Pattern WHOLE_ASK =
      Pattern.compile("\\s*(?:Write|Now write) the complete (?:corrected )?content of: \\S+\\s*$");

  private String clean(String path, String content) {
    return checkedJson(
        path,
        tidyExports(
            path,
            BuildRepairs.withoutVoidLines(
                path, BuildRepairs.withoutConflictMarkers(path, content))));
  }

  /**
   * Has the repair coder fix one file for the errors in {@code task}. A file of at least {@code
   * git-agent.create-app.edit-min-lines} lines is fixed by edit blocks ({@link EditBlocks}): the
   * model writes only what changes, which is faster and can't damage the rest (runs 20–24: whole
   * rewrites came back with runaway closers, notes after the code, lost methods). When the answer
   * has no edits that apply cleanly, the whole file is rewritten instead. When the repair coder's
   * call fails (a timeout), the plain coder rewrites the file.
   *
   * @param spec the app
   * @param plan the plan
   * @param files the app's files
   * @param path the file to fix
   * @param task what's wrong (build output, the fix wanted), without the answer format
   * @return the fixed content, cleaned; blank if the coder produced nothing
   */
  String fixFile(Spec spec, String plan, Map<String, String> files, String path, String task) {
    try {
      String fixed = toCore(spec, path, fixFileWithRepairCoder(spec, plan, files, path, task));
      if (!fixed.isBlank()) {
        return fixed;
      }
      // Run 101: a whole rewrite by the thinking repair coder can come back empty too.
      log.info(
          "AppGenerator: repair coder wrote nothing for {}; rewriting it with the coder", path);
      return writeFile(spec, plan, files, path, task, files.get(path), coderModel);
    } catch (RuntimeException e) {
      // A thinking repair can run into the timeout (run 26); the plain coder answers faster.
      log.warn(
          "AppGenerator: repair coder failed on {} ({}); rewriting it with the coder",
          path,
          e.getMessage());
      return writeFile(spec, plan, files, path, task, files.get(path), coderModel);
    }
  }

  private String fixFileWithRepairCoder(
      Spec spec, String plan, Map<String, String> files, String path, String task) {
    String current = files.get(path);
    GitAgentProperties.CreateApp cfg = props.getCreateApp();
    if (current != null
        && cfg.isEditRepairs()
        && current.lines().count() >= cfg.getEditMinLines()) {
      String answer =
          LlmText.prose(
              ToolSupport.chat(
                  repairCoderModel,
                  filePrompt(
                      spec,
                      plan,
                      files,
                      path,
                      WHOLE_ASK.matcher(task).replaceAll(""),
                      current,
                      EDITS)));
      if (answer.isBlank()) {
        // Run 101: the thinking repair coder spent its whole num_predict thinking (about 7
        // minutes) and answered nothing, twice; asked again it does the same. The plain coder
        // answers in seconds.
        log.info(
            "AppGenerator: repair coder answered nothing for {}; rewriting it with the coder",
            path);
        return writeFile(spec, plan, files, path, task, current, coderModel);
      }
      List<EditBlocks.Edit> edits = EditBlocks.parse(answer);
      EditBlocks.Result edited = EditBlocks.apply(current, edits);
      if (!edits.isEmpty() && edited.ok() && !edited.content().equals(current)) {
        return clean(path, edited.content());
      }
      String whole = edits.isEmpty() ? wholeFileAnswer(path, answer, current) : null;
      if (whole != null) {
        log.info("AppGenerator: {}'s repair answer was the whole file; using it", path);
        return whole;
      }
      log.info(
          "AppGenerator: edits for {} didn't apply ({} block(s), problems {}); rewriting it"
              + " whole{}",
          path,
          edits.size(),
          edited.problems(),
          edits.isEmpty() ? answerPreview(answer) : "");
    }
    return writeFile(spec, plan, files, path, task, current, repairCoderModel);
  }

  /** More lines than any file of a generated app needs: a coder answer run away. */
  static final int RUNAWAY_LINES = 800;

  /**
   * Whether a generated file is a runaway: longer than {@link #RUNAWAY_LINES}, as when the coder
   * writes helper after helper until its token limit cuts it off mid-function.
   *
   * @param content the generated content
   * @return whether to ask for it again
   */
  static boolean runaway(String content) {
    return content.lines().count() > RUNAWAY_LINES;
  }

  /**
   * The start of an answer with no edit blocks, on one line, for the log: what the repair coder
   * sent instead.
   *
   * @param answer the answer
   * @return {@code "; answer (N chars): ..."}
   */
  static String answerPreview(String answer) {
    String flat = answer.strip().replaceAll("\\s+", " ");
    return "; answer ("
        + answer.length()
        + " chars): "
        + flat.substring(0, Math.min(PREVIEW_CHARS, flat.length()));
  }

  private static final int PREVIEW_CHARS = 300;

  /**
   * An edit answer that is the whole file instead: code at least {@link #WHOLE_ANSWER_SHARE} of the
   * current file's lines, and not the same. In run 36 every answer with no edit blocks was one, and
   * asking again with thinking on took 4 to 30 minutes each.
   *
   * @param path the file's path
   * @param answer the coder's answer, with no edit blocks
   * @param current the file's content
   * @return the cleaned file, or {@code null} if the answer isn't the whole file
   */
  private @Nullable String wholeFileAnswer(String path, String answer, String current) {
    String code = singleFile(path, LlmText.codeJoined(answer));
    if (code.isBlank()
        || code.strip().equals(current.strip())
        || code.lines().count() < current.lines().count() * WHOLE_ANSWER_SHARE) {
      return null;
    }
    return clean(path, code);
  }

  /** Share of the current file's lines an edit answer must have to count as the whole file. */
  static final double WHOLE_ANSWER_SHARE = 0.6;

  // A whole-line "export default Name;" and "export { a, b as c };" (not a re-export "from").
  private static final Pattern EXPORT_DEFAULT_NAME =
      Pattern.compile("export\\s+default\\s+[\\w$]+\\s*;?");

  private static final Pattern EXPORT_LIST = Pattern.compile("export\\s*\\{([^}]*)\\}\\s*;?");

  // "export const P = P;" or "const P = P;": a name aliased to itself, never valid.
  private static final Pattern SELF_ALIAS =
      Pattern.compile("(?:export\\s+)?(?:const|let|var)\\s+([\\w$]+)\\s*=\\s*\\1\\s*;?");

  private static final Pattern EXPORTED_DECLARATION =
      Pattern.compile(
          "export\\s+(?:declare\\s+)?(?:async\\s+)?(?:abstract\\s+)?"
              + "(?:function\\*?|const|let|var|class|interface|type|enum)\\s+([\\w$]+).*");

  /**
   * Drops the redundant export statements a coder piles at the end of a TypeScript or JavaScript
   * file: a second default export ({@code export default X;} or {@code export { X as default }}
   * when the file already has one), and {@code export { X }} for a name already exported. In run 13
   * most pages ended in {@code export default P; export { P }; export { P as default }; export { P
   * as P };}, and tsc reported each (TS2528, TS2300, TS2323, TS2484): 31 of 60 error lines. A name
   * aliased to itself ({@code export const P = P;}) goes too: run 28's pages ended in one after
   * {@code export function P}, 66 errors.
   *
   * @param path the file's path
   * @param content its content
   * @return the content without the redundant exports
   */
  static String tidyExports(String path, String content) {
    if (!SCRIPT_EXTENSIONS.contains(extension(path)) || content.isBlank()) {
      return content;
    }
    List<String> lines = content.lines().toList();
    Set<String> exported = new HashSet<>();
    boolean hasDefault = false;
    for (String line : lines) {
      String t = line.strip();
      Matcher d = EXPORTED_DECLARATION.matcher(t);
      if (d.matches()) {
        exported.add(d.group(1));
      }
      hasDefault |= t.startsWith("export default ") && !EXPORT_DEFAULT_NAME.matcher(t).matches();
    }
    List<String> out = new ArrayList<>();
    boolean changed = false;
    for (String line : lines) {
      String t = line.strip();
      if (SELF_ALIAS.matcher(t).matches()) {
        changed = true;
        continue;
      }
      if (EXPORT_DEFAULT_NAME.matcher(t).matches()) {
        if (hasDefault) {
          changed = true;
          continue;
        }
        hasDefault = true;
      } else {
        Matcher list = EXPORT_LIST.matcher(t);
        if (list.matches()) {
          List<String> kept = new ArrayList<>();
          for (String entry : list.group(1).split(",")) {
            String e = entry.strip();
            if (e.isEmpty()) {
              continue;
            }
            String[] parts = e.split("\\s+as\\s+");
            String name = parts[parts.length - 1].strip();
            boolean keep = "default".equals(name) ? !hasDefault : exported.add(name);
            hasDefault |= "default".equals(name);
            if (keep) {
              kept.add(e);
            }
          }
          String rebuilt = "export { " + String.join(", ", kept) + " };";
          if (kept.isEmpty() || !rebuilt.equals(t)) {
            changed = true;
            if (kept.isEmpty()) {
              continue;
            }
            out.add(rebuilt);
            continue;
          }
        }
      }
      out.add(line);
    }
    if (!changed) {
      return content;
    }
    String tidied = String.join("\n", out).strip();
    return tidied.isEmpty() ? "" : tidied + "\n";
  }

  private static final ObjectMapper STRICT_JSON = new ObjectMapper();

  private static final ObjectMapper LENIENT_JSON =
      JsonMapper.builder()
          .enable(JsonReadFeature.ALLOW_JAVA_COMMENTS)
          .enable(JsonReadFeature.ALLOW_TRAILING_COMMA)
          .build();

  private static final Pattern TRAILING_COMMA = Pattern.compile(",(\\s*[}\\]])");

  /**
   * Checks a coder-written {@code .json} file parses. {@code tsconfig*.json} may have comments and
   * trailing commas (tsc allows them); any other JSON (npm reads {@code package.json} with {@code
   * JSON.parse}) must be strict, and a trailing comma is removed if that makes it parse. In run 7 a
   * repair round wrote {@code package.json} with a trailing comma and npm stopped there.
   *
   * @param path the file's path
   * @param content the coder's content
   * @return the content (trailing commas removed if needed), or {@code ""} if it isn't valid JSON,
   *     which callers treat as "not written"
   */
  static String checkedJson(String path, String content) {
    if (!path.endsWith(".json") || content.isBlank()) {
      return content;
    }
    String name = path.substring(path.lastIndexOf('/') + 1);
    if (name.startsWith("tsconfig")) {
      return parses(LENIENT_JSON, content) ? content : rejected(path);
    }
    if (parses(STRICT_JSON, content)) {
      return content;
    }
    String fixed = TRAILING_COMMA.matcher(content).replaceAll("$1");
    return parses(STRICT_JSON, fixed) ? fixed : rejected(path);
  }

  private static boolean parses(ObjectMapper mapper, String json) {
    try {
      mapper.readTree(json);
      return true;
    } catch (JsonProcessingException e) {
      return false;
    }
  }

  private static String rejected(String path) {
    log.warn("AppGenerator: {} isn't valid JSON; not written", path);
    return "";
  }

  /**
   * Cuts a coder answer down to one file: drops a leading {@code === FILE:} line, everything from a
   * later {@code === FILE:} or {@code === END ===} line, and a second copy of the file: in Java a
   * second {@code package} line; in TypeScript/JavaScript an {@code import} line after code, which
   * starts another file (in a test, only an import it already has: tests import after their {@code
   * vi.mock} calls, and run 30 lost four tests to that cut) (run 8 sent {@code
   * EmployeesFormPage.tsx} twice, 80 duplicate-identifier errors; run 10 appended a vitest test to
   * {@code SalaryRecordsPage.tsx}).
   *
   * @param path the file's path
   * @param content the coder's answer
   * @return the file's content
   */
  static String singleFile(String path, String content) {
    List<String> lines = new ArrayList<>(content.lines().toList());
    if (!lines.isEmpty() && lines.get(0).strip().startsWith(FILE_MARKER.strip())) {
      lines.remove(0);
    }
    boolean java = path.endsWith(".java");
    boolean script = SCRIPT_EXTENSIONS.contains(extension(path));
    if (script) {
      lines = new ArrayList<>(withoutLeadingScriptProse(lines));
    }
    int cut = lines.size();
    boolean seenPackage = false;
    boolean seenCode = false;
    // A test imports after its vi.mock calls, so there only a repeated import starts a copy.
    boolean test = isTestFile(path);
    Set<String> imports = new HashSet<>();
    for (int i = 0; i < lines.size(); i++) {
      String line = lines.get(i);
      String stripped = line.strip();
      boolean marker = stripped.startsWith(FILE_MARKER.strip()) || END_MARKER.equals(stripped);
      boolean importLine = line.startsWith("import ");
      boolean secondCopy =
          (java && line.startsWith("package ") && seenPackage)
              || (script && seenCode && importLine && (!test || imports.contains(line)));
      if (importLine) {
        imports.add(line);
      }
      if (marker || secondCopy) {
        cut = i;
        break;
      }
      seenPackage |= line.startsWith("package ");
      seenCode |= script && isCode(stripped) && !STRAY_TAG.matcher(line).matches();
    }
    List<String> kept = new ArrayList<>(lines.subList(0, cut));
    if (!MARKUP_EXTENSIONS.contains(extension(path))) {
      // A bare tag line at either end is the model's own markup leaking (</parameter>,
      // </output>, a lone ">" in the 2026-11-13 run 3), never code in these languages. Blank
      // lines around it go too: in run 9 a test ended "}", "</thinking>", "" and the blank last
      // line kept the tag (javac: "class, interface, enum, or record expected").
      while (!kept.isEmpty()
          && (kept.get(kept.size() - 1).isBlank()
              || STRAY_TAG.matcher(kept.get(kept.size() - 1)).matches())) {
        kept.remove(kept.size() - 1);
      }
      while (!kept.isEmpty()
          && (kept.get(0).isBlank() || STRAY_TAG.matcher(kept.get(0)).matches())) {
        kept.remove(0);
      }
    }
    if (script) {
      kept = withoutTrailingClosers(kept);
    }
    if (java) {
      kept = withoutRepeatedMembers(withoutLeadingProse(kept));
    }
    if (java || script) {
      kept = withoutTrailingProse(kept, java);
    }
    String text = String.join("\n", kept).strip();
    // Run 19: a repair answer was only "… Here's the corrected file:" and no code, and it replaced
    // EmployeeForm.tsx. A Java or script file never ends in ":", so that is the preface alone.
    boolean source = java || script;
    return source && text.endsWith(":") && !text.contains("\n") ? "" : text;
  }

  // A line that only closes things: "</div>", ");", "}", ")}", "})", "];".
  private static final Pattern CLOSER_LINE =
      Pattern.compile("\\s*(</[\\w.]*>|\\)\\s*;?|\\}\\s*;?|\\)\\}|\\}\\)\\s*;?|\\]\\s*;?)\\s*");

  /**
   * A script's lines cut after the first top-level {@code }} (at column 0) of its closing run of
   * closer lines: what follows closes nothing. Run 20: answers ended {@code "}"} and then {@code
   * "</div>", " );", "}"} again, once or for thousands of lines until the token cap (TS1128,
   * TS1109; three rounds undone).
   */
  static List<String> withoutTrailingClosers(List<String> lines) {
    int tail = lines.size();
    while (tail > 0
        && (lines.get(tail - 1).isBlank() || CLOSER_LINE.matcher(lines.get(tail - 1)).matches())) {
      tail--;
    }
    for (int i = tail; i < lines.size(); i++) {
      String line = lines.get(i);
      if ("}".equals(line) || "};".equals(line)) {
        return lines.subList(0, i + 1);
      }
    }
    return lines;
  }

  // A member declaration at column 0, after its class closed: "public void check(A a) {".
  private static final Pattern TOP_LEVEL_METHOD =
      Pattern.compile(
          "(?:@\\w+\\s+)*(?:(?:public|protected|private|static|final|synchronized)\\s+)+"
              + "(?:<[^>]+>\\s+)?[\\w.<>\\[\\], ?]+\\s+(\\w+)\\s*\\(.*");

  /**
   * Java lines without a method the coder wrote again after the class closed: when the first {@code
   * }} at column 0 is followed by a method declaration the class already has, everything after that
   * brace goes. Run 102: StockMovementRules ended its class, then repeated {@code check(...)} and
   * another {@code }}; javac read that as an unnamed class ("unnamed classes are a preview
   * feature", "unnamed class should not have package declaration").
   *
   * @param lines the file's lines
   * @return the lines up to the class's closing brace, or all of them when nothing repeats
   */
  static List<String> withoutRepeatedMembers(List<String> lines) {
    int close = lines.indexOf("}");
    if (close < 0) {
      return lines;
    }
    int next = close + 1;
    while (next < lines.size() && lines.get(next).isBlank()) {
      next++;
    }
    if (next == lines.size()) {
      return lines;
    }
    Matcher m = TOP_LEVEL_METHOD.matcher(lines.get(next));
    if (!m.matches() || lines.get(next).matches(".*\\b(class|interface|enum|record)\\b.*")) {
      return lines;
    }
    Pattern declared =
        Pattern.compile("^\\s+.*\\b" + Pattern.quote(m.group(1)) + "\\s*\\(.*\\{\\s*$");
    boolean repeated =
        lines.subList(0, close).stream().anyMatch(l -> declared.matcher(l).matches());
    return repeated ? lines.subList(0, close + 1) : lines;
  }

  // A script line that is code or a comment, not a sentence: it starts like a statement or a
  // comment, or ends the way a statement or a block does.
  private static final Pattern SCRIPT_CODE_LINE =
      Pattern.compile(
          "\\s*(?:(?://|/\\*|\\*|@|['\"]use |(?:const|let|var|function|type|interface|declare|"
              + "describe|it|test|vi|jest|beforeEach|afterEach)\\b).*|.*[;{}(,]\\s*)");

  /**
   * Script lines without the reasoning a coder writes before the code: everything before the first
   * {@code import} or {@code export} line when each line there is blank, a markdown fence or a
   * sentence, never code or a comment. Run 99: a repair answer for a web test began with a sentence
   * ("TS1434: Unexpected keyword or identifier" at 1:1, 1:9, 1:12), and the round was undone.
   *
   * @param lines the file's lines
   * @return the lines from the first import or export on, or all of them when there is nothing to
   *     drop
   */
  static List<String> withoutLeadingScriptProse(List<String> lines) {
    int first = -1;
    for (int i = 0; i < lines.size(); i++) {
      if (lines.get(i).startsWith("import ") || lines.get(i).startsWith("export ")) {
        first = i;
        break;
      }
    }
    if (first <= 0) {
      return lines;
    }
    boolean prose = false;
    for (String line : lines.subList(0, first)) {
      String stripped = line.strip();
      if (stripped.isEmpty() || stripped.startsWith("```")) {
        continue;
      }
      if (SCRIPT_CODE_LINE.matcher(line).matches()) {
        return lines;
      }
      prose = true;
    }
    return prose ? lines.subList(first, lines.size()) : lines;
  }

  // A markdown line: a bullet, a heading, a numbered item, bold text or a quote.
  private static final Pattern MARKDOWN_LINE =
      Pattern.compile("\\s*(?:[-*+]\\s|#{1,6}\\s|\\d+\\.\\s|\\*\\*|>\\s).*");

  /**
   * Java lines without the reasoning a coder writes before the code: everything before the {@code
   * package} line when any of it is neither blank nor a comment. Run 67: a repair answer began with
   * three paragraphs about the fix, google-java-format couldn't parse the file, and two rounds
   * stalled on "L1 … class expected".
   *
   * @param lines the file's lines
   * @return the lines from the package line on, or all of them when there is nothing to drop
   */
  static List<String> withoutLeadingProse(List<String> lines) {
    int pkg = -1;
    for (int i = 0; i < lines.size(); i++) {
      if (lines.get(i).strip().startsWith("package ")) {
        pkg = i;
        break;
      }
    }
    if (pkg <= 0) {
      return lines;
    }
    boolean prose =
        lines.subList(0, pkg).stream()
            .map(String::strip)
            .anyMatch(
                l ->
                    !l.isEmpty()
                        && !l.startsWith("//")
                        && !l.startsWith("/*")
                        && !l.startsWith("*"));
    return prose ? lines.subList(pkg, lines.size()) : lines;
  }

  /**
   * Source lines without the notes a coder writes after the code: lines after the last top-level
   * {@code }} (or {@code };}) that are all markdown, or, in Java, that hold no code (no line ends
   * in {@code ;}, <code>{</code> or <code>}</code>, none is an annotation or a comment). Run 24: a
   * repair answer ended its test with "- **Stubbing discipline**: …" bullets (javac: "illegal
   * character"), and four rounds never got past it.
   *
   * @param lines the file's lines
   * @param java whether it's a Java file (else a script)
   * @return the lines up to the last top-level closer when the rest is prose; else all of them
   */
  static List<String> withoutTrailingProse(List<String> lines, boolean java) {
    int last = -1;
    for (int i = lines.size() - 1; i >= 0; i--) {
      if ("}".equals(lines.get(i)) || "};".equals(lines.get(i))) {
        last = i;
        break;
      }
    }
    if (last < 0 || last == lines.size() - 1) {
      return lines;
    }
    List<String> tail =
        lines.subList(last + 1, lines.size()).stream().filter(l -> !l.isBlank()).toList();
    boolean markdown = tail.stream().allMatch(l -> MARKDOWN_LINE.matcher(l).matches());
    boolean noCode =
        java
            && tail.stream()
                .map(String::strip)
                .noneMatch(
                    l ->
                        l.endsWith(";")
                            || l.endsWith("{")
                            || l.endsWith("}")
                            || l.startsWith("@")
                            || l.startsWith("//")
                            || l.startsWith("/*"));
    return markdown || noCode ? lines.subList(0, last + 1) : lines;
  }

  private static final Set<String> SCRIPT_EXTENSIONS = Set.of("ts", "tsx", "js", "jsx", "mjs");

  // A line past the imports: not blank, not an import or its continuation, not a comment.
  private static boolean isCode(String stripped) {
    return !stripped.isEmpty()
        && !stripped.startsWith("import ")
        && !stripped.startsWith("//")
        && !stripped.startsWith("/*")
        && !stripped.startsWith("*")
        && !stripped.startsWith("}")
        && !stripped.matches("['\"]use [\\w ]+['\"];?")
        && !IMPORT_CONTINUATION.matcher(stripped).matches();
  }

  // The rest of a multi-line import: "Foo,", "Bar }", "} from './x';".
  private static final Pattern IMPORT_CONTINUATION =
      Pattern.compile("[\\w$,{}\\s*]*(from\\s+['\"][^'\"]*['\"])?;?");

  /**
   * Returns the context of the other files for one coder prompt: the declarations of every file (so
   * names match), then the full text of as many files as fit, those named in {@code hint} first,
   * then the most recently written.
   *
   * @param files the project's files (path → content)
   * @param exclude the file being written, left out
   * @param budget maximum characters
   * @param hint text naming the files that matter most (the task, a build log)
   * @return the context, or {@code ""} if there are no other files
   */
  static String filesContext(Map<String, String> files, String exclude, int budget, String hint) {
    List<String> others = new ArrayList<>(files.keySet());
    others.remove(exclude);
    if (others.isEmpty()) {
      return "";
    }
    StringBuilder sb = new StringBuilder("Declarations of the other files:\n\n");
    for (String p : others) {
      sb.append("--- ")
          .append(p)
          .append('\n')
          .append(outline(p, Objects.requireNonNullElse(files.get(p), "")))
          .append('\n');
    }
    sb.append('\n');
    List<String> order = new ArrayList<>(others);
    Collections.reverse(order);
    List<String> named = order.stream().filter(p -> mentions(hint, p)).toList();
    LinkedHashSet<String> full = new LinkedHashSet<>(named);
    full.addAll(order);
    StringBuilder texts = new StringBuilder();
    for (String p : full) {
      String block =
          FILE_MARKER
              + p
              + " ===\n"
              + Objects.requireNonNullElse(files.get(p), "").strip()
              + "\n"
              + END_MARKER
              + "\n\n";
      if (sb.length() + texts.length() + block.length() > budget) {
        continue;
      }
      texts.append(block);
    }
    if (!texts.isEmpty()) {
      sb.append("Full text of related files:\n\n").append(texts);
    }
    if (sb.length() > budget) {
      sb.setLength(budget);
      sb.append("\n(declarations cut for length)\n\n");
    }
    return sb.toString();
  }

  private static boolean mentions(String hint, String path) {
    if (hint == null || hint.isBlank()) {
      return false;
    }
    String base = path.substring(path.lastIndexOf('/') + 1);
    int dot = base.lastIndexOf('.');
    String stem = dot > 0 ? base.substring(0, dot) : base;
    return stem.length() > 2 && hint.contains(stem);
  }

  /**
   * Returns a file's declarations: for Java, the package, annotations that map or mark a class, and
   * the public, protected and private members; for TypeScript and JavaScript, the exports; for
   * anything else, its first lines. At most {@value #OUTLINE_LINES} lines.
   *
   * @param path the file's path
   * @param content its content
   * @return the outline
   */
  static String outline(String path, String content) {
    String ext = extension(path);
    List<String> picked;
    if ("java".equals(ext) || "kt".equals(ext)) {
      picked =
          content
              .lines()
              .map(String::strip)
              .filter(AppGenerator::isJavaDeclaration)
              .map(l -> l.replaceAll("\\s*\\{\\s*$", ""))
              .toList();
    } else if (SCRIPT_EXTENSIONS.contains(ext)) {
      picked = scriptOutline(content);
      return String.join(
          "\n",
          picked.size() > SCRIPT_OUTLINE_LINES ? picked.subList(0, SCRIPT_OUTLINE_LINES) : picked);
    } else if ("css".equals(ext) || "scss".equals(ext)) {
      picked = cssOutline(content);
    } else {
      picked = content.lines().limit(OUTLINE_LINES).toList();
    }
    if (picked.size() > OUTLINE_LINES) {
      picked = picked.subList(0, OUTLINE_LINES);
    }
    return String.join("\n", picked);
  }

  /** Lines of a TypeScript or JavaScript file's outline (members make it longer than others). */
  static final int SCRIPT_OUTLINE_LINES = 80;

  // A top-level line that opens a block whose members are its API: an object literal, interface,
  // type, class or enum (not a function's body, arrow functions included).
  private static final Pattern MEMBER_BLOCK =
      Pattern.compile(
          "(export\\s+)?(default\\s+)?(declare\\s+)?(abstract\\s+)?"
              + "((interface|type|class|enum)\\b.*|(const|let)\\b[^(]*=\\s*\\{\\s*)");

  // The first line of a member: a property, method or accessor (not the rest of a multi-line one),
  // or an enum constant.
  private static final Pattern MEMBER_START =
      Pattern.compile(
          "((async|static|readonly|public|private|protected|get|set|abstract)\\s+)*"
              + "[\\w$'\"\\[]+[\\]'\"]?\\??\\s*[:(<].*|\\w+\\s*(=.*)?,?");

  // An exported function (a hook, a helper), arrow functions included; its body isn't listed, only
  // the keys of the object it returns.
  private static final Pattern EXPORTED_FUNCTION =
      Pattern.compile(
          "export\\s+(default\\s+)?(async\\s+)?function\\b.*"
              + "|export\\s+(const|let)\\s+[\\w$]+\\s*(:[^=]*)?=\\s*(async\\s*)?(\\(|[\\w$]+\\s*=>|function\\b).*");

  // The key a line of a returned object literal starts with: "loading,", "refresh: load,",
  // "remove(id) {", "...state,".
  private static final Pattern RETURNED_KEY =
      Pattern.compile("(\\.\\.\\.)?[\\w$]+(?=\\s*([,:(]|$))");

  private static void addReturnedKey(List<String> keys, String part) {
    Matcher m = RETURNED_KEY.matcher(part.strip());
    if (m.lookingAt()) {
      keys.add(m.group());
    }
  }

  // A top-level type a file declares without exporting it: a component's props.
  private static final Pattern LOCAL_TYPE = Pattern.compile("(interface|type|enum)\\s+\\w+.*");

  /**
   * Returns a TypeScript or JavaScript file's outline: its top-level exports, the interfaces and
   * types it declares (a component's props usually aren't exported), and the members of exported
   * objects, interfaces, types, classes and enums, indented. In run 11 the outline gave only {@code
   * export const employeeApi}, so every page guessed its methods ({@code getById}, {@code delete}
   * for {@code get}, {@code remove}) and every page's props were guessed by {@code App.tsx}.
   *
   * @param content the file's content
   * @return the outline lines
   */
  static List<String> scriptOutline(String content) {
    List<String> out = new ArrayList<>();
    int depth = 0;
    boolean members = false;
    boolean fn = false;
    boolean inReturn = false;
    List<String> returned = new ArrayList<>();
    List<String> lastReturn = new ArrayList<>();
    for (String raw : content.lines().toList()) {
      String line = raw.strip();
      int start = depth;
      depth = Math.max(0, depth + braceDelta(line));
      if (line.isEmpty()
          || line.startsWith("//")
          || line.startsWith("*")
          || line.startsWith("/*")) {
        continue;
      }
      if (start == 0) {
        boolean top = line.startsWith("export ") || LOCAL_TYPE.matcher(line).matches();
        if (top) {
          out.add(line.replaceAll("[\\s{=(]+$", ""));
        }
        members = top && depth > 0 && MEMBER_BLOCK.matcher(line).matches();
        if (top) {
          fn = !members && EXPORTED_FUNCTION.matcher(line).matches();
          lastReturn = new ArrayList<>();
        }
        if (fn && depth == 0 && line.endsWith(";")) {
          fn = false;
        }
      } else if (fn && start == 1 && line.startsWith("return {")) {
        returned = new ArrayList<>();
        String rest = line.substring("return {".length());
        if (depth == 1) {
          int close = rest.lastIndexOf('}');
          for (String part : (close >= 0 ? rest.substring(0, close) : rest).split(",")) {
            addReturnedKey(returned, part);
          }
          lastReturn = returned;
        } else {
          addReturnedKey(returned, rest);
          inReturn = true;
        }
      } else if (inReturn && start == 2) {
        addReturnedKey(returned, line);
      }
      if (inReturn && start >= 2 && depth <= 1) {
        lastReturn = returned;
        inReturn = false;
      }
      if (fn && start > 0 && depth == 0) {
        if (!lastReturn.isEmpty()) {
          String keys = String.join(", ", lastReturn);
          out.add(
              "  returns { " + (keys.length() > 300 ? keys.substring(0, 300) + "…" : keys) + " }");
        }
        fn = false;
        lastReturn = new ArrayList<>();
      }
      if (start == 0) {
        continue;
      }
      if (start == 1 && members && MEMBER_START.matcher(line).matches()) {
        String member = line.replaceAll("\\s*(\\{|=>\\s*\\{?|=)\\s*$", "");
        out.add("  " + (member.length() > 160 ? member.substring(0, 160) + "…" : member));
      }
      if (depth == 0 && members) {
        out.add("}");
        members = false;
      }
    }
    return out;
  }

  // Opening minus closing braces on one line, outside string literals and line comments.
  private static int braceDelta(String line) {
    int delta = 0;
    char quote = 0;
    boolean escaped = false;
    for (int i = 0; i < line.length(); i++) {
      char c = line.charAt(i);
      if (escaped) {
        escaped = false;
      } else if (quote != 0) {
        if (c == '\\') {
          escaped = true;
        } else if (c == quote) {
          quote = 0;
        }
      } else if (c == '"' || c == '\'' || c == '`') {
        quote = c;
      } else if (c == '/' && i + 1 < line.length() && line.charAt(i + 1) == '/') {
        break;
      } else if (c == '{') {
        delta++;
      } else if (c == '}') {
        delta--;
      }
    }
    return delta;
  }

  /**
   * Returns a stylesheet's class names (what {@code styles.x} in a CSS module refers to), one line.
   *
   * @param content the stylesheet
   * @return the outline lines: one line of class names, or none
   */
  static List<String> cssOutline(String content) {
    Set<String> names = new LinkedHashSet<>();
    Matcher m = CSS_CLASS.matcher(content.replaceAll("(?s)/\\*.*?\\*/", ""));
    while (m.find()) {
      names.add(m.group(1));
    }
    return names.isEmpty() ? List.of() : List.of("classes: ." + String.join(" .", names));
  }

  private static final Pattern CSS_CLASS = Pattern.compile("\\.(-?[A-Za-z_][\\w-]*)(?=[^{};]*\\{)");

  private static boolean isJavaDeclaration(String line) {
    if (line.startsWith("package ")
        || line.startsWith("public ")
        || line.startsWith("protected ")
        || line.startsWith("private ")
        || line.startsWith("record ")
        || line.startsWith("interface ")
        || line.startsWith("class ")
        || line.startsWith("enum ")) {
      return true;
    }
    return line.startsWith("@")
        && (line.contains("Mapping")
            || line.matches(
                "@(RestController|Controller|Service|Repository|Component|Configuration|Entity|"
                    + "Table|Query)\\b.*"));
  }

  private static String extension(String path) {
    int dot = path.lastIndexOf('.');
    int slash = path.lastIndexOf('/');
    return dot > slash ? path.substring(dot + 1).toLowerCase(Locale.ROOT) : "";
  }

  /**
   * Returns whether a path names a binary file the coder can't write.
   *
   * @param path the path
   * @return {@code true} for jars, images, fonts, archives and keystores
   */
  static boolean isBinary(String path) {
    return BINARY_EXTENSIONS.contains(extension(path));
  }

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
    sorted.sort(Comparator.comparingInt(AppGenerator::generationRank));
    return sorted;
  }

  private static int generationRank(String path) {
    if (isTestFile(path)) {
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
      if (!SCRIPT_EXTENSIONS.contains(extension(rest))) {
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
  static List<Action> parseActions(String plan) {
    return parseActions(plan, null);
  }

  /**
   * Reads a change or repair plan for one repo; paths are mapped as by {@link #inRepo}.
   *
   * @param plan the numbered list
   * @param repoName the repo the plan is for, or {@code null} to keep paths as written
   * @return the actions in plan order, one per path
   */
  static List<Action> parseActions(String plan, @Nullable String repoName) {
    Map<String, Action> actions = new LinkedHashMap<>();
    for (String line : plan.lines().toList()) {
      Matcher d = DELETE_LINE.matcher(line);
      if (d.matches()) {
        String p = inRepo(d.group(1), repoName);
        if (p != null) {
          actions.putIfAbsent(p, new Action(p, true));
        }
        continue;
      }
      for (String p : parsePlanPaths(line, repoName)) {
        actions.putIfAbsent(p, new Action(p, false));
      }
    }
    return actions.values().stream()
        .filter(a -> !isBinary(a.path()) && !PROVIDED.contains(a.path()))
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

  /**
   * Writes files under {@code baseDir}; a path outside it, or one that can't be written, is
   * skipped, and a {@code null} content deletes the file (a fix that moved it).
   *
   * @param files path → content
   * @param baseDir the repo root
   * @return the number of files written
   */
  static int writeFiles(Map<String, String> files, File baseDir) {
    int written = 0;
    for (Map.Entry<String, String> entry : files.entrySet()) {
      String relPath = entry.getKey();
      String content = entry.getValue();
      if (content == null) {
        delete(baseDir, relPath);
        continue;
      }
      try {
        Path target;
        try {
          target = GitRef.resolveInside(baseDir, relPath).toPath();
        } catch (IllegalArgumentException e) {
          log.warn("AppGenerator: skipping path outside repo root: {}", relPath);
          continue;
        }
        Files.createDirectories(target.getParent());
        Files.writeString(target, content.endsWith("\n") ? content : content + "\n");
        written++;
      } catch (IOException e) {
        log.warn("AppGenerator: failed to write {}: {}", relPath, e.getMessage());
      }
    }
    return written;
  }

  /**
   * Reads a repo's tracked text files for prompts, leaving out the provided files, binaries, lock
   * files and files over {@value #MAX_FILE_CHARS} characters.
   *
   * @param repoDir the repo root
   * @return path → content, in {@code git ls-files} order
   */
  Map<String, String> readFiles(File repoDir) {
    Map<String, String> files = new LinkedHashMap<>();
    for (String path : git.run(repoDir, "ls-files").lines().toList()) {
      String name = path.substring(path.lastIndexOf('/') + 1);
      if (path.isBlank() || PROVIDED.contains(path) || isBinary(path) || NOT_READ.contains(name)) {
        continue;
      }
      try {
        Path file = repoDir.toPath().resolve(path);
        if (Files.size(file) > MAX_FILE_CHARS) {
          continue;
        }
        String text =
            StandardCharsets.UTF_8
                .newDecoder()
                .decode(ByteBuffer.wrap(Files.readAllBytes(file)))
                .toString();
        files.put(path, text);
      } catch (CharacterCodingException e) {
        log.debug("AppGenerator: {} is not UTF-8 text — not read", path);
      } catch (IOException e) {
        log.warn("AppGenerator: could not read {}: {}", path, e.getMessage());
      }
    }
    return files;
  }

  // ── Provided files ────────────────────────────────────────────────────────

  /**
   * Writes the files git-agent provides: the Gradle wrapper (backend), the contract (when there is
   * one), and the {@link #IGNORED} lines in {@code .gitignore}.
   *
   * @param repoDir the repo root
   * @param type the app type
   * @param contract the shared contract, or {@code ""}
   * @throws IllegalStateException if a file can't be written
   */
  void addProvidedFiles(File repoDir, AppType type, String contract) {
    try {
      if (type == AppType.BACKEND) {
        installGradleWrapper(repoDir);
      }
      if (!contract.isBlank()) {
        Files.writeString(repoDir.toPath().resolve(CONTRACT_FILE), contract.strip() + "\n");
      }
      Path ignore = repoDir.toPath().resolve(".gitignore");
      String existing = Files.isRegularFile(ignore) ? Files.readString(ignore) : "";
      Files.writeString(ignore, gitignore(existing));
    } catch (IOException e) {
      throw new IllegalStateException("Cannot write provided files in " + repoDir, e);
    }
  }

  /**
   * Returns {@code existing} with any missing {@link #IGNORED} line appended.
   *
   * @param existing the current {@code .gitignore}, possibly empty
   * @return the merged file
   */
  static String gitignore(String existing) {
    Set<String> have = new LinkedHashSet<>(existing.lines().map(String::strip).toList());
    List<String> missing = IGNORED.stream().filter(l -> !have.contains(l)).toList();
    if (missing.isEmpty()) {
      return existing;
    }
    StringBuilder sb = new StringBuilder(existing.strip());
    if (!sb.isEmpty()) {
      sb.append("\n\n");
    }
    sb.append("# added by git-agent: the build check runs in this folder\n");
    missing.forEach(l -> sb.append(l).append('\n'));
    return sb.toString();
  }

  private static void installGradleWrapper(File repoDir) throws IOException {
    for (String rel :
        List.of(
            "gradlew",
            "gradle/wrapper/gradle-wrapper.jar",
            "gradle/wrapper/gradle-wrapper.properties")) {
      try (InputStream in =
          Thread.currentThread()
              .getContextClassLoader()
              .getResourceAsStream(WRAPPER_RESOURCES + rel)) {
        if (in == null) {
          log.warn("AppGenerator: bundled wrapper file {} missing — not added", rel);
          continue;
        }
        Path target = repoDir.toPath().resolve(rel);
        Files.createDirectories(target.getParent());
        Files.write(target, in.readAllBytes());
      }
    }
    File gradlew = new File(repoDir, "gradlew");
    if (gradlew.isFile() && !gradlew.setExecutable(true, false)) {
      log.warn("AppGenerator: could not make {} executable", gradlew);
    }
  }

  private static String resourceText(String name) {
    try (InputStream in =
        Thread.currentThread().getContextClassLoader().getResourceAsStream(name)) {
      return in == null ? "" : new String(in.readAllBytes(), StandardCharsets.UTF_8);
    } catch (IOException e) {
      return "";
    }
  }

  // ── Contract and name ─────────────────────────────────────────────────────

  /**
   * Has the planner write the OpenAPI contract for a frontend + backend pair, with one retry if it
   * isn't valid.
   *
   * @param description what the app does
   * @param port the backend's port
   * @return the contract YAML, or {@code ""} if neither attempt was valid
   */
  String contract(String description, int port) {
    return validContract(String.format(CONTRACT_PROMPT, description, port), null);
  }

  /**
   * Has the planner update the contract for a change, if the change needs it.
   *
   * @param description what the app does
   * @param change the change requested
   * @param current the current contract
   * @return the updated contract, or {@code current} if unchanged or the update isn't valid
   */
  String updateContract(String description, String change, String current) {
    String updated =
        validContract(
            String.format(CONTRACT_UPDATE_PROMPT, description, change, current), "UNCHANGED");
    return updated.isBlank() ? current : updated;
  }

  private String validContract(String prompt, @Nullable String unchangedWord) {
    String ask = prompt;
    for (int attempt = 1; attempt <= 2; attempt++) {
      String yaml = ToolSupport.chatCode(plannerModel, ask);
      if (unchangedWord != null && unchangedWord.equals(yaml.strip())) {
        return "";
      }
      String problem = contractProblem(yaml);
      if (problem == null) {
        return yaml.strip() + "\n";
      }
      log.warn("AppGenerator: contract attempt {} not valid — {}", attempt, problem);
      ask =
          prompt
              + "\n\nYour previous answer was not a valid contract ("
              + problem
              + "). Write it again.";
    }
    return "";
  }

  /**
   * Checks a contract: valid YAML, a mapping with {@code openapi} and at least one path.
   *
   * @param yaml the contract
   * @return {@code null} if it's usable, else what's wrong
   */
  static @Nullable String contractProblem(String yaml) {
    try {
      Object doc = new Yaml(new SafeConstructor(new LoaderOptions())).load(yaml);
      if (!(doc instanceof Map<?, ?> map)) {
        return "not a YAML mapping";
      }
      if (!map.containsKey("openapi")) {
        return "no openapi version";
      }
      if (!(map.get("paths") instanceof Map<?, ?> paths) || paths.isEmpty()) {
        return "no paths";
      }
      return null;
    } catch (RuntimeException e) {
      return "invalid YAML: "
          + Objects.requireNonNullElse(e.getMessage(), "").lines().findFirst().orElse("");
    }
  }

  /**
   * Has the planner name a repo for an app, falling back to the description's first words.
   *
   * @param description what the app does
   * @return a valid repo name
   */
  String suggestName(String description) {
    String answer = ToolSupport.chatProse(plannerModel, String.format(NAME_PROMPT, description));
    String name = slug(answer.lines().filter(l -> !l.isBlank()).findFirst().orElse(""), 30);
    if (name.isEmpty()) {
      name =
          slug(
              String.join(" ", Arrays.stream(description.strip().split("\\s+")).limit(4).toList()),
              30);
    }
    return name.isEmpty() ? "app" : name;
  }

  /**
   * Lower-cases text and joins its words with hyphens, at most {@code max} characters.
   *
   * @param text the text
   * @param max the maximum length
   * @return the slug, possibly empty
   */
  static String slug(String text, int max) {
    String s = text.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("^-+", "");
    if (s.length() > max) {
      s = s.substring(0, max);
    }
    return s.replaceAll("-+$", "");
  }

  // ── Build and repair ──────────────────────────────────────────────────────

  /**
   * Builds the app; on failure, has the planner name the files to fix and the coder rewrite them,
   * up to {@code git-agent.create-app.repair-rounds} times.
   *
   * @param spec the app
   * @param plan the plan being carried out
   * @param repoDir the repo root
   * @param files the project's files (path → content), updated with the repairs
   * @return the last build's result, the rounds run and the files they touched
   */
  BuildOutcome buildAndRepair(Spec spec, String plan, File repoDir, Map<String, String> files) {
    long begun = System.nanoTime();
    BuildOutcome out = buildAndRepairUnmetered(spec, plan, repoDir, files);
    // Ai-router#1 phase E: gitagent.app.build.rounds / .duration{type, outcome}.
    AgentMeters.appBuild(
        spec.type().name(), out.outcomeLabel(), out.rounds(), System.nanoTime() - begun);
    com.lantz.gitagent.status.RunRecords.buildOutcome(out.outcomeLabel());
    return out;
  }

  private BuildOutcome buildAndRepairUnmetered(
      Spec spec, String plan, File repoDir, Map<String, String> files) {
    GitAgentProperties.CreateApp cfg = props.getCreateApp();
    if (!cfg.isBuildEnabled()) {
      return new BuildOutcome(
          new BuildVerifier.Result(
              BuildVerifier.Status.SKIPPED, "disabled by git-agent.create-app.build-enabled"),
          0,
          List.of(),
          List.of());
    }
    String command = buildCommand(spec.type());
    if (inWorkspace(spec, repoDir)) {
      // In a workspace (git-agent#5): install at its root, check the shared core, then the app.
      command = Workspace.inWorkspace(command, props.getCreateApp().isCoreCheck());
    }
    BuildVerifier.Result result = appBuild(spec, repoDir, command, files);
    BuildScore score = BuildScore.of(result, files);
    List<String> notes = new ArrayList<>();
    notes.add("first build: " + score.describe() + firstErrors(score));
    List<String> touched = new ArrayList<>();
    int round = 0;
    // After a round that made the build worse, the next one escalates its diagnosis and tries
    // two repairs (run 24: four rounds in a row were undone, each the same way).
    boolean stuck = false;
    // Rounds in a row that didn't improve the build (run 35: the web app's last four rounds each
    // rewrote ten files over 20–60 minutes and ended where they began).
    int stalled = 0;
    long started = clock.getAsLong();
    while (result.status() == BuildVerifier.Status.FAILED && round < cfg.getRepairRounds()) {
      if (round > 0
          && cfg.getRepairMinutes() > 0
          && clock.getAsLong() - started > cfg.getRepairMinutes() * 60_000L) {
        notes.add(
            "stopped after round "
                + round
                + ": the "
                + cfg.getRepairMinutes()
                + "-minute repair budget ran out");
        break;
      }
      if (cfg.getStallRounds() > 0 && stalled >= cfg.getStallRounds()) {
        notes.add(
            "stopped after round "
                + round
                + ": "
                + stalled
                + " rounds in a row didn't improve the build");
        break;
      }
      round++;
      BuildScore before = score;
      result =
          withoutModel(spec, repoDir, command, files, result, touched, notes, "round " + round);
      score = BuildScore.of(result, files);
      if (result.status() != BuildVerifier.Status.FAILED) {
        break;
      }
      Set<String> failing = errorFiles(result.output(), files);
      String missingClasses = missingClassLines(result.output(), spec.javaPackage(), files);
      // Every test passes and only the coverage gate fails: write tests for the untested files.
      boolean coverage = score.stage() == BuildScore.COVERAGE;
      // Run 18: tests used SalaryRecordServiceImpl, which the coder never wrote; five tests-only
      // rounds rewrote the tests. A missing class of the app's is code to write, not a test fix.
      boolean testsOnly =
          coverage
              || !failing.isEmpty()
                  && failing.stream().allMatch(AppGenerator::isTestFile)
                  && missingClasses.isEmpty();
      boolean escalated = stuck && !testsOnly && cfg.isEscalate();
      String diagnosis =
          coverage
              ? CoverageGate.repairLines(files, result.output())
              : testsOnly
                  ? testRepairLines(failing)
                      // After a round that didn't help, the code the failing tests stop in may be
                      // the fault (run 86: the service parsed the response envelope as the answer).
                      + (stalled > 0 ? codeFrameLines(result.output(), files, failing.size()) : "")
                  : ToolSupport.chatProse(
                          escalated ? escalationModel : plannerModel,
                          String.format(
                              REPAIR_PLAN,
                              spec.description(),
                              techNotes(spec),
                              String.join("\n", files.keySet()),
                              command,
                              result.output()))
                      + missingClasses
                      + missingMethodLines(result.output(), files)
                      + childrenPropLines(result.output(), files)
                      + returnTypeLines(result.output(), files)
                      + MockitoRepairs.unstubbedLookupLines(result.output(), files)
                      + namedFileLines(result.output(), files);
      // A coverage line names the file it tests too: take only the new tests as actions.
      List<Action> actions =
          coverage
              ? CoverageGate.newTests(files, result.output()).keySet().stream()
                  .map(p -> new Action(p, false))
                  .toList()
              : focus(
                  withoutTemplated(
                      parseActions(diagnosis, spec.repoName()), templated(spec), failing),
                  result.output(),
                  files);
      log.info(
          "AppGenerator: repair round {} of {} — {} file(s){}; before: {}",
          round,
          spec.repoName(),
          actions.size(),
          testsOnly ? ", tests only" : "",
          score.describe());
      if (actions.isEmpty()) {
        notes.add("round " + round + ": no file to change; stopped");
        break;
      }
      boolean bestOfTwo = stuck && cfg.isBestOfTwo();
      List<Map<String, String>> candidates =
          candidates(spec, plan, files, actions, diagnosis, result.output(), testsOnly, bestOfTwo);
      Trial best = null;
      for (int i = 0; i < candidates.size(); i++) {
        Trial trial = trial(i, candidates.get(i), spec, repoDir, command, files);
        if (trial != null && (best == null || trial.score().betterThan(best.score()))) {
          best = trial;
        }
      }
      // A coverage round's new tests are independent: keep those that pass rather than undo all.
      String kept = "";
      if (coverage && best != null && best.score().worseThan(score)) {
        Set<String> failed = CoverageGate.failing(best.result().output(), best.changes().keySet());
        Map<String, String> passing = new LinkedHashMap<>(best.changes());
        passing.keySet().removeAll(failed);
        if (!passing.isEmpty() && passing.size() < best.changes().size()) {
          Trial retry = trial(best.index(), passing, spec, repoDir, command, files);
          if (retry != null && !retry.score().worseThan(score)) {
            kept =
                " — kept "
                    + passing.size()
                    + " of "
                    + best.changes().size()
                    + " new tests (dropped the failing "
                    + String.join(
                        ", ", best.changes().keySet().stream().filter(failed::contains).toList())
                    + ")";
            best = retry;
          }
        }
      }
      // Run 87: the one new test file had a few failing cases among many passing ones; drop just
      // those cases and keep the rest.
      if (coverage && kept.isEmpty() && best != null && best.score().worseThan(score)) {
        Set<String> names = FailingCases.failing(best.result().output());
        Map<String, String> pruned = FailingCases.withoutFailing(best.changes(), names);
        if (!pruned.isEmpty() && !pruned.equals(best.changes())) {
          Trial retry = trial(best.index(), pruned, spec, repoDir, command, files);
          if (retry != null && !retry.score().worseThan(score)) {
            kept = " — dropped " + names.size() + " failing new test case(s), kept the rest";
            best = retry;
          }
        }
      }
      String what =
          "round "
              + round
              + (coverage ? " (coverage, new tests: " : testsOnly ? " (tests only, " : " (")
              + actions.size()
              + (actions.size() == 1 ? " file" : " files")
              + (escalated ? "; escalated diagnosis" : "")
              + (bestOfTwo && best != null
                  ? "; best of 2: " + CANDIDATE_NAMES.get(best.index())
                  : "")
              + "): ";
      if (best == null) {
        notes.add(what + "no file changed");
        stuck = true;
      } else if (best.score().worseThan(score)) {
        stuck = true;
        notes.add(
            what
                + best.score().describe()
                + firstErrors(best.score())
                + " — worse, so undone (back to: "
                + score.describe()
                + ")");
        log.info(
            "AppGenerator: round {} of {} made the build worse; undone", round, spec.repoName());
      } else {
        stuck = false;
        applyCandidate(best.changes(), files, repoDir);
        best.changes().keySet().forEach(p -> touchedAdd(touched, p));
        result = best.result();
        score = best.score();
        notes.add(what + score.describe() + firstErrors(score) + kept);
      }
      stalled = score.progressedFrom(before) ? 0 : stalled + 1;
    }
    // Run 22: the last round's tests lacked @AutoConfigureMockMvc, which the fixes without a model
    // add, but no round followed to run them.
    if (round == cfg.getRepairRounds() || stalled > 0 && round > 0) {
      result =
          withoutModel(
              spec, repoDir, command, files, result, touched, notes, "after round " + round);
    }
    if (round > 0 && cfg.isDropFailingTests()) {
      result = dropUnfixedCases(spec, repoDir, command, files, result, touched, notes, round);
    }
    BuildOutcome out = new BuildOutcome(result, round, touched, notes);
    return spec.type() == AppType.BACKEND && result.status() == BuildVerifier.Status.PASSED
        ? pruneOptional(spec, repoDir, command, files, out)
        : out;
  }

  /**
   * The last resort once the repair rounds stop (run 89: one mobile test waited on a promise it
   * never resolved, and two tests-only rounds couldn't fix it): when only test files fail, drops
   * the failing cases and keeps that only if the build then passes, coverage gate included.
   */
  private BuildVerifier.Result dropUnfixedCases(
      Spec spec,
      File repoDir,
      String command,
      Map<String, String> files,
      BuildVerifier.Result result,
      List<String> touched,
      List<String> notes,
      int round) {
    if (result.status() != BuildVerifier.Status.FAILED) {
      return result;
    }
    Set<String> failing = errorFiles(result.output(), files);
    if (failing.isEmpty() || !failing.stream().allMatch(AppGenerator::isTestFile)) {
      return result;
    }
    Set<String> names = FailingCases.failing(result.output());
    Map<String, String> tests = new LinkedHashMap<>();
    failing.forEach(p -> tests.put(p, files.get(p)));
    Map<String, String> pruned = FailingCases.withoutFailing(tests, names);
    // Run 90: a suite that failed to run names no case; the file goes (its tests never ran).
    // Run 91: a file the output names only in a warning, its cases all passing, stays as it is.
    Map<String, String> change = new LinkedHashMap<>();
    tests.forEach(
        (p, content) -> {
          String kept = pruned.get(p);
          if (names.isEmpty() || kept == null) {
            change.put(p, null);
          } else if (!kept.equals(content)) {
            change.put(p, kept);
          }
        });
    if (change.isEmpty()) {
      return result;
    }
    List<String> deleted =
        change.entrySet().stream()
            .filter(e -> e.getValue() == null)
            .map(Map.Entry::getKey)
            .toList();
    Trial trial =
        Objects.requireNonNull(trial(0, change, spec, repoDir, command, files), "a change");
    if (trial.result().status() != BuildVerifier.Status.PASSED) {
      return result;
    }
    applyCandidate(change, files, repoDir);
    change.keySet().forEach(p -> touchedAdd(touched, p));
    notes.add(
        "after round "
            + round
            + ": dropped "
            + (deleted.size() < change.size()
                ? names.size()
                    + " failing test case(s) the rounds couldn't fix ("
                    + String.join(", ", names.stream().sorted().toList())
                    + ")"
                : "")
            + (deleted.isEmpty() || deleted.size() == change.size() ? "" : " and ")
            + (deleted.isEmpty()
                ? ""
                : "the test file(s) that still failed (" + String.join(", ", deleted) + ")")
            + ": passes");
    log.info("AppGenerator: {} passes without its unfixed tests", spec.repoName());
    return trial.result();
  }

  /**
   * Takes the scaffold's optional dependencies the app doesn't use out of its build file
   * (git-agent#28): one a source names is kept; the rest are tried out together, and when the build
   * (tests included) fails without them, one at a time. A dependency is left out only when the app
   * still builds and passes without it.
   *
   * @param spec the app
   * @param repoDir the repo root
   * @param command the build command
   * @param files the project's files, updated
   * @param out the passing build's outcome
   * @return the outcome with a line naming what was kept and what was removed
   */
  BuildOutcome pruneOptional(
      Spec spec, File repoDir, String command, Map<String, String> files, BuildOutcome out) {
    String build = files.get("build.gradle.kts");
    Map<String, String> listed = build == null ? Map.of() : OptionalDependencies.listed(build);
    if (listed.isEmpty()) {
      return out;
    }
    List<String> used = new ArrayList<>();
    List<String> candidates = new ArrayList<>();
    for (String a : listed.keySet()) {
      if (OptionalDependencies.used(a, files)) {
        used.add(a);
      } else {
        candidates.add(a);
      }
    }
    List<String> removed = new ArrayList<>();
    List<String> needed = new ArrayList<>();
    if (!candidates.isEmpty()) {
      if (passesWithout(spec, repoDir, command, files, candidates, listed)) {
        removed.addAll(candidates);
      } else if (candidates.size() > 1) {
        for (String a : candidates) {
          (passesWithout(spec, repoDir, command, files, List.of(a), listed) ? removed : needed)
              .add(a);
        }
      } else {
        needed.addAll(candidates);
      }
    }
    List<String> parts = new ArrayList<>();
    if (!used.isEmpty()) {
      parts.add("kept " + String.join(", ", used) + " (the code uses them)");
    }
    if (!needed.isEmpty()) {
      parts.add("kept " + String.join(", ", needed) + " (the build fails without them)");
    }
    if (!removed.isEmpty()) {
      parts.add(
          "removed " + String.join(", ", removed) + " (unused; the build passes without them)");
    }
    return new BuildOutcome(
        out.result(), out.rounds(), out.touched(), out.notes(), String.join("; ", parts));
  }

  // Builds without the given optional dependencies; keeps the change only if the build passes.
  private boolean passesWithout(
      Spec spec,
      File repoDir,
      String command,
      Map<String, String> files,
      List<String> artifacts,
      Map<String, String> listed) {
    String before = files.get("build.gradle.kts");
    String after =
        OptionalDependencies.without(
            Objects.requireNonNull(before, "a backend has build.gradle.kts"),
            artifacts.stream().map(listed::get).toList());
    files.put("build.gradle.kts", after);
    writeFiles(Map.of("build.gradle.kts", after), repoDir);
    if (appBuild(spec, repoDir, command, files).status() == BuildVerifier.Status.PASSED) {
      return true;
    }
    files.put("build.gradle.kts", before);
    writeFiles(Map.of("build.gradle.kts", before), repoDir);
    return false;
  }

  /**
   * Builds an app with only the fixes that need no model: enhance_app's check of its Spring Boot 4
   * migration, which is kept only if this passes.
   *
   * @param spec the app
   * @param repoDir the repo root
   * @param files the project's files, updated with the fixes
   * @return the build's result, the files the fixes touched and the notes
   */
  BuildOutcome buildWithoutModel(Spec spec, File repoDir, Map<String, String> files) {
    if (!props.getCreateApp().isBuildEnabled()) {
      return new BuildOutcome(
          new BuildVerifier.Result(
              BuildVerifier.Status.SKIPPED, "disabled by git-agent.create-app.build-enabled"),
          0,
          List.of(),
          List.of());
    }
    String command = buildCommand(spec.type());
    BuildVerifier.Result result = appBuild(spec, repoDir, command, files);
    List<String> notes = new ArrayList<>();
    notes.add("first build: " + BuildScore.of(result, files).describe());
    List<String> touched = new ArrayList<>();
    result = withoutModel(spec, repoDir, command, files, result, touched, notes, "build");
    return new BuildOutcome(result, 0, touched, notes);
  }

  /**
   * Runs the fixes without a model, rebuilding after each pass, while the build fails and they find
   * something: in run 13 a missing npm package hid a tsconfig reference to a missing file, and each
   * took a round.
   *
   * @return the last build's result
   */
  private BuildVerifier.Result withoutModel(
      Spec spec,
      File repoDir,
      String command,
      Map<String, String> files,
      BuildVerifier.Result start,
      List<String> touched,
      List<String> notes,
      String when) {
    BuildVerifier.Result result = start;
    for (int pass = 0;
        pass < MAX_MODEL_FREE_PASSES && result.status() == BuildVerifier.Status.FAILED;
        pass++) {
      ImportFixer.Fixes fixes = modelFreeFixes(spec, result.output(), files, repoDir);
      if (fixes.changed().isEmpty()) {
        List<String> refused =
            fixes.notes().stream().filter(n -> n.startsWith(BuildRepairs.NOT_ADDED)).toList();
        if (!refused.isEmpty()) {
          notes.add(when + ", not fixed without a model: " + String.join("; ", refused));
        }
        break;
      }
      writeFiles(fixes.changed(), repoDir);
      fixes
          .changed()
          .forEach(
              (p, content) -> {
                if (content == null) {
                  touched.remove(p);
                } else {
                  touchedAdd(touched, p);
                }
              });
      result = appBuild(spec, repoDir, command, files);
      BuildScore score = BuildScore.of(result, files);
      notes.add(
          when
              + ", fixed without a model ("
              + String.join("; ", fixes.notes())
              + "): "
              + score.describe()
              + firstErrors(score));
    }
    return result;
  }

  private static final String LAYER_TASK =
      "This file doesn't compile yet; the files written before it do. Compiler errors for it:\n"
          + "%s\n\n"
          + "Fix it to fit the other files as they are: their names, signatures, fields and"
          + " exports.";

  /**
   * Compiles the app written so far and repairs one layer of it before the next is written ({@link
   * LayerCheck}): the fixes without a model, then the repair coder on each file with errors. Off
   * with {@code git-agent.create-app.layer-checks=false} or when builds are off.
   *
   * @param spec the app
   * @param plan the plan
   * @param repoDir the repo, holding every file written so far
   * @param files the app's files, updated with the repairs
   * @param layer the layer's files
   * @param pending files planned but not written yet
   * @return how it went
   */
  LayerCheck.Outcome checkLayer(
      Spec spec,
      String plan,
      File repoDir,
      Map<String, String> files,
      List<String> layer,
      Set<String> pending) {
    GitAgentProperties.CreateApp cfg = props.getCreateApp();
    if (!cfg.isLayerChecks() || !cfg.isBuildEnabled() || layer.isEmpty()) {
      return new LayerCheck.Outcome(0, 0, List.of());
    }
    String command =
        inWorkspace(spec, repoDir)
            ? Workspace.inWorkspace(layerCheckCommand(spec.type()), false)
            : layerCheckCommand(spec.type());
    LayerCheck.Steps steps =
        new LayerCheck.Steps() {
          @Override
          public String compile() {
            BuildVerifier.Result r = build(repoDir, command);
            readBackJava(repoDir, files);
            return r.status() == BuildVerifier.Status.FAILED && r.output() != null
                ? r.output()
                : "";
          }

          @Override
          public ImportFixer.Fixes fixWithoutModel(String output) {
            ImportFixer.Fixes fixes = modelFreeFixes(spec, output, files, repoDir);
            writeFiles(fixes.changed(), repoDir);
            return fixes;
          }

          @Override
          public String rewrite(String path, String errors) {
            return fixFile(spec, plan, files, path, String.format(LAYER_TASK, errors));
          }

          @Override
          public void save(String path, String content) {
            files.put(path, content);
            writeFiles(Map.of(path, content), repoDir);
          }
        };
    String label = layerName(layer.get(0));
    log.info(
        "AppGenerator: checking layer '{}' of {} ({} files)", label, spec.repoName(), layer.size());
    return LayerCheck.check(label, layer, pending, files, steps, cfg.getLayerCheckAttempts());
  }

  /**
   * Returns the command that compiles an app of this type between layers (no bundling, no tests).
   *
   * @param type the app type
   * @return the command
   */
  // Whether the app is one folder of a frontend workspace (git-agent#5).
  static boolean inWorkspace(Spec spec, File repoDir) {
    return Workspace.isFrontend(spec.type())
        && new File(repoDir, "../../" + Workspace.CORE_DIR).isDirectory();
  }

  String layerCheckCommand(AppType type) {
    GitAgentProperties.CreateApp cfg = props.getCreateApp();
    return switch (type) {
      case REACT -> cfg.getWebLayerCheckCommand();
      case REACT_NATIVE -> cfg.getMobileLayerCheckCommand();
      case BACKEND -> cfg.getBackendLayerCheckCommand();
    };
  }

  /** The app's build, with the failed tests added when its tests ran (Gradle apps). */
  private BuildVerifier.Result appBuild(
      Spec spec, File repoDir, String command, Map<String, String> files) {
    BuildVerifier.Result result = build(repoDir, command);
    readBackJava(repoDir, files);
    return BuildRepairs.withTestFailures(result, repoDir, files, spec.javaPackage());
  }

  /**
   * Reads back the Java files a build changed: a generated backend's build reformats its code
   * (Spotless) before compiling, so the line numbers in its errors count the formatted files, and
   * the model's next round must see those.
   *
   * @param repoDir the app's directory
   * @param files the app's files, updated in place
   */
  static void readBackJava(File repoDir, Map<String, String> files) {
    for (Map.Entry<String, String> e : files.entrySet()) {
      Path path = repoDir.toPath().resolve(e.getKey());
      if (e.getKey().endsWith(".java") && Files.isRegularFile(path)) {
        try {
          e.setValue(Files.readString(path));
        } catch (IOException ex) {
          log.warn("AppGenerator: could not read back {}: {}", e.getKey(), ex.getMessage());
        }
      }
    }
  }

  /** One model-free repair, by name (its count is kept, git-agent#20). */
  private record Repair(String name, java.util.function.Supplier<ImportFixer.Fixes> fix) {}

  private static final ImportFixer.Fixes NO_FIXES = new ImportFixer.Fixes(Map.of(), List.of());

  /**
   * Fixes made before a round's model calls: wrong Java imports ({@link ImportFixer}, Gradle apps),
   * npm packages that are missing or unknown ({@link BuildRepairs#missingPackages}, {@link
   * BuildRepairs#unknownPackages}) and the model-free repairs that still fire. Each one that
   * changes a file is counted ({@link com.lantz.gitagent.status.RepairCounts}). Runs 71-78 removed
   * the 44 that never fired (git-agent#20).
   *
   * @param spec the app
   * @param buildOutput the failed build's output
   * @param files the project's files, updated
   * @param repoDir the repo root
   * @return the changed files and a note per fix
   */
  private ImportFixer.Fixes modelFreeFixes(
      Spec spec, String buildOutput, Map<String, String> files, File repoDir) {
    Map<String, String> allowlist = props.getCreateApp().npmAllowlistMap();
    List<Repair> repairs =
        List.of(
            new Repair(
                "importFixer",
                () ->
                    spec.javaPackage() == null
                        ? NO_FIXES
                        : importFixer.fix(buildOutput, files, repoDir, spec.javaPackage())),
            new Repair("trailingProse", () -> BuildRepairs.trailingProse(files)),
            new Repair(
                "missingStarters", () -> OptionalDependencies.missingStarters(buildOutput, files)),
            new Repair("cssModuleImports", () -> BuildRepairs.cssModuleImports(files)),
            new Repair("missingStylesheets", () -> BuildRepairs.missingStylesheets(files)),
            new Repair("jsxInTs", () -> BuildRepairs.jsxInTs(buildOutput, files)),
            new Repair(
                "misplacedNamedImports",
                () -> BuildRepairs.misplacedNamedImports(buildOutput, files)),
            new Repair("jsonPathNumbers", () -> BuildRepairs.jsonPathNumbers(files)),
            new Repair(
                "overloadedBodyStubs", () -> BuildRepairs.overloadedBodyStubs(buildOutput, files)),
            new Repair("routeParamsInTests", () -> BuildRepairs.routeParamsInTests(files)),
            new Repair("routerDomImports", () -> BuildRepairs.routerDomImports(files)),
            new Repair(
                "ambiguousTextQueries",
                () -> BuildRepairs.ambiguousTextQueries(buildOutput, files)),
            new Repair(
                "missingPackages",
                () -> BuildRepairs.missingPackages(buildOutput, files, allowlist)),
            new Repair(
                "unknownPackages",
                () -> BuildRepairs.unknownPackages(buildOutput, files, allowlist)));
    Map<String, String> changed = new LinkedHashMap<>();
    List<String> notes = new ArrayList<>();
    List<String> fired = new ArrayList<>();
    for (Repair r : repairs) {
      ImportFixer.Fixes f = r.fix().get();
      if (!f.changed().isEmpty()) fired.add(r.name());
      changed.putAll(f.changed());
      notes.addAll(f.notes());
    }
    com.lantz.gitagent.status.RepairCounts.record(
        repairs.stream().map(Repair::name).toList(), fired);
    return new ImportFixer.Fixes(changed, notes);
  }

  private static void touchedAdd(List<String> touched, String path) {
    touched.remove(path);
    touched.add(path);
  }

  private static String firstErrors(BuildScore score) {
    if (score.firstErrors().isEmpty()) {
      return "";
    }
    StringBuilder sb = new StringBuilder(" — ");
    score.firstErrors().forEach(e -> sb.append('`').append(e.replace('`', '\'')).append("` "));
    return sb.toString().stripTrailing();
  }

  /**
   * Puts files back as they were before a round: old content rewritten, files the round created
   * deleted.
   *
   * @param before path → content before the round ({@code null}: didn't exist)
   * @param files the project's files, updated
   * @param repoDir the repo root
   */
  static void restore(Map<String, String> before, Map<String, String> files, File repoDir) {
    for (Map.Entry<String, String> e : before.entrySet()) {
      if (e.getValue() == null) {
        files.remove(e.getKey());
        delete(repoDir, e.getKey());
      } else {
        files.put(e.getKey(), e.getValue());
        writeFiles(Map.of(e.getKey(), e.getValue()), repoDir);
      }
    }
  }

  // With -PgitAgentCopyTo=dir, each jar is copied into that folder of the build and the copy is
  // printed: in the sandbox the jars are in the VM's own Gradle cache, which the host can't read.
  private static final String CLASSPATH_SCRIPT =
      "allprojects {\n"
          + "  tasks.register('gitAgentClasspath') {\n"
          + "    def cp = configurations.findByName('testCompileClasspath')\n"
          + "    def to = findProperty('gitAgentCopyTo')\n"
          + "    def dir = to == null ? null : rootProject.file(to)\n"
          + "    doLast { if (cp != null) { int n = 0; cp.files.each { f ->\n"
          + "      if (dir != null && f.isFile()) { dir.mkdirs()\n"
          + "        def c = new File(dir, (n++) + '-' + f.name)\n"
          + "        java.nio.file.Files.copy(f.toPath(), c.toPath(),"
          + " java.nio.file.StandardCopyOption.REPLACE_EXISTING)\n"
          + "        println('CP ' + c) } else { println('CP ' + f) } } } }\n"
          + "  }\n"
          + "}\n";

  /** Where a sandboxed build's classpath script and jar copies go, inside the app's build/. */
  static final String SANDBOX_CLASSPATH_DIR = "build/git-agent-classpath";

  /**
   * The Gradle app's test compile classpath, for {@link ImportFixer}: an init script adds a task
   * that prints it. Empty if the repo has no wrapper or Gradle fails. In the sandbox the script is
   * written into the app's {@code build/} (the VM sees only the app's folder) and the jars are
   * copied there.
   *
   * @param repoDir the repo root
   * @return jars and class folders
   */
  List<File> testClasspath(File repoDir) {
    if (!new File(repoDir, "gradlew").isFile()) {
      return List.of();
    }
    boolean sandboxed = verifier.sandboxed();
    try {
      Path script;
      String scriptArg;
      if (sandboxed) {
        Path dir = repoDir.toPath().resolve(SANDBOX_CLASSPATH_DIR);
        Files.createDirectories(dir);
        script = dir.resolve("classpath.gradle");
        scriptArg = SANDBOX_CLASSPATH_DIR + "/classpath.gradle";
      } else {
        script = Files.createTempFile("git-agent-classpath", ".gradle");
        scriptArg = script.toString();
      }
      try {
        Files.writeString(script, CLASSPATH_SCRIPT);
        BuildVerifier.Result r =
            build(
                repoDir,
                "./gradlew -q --console=plain --init-script '"
                    + scriptArg
                    + "' gitAgentClasspath"
                    + (sandboxed ? " -PgitAgentCopyTo=" + SANDBOX_CLASSPATH_DIR + "/jars" : ""));
        return r.output()
            .lines()
            .filter(l -> l.startsWith("CP "))
            .map(l -> new File(l.substring(3).strip()))
            .toList();
      } finally {
        Files.deleteIfExists(script);
      }
    } catch (IOException e) {
      log.warn("AppGenerator: no classpath for {}: {}", repoDir, e.getMessage());
      return List.of();
    }
  }

  /** Files a repair round may rewrite; more are dropped, keeping new files and named ones first. */
  static final int MAX_REPAIR_FILES = 10;

  /** Builds after fixes without a model, per round, at most. */
  static final int MAX_MODEL_FREE_PASSES = 4;

  private static final Pattern MISSING_CLASS =
      Pattern.compile("symbol:\\s+class\\s+(\\w+)\\s*\\n\\s*location:\\s+package\\s+([\\w.]+)");

  // javac, for a class used unqualified in the same package: "symbol: class X / location: class
  // T".
  private static final Pattern MISSING_CLASS_IN_CLASS =
      Pattern.compile(
          "symbol:\\s+class\\s+(\\w+)\\s*\\n\\s*location:\\s+(?:class|interface|enum|record)\\s+"
              + "([\\w.]+)");

  // Names an app's own classes have; a test's invented helper (TestData, Fixtures) has none.
  private static final Pattern MAIN_CLASS_NAME =
      Pattern.compile(
          "(Impl|Service|Controller|Repository|Entity|Dto|DTO|Request|Response|Exception|Mapper"
              + "|Config|Configuration|Handler|Advice|Validator)$");

  private static final Pattern PACKAGE_DECL = Pattern.compile("(?m)^package\\s+([\\w.]+)\\s*;");

  /** The package of class {@code name} (simple or qualified), from its file, or {@code null}. */
  static @Nullable String packageOf(String name, Map<String, String> files) {
    String simple = name.substring(name.lastIndexOf('.') + 1);
    for (Map.Entry<String, String> f : files.entrySet()) {
      if (f.getKey().endsWith("/" + simple + ".java") && f.getValue() != null) {
        Matcher p = PACKAGE_DECL.matcher(f.getValue());
        return p.find() ? p.group(1) : null;
      }
    }
    return null;
  }

  /** Whether a Java file is named after, or declares, class {@code name}. */
  static boolean definesClass(Map<String, String> files, String name) {
    Pattern decl =
        Pattern.compile("\\b(?:class|interface|enum|record)\\s+" + Pattern.quote(name) + "\\b");
    for (Map.Entry<String, String> f : files.entrySet()) {
      if (f.getKey().endsWith(".java")
          && (f.getKey().endsWith("/" + name + ".java")
              || (f.getValue() != null && decl.matcher(f.getValue()).find()))) {
        return true;
      }
    }
    return false;
  }

  /**
   * Plan lines creating each class javac reports missing from one of the app's own packages
   * ("symbol: class X / location: package P"). The planner kept missing them: in run 4 three rounds
   * never created {@code ConflictException} and {@code ValidationException}.
   *
   * @param buildOutput the failed build's output
   * @param javaPackage the app's base package, or {@code null} for a frontend
   * @param files the project's files, to skip classes that already exist
   * @return lines {@code "N. path — create class X: used but missing"}, each on a new line, or
   *     {@code ""}
   */
  static String missingClassLines(
      String buildOutput, @Nullable String javaPackage, Map<String, String> files) {
    if (javaPackage == null || buildOutput == null) {
      return "";
    }
    Set<String> paths = new LinkedHashSet<>();
    Matcher in = MISSING_CLASS_IN_CLASS.matcher(buildOutput);
    while (in.find()) {
      String name = in.group(1);
      String pkg = packageOf(in.group(2), files);
      if (pkg != null
          && MAIN_CLASS_NAME.matcher(name).find()
          && (pkg.equals(javaPackage) || pkg.startsWith(javaPackage + "."))
          && !definesClass(files, name)) {
        String path = "src/main/java/" + pkg.replace('.', '/') + "/" + name + ".java";
        paths.add(
            path
                + " — create class "
                + name
                + " in package "
                + pkg
                + ": the build uses it but no file defines it");
      }
    }
    Matcher m = MISSING_CLASS.matcher(buildOutput);
    while (m.find()) {
      String pkg = m.group(2);
      if (pkg.equals(javaPackage) || pkg.startsWith(javaPackage + ".")) {
        String path = "src/main/java/" + pkg.replace('.', '/') + "/" + m.group(1) + ".java";
        if (!files.containsKey(path)) {
          paths.add(
              path
                  + " — create class "
                  + m.group(1)
                  + " in package "
                  + pkg
                  + ": the build uses it but no file defines it");
        }
      }
    }
    StringBuilder sb = new StringBuilder();
    int n = 900;
    for (String p : paths) {
      sb.append('\n').append(n++).append(". ").append(p);
    }
    return sb.toString();
  }

  // javac: "symbol:   method getErrors()" then "location: variable ex of type Foo" (or "class
  // Foo").
  private static final Pattern MISSING_METHOD =
      Pattern.compile(
          "symbol:\\s+method\\s+(\\w+)\\(([^)]*)\\)\\s*\\R\\s*location:\\s+(?:variable \\w+ of type"
              + "|class|interface|enum|record)\\s+([\\w.]+)");

  /**
   * Plan lines for each method javac reports missing on one of the app's own classes ("symbol:
   * method m() / location: variable x of type T"): a line on {@code T}'s file to add it. In run 10
   * the exception handler called {@code getErrors()} on an exception class without it, and three
   * rounds left that one error.
   *
   * @param buildOutput the failed build's output
   * @param files the project's files, to find the class's source
   * @return lines {@code "N. path — add method m(...)"}, each on a new line, or {@code ""}
   */
  static String missingMethodLines(String buildOutput, Map<String, String> files) {
    if (buildOutput == null) {
      return "";
    }
    Map<String, Set<String>> byFile = new LinkedHashMap<>();
    Matcher m = MISSING_METHOD.matcher(buildOutput);
    while (m.find()) {
      String type = m.group(3).replaceAll("<.*", "");
      String simple = type.substring(type.lastIndexOf('.') + 1);
      for (String path : files.keySet()) {
        if (path.endsWith("/" + simple + ".java") && !isTestFile(path)) {
          byFile
              .computeIfAbsent(path, k -> new LinkedHashSet<>())
              .add(m.group(1) + "(" + m.group(2).strip() + ")");
        }
      }
    }
    StringBuilder sb = new StringBuilder();
    int n = 980;
    for (Map.Entry<String, Set<String>> e : byFile.entrySet()) {
      sb.append('\n')
          .append(n++)
          .append(". ")
          .append(e.getKey())
          .append(" — add the method(s) the build calls on this class but it lacks: ")
          .append(String.join(", ", e.getValue()))
          .append(" (or, if one doesn't belong here, the caller must change)");
    }
    return sb.toString();
  }

  // tsc: "src/App.tsx(123,8): error TS2559: Type '{ children: Element; }' has no properties in
  // common with type 'IntrinsicAttributes'."
  private static final Pattern CHILDREN_REJECTED =
      Pattern.compile(
          "([\\w./-]+\\.[jt]sx)\\((\\d+),(\\d+)\\): error TS2559: Type '\\{ children: [^']*\\}' has no"
              + " properties in common with type 'IntrinsicAttributes'");

  /**
   * Plan lines for a component rendered with children it doesn't take (TS2559 on {@code children}
   * at a JSX tag): the error names the file that renders it, but the fix is the component's own
   * file, found through the renderer's import. In run 14 five repair rounds rewrote {@code App.tsx}
   * around {@code <MainLayout>}, whose {@code MainLayout()} took no props.
   *
   * @param buildOutput the failed build's output
   * @param files the project's files
   * @return lines {@code "N. path — accept and render children"}, each on a new line, or {@code ""}
   */
  static String childrenPropLines(String buildOutput, Map<String, String> files) {
    if (buildOutput == null) {
      return "";
    }
    Map<String, String> components = new LinkedHashMap<>();
    Matcher m = CHILDREN_REJECTED.matcher(buildOutput);
    while (m.find()) {
      String renderer = m.group(1);
      String content = files.get(renderer);
      if (content == null) {
        continue;
      }
      List<String> lines = content.lines().toList();
      int row = Integer.parseInt(m.group(2)) - 1;
      int col = Integer.parseInt(m.group(3)) - 1;
      if (row >= lines.size() || col >= lines.get(row).length()) {
        continue;
      }
      Matcher tag = Pattern.compile("<?([A-Z][\\w$]*)").matcher(lines.get(row).substring(col));
      if (!tag.lookingAt()) {
        continue;
      }
      String name = tag.group(1);
      String file = importedFile(renderer, content, name, files);
      if (file != null) {
        components.putIfAbsent(file, name + " (rendered with children in " + renderer + ")");
      }
    }
    StringBuilder sb = new StringBuilder();
    int n = 990;
    for (Map.Entry<String, String> e : components.entrySet()) {
      sb.append('\n')
          .append(n++)
          .append(". ")
          .append(e.getKey())
          .append(" — ")
          .append(e.getValue())
          .append(": add a children: React.ReactNode prop and render {children} in it");
    }
    return sb.toString();
  }

  // tsc: "src/pages/P.tsx(56,20): error TS2345: Argument of type 'A[]' is not assignable to
  // parameter of type 'SetStateAction<B[]>'." (or TS2322 "Type 'A' is not assignable to type 'B'").
  private static final Pattern NOT_ASSIGNABLE =
      Pattern.compile(
          "([\\w./-]+\\.[jt]sx?)\\((\\d+),\\d+\\): error TS(?:2345|2322): (?:Argument of type|Type)"
              + " '([^']+)' is not assignable to (?:parameter of )?type '([^']+)'");

  private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z_$][\\w$]*");

  /**
   * Plan lines for a function whose declared return type is the one a caller can't use: tsc reports
   * the caller, where a value from {@code const x = await f(…)} doesn't fit, but when the imported
   * {@code f} is declared to return exactly that type the fix is likely {@code f}'s file. In run 16
   * four repair rounds rewrote {@code DepartmentDetailPage.tsx} while {@code
   * getEmployeesByDepartment} in {@code departmentService.ts} was declared to return {@code
   * DepartmentResponse[]}.
   *
   * @param buildOutput the failed build's output
   * @param files the project's files
   * @return lines {@code "N. path — check f's return type"}, each on a new line, or {@code ""}
   */
  static String returnTypeLines(String buildOutput, Map<String, String> files) {
    if (buildOutput == null) {
      return "";
    }
    Map<String, String> callees = new LinkedHashMap<>();
    Matcher m = NOT_ASSIGNABLE.matcher(buildOutput);
    while (m.find()) {
      String caller = m.group(1);
      String content = Objects.requireNonNullElse(files.get(caller), "");
      List<String> lines = content.lines().toList();
      int row = Integer.parseInt(m.group(2)) - 1;
      if (row >= lines.size()) {
        continue;
      }
      String actual = m.group(3);
      String wanted = m.group(4).replaceFirst("^SetStateAction<(.*)>$", "$1");
      Matcher id = IDENTIFIER.matcher(lines.get(row));
      while (id.find()) {
        Matcher def =
            Pattern.compile(
                    "(?:const|let|var)\\s+"
                        + Pattern.quote(id.group())
                        + "\\s*=\\s*(?:await\\s+)?([A-Za-z_$][\\w$]*)\\s*\\(")
                .matcher(content);
        if (!def.find()) {
          continue;
        }
        String fn = def.group(1);
        String file = importedFile(caller, content, fn, files);
        String hookFile = "void".equals(actual) ? hookFile(caller, content, fn, files) : null;
        if (hookFile != null) {
          // Run 21: a hook's fetchRecord set state and returned nothing; the page awaited it.
          callees.putIfAbsent(
              hookFile,
              fn
                  + " returns nothing (void), but "
                  + caller
                  + " line "
                  + (row + 1)
                  + " uses its result as "
                  + wanted
                  + ": make "
                  + fn
                  + " also return the value it loads (keep setting its state)");
        } else if (file != null && declaresReturn(files.get(file), fn, actual)) {
          callees.putIfAbsent(
              file,
              fn
                  + " is declared to return "
                  + actual
                  + ", but "
                  + caller
                  + " line "
                  + (row + 1)
                  + " needs "
                  + wanted
                  + ": if its name or URL means "
                  + wanted
                  + ", fix its return type here");
        }
      }
    }
    StringBuilder sb = new StringBuilder();
    int n = 980;
    for (Map.Entry<String, String> e : callees.entrySet()) {
      sb.append('\n')
          .append(n++)
          .append(". ")
          .append(e.getKey())
          .append(" — ")
          .append(e.getValue());
    }
    return sb.toString();
  }

  /**
   * The file of the hook {@code fn} is destructured from in {@code content} ({@code const { fn } =
   * useThing(…)}), or {@code null}.
   */
  static @Nullable String hookFile(
      String caller, String content, String fn, Map<String, String> files) {
    Matcher m =
        Pattern.compile(
                "(?:const|let)\\s*\\{[^}]*\\b"
                    + Pattern.quote(fn)
                    + "\\b[^}]*\\}\\s*=\\s*(use[A-Z][\\w$]*)\\s*\\(")
            .matcher(content);
    return m.find() ? importedFile(caller, content, m.group(1), files) : null;
  }

  /** Whether {@code fn}'s declaration in {@code content} names {@code type} as its return. */
  static boolean declaresReturn(@Nullable String content, String fn, String type) {
    if (content == null) {
      return false;
    }
    Matcher decl =
        Pattern.compile(
                "(?:function\\s+"
                    + Pattern.quote(fn)
                    + "\\s*(?:<[^>]*>)?\\(|(?:const|let)\\s+"
                    + Pattern.quote(fn)
                    + "\\s*=\\s*(?:async\\s*)?\\()[^{]*?\\)\\s*:\\s*([^{=]+?)\\s*(?:\\{|=>)")
            .matcher(content);
    if (!decl.find()) {
      return false;
    }
    String declared = decl.group(1).replaceAll("\\s+", "");
    String bare = type.replaceAll("\\s+", "");
    return declared.equals(bare) || declared.equals("Promise<" + bare + ">");
  }

  /** The project file {@code renderer} imports {@code name} from, or {@code null}. */
  static @Nullable String importedFile(
      String renderer, String content, String name, Map<String, String> files) {
    Matcher imp =
        Pattern.compile(
                "import\\s+(?:[\\w$]+\\s*,\\s*)?(?:\\{[^}]*\\b"
                    + Pattern.quote(name)
                    + "\\b[^}]*\\}|"
                    + Pattern.quote(name)
                    + ")\\s+from\\s+['\"]([^'\"]+)['\"]")
            .matcher(content);
    if (!imp.find()) {
      return null;
    }
    String spec = imp.group(1);
    String base;
    if (spec.startsWith("@/")) {
      base = "src/" + spec.substring(2);
    } else if (spec.startsWith(".")) {
      String dir = renderer.contains("/") ? renderer.substring(0, renderer.lastIndexOf('/')) : "";
      base = java.nio.file.Path.of(dir, spec).normalize().toString();
    } else {
      return null;
    }
    for (String ext : List.of("", ".tsx", ".ts", ".jsx", ".js", "/index.tsx", "/index.ts")) {
      if (files.containsKey(base + ext)) {
        return base + ext;
      }
    }
    return null;
  }

  /**
   * Plan lines for every project file the build output names, so a file with errors is repaired
   * even when the planner leaves it out. In run 5 the web planner's answer named no file it could
   * parse, the round was skipped, and tsc's errors in {@code EmployeeDetailPage.tsx} stayed. {@link
   * #parseActions} keeps the planner's own line for a file it also listed.
   *
   * @param buildOutput the failed build's output
   * @param files the project's files (repo-relative paths)
   * @return lines {@code "N. path — fix the errors the build output reports in this file"}, each on
   *     a new line, or {@code ""}
   */
  static String namedFileLines(String buildOutput, Map<String, String> files) {
    if (buildOutput == null) {
      return "";
    }
    StringBuilder sb = new StringBuilder();
    int n = 950;
    for (String path : files.keySet()) {
      // A bare name like package.json turns up in npm's own output: a top-level file counts only
      // as a compiler location (names()).
      if (buildOutput.lines().anyMatch(l -> names(l, path))) {
        sb.append('\n')
            .append(n++)
            .append(". ")
            .append(path)
            .append(" — fix the errors the build output reports in this file");
      }
    }
    return sb.toString();
  }

  /**
   * The project files an error line of the build output names (a line with the word {@code error},
   * such as javac's {@code Foo.java:12: error:} or tsc's {@code foo.ts(3,4): error TS2345}).
   * Warning lines don't count.
   *
   * @param buildOutput the failed build's output
   * @param files the project's files (repo-relative paths)
   * @return the paths, in project order
   */
  static Set<String> errorFiles(String buildOutput, Map<String, String> files) {
    Set<String> found = new LinkedHashSet<>();
    if (buildOutput == null) {
      return found;
    }
    List<String> lines = buildOutput.lines().toList();
    for (String path : files.keySet()) {
      if (lines.stream()
          .anyMatch(
              l ->
                  names(l, path)
                      && (ERROR_WORD.matcher(l.replace(path, "")).find()
                          || VITEST_FAILING_FILE.matcher(l).find()
                          || failedTest(l)))) {
        found.add(path);
      }
    }
    return found;
  }

  /**
   * Whether a build-output line names a project file: a path with a folder anywhere in it, or a
   * top-level file (no folder) only as a compiler location, {@code tsconfig.json(25,18):} or {@code
   * build.gradle.kts:12:}. Run 8's web build stopped at one error in {@code tsconfig.json}, which
   * no repair line named, so the planner rewrote an unrelated page twice.
   *
   * @param line one line of build output
   * @param path a repo-relative path
   * @return {@code true} if the line names the file
   */
  static boolean names(String line, String path) {
    if (path.indexOf('/') > 0) {
      return line.contains(path);
    }
    return Pattern.compile("(^|[\\s/'\"])" + Pattern.quote(path) + "[(:]\\d").matcher(line).find();
  }

  /**
   * Whether a line is one of Gradle's failed tests ({@code BuildRepairs.withTestFailures}) the test
   * itself can fix: not a context that failed to load, which the app's code causes. Run 41: these
   * say {@code AssertionError}, never "error" as a word, so a round of only failing tests asked the
   * planner, which rewrote five templated files.
   */
  private static boolean failedTest(String line) {
    return line.startsWith("FAILED ") && !line.contains("ApplicationContext");
  }

  /** "error" as a word outside the path (a file named ErrorAlert.tsx doesn't make a line one). */
  private static final Pattern ERROR_WORD = Pattern.compile("\\berror\\b");

  // Vitest names a failing test file without the word "error": " FAIL  src/a.test.tsx > A > b"
  // or " ❯ src/a.test.tsx (6 tests | 2 failed)" (run 37: five rounds fixed one or two of six).
  private static final Pattern VITEST_FAILING_FILE =
      Pattern.compile("^\\s*FAIL\\s|\\(\\d+ tests? \\| \\d+ failed\\)");

  /**
   * Whether a path is a test: under {@code src/test/}, in a {@code __tests__} folder, or named
   * {@code *.test.*} / {@code *.spec.*}.
   *
   * @param path a repo-relative path
   * @return {@code true} for a test file
   */
  static boolean isTestFile(String path) {
    String name = path.substring(path.lastIndexOf('/') + 1);
    return path.startsWith("src/test/")
        || path.contains("/src/test/")
        || path.startsWith("__tests__/")
        || path.contains("/__tests__/")
        || name.contains(".test.")
        || name.contains(".spec.");
  }

  /**
   * Plan lines repairing only the failing tests, used instead of the planner when every error is in
   * a test. In run 6 both apps' code compiled but their tests called {@code findAll()} on a service
   * with {@code listAll()} and {@code new ApiException(404, …)} on a constructor taking the message
   * first; three planner rounds rewrote the code and never the tests.
   *
   * @param tests the test files with errors
   * @return lines {@code "N. path — fix this test to match the code"}, each on a new line
   */
  // A failed test's first app frame, as BuildRepairs.testFailures writes it:
  // "(at com.example.x.service.FooService.tailor(FooService.java:144))".
  private static final Pattern APP_FRAME =
      Pattern.compile("\\(at ([\\w$.]+)\\.[\\w$<>]+\\((\\w+)\\.java:(\\d+)\\)\\)");

  /**
   * Repair lines for the app's main source files the failed tests stop in (their first app frame),
   * numbered after the test lines. A tests-only round may change the tests alone; after one that
   * didn't help, the fault may be in the code the tests run, which the tests may be right about
   * (run 86: three rounds rewrote the tests of a service that read its fields from the response
   * envelope instead of the answer).
   *
   * @param output the failed build's output
   * @param files the project's files
   * @param numbered how many repair lines come before these
   * @return the lines, or empty when no frame is in a main source file
   */
  static String codeFrameLines(String output, Map<String, String> files, int numbered) {
    Map<String, String> frames = new LinkedHashMap<>();
    Matcher m = APP_FRAME.matcher(output);
    while (m.find()) {
      String type = m.group(1).replaceFirst("\\$.*$", "");
      String path = "src/main/java/" + type.replace('.', '/') + ".java";
      if (files.containsKey(path) && path.endsWith("/" + m.group(2) + ".java")) {
        frames.putIfAbsent(path, m.group(2) + ".java:" + m.group(3));
      }
    }
    StringBuilder sb = new StringBuilder();
    int n = numbered + 1;
    for (Map.Entry<String, String> e : frames.entrySet()) {
      sb.append('\n')
          .append(n++)
          .append(". ")
          .append(e.getKey())
          .append(" — the failing tests stop in this code (")
          .append(e.getValue())
          .append(
              "); if what they expect is what the app should do, fix this code, else leave it"
                  + " as it is");
    }
    return sb.toString();
  }

  /**
   * A hint for a test repair whose output has Mockito's strict-stubbing mismatch: the stub's
   * arguments don't match the call (run 86: an overloaded method stubbed with a bare {@code
   * any()}), and a catch-all in the code may have rewrapped the test's own exception.
   *
   * @param output the failed build's output
   * @return the hint, or empty
   */
  static String stubbingHint(String output) {
    return (output.contains("Strict stubbing argument mismatch")
            ? "\n\nMockito's \"Strict stubbing argument mismatch\" means a stub's arguments don't"
                + " match the call the code makes: compare them with the invocation Mockito shows. For"
                + " an overloaded method stub with a typed matcher (any(Object.class), any(Foo.class)),"
                + " never a bare any(). A catch-all in the code may have rewrapped this as another"
                + " error (a 502, \"service unavailable\"): the stub is still the cause."
            : "")
        + (output.contains("TurboModuleRegistry.getEnforcing")
                || output.contains("mockResolvedValue is not a function")
            ? "\n\n" + RN_MOCK_HINT
            : "");
  }

  /**
   * Runs 87 and 90: a mobile test mocked all of react-native to stub Share; the spread of {@code
   * requireActual('react-native')} loaded DevMenu, which Jest lacks, or the mock wasn't a jest.fn.
   */
  static final String RN_MOCK_HINT =
      "Never jest.mock('react-native', ...): spreading jest.requireActual('react-native') loads"
          + " native modules Jest doesn't have (\"TurboModuleRegistry.getEnforcing(...): 'DevMenu'"
          + " could not be found\"). To stub one React Native API, spy on it in the test: `import"
          + " { Share } from 'react-native'; jest.spyOn(Share, 'share').mockResolvedValue({"
          + " action: Share.sharedAction });`, and restore it with jest.restoreAllMocks() in"
          + " afterEach.";

  static String testRepairLines(Set<String> tests) {
    StringBuilder sb = new StringBuilder();
    int n = 1;
    for (String t : tests) {
      sb.append('\n')
          .append(n++)
          .append(". ")
          .append(t)
          .append(" — fix this test to call the code as it is declared");
    }
    return sb.toString();
  }

  /** Characters of code-under-test text one test repair gets. */
  static final int CODE_UNDER_TEST_CHARS = 24_000;

  /**
   * The full text of the app's (non-test) files a test refers to, by file stem as a whole word
   * ({@code DepartmentServiceImpl}, {@code models}), so the coder sees every method and
   * constructor, including those an outline leaves out (a repository interface's methods, a
   * TypeScript constructor). Files that don't fit {@link #CODE_UNDER_TEST_CHARS} are left out.
   *
   * @param testPath the test being repaired
   * @param files the project's files
   * @return the file blocks, or a note that none was found
   */
  static String codeUnderTest(String testPath, Map<String, String> files) {
    String test = files.getOrDefault(testPath, "");
    StringBuilder sb = new StringBuilder();
    for (Map.Entry<String, String> e : files.entrySet()) {
      String path = e.getKey();
      if (isTestFile(path) || !refersTo(test, path)) {
        continue;
      }
      String block =
          FILE_MARKER + path + " ===\n" + e.getValue().strip() + "\n" + END_MARKER + "\n\n";
      if (sb.length() + block.length() <= CODE_UNDER_TEST_CHARS) {
        sb.append(block);
      }
    }
    return sb.isEmpty()
        ? "(no app file found by name; see the declarations above)\n"
        : sb.toString();
  }

  /**
   * The coder's task for a new test, written after the app's code compiles: the full text of the
   * class the test is named for ({@code DepartmentServiceTest} → {@code DepartmentService}, {@code
   * DepartmentServiceImpl}) and of the app files that code refers to, so the test calls what
   * exists. Until run 24 tests were written from the plan and invented methods ({@code
   * getStatus()}, {@code isList()}, {@code findByTitleIgnoreCase}).
   *
   * @param testPath the test to write
   * @param files the app's files so far
   * @return the task
   */
  static String testTask(String testPath, Map<String, String> files) {
    String subject = testSubject(testPath);
    StringBuilder seed = new StringBuilder(subject);
    files.forEach(
        (path, content) -> {
          if (!isTestFile(path) && stemOf(path).startsWith(subject) && content != null) {
            seed.append('\n').append(content);
          }
        });
    Map<String, String> withSeed = new LinkedHashMap<>(files);
    withSeed.put(testPath, seed.toString());
    return String.format(TEST_TASK, codeUnderTest(testPath, withSeed), testPath);
  }

  /**
   * The name of what a test covers: its file stem without {@code Test}, {@code Tests}, {@code
   * .test} or {@code .spec}.
   *
   * @param testPath the test
   * @return the subject's name
   */
  static String testSubject(String testPath) {
    return stemOf(testPath).replaceAll("(\\.test|\\.spec|Tests?)$", "");
  }

  private static String stemOf(String path) {
    String base = path.substring(path.lastIndexOf('/') + 1);
    return base.replaceAll("\\.[^.]+$", "");
  }

  /**
   * The generation layer a file belongs to ({@link #generationOrder}), by name: files of one layer
   * are compiled together before the next is written ({@link LayerCheck}).
   *
   * @param path the file
   * @return the layer's name
   */
  static String layerName(String path) {
    return LAYER_NAMES.get(generationRank(path));
  }

  private static final List<String> LAYER_NAMES =
      List.of(
          "config",
          "types",
          "repositories, clients and utilities",
          "services and hooks",
          "controllers and components",
          "pages and other code",
          "seeders",
          "app",
          "entry point",
          "tests");

  private static boolean refersTo(String text, String path) {
    String base = path.substring(path.lastIndexOf('/') + 1);
    int dot = base.lastIndexOf('.');
    String stem = dot > 0 ? base.substring(0, dot) : base;
    return stem.length() > 2
        && Pattern.compile("\\b" + Pattern.quote(stem) + "\\b").matcher(text).find();
  }

  /**
   * The files of a templated app a repair round leaves alone: git-agent's CRUD files (but for the
   * rewritable rules and routes) and the scaffold's sources, which the sample builds check. Run
   * 41's first API round rewrote the application class, the seeder and a service for three failing
   * tests of a coder-written endpoint.
   *
   * @param spec the app
   * @return the paths; empty for an app without a domain model
   */
  Set<String> templated(Spec spec) {
    if (spec.model() == null) {
      return Set.of();
    }
    Set<String> paths = new LinkedHashSet<>();
    starterFiles(spec).keySet().stream()
        .filter(p -> p.matches(".*\\.(java|ts|tsx)$") && !rewritable(spec, p))
        .forEach(paths::add);
    return paths;
  }

  /**
   * Drops the actions on templated files, unless the build names the file in an error.
   *
   * @param actions the planned actions
   * @param templated the templated files
   * @param failing the files the build output names in errors
   * @return the actions to keep; {@code actions} itself when none is dropped
   */
  static List<Action> withoutTemplated(
      List<Action> actions, Set<String> templated, Set<String> failing) {
    List<Action> kept =
        actions.stream()
            .filter(a -> !templated.contains(a.path()) || failing.contains(a.path()))
            .toList();
    return kept.size() == actions.size() ? actions : kept;
  }

  /**
   * Keeps a repair round small: at most {@link #MAX_REPAIR_FILES} actions, new files and files the
   * build output names first, in plan order. Run 4's third round rewrote 31 files and fixed
   * nothing.
   *
   * @param actions the planned actions
   * @param buildOutput the failed build's output
   * @param files the project's files
   * @return the actions to carry out
   */
  static List<Action> focus(List<Action> actions, String buildOutput, Map<String, String> files) {
    if (actions.size() <= MAX_REPAIR_FILES) {
      return actions;
    }
    String output = buildOutput == null ? "" : buildOutput;
    List<Action> first = new ArrayList<>();
    List<Action> rest = new ArrayList<>();
    for (Action a : actions) {
      boolean named = !files.containsKey(a.path()) || output.contains(a.path());
      (named ? first : rest).add(a);
    }
    first.addAll(rest);
    return List.copyOf(first.subList(0, MAX_REPAIR_FILES));
  }

  private static final List<String> CANDIDATE_NAMES = List.of("repair coder", "plain coder");

  /**
   * One repair tried in a round: the files it changes (null to delete), the build with them, and
   * its score.
   */
  private record Trial(
      int index, Map<String, String> changes, BuildVerifier.Result result, BuildScore score) {}

  /**
   * The repairs a round tries: the repair coder's (thinking, edits for long files), and with {@code
   * bestOfTwo} also the plain coder's whole files, both written at the same time.
   */
  private List<Map<String, String>> candidates(
      Spec spec,
      String plan,
      Map<String, String> files,
      List<Action> actions,
      String diagnosis,
      String buildOutput,
      boolean testsOnly,
      boolean bestOfTwo) {
    if (!bestOfTwo) {
      return List.of(
          candidate(spec, plan, files, actions, diagnosis, buildOutput, testsOnly, false));
    }
    try (var pool = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
      var repair =
          pool.submit(
              () ->
                  candidate(spec, plan, files, actions, diagnosis, buildOutput, testsOnly, false));
      var plain =
          pool.submit(
              () -> candidate(spec, plan, files, actions, diagnosis, buildOutput, testsOnly, true));
      return List.of(repair.get(), plain.get());
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Interrupted while writing repairs", e);
    } catch (java.util.concurrent.ExecutionException e) {
      throw new IllegalStateException("A repair failed: " + e.getCause(), e);
    }
  }

  // The new content of each action's file (null to delete); unchanged files are left out.
  private Map<String, String> candidate(
      Spec spec,
      String plan,
      Map<String, String> files,
      List<Action> actions,
      String diagnosis,
      String buildOutput,
      boolean testsOnly,
      boolean plain) {
    Map<String, String> changes = new LinkedHashMap<>();
    for (Action action : actions) {
      String path = action.path();
      if (action.delete()) {
        if (files.containsKey(path)) {
          changes.put(path, null);
        }
        continue;
      }
      String task =
          !testsOnly
              ? String.format(
                  REPAIR_TASK,
                  buildOutput + FailingCases.missingTextHint(buildOutput, files),
                  planLine(diagnosis, path),
                  path)
              // A test that doesn't exist yet (the coverage gate's) is written from its subject.
              : !isTestFile(path)
                  // A main file a stalled tests-only round names (codeFrameLines).
                  ? String.format(REPAIR_TASK, buildOutput, planLine(diagnosis, path), path)
                  : files.containsKey(path)
                      ? String.format(
                          TEST_REPAIR_TASK,
                          buildOutput
                              + stubbingHint(buildOutput)
                              + FailingCases.missingTextHint(buildOutput, files),
                          codeUnderTest(path, files),
                          path)
                      : testTask(path, files);
      // Repairs reason first and edit long files (fixFile); the plain coder rewrites them whole.
      String content =
          plain
              ? writeFile(spec, plan, files, path, task, files.get(path), coderModel)
              : fixFile(spec, plan, files, path, task);
      if (!content.isBlank()) {
        changes.put(packagePath(path, content), content);
      }
    }
    return changes;
  }

  // A Java source's package, and the folders under src/<set>/java/ it belongs in.
  private static final Pattern PACKAGE_LINE = Pattern.compile("(?m)^package\\s+([\\w.]+)\\s*;");

  private static final Pattern JAVA_SOURCE =
      Pattern.compile("^(.*?src/(?:main|test)/java/)(.+)/([^/]+\\.java)$");

  /**
   * The path a Java source belongs at by its {@code package} line. Run 85's repair round wrote six
   * files of {@code com.example.resumecustomizer.service} under {@code com/example/resomizer/}, a
   * misspelled folder: every class was a duplicate and the round was undone. A file whose folder
   * doesn't match its package goes to the package's folder (replacing the file there), so a typo in
   * a path costs nothing.
   *
   * @param path the path the model was asked to write
   * @param content what it wrote
   * @return the package's path for a Java source under {@code src/main/java} or {@code
   *     src/test/java}; otherwise {@code path}
   */
  static String packagePath(String path, String content) {
    Matcher file = JAVA_SOURCE.matcher(path);
    Matcher pkg = PACKAGE_LINE.matcher(content);
    if (!file.matches() || !pkg.find()) {
      return path;
    }
    String folder = pkg.group(1).replace('.', '/');
    if (folder.equals(file.group(2))) {
      return path;
    }
    String target = file.group(1) + folder + "/" + file.group(3);
    log.info("AppGenerator: {} declares package {}; written to {}", path, pkg.group(1), target);
    return target;
  }

  // Builds the app with one repair applied, then puts the files back; null if it changes nothing.
  private @Nullable Trial trial(
      int index,
      Map<String, String> changes,
      Spec spec,
      File repoDir,
      String command,
      Map<String, String> files) {
    if (changes.isEmpty()) {
      return null;
    }
    Map<String, String> before = applyCandidate(changes, files, repoDir);
    BuildVerifier.Result result = appBuild(spec, repoDir, command, files);
    BuildScore score = BuildScore.of(result, files);
    restore(before, files, repoDir);
    return new Trial(index, changes, result, score);
  }

  /**
   * Writes a repair's files (deleting those mapped to null) and returns what they held before.
   *
   * @param changes path → new content, or null to delete
   * @param files the project's files, updated
   * @param repoDir the repo root
   * @return path → previous content, null where the file didn't exist
   */
  static Map<String, String> applyCandidate(
      Map<String, String> changes, Map<String, String> files, File repoDir) {
    Map<String, String> before = new LinkedHashMap<>();
    changes.forEach(
        (path, content) -> {
          before.put(path, files.get(path));
          if (content == null) {
            files.remove(path);
            delete(repoDir, path);
          } else {
            files.put(path, content);
            writeFiles(Map.of(path, content), repoDir);
          }
        });
    return before;
  }

  /**
   * Deletes one file inside the repo.
   *
   * @param repoDir the repo root
   * @param path the repo-relative path
   * @return {@code true} if it existed and was deleted
   */
  static boolean delete(File repoDir, String path) {
    try {
      return Files.deleteIfExists(GitRef.resolveInside(repoDir, path).toPath());
    } catch (IOException | IllegalArgumentException e) {
      log.warn("AppGenerator: could not delete {}: {}", path, e.getMessage());
      return false;
    }
  }

  // Plain test output: no color codes, and Testing Library's DOM dump on a failed query cut from
  // 7000 characters to 1500, so the failures themselves fit in the output the repairs read.
  static final Map<String, String> QUIET_TEST_OUTPUT =
      Map.of("NO_COLOR", "1", "FORCE_COLOR", "0", "COLORS", "false", "DEBUG_PRINT_LIMIT", "1500");

  private BuildVerifier.Result build(File repoDir, String command) {
    GitAgentProperties.CreateApp cfg = props.getCreateApp();
    String extra = cfg.getExtraPath() == null ? "" : cfg.getExtraPath().strip();
    Map<String, String> env = new LinkedHashMap<>(QUIET_TEST_OUTPUT);
    if (!extra.isEmpty()) {
      env.put("PATH", extra + File.pathSeparator + System.getenv().getOrDefault("PATH", ""));
    }
    return verifier.run(repoDir, command, cfg.getBuildTimeout(), env);
  }
}

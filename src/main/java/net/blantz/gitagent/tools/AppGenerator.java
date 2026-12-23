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

import dev.langchain4j.model.ollama.OllamaChatModel;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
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
import net.blantz.gitagent.config.GitAgentProperties;
import net.blantz.gitagent.git.GitRef;
import net.blantz.gitagent.git.GitRunner;
import net.blantz.gitagent.tools.CreateAppTool.AppType;
import net.blantz.gitagent.util.LlmText;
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

  /**
   * Most tests asked for per test file. Run 36's web app had 357 tests in 20 files, about 67000
   * tokens (over half an hour of the coder), and 104 of them failed.
   */
  static final int MAX_TESTS_PER_FILE = 6;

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
  private final OllamaChatModel plannerModel;
  private final OllamaChatModel coderModel;
  private final OllamaChatModel repairCoderModel;
  private final AppBuild builds;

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
    this.plannerModel = plannerModel;
    this.coderModel = coderModel;
    this.repairCoderModel = repairCoderModel;
    this.builds = new AppBuild(this, props, verifier, plannerModel, escalationModel);
  }

  // ── Build stage ───────────────────────────────────────────────────────────

  /**
   * The build stage: build and repair rounds, layer checks, dropped tests, optional dependencies.
   *
   * @return this generator's build stage
   */
  AppBuild builds() {
    return builds;
  }

  /**
   * Builds the app and repairs it in rounds ({@link AppBuild#buildAndRepair}).
   *
   * @param spec the app
   * @param plan the plan being carried out
   * @param repoDir the repo root
   * @param files the project's files (path → content), updated with the repairs
   * @return the last build's result, the rounds run and the files they touched
   */
  BuildOutcome buildAndRepair(Spec spec, String plan, File repoDir, Map<String, String> files) {
    return builds.buildAndRepair(spec, plan, repoDir, files);
  }

  /**
   * Builds an app with only the fixes that need no model ({@link AppBuild#buildWithoutModel}).
   *
   * @param spec the app
   * @param repoDir the repo root
   * @param files the project's files, updated with the fixes
   * @return the build's result, the files the fixes touched and the notes
   */
  BuildOutcome buildWithoutModel(Spec spec, File repoDir, Map<String, String> files) {
    return builds.buildWithoutModel(spec, repoDir, files);
  }

  /**
   * Compiles the app after a layer of files was written and repairs that layer's errors ({@link
   * AppBuild#checkLayer}).
   *
   * @param spec the app
   * @param plan the plan being carried out
   * @param repoDir the repo root
   * @param files the project's files, updated with the repairs
   * @param layer the files just written
   * @param pending planned files not written yet
   * @return what the check found and fixed
   */
  LayerCheck.Outcome checkLayer(
      Spec spec,
      String plan,
      File repoDir,
      Map<String, String> files,
      List<String> layer,
      Set<String> pending) {
    return builds.checkLayer(spec, plan, repoDir, files, layer, pending);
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
    return stackNotes(type, port, javaPackage, bootVersion) + " " + scaffold;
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
        files.put(properties, scaffold + CrudBackend.PROPERTIES);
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
    return placed(crudFiles(spec).keySet(), path);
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
        clean(
            path,
            AnswerText.singleFile(path, LlmText.codeJoined(ToolSupport.chat(coder, prompt)))));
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
    return clean(
        path,
        AnswerText.singleFile(path, LlmText.codeJoined(ToolSupport.chat(coderModel, prompt))));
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
    String context = FileOutlines.filesContext(files, path, budget, task);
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
    return AnswerText.checkedJson(
        path,
        AnswerText.tidyExports(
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
      if (edited.ok() && !edited.content().equals(current)) {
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
          edits.isEmpty() ? AnswerText.answerPreview(answer) : "");
    }
    return writeFile(spec, plan, files, path, task, current, repairCoderModel);
  }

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
    String code = AnswerText.singleFile(path, LlmText.codeJoined(answer));
    if (code.strip().equals(current.strip())
        || code.lines().count() < current.lines().count() * WHOLE_ANSWER_SHARE) {
      return null;
    }
    return clean(path, code);
  }

  /** Share of the current file's lines an edit answer must have to count as the whole file. */
  static final double WHOLE_ANSWER_SHARE = 0.6;

  static final Set<String> SCRIPT_EXTENSIONS = Set.of("ts", "tsx", "js", "jsx", "mjs");

  static String extension(String path) {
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
      if (PROVIDED.contains(path) || isBinary(path) || NOT_READ.contains(name)) {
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
    String name = slug(answer.lines().findFirst().orElse(""), 30);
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
}

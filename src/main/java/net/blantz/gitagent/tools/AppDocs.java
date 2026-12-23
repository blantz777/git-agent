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

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import net.blantz.gitagent.tools.CreateAppTool.AppType;
import org.jspecify.annotations.Nullable;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.YAMLException;

/**
 * The {@code README.md} and {@code CLAUDE.md} of a generated app, written without a model from what
 * the app's files say: the commands, ports and coverage gate from its build files, the endpoints
 * from its controllers (the contract names what each does), the pages from its routes, the layout
 * from its paths, and the entities from create_app's domain model.
 *
 * <p>The parts that follow the code are generated blocks between {@code <!-- git-agent:NAME start
 * -->} and {@code <!-- git-agent:NAME end -->}. {@code enhance_app} rewrites only those ({@link
 * #docs}), so anything written by hand outside them stays.
 */
final class AppDocs {

  static final String README = "README.md";
  static final String CLAUDE = "CLAUDE.md";

  /**
   * An endpoint of the API.
   *
   * @param method the HTTP method
   * @param path the path, such as {@code /api/tasks/{id}}
   * @param what what it does
   */
  record Endpoint(String method, String path, String what) {}

  /**
   * A routed page of the web app.
   *
   * @param path the route
   * @param page the page component
   */
  record Page(String path, String page) {}

  private static final List<String> METHODS = List.of("GET", "POST", "PUT", "PATCH", "DELETE");

  private static final Pattern BLOCK =
      Pattern.compile(
          "<!-- git-agent:(\\w+) start -->\\n.*?<!-- git-agent:\\1 end -->", Pattern.DOTALL);
  private static final Pattern CLASS_LINE =
      Pattern.compile("\\b(?:class|record|interface)\\s+\\w+");
  private static final Pattern CLASS_MAPPING = Pattern.compile("@RequestMapping\\s*\\(([^)]*)\\)");
  private static final Pattern METHOD_MAPPING =
      Pattern.compile(
          "@(Get|Post|Put|Patch|Delete)Mapping(?:\\s*\\(([^)]*)\\))?"
              + "(?:\\s*@\\w+(?:\\s*\\([^)]*\\))?)*"
              + "\\s+(?:[\\w<>\\[\\],.?]+\\s+)*?(\\w+)\\s*\\(");
  private static final Pattern STRING = Pattern.compile("\"([^\"]*)\"");
  private static final Pattern ROUTE =
      Pattern.compile(
          "path\\s*[=:]\\s*['\"]([^'\"]+)['\"](?:(?!path\\s*[=:]).){0,300}?"
              + "element\\s*[=:]\\s*\\{?\\s*<([A-Z]\\w*)",
          Pattern.DOTALL);
  private static final Pattern JACOCO_MINIMUM = Pattern.compile("minimum\\s*=\\s*\"([\\d.]+)\"");
  private static final Pattern VITEST_LINES =
      Pattern.compile("thresholds:\\s*\\{\\s*lines:\\s*([\\d.]+)");
  private static final Pattern BOOT_VERSION =
      Pattern.compile("org\\.springframework\\.boot\"\\)\\s*version\\s*\"([^\"]+)\"");
  private static final Pattern JAVA_VERSION =
      Pattern.compile("JavaLanguageVersion\\.of\\((\\d+)\\)");
  private static final Pattern REACT_VERSION = Pattern.compile("\"react\"\\s*:\\s*\"[\\^~]?(\\d+)");

  private static final Map<String, String> BACKEND_DIRS =
      Map.of(
          "model", "JPA entities and enums",
          "dto", "the API's request and response records",
          "repository", "Spring Data repositories",
          "service", "business logic",
          "controller", "REST controllers under `/api`",
          "config", "configuration: CORS for the dev server, the startup data seeder",
          "exception", "error handling: errors as `{status, message}` JSON");
  private static final Map<String, String> WEB_DIRS =
      Map.of(
          "api", "API modules, one per resource",
          "pages", "routed pages",
          "components", "components used by pages and dashboard cards",
          "hooks", "custom hooks",
          "layouts", "layout components",
          "test", "test data");

  private AppDocs() {}

  // ── Writing ───────────────────────────────────────────────────────────────

  /**
   * Whether a planned file is one of these, which create_app writes itself.
   *
   * @param path the planned path
   * @return whether the coder should skip it
   */
  static boolean covers(String path) {
    return README.equals(path) || CLAUDE.equals(path);
  }

  /**
   * Both files, new: create_app's, written over anything the coder planned.
   *
   * @param spec the app
   * @param files the app's files, path → content
   * @param sibling the other repo of a web app + API pair, or null
   * @return {@code README.md} and {@code CLAUDE.md} → content
   */
  static Map<String, String> fresh(
      AppGenerator.Spec spec, Map<String, String> files, @Nullable String sibling) {
    Facts facts = new Facts(spec, files, sibling);
    Map<String, String> docs = new LinkedHashMap<>();
    docs.put(README, readme(facts));
    docs.put(CLAUDE, claudeMd(facts));
    return docs;
  }

  /**
   * Both files, kept current: an existing file gets its generated blocks rewritten and keeps the
   * rest; a missing one is written whole.
   *
   * @param spec the app
   * @param files the app's files, path → content, including the current docs if any
   * @param sibling the other repo of a web app + API pair, or null
   * @return {@code README.md} and {@code CLAUDE.md} → content
   */
  static Map<String, String> docs(
      AppGenerator.Spec spec, Map<String, String> files, @Nullable String sibling) {
    Map<String, String> docs = new LinkedHashMap<>();
    fresh(spec, files, sibling)
        .forEach((path, text) -> docs.put(path, merged(files.get(path), text)));
    return docs;
  }

  /**
   * An existing file with each generated block that {@code fresh} has replaced by the new one.
   * Blocks the new text lacks (the entities, when there is no domain model) stay as they are.
   *
   * @param existing the current file, or null
   * @param fresh the newly generated file
   * @return the merged text
   */
  static String merged(@Nullable String existing, String fresh) {
    if (existing == null) {
      return fresh;
    }
    Map<String, String> blocks = new LinkedHashMap<>();
    Matcher m = BLOCK.matcher(fresh);
    while (m.find()) {
      blocks.put(m.group(1), m.group());
    }
    return BLOCK
        .matcher(existing)
        .replaceAll(b -> Matcher.quoteReplacement(blocks.getOrDefault(b.group(1), b.group())));
  }

  /**
   * The other repo of a pair: an API's web app (else its mobile app), a web or mobile app's API.
   *
   * @param type this repo's type
   * @param repos every repo of the set, name → type
   * @return the sibling's name, or null
   */
  static @Nullable String sibling(AppType type, Map<String, AppType> repos) {
    List<AppType> wanted =
        type == AppType.BACKEND
            ? List.of(AppType.REACT, AppType.REACT_NATIVE)
            : List.of(AppType.BACKEND);
    for (AppType want : wanted) {
      for (Map.Entry<String, AppType> repo : repos.entrySet()) {
        if (repo.getValue() == want) {
          return repo.getKey();
        }
      }
    }
    return null;
  }

  // ── Facts read from the files ─────────────────────────────────────────────

  /**
   * The API's endpoints, read from its controllers ({@code @RequestMapping} on the class,
   * {@code @GetMapping} and the like on the methods), sorted by path. The contract names what each
   * does; without controllers, the contract's endpoints are listed. An endpoint only the contract
   * has is left out: the code is what runs.
   *
   * @param files the app's files
   * @param contract the OpenAPI contract, or {@code ""}
   * @return the endpoints
   */
  static List<Endpoint> endpoints(Map<String, String> files, String contract) {
    Map<String, String> summaries = contractSummaries(contract);
    List<Endpoint> endpoints = new ArrayList<>();
    files.forEach(
        (path, text) -> {
          if (path.startsWith("src/main/java/") && path.endsWith("Controller.java")) {
            endpoints.addAll(controllerEndpoints(text, summaries));
          }
        });
    if (endpoints.isEmpty()) {
      summaries.forEach(
          (key, what) -> {
            int space = key.indexOf(' ');
            endpoints.add(new Endpoint(key.substring(0, space), key.substring(space + 1), what));
          });
    }
    endpoints.sort(
        Comparator.comparing(Endpoint::path).thenComparing(e -> METHODS.indexOf(e.method())));
    return endpoints;
  }

  private static List<Endpoint> controllerEndpoints(String text, Map<String, String> summaries) {
    Matcher cls = CLASS_LINE.matcher(text);
    int body = cls.find() ? cls.start() : 0;
    Matcher base = CLASS_MAPPING.matcher(text.substring(0, body));
    String prefix = base.find() ? firstString(base.group(1)) : "";
    List<Endpoint> endpoints = new ArrayList<>();
    Matcher m = METHOD_MAPPING.matcher(text);
    m.region(body, text.length());
    while (m.find()) {
      String method = m.group(1).toUpperCase(Locale.ROOT);
      String path = joined(prefix, m.group(2) == null ? "" : firstString(m.group(2)));
      String what = summaries.getOrDefault(method + " " + path, DomainModel.words(m.group(3)));
      endpoints.add(new Endpoint(method, path, what));
    }
    return endpoints;
  }

  private static String firstString(String args) {
    Matcher s = STRING.matcher(args);
    return s.find() ? s.group(1) : "";
  }

  private static String joined(String prefix, String sub) {
    String path = (prefix + (sub.isEmpty() || sub.startsWith("/") ? sub : "/" + sub));
    return path.startsWith("/") ? path : "/" + path;
  }

  // "GET /api/tasks" → summary (or operationId), in the contract's order.
  private static Map<String, String> contractSummaries(String contract) {
    Map<String, String> summaries = new LinkedHashMap<>();
    if (loadYaml(contract) instanceof Map<?, ?> root
        && root.get("paths") instanceof Map<?, ?> paths) {
      paths.forEach(
          (path, item) -> {
            if (item instanceof Map<?, ?> operations) {
              operations.forEach(
                  (method, op) -> {
                    String upper = String.valueOf(method).toUpperCase(Locale.ROOT);
                    if (METHODS.contains(upper) && op instanceof Map<?, ?> operation) {
                      Object what = operation.get("summary");
                      summaries.put(
                          upper + " " + path,
                          String.valueOf(what == null ? operation.get("operationId") : what));
                    }
                  });
            }
          });
    }
    return summaries;
  }

  // The YAML document, or null for none (no contract, a blank one, or text that isn't YAML).
  private static @Nullable Object loadYaml(@Nullable String contract) {
    if (contract == null) {
      return null;
    }
    try {
      return new Yaml(new SafeConstructor(new LoaderOptions())).load(contract);
    } catch (YAMLException e) {
      return null;
    }
  }

  /**
   * The web app's pages: the routes in {@code src/App.tsx}, then the app's own in {@code
   * src/customRoutes.tsx}.
   *
   * @param files the app's files
   * @return the pages
   */
  static List<Page> pages(Map<String, String> files) {
    List<Page> pages = new ArrayList<>();
    for (String file : List.of("src/App.tsx", CrudWeb.CUSTOM_ROUTES)) {
      Matcher m = ROUTE.matcher(files.getOrDefault(file, ""));
      while (m.find()) {
        pages.add(new Page(m.group(1), m.group(2)));
      }
    }
    return pages;
  }

  /**
   * The line-coverage gate the build enforces, in percent: JaCoCo's minimum in {@code
   * build.gradle.kts}, Vitest's line threshold in {@code vite.config.ts}.
   *
   * @param type the app type
   * @param files the app's files
   * @return the percentage, such as {@code 90}, or {@code ""} for none
   */
  static String coverageGate(AppType type, Map<String, String> files) {
    return switch (type) {
      case BACKEND -> {
        Matcher m = JACOCO_MINIMUM.matcher(files.getOrDefault("build.gradle.kts", ""));
        yield m.find()
            ? new BigDecimal(m.group(1)).movePointRight(2).stripTrailingZeros().toPlainString()
            : "";
      }
      case REACT -> {
        Matcher m = VITEST_LINES.matcher(files.getOrDefault("vite.config.ts", ""));
        yield m.find() ? m.group(1) : "";
      }
      case REACT_NATIVE -> "";
    };
  }

  // Everything the two files are written from.
  private record Facts(
      AppGenerator.Spec spec,
      Map<String, String> files,
      @Nullable String sibling,
      String gate,
      boolean contract) {

    Facts(AppGenerator.Spec spec, Map<String, String> files, @Nullable String sibling) {
      this(
          spec,
          files,
          sibling,
          coverageGate(spec.type(), files),
          spec.contract() != null && !spec.contract().isBlank());
    }

    AppType type() {
      return spec.type();
    }

    boolean has(String path) {
      return files.containsKey(path);
    }

    boolean anyPath(String regex) {
      return files.keySet().stream().anyMatch(p -> p.matches(regex));
    }

    @Nullable String found(String file, Pattern pattern) {
      Matcher m = pattern.matcher(files.getOrDefault(file, ""));
      return m.find() ? m.group(1) : null;
    }
  }

  // ── README.md ─────────────────────────────────────────────────────────────

  private static String readme(Facts f) {
    StringBuilder md = new StringBuilder();
    md.append("# ").append(f.spec().repoName()).append("\n\n");
    md.append(f.spec().description().strip()).append("\n\n");
    md.append("**Stack:** ").append(stack(f)).append("\n\n");
    md.append(block("run", "## Run it\n\n" + run(f) + together(f)));
    if (f.spec().model() != null) {
      md.append(block("entities", entities(f.spec().model())));
    }
    switch (f.type()) {
      case BACKEND -> md.append(block("endpoints", endpointsTable(f)));
      case REACT -> md.append(block("pages", pagesTable(f)));
      case REACT_NATIVE -> {}
    }
    md.append("Generated by git-agent's `create_app`; the blocks marked `git-agent:` are rewritten")
        .append(" by `enhance_app`, the rest is yours to edit.\n");
    return md.toString();
  }

  private static String stack(Facts f) {
    return switch (f.type()) {
      case BACKEND -> {
        String boot = f.found("build.gradle.kts", BOOT_VERSION);
        String java = f.found("build.gradle.kts", JAVA_VERSION);
        yield "Spring Boot"
            + (boot == null ? "" : " " + boot)
            + (java == null ? "" : " on Java " + java)
            + ", built with Gradle; Spring Data JPA on an in-memory H2 database.";
      }
      case REACT -> {
        String react = f.found("package.json", REACT_VERSION);
        yield "React"
            + (react == null ? "" : " " + react)
            + " with TypeScript, Vite and React Router; tests with Vitest and Testing Library.";
      }
      case REACT_NATIVE -> "React Native with Expo, Expo Router and TypeScript.";
    };
  }

  private static String run(Facts f) {
    int port = f.spec().port();
    return switch (f.type()) {
      case BACKEND ->
          "```bash\n"
              + "./gradlew bootRun   # http://localhost:"
              + port
              + "\n./gradlew test      # the tests\n"
              + "./gradlew build     # compile, tests"
              + (f.gate().isEmpty() ? "" : " and the coverage gate")
              + ", then the jar in build/libs\n```\n\n"
              + "Needs a JDK for Gradle; the wrapper downloads Gradle itself."
              + gateSentence(f, "./gradlew build", "JaCoCo")
              + " The H2 database lives in memory: data is reset at each start."
              + (f.files().getOrDefault("build.gradle.kts", "").contains("springdoc")
                  ? " Swagger UI: http://localhost:"
                      + port
                      + "/swagger-ui.html (the spec: /v3/api-docs)."
                  : "")
              + "\n\n";
      case REACT ->
          "```bash\n"
              + "npm install\n"
              + "npm run dev     # http://localhost:5173\n"
              + "npm test        # the tests (vitest run)"
              + "\nnpm run build   # type check, then the production build in dist/\n```\n\n"
              + "The dev server sends `/api` → http://localhost:"
              + port
              + "."
              + (f.sibling() == null
                  ? ""
                  : " Start " + f.sibling() + " first (`./gradlew bootRun` in its folder).")
              + gateSentence(f, "npm test", "Vitest")
              + "\n\n";
      case REACT_NATIVE ->
          "```bash\n"
              + "npm install\n"
              + "npx expo start      # then open it in Expo Go or a simulator\n"
              + "npx tsc --noEmit    # type check\n```\n\n"
              + (f.sibling() == null
                  ? ""
                  : "It talks to " + f.sibling() + " on port " + port + "; start that first.\n\n");
    };
  }

  private static String gateSentence(Facts f, String command, String tool) {
    return f.gate().isEmpty()
        ? ""
        : " `"
            + command
            + "` fails unless the tests cover at least "
            + f.gate()
            + "% of lines ("
            + tool
            + ").";
  }

  private static String together(Facts f) {
    if (!f.contract()) {
      return "";
    }
    return "The API is described by `openapi.yaml`"
        + (f.sibling() == null ? "" : ", which " + f.sibling() + " has too")
        + ": change it with the code"
        + (f.sibling() == null ? "" : ", in both repos")
        + ".\n\n";
  }

  private static String entities(DomainModel model) {
    StringBuilder md =
        new StringBuilder("## Entities\n\n| Entity | What it is for | Fields |\n|---|---|---|\n");
    for (DomainModel.Entity e : model.entities()) {
      md.append("| ")
          .append(e.name())
          .append(" | ")
          .append(cell(e.purpose()))
          .append(" | ")
          .append(
              cell(
                  e.fields().stream().map(DomainModel::describe).collect(Collectors.joining(", "))))
          .append(" |\n");
    }
    return md.append('\n').toString();
  }

  private static String endpointsTable(Facts f) {
    List<Endpoint> endpoints = endpoints(f.files(), f.spec().contract());
    StringBuilder md = new StringBuilder("## Endpoints\n\n");
    if (endpoints.isEmpty()) {
      return md.append("None found in the controllers.\n\n").toString();
    }
    md.append("| Method | Path | What |\n|---|---|---|\n");
    endpoints.forEach(
        e ->
            md.append("| ")
                .append(e.method())
                .append(" | `")
                .append(e.path())
                .append("` | ")
                .append(cell(e.what()))
                .append(" |\n"));
    return md.append('\n').toString();
  }

  private static String pagesTable(Facts f) {
    List<Page> pages = pages(f.files());
    StringBuilder md = new StringBuilder("## Pages\n\n");
    if (pages.isEmpty()) {
      return md.append("None found in the routes.\n\n").toString();
    }
    md.append("| Path | Page |\n|---|---|\n");
    pages.forEach(
        p ->
            md.append("| `")
                .append(p.path())
                .append("` | ")
                .append(DomainModel.words(p.page().replaceFirst("Page$", "")))
                .append(" |\n"));
    return md.append('\n').toString();
  }

  // ── CLAUDE.md ─────────────────────────────────────────────────────────────

  private static String claudeMd(Facts f) {
    StringBuilder md = new StringBuilder();
    md.append("# ").append(f.spec().repoName()).append("\n\n");
    md.append(f.spec().description().strip()).append("\n\n");
    md.append("Stack: ").append(stack(f)).append(" How to run it: README.md.\n\n");
    md.append(block("commands", "## Build and test\n\n" + commands(f)));
    md.append(block("layout", "## Layout\n\n" + layout(f)));
    md.append(block("conventions", "## Conventions\n\n" + conventions(f)));
    md.append("The blocks marked `git-agent:` are rewritten by git-agent's `enhance_app`; write")
        .append(" your own notes outside them.\n");
    return md.toString();
  }

  private static String commands(Facts f) {
    return switch (f.type()) {
      case BACKEND ->
          "- `./gradlew build`: compile (Spotless formats first), tests"
              + (f.gate().isEmpty()
                  ? ""
                  : ", and the coverage gate: at least " + f.gate() + "% of lines")
              + ".\n- `./gradlew test --tests '*ServiceTest'` runs the matching test classes.\n\n";
      case REACT ->
          "- `npm test`: Vitest"
              + (f.gate().isEmpty()
                  ? ""
                  : ", with the coverage gate: at least " + f.gate() + "% of lines")
              + ".\n- `npm run build`: `tsc --noEmit`, then `vite build`.\n"
              + "- `npx vitest run src/pages/SomePage.test.tsx` runs one file.\n\n";
      case REACT_NATIVE -> "- `npx tsc --noEmit`: the type check (there are no tests yet).\n\n";
    };
  }

  private static String layout(Facts f) {
    String root =
        switch (f.type()) {
          case BACKEND -> "src/main/java/" + f.spec().backendPackage().replace('.', '/') + "/";
          case REACT -> "src/";
          case REACT_NATIVE -> "";
        };
    Map<String, String> known =
        switch (f.type()) {
          case BACKEND -> BACKEND_DIRS;
          case REACT -> WEB_DIRS;
          case REACT_NATIVE -> Map.of();
        };
    Map<String, TreeSet<String>> dirs = new TreeMap<>();
    for (String path : f.files().keySet()) {
      if (!path.startsWith(root)
          || RepairHints.isTestFile(path)
          || path.endsWith(".d.ts")
          || path.endsWith(".md")
          || path.endsWith(".css")
          || f.type() == AppType.REACT_NATIVE && !path.matches("[\\w./-]+\\.[jt]sx?")) {
        continue;
      }
      String rest = path.substring(root.length());
      int slash = rest.lastIndexOf('/');
      String name = rest.substring(slash + 1).replaceFirst("\\.\\w+$", "");
      dirs.computeIfAbsent(slash < 0 ? "" : rest.substring(0, slash), d -> new TreeSet<>())
          .add(name);
    }
    StringBuilder md = new StringBuilder();
    String top =
        f.type() == AppType.BACKEND
            ? "`" + f.spec().javaPackage() + "`"
            : root.isEmpty() ? "the root" : "`" + root + "`";
    dirs.forEach(
        (dir, names) -> {
          String what = known.get(dir);
          md.append("- ")
              .append(dir.isEmpty() ? top : "`" + dir + "/`")
              .append(what == null ? "" : ": " + what)
              .append(" — ")
              .append(names(names))
              .append('\n');
        });
    if (f.type() == AppType.BACKEND) {
      md.append("- Tests mirror these packages under `src/test/java`.\n");
    } else if (f.type() == AppType.REACT) {
      md.append("- Each file's test sits beside it as `<name>.test.ts(x)`.\n");
    }
    return md.append('\n').toString();
  }

  private static String names(TreeSet<String> names) {
    List<String> list = new ArrayList<>(names);
    return list.size() <= 12
        ? String.join(", ", list)
        : String.join(", ", list.subList(0, 12)) + ", … (" + list.size() + " in all)";
  }

  private static String conventions(Facts f) {
    List<String> rules =
        switch (f.type()) {
          case BACKEND -> backendConventions(f);
          case REACT -> webConventions(f);
          case REACT_NATIVE -> List.of("Expo Router: screens are files under `app/`.");
        };
    List<String> all = new ArrayList<>(rules);
    if (f.contract()) {
      all.add(
          "`openapi.yaml` is the API contract"
              + (f.sibling() == null
                  ? ": change `openapi.yaml` with the code."
                  : ", shared with "
                      + f.sibling()
                      + ": change `openapi.yaml` and "
                      + f.sibling()
                      + " together."));
    }
    return all.stream().map(r -> "- " + r + "\n").collect(Collectors.joining()) + "\n";
  }

  private static List<String> backendConventions(Facts f) {
    String build = f.files().getOrDefault("build.gradle.kts", "");
    List<String> rules = new ArrayList<>();
    rules.add(
        "Everything is in the package `"
            + f.spec().javaPackage()
            + "`; use no library the build file doesn't have.");
    if (build.contains("spotless")) {
      rules.add(
          "Spotless (google-java-format) reformats the code before every compile and never fails"
              + " the build: don't hand-format.");
    }
    if (build.contains("lombok")) {
      rules.add(
          "Lombok wherever it fits; entities are `@Data`, with references left out of"
              + " toString/equals. DTOs are Java records.");
    } else {
      rules.add("DTOs are Java records.");
    }
    if (f.anyPath("src/main/java/.*/service/\\w+Rules\\.java")) {
      rules.add(
          "Business rules go in `service/<Entity>Rules.check(before, after)`, which the service"
              + " calls before every save (`before` is null when creating); refuse with"
              + " `ResponseStatusException` (400 or 409) and a message for the user.");
    }
    if (f.anyPath("src/main/java/.*/exception/ApiExceptionHandler\\.java")) {
      rules.add(
          "Throw `ResponseStatusException` for errors; `ApiExceptionHandler` turns it into"
              + " `{status, message}` JSON.");
    }
    if (f.anyPath("src/main/java/.*/config/DataSeeder\\.java")) {
      rules.add("`config/DataSeeder` puts sample rows in the in-memory database at startup.");
    }
    rules.add(
        "Tests: JUnit 5, Mockito and AssertJ. Controller tests are `@WebMvcTest` with"
            + " `@MockitoBean` services and Spring's `ObjectMapper` (autowired, so dates work),"
            + " never `new ObjectMapper()`; a stub throws what the service throws.");
    if (AppGenerator.isBoot4(f.found("build.gradle.kts", BOOT_VERSION))) {
      rules.add(
          "Spring Boot 4: `@WebMvcTest`/`@AutoConfigureMockMvc` are in"
              + " `org.springframework.boot.webmvc.test.autoconfigure`, `@DataJpaTest` in"
              + " `org.springframework.boot.data.jpa.test.autoconfigure`, but `MockMvcRequestBuilders`"
              + " and `MockMvcResultMatchers` stay in `org.springframework.test.web.servlet.request`"
              + " and `.result`; there is no `@MockBean`"
              + " or `TestRestTemplate`. JSON is Jackson 3: `tools.jackson.databind.ObjectMapper`,"
              + " `JacksonException` (unchecked); the annotations stay in"
              + " `com.fasterxml.jackson.annotation`.");
    }
    rules.add("Don't edit `gradlew` or `gradle/wrapper/`.");
    return rules;
  }

  private static List<String> webConventions(Facts f) {
    List<String> rules = new ArrayList<>();
    rules.add(
        "TypeScript is strict; `@/` imports from `src/`. Use named exports: `src/main.tsx`"
            + " renders `<App />` from `./App`, so `src/App.tsx` must `export function App`.");
    if (f.has("src/api/client.ts")) {
      rules.add(
          "Call the API through `request()` in `src/api/client.ts`: it prefixes `/api` and throws"
              + " `ApiError` with the server's message. A new call goes in a module in `src/api/`.");
    }
    if (f.has(CrudWeb.CUSTOM_ROUTES)) {
      rules.add(
          "A new page goes in `src/pages/` and is listed in `"
              + CrudWeb.CUSTOM_ROUTES
              + "`; a `label` puts it in the sidebar, with an `icon` from `src/icons.tsx`.");
    }
    if (f.has(CrudWeb.CUSTOM_DASHBOARD)) {
      rules.add(
          "A dashboard card is a component in `src/components/`, listed in `"
              + CrudWeb.CUSTOM_DASHBOARD
              + "`.");
    }
    if (f.has("src/index.css")) {
      rules.add(
          "Styles are in `src/index.css` (`.card`, `.badge` with `.ok`/`.warn`/`.danger`,"
              + " `.button`, `.muted`); add a CSS module only where a component needs its own.");
    }
    rules.add(
        "Tests: Vitest with Testing Library in jsdom (`src/setupTests.ts` adds jest-dom and stubs"
            + " what jsdom lacks). Mock API modules with `vi.mock`, render pages in a"
            + " `MemoryRouter`, and wait for loaded data with `findBy…`.");
    return rules;
  }

  // ── Helpers ───────────────────────────────────────────────────────────────

  private static String block(String name, String body) {
    return "<!-- git-agent:"
        + name
        + " start -->\n"
        + body
        + "<!-- git-agent:"
        + name
        + " end -->\n\n";
  }

  private static String cell(String text) {
    return text == null ? "" : text.replace("|", "\\|").replace('\n', ' ').strip();
  }
}

package com.lantz.gitagent.tools;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.json.JsonReadFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.lantz.gitagent.config.GitAgentProperties;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import org.xml.sax.SAXException;

/**
 * Model-free help for the repair rounds of generated apps: a {@code tsconfig} reference to a file
 * that doesn't exist is dropped, and the failed tests of a Gradle build are read from its JUnit XML
 * reports so the planner sees which tests failed and why.
 */
final class BuildRepairs {

  private static final Logger log = LoggerFactory.getLogger(BuildRepairs.class);

  private BuildRepairs() {}

  private static final ObjectMapper JSONC =
      JsonMapper.builder()
          .enable(JsonReadFeature.ALLOW_JAVA_COMMENTS)
          .enable(JsonReadFeature.ALLOW_TRAILING_COMMA)
          .build();

  // tsc: "tsconfig.json(25,18): error TS6053: File '/abs/tsconfig.node.json' not found."
  private static final Pattern MISSING_REFERENCE =
      Pattern.compile(
          "((?:[\\w.-]+/)*tsconfig[\\w.-]*\\.json)\\(\\d+,\\d+\\): error TS6053: File '([^']+)'"
              + " not found");

  // tsc, with no Vite client types: "error TS2339: Property 'env' does not exist on type
  // 'ImportMeta'." or "error TS2307: Cannot find module './A.css' or its corresponding type …".
  private static final Pattern NO_VITE_TYPES =
      Pattern.compile(
          "Property 'env' does not exist on type 'ImportMeta'"
              + "|error TS2307: Cannot find module '[^']+\\.(?:css|scss|svg|png|jpe?g|gif|webp)'");

  static final String VITE_ENV = "src/vite-env.d.ts";
  static final String VITE_REFERENCE = "/// <reference types=\"vite/client\" />";

  /**
   * Gives a Vite app the Vite client types ({@code import.meta.env}, CSS and image imports): a
   * {@code src/vite-env.d.ts} with the {@code vite/client} reference, or the reference put first in
   * the one there. In run 22 the planner left the file out; tsc failed on {@code import.meta.env}
   * and a CSS import, and the coder's {@code vite-env.d.ts} was 580 lines that didn't parse.
   *
   * @param buildOutput the failed build's output
   * @param files the project's files; the changed file is updated here
   * @return the changed file and a note, or nothing
   */
  static ImportFixer.Fixes viteClientTypes(String buildOutput, Map<String, String> files) {
    Map<String, String> changed = new LinkedHashMap<>();
    List<String> notes = new ArrayList<>();
    String pkg = files.get("package.json");
    if (buildOutput == null
        || pkg == null
        || !pkg.contains("\"vite\"")
        || !NO_VITE_TYPES.matcher(buildOutput).find()) {
      return new ImportFixer.Fixes(changed, notes);
    }
    String env = files.get(VITE_ENV);
    if (env == null) {
      changed.put(VITE_ENV, VITE_REFERENCE + "\n");
      notes.add(VITE_ENV + ": added (Vite client types)");
    } else if (!env.contains("vite/client")) {
      changed.put(VITE_ENV, VITE_REFERENCE + "\n" + env);
      notes.add(VITE_ENV + ": references the Vite client types");
    }
    files.putAll(changed);
    return new ImportFixer.Fixes(changed, notes);
  }

  // tsc: "tsconfig.json(18,15): error TS5090: Non-relative paths are not allowed when 'baseUrl' is
  // not set."
  private static final Pattern NO_BASE_URL =
      Pattern.compile("([\\w./-]*tsconfig[\\w.-]*\\.json)\\(\\d+,\\d+\\): error TS5090");

  /**
   * Sets {@code compilerOptions.baseUrl} to {@code "."} in a {@code tsconfig*.json} whose {@code
   * paths} are non-relative without one (TS5090; run 23's last round wrote {@code "@/*": ["src/*"]}
   * and left the build failing on it).
   *
   * @param buildOutput the failed build's output
   * @param files the project's files; changed files are updated here
   * @return the changed files and a note each
   */
  static ImportFixer.Fixes tsconfigBaseUrl(String buildOutput, Map<String, String> files) {
    Map<String, String> changed = new LinkedHashMap<>();
    List<String> notes = new ArrayList<>();
    if (buildOutput == null) {
      return new ImportFixer.Fixes(changed, notes);
    }
    Matcher m = NO_BASE_URL.matcher(buildOutput);
    while (m.find()) {
      String config = m.group(1);
      String content = files.get(config);
      if (content == null || changed.containsKey(config)) {
        continue;
      }
      try {
        if (JSONC.readTree(content) instanceof ObjectNode root
            && root.get("compilerOptions") instanceof ObjectNode options
            && !options.has("baseUrl")) {
          options.put("baseUrl", ".");
          changed.put(config, root.toPrettyString() + "\n");
          notes.add(config + ": baseUrl \".\" (its paths are non-relative)");
        }
      } catch (JsonProcessingException e) {
        log.debug("BuildRepairs: {} isn't JSON: {}", config, e.getMessage());
      }
    }
    files.putAll(changed);
    return new ImportFixer.Fixes(changed, notes);
  }

  // MockMvc: jsonPath("$").isList() — the method is isArray().
  private static final Pattern JSON_PATH_IS_LIST =
      Pattern.compile("(jsonPath\\([^)]*\\)\\s*\\.)isList\\(\\)");

  // MockMvc: jsonPath("$.x").value(45000.00, 0.001) — a delta that JsonPathResultMatchers.value
  // doesn't take.
  private static final Pattern JSON_PATH_DELTA =
      Pattern.compile(
          "(jsonPath\\([^)]*\\)\\s*\\.value\\(\\s*-?[\\d.]+[dDfF]?)\\s*,\\s*-?[\\d.]+[dDfF]?\\s*\\)");

  /**
   * Drops the delta from {@code jsonPath(…).value(number, delta)}, which doesn't exist (javac: "no
   * suitable method found for value(double,double)"; run 23's tests, for two rounds). Spring reads
   * the JSON number as the expected value's type, so {@code value(45000.00)} matches 45000.0.
   *
   * @param files the project's files; changed tests are updated here
   * @return the changed tests and a note each
   */
  static ImportFixer.Fixes jsonPathDeltas(Map<String, String> files) {
    Map<String, String> changed = new LinkedHashMap<>();
    List<String> notes = new ArrayList<>();
    for (Map.Entry<String, String> e : files.entrySet()) {
      String content = e.getValue();
      if (!e.getKey().endsWith(".java") || content == null || !content.contains("jsonPath(")) {
        continue;
      }
      // Run 24: jsonPath("$").isList(), which JsonPathResultMatchers calls isArray().
      content = JSON_PATH_IS_LIST.matcher(content).replaceAll("$1isArray()");
      boolean listFixed = !content.equals(e.getValue());
      Matcher m = JSON_PATH_DELTA.matcher(content);
      int count = 0;
      StringBuilder out = new StringBuilder();
      while (m.find()) {
        m.appendReplacement(out, Matcher.quoteReplacement(m.group(1) + ")"));
        count++;
      }
      m.appendTail(out);
      if (count > 0 || listFixed) {
        changed.put(e.getKey(), out.toString());
        notes.add(
            e.getKey()
                + (count > 0 ? ": dropped " + count + " jsonPath value delta(s)" : ":")
                + (listFixed ? " jsonPath isList() → isArray()" : ""));
      }
    }
    files.putAll(changed);
    return new ImportFixer.Fixes(changed, notes);
  }

  // Hibernate, at startup: "PathElementException: Could not resolve attribute 'departmentId' of
  // 'com.x.entity.Employee'".
  private static final Pattern UNRESOLVED_ATTRIBUTE =
      Pattern.compile("Could not resolve attribute '(\\w+)Id' of '(?:[\\w$]+\\.)*(\\w+)'");

  /**
   * Gives a derived {@code findByXId(id)} query an explicit {@code @Query} over the relation's id
   * when Hibernate can't resolve {@code xId}: the entity has a relation {@code x} and a {@code
   * getXId()} getter, which Spring Data takes for an attribute (run 23: {@code
   * EmployeeRepository.findByDepartmentId}; the context failed to load, and tests-only rounds
   * couldn't reach the repository).
   *
   * @param buildOutput the failed build's output
   * @param files the project's files; changed repositories are updated here
   * @return the changed repositories and a note each
   */
  static ImportFixer.Fixes relationIdQueries(String buildOutput, Map<String, String> files) {
    Map<String, String> changed = new LinkedHashMap<>();
    List<String> notes = new ArrayList<>();
    if (buildOutput == null) {
      return new ImportFixer.Fixes(changed, notes);
    }
    Matcher m = UNRESOLVED_ATTRIBUTE.matcher(buildOutput);
    while (m.find()) {
      String relation = m.group(1);
      String entity = m.group(2);
      if (!hasRelation(files, entity, relation)) {
        continue;
      }
      String method =
          "findBy" + Character.toUpperCase(relation.charAt(0)) + relation.substring(1) + "Id";
      // Run 23 too: "@Query("SELECT sr FROM SalaryRecord sr … WHERE sr.employeeId = :id")".
      Pattern inQuery = Pattern.compile("\\b(\\w+)\\." + relation + "Id\\b");
      Pattern declaration =
          Pattern.compile(
              "(?m)^([ \\t]*)((?:public\\s+)?[\\w<>, ?]+\\s+"
                  + method
                  + "\\s*\\(\\s*(?:final\\s+)?)([\\w.]+)\\s+(\\w+)(\\s*\\)\\s*;)");
      for (Map.Entry<String, String> e : files.entrySet()) {
        String path = e.getKey();
        String content = changed.getOrDefault(path, e.getValue());
        if (!path.endsWith("Repository.java")
            || content == null
            || !content.contains("<" + entity + ",")) {
          continue;
        }
        String requeried = queriedRelationIds(content, inQuery, relation);
        if (!requeried.equals(content)) {
          changed.put(path, requeried);
          notes.add(path + ": its @Query uses " + relation + ".id, not " + relation + "Id");
          continue;
        }
        Matcher d = declaration.matcher(content);
        if (!d.find() || content.substring(0, d.start()).stripTrailing().endsWith(")")) {
          continue;
        }
        String param = d.group(4);
        String query =
            d.group(1)
                + "@org.springframework.data.jpa.repository.Query(\"SELECT e FROM "
                + entity
                + " e WHERE e."
                + relation
                + ".id = :"
                + param
                + "\")\n"
                + d.group(1)
                + d.group(2)
                + "@org.springframework.data.repository.query.Param(\""
                + param
                + "\") "
                + d.group(3)
                + " "
                + param
                + d.group(5);
        changed.put(path, content.substring(0, d.start()) + query + content.substring(d.end()));
        notes.add(path + ": " + method + " queries " + relation + ".id");
      }
    }
    files.putAll(changed);
    return new ImportFixer.Fixes(changed, notes);
  }

  /** Whether the entity's file declares a field named {@code relation}. */
  private static boolean hasRelation(Map<String, String> files, String entity, String relation) {
    Pattern field = Pattern.compile("\\s" + relation + "\\s*;");
    return files.entrySet().stream()
        .anyMatch(
            e ->
                e.getKey().endsWith("/" + entity + ".java")
                    && e.getValue() != null
                    && field.matcher(e.getValue()).find());
  }

  /** The repository with {@code alias.xId} made {@code alias.x.id} in its {@code @Query} lines. */
  private static String queriedRelationIds(String content, Pattern inQuery, String relation) {
    StringBuilder out = new StringBuilder();
    for (String line : content.split("\n", -1)) {
      out.append(
              line.contains("@Query")
                  ? inQuery.matcher(line).replaceAll("$1." + relation + ".id")
                  : line)
          .append('\n');
    }
    return out.substring(0, out.length() - 1);
  }

  /**
   * Drops the notes a coder left after the code in each Java and script file ({@link
   * AppGenerator#withoutTrailingProse}), and before a Java file's package line ({@link
   * AppGenerator#withoutLeadingProse}).
   *
   * @param files the project's files; changed files are updated here
   * @return the changed files and a note each
   */
  static ImportFixer.Fixes trailingProse(Map<String, String> files) {
    Map<String, String> changed = new LinkedHashMap<>();
    List<String> notes = new ArrayList<>();
    for (Map.Entry<String, String> e : files.entrySet()) {
      String path = e.getKey();
      boolean java = path.endsWith(".java");
      if (e.getValue() == null || !(java || path.matches(".*\\.(ts|tsx|js|jsx|mjs)$"))) {
        continue;
      }
      List<String> lines = e.getValue().lines().toList();
      List<String> kept =
          AppGenerator.withoutTrailingProse(
              java ? AppGenerator.withoutLeadingProse(lines) : lines, java);
      if (kept.size() < lines.size()) {
        changed.put(path, String.join("\n", kept) + "\n");
        notes.add(path + ": dropped the notes around its code");
      }
    }
    files.putAll(changed);
    return new ImportFixer.Fixes(changed, notes);
  }

  /** Hamcrest matchers whose names Mockito's ArgumentMatchers doesn't also have. */
  static final List<String> HAMCREST_NAMES =
      List.of(
          "is",
          "equalTo",
          "hasSize",
          "closeTo",
          "containsString",
          "notNullValue",
          "nullValue",
          "hasItem",
          "hasItems",
          "empty",
          "emptyString",
          "greaterThan",
          "greaterThanOrEqualTo",
          "lessThan",
          "lessThanOrEqualTo",
          "instanceOf",
          "not",
          "allOf",
          "anyOf",
          "everyItem",
          "hasKey",
          "hasEntry",
          "comparesEqualTo",
          "containsInAnyOrder",
          "blankString",
          "sameInstance",
          "hasToString",
          "matchesPattern");

  private static final Pattern HAMCREST_WILDCARD =
      Pattern.compile("(?m)^import static org\\.hamcrest\\.(?:Core)?Matchers\\.\\*;[ \\t]*$");

  private static final Pattern MOCKITO_WILDCARD =
      Pattern.compile(
          "(?m)^import static org\\.mockito\\.(?:Argument)?Matchers?\\.\\*;|"
              + "(?m)^import static org\\.mockito\\.(?:Mockito|ArgumentMatchers|BDDMockito)\\.\\*;");

  /**
   * Replaces {@code import static org.hamcrest.Matchers.*} with imports of the matchers the test
   * uses, when it also imports Mockito's matchers by wildcard: both have {@code any}, so javac
   * reports "reference to any is ambiguous" at every {@code any(…)} (run 24: four rounds, each
   * undone). Names both libraries have are left to Mockito.
   *
   * @param files the project's files; changed tests are updated here
   * @return the changed tests and a note each
   */
  static ImportFixer.Fixes hamcrestWildcard(Map<String, String> files) {
    Map<String, String> changed = new LinkedHashMap<>();
    List<String> notes = new ArrayList<>();
    for (Map.Entry<String, String> e : files.entrySet()) {
      String content = e.getValue();
      if (!e.getKey().endsWith(".java")
          || content == null
          || !MOCKITO_WILDCARD.matcher(content).find()) {
        continue;
      }
      Matcher m = HAMCREST_WILDCARD.matcher(content);
      if (!m.find()) {
        continue;
      }
      StringBuilder imports = new StringBuilder();
      for (String name : HAMCREST_NAMES) {
        if (Pattern.compile("(?<![\\w.])" + name + "\\s*\\(").matcher(content).find()) {
          imports
              .append(imports.isEmpty() ? "" : "\n")
              .append("import static org.hamcrest.Matchers.")
              .append(name)
              .append(';');
        }
      }
      changed.put(
          e.getKey(), content.substring(0, m.start()) + imports + content.substring(m.end()));
      notes.add(e.getKey() + ": imports the Hamcrest matchers it uses (any was ambiguous)");
    }
    files.putAll(changed);
    return new ImportFixer.Fixes(changed, notes);
  }

  // A script's stylesheet import: "import styles from './A.module.css';", "import './a.css';".
  // A default import of a plain stylesheet: "import styles from './Header.css';".
  private static final Pattern PLAIN_CSS_DEFAULT_IMPORT =
      Pattern.compile(
          "(?m)^(import\\s+[\\w$]+\\s+from\\s+(['\"]))(\\.{1,2}/[^'\"]+?)(?<!\\.module)\\.css\\2");

  /**
   * Turns a stylesheet a script imports as an object into a CSS module. Vite gives a plain {@code
   * .css} file no default export, so {@code import styles from './Header.css'} fails {@code vite
   * build} after {@code tsc} passes (run 33: 18 files, the web app's only error after five rounds).
   * The import names {@code Header.module.css}, and the file is renamed, or copied when another
   * file still imports the plain one for its side effects. A missing file is left to {@link
   * #missingStylesheets}.
   *
   * @param files the project's files; changed files are updated here (a rename maps the old path to
   *     null)
   * @return the changed files and a note each
   */
  static ImportFixer.Fixes cssModuleImports(Map<String, String> files) {
    Map<String, String> changed = new LinkedHashMap<>();
    List<String> notes = new ArrayList<>();
    Set<String> stylesheets = new LinkedHashSet<>();
    for (Map.Entry<String, String> e : List.copyOf(files.entrySet())) {
      String path = e.getKey();
      if (e.getValue() == null || !path.matches(".*\\.(ts|tsx|js|jsx|mjs)$")) {
        continue;
      }
      String dir = path.contains("/") ? path.substring(0, path.lastIndexOf('/') + 1) : "";
      Matcher m = PLAIN_CSS_DEFAULT_IMPORT.matcher(e.getValue());
      StringBuilder sb = new StringBuilder();
      List<String> modules = new ArrayList<>();
      while (m.find()) {
        stylesheets.add(java.nio.file.Path.of(dir + m.group(3) + ".css").normalize().toString());
        modules.add(m.group(3).substring(m.group(3).lastIndexOf('/') + 1) + ".module.css");
        m.appendReplacement(
            sb, Matcher.quoteReplacement(m.group(1) + m.group(3) + ".module.css" + m.group(2)));
      }
      if (!modules.isEmpty()) {
        m.appendTail(sb);
        files.put(path, sb.toString());
        changed.put(path, sb.toString());
        notes.add(
            path + ": imports its styles as a CSS module (" + String.join(", ", modules) + ")");
      }
    }
    for (String css : stylesheets) {
      String content = files.get(css);
      if (content == null) {
        continue;
      }
      String module = css.substring(0, css.length() - ".css".length()) + ".module.css";
      String name = css.substring(css.lastIndexOf('/') + 1);
      boolean stillImported =
          files.values().stream()
              .anyMatch(
                  v ->
                      v != null && (v.contains("/" + name + "'") || v.contains("/" + name + "\"")));
      files.put(module, content);
      changed.put(module, content);
      if (stillImported) {
        notes.add(css + ": copied to " + module);
      } else {
        files.remove(css);
        changed.put(css, null);
        notes.add(css + ": renamed to " + module);
      }
    }
    return new ImportFixer.Fixes(changed, notes);
  }

  private static final Pattern STYLESHEET_IMPORT =
      Pattern.compile(
          "(?m)^import\\s+(?:[\\w$]+\\s+from\\s+)?['\"](\\.{1,2}/[^'\"]+\\.(?:css|scss|sass|less))['\"]");

  /**
   * Writes an empty stylesheet for each relative stylesheet import whose file doesn't exist: Vite
   * fails the build on it ('Could not resolve "./EmployeesTable.module.css"'), after tsc passes. An
   * empty CSS module leaves the class names undefined, which renders. Run 24: three pages imported
   * a stylesheet nobody wrote, and four rounds never added it.
   *
   * @param files the project's files; new stylesheets are added here
   * @return the new stylesheets and a note each
   */
  static ImportFixer.Fixes missingStylesheets(Map<String, String> files) {
    Map<String, String> changed = new LinkedHashMap<>();
    List<String> notes = new ArrayList<>();
    for (Map.Entry<String, String> e : files.entrySet()) {
      String path = e.getKey();
      if (e.getValue() == null || !path.matches(".*\\.(ts|tsx|js|jsx|mjs)$")) {
        continue;
      }
      Matcher m = STYLESHEET_IMPORT.matcher(e.getValue());
      while (m.find()) {
        String dir = path.contains("/") ? path.substring(0, path.lastIndexOf('/') + 1) : "";
        String target = java.nio.file.Path.of(dir + m.group(1)).normalize().toString();
        if (!target.startsWith("..")
            && !files.containsKey(target)
            && !changed.containsKey(target)) {
          changed.put(target, "/* Styles for " + path.substring(dir.length()) + ". */\n");
          notes.add(target + ": written empty (imported by " + path + ")");
        }
      }
    }
    files.putAll(changed);
    return new ImportFixer.Fixes(changed, notes);
  }

  // javac: "A.java:73: error: cannot find symbol", then the line, "^", "symbol:   method
  // getStatus()" and "location: variable exception of type ResponseStatusException".
  private static final Pattern GET_STATUS_ERROR =
      Pattern.compile(
          "(\\S+\\.java):\\d+: error: cannot find symbol\\R.*\\R.*\\R\\s*symbol:\\s+method"
              + " getStatus\\(\\)\\R\\s*location: variable (\\w+) of type ResponseStatusException");

  /**
   * Makes {@code e.getStatus()} on a {@code ResponseStatusException} {@code e.getStatusCode()}:
   * Spring 6 removed {@code getStatus()} (run 24: eight in one service test). The exception built
   * with an {@code HttpStatus} returns that same constant, so {@code
   * assertEquals(HttpStatus.NOT_FOUND, …)} still holds.
   *
   * @param buildOutput the failed build's output
   * @param files the project's files; changed tests are updated here
   * @return the changed files and a note each
   */
  static ImportFixer.Fixes responseStatusGetStatus(String buildOutput, Map<String, String> files) {
    Map<String, String> changed = new LinkedHashMap<>();
    List<String> notes = new ArrayList<>();
    Matcher m = GET_STATUS_ERROR.matcher(buildOutput == null ? "" : buildOutput);
    while (m.find()) {
      String path = projectPath(m.group(1), files);
      if (path == null) {
        continue;
      }
      String content = changed.getOrDefault(path, files.get(path));
      String fixed = content.replace(m.group(2) + ".getStatus()", m.group(2) + ".getStatusCode()");
      if (!fixed.equals(content)) {
        if (!changed.containsKey(path)) {
          notes.add(path + ": ResponseStatusException.getStatus() → getStatusCode()");
        }
        changed.put(path, fixed);
      }
    }
    files.putAll(changed);
    return new ImportFixer.Fixes(changed, notes);
  }

  // javac: "A.java:14: error: package tools.jackson.databind does not exist" (Jackson 3 on Boot 3).
  private static final Pattern JACKSON3_ERROR =
      Pattern.compile(
          "(\\S+\\.java):\\d+: error: package tools\\.jackson\\.[\\w.]+ does not exist");

  // javac: "A.java:5: error: package com.fasterxml.jackson.databind does not exist" (Jackson 2 on
  // Boot 4). Only databind and core moved: the annotations stay in
  // com.fasterxml.jackson.annotation.
  private static final Pattern JACKSON2_ERROR =
      Pattern.compile(
          "(\\S+\\.java):\\d+: error: package com\\.fasterxml\\.jackson\\.(?:databind|core)[\\w.]*"
              + " does not exist");

  /**
   * Puts a file's Jackson imports on the Jackson the app's Spring Boot ships, in a file javac can't
   * compile for them. Spring Boot 3 ships Jackson 2 (run 24: a controller test imported {@code
   * tools.jackson.databind.ObjectMapper}); Boot 4 ships Jackson 3, where databind and core moved to
   * {@code tools.jackson} and {@code JsonProcessingException} became {@code JacksonException}.
   *
   * @param buildOutput the failed build's output
   * @param files the project's files; changed files are updated here
   * @return the changed files and a note each
   */
  static ImportFixer.Fixes jackson2Imports(String buildOutput, Map<String, String> files) {
    Map<String, String> changed = new LinkedHashMap<>();
    List<String> notes = new ArrayList<>();
    boolean boot4 = boot4(files);
    Matcher m =
        (boot4 ? JACKSON2_ERROR : JACKSON3_ERROR).matcher(buildOutput == null ? "" : buildOutput);
    while (m.find()) {
      String path = projectPath(m.group(1), files);
      if (path == null || changed.containsKey(path)) {
        continue;
      }
      String content = files.get(path);
      String fixed =
          boot4
              ? content
                  .replace(
                      "com.fasterxml.jackson.core.JsonProcessingException",
                      "tools.jackson.core.JacksonException")
                  .replaceAll("\\bJsonProcessingException\\b", "JacksonException")
                  .replaceAll(
                      "(?m)^import (static )?com\\.fasterxml\\.jackson\\.(databind|core)\\.",
                      "import $1tools.jackson.$2.")
              : content.replaceAll(
                  "(?m)^import (static )?tools\\.jackson\\.", "import $1com.fasterxml.jackson.");
      if (!fixed.equals(content)) {
        changed.put(path, fixed);
        notes.add(
            path
                + (boot4
                    ? ": Jackson 3 imports (Spring Boot 4), not com.fasterxml.jackson"
                    : ": Jackson 2 imports (Spring Boot 3), not tools.jackson"));
      }
    }
    files.putAll(changed);
    return new ImportFixer.Fixes(changed, notes);
  }

  /**
   * Turns {@code @MockBean} and {@code @SpyBean} into {@code @MockitoBean} and
   * {@code @MockitoSpyBean} in an app on Spring Boot 4, which removed the old ones (models trained
   * on Boot 3 still write them).
   *
   * @param files the project's files; changed files are updated here
   * @return the changed files and a note each
   */
  static ImportFixer.Fixes mockitoBeans(Map<String, String> files) {
    Map<String, String> changed = new LinkedHashMap<>();
    List<String> notes = new ArrayList<>();
    if (!boot4(files)) {
      return new ImportFixer.Fixes(changed, notes);
    }
    for (Map.Entry<String, String> e : files.entrySet()) {
      String content = e.getValue();
      if (!e.getKey().endsWith(".java")
          || content == null
          || !(content.contains("@MockBean") || content.contains("@SpyBean"))) {
        continue;
      }
      String fixed =
          content
              .replace(
                  "org.springframework.boot.test.mock.mockito.MockBean",
                  "org.springframework.test.context.bean.override.mockito.MockitoBean")
              .replace(
                  "org.springframework.boot.test.mock.mockito.SpyBean",
                  "org.springframework.test.context.bean.override.mockito.MockitoSpyBean")
              .replaceAll("@MockBean\\b", "@MockitoBean")
              .replaceAll("@SpyBean\\b", "@MockitoSpyBean");
      if (!fixed.equals(content)) {
        changed.put(e.getKey(), fixed);
        notes.add(e.getKey() + ": @MockBean → @MockitoBean (Spring Boot 4)");
      }
    }
    files.putAll(changed);
    return new ImportFixer.Fixes(changed, notes);
  }

  // Whether the project's build file puts it on Spring Boot 4 or later.
  private static boolean boot4(Map<String, String> files) {
    return AppGenerator.isBoot4(AppGenerator.bootVersion(files, null));
  }

  private static final Pattern NAMED_APP =
      Pattern.compile("export\\s+(?:function|const|class)\\s+App\\b|export\\s*\\{[^}]*\\bApp\\b");

  /**
   * Gives {@code src/App.tsx} the named export the scaffold's {@code src/main.tsx} imports ({@code
   * import { App } from './App'}) when the coder wrote only a default export: {@code export default
   * function App} becomes {@code export function App} plus {@code export default App}, and a bare
   * {@code export default App;} gains {@code export { App };}.
   *
   * @param files the project's files; a changed {@code App.tsx} is updated here
   * @return the changed file and a note, or nothing
   */
  static ImportFixer.Fixes namedAppExport(Map<String, String> files) {
    Map<String, String> changed = new LinkedHashMap<>();
    List<String> notes = new ArrayList<>();
    String path = "src/App.tsx";
    String content = files.get(path);
    if (content != null && !NAMED_APP.matcher(content).find()) {
      String fixed = null;
      if (content.contains("export default function App")) {
        fixed =
            content.replace("export default function App", "export function App").stripTrailing()
                + "\n\nexport default App;\n";
      } else if (content.matches("(?s).*export\\s+default\\s+App\\s*;?.*")) {
        fixed = content.stripTrailing() + "\nexport { App };\n";
      }
      if (fixed != null) {
        changed.put(path, fixed);
        notes.add(path + ": exports App by name (src/main.tsx imports { App })");
      }
    }
    files.putAll(changed);
    return new ImportFixer.Fixes(changed, notes);
  }

  // A top-level "void name;" line, which coders add to mark names used.
  private static final Pattern VOID_LINE = Pattern.compile("(?m)^void [\\w$.]+;[ \\t]*\\R?");

  /**
   * A script without its top-level {@code void name;} lines. Coders pile them after the component
   * to mark imports and locals used (run 23: 90 lines in four pages); a local or a type named there
   * is an error (TS2304, TS2693), 40 of the web app's errors.
   *
   * @param path the file's path
   * @param content its content
   * @return the content without those lines
   */
  static String withoutVoidLines(String path, String content) {
    if (content == null || !path.matches(".*\\.(ts|tsx|js|jsx|mjs)$")) {
      return content;
    }
    return VOID_LINE.matcher(content).replaceAll("");
  }

  /**
   * Drops the top-level {@code void name;} lines from every script ({@link #withoutVoidLines}).
   *
   * @param files the project's files; changed files are updated here
   * @return the changed files and a note each
   */
  static ImportFixer.Fixes voidLines(Map<String, String> files) {
    Map<String, String> changed = new LinkedHashMap<>();
    List<String> notes = new ArrayList<>();
    for (Map.Entry<String, String> e : files.entrySet()) {
      String fixed = withoutVoidLines(e.getKey(), e.getValue());
      if (fixed != null && !fixed.equals(e.getValue())) {
        changed.put(e.getKey(), fixed);
        notes.add(e.getKey() + ": dropped its top-level void lines");
      }
    }
    files.putAll(changed);
    return new ImportFixer.Fixes(changed, notes);
  }

  /**
   * Drops a stylesheet rule's opening line that the coder wrote twice in a row, such as {@code
   * ".field {"} then {@code "  .field {"}, when that leaves the file's braces unclosed (run 36:
   * postcss stopped the bundle at "Unclosed block", and two repair rounds didn't see it). A file
   * whose braces balance is real nesting and is left alone.
   *
   * @param files the project's files; changed files are updated here
   * @return the changed files and a note each
   */
  static ImportFixer.Fixes doubledCssOpeners(Map<String, String> files) {
    Map<String, String> changed = new LinkedHashMap<>();
    List<String> notes = new ArrayList<>();
    for (Map.Entry<String, String> e : files.entrySet()) {
      String css = e.getValue();
      if (css == null || !e.getKey().endsWith(".css") || count(css, '{') <= count(css, '}')) {
        continue;
      }
      List<String> lines = new ArrayList<>(List.of(css.split("\n", -1)));
      for (int i = 1; i < lines.size(); i++) {
        String opener = lines.get(i).strip();
        if (opener.endsWith("{") && opener.equals(lines.get(i - 1).strip())) {
          lines.remove(i);
          changed.put(e.getKey(), String.join("\n", lines));
          notes.add(e.getKey() + ": dropped a repeated \"" + opener + "\" line (unclosed block)");
          break;
        }
      }
    }
    files.putAll(changed);
    return new ImportFixer.Fixes(changed, notes);
  }

  private static long count(String text, char c) {
    return text.chars().filter(ch -> ch == c).count();
  }

  private static final Pattern CONFLICT_START = Pattern.compile("<{7}(\\s.*)?");
  private static final Pattern CONFLICT_MIDDLE = Pattern.compile("={7}");
  private static final Pattern CONFLICT_END = Pattern.compile(">{7}(\\s.*)?");

  /**
   * A Java or script file without merge-conflict marker lines. A coder answer that mixes in
   * search/replace edit syntax leaves {@code =======} in the code (run 32: one in a hook, which tsc
   * stopped at, and which every repair round's edits tripped over). In a {@code <<<<<<<} … {@code
   * =======} … {@code >>>>>>>} block the part after the middle marker is kept, as in an edit block;
   * a lone marker line is dropped.
   *
   * @param path the file's path
   * @param content its content
   * @return the content without those lines
   */
  static String withoutConflictMarkers(String path, String content) {
    if (content == null || !path.matches(".*\\.(java|kt|ts|tsx|js|jsx|mjs|css)$")) {
      return content;
    }
    StringBuilder out = new StringBuilder();
    boolean skipping = false;
    for (String line : content.split("\n", -1)) {
      String bare = line.stripTrailing();
      if (CONFLICT_START.matcher(bare).matches()) {
        skipping = true;
      } else if (CONFLICT_MIDDLE.matcher(bare).matches() || CONFLICT_END.matcher(bare).matches()) {
        skipping = false;
      } else if (!skipping) {
        out.append(line).append('\n');
      }
    }
    return out.substring(0, Math.max(0, out.length() - 1));
  }

  /**
   * Drops merge-conflict marker lines from every Java and script file ({@link
   * #withoutConflictMarkers}).
   *
   * @param files the project's files; changed files are updated here
   * @return the changed files and a note each
   */
  static ImportFixer.Fixes conflictMarkers(Map<String, String> files) {
    Map<String, String> changed = new LinkedHashMap<>();
    List<String> notes = new ArrayList<>();
    for (Map.Entry<String, String> e : files.entrySet()) {
      String fixed = withoutConflictMarkers(e.getKey(), e.getValue());
      if (fixed != null && !fixed.equals(e.getValue())) {
        changed.put(e.getKey(), fixed);
        notes.add(e.getKey() + ": dropped merge-conflict marker lines");
      }
    }
    files.putAll(changed);
    return new ImportFixer.Fixes(changed, notes);
  }

  private static final Pattern PACKAGE_LINE = Pattern.compile("(?m)^package\\s+([\\w.]+)\\s*;");

  private static final Pattern TYPE_DECLARATION =
      Pattern.compile(
          "(?m)^(?:(?:public|final|abstract|sealed|non-sealed|static)\\s+)*"
              + "(?:class|interface|enum|record|@interface)\\s+(\\w+)");

  /**
   * Moves the types a model pasted after a Java file's own into files of their own. Run 35: a
   * repair rewrote {@code ProductServiceImpl.java} with four DTO records after the class, each from
   * its {@code package} line on; javac's "class, interface, enum, or record expected" stopped the
   * build, and five rounds were each undone. A type whose file exists is dropped (that file is the
   * one the rest of the app was built against); one without a file gets it.
   *
   * @param files the project's files; changed and new files are updated here
   * @return the changed and new files and a note per repaired file
   */
  static ImportFixer.Fixes concatenatedJavaTypes(Map<String, String> files) {
    Map<String, String> changed = new LinkedHashMap<>();
    List<String> notes = new ArrayList<>();
    for (Map.Entry<String, String> e : List.copyOf(files.entrySet())) {
      String path = e.getKey();
      String content = e.getValue();
      if (content == null || !path.endsWith(".java")) {
        continue;
      }
      List<Integer> starts = new ArrayList<>();
      List<String> packages = new ArrayList<>();
      Matcher m = PACKAGE_LINE.matcher(content);
      while (m.find()) {
        starts.add(m.start());
        packages.add(m.group(1));
      }
      String ownDir = packages.isEmpty() ? "" : packages.get(0).replace('.', '/') + "/";
      int slash = path.lastIndexOf('/') + 1;
      if (starts.size() < 2 || !path.substring(0, slash).endsWith(ownDir)) {
        continue;
      }
      String root = path.substring(0, slash - ownDir.length());
      List<String> moved = new ArrayList<>();
      for (int i = 1; i < starts.size(); i++) {
        String part =
            content.substring(
                starts.get(i), i + 1 < starts.size() ? starts.get(i + 1) : content.length());
        Matcher type = TYPE_DECLARATION.matcher(part);
        if (!type.find()) {
          continue;
        }
        String target = root + packages.get(i).replace('.', '/') + "/" + type.group(1) + ".java";
        if (files.get(target) != null) {
          moved.add(type.group(1) + " already had its file");
        } else {
          files.put(target, part);
          changed.put(target, part);
          moved.add(type.group(1) + " → " + target);
        }
      }
      String own = content.substring(0, starts.get(1));
      files.put(path, own);
      changed.put(path, own);
      notes.add(path + ": moved out the types pasted after it (" + String.join("; ", moved) + ")");
    }
    return new ImportFixer.Fixes(changed, notes);
  }

  static final String JEST_DOM_VERSION = "^6.6.3";
  static final String JEST_DOM_IMPORT = "import '@testing-library/jest-dom/vitest';";

  // tsc: "src/A.test.tsx(13,20): error TS2339: Property 'toBeInTheDocument' does not exist on type
  // 'Assertion<HTMLElement>'."
  private static final Pattern NO_JEST_DOM =
      Pattern.compile(
          "([\\w./-]+\\.[jt]sx?)\\(\\d+,\\d+\\): error TS2339: Property '(?:toBe|toHave)\\w*'"
              + " does not exist on type 'Assertion<");

  private static final Pattern SETUP_FILES =
      Pattern.compile("setupFiles\\s*:\\s*\\[?\\s*['\"](?:\\./)?([^'\"]+)['\"]");

  /**
   * Gives Vitest the jest-dom matchers ({@code toBeInTheDocument}, {@code toHaveClass}, …) when tsc
   * says an {@code Assertion} lacks them: {@code import '@testing-library/jest-dom/vitest'} in the
   * Vite config's {@code setupFiles} file (written if missing), else in each failing test, and
   * {@code @testing-library/jest-dom} in {@code package.json}. Runs 22 and 23: the config named a
   * {@code src/setupTests.ts} nobody wrote.
   *
   * @param buildOutput the failed build's output
   * @param files the project's files; changed files are updated here
   * @return the changed files and a note each
   */
  static ImportFixer.Fixes jestDomMatchers(String buildOutput, Map<String, String> files) {
    Map<String, String> changed = new LinkedHashMap<>();
    List<String> notes = new ArrayList<>();
    if (buildOutput == null || files.get("package.json") == null) {
      return new ImportFixer.Fixes(changed, notes);
    }
    Set<String> tests = new LinkedHashSet<>();
    Matcher m = NO_JEST_DOM.matcher(buildOutput);
    while (m.find()) {
      if (files.containsKey(m.group(1))) {
        tests.add(m.group(1));
      }
    }
    if (tests.isEmpty()) {
      return new ImportFixer.Fixes(changed, notes);
    }
    String setup = null;
    for (String config :
        List.of("vitest.config.ts", "vite.config.ts", "vitest.config.js", "vite.config.js")) {
      Matcher s = files.get(config) == null ? null : SETUP_FILES.matcher(files.get(config));
      if (s != null && s.find()) {
        setup = s.group(1);
        break;
      }
    }
    for (String target : setup == null ? tests : Set.of(setup)) {
      String content = files.get(target);
      if (content == null) {
        changed.put(target, JEST_DOM_IMPORT + "\n");
        notes.add(target + ": written, with the jest-dom matchers");
      } else if (!content.contains("jest-dom/vitest")) {
        changed.put(
            target,
            JEST_DOM_IMPORT
                + "\n"
                + content.replaceAll("(?m)^import ['\"]@testing-library/jest-dom['\"];?\\R", ""));
        notes.add(target + ": imports the jest-dom matchers for Vitest");
      }
    }
    if (!changed.isEmpty()) {
      addDevDependency(
          files, changed, notes, "@testing-library/jest-dom", JEST_DOM_VERSION, "the matchers");
    }
    files.putAll(changed);
    return new ImportFixer.Fixes(changed, notes);
  }

  static final String NODE_TYPES_VERSION = "22.10.0";

  // tsc on the Vite config: "vite.config.ts(3,18): error TS2307: Cannot find module 'path' …" or
  // "vite.config.ts(9,25): error TS2304: Cannot find name '__dirname'."
  private static final Pattern NO_NODE_TYPES =
      Pattern.compile(
          "vite\\.config\\.[jt]s\\(\\d+,\\d+\\): error"
              + " TS(?:2307: Cannot find module '(?:node:)?(?:path|url|fs)'|2304: Cannot find name"
              + " '(?:__dirname|process)')");

  /**
   * Adds {@code @types/node} to {@code package.json}'s devDependencies when tsc, checking {@code
   * vite.config.ts}, can't find {@code path} or {@code __dirname} (run 23).
   *
   * @param buildOutput the failed build's output
   * @param files the project's files; {@code package.json} is updated here
   * @return the changed {@code package.json} and a note, or nothing
   */
  static ImportFixer.Fixes nodeTypes(String buildOutput, Map<String, String> files) {
    Map<String, String> changed = new LinkedHashMap<>();
    List<String> notes = new ArrayList<>();
    if (buildOutput != null && NO_NODE_TYPES.matcher(buildOutput).find()) {
      addDevDependency(
          files, changed, notes, "@types/node", NODE_TYPES_VERSION, "vite.config uses Node");
    }
    files.putAll(changed);
    return new ImportFixer.Fixes(changed, notes);
  }

  // Vitest's failed-test header " FAIL  src/a.test.ts > Suite > test", and a spy-call diff's
  // expected/received lines "-   \"/api/items\"," / "+   \"/items\",".
  private static final Pattern VITEST_FAIL = Pattern.compile("^\\s*FAIL\\s+(\\S+) > .*");

  private static final Pattern EXPECTED_PATH = Pattern.compile("^-\\s+\"(/[^\"]*)\",?$");

  private static final Pattern RECEIVED_PATH = Pattern.compile("^\\+\\s+\"(/[^\"]*)\",?$");

  private static final Pattern PATH_PREFIX = Pattern.compile("/[\\w-]+");

  private static final Pattern CALLED_WITH =
      Pattern.compile("\\.(?:toHaveBeen(?:Last|Nth)?CalledWith|toBeCalledWith)\\(");

  /**
   * Where a test expects its API service to be called with {@code /api/items} but the service
   * passes {@code /items} to a client that adds {@code /api} itself, drops the prefix from that
   * test's {@code toHaveBeenCalledWith} paths. Only a test file vitest names, and only when every
   * mismatch it shows there is the same leading segment (run 26: 13 tests in one file, the build's
   * last failure).
   *
   * @param buildOutput the failed build's output (vitest's)
   * @param files the project's files; changed files are updated here
   * @return the changed tests and a note per test
   */
  static ImportFixer.Fixes calledPathPrefixes(String buildOutput, Map<String, String> files) {
    Map<String, Set<String>> prefixes = pathPrefixes(buildOutput, true);
    Map<String, String> changed = new LinkedHashMap<>();
    List<String> notes = new ArrayList<>();
    prefixes.forEach(
        (path, found) -> {
          String content = files.get(path);
          if (content == null || found.size() != 1 || found.contains("")) {
            return;
          }
          String prefix = found.iterator().next();
          String fixed =
              content
                  .lines()
                  .map(
                      l ->
                          CALLED_WITH.matcher(l).find()
                              ? l.replaceAll("(['\"`])" + Pattern.quote(prefix) + "(?=/)", "$1")
                              : l)
                  .collect(Collectors.joining("\n", "", content.endsWith("\n") ? "\n" : ""));
          if (!fixed.equals(content)) {
            files.put(path, fixed);
            changed.put(path, fixed);
            notes.add(
                path
                    + ": expects the paths the code calls with (without "
                    + prefix
                    + ", which its client adds)");
          }
        });
    return new ImportFixer.Fixes(changed, notes);
  }

  /**
   * Where the code calls its API client with {@code /api/items} though the client adds {@code /api}
   * itself (so the request goes to {@code /api/api/items}), drops the prefix from the paths in the
   * modules the failing test imports. Only when every mismatch vitest shows for that test is the
   * same leading segment, and a file of the app sets that segment alone as a base path (run 27: two
   * of four services, 35 failing tests).
   *
   * @param buildOutput the failed build's output (vitest's)
   * @param files the project's files; changed files are updated here
   * @return the changed modules and a note each
   */
  static ImportFixer.Fixes doubledPathPrefixes(String buildOutput, Map<String, String> files) {
    Map<String, String> changed = new LinkedHashMap<>();
    List<String> notes = new ArrayList<>();
    pathPrefixes(buildOutput, false)
        .forEach(
            (test, found) -> {
              String content = files.get(test);
              if (content == null || found.size() != 1 || found.contains("")) {
                return;
              }
              String prefix = found.iterator().next();
              Pattern base = Pattern.compile("(['\"`])" + Pattern.quote(prefix) + "\\1");
              Pattern literal = Pattern.compile("(['\"`])" + Pattern.quote(prefix) + "(?=/)");
              if (files.values().stream().noneMatch(c -> c != null && base.matcher(c).find())) {
                return;
              }
              for (String module : importedModules(content, files)) {
                String code = files.get(module);
                String fixed =
                    code.lines()
                        .map(l -> l.contains("fetch(") ? l : literal.matcher(l).replaceAll("$1"))
                        .collect(Collectors.joining("\n", "", code.endsWith("\n") ? "\n" : ""));
                if (!fixed.equals(code) && !changed.containsKey(module)) {
                  files.put(module, fixed);
                  changed.put(module, fixed);
                  notes.add(
                      module + ": calls its client without " + prefix + ", which the client adds");
                }
              }
            });
    return new ImportFixer.Fixes(changed, notes);
  }

  // An import's specifier: "from '@/api/itemsApi'", "from '../src/api/b'" or, after vi.mock, a
  // dynamic "await import('@/api/itemsApi')".
  private static final Pattern IMPORT_FROM =
      Pattern.compile("(?:from\\s+|import\\(\\s*)['\"]([^'\"]+)['\"]");

  // The app's non-test files a test imports, matched by file stem (the alias and relative forms
  // both end in the module's name).
  private static List<String> importedModules(String test, Map<String, String> files) {
    Set<String> stems = new LinkedHashSet<>();
    Matcher m = IMPORT_FROM.matcher(test);
    while (m.find()) {
      String spec = m.group(1);
      if (spec.startsWith(".") || spec.startsWith("@/")) {
        stems.add(spec.substring(spec.lastIndexOf('/') + 1));
      }
    }
    return files.entrySet().stream()
        .filter(e -> e.getValue() != null && !AppGenerator.isTestFile(e.getKey()))
        .filter(e -> stems.contains(stem(e.getKey())))
        .map(Map.Entry::getKey)
        .toList();
  }

  // The received path in the same call's diff: the next "+" path line before the array closes (a
  // call with more arguments lists the expected ones first: "-   \"/x\"," "-   ObjectContaining {"
  // "+   \"/api/x\",").
  private static Matcher receivedAfter(List<String> lines, int expectedLine) {
    for (int j = expectedLine + 1; j < lines.size(); j++) {
      String line = lines.get(j).strip();
      if (line.startsWith("]")) {
        return null;
      }
      Matcher received = RECEIVED_PATH.matcher(line);
      if (received.matches()) {
        return received;
      }
    }
    return null;
  }

  private static String stem(String path) {
    String name = path.substring(path.lastIndexOf('/') + 1);
    return name.contains(".") ? name.substring(0, name.indexOf('.')) : name;
  }

  /**
   * Per test file vitest names, the leading path segment each spy-call mismatch differs by: where
   * the expected path is that segment plus the received one ({@code expectedLonger}), or the
   * reverse. A mismatch of another kind adds "".
   */
  private static Map<String, Set<String>> pathPrefixes(String buildOutput, boolean expectedLonger) {
    Map<String, Set<String>> prefixes = new LinkedHashMap<>();
    List<String> lines = buildOutput == null ? List.of() : buildOutput.lines().toList();
    String file = null;
    for (int i = 0; i < lines.size(); i++) {
      Matcher f = VITEST_FAIL.matcher(lines.get(i));
      if (f.matches()) {
        file = f.group(1);
        continue;
      }
      Matcher expected = EXPECTED_PATH.matcher(lines.get(i).strip());
      Matcher received = file != null && expected.matches() ? receivedAfter(lines, i) : null;
      if (received == null) {
        continue;
      }
      String longer = expectedLonger ? expected.group(1) : received.group(1);
      String shorter = expectedLonger ? received.group(1) : expected.group(1);
      String prefix =
          longer.endsWith(shorter) ? longer.substring(0, longer.length() - shorter.length()) : "";
      prefixes
          .computeIfAbsent(file, k -> new LinkedHashSet<>())
          .add(PATH_PREFIX.matcher(prefix).matches() ? prefix : "");
    }
    return prefixes;
  }

  // tsc's syntax errors in a file: "src/a.ts(15,29): error TS1005: '>' expected."
  private static final Pattern TS_SYNTAX_ERROR =
      Pattern.compile("(?m)^([\\w./@-]+\\.ts)\\(\\d+,\\d+\\): error TS1\\d{3}:");

  // A JSX element: "<List />", "<a>…</a>".
  private static final Pattern JSX =
      Pattern.compile("<([A-Za-z][\\w.]*)(?:\\s[^<>]*)?/>|</[A-Za-z][\\w.]*>");

  /**
   * Renames a {@code .ts} file with JSX in it, which tsc fails to parse ("'>' expected"), to {@code
   * .tsx}; imports without an extension find it there (run 28: a route table, 14 errors five rounds
   * never fixed). The old path maps to {@code null} in the changes, so it is deleted.
   *
   * @param buildOutput the failed build's output (tsc's)
   * @param files the project's files; renamed here
   * @return the old path (null) and the new one, with a note each
   */
  static ImportFixer.Fixes jsxInTs(String buildOutput, Map<String, String> files) {
    Map<String, String> changed = new LinkedHashMap<>();
    List<String> notes = new ArrayList<>();
    Set<String> paths = new LinkedHashSet<>();
    Matcher m = TS_SYNTAX_ERROR.matcher(buildOutput == null ? "" : buildOutput);
    while (m.find()) {
      paths.add(m.group(1));
    }
    for (String path : paths) {
      String content = files.get(path);
      if (path.endsWith(".d.ts") || content == null || !JSX.matcher(content).find()) {
        continue;
      }
      String tsx = path + "x";
      files.remove(path);
      files.put(tsx, content);
      changed.put(path, null);
      changed.put(tsx, content);
      notes.add(path + ": renamed to " + tsx + " (it has JSX)");
    }
    return new ImportFixer.Fixes(changed, notes);
  }

  // vitest: "Error: No test suite found in file /abs/app/tests/pages/List.test.tsx"
  private static final Pattern NO_TEST_SUITE =
      Pattern.compile("No test suite found in file (\\S+)");

  // A test call: "describe(", "it.each(…)(", "test.skip(".
  private static final Pattern TEST_CALL =
      Pattern.compile("\\b(?:describe|it|test)(?:\\.\\w+)*\\s*\\(");

  /**
   * Removes a test file vitest found no tests in, when it has no test call at all: a coder's output
   * cut off after the mocks (run 29: 62 lines of {@code vi.mock} and no {@code describe}). It tests
   * nothing, and it fails the build on its own.
   *
   * @param buildOutput the build's output
   * @param files the project's files; removed files are dropped here
   * @return each removed file mapped to null, and a note each
   */
  static ImportFixer.Fixes emptyTestSuites(String buildOutput, Map<String, String> files) {
    Map<String, String> changed = new LinkedHashMap<>();
    List<String> notes = new ArrayList<>();
    Matcher m = NO_TEST_SUITE.matcher(buildOutput == null ? "" : buildOutput);
    while (m.find()) {
      String abs = m.group(1);
      String path =
          files.keySet().stream().filter(k -> abs.endsWith("/" + k)).findFirst().orElse(null);
      if (path != null && !TEST_CALL.matcher(files.get(path)).find()) {
        files.remove(path);
        changed.put(path, null);
        notes.add(path + ": removed (it has no tests; it was cut off)");
      }
    }
    return new ImportFixer.Fixes(changed, notes);
  }

  // A hook file: "src/hooks/useApiData.ts".
  private static final Pattern HOOK_FILE = Pattern.compile("(?:^|/)use[A-Z][\\w$]*\\.tsx?$");

  // Where a hook's parameter list starts: "function useApiData<T>(", "const usePoll = (".
  private static final Pattern HOOK_START =
      Pattern.compile(
          "(?:function\\s+use[\\w$]*\\s*(?:<[^>]*>)?\\s*|const\\s+use[\\w$]*\\s*=\\s*(?:async\\s*)?"
              + "(?:<[^>]*>)?\\s*)\\(");

  // A parameter typed as a function: "fetcher: () => Promise<T>", "onTick?: (n: number) => void".
  private static final Pattern FUNCTION_PARAM =
      Pattern.compile("(?:^|[(,])\\s*([A-Za-z_$][\\w$]*)\\??\\s*:\\s*\\([^()]*\\)\\s*=>");

  // The dependency array that ends a hook call: "}, [fetcher, ...dependencies]);".
  private static final Pattern DEPS = Pattern.compile("\\}\\s*,\\s*\\[([^\\]]*)\\]\\s*\\)");

  // The line a React hook call starts on: "  const load = useCallback(", "  useEffect(".
  private static final Pattern HOOK_CALL_LINE =
      Pattern.compile(
          "(?m)^([ \\t]*)(?:(?:const|let)\\s+[^=;]+=\\s*)?(?:React\\.)?"
              + "use(?:Callback|Effect|Memo|LayoutEffect)\\s*\\(");

  /**
   * Keeps a custom hook's function parameter in a ref instead of in a dependency array. A caller
   * passes an inline arrow, a new function each render, so {@code useCallback(…, [fetcher])} and
   * the {@code useEffect} that runs it fire again after every render they cause: the page stays on
   * "loading" and every test waiting for data times out (run 29: seven tests). The parameter is
   * stored in {@code const fetcherRef = useRef(fetcher)}, refreshed each render, called as {@code
   * fetcherRef.current(…)} inside those hooks, and dropped from their dependencies.
   *
   * @param files the project's files; changed hooks are updated here
   * @return the changed hooks and a note each
   */
  static ImportFixer.Fixes unstableHookCallbacks(Map<String, String> files) {
    Map<String, String> changed = new LinkedHashMap<>();
    List<String> notes = new ArrayList<>();
    for (Map.Entry<String, String> e : files.entrySet()) {
      String path = e.getKey();
      if (!HOOK_FILE.matcher(path).find() || AppGenerator.isTestFile(path)) {
        continue;
      }
      String content = e.getValue();
      List<String> moved = new ArrayList<>();
      for (String name : functionParams(content)) {
        String next = callbackInRef(content, name);
        if (!next.equals(content)) {
          content = next;
          moved.add(name);
        }
      }
      if (!moved.isEmpty()) {
        if (!Pattern.compile("import[^;]*\\buseRef\\b[^;]*from\\s+['\"]react['\"]")
            .matcher(content)
            .find()) {
          content = withNamedImport(content, "useRef", "react");
        }
        changed.put(path, content);
        notes.add(
            path
                + ": keeps "
                + String.join(", ", moved)
                + " in a ref (a new function each render re-ran the hook forever)");
      }
    }
    files.putAll(changed);
    return new ImportFixer.Fixes(changed, notes);
  }

  // The hook's parameters typed as functions.
  private static List<String> functionParams(String content) {
    List<String> names = new ArrayList<>();
    Matcher start = HOOK_START.matcher(content);
    if (!start.find()) {
      return names;
    }
    int depth = 1;
    int i = start.end();
    while (i < content.length() && depth > 0) {
      char c = content.charAt(i++);
      depth += c == '(' ? 1 : c == ')' ? -1 : 0;
    }
    Matcher param = FUNCTION_PARAM.matcher(content.substring(start.end() - 1, i));
    while (param.find()) {
      names.add(param.group(1));
    }
    return names;
  }

  // Moves one parameter out of the dependency arrays that list it and into a ref.
  private static String callbackInRef(String content, String name) {
    Pattern element = Pattern.compile("^\\s*" + Pattern.quote(name) + "\\s*$");
    Pattern call = Pattern.compile("(?<![\\w$.])" + Pattern.quote(name) + "(?=\\s*\\()");
    List<int[]> deps = new ArrayList<>();
    Matcher d = DEPS.matcher(content);
    while (d.find()) {
      if (Arrays.stream(d.group(1).split(",")).anyMatch(x -> element.matcher(x).matches())) {
        deps.add(new int[] {d.start(1), d.end(1)});
      }
    }
    String out = content;
    int first = -1;
    String indent = "";
    for (int k = deps.size() - 1; k >= 0; k--) {
      int[] span = deps.get(k);
      int stmt = -1;
      Matcher line = HOOK_CALL_LINE.matcher(out);
      while (line.find() && line.start() < span[0]) {
        stmt = line.start();
        indent = line.group(1);
      }
      if (stmt < 0) {
        continue;
      }
      String kept =
          String.join(
              ", ",
              Arrays.stream(out.substring(span[0], span[1]).split(","))
                  .map(String::strip)
                  .filter(x -> !x.isEmpty() && !x.equals(name))
                  .toList());
      String body = call.matcher(out.substring(stmt, span[0])).replaceAll(name + "Ref.current");
      out = out.substring(0, stmt) + body + kept + out.substring(span[1]);
      first = stmt;
    }
    if (first < 0) {
      return content;
    }
    return out.substring(0, first)
        + indent
        + "const "
        + name
        + "Ref = useRef("
        + name
        + ");\n"
        + indent
        + name
        + "Ref.current = "
        + name
        + ";\n"
        + out.substring(first);
  }

  // A route with a parameter: <Route path="/departments/:id" element={<DepartmentDetailPage />}.
  private static final Pattern ROUTE_JSX =
      Pattern.compile(
          "<Route\\s+path=[\"']([^\"']*:[^\"']*)[\"']\\s+element=\\{\\s*<([A-Z][\\w$]*)");

  // The same in a route table: { path: '/roles/:id/edit', element: <RoleEditPage /> }.
  private static final Pattern ROUTE_OBJECT =
      Pattern.compile("path:\\s*['\"]([^'\"]*:[^'\"]*)['\"]\\s*,\\s*element:\\s*<([A-Z][\\w$]*)");

  // A test rendering one component inside a MemoryRouter: <MemoryRouter …><Page /></MemoryRouter>.
  private static final Pattern ROUTERLESS_RENDER =
      Pattern.compile(
          "<MemoryRouter\\b([^>]*)>(\\s*)<([A-Z][\\w$]*)\\b([^<>]*?)/>(\\s*)</MemoryRouter>");

  /**
   * Renders a page that reads {@code useParams} on its own route in a test. A test that puts the
   * bare page in a {@code MemoryRouter} at {@code /departments/42} gives it no route, so {@code
   * useParams()} is empty and the page shows its "invalid id" state (run 29: seven tests). The
   * route comes from the app's own route declarations.
   *
   * @param files the project's files; changed tests are updated here
   * @return the changed tests and a note each
   */
  static ImportFixer.Fixes routeParamsInTests(Map<String, String> files) {
    Map<String, String> changed = new LinkedHashMap<>();
    List<String> notes = new ArrayList<>();
    Map<String, String> routes = paramRoutes(files);
    for (Map.Entry<String, String> e : files.entrySet()) {
      String path = e.getKey();
      String content = e.getValue();
      if (!AppGenerator.isTestFile(path) || content.contains("<Route ")) {
        continue;
      }
      StringBuilder out = new StringBuilder();
      Matcher m = ROUTERLESS_RENDER.matcher(content);
      List<String> fileNotes = new ArrayList<>();
      while (m.find()) {
        String route = routes.get(m.group(3));
        String element = "<" + m.group(3) + m.group(4) + "/>";
        String replacement = m.group();
        if (route != null) {
          replacement = routed(m, route, element);
          fileNotes.add(
              path
                  + ": renders "
                  + m.group(3)
                  + " on its route "
                  + route
                  + " (it reads useParams)");
        }
        m.appendReplacement(out, Matcher.quoteReplacement(replacement));
      }
      m.appendTail(out);
      if (!fileNotes.isEmpty()) {
        String next = out.toString();
        for (String name : List.of("Routes", "Route")) {
          if (!Pattern.compile(
                  "import[^;]*\\b" + name + "\\b[^;]*from\\s+['\"]react-router-dom['\"]")
              .matcher(next)
              .find()) {
            next = withNamedImport(next, name, "react-router-dom");
          }
        }
        changed.put(path, next);
        notes.addAll(fileNotes);
      }
    }
    files.putAll(changed);
    return new ImportFixer.Fixes(changed, notes);
  }

  // Each component that reads useParams, and the parameterized route the app renders it on.
  private static Map<String, String> paramRoutes(Map<String, String> files) {
    Map<String, String> declared = new LinkedHashMap<>();
    for (Map.Entry<String, String> e : files.entrySet()) {
      if (AppGenerator.isTestFile(e.getKey())) {
        continue;
      }
      for (Pattern p : List.of(ROUTE_JSX, ROUTE_OBJECT)) {
        Matcher m = p.matcher(e.getValue());
        while (m.find()) {
          declared.putIfAbsent(m.group(2), m.group(1));
        }
      }
    }
    Map<String, String> routes = new LinkedHashMap<>();
    declared.forEach(
        (component, route) -> {
          Pattern defines = Pattern.compile("(?:function|const)\\s+" + component + "\\b");
          boolean readsParams =
              files.entrySet().stream()
                  .anyMatch(
                      f ->
                          !AppGenerator.isTestFile(f.getKey())
                              && defines.matcher(f.getValue()).find()
                              && f.getValue().contains("useParams"));
          if (readsParams) {
            routes.put(component, route);
          }
        });
    return routes;
  }

  // The MemoryRouter's content wrapped in Routes, laid out like the original.
  private static String routed(Matcher m, String route, String element) {
    String open = "<MemoryRouter" + m.group(1) + ">";
    String rt = "<Route path=\"" + route + "\" element={" + element + "} />";
    if (!m.group(2).contains("\n")) {
      return open + "<Routes>" + rt + "</Routes></MemoryRouter>";
    }
    String inner = m.group(2).substring(m.group(2).lastIndexOf('\n') + 1);
    String outer = m.group(5).substring(m.group(5).lastIndexOf('\n') + 1);
    return open
        + "\n"
        + inner
        + "<Routes>\n"
        + inner
        + "  "
        + rt
        + "\n"
        + inner
        + "</Routes>\n"
        + outer
        + "</MemoryRouter>";
  }

  // Testing Library: "…Error: Unable to find role="alert" and name …".
  private static final Pattern UNNAMED_ROLE_FAILURE =
      Pattern.compile("Unable to find role=\"(?:alert|status)\" and name");

  // A query for an alert or status by name: getByRole('alert', { name: /x/i }).
  private static final Pattern NAMED_ROLE_QUERY =
      Pattern.compile(
          "\\b(get|find|query)(All)?ByRole\\(\\s*(['\"])(alert|status)\\3\\s*,\\s*"
              + "\\{\\s*name:\\s*([^{},]+?)\\s*,?\\s*\\}\\s*\\)");

  /**
   * Finds an alert or status by its text where a test asked for it by name: those roles take no
   * accessible name from their content, so {@code getByRole('alert', { name: /Not found/ })} never
   * matches an alert that says "Not found" (run 29: two tests). Only in tests that failed that way,
   * and only queries with no option besides the name.
   *
   * @param buildOutput the build's output
   * @param files the project's files; changed tests are updated here
   * @return the changed tests and a note each
   */
  static ImportFixer.Fixes alertNames(String buildOutput, Map<String, String> files) {
    Map<String, String> changed = new LinkedHashMap<>();
    List<String> notes = new ArrayList<>();
    for (String path : vitestMessages(buildOutput, UNNAMED_ROLE_FAILURE).keySet()) {
      String content = files.get(path);
      if (content == null) {
        continue;
      }
      Matcher q = NAMED_ROLE_QUERY.matcher(content);
      StringBuilder out = new StringBuilder();
      while (q.find()) {
        String role = q.group(4);
        q.appendReplacement(
            out,
            Matcher.quoteReplacement(
                q.group(1)
                    + (q.group(2) == null ? "" : q.group(2))
                    + "ByText("
                    + q.group(5)
                    + ", { selector: '[role=\""
                    + role
                    + "\"], [role=\""
                    + role
                    + "\"] *' })"));
      }
      q.appendTail(out);
      if (!out.toString().equals(content)) {
        changed.put(path, out.toString());
        notes.add(path + ": finds alerts and statuses by their text (they take no name from it)");
      }
    }
    files.putAll(changed);
    return new ImportFixer.Fixes(changed, notes);
  }

  // Testing Library: "…Error: Found multiple elements with the text: X".
  private static final Pattern AMBIGUOUS_TEXT =
      Pattern.compile("Found multiple elements with the text: (.+?)\\s*$");

  // A line that clicks what it finds, or names it a button.
  private static final Pattern BUTTON_USE =
      Pattern.compile("(?i)click\\(|(?:button|submit|btn)\\w*\\s*=");

  /**
   * Tells apart the elements a test's {@code getByText('Create Employee')} found several of (the
   * page heading and its submit button, run 30: seven tests): a query on a line that clicks or
   * names a button becomes {@code getByRole('button', { name })}, any other {@code
   * getAllByText(…)[0]}. Only in tests that failed that way, and only queries for exactly that
   * string.
   *
   * @param buildOutput the build's output
   * @param files the project's files; changed tests are updated here
   * @return the changed tests and a note each
   */
  static ImportFixer.Fixes ambiguousTextQueries(String buildOutput, Map<String, String> files) {
    Map<String, String> changed = new LinkedHashMap<>();
    List<String> notes = new ArrayList<>();
    vitestMessages(buildOutput, AMBIGUOUS_TEXT)
        .forEach(
            (path, found) -> {
              String content = files.get(path);
              if (content == null) {
                return;
              }
              String next = content;
              for (String text : found) {
                String before = next;
                next = disambiguated(next, text);
                if (!next.equals(before)) {
                  notes.add(
                      path
                          + ": tells apart the elements that say \""
                          + text
                          + "\" (the button by role)");
                }
              }
              if (!next.equals(content)) {
                changed.put(path, next);
              }
            });
    files.putAll(changed);
    return new ImportFixer.Fixes(changed, notes);
  }

  // Each getByText('text') rewritten by what its line does with the element.
  private static String disambiguated(String content, String text) {
    Pattern query = Pattern.compile("\\bgetByText\\((['\"])" + Pattern.quote(text) + "\\1\\)");
    StringBuilder out = new StringBuilder();
    for (String line : content.split("\n", -1)) {
      Matcher q = query.matcher(line);
      boolean button = BUTTON_USE.matcher(line).find();
      StringBuilder l = new StringBuilder();
      while (q.find()) {
        String literal = q.group(1) + text + q.group(1);
        q.appendReplacement(
            l,
            Matcher.quoteReplacement(
                button
                    ? "getByRole('button', { name: " + literal + " })"
                    : "getAllByText(" + literal + ")[0]"));
      }
      q.appendTail(l);
      out.append(l).append('\n');
    }
    out.setLength(out.length() - 1);
    return out.toString();
  }

  // Testing Library's waitFor/findBy default timeout, and what a slower test delay becomes.
  static final int WAIT_FOR_TIMEOUT_MS = 1000;
  static final int SHORT_DELAY_MS = 50;

  private static final Pattern SET_TIMEOUT = Pattern.compile("\\bsetTimeout\\(");

  // A call's last argument when it is a number: ", 1000" before the close (a trailing comma too).
  private static final Pattern LAST_NUMBER_ARG = Pattern.compile(",\\s*(\\d+)(\\s*,?\\s*)$");

  /**
   * Shortens a failing test's {@code setTimeout} delays of {@value #WAIT_FOR_TIMEOUT_MS} ms or more
   * to {@value #SHORT_DELAY_MS} ms. A mock that resolves after 1000 ms never shows up in a {@code
   * waitFor}, which gives up at 1000 ms (run 31: the one test left failing). The delay only stands
   * in for a slow server, so a short one tests the same thing.
   *
   * @param buildOutput the build's output
   * @param files the project's files; changed tests are updated here
   * @return the changed tests and a note each
   */
  static ImportFixer.Fixes slowTestTimers(String buildOutput, Map<String, String> files) {
    Map<String, String> changed = new LinkedHashMap<>();
    List<String> notes = new ArrayList<>();
    for (String path : failingTests(buildOutput)) {
      String content = files.get(path);
      if (content == null) {
        continue;
      }
      StringBuilder out = new StringBuilder();
      int shortened = 0;
      int from = 0;
      Matcher m = SET_TIMEOUT.matcher(content);
      while (m.find(from)) {
        int close = closingParen(content, m.end());
        if (close < 0) {
          break;
        }
        String args = content.substring(m.end(), close);
        Matcher n = LAST_NUMBER_ARG.matcher(args);
        out.append(content, from, m.end());
        if (n.find()
            && n.group(1).length() < 10
            && Long.parseLong(n.group(1)) >= WAIT_FOR_TIMEOUT_MS) {
          out.append(args, 0, n.start(1)).append(SHORT_DELAY_MS).append(n.group(2));
          shortened++;
        } else {
          out.append(args);
        }
        from = close;
      }
      out.append(content.substring(from));
      if (shortened > 0) {
        changed.put(path, out.toString());
        notes.add(
            path
                + ": shortens "
                + shortened
                + (shortened == 1 ? " test delay" : " test delays")
                + " to "
                + SHORT_DELAY_MS
                + " ms (waitFor gives up after "
                + WAIT_FOR_TIMEOUT_MS
                + " ms)");
      }
    }
    files.putAll(changed);
    return new ImportFixer.Fixes(changed, notes);
  }

  // The test files vitest reported failing, in order: " FAIL  src/a.test.tsx > A > b".
  private static Set<String> failingTests(String buildOutput) {
    Set<String> paths = new LinkedHashSet<>();
    for (String line : (buildOutput == null ? "" : buildOutput).split("\n")) {
      Matcher m = VITEST_FAIL.matcher(line);
      if (m.matches()) {
        paths.add(m.group(1));
      }
    }
    return paths;
  }

  // The line naming a test file in vitest's output: " FAIL  src/a.test.tsx > A > b" (details) or
  // " ❯ src/a.test.tsx (12 tests | 8 failed) 81ms" (summary).
  private static final Pattern VITEST_FILE_LINE =
      Pattern.compile(
          "^\\s*(?:FAIL\\s+(\\S+?)(?:\\s+>|\\s+\\[|$)|❯\\s+(\\S+\\.[cm]?[jt]sx?)\\s+\\()");

  /**
   * What vitest said about each test file: every match of {@code message} (its first group, or the
   * whole match) under the file named last before it. vitest names the file either in a detailed
   * {@code FAIL path > test} block or in its summary list ({@code ❯ path (n tests | m failed)},
   * then {@code × test} and {@code → message}); run 34's ambiguous queries came only in the
   * summary, and no fix saw them in five rounds.
   *
   * @param buildOutput the build's output
   * @param message what to look for on a line
   * @return the messages found, per test file, in order
   */
  static Map<String, Set<String>> vitestMessages(String buildOutput, Pattern message) {
    Map<String, Set<String>> found = new LinkedHashMap<>();
    String file = null;
    for (String line : (buildOutput == null ? "" : buildOutput).split("\n")) {
      Matcher f = VITEST_FILE_LINE.matcher(line);
      if (f.find()) {
        file = f.group(1) != null ? f.group(1) : f.group(2);
      }
      Matcher m = message.matcher(line);
      if (file != null && m.find()) {
        found
            .computeIfAbsent(file, k -> new LinkedHashSet<>())
            .add(m.groupCount() > 0 ? m.group(1) : m.group());
      }
    }
    return found;
  }

  // The index of the ")" closing a call whose arguments start at {@code start}, or -1.
  private static int closingParen(String text, int start) {
    int depth = 1;
    for (int i = start; i < text.length(); i++) {
      char c = text.charAt(i);
      if (c == '(') {
        depth++;
      } else if (c == ')' && --depth == 0) {
        return i;
      }
    }
    return -1;
  }

  // A file's top-level type: "class FooTest {", "public final class FooTest extends …".
  private static final Pattern TOP_LEVEL_TYPE =
      Pattern.compile(
          "(?m)^(?:public\\s+|final\\s+|abstract\\s+)*(?:class|interface|record|enum)\\s+(\\w+)");

  /**
   * Renames a test class to its file's name where the two differ: a coder that writes the service's
   * test into the controller test's file makes javac report a duplicate class, and the rounds then
   * rename the right file's class instead (run 28: five rounds). Only a test file with one
   * top-level type.
   *
   * @param files the project's files; changed tests are updated here
   * @return the changed tests and a note each
   */
  static ImportFixer.Fixes testClassNames(Map<String, String> files) {
    Map<String, String> changed = new LinkedHashMap<>();
    List<String> notes = new ArrayList<>();
    for (Map.Entry<String, String> e : files.entrySet()) {
      String path = e.getKey();
      String content = e.getValue();
      if (content == null || !path.startsWith("src/test/") || !path.endsWith(".java")) {
        continue;
      }
      List<String> types = TOP_LEVEL_TYPE.matcher(content).results().map(r -> r.group(1)).toList();
      String name = stem(path);
      if (types.size() != 1 || types.get(0).equals(name)) {
        continue;
      }
      String old = types.get(0);
      changed.put(path, content.replaceAll("\\b" + Pattern.quote(old) + "\\b", name));
      notes.add(path + ": class " + old + " renamed after its file");
    }
    files.putAll(changed);
    return new ImportFixer.Fixes(changed, notes);
  }

  // "jsonPath("$.x", is(2000000.0))", "…equalTo(5.5d)…", "…closeTo(130000.0, 0.001)…".
  private static final Pattern JSON_PATH_DECIMAL =
      Pattern.compile(
          "jsonPath\\(\\s*(\"(?:[^\"\\\\]|\\\\.)*\")\\s*,\\s*"
              + "(?:(?:is|equalTo)\\(\\s*(-?\\d+\\.\\d*[dDfF]?)\\s*\\)"
              + "|(closeTo\\(\\s*-?\\d+(?:\\.\\d*)?[dD]?\\s*,[^()]*\\)))\\s*\\)"
              + "|jsonPath\\(\\s*(\"(?:[^\"\\\\]|\\\\.)*\")\\s*\\)\\.value\\(\\s*"
              + "(closeTo\\([^()]*\\))\\s*\\)");

  /**
   * Compares a decimal {@code jsonPath} value with {@code .value(…)}, which converts the JSON
   * number to the expected type, instead of {@code is(2000000.0)} or {@code closeTo(…)}: a {@code
   * BigDecimal} with no fraction is written as an integer, which those matchers never equal (run
   * 28: 7 failed tests).
   *
   * @param files the project's files; changed tests are updated here
   * @return the changed tests and a note each
   */
  static ImportFixer.Fixes jsonPathNumbers(Map<String, String> files) {
    Map<String, String> changed = new LinkedHashMap<>();
    List<String> notes = new ArrayList<>();
    for (Map.Entry<String, String> e : files.entrySet()) {
      String content = e.getValue();
      if (!e.getKey().endsWith(".java") || content == null || !content.contains("jsonPath(")) {
        continue;
      }
      Matcher m = JSON_PATH_DECIMAL.matcher(content);
      StringBuilder sb = new StringBuilder();
      int n = 0;
      while (m.find()) {
        String path = m.group(1) != null ? m.group(1) : m.group(4);
        String closeTo = m.group(3) != null ? m.group(3) : m.group(5);
        // closeTo takes a Double; Spring reads a whole number (a BigDecimal 1) as an Integer.
        String value = closeTo == null ? m.group(2) : closeTo + ", Double.class";
        m.appendReplacement(
            sb, Matcher.quoteReplacement("jsonPath(" + path + ").value(" + value + ")"));
        n++;
      }
      if (n > 0) {
        m.appendTail(sb);
        changed.put(e.getKey(), sb.toString());
        notes.add(e.getKey() + ": compares " + n + " decimal jsonPath value(s) with value(…)");
      }
    }
    files.putAll(changed);
    return new ImportFixer.Fixes(changed, notes);
  }

  // A failed test whose JSON had a java.time problem, or whose jsonPath check failed.
  private static final Pattern JAVA_TIME_FAILURE =
      Pattern.compile("(?m)^FAILED (\\S+\\.java) \\S+: .*(?:Java 8 date/time type|JSON path)");

  private static final String ISO_MAPPER =
      "JsonMapper.builder().findAndAddModules()"
          + ".disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS).build()";

  private static final Pattern STANDALONE_BUILD =
      Pattern.compile("(standaloneSetup\\((?:[^()]|\\([^()]*\\))*\\))\\.build\\(\\)");

  /**
   * In a failing test that uses {@code java.time} and builds its own JSON (a plain {@code new
   * ObjectMapper()}, a standalone {@code MockMvc}), reads and writes dates as ISO strings as the
   * app does: the plain mapper can't write a {@code LocalDate} at all, and the standalone setup's
   * writes it as {@code [2020,1,15]} (run 28: 5 failed tests).
   *
   * @param buildOutput the failed build's output (with its failed tests)
   * @param files the project's files; changed tests are updated here
   * @return the changed tests and a note each
   */
  static ImportFixer.Fixes javaTimeJson(String buildOutput, Map<String, String> files) {
    Map<String, String> changed = new LinkedHashMap<>();
    List<String> notes = new ArrayList<>();
    if (boot4(files)) {
      // Jackson 3 (Boot 4) reads and writes java.time as ISO strings already, and the mapper
      // below is Jackson 2's.
      return new ImportFixer.Fixes(changed, notes);
    }
    Set<String> failing = new LinkedHashSet<>();
    Matcher m = JAVA_TIME_FAILURE.matcher(buildOutput == null ? "" : buildOutput);
    while (m.find()) {
      failing.add(m.group(1));
    }
    for (String path : failing) {
      String content = files.get(path);
      if (content == null || !content.contains("java.time.")) {
        continue;
      }
      String fixed = content.replace("new ObjectMapper()", ISO_MAPPER);
      fixed =
          STANDALONE_BUILD
              .matcher(fixed)
              .replaceAll(
                  r ->
                      Matcher.quoteReplacement(
                          r.group(1)
                              + ".setMessageConverters(new StringHttpMessageConverter(),"
                              + " new MappingJackson2HttpMessageConverter("
                              + ISO_MAPPER
                              + ")).build()"));
      if (fixed.equals(content)) {
        continue;
      }
      List<String> imports = new ArrayList<>();
      for (String type :
          List.of(
              "com.fasterxml.jackson.databind.json.JsonMapper",
              "com.fasterxml.jackson.databind.SerializationFeature",
              "org.springframework.http.converter.StringHttpMessageConverter",
              "org.springframework.http.converter.json.MappingJackson2HttpMessageConverter")) {
        String simple = type.substring(type.lastIndexOf('.') + 1);
        if (fixed.contains(simple) && !fixed.contains("import " + type + ";")) {
          imports.add("import " + type + ";");
        }
      }
      fixed = imports.isEmpty() ? fixed : ImportFixer.withImports(fixed, imports);
      files.put(path, fixed);
      changed.put(path, fixed);
      notes.add(path + ": reads and writes java.time values as ISO strings");
    }
    return new ImportFixer.Fixes(changed, notes);
  }

  // tsc: "src/r.tsx(2,25): error TS2305: Module '"@/pages/List"' has no exported member 'Create'."
  // (TS2614, TS2724 "… named 'Edit'. Did you mean …?" alike).
  private static final Pattern NO_EXPORTED_MEMBER =
      Pattern.compile(
          "(?m)^([\\w./@-]+\\.[jt]sx?)\\((\\d+),\\d+\\): error TS(?:2305|2614|2724):"
              + " (?:Module )?'\"([^\"]+)\"' has no exported member(?: named)? '([\\w$]+)'");

  private static final Pattern SINGLE_LINE_IMPORT =
      Pattern.compile(
          "^(\\s*import\\s+(?:type\\s+)?\\{)([^}]*)(\\}\\s*from\\s*)(['\"])([^'\"]+)\\4(.*)$");

  /**
   * Where a file imports a name from a module that doesn't export it, and exactly one other file of
   * the app does, imports it from that file instead: the module's default export as a default
   * import (run 28: the route table imported every entity's create, edit and detail pages from its
   * list page, 13 errors). Only single-line imports.
   *
   * @param buildOutput the failed build's output (tsc's)
   * @param files the project's files; changed files are updated here
   * @return the changed files and a note each
   */
  static ImportFixer.Fixes misplacedNamedImports(String buildOutput, Map<String, String> files) {
    // file → line (0-based) → names to move
    Map<String, Map<Integer, List<String>>> moves = new LinkedHashMap<>();
    Matcher m = NO_EXPORTED_MEMBER.matcher(buildOutput == null ? "" : buildOutput);
    while (m.find()) {
      moves
          .computeIfAbsent(m.group(1), k -> new java.util.TreeMap<>())
          .computeIfAbsent(Integer.parseInt(m.group(2)) - 1, k -> new ArrayList<>())
          .add(m.group(4));
    }
    Map<String, String> changed = new LinkedHashMap<>();
    List<String> notes = new ArrayList<>();
    moves.forEach(
        (path, byLine) -> {
          String content = files.get(path);
          if (content == null) {
            return;
          }
          List<String> lines = new ArrayList<>(content.lines().toList());
          List<String> moved = new ArrayList<>();
          for (Map.Entry<Integer, List<String>> e : byLine.entrySet()) {
            Matcher imp =
                e.getKey() < lines.size()
                    ? SINGLE_LINE_IMPORT.matcher(lines.get(e.getKey()))
                    : null;
            if (imp == null || !imp.matches()) {
              continue;
            }
            List<String> kept = new ArrayList<>();
            List<String> added = new ArrayList<>();
            for (String entry : imp.group(2).split(",")) {
              String name = entry.strip();
              if (name.isEmpty()) {
                continue;
              }
              Export home = e.getValue().contains(name) ? exporter(name, path, files) : null;
              if (home == null) {
                kept.add(name);
                continue;
              }
              String spec = moduleSpec(path, imp.group(5), home.path());
              String q = imp.group(4);
              added.add(
                  (home.isDefault() ? "import " + name : "import { " + name + " }")
                      + " from "
                      + q
                      + spec
                      + q
                      + ";");
              moved.add(name);
            }
            if (added.isEmpty()) {
              continue;
            }
            List<String> replacement = new ArrayList<>();
            if (!kept.isEmpty()) {
              replacement.add(
                  imp.group(1)
                      + " "
                      + String.join(", ", kept)
                      + " "
                      + imp.group(3)
                      + imp.group(4)
                      + imp.group(5)
                      + imp.group(4)
                      + imp.group(6));
            }
            replacement.addAll(added);
            lines.set(e.getKey(), String.join("\n", replacement));
          }
          if (!moved.isEmpty()) {
            String fixed = String.join("\n", lines) + (content.endsWith("\n") ? "\n" : "");
            files.put(path, fixed);
            changed.put(path, fixed);
            notes.add(
                path
                    + ": imports "
                    + String.join(", ", moved)
                    + " from the files that export them");
          }
        });
    return new ImportFixer.Fixes(changed, notes);
  }

  /** The file that exports a name, and whether as its default export. */
  private record Export(String path, boolean isDefault) {}

  // The one app file (not a test, not the importer) exporting a name: by name (an export list on
  // one line; a block of re-exports spanning lines doesn't count), else as the default export of a
  // file named after it.
  private static Export exporter(String name, String importer, Map<String, String> files) {
    String n = Pattern.quote(name);
    Pattern named =
        Pattern.compile(
            "(?m)^export\\s+(?:declare\\s+)?(?:async\\s+)?"
                + "(?:function\\*?|const|let|var|class|interface|type|enum)\\s+"
                + n
                + "\\b|^export\\s*(?:type\\s*)?\\{[^}\\n]*\\b"
                + n
                + "\\b[^}\\n]*\\}\\s*;?\\s*$");
    Pattern byDefault =
        Pattern.compile(
            "(?m)^export\\s+default\\s+(?:(?:async\\s+)?function\\*?\\s+|class\\s+)?" + n + "\\b");
    List<Export> found = new ArrayList<>();
    files.forEach(
        (path, content) -> {
          if (content == null
              || path.equals(importer)
              || AppGenerator.isTestFile(path)
              || !path.matches(".*\\.[jt]sx?")) {
            return;
          }
          if (named.matcher(content).find()) {
            found.add(new Export(path, false));
          } else if (stem(path).equals(name) && byDefault.matcher(content).find()) {
            found.add(new Export(path, true));
          }
        });
    return found.size() == 1 ? found.get(0) : null;
  }

  // How the importer names the file: through the "@/" alias if its import did, else relatively.
  private static String moduleSpec(String importer, String original, String target) {
    String noExt = target.replaceFirst("\\.[jt]sx?$", "").replaceFirst("/index$", "");
    if (original.startsWith("@/") && noExt.startsWith("src/")) {
      return "@/" + noExt.substring("src/".length());
    }
    java.nio.file.Path from = java.nio.file.Path.of(importer).getParent();
    String rel =
        (from == null
                ? java.nio.file.Path.of(noExt)
                : from.relativize(java.nio.file.Path.of(noExt)))
            .toString()
            .replace('\\', '/');
    return rel.startsWith(".") ? rel : "./" + rel;
  }

  // tsc: "src/a.test.ts(74,19): error TS2339: Property 'mockResolvedValue' does not exist on type
  // …"
  private static final Pattern NO_MOCK_METHOD =
      Pattern.compile(
          "([\\w./-]+\\.[jt]sx?)\\(\\d+,\\d+\\): error TS2339: Property 'mock\\w+' does not exist");

  private static final Pattern SHALLOW_MOCKED =
      Pattern.compile("vi\\.mocked\\(\\s*([\\w$.]+)\\s*\\)");

  /**
   * Makes {@code vi.mocked(api)} deep ({@code vi.mocked(api, true)}) in a test where tsc says a
   * mock method doesn't exist: the shallow type covers {@code api} itself, not {@code api.get} (run
   * 23: 28 errors in two service tests).
   *
   * @param buildOutput the failed build's output
   * @param files the project's files; changed tests are updated here
   * @return the changed tests and a note each
   */
  static ImportFixer.Fixes deepMocked(String buildOutput, Map<String, String> files) {
    Map<String, String> changed = new LinkedHashMap<>();
    List<String> notes = new ArrayList<>();
    if (buildOutput == null) {
      return new ImportFixer.Fixes(changed, notes);
    }
    Matcher m = NO_MOCK_METHOD.matcher(buildOutput);
    while (m.find()) {
      String path = m.group(1);
      String content = files.get(path);
      if (content == null || changed.containsKey(path)) {
        continue;
      }
      String fixed = SHALLOW_MOCKED.matcher(content).replaceAll("vi.mocked($1, true)");
      if (!fixed.equals(content)) {
        changed.put(path, fixed);
        notes.add(path + ": vi.mocked(…, true), so its members are mocks");
      }
    }
    files.putAll(changed);
    return new ImportFixer.Fixes(changed, notes);
  }

  /** Adds a devDependency to {@code package.json} unless it's listed; notes why. */
  private static void addDevDependency(
      Map<String, String> files,
      Map<String, String> changed,
      List<String> notes,
      String name,
      String version,
      String why) {
    String pkg = changed.getOrDefault("package.json", files.get("package.json"));
    if (pkg == null) {
      return;
    }
    try {
      if (JSONC.readTree(pkg) instanceof ObjectNode obj
          && !obj.path("dependencies").has(name)
          && !obj.path("devDependencies").has(name)) {
        ObjectNode dev =
            obj.get("devDependencies") instanceof ObjectNode d
                ? d
                : obj.putObject("devDependencies");
        dev.put(name, version);
        changed.put("package.json", obj.toPrettyString() + "\n");
        notes.add("package.json: added " + name + " " + version + " (" + why + ")");
      }
    } catch (JsonProcessingException e) {
      log.debug("BuildRepairs: package.json isn't JSON: {}", e.getMessage());
    }
  }

  /**
   * Drops each {@code references} entry of a {@code tsconfig*.json} that points at a file tsc
   * reports missing (TS6053), and the {@code references} list if that empties it. In run 8 the web
   * app's {@code tsconfig.json} referenced a {@code tsconfig.node.json} nobody wrote, and tsc
   * stopped there for every round.
   *
   * @param buildOutput the failed build's output
   * @param files the project's files; changed files are updated here
   * @return the changed files and a note per dropped reference
   */
  static ImportFixer.Fixes tsconfigReferences(String buildOutput, Map<String, String> files) {
    Map<String, String> changed = new LinkedHashMap<>();
    List<String> notes = new ArrayList<>();
    if (buildOutput == null) {
      return new ImportFixer.Fixes(changed, notes);
    }
    Matcher m = MISSING_REFERENCE.matcher(buildOutput);
    while (m.find()) {
      String config = m.group(1);
      String missing = m.group(2).substring(m.group(2).lastIndexOf('/') + 1);
      String content = changed.getOrDefault(config, files.get(config));
      String fixed = content == null ? null : withoutReference(content, missing);
      if (fixed != null) {
        changed.put(config, fixed);
        notes.add(config + ": dropped the reference to missing " + missing);
      }
    }
    files.putAll(changed);
    return new ImportFixer.Fixes(changed, notes);
  }

  /** The tsconfig without references to {@code missing} (by file name), or null if none. */
  static String withoutReference(String tsconfig, String missing) {
    JsonNode root;
    try {
      root = JSONC.readTree(tsconfig);
    } catch (JsonProcessingException e) {
      return null;
    }
    if (!(root instanceof ObjectNode obj) || !(obj.get("references") instanceof ArrayNode refs)) {
      return null;
    }
    boolean removed = false;
    for (Iterator<JsonNode> it = refs.elements(); it.hasNext(); ) {
      String path = it.next().path("path").asText("");
      String name = path.substring(path.lastIndexOf('/') + 1);
      if (name.equals(missing) || (name + ".json").equals(missing)) {
        it.remove();
        removed = true;
      }
    }
    if (!removed) {
      return null;
    }
    if (refs.isEmpty()) {
      obj.remove("references");
    }
    return obj.toPrettyString() + "\n";
  }

  // tsc: "error TS2305: Module '\"@testing-library/react\"' has no exported member 'screen'."
  private static final Pattern RTL_MISSING_DOM =
      Pattern.compile(
          "error TS2305: Module '\"@testing-library/react\"' has no exported member '"
              + "(screen|waitFor|within|fireEvent|waitForElementToBeRemoved|getByRole|prettyDOM)'");

  /** The {@code @testing-library/dom} version added when it's missing. */
  static final String TESTING_LIBRARY_DOM_VERSION = "10.4.0";

  /**
   * Adds {@code @testing-library/dom} to {@code package.json}'s devDependencies when tsc says
   * {@code @testing-library/react} doesn't export {@code screen}, {@code waitFor} and the like:
   * React Testing Library 16 re-exports them from its peer {@code @testing-library/dom}, which npm
   * doesn't install with {@code --legacy-peer-deps}. In run 9 three test-only rounds juggled the
   * test's imports and left one error each time.
   *
   * @param buildOutput the failed build's output
   * @param files the project's files; {@code package.json} is updated here
   * @return the changed {@code package.json} and a note, or nothing
   */
  static ImportFixer.Fixes testingLibraryDom(String buildOutput, Map<String, String> files) {
    Map<String, String> changed = new LinkedHashMap<>();
    List<String> notes = new ArrayList<>();
    String pkg = files.get("package.json");
    if (buildOutput == null || pkg == null || !RTL_MISSING_DOM.matcher(buildOutput).find()) {
      return new ImportFixer.Fixes(changed, notes);
    }
    try {
      JsonNode root = JSONC.readTree(pkg);
      if (root instanceof ObjectNode obj
          && !obj.path("dependencies").has("@testing-library/dom")
          && !obj.path("devDependencies").has("@testing-library/dom")) {
        ObjectNode dev =
            obj.get("devDependencies") instanceof ObjectNode d
                ? d
                : obj.putObject("devDependencies");
        dev.put("@testing-library/dom", TESTING_LIBRARY_DOM_VERSION);
        changed.put("package.json", obj.toPrettyString() + "\n");
        notes.add(
            "package.json: added @testing-library/dom "
                + TESTING_LIBRARY_DOM_VERSION
                + " (the peer of @testing-library/react)");
      }
    } catch (JsonProcessingException e) {
      log.debug("BuildRepairs: package.json isn't JSON: {}", e.getMessage());
    }
    files.putAll(changed);
    return new ImportFixer.Fixes(changed, notes);
  }

  // tsc: "src/x.tsx(24,8): error TS2307: Cannot find module '@mui/icons-material' or its …"
  // Node, loading vite.config.ts (run 22, after tsc passed): "Error [ERR_MODULE_NOT_FOUND]: Cannot
  // find package '@vitejs/plugin-react' imported from …".
  private static final Pattern MISSING_MODULE =
      Pattern.compile(
          "(?:error TS2307: Cannot find module|Cannot find package)"
              + " '((?:@[\\w.-]+/)?[A-Za-z][\\w.-]*)[^']*'");

  // Node's own modules: never a package to add.
  private static final Set<String> NODE_MODULES =
      Set.of(
          "node",
          "fs",
          "path",
          "os",
          "url",
          "util",
          "crypto",
          "events",
          "stream",
          "http",
          "https",
          "child_process",
          "buffer",
          "process",
          "assert",
          "zlib",
          "net",
          "tty",
          "readline");

  /**
   * The packages a repair may add, at pinned versions: {@code git-agent.create-app.npm-allowlist}'s
   * default (git-agent#12).
   */
  static final Map<String, String> KNOWN_VERSIONS =
      GitAgentProperties.CreateApp.parseNpmAllowlist(
          GitAgentProperties.CreateApp.DEFAULT_NPM_ALLOWLIST);

  /** How a note about packages a repair may not add starts. */
  static final String NOT_ADDED = "package.json: did not add ";

  /** The property that lists the packages a repair may add. */
  static final String ALLOWLIST_PROPERTY = "git-agent.create-app.npm-allowlist";

  /**
   * {@link #missingPackages(String, Map, Map)} with the default allowlist.
   *
   * @param buildOutput the failed build's output
   * @param files the project's files; {@code package.json} is updated here
   * @return the changed {@code package.json} and notes, or nothing
   */
  static ImportFixer.Fixes missingPackages(String buildOutput, Map<String, String> files) {
    return missingPackages(buildOutput, files, KNOWN_VERSIONS);
  }

  /**
   * Adds each package tsc can't find (TS2307 on a bare module name, not a relative path or an
   * alias) to {@code package.json}'s dependencies, when it is on the allowlist, at the version the
   * allowlist pins. Any other package is not added (git-agent#12: a package is the model's choice
   * and npm runs its code in the build), and a note says so, naming the property to add it to. A
   * package already listed is left alone (its types are the problem). In run 12 four pages imported
   * {@code @mui/icons-material}, which the plan's {@code package.json} didn't list, and three
   * repair rounds never touched {@code package.json}.
   *
   * @param buildOutput the failed build's output
   * @param files the project's files; {@code package.json} is updated here
   * @param allowlist package name → pinned version
   * @return the changed {@code package.json} and notes, or nothing
   */
  static ImportFixer.Fixes missingPackages(
      String buildOutput, Map<String, String> files, Map<String, String> allowlist) {
    Map<String, String> changed = new LinkedHashMap<>();
    List<String> notes = new ArrayList<>();
    String pkg = files.get("package.json");
    if (buildOutput == null || pkg == null) {
      return new ImportFixer.Fixes(changed, notes);
    }
    Matcher m = MISSING_MODULE.matcher(buildOutput);
    List<String> wanted = new ArrayList<>();
    while (m.find()) {
      String name = m.group(1);
      if (!NODE_MODULES.contains(name) && !wanted.contains(name)) {
        wanted.add(name);
      }
    }
    if (wanted.isEmpty()) {
      return new ImportFixer.Fixes(changed, notes);
    }
    try {
      JsonNode root = JSONC.readTree(pkg);
      if (!(root instanceof ObjectNode obj)) {
        return new ImportFixer.Fixes(changed, notes);
      }
      ObjectNode deps =
          obj.get("dependencies") instanceof ObjectNode d ? d : obj.putObject("dependencies");
      JsonNode dev = obj.path("devDependencies");
      List<String> added = new ArrayList<>();
      List<String> refused = new ArrayList<>();
      for (String name : wanted) {
        if (deps.has(name) || dev.has(name)) {
          continue;
        }
        String version = allowlist.get(name);
        if (version == null) {
          refused.add(name);
          continue;
        }
        deps.put(name, version);
        added.add(name + " " + version);
      }
      if (!added.isEmpty()) {
        changed.put("package.json", obj.toPrettyString() + "\n");
        notes.add("package.json: added " + String.join(", ", added) + " (imported, not listed)");
      }
      if (!refused.isEmpty()) {
        notes.add(notAllowed(refused, "imported, not listed"));
      }
    } catch (JsonProcessingException e) {
      log.debug("BuildRepairs: package.json isn't JSON: {}", e.getMessage());
    }
    files.putAll(changed);
    return new ImportFixer.Fixes(changed, notes);
  }

  /**
   * The note for packages a repair would have added but may not.
   *
   * @param names the packages
   * @param why why they were wanted
   * @return the note
   */
  static String notAllowed(List<String> names, String why) {
    return NOT_ADDED
        + String.join(", ", names)
        + " ("
        + why
        + "): not on "
        + ALLOWLIST_PROPERTY
        + "; add it there with a pinned version (name@1.2.3), or change the code not to need it";
  }

  // tsc: "src/pages/List.tsx(48,27): error TS2304: Cannot find name 'useState'."
  private static final Pattern MISSING_NAME =
      Pattern.compile(
          "([\\w./-]+\\.[jt]sx?)\\(\\d+,\\d+\\): error TS2304: Cannot find name '([\\w$]+)'");

  /** Names generated code uses without importing, and the module each comes from. */
  static final Map<String, String> NAMED_EXPORTS = namedExports();

  private static Map<String, String> namedExports() {
    Map<String, String> m = new LinkedHashMap<>();
    for (String hook :
        List.of(
            "useState",
            "useEffect",
            "useCallback",
            "useMemo",
            "useRef",
            "useContext",
            "useReducer",
            "useLayoutEffect",
            "useId",
            "useTransition",
            "useDeferredValue",
            "createContext",
            "Fragment")) {
      m.put(hook, "react");
    }
    for (String name :
        List.of(
            "useNavigate",
            "useParams",
            "useLocation",
            "useSearchParams",
            "Link",
            "NavLink",
            "Navigate",
            "Routes",
            "Route",
            "Outlet",
            "BrowserRouter")) {
      m.put(name, "react-router-dom");
    }
    return Map.copyOf(m);
  }

  /**
   * Adds a missing named import (TS2304) of a React hook or a React Router component to the file
   * that uses it, into its existing import from that module or as a new import line. React Router
   * names are added only when {@code package.json} lists {@code react-router-dom}. In run 12 a page
   * used {@code useState} five times without importing it.
   *
   * @param buildOutput the failed build's output
   * @param files the project's files; changed files are updated here
   * @return the changed files and a note per file
   */
  static ImportFixer.Fixes missingNamedImports(String buildOutput, Map<String, String> files) {
    Map<String, String> changed = new LinkedHashMap<>();
    List<String> notes = new ArrayList<>();
    if (buildOutput == null) {
      return new ImportFixer.Fixes(changed, notes);
    }
    String pkg = files.getOrDefault("package.json", "");
    Map<String, List<String>> perFile = new LinkedHashMap<>();
    Matcher m = MISSING_NAME.matcher(buildOutput);
    while (m.find()) {
      String module = NAMED_EXPORTS.get(m.group(2));
      if (module == null
          || !files.containsKey(m.group(1))
          || ("react-router-dom".equals(module) && !pkg.contains("\"react-router-dom\""))) {
        continue;
      }
      List<String> names = perFile.computeIfAbsent(m.group(1), k -> new ArrayList<>());
      if (!names.contains(m.group(2))) {
        names.add(m.group(2));
      }
    }
    for (Map.Entry<String, List<String>> e : perFile.entrySet()) {
      String content = files.get(e.getKey());
      for (String name : e.getValue()) {
        content = withNamedImport(content, name, NAMED_EXPORTS.get(name));
      }
      if (!content.equals(files.get(e.getKey()))) {
        changed.put(e.getKey(), content);
        notes.add(e.getKey() + ": imported " + String.join(", ", e.getValue()));
      }
    }
    files.putAll(changed);
    return new ImportFixer.Fixes(changed, notes);
  }

  /**
   * Returns {@code content} with {@code name} imported from {@code module}: added to the braces of
   * its value import from that module ({@code import React, { useEffect } from 'react'}), after a
   * default-only import ({@code import React from 'react'}), or as a new first line.
   *
   * @param content the file
   * @param name the name to import
   * @param module the module it comes from
   * @return the file with the import
   */
  static String withNamedImport(String content, String name, String module) {
    String from = "from\\s+['\"]" + Pattern.quote(module) + "['\"]";
    Matcher braces =
        Pattern.compile("(?m)^import\\s+(?!type\\b)([\\w$]+\\s*,\\s*)?\\{([^}]*)\\}\\s*" + from)
            .matcher(content);
    if (braces.find()) {
      String inner = braces.group(2).strip();
      String list = inner.isEmpty() ? name : inner.replaceAll(",\\s*$", "") + ", " + name;
      return content.substring(0, braces.start(2))
          + " "
          + list
          + " "
          + content.substring(braces.end(2));
    }
    Matcher def = Pattern.compile("(?m)^import\\s+([\\w$]+)(\\s+" + from + ")").matcher(content);
    if (def.find()) {
      return content.substring(0, def.end(1))
          + ", { "
          + name
          + " }"
          + content.substring(def.end(1));
    }
    return "import { " + name + " } from '" + module + "';\n" + content;
  }

  // npm: "npm error 404 Not Found - GET https://registry.npmjs.org/vitest-ui - Not found"
  private static final Pattern NPM_404 =
      Pattern.compile("404 Not Found - GET https?://\\S+?/((?:@[^/\\s]+(?:/|%2[fF]))?[^/\\s]+) - ");

  // npm: "npm error notarget No matching version found for vite@^9.9.9."
  private static final Pattern NPM_NOTARGET =
      Pattern.compile(
          "No matching version found for ((?:@[^@\\s/]+/)?[^@\\s]+)@(\\S+?)\\.?$",
          Pattern.MULTILINE);

  /** Packages a coder names that don't exist, and the real package. */
  static final Map<String, String> PACKAGE_RENAMES =
      Map.of(
          "vitest-ui", "@vitest/ui",
          "testing-library-react", "@testing-library/react",
          "testing-library-jest-dom", "@testing-library/jest-dom",
          "react-router", "react-router-dom");

  /**
   * Fixes {@code package.json} entries npm can't install: a package that doesn't exist (404) is
   * renamed to the real one when it's a known misspelling, else removed; a version that doesn't
   * exist (notarget) is pinned from the allowlist. In run 13 the plan's {@code package.json} listed
   * {@code vitest-ui} (it's {@code @vitest/ui}) and a whole repair round went to that.
   *
   * @param buildOutput the failed build's output
   * @param files the project's files; {@code package.json} is updated here
   * @return the changed {@code package.json} and a note, or nothing
   */
  static ImportFixer.Fixes unknownPackages(String buildOutput, Map<String, String> files) {
    return unknownPackages(buildOutput, files, KNOWN_VERSIONS);
  }

  /**
   * Fixes {@code package.json} entries npm can't install: a package that doesn't exist (404) is
   * removed, and where it is a known misspelling the real one is added at the allowlist's pinned
   * version; a version that doesn't exist (notarget) becomes the allowlist's pinned version. A
   * package that isn't on the allowlist is never added or re-versioned (git-agent#12, which ended
   * the {@code latest} fallback); a note says so.
   *
   * @param buildOutput the failed build's output
   * @param files the project's files; {@code package.json} is updated here
   * @param allowlist package name → pinned version
   * @return the changed {@code package.json} and notes, or nothing
   */
  static ImportFixer.Fixes unknownPackages(
      String buildOutput, Map<String, String> files, Map<String, String> allowlist) {
    Map<String, String> changed = new LinkedHashMap<>();
    List<String> notes = new ArrayList<>();
    String pkg = files.get("package.json");
    if (buildOutput == null || pkg == null) {
      return new ImportFixer.Fixes(changed, notes);
    }
    Map<String, String> missing = new LinkedHashMap<>();
    Matcher m = NPM_404.matcher(buildOutput);
    while (m.find()) {
      missing.put(m.group(1).replace("%2f", "/").replace("%2F", "/"), null);
    }
    Matcher v = NPM_NOTARGET.matcher(buildOutput);
    while (v.find()) {
      missing.put(v.group(1), v.group(2));
    }
    if (missing.isEmpty()) {
      return new ImportFixer.Fixes(changed, notes);
    }
    try {
      JsonNode root = JSONC.readTree(pkg);
      if (!(root instanceof ObjectNode obj)) {
        return new ImportFixer.Fixes(changed, notes);
      }
      List<String> done = new ArrayList<>();
      List<String> refused = new ArrayList<>();
      for (String section : List.of("dependencies", "devDependencies")) {
        if (!(obj.get(section) instanceof ObjectNode deps)) {
          continue;
        }
        for (Map.Entry<String, String> e : missing.entrySet()) {
          String name = e.getKey();
          if (!deps.has(name)) {
            continue;
          }
          if (e.getValue() != null) {
            String pinned = allowlist.get(name);
            if (pinned == null) {
              refused.add(name + "@" + e.getValue());
            } else if (!pinned.equals(deps.get(name).asText())) {
              deps.put(name, pinned);
              done.add(name + " " + e.getValue() + " → " + pinned + " (no such version)");
            }
            continue;
          }
          deps.remove(name);
          String real = PACKAGE_RENAMES.get(name);
          if (real == null) {
            done.add("removed " + name + " (no such package)");
          } else if (allowlist.containsKey(real)) {
            if (!deps.has(real)) {
              deps.put(real, allowlist.get(real));
            }
            done.add(name + " → " + real + " " + allowlist.get(real) + " (no such package)");
          } else {
            done.add("removed " + name + " (no such package)");
            refused.add(real);
          }
        }
      }
      if (!done.isEmpty()) {
        changed.put("package.json", obj.toPrettyString() + "\n");
        notes.add("package.json: " + String.join(", ", done));
      }
      if (!refused.isEmpty()) {
        notes.add(notAllowed(refused, "npm couldn't install what was listed"));
      }
    } catch (JsonProcessingException e) {
      log.debug("BuildRepairs: package.json isn't JSON: {}", e.getMessage());
    }
    files.putAll(changed);
    return new ImportFixer.Fixes(changed, notes);
  }

  // "@SpringBootTest" with no arguments (or empty ones) on its own line.
  private static final Pattern BARE_SPRING_BOOT_TEST =
      Pattern.compile("(?m)^(\\s*)@SpringBootTest(\\(\\s*\\))?\\s*$");

  /**
   * Starts the server on a random port for a Spring test that reads the port
   * ({@code @LocalServerPort} or {@code ${local.server.port}}) under a bare
   * {@code @SpringBootTest}, whose mock environment has no port: every test in it fails with "Could
   * not resolve placeholder 'local.server.port'". Run 13's API compiled and failed only there.
   *
   * @param files the project's files; changed files are updated here
   * @return the changed tests and a note per test
   */
  static ImportFixer.Fixes randomPortTests(Map<String, String> files) {
    Map<String, String> changed = new LinkedHashMap<>();
    List<String> notes = new ArrayList<>();
    for (Map.Entry<String, String> e : files.entrySet()) {
      String content = e.getValue();
      if (!e.getKey().endsWith(".java")
          || content == null
          || !(content.contains("@LocalServerPort") || content.contains("local.server.port"))) {
        continue;
      }
      Matcher m = BARE_SPRING_BOOT_TEST.matcher(content);
      if (m.find()) {
        changed.put(
            e.getKey(),
            m.replaceFirst(
                "$1@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)"));
        notes.add(e.getKey() + ": @SpringBootTest on a random port (the test reads the port)");
      }
    }
    files.putAll(changed);
    return new ImportFixer.Fixes(changed, notes);
  }

  // javac: "/abs/src/test/java/x/ATest.java:38: error: ')' or ',' expected"
  private static final Pattern PAREN_EXPECTED =
      Pattern.compile("(\\S+\\.java):(\\d+): error: '\\)' or ',' expected");

  /**
   * Closes the calls of a chained Java statement whose lines each should balance: in the statement
   * holding a line javac reports "')' or ',' expected" for, a line that starts with {@code .} (a
   * chained call, such as MockMvc's {@code .andExpect(…)}) and opens more parentheses than it
   * closes gets the missing {@code )}, before a trailing {@code ;}. javac reports the statement's
   * last line, not the one missing the parenthesis: in run 14 three repair rounds rewrote line 38
   * of a test while lines 34 and 36 each lacked a {@code )}.
   *
   * @param buildOutput the failed build's output
   * @param files the project's files; changed files are updated here
   * @return the changed files and a note per file
   */
  static ImportFixer.Fixes unbalancedChainCalls(String buildOutput, Map<String, String> files) {
    Map<String, String> changed = new LinkedHashMap<>();
    List<String> notes = new ArrayList<>();
    if (buildOutput == null) {
      return new ImportFixer.Fixes(changed, notes);
    }
    Matcher m = PAREN_EXPECTED.matcher(buildOutput);
    while (m.find()) {
      String path = projectPath(m.group(1), files);
      if (path == null) {
        continue;
      }
      String content = changed.getOrDefault(path, files.get(path));
      List<String> lines = new ArrayList<>(content.lines().toList());
      int at = Integer.parseInt(m.group(2)) - 1;
      if (at >= lines.size()) {
        continue;
      }
      int from = at;
      while (from > 0 && !endsStatement(lines.get(from - 1))) {
        from--;
      }
      List<Integer> fixed = new ArrayList<>();
      for (int i = from; i <= at; i++) {
        String line = lines.get(i);
        String t = line.strip();
        int open = parenDelta(t);
        if (!t.startsWith(".") || open <= 0 || t.matches(".*([(,+]|->|&&|\\|\\|)$")) {
          continue;
        }
        String closes = ")".repeat(open);
        lines.set(
            i,
            t.endsWith(";")
                ? line.substring(0, line.lastIndexOf(';')) + closes + ";"
                : line.stripTrailing() + closes);
        fixed.add(i + 1);
      }
      if (!fixed.isEmpty()) {
        changed.put(path, String.join("\n", lines) + "\n");
        notes.add(path + ": closed the calls on line(s) " + fixed);
      }
    }
    files.putAll(changed);
    return new ImportFixer.Fixes(changed, notes);
  }

  private static boolean endsStatement(String line) {
    String t = line.strip();
    return t.isEmpty() || t.endsWith(";") || t.endsWith("{") || t.endsWith("}");
  }

  /** The project path a compiler's (possibly absolute) path names, or {@code null}. */
  private static String projectPath(String reported, Map<String, String> files) {
    for (String path : files.keySet()) {
      if (files.get(path) != null && (reported.equals(path) || reported.endsWith("/" + path))) {
        return path;
      }
    }
    return null;
  }

  // Opening minus closing parentheses on a line of Java, outside string and char literals.
  static int parenDelta(String line) {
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
      } else if (c == '"' || c == '\'') {
        quote = c;
      } else if (c == '/' && i + 1 < line.length() && line.charAt(i + 1) == '/') {
        break;
      } else if (c == '(') {
        delta++;
      } else if (c == ')') {
        delta--;
      }
    }
    return delta;
  }

  /** Matchers a coder invents for {@code jsonPath}, and Hamcrest's own. */
  static final Map<String, String> HAMCREST_FOR =
      Map.of(
          "isString()", "instanceOf(String.class)",
          "isList()", "instanceOf(java.util.List.class)",
          "isMap()", "instanceOf(java.util.Map.class)",
          "isNumber()", "instanceOf(Number.class)",
          "isBoolean()", "instanceOf(Boolean.class)");

  // javac's "symbol:   method isString()" under a "cannot find symbol" error.
  private static final Pattern MISSING_MATCHER =
      Pattern.compile("symbol:\\s+method (isString|isList|isMap|isNumber|isBoolean)\\(\\)");

  /**
   * Replaces matchers Hamcrest doesn't have ({@code isString()}, {@code isList()}, …) with {@code
   * instanceOf(…)} in the Java tests that use them, when javac can't find one, and imports {@code
   * instanceOf} if the test doesn't import all of {@code Matchers}. In run 14 three controller
   * tests used them.
   *
   * @param buildOutput the failed build's output
   * @param files the project's files; changed files are updated here
   * @return the changed tests and a note per test
   */
  static ImportFixer.Fixes hamcrestMatchers(String buildOutput, Map<String, String> files) {
    Map<String, String> changed = new LinkedHashMap<>();
    List<String> notes = new ArrayList<>();
    if (buildOutput == null || !MISSING_MATCHER.matcher(buildOutput).find()) {
      return new ImportFixer.Fixes(changed, notes);
    }
    for (Map.Entry<String, String> e : files.entrySet()) {
      String content = e.getValue();
      if (!e.getKey().endsWith(".java") || content == null) {
        continue;
      }
      String fixed = content;
      for (Map.Entry<String, String> r : HAMCREST_FOR.entrySet()) {
        fixed = fixed.replaceAll("(?<![\\w.])" + Pattern.quote(r.getKey()), r.getValue());
      }
      if (fixed.equals(content)) {
        continue;
      }
      if (!fixed.contains("org.hamcrest.Matchers.*")
          && !fixed.contains("org.hamcrest.Matchers.instanceOf")) {
        fixed =
            fixed.replaceFirst(
                "(?m)^(package [^;]+;\\R)",
                "$1\nimport static org.hamcrest.Matchers.instanceOf;\n");
      }
      changed.put(e.getKey(), fixed);
      notes.add(e.getKey() + ": Hamcrest instanceOf(...) for invented matchers");
    }
    files.putAll(changed);
    return new ImportFixer.Fixes(changed, notes);
  }

  static final String APPLICATION_PROPERTIES = "src/main/resources/application.properties";

  // spring.jpa.hibernate.ddl-auto that has Hibernate create the tables.
  private static final Pattern DDL_CREATES =
      Pattern.compile(
          "(?m)^\\s*spring\\.jpa\\.hibernate\\.ddl-auto\\s*=\\s*(create|create-drop|update)\\s*$");

  /**
   * Runs {@code data.sql} after Hibernate creates the tables: with {@code ddl-auto} creating the
   * schema, a {@code data.sql} and no {@code schema.sql}, Spring Boot runs the script first unless
   * {@code spring.jpa.defer-datasource-initialization=true}, so the context fails with "Table … not
   * found" and every {@code @SpringBootTest} fails. Run 15's API failed six tests there.
   *
   * @param files the project's files; changed files are updated here
   * @return the changed properties and a note
   */
  static ImportFixer.Fixes deferredDataSql(Map<String, String> files) {
    Map<String, String> changed = new LinkedHashMap<>();
    List<String> notes = new ArrayList<>();
    String props = files.get(APPLICATION_PROPERTIES);
    if (props != null
        && files.containsKey("src/main/resources/data.sql")
        && !files.containsKey("src/main/resources/schema.sql")
        && DDL_CREATES.matcher(props).find()
        && !props.contains("spring.jpa.defer-datasource-initialization")) {
      String sep = props.isEmpty() || props.endsWith("\n") ? "" : "\n";
      changed.put(
          APPLICATION_PROPERTIES,
          props + sep + "spring.jpa.defer-datasource-initialization=true\n");
      notes.add(APPLICATION_PROPERTIES + ": run data.sql after Hibernate creates the tables");
    }
    files.putAll(changed);
    return new ImportFixer.Fixes(changed, notes);
  }

  // A catch-all handler: @ExceptionHandler(Exception.class) or RuntimeException/Throwable.
  private static final Pattern CATCH_ALL_HANDLER =
      Pattern.compile(
          "(?m)^([ \\t]*)@ExceptionHandler\\(\\s*(\\{\\s*)?(java\\.lang\\.)?"
              + "(Exception|RuntimeException|Throwable)\\.class");

  /**
   * Keeps a {@code ResponseStatusException}'s status when a {@code @RestControllerAdvice} has a
   * catch-all {@code @ExceptionHandler(Exception.class)} and no handler of its own for it: the
   * catch-all wins and every "not found" or "conflict" the services throw becomes a 500. Adds a
   * handler that answers with the exception's status, before the catch-all. In run 15 four
   * controller tests got 500 instead of 404.
   *
   * @param files the project's files; changed files are updated here
   * @return the changed advice and a note
   */
  static ImportFixer.Fixes responseStatusHandler(Map<String, String> files) {
    Map<String, String> changed = new LinkedHashMap<>();
    List<String> notes = new ArrayList<>();
    boolean thrown =
        files.entrySet().stream()
            .anyMatch(
                e ->
                    e.getKey().endsWith(".java")
                        && !AppGenerator.isTestFile(e.getKey())
                        && e.getValue() != null
                        && e.getValue().contains("new ResponseStatusException("));
    if (!thrown) {
      return new ImportFixer.Fixes(changed, notes);
    }
    for (Map.Entry<String, String> e : files.entrySet()) {
      String content = e.getValue();
      if (!e.getKey().endsWith(".java")
          || content == null
          || !content.contains("@RestControllerAdvice")
          || content.contains("ResponseStatusException.class")) {
        continue;
      }
      Matcher m = CATCH_ALL_HANDLER.matcher(content);
      if (!m.find()) {
        continue;
      }
      String in = m.group(1);
      String handler =
          in
              + "@ExceptionHandler(org.springframework.web.server.ResponseStatusException.class)\n"
              + in
              + "public org.springframework.http.ResponseEntity<java.util.Map<String, Object>>"
              + " handleResponseStatus(\n"
              + in
              + "    org.springframework.web.server.ResponseStatusException ex) {\n"
              + in
              + "  return org.springframework.http.ResponseEntity.status(ex.getStatusCode())\n"
              + in
              + "      .body(java.util.Map.of(\"status\", ex.getStatusCode().value(), \"message\","
              + " String.valueOf(ex.getReason())));\n"
              + in
              + "}\n\n";
      int at = annotationsStart(content, m.start(1));
      changed.put(e.getKey(), content.substring(0, at) + handler + content.substring(at));
      notes.add(
          e.getKey() + ": keep a ResponseStatusException's status (the catch-all made it 500)");
    }
    files.putAll(changed);
    return new ImportFixer.Fixes(changed, notes);
  }

  /**
   * Adds {@code @AutoConfigureMockMvc} to a {@code @SpringBootTest} that autowires a {@code
   * MockMvc} without it: the full context has no {@code MockMvc} bean, so every test in the class
   * fails with "No qualifying bean of type 'org.springframework.test.web.servlet.MockMvc'" (run
   * 16's application tests).
   *
   * @param files the project's files; changed files are updated here
   * @return the changed tests and a note per test
   */
  static ImportFixer.Fixes autoConfiguredMockMvc(Map<String, String> files) {
    Map<String, String> changed = new LinkedHashMap<>();
    List<String> notes = new ArrayList<>();
    String autoConfigureMockMvc =
        boot4(files)
            ? "org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc"
            : "org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc";
    for (Map.Entry<String, String> e : files.entrySet()) {
      String content = e.getValue();
      if (!e.getKey().endsWith(".java")
          || content == null
          || !content.contains("MockMvc ")
          || content.contains("AutoConfigureMockMvc")
          || content.contains("@WebMvcTest")) {
        continue;
      }
      Matcher m = Pattern.compile("(?m)^([ \\t]*)@SpringBootTest\\b").matcher(content);
      if (m.find()) {
        changed.put(
            e.getKey(),
            content.substring(0, m.start())
                + m.group(1)
                + "@"
                + autoConfigureMockMvc
                + "\n"
                + content.substring(m.start()));
        notes.add(e.getKey() + ": @AutoConfigureMockMvc (the test autowires MockMvc)");
      }
    }
    files.putAll(changed);
    return new ImportFixer.Fixes(changed, notes);
  }

  // Spring: "Ambiguous mapping. Cannot map 'bean' method com.x.Extra#m(Long) to {GET [/a]}: There
  // is already 'other' bean method com.x.Other#n(Long) mapped."
  private static final Pattern AMBIGUOUS_MAPPING =
      Pattern.compile("Ambiguous mapping\\. Cannot map '[^']+' method\\s+([\\w.$]+)#");

  /**
   * Removes a second, non-public controller class written into another class's file when Spring
   * finds its mapping already taken: the context fails with "Ambiguous mapping" and every
   * {@code @SpringBootTest} and {@code @WebMvcTest} with it. In run 16 {@code
   * SalaryRecordController.java} also held an {@code EmployeeSalaryRecordController} repeating
   * {@code EmployeeController}'s {@code GET /api/employees/{id}/salary-records}; the repair round
   * that made it public in its own name failed to compile.
   *
   * @param buildOutput the failed build's output
   * @param files the project's files; changed files are updated here
   * @return the changed file and a note
   */
  static ImportFixer.Fixes duplicateMappingClasses(String buildOutput, Map<String, String> files) {
    Map<String, String> changed = new LinkedHashMap<>();
    List<String> notes = new ArrayList<>();
    Matcher m = AMBIGUOUS_MAPPING.matcher(buildOutput == null ? "" : buildOutput);
    while (m.find()) {
      String fqcn = m.group(1);
      String simple = fqcn.substring(fqcn.lastIndexOf('.') + 1);
      Pattern decl =
          Pattern.compile(
              "(?m)^(?:(?:final|abstract)\\s+)?class\\s+" + Pattern.quote(simple) + "\\b");
      for (Map.Entry<String, String> e : files.entrySet()) {
        String content = changed.getOrDefault(e.getKey(), e.getValue());
        if (!e.getKey().endsWith(".java")
            || e.getKey().endsWith("/" + simple + ".java")
            || content == null) {
          continue;
        }
        Matcher d = decl.matcher(content);
        int open = d.find() ? content.indexOf('{', d.end()) : -1;
        int close = open < 0 ? -1 : matchingBrace(content, open);
        if (close < 0) {
          continue;
        }
        int from = annotationsStart(content, d.start());
        int to = content.indexOf('\n', close);
        to = to < 0 ? content.length() : to + 1;
        changed.put(e.getKey(), content.substring(0, from) + content.substring(to));
        notes.add(
            e.getKey() + ": removed " + simple + " (its mapping repeats another controller's)");
      }
    }
    files.putAll(changed);
    return new ImportFixer.Fixes(changed, notes);
  }

  /** The index of the {@code '}'} closing the brace at {@code open}, or -1; skips strings. */
  static int matchingBrace(String content, int open) {
    int depth = 0;
    char quote = 0;
    boolean escaped = false;
    for (int i = open; i < content.length(); i++) {
      char c = content.charAt(i);
      if (escaped) {
        escaped = false;
      } else if (quote != 0) {
        if (c == '\\') {
          escaped = true;
        } else if (c == quote) {
          quote = 0;
        }
      } else if (c == '"' || c == '\'') {
        quote = c;
      } else if (c == '{') {
        depth++;
      } else if (c == '}' && --depth == 0) {
        return i;
      }
    }
    return -1;
  }

  // The start of the line at {@code lineStart}, moved up over the annotation lines above it.
  static int annotationsStart(String content, int lineStart) {
    int at = lineStart;
    while (at > 0) {
      int prev = content.lastIndexOf('\n', at - 2) + 1;
      if (!content.substring(prev, at).strip().startsWith("@")) {
        break;
      }
      at = prev;
    }
    return at;
  }

  /** Failed tests listed per build, at most. */
  static final int MAX_FAILURES = 30;

  /** Characters of a failure message kept. */
  static final int MAX_MESSAGE = 240;

  private static final Pattern TESTS_RAN = Pattern.compile("\\d+ tests? completed, \\d+ failed");

  /**
   * Adds the failed tests to a Gradle build's output when its tests ran and some failed: Gradle's
   * own output (the end of it, all the report gets) says only "84 tests completed, 25 failed". Each
   * line names the test file, the test and the first line of its failure, plus the first stack
   * frame in the app's own code. In run 8 the API compiled and 25 of 84 tests failed; the planner,
   * seeing no names, rewrote ten services twice and broke the build.
   *
   * @param result the build's result
   * @param repoDir the repo root ({@code build/test-results/test})
   * @param files the project's files, to name each test's source file
   * @param javaPackage the app's package, for the stack frame
   * @return the result, with a "Failed tests" section appended if there were any
   */
  static BuildVerifier.Result withTestFailures(
      BuildVerifier.Result result, File repoDir, Map<String, String> files, String javaPackage) {
    if (result.status() != BuildVerifier.Status.FAILED
        || javaPackage == null
        || !TESTS_RAN.matcher(result.output()).find()) {
      return result;
    }
    List<String> failures =
        testFailures(new File(repoDir, "build/test-results/test"), files, javaPackage);
    if (failures.isEmpty()) {
      return result;
    }
    return new BuildVerifier.Result(
        result.status(),
        result.output() + "\n\nFailed tests (build/test-results):\n" + String.join("\n", failures));
  }

  /**
   * Reads the failed tests from JUnit XML reports.
   *
   * @param dir {@code build/test-results/test}
   * @param files the project's files
   * @param javaPackage the app's package
   * @return lines {@code "FAILED path Class.method: message (at frame)"}, at most {@link
   *     #MAX_FAILURES}
   */
  static List<String> testFailures(File dir, Map<String, String> files, String javaPackage) {
    File[] reports = dir.listFiles((d, n) -> n.startsWith("TEST-") && n.endsWith(".xml"));
    List<String> out = new ArrayList<>();
    if (reports == null) {
      return out;
    }
    Arrays.sort(reports, Comparator.comparing(File::getName));
    for (File report : reports) {
      try {
        NodeList cases = parse(report).getElementsByTagName("testcase");
        for (int i = 0; i < cases.getLength() && out.size() < MAX_FAILURES; i++) {
          Element tc = (Element) cases.item(i);
          NodeList fails = tc.getElementsByTagName("failure");
          if (fails.getLength() == 0) {
            fails = tc.getElementsByTagName("error");
          }
          if (fails.getLength() > 0) {
            out.add(line(tc, (Element) fails.item(0), files, javaPackage));
          }
        }
      } catch (IOException | SAXException | ParserConfigurationException e) {
        log.debug("BuildRepairs: can't read {}: {}", report, e.getMessage());
      }
    }
    return out;
  }

  private static String line(
      Element tc, Element failure, Map<String, String> files, String javaPackage) {
    String cls = tc.getAttribute("classname");
    String path = "src/test/java/" + cls.replace('.', '/') + ".java";
    String where = files.containsKey(path) ? path : cls;
    String message = failure.getAttribute("message");
    if (message.isBlank()) {
      message = failure.getAttribute("type");
    }
    message = cut(summary(message));
    String frame =
        failure
            .getTextContent()
            .lines()
            .map(String::strip)
            .filter(l -> l.startsWith("at " + javaPackage + "."))
            .findFirst()
            .map(l -> " (" + l + ")")
            .orElse("");
    // Run 15: "Failed to load ApplicationContext" hid its cause (a derived query on a field the
    // entity doesn't have) deep in the stack trace; the last "Caused by:" is the root.
    String cause =
        rootCause(failure.getTextContent())
            + unnecessaryStubs(failure.getTextContent())
            + unwantedCalls(failure.getTextContent());
    String simple = cls.substring(cls.lastIndexOf('.') + 1);
    return "FAILED "
        + where
        + " "
        + simple
        + "."
        + tc.getAttribute("name")
        + ": "
        + message
        + frame
        + cause;
  }

  // Mockito: "Following stubbings are unnecessary …:\n  1. -> at com.x.FooTest.m(FooTest.java:42)".
  private static final Pattern STUB_FRAME =
      Pattern.compile("-> at ([\\w.$]+\\([\\w$]+\\.java:\\d+\\))");

  /** Unnecessary stubs named per failed test, at most. */
  static final int MAX_STUBS = 5;

  /**
   * Where Mockito found unnecessary stubs, as {@code " — unnecessary stubbing at frame"} per stub,
   * or {@code ""}: the message's first line names none (run 17: 13 of 36 failures).
   */
  static String unnecessaryStubs(String trace) {
    if (!trace.contains("UnnecessaryStubbingException")) {
      return "";
    }
    StringBuilder sb = new StringBuilder();
    Matcher m = STUB_FRAME.matcher(trace);
    for (int n = 0; n < MAX_STUBS && m.find(); n++) {
      sb.append(" — unnecessary stubbing at ").append(m.group(1));
    }
    return sb.toString();
  }

  // Mockito: "Wanted but not invoked:\nrepo.deleteById(1L);\n-> at
  // com.x.FooTest.m(FooTest.java:9)".
  private static final Pattern WANTED =
      Pattern.compile(
          "Wanted but not invoked:\\s*\\n(\\w+)\\.(\\w+)\\(.*?\\n-> at ([\\w.$]+\\([\\w$]+\\.java:\\d+\\))",
          Pattern.DOTALL);

  // One interaction: "repo.delete(\n    com.x.Department@68e24e7\n);" or "repo.findById(1L);".
  private static final Pattern INTERACTION =
      Pattern.compile("(?m)^(\\w+)\\.(\\w+)\\((.*?)\\);\\s*\\n-> at ", Pattern.DOTALL);

  /**
   * For Mockito's "Wanted but not invoked", the calls the code made on that mock instead, as {@code
   * " — verify at frame wants mock.m(…) but the code called mock.a(1 arg), mock.b(0 args)"}, or
   * {@code ""} (run 20: a test verified {@code deleteById} where the service called {@code
   * delete}).
   */
  static String unwantedCalls(String trace) {
    Matcher w = WANTED.matcher(trace);
    int at = trace.indexOf("However, there were");
    if (!w.find() || at < 0) {
      return "";
    }
    String mock = w.group(1);
    List<String> called = new ArrayList<>();
    Matcher m = INTERACTION.matcher(trace);
    m.region(at, trace.length());
    while (m.find()) {
      if (m.group(1).equals(mock)) {
        String args = m.group(3).strip();
        int n = args.isEmpty() ? 0 : args.split(",\\s*\\n").length;
        called.add(mock + "." + m.group(2) + "(" + n + (n == 1 ? " arg)" : " args)"));
      }
    }
    if (called.isEmpty()) {
      return "";
    }
    return " — verify at "
        + w.group(3)
        + " wants "
        + mock
        + "."
        + w.group(2)
        + "(…) but the code called "
        + String.join(", ", called);
  }

  // javac: "Foo.java:21: error: incompatible types: HttpStatusCode cannot be converted to
  // HttpStatus".
  private static final Pattern STATUS_CODE_ERROR =
      Pattern.compile(
          "(\\S+\\.java):(\\d+): error: incompatible types: HttpStatusCode cannot be converted to"
              + " HttpStatus\\b");

  private static final Pattern GET_STATUS_CODE =
      Pattern.compile("(\\w+(?:\\.\\w+\\(\\))*)\\.getStatusCode\\(\\)");

  /**
   * Converts a Spring 6 {@code getStatusCode()} (an {@code HttpStatusCode}) where an {@code
   * HttpStatus} is wanted: {@code HttpStatus.valueOf(x.getStatusCode().value())}. Run 17's
   * exception handler took a repair round to get it right and broke something else doing it.
   *
   * @param buildOutput the failed build's output
   * @param files the project's files; changed files are updated here
   * @return the changed files and a note per line
   */
  static ImportFixer.Fixes httpStatusCodes(String buildOutput, Map<String, String> files) {
    Map<String, String> changed = new LinkedHashMap<>();
    List<String> notes = new ArrayList<>();
    Matcher m = STATUS_CODE_ERROR.matcher(buildOutput == null ? "" : buildOutput);
    while (m.find()) {
      String path = projectPath(m.group(1), files);
      if (path == null) {
        continue;
      }
      String content = changed.getOrDefault(path, files.get(path));
      String[] lines = content.split("\n", -1);
      int idx = Integer.parseInt(m.group(2)) - 1;
      if (idx >= lines.length || lines[idx].contains("valueOf(")) {
        continue;
      }
      Matcher g = GET_STATUS_CODE.matcher(lines[idx]);
      if (!g.find()) {
        continue;
      }
      lines[idx] =
          lines[idx].substring(0, g.start())
              + "org.springframework.http.HttpStatus.valueOf("
              + g.group()
              + ".value())"
              + lines[idx].substring(g.end());
      changed.put(path, String.join("\n", lines));
      notes.add(path + ": HttpStatus.valueOf(….getStatusCode().value())");
    }
    files.putAll(changed);
    return new ImportFixer.Fixes(changed, notes);
  }

  /**
   * Root causes shown per failed test, at most (Spring's span lines: run 16's named both beans).
   */
  static final int MAX_CAUSE = 600;

  /**
   * The last {@code Caused by:} of a stack trace with the lines its message continues on, as {@code
   * " — root cause: …"}, or {@code ""}.
   */
  static String rootCause(String trace) {
    List<String> lines = trace.lines().map(String::strip).toList();
    int at = -1;
    for (int i = 0; i < lines.size(); i++) {
      if (lines.get(i).startsWith("Caused by: ")) {
        at = i;
      }
    }
    if (at < 0) {
      return "";
    }
    StringBuilder sb = new StringBuilder(lines.get(at).substring("Caused by: ".length()));
    for (int i = at + 1; i < lines.size(); i++) {
      String l = lines.get(i);
      if (l.startsWith("at ") || l.startsWith("... ") || l.isEmpty()) {
        break;
      }
      sb.append(' ').append(l);
    }
    String text = sb.toString();
    return " — root cause: "
        + (text.length() > MAX_CAUSE ? text.substring(0, MAX_CAUSE) + "…" : text);
  }

  /**
   * A failure message's first line; or, when that only introduces what follows (Mockito's "…
   * WantedButNotInvoked:" then the wanted call and the calls made), its lines joined, without
   * Mockito's "-> at" frames.
   */
  static String summary(String message) {
    String first = message.lines().findFirst().orElse("").strip();
    if (!first.isEmpty() && !first.endsWith(":")) {
      return first;
    }
    return String.join(
        " ",
        message
            .lines()
            .map(String::strip)
            .filter(l -> !l.isEmpty() && !l.startsWith("-> at ") && !l.startsWith("at "))
            .toList());
  }

  private static String cut(String text) {
    return text.length() > MAX_MESSAGE ? text.substring(0, MAX_MESSAGE) + "…" : text;
  }

  private static Document parse(File xml)
      throws ParserConfigurationException, IOException, SAXException {
    DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
    f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
    f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
    DocumentBuilder b = f.newDocumentBuilder();
    return b.parse(xml);
  }
}

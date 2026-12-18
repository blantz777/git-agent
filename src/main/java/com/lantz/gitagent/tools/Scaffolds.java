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

import com.lantz.gitagent.tools.CreateAppTool.AppType;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * The known-good build and config files git-agent writes for a new app, so the coder writes only
 * the app's own code. Runs 19–24 spent many repair rounds on coder-written {@code package.json},
 * {@code tsconfig.json}, {@code vite.config.ts}, a missing {@code vite-env.d.ts} or test setup, and
 * Spring config; each of those is fixed here instead.
 *
 * <p>The templates are resources under {@code scaffolds/<stack>/} (see its README), listed in
 * {@code files.txt}, with {@code {{name}}} placeholders filled from {@link Values}.
 */
final class Scaffolds {

  private static final String ROOT = "/scaffolds/";

  /**
   * What the templates are filled with.
   *
   * @param repoName the repo name
   * @param port the backend port
   * @param javaPackage the base Java package (backend)
   * @param springBootVersion the Spring Boot plugin version
   * @param dependencyManagementVersion the dependency-management plugin version
   * @param javaVersion the Java toolchain version
   * @param coverageMinimum the backend's JaCoCo line-coverage gate, 0 for none
   * @param webCoverageMinimum the React app's Vitest line-coverage gate, 0 for none
   */
  record Values(
      String repoName,
      int port,
      String javaPackage,
      String springBootVersion,
      String dependencyManagementVersion,
      int javaVersion,
      double coverageMinimum,
      double webCoverageMinimum) {

    /**
     * The same values for another repo.
     *
     * @param name the repo name
     * @return the values
     */
    Values withRepoName(String name) {
      return new Values(
          name,
          port,
          javaPackage,
          springBootVersion,
          dependencyManagementVersion,
          javaVersion,
          coverageMinimum,
          webCoverageMinimum);
    }
  }

  private Scaffolds() {}

  /**
   * The scaffold files for a stack, filled in.
   *
   * @param type the app type
   * @param values what the placeholders become
   * @return path → content, in {@code files.txt} order
   */
  static Map<String, String> files(AppType type, Values values) {
    Map<String, String> files = new LinkedHashMap<>();
    String stack = stack(type);
    String packagePath = values.javaPackage().replace('.', '/');
    for (String path : read(stack + "/files.txt").lines().map(String::strip).toList()) {
      if (!path.isEmpty()) {
        files.put(path.replace("__package__", packagePath), fill(read(stack + "/" + path), values));
      }
    }
    return files;
  }

  /**
   * Whether a planned file is one the scaffold writes, or a stand-in for one under another name (an
   * {@code XxxApplication.java}, an {@code application.yml}, a {@code vitest.config.ts}): the coder
   * skips those, so the app never has two application classes or two Vite configs.
   *
   * @param type the app type
   * @param values the scaffold's values (for the Java package)
   * @param path the planned path
   * @return whether the scaffold covers it
   */
  static boolean covers(AppType type, Values values, String path) {
    return switch (type) {
      case BACKEND -> backendCovers(values.javaPackage().replace('.', '/'), path);
      case REACT -> REACT_COVERED.matcher(path).matches();
      case REACT_NATIVE -> MOBILE_COVERED.matcher(path).matches();
    };
  }

  /**
   * One paragraph for the planner and the coder: which files are already written and what they
   * hold, so the plan leaves them out and the code fits them.
   *
   * @param type the app type
   * @param values the scaffold's values
   * @return the note, or empty for a stack without a scaffold
   */
  static String notes(AppType type, Values values) {
    String note = scaffoldNote(type, values);
    double minimum =
        switch (type) {
          case BACKEND -> values.coverageMinimum();
          case REACT, REACT_NATIVE -> values.webCoverageMinimum();
        };
    return minimum > 0 ? note + " " + coverageNote(type, minimum) : note;
  }

  // What the build requires of the tests, so the plan has a test for each file that has code.
  private static String coverageNote(AppType type, double minimum) {
    return "The build fails unless the tests cover at least "
        + percent(minimum)
        + "% of lines: plan a test file for every "
        + (type == AppType.BACKEND
            ? "service, controller and exception handler."
            : type == AppType.REACT_NATIVE
                ? "screen and component (tests in test/)."
                : "service or API module, hook, component and page.");
  }

  private static String scaffoldNote(AppType type, Values values) {
    return switch (type) {
      case BACKEND ->
          "Already written for you (do not list or rewrite them): build.gradle.kts,"
              + " settings.gradle.kts, src/main/resources/application.properties (server.port="
              + values.port()
              + ", in-memory H2, Hibernate creates the tables and a data.sql, if you write one,"
              + " seeds them afterwards), the application class "
              + values.javaPackage()
              + ".Application, "
              + values.javaPackage()
              + ".config.CorsConfig (CORS for http://localhost:5173 on /api/**), "
              + values.javaPackage()
              + ".config.OpenApiConfig (springdoc: Swagger UI at /swagger-ui.html, the spec at"
              + " /v3/api-docs) and the tests "
              + values.javaPackage()
              + ".ApplicationTests and OpenApiDocsTest. Each @RestController gets"
              + " @Tag(name = ...) and each handler @Operation(summary = \"...\")"
              + " (io.swagger.v3.oas.annotations), added for you if you leave them out.";
      case REACT ->
          "Already written for you (do not list or rewrite them): package.json (react, react-dom,"
              + " React 19, react-router 8 (not react-router-dom), vite, vitest, Testing Library with jest-dom, jsdom),"
              + " tsconfig.json (strict, the @/ alias for src/, Vitest globals), vite.config.ts"
              + " (the /api proxy, Vitest with jsdom and src/setupTests.ts), index.html,"
              + " src/vite-env.d.ts, src/setupTests.ts (jest-dom matchers; stubs for jsdom's"
              + " missing ResizeObserver, IntersectionObserver, matchMedia and scrollTo) and"
              + " src/main.tsx, which renders <App /> from"
              + " './App': so src/App.tsx must `export function App` and wrap its routes in"
              + " BrowserRouter.";
      case REACT_NATIVE ->
          "Already written for you (do not list or rewrite them): package.json (Expo SDK 58, Expo"
              + " Router, React 19, React Native 0.88, Jest with jest-expo and the React Native"
              + " Testing Library), app.json, tsconfig.json, app/_layout.tsx (the root Stack; it"
              + " sets the API's address from src/apiBase.ts) and src/apiBase.ts.";
    };
  }

  // ── Helpers ───────────────────────────────────────────────────────────────

  private static final Pattern REACT_COVERED =
      Pattern.compile(
          "package\\.json|tsconfig[\\w.-]*\\.json|vite(st)?\\.config\\.[cm]?[jt]s|index\\.html"
              + "|src/main\\.[jt]sx?|src/vite-env\\.d\\.ts|src/setupTests\\.[jt]sx?"
              + "|src/test/setup\\.[jt]sx?");

  private static final Pattern MOBILE_COVERED =
      Pattern.compile(
          "package\\.json|tsconfig[\\w.-]*\\.json|app\\.json|app\\.config\\.[cm]?[jt]s"
              + "|(babel|metro|jest)\\.config\\.[cm]?[jt]s|app/_layout\\.tsx|src/apiBase\\.ts");

  private static boolean backendCovers(String packagePath, String path) {
    String name = path.substring(path.lastIndexOf('/') + 1);
    String dir = path.contains("/") ? path.substring(0, path.lastIndexOf('/')) : "";
    return path.matches("(build|settings)\\.gradle(\\.kts)?")
        || path.matches("src/main/resources/application\\.(properties|ya?ml)")
        || ("src/main/java/" + packagePath).equals(dir) && name.endsWith("Application.java")
        || ("src/test/java/" + packagePath).equals(dir)
            && name.matches("\\w*ApplicationTests?\\.java")
        || ("src/main/java/" + packagePath + "/config").equals(dir)
            && ("CorsConfig.java".equals(name) || "OpenApiConfig.java".equals(name))
        || ("src/test/java/" + packagePath).equals(dir) && "OpenApiDocsTest.java".equals(name);
  }

  private static String stack(AppType type) {
    return switch (type) {
      case BACKEND -> "backend";
      case REACT -> "react";
      case REACT_NATIVE -> "mobile";
    };
  }

  private static String fill(String template, Values v) {
    boolean gated = v.coverageMinimum() > 0;
    return template
        .replace("{{repoName}}", v.repoName())
        .replace("{{port}}", Integer.toString(v.port()))
        .replace("{{javaPackage}}", v.javaPackage())
        .replace("{{springBootVersion}}", v.springBootVersion())
        .replace("{{dependencyManagementVersion}}", v.dependencyManagementVersion())
        .replace("{{javaVersion}}", Integer.toString(v.javaVersion()))
        .replace("{{jacocoPlugin}}", gated ? "\n    jacoco" : "")
        .replace("{{coverageGate}}", gated ? coverageGate(v.coverageMinimum()) : "")
        .replace(
            "{{webCoverage}}",
            v.webCoverageMinimum() > 0 ? webCoverage(v.webCoverageMinimum()) : "")
        .replace(
            "{{mobileCoverage}}",
            v.webCoverageMinimum() > 0
                ? ",\n    \"coverageThreshold\": { \"global\": { \"lines\": "
                    + percent(v.webCoverageMinimum())
                    + " } }"
                : "");
  }

  private static String coverageGate(double minimum) {
    return """

        tasks.test { finalizedBy(tasks.jacocoTestReport) }

        // One line per class with untested lines, most first, so a repair round knows where to add tests.
        tasks.jacocoTestReport {
            reports { csv.required = true }
            doLast {
                val csv = reports.csv.outputLocation.get().asFile
                if (csv.exists()) {
                    csv.readLines().drop(1).map { it.split(",") }
                        .groupBy { it[1].replace('.', '/') + "/" + it[2].substringBefore('.') }
                        .mapValues { (_, rows) -> rows.sumOf { it[7].toInt() } to rows.sumOf { it[7].toInt() + it[8].toInt() } }
                        .filter { it.value.first > 0 }
                        .entries.sortedByDescending { it.value.first }.take(8)
                        .forEach { println("COVERAGE src/main/java/${it.key}.java missed ${it.value.first} of ${it.value.second} lines") }
                }
            }
        }

        tasks.jacocoTestCoverageVerification {
            violationRules {
                rule {
                    limit {
                        counter = "LINE"
                        minimum = "%s".toBigDecimal()
                    }
                }
            }
        }

        tasks.check { dependsOn(tasks.jacocoTestCoverageVerification) }
        """
        .formatted(String.format(Locale.ROOT, "%s", minimum));
  }

  // Vitest's gate: v8 coverage of the app's own code (not the entry point, declarations or tests),
  // failing the run below the line threshold, which Vitest takes in percent.
  private static String webCoverage(double minimum) {
    return String.join(
        "\n    ",
        "",
        "coverage: {",
        "  enabled: true,",
        "  provider: 'v8',",
        "  include: ['src/**/*.{ts,tsx}'],",
        "  exclude: [",
        "    'src/main.tsx',",
        "    'src/setupTests.ts',",
        "    'src/**/*.d.ts',",
        "    'src/**/*.{test,spec}.{ts,tsx}',",
        "    'src/**/__tests__/**',",
        "    'src/test/**',",
        "  ],",
        "  thresholds: { lines: " + percent(minimum) + " },",
        "},");
  }

  // 0.6 → "60", 0.875 → "87.5".
  private static String percent(double share) {
    return BigDecimal.valueOf(share).movePointRight(2).stripTrailingZeros().toPlainString();
  }

  static String read(String resource) {
    try (InputStream in = Scaffolds.class.getResourceAsStream(ROOT + resource)) {
      if (in == null) {
        throw new IllegalStateException("Missing scaffold resource " + ROOT + resource);
      }
      return new String(in.readAllBytes(), StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}

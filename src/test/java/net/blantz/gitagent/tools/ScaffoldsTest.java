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

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import net.blantz.gitagent.tools.CreateAppTool.AppType;
import org.junit.jupiter.api.Test;

class ScaffoldsTest {

  private static final Scaffolds.Values VALUES =
      new Scaffolds.Values("shop-api", 8180, "com.example.shopapi", "4.2.0", "1.1.7", 21, 0.0, 0.0);

  @Test
  void backend_buildFilesAppAndConfig() {
    Map<String, String> files = Scaffolds.files(AppType.BACKEND, VALUES);
    assertThat(files)
        .containsKeys(
            "build.gradle.kts",
            "settings.gradle.kts",
            "src/main/resources/application.properties",
            "src/main/java/com/example/shopapi/Application.java",
            "src/main/java/com/example/shopapi/config/CorsConfig.java",
            "src/test/java/com/example/shopapi/ApplicationTests.java");
    assertThat(files.get("build.gradle.kts"))
        .contains("id(\"org.springframework.boot\") version \"4.2.0\"")
        .contains("id(\"io.spring.dependency-management\") version \"1.1.7\"")
        .contains("JavaLanguageVersion.of(21)")
        .doesNotContain("jacoco")
        .doesNotContain("{{");
    assertThat(files.get("settings.gradle.kts")).isEqualTo("rootProject.name = \"shop-api\"\n");
    assertThat(files.get("src/main/resources/application.properties"))
        .contains("server.port=8180")
        .contains("spring.jpa.defer-datasource-initialization=true");
    assertThat(files.get("src/main/java/com/example/shopapi/Application.java"))
        .startsWith("package com.example.shopapi;")
        .contains("@SpringBootApplication")
        .contains("public class Application");
    assertThat(files.get("src/main/java/com/example/shopapi/config/CorsConfig.java"))
        .startsWith("package com.example.shopapi.config;")
        .contains("http://localhost:5173");
    files.values().forEach(content -> assertThat(content).doesNotContain("{{", "__package__"));
  }

  @Test
  void backend_coverageGateWhenAMinimumIsSet() {
    Scaffolds.Values gated =
        new Scaffolds.Values(
            "shop-api", 8180, "com.example.shopapi", "4.2.0", "1.1.7", 21, 0.8, 0.0);
    assertThat(Scaffolds.files(AppType.BACKEND, gated).get("build.gradle.kts"))
        .contains("jacoco")
        .contains("minimum = \"0.8\".toBigDecimal()")
        .contains("tasks.check { dependsOn(tasks.jacocoTestCoverageVerification) }");
  }

  @Test
  void react_configEntryAndTestSetup() throws Exception {
    Map<String, String> files = Scaffolds.files(AppType.REACT, VALUES);
    assertThat(files)
        .containsOnlyKeys(
            "package.json",
            "tsconfig.json",
            "vite.config.ts",
            "index.html",
            "src/main.tsx",
            "src/vite-env.d.ts",
            "src/setupTests.ts");
    JsonNode pkg = new ObjectMapper().readTree(files.get("package.json"));
    assertThat(pkg.path("name").asText()).isEqualTo("shop-api");
    assertThat(pkg.path("dependencies").has("react")).isTrue();
    assertThat(pkg.path("devDependencies").has("@vitejs/plugin-react")).isTrue();
    assertThat(pkg.path("devDependencies").has("@testing-library/jest-dom")).isTrue();
    assertThat(pkg.path("devDependencies").has("@types/node")).isTrue();
    pkg.path("dependencies").forEach(v -> assertThat(v.asText()).doesNotContain("latest"));
    JsonNode tsconfig = new ObjectMapper().readTree(files.get("tsconfig.json"));
    // TypeScript 7 removed baseUrl; paths are relative to the tsconfig (git-agent#24 step 3).
    assertThat(tsconfig.path("compilerOptions").has("baseUrl")).isFalse();
    assertThat(tsconfig.path("compilerOptions").path("paths").path("@/*").get(0).asText())
        .isEqualTo("./src/*");
    assertThat(files.get("vite.config.ts"))
        .contains("http://localhost:8180")
        .contains("setupFiles: './src/setupTests.ts'");
    assertThat(files.get("src/main.tsx")).contains("import { App } from './App';");
    assertThat(files.get("src/vite-env.d.ts")).contains("vite/client");
    assertThat(files.get("src/setupTests.ts"))
        .contains("@testing-library/jest-dom/vitest")
        .contains("globalThis.ResizeObserver ??=")
        .contains("globalThis.IntersectionObserver ??=")
        .contains("window.matchMedia ??=")
        .contains("window.scrollTo = ");
  }

  @Test
  void reactNative_theExpoScaffold() {
    java.util.Map<String, String> files = Scaffolds.files(AppType.REACT_NATIVE, VALUES);
    assertThat(files)
        .containsKeys(
            "package.json",
            "app.json",
            "tsconfig.json",
            "metro.config.js",
            "app/_layout.tsx",
            "src/apiBase.ts",
            "test/apiBase.test.ts");
    assertThat(files.get("package.json"))
        .contains("\"expo\": \"58.0.26\"")
        .contains("\"@app/core\": \"*\"")
        .contains("\"@react-native/jest-preset\"")
        // No gate at 0; one React for both apps, at the workspace root: no mapping of its own.
        .doesNotContain("coverageThreshold")
        .doesNotContain("\"^react$\"");
    assertThat(files.get("app.json"))
        .contains("\"bundleIdentifier\": \"com.example.shopapi\"")
        .contains("http://localhost:8180/api")
        .contains("\"tsconfigPaths\": false");
    assertThat(files.get("metro.config.js")).contains("disableHierarchicalLookup = true");
    // On iOS 27 a transparent glass header covered each screen's first rows.
    assertThat(files.get("app/_layout.tsx")).contains("headerTransparent: false");
    assertThat(
            Scaffolds.files(
                    AppType.REACT_NATIVE,
                    new Scaffolds.Values(
                        "shop-api", 8180, "com.example.shopapi", "4.2.0", "1.1.7", 21, 0.9, 0.9))
                .get("package.json"))
        .contains("\"coverageThreshold\": { \"global\": { \"lines\": 90 } }");
    assertThat(Scaffolds.covers(AppType.REACT_NATIVE, VALUES, "package.json")).isTrue();
    assertThat(Scaffolds.covers(AppType.REACT_NATIVE, VALUES, "app/_layout.tsx")).isTrue();
    assertThat(Scaffolds.covers(AppType.REACT_NATIVE, VALUES, "babel.config.js")).isTrue();
    assertThat(Scaffolds.covers(AppType.REACT_NATIVE, VALUES, "app/index.tsx")).isFalse();
    assertThat(Scaffolds.notes(AppType.REACT_NATIVE, VALUES)).contains("Expo SDK 58");
  }

  @Test
  void backendCoversTheOpenApiConfigAndItsTest() {
    assertThat(
            Scaffolds.covers(
                AppType.BACKEND,
                VALUES,
                "src/main/java/com/example/shopapi/config/OpenApiConfig.java"))
        .isTrue();
    assertThat(
            Scaffolds.covers(
                AppType.BACKEND, VALUES, "src/test/java/com/example/shopapi/OpenApiDocsTest.java"))
        .isTrue();
    assertThat(
            Scaffolds.covers(
                AppType.BACKEND, VALUES, "src/test/java/com/example/shopapi/OtherTest.java"))
        .isFalse();
    assertThat(
            Scaffolds.covers(
                AppType.BACKEND, VALUES, "src/main/java/com/example/shopapi/config/Other.java"))
        .isFalse();
    assertThat(Scaffolds.files(AppType.BACKEND, VALUES))
        .containsKey("src/main/java/com/example/shopapi/config/OpenApiConfig.java")
        .containsKey("src/test/java/com/example/shopapi/OpenApiDocsTest.java");
    assertThat(Scaffolds.files(AppType.BACKEND, VALUES).get("build.gradle.kts"))
        .contains("org.springdoc:springdoc-openapi-starter-webmvc-ui:3.2.1")
        // Run 67: a file google-java-format can't parse is left to javac, which says what's wrong.
        .contains("suppressLintsFor { step = \"google-java-format\" }");
    assertThat(Scaffolds.notes(AppType.BACKEND, VALUES)).contains("/swagger-ui.html");
  }

  @Test
  void covers_scaffoldPathsAndTheirStandIns() {
    for (String path :
        new String[] {
          "build.gradle.kts",
          "build.gradle",
          "settings.gradle",
          "src/main/resources/application.yml",
          "src/main/resources/application.properties",
          "src/main/java/com/example/shopapi/ShopApiApplication.java",
          "src/main/java/com/example/shopapi/Application.java",
          "src/test/java/com/example/shopapi/ShopApiApplicationTests.java"
        }) {
      assertThat(Scaffolds.covers(AppType.BACKEND, VALUES, path)).as(path).isTrue();
    }
    for (String path :
        new String[] {
          "src/main/java/com/example/shopapi/service/EmployeeService.java",
          "src/main/java/com/example/shopapi/config/ApplicationConfig.java",
          "src/main/resources/data.sql"
        }) {
      assertThat(Scaffolds.covers(AppType.BACKEND, VALUES, path)).as(path).isFalse();
    }
    for (String path :
        new String[] {
          "package.json",
          "tsconfig.json",
          "tsconfig.node.json",
          "vite.config.ts",
          "vitest.config.ts",
          "index.html",
          "src/main.tsx",
          "src/vite-env.d.ts",
          "src/setupTests.ts",
          "src/test/setup.ts"
        }) {
      assertThat(Scaffolds.covers(AppType.REACT, VALUES, path)).as(path).isTrue();
    }
    assertThat(Scaffolds.covers(AppType.REACT, VALUES, "src/App.tsx")).isFalse();
  }

  @Test
  void missingResource_fails() {
    org.assertj.core.api.Assertions.assertThatThrownBy(() -> Scaffolds.read("nope/files.txt"))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("nope/files.txt");
  }

  @Test
  void notes_tellThePlannerWhatIsWritten() {
    assertThat(Scaffolds.notes(AppType.BACKEND, VALUES))
        .contains("com.example.shopapi.Application")
        .contains("application.properties")
        .contains("CorsConfig");
    assertThat(Scaffolds.notes(AppType.REACT, VALUES))
        .contains("src/main.tsx")
        .contains("export function App")
        .contains("BrowserRouter");
  }

  @Test
  void react_coverageGateWhenAMinimumIsSet() {
    Map<String, String> plain = Scaffolds.files(AppType.REACT, VALUES);
    assertThat(plain.get("vite.config.ts"))
        .doesNotContain("coverage:")
        .doesNotContain("{{")
        .contains("css: { modules: { classNameStrategy: 'non-scoped' } },");
    assertThat(plain.get("package.json")).contains("\"@vitest/coverage-v8\": \"5.1.2\"");
    Scaffolds.Values gated =
        new Scaffolds.Values("shop-web", 8180, "", "4.2.0", "1.1.7", 21, 0.0, 0.6);
    assertThat(Scaffolds.files(AppType.REACT, gated).get("vite.config.ts"))
        .contains("coverage: {")
        .contains("enabled: true")
        .contains("provider: 'v8'")
        .contains("thresholds: { lines: 60 }")
        .contains("'src/main.tsx'")
        .contains("'src/**/*.d.ts'")
        .doesNotContain("{{");
    assertThat(Scaffolds.notes(AppType.REACT, gated)).contains("at least 60% of lines");
    assertThat(Scaffolds.notes(AppType.REACT, VALUES)).doesNotContain("% of lines");
    Scaffolds.Values backend =
        new Scaffolds.Values(
            "shop-api", 8180, "com.example.shopapi", "4.2.0", "1.1.7", 21, 0.8, 0.0);
    assertThat(Scaffolds.notes(AppType.BACKEND, backend)).contains("at least 80% of lines");
  }

  @Test
  void covers_onlyInTheirOwnFolders() {
    String main = "src/main/java/com/example/shopapi/";
    String test = "src/test/java/com/example/shopapi/";
    for (String path :
        new String[] {
          main + "config/CorsConfig.java",
          main + "config/OpenApiConfig.java",
          test + "OpenApiDocsTest.java",
          test + "ApplicationTest.java"
        }) {
      assertThat(Scaffolds.covers(AppType.BACKEND, VALUES, path)).as(path).isTrue();
    }
    for (String path :
        new String[] {
          "src/main/java/com/other/ShopApiApplication.java",
          main + "web/ShopApiApplication.java",
          "src/test/java/com/other/ShopApiApplicationTests.java",
          test + "ShopApiServiceTests.java",
          main + "CorsConfig.java",
          main + "config/WebConfig.java",
          test + "config/OpenApiConfig.java",
          "src/test/java/com/other/OpenApiDocsTest.java",
          main + "OpenApiDocsTest.java",
          "app/build.gradle",
          "src/main/resources/application-dev.yml"
        }) {
      assertThat(Scaffolds.covers(AppType.BACKEND, VALUES, path)).as(path).isFalse();
    }
  }

  @Test
  void notes_coverageSentencePerStack() {
    Scaffolds.Values gated =
        new Scaffolds.Values("shop", 8180, "com.example.shop", "4.2.0", "1.1.7", 21, 0.9, 0.8);
    assertThat(Scaffolds.notes(AppType.BACKEND, gated))
        .endsWith(
            " The build fails unless the tests cover at least 90% of lines: plan a test file for"
                + " every service, controller and exception handler.");
    assertThat(Scaffolds.notes(AppType.REACT, gated))
        .endsWith(
            " The build fails unless the tests cover at least 80% of lines: plan a test file for"
                + " every service or API module, hook, component and page.");
    assertThat(Scaffolds.notes(AppType.REACT_NATIVE, gated))
        .endsWith(
            " The build fails unless the tests cover at least 80% of lines: plan a test file for"
                + " every screen and component (tests in test/).");
    assertThat(Scaffolds.notes(AppType.REACT, VALUES)).doesNotContain("The build fails unless");
  }
}

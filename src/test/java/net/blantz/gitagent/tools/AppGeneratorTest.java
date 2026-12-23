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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import net.blantz.gitagent.GitFixture;
import net.blantz.gitagent.config.GitAgentProperties;
import net.blantz.gitagent.git.GitRunner;
import net.blantz.gitagent.tools.AppGenerator.Action;
import net.blantz.gitagent.tools.AppGenerator.Spec;
import net.blantz.gitagent.tools.CreateAppTool.AppType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

@DisplayName("AppGenerator")
class AppGeneratorTest {

  @TempDir Path tmp;
  GitAgentProperties props;
  GitRunner git;
  final List<String> plannerPrompts = new CopyOnWriteArrayList<>();
  final List<String> coderPrompts = new CopyOnWriteArrayList<>();

  @BeforeEach
  void setUp() {
    props = new GitAgentProperties();
    props.setWorkspace(tmp.resolve("ws").toString());
    props.getCreateApp().setExtraPath("");
    git = new GitRunner(props);
  }

  private AppGenerator generator(Function<String, String> planner, Function<String, String> coder) {
    return new AppGenerator(
        git,
        props,
        new BuildVerifier(props),
        GitFixture.model(
            p -> {
              plannerPrompts.add(p);
              return planner.apply(p);
            }),
        GitFixture.model(
            p -> {
              coderPrompts.add(p);
              return coder.apply(p);
            }));
  }

  private static Spec spec(AppType type, String contract) {
    return new Spec("A shop", "shop-api", type, 8180, contract, "com.example.shop");
  }

  @Nested
  @DisplayName("plans")
  class Plans {

    @Test
    @DisplayName("missingClassLines: one create line per class missing from the app's packages")
    void missingClasses() {
      String out =
          "Handler.java:4: error: cannot find symbol\n"
              + "  symbol:   class ConflictException\n"
              + "  location: package com.example.shop.service\n"
              + "Handler.java:9: error: cannot find symbol\n"
              + "  symbol:   class ConflictException\n"
              + "  location: package com.example.shop.service\n"
              + "  symbol:   class Thing\n"
              + "  location: package com.example.shop\n"
              + "  symbol:   class Present\n"
              + "  location: package com.example.shop\n"
              + "  symbol:   class Lombok\n"
              + "  location: package lombok\n";
      Map<String, String> files = Map.of("src/main/java/com/example/shop/Present.java", "x");
      String lines = RepairHints.missingClassLines(out, "com.example.shop", files);
      assertThat(PlanText.parseActions(lines, "shop-api"))
          .containsExactly(
              new Action("src/main/java/com/example/shop/service/ConflictException.java", false),
              new Action("src/main/java/com/example/shop/Thing.java", false));
      assertThat(lines)
          .contains("create class ConflictException in package com.example.shop.service");
      assertThat(RepairHints.missingClassLines(out, null, files)).isEmpty();
      assertThat(RepairHints.missingClassLines(null, "com.example.shop", files)).isEmpty();
      assertThat(RepairHints.missingClassLines("ok", "com.example.shop", files)).isEmpty();
    }

    @Test
    @DisplayName("missingClassLines: a class missing from the user's own package (location: class)")
    void missingClassesInClass() {
      String miss = "  symbol:   class %s\n  location: class %s\n";
      String out =
          String.format(miss, "FooServiceImpl", "FooServiceTest")
              + String.format(miss, "FooServiceImpl", "com.example.shop.service.FooServiceTest")
              + String.format(miss, "TestData", "FooServiceTest")
              + String.format(miss, "BarService", "FooServiceTest")
              + String.format(miss, "BazController", "NoFileTest")
              + String.format(miss, "BazController", "NoPackageTest")
              + String.format(miss, "BazController", "OtherTest")
              + String.format(miss, "QuxMapper", "NullTest");
      Map<String, String> files = new LinkedHashMap<>();
      files.put(
          "src/test/java/com/example/shop/service/FooServiceTest.java",
          "package com.example.shop.service;\nclass FooServiceTest {}");
      files.put("src/main/java/com/example/shop/service/Services.java", "interface BarService {}");
      files.put("src/test/java/x/NoPackageTest.java", "class NoPackageTest {}");
      files.put("src/test/java/other/OtherTest.java", "package other;\nclass OtherTest {}");
      files.put("src/test/java/x/NullTest.java", null);
      files.put("notes.txt", "class QuxMapper");
      String lines = RepairHints.missingClassLines(out, "com.example.shop", files);
      assertThat(PlanText.parseActions(lines, "shop-api"))
          .containsExactly(
              new Action("src/main/java/com/example/shop/service/FooServiceImpl.java", false));
      assertThat(lines).startsWith("\n900. ").contains("create class FooServiceImpl");
      assertThat(RepairHints.packageOf("com.example.shop.service.FooServiceTest", files))
          .isEqualTo("com.example.shop.service");
      assertThat(RepairHints.definesClass(files, "QuxMapper")).isFalse();
      assertThat(RepairHints.definesClass(files, "BarService")).isTrue();
      assertThat(RepairHints.definesClass(files, "Services")).isTrue();
    }

    @Test
    @DisplayName("namedFileLines: a fix line per project file (with a folder) the build names")
    void namedFiles() {
      Map<String, String> files = new java.util.LinkedHashMap<>();
      files.put("src/pages/A.tsx", "x");
      files.put("src/pages/B.tsx", "x");
      files.put("package.json", "x");
      String out = "src/pages/A.tsx(209,8): error TS17008\nnpm warn package.json\n";
      String lines = RepairHints.namedFileLines(out, files);
      assertThat(PlanText.parseActions(lines, "x-web"))
          .containsExactly(new Action("src/pages/A.tsx", false));
      assertThat(lines).contains("fix the errors the build output reports");
      assertThat(PlanText.parseActions("1. src/pages/A.tsx — planner's" + lines, "x-web"))
          .hasSize(1);
      assertThat(RepairHints.namedFileLines(null, files)).isEmpty();
      assertThat(RepairHints.namedFileLines("ok", files)).isEmpty();
    }

    @Test
    @DisplayName("restore: old content back, new files deleted")
    void restore() throws Exception {
      Path dir = Files.createDirectories(tmp.resolve("restore"));
      Files.writeString(dir.resolve("a.txt"), "changed");
      Files.writeString(dir.resolve("b.txt"), "new");
      Map<String, String> files = new LinkedHashMap<>(Map.of("a.txt", "changed", "b.txt", "new"));
      Map<String, String> before = new LinkedHashMap<>();
      before.put("a.txt", "old");
      before.put("b.txt", null);
      AppBuild.restore(before, files, dir.toFile());
      assertThat(files).containsOnly(Map.entry("a.txt", "old"));
      assertThat(Files.readString(dir.resolve("a.txt"))).isEqualTo("old\n");
      assertThat(dir.resolve("b.txt")).doesNotExist();
    }

    @Test
    @DisplayName("missingMethodLines: a line on the app class that lacks the method")
    void missingMethods() {
      Map<String, String> files = new LinkedHashMap<>();
      files.put("src/main/java/p/exception/RuleException.java", "x");
      files.put("src/test/java/p/RuleExceptionTest.java", "x");
      String out =
          "/abs/src/main/java/p/Handler.java:44: error: cannot find symbol\n"
              + "        ex.getErrors();\n"
              + "  symbol:   method getErrors()\n"
              + "  location: variable ex of type RuleException\n"
              + "/abs/src/main/java/p/Handler.java:45: error: cannot find symbol\n"
              + "  symbol:   method code(int)\n"
              + "  location: class p.exception.RuleException\n"
              + "  symbol:   method size()\n"
              + "  location: variable list of type List<String>\n";
      String lines = RepairHints.missingMethodLines(out, files);
      assertThat(PlanText.parseActions(lines, "x-api"))
          .containsExactly(new Action("src/main/java/p/exception/RuleException.java", false));
      assertThat(lines).contains("getErrors(), code(int)").startsWith("\n980. ");
      assertThat(RepairHints.missingMethodLines(null, files)).isEmpty();
      assertThat(RepairHints.missingMethodLines("ok", files)).isEmpty();
    }

    @Test
    @DisplayName("testRepairLines and codeUnderTest")
    void testRepair() {
      String lines = RepairHints.testRepairLines(Set.of("src/__tests__/a.test.ts"));
      assertThat(PlanText.parseActions(lines, "x-web"))
          .containsExactly(new Action("src/__tests__/a.test.ts", false));
      Map<String, String> files = new LinkedHashMap<>();
      files.put("src/__tests__/a.test.ts", "import { ApiException } from '../types/models';");
      files.put("src/types/models.ts", "export class ApiException { constructor(m: string) {} }");
      files.put("src/types/other.ts", "unrelated");
      files.put("src/__tests__/models.test.ts", "a test is never code under test");
      files.put("src/x.ts", "a short stem is never matched");
      String code = RepairHints.codeUnderTest("src/__tests__/a.test.ts", files);
      assertThat(code)
          .contains("src/types/models.ts")
          .contains("constructor(m: string)")
          .doesNotContain("other.ts")
          .doesNotContain("never");
      files.put("src/types/big.ts", "y".repeat(RepairHints.CODE_UNDER_TEST_CHARS));
      files.put("src/__tests__/b.test.ts", "big");
      assertThat(RepairHints.codeUnderTest("src/__tests__/b.test.ts", files))
          .startsWith("(no app file found by name");
      assertThat(RepairHints.codeUnderTest("missing.ts", files)).startsWith("(no app file");
    }

    @Test
    @DisplayName("packagePath moves a Java source to its package's folder (run 85's misspelling)")
    void packagePath() {
      String source = "package com.example.resumecustomizer.service;\n\nclass ResumeRules {}\n";
      assertThat(
              AppBuild.packagePath(
                  "src/main/java/com/example/resomizer/service/ResumeRules.java", source))
          .isEqualTo("src/main/java/com/example/resumecustomizer/service/ResumeRules.java");
      assertThat(
              AppBuild.packagePath(
                  "api/src/test/java/com/x/FooTest.java", "package com.y;\nclass FooTest {}"))
          .isEqualTo("api/src/test/java/com/y/FooTest.java");
      String right = "src/main/java/com/example/resumecustomizer/service/ResumeRules.java";
      assertThat(AppBuild.packagePath(right, source)).isEqualTo(right);
      assertThat(AppBuild.packagePath("src/main/java/a/Foo.java", "class Foo {}"))
          .isEqualTo("src/main/java/a/Foo.java");
      assertThat(AppBuild.packagePath("src/App.tsx", source)).isEqualTo("src/App.tsx");
    }

    @Test
    @DisplayName("slug")
    void slug() {
      assertThat(AppGenerator.slug("  Pet Store!! App ", 30)).isEqualTo("pet-store-app");
      assertThat(AppGenerator.slug("abcdef-ghij", 7)).isEqualTo("abcdef");
      assertThat(AppGenerator.slug("!!!", 10)).isEmpty();
    }

    @Test
    @DisplayName("gitignore: added to empty, merged into partial, unchanged when complete")
    void gitignore() {
      assertThat(AppGenerator.gitignore(""))
          .startsWith("# added by git-agent")
          .contains("build/\n")
          .contains("node_modules/\n");
      String partial = AppGenerator.gitignore("build/\n*.log\n");
      assertThat(partial).startsWith("build/\n*.log\n\n# added by git-agent");
      assertThat(partial.lines().filter("build/"::equals)).hasSize(1);
      String full = String.join("\n", AppGenerator.IGNORED) + "\n";
      assertThat(AppGenerator.gitignore(full)).isEqualTo(full);
    }

    @Test
    @DisplayName("contractProblem")
    void contractProblem() {
      assertThat(AppGenerator.contractProblem("openapi: 3.0.3\npaths:\n  /a: {}\n")).isNull();
      assertThat(AppGenerator.contractProblem("- a\n- b")).isEqualTo("not a YAML mapping");
      assertThat(AppGenerator.contractProblem("paths:\n  /a: {}")).isEqualTo("no openapi version");
      assertThat(AppGenerator.contractProblem("openapi: 3\npaths: {}")).isEqualTo("no paths");
      assertThat(AppGenerator.contractProblem("openapi: 3\npaths: x")).isEqualTo("no paths");
      assertThat(AppGenerator.contractProblem("a: [")).startsWith("invalid YAML");
    }

    @Test
    @DisplayName("isBinary and the bundled Gradle version")
    void misc() {
      assertThat(AppGenerator.isBinary("x/y.PNG")).isTrue();
      assertThat(AppGenerator.isBinary("Makefile")).isFalse();
      assertThat(AppGenerator.gradleVersion()).matches("\\d+(\\.\\d+)+");
    }
  }

  // ── Model-backed parts ────────────────────────────────────────────────────

  @Nested
  @DisplayName("contract, name, stack")
  class ModelBacked {

    @Test
    @DisplayName("contract: valid first time, valid on retry, or empty after two bad answers")
    void contract() {
      assertThat(
              generator(p -> "openapi: 3.0.3\npaths:\n  /api/a: {}", p -> "").contract("d", 9000))
          .isEqualTo("openapi: 3.0.3\npaths:\n  /api/a: {}\n");
      assertThat(plannerPrompts.get(0)).contains("url http://localhost:9000");

      plannerPrompts.clear();
      String retried =
          generator(
                  p -> p.contains("not a valid contract") ? "openapi: 3\npaths:\n  /b: {}" : "nope",
                  p -> "")
              .contract("d", 9000);
      assertThat(retried).isEqualTo("openapi: 3\npaths:\n  /b: {}\n");
      assertThat(plannerPrompts.get(1)).contains("(not a YAML mapping)");

      assertThat(generator(p -> "nope", p -> "").contract("d", 9000)).isEmpty();
    }

    @Test
    @DisplayName("updateContract: UNCHANGED, updated, or kept when the update is invalid")
    void updateContract() {
      String current = "openapi: 3\npaths:\n  /a: {}\n";
      assertThat(generator(p -> "UNCHANGED", p -> "").updateContract("d", "c", current))
          .isEqualTo(current);
      assertThat(
              generator(p -> "openapi: 3\npaths:\n  /b: {}", p -> "")
                  .updateContract("d", "c", current))
          .isEqualTo("openapi: 3\npaths:\n  /b: {}\n");
      assertThat(generator(p -> "bad", p -> "").updateContract("d", "c", current))
          .isEqualTo(current);
    }

    @Test
    @DisplayName("suggestName: the planner's, else the description's words, else 'app'")
    void suggestName() {
      assertThat(generator(p -> "<think>hm</think>\n\nPet Store\nmore", p -> "").suggestName("x"))
          .isEqualTo("pet-store");
      assertThat(generator(p -> "", p -> "").suggestName("A to-do list for teams and more"))
          .isEqualTo("a-to-do-list-for");
      assertThat(generator(p -> "!!", p -> "").suggestName("??")).isEqualTo("app");
    }

    @Test
    @DisplayName("templated and rewritable: CRUD and scaffold sources, but for the coder's files")
    void templatedAndRewritable() {
      AppGenerator g = generator(p -> "", p -> "");
      DomainModel model = DomainModel.parse(DomainModelTest.TASKS);
      Spec api =
          new Spec("Tasks", "shop-api", AppType.BACKEND, 8180, "", "com.example.shop", model);
      Set<String> backend = g.builds().templated(api);
      assertThat(backend)
          .contains(
              "src/main/java/com/example/shop/Application.java",
              "src/main/java/com/example/shop/service/TaskService.java")
          .doesNotContain(
              "src/main/java/com/example/shop/service/TaskRules.java",
              "build.gradle.kts",
              "src/main/resources/application.properties")
          .allMatch(p -> p.endsWith(".java"));
      assertThat(g.rewritable(api, "src/main/java/com/example/shop/service/TaskRules.java"))
          .isTrue();
      assertThat(g.rewritable(api, "src/main/java/com/example/shop/service/TaskService.java"))
          .isFalse();
      Spec web = new Spec("Tasks", "shop-app", AppType.REACT, 8180, "", "com.example.shop", model);
      assertThat(g.builds().templated(web))
          .contains("src/pages/TaskListPage.tsx", "src/main.tsx", "vite.config.ts")
          .doesNotContain(CrudWeb.CUSTOM_ROUTES, CrudWeb.CUSTOM_DASHBOARD, "index.html");
      assertThat(g.rewritable(web, CrudWeb.CUSTOM_ROUTES)).isTrue();
      assertThat(g.rewritable(web, CrudWeb.CUSTOM_DASHBOARD)).isTrue();
      Spec mobile =
          new Spec("Tasks", "shop-app", AppType.REACT_NATIVE, 8180, "", "com.example.shop", model);
      assertThat(g.builds().templated(mobile))
          .doesNotContain(CrudMobile.CUSTOM_SCREENS)
          .isNotEmpty();
      assertThat(g.rewritable(mobile, CrudMobile.CUSTOM_SCREENS)).isTrue();
      assertThat(g.rewritable(mobile, "src/fields.ts")).isFalse();
      // Without a model nothing is templated or the coder's alone.
      Spec plain = spec(AppType.REACT, "");
      assertThat(g.builds().templated(plain)).isEmpty();
      assertThat(g.rewritable(plain, CrudWeb.CUSTOM_ROUTES)).isFalse();
      assertThat(g.rewritable(spec(AppType.REACT_NATIVE, ""), CrudMobile.CUSTOM_SCREENS)).isFalse();
      assertThat(g.placed(plain, "src/main/java/p/service/x/TaskRules.java"))
          .isEqualTo("src/main/java/p/service/x/TaskRules.java");
      assertThat(g.placed(api, "src/main/java/p/service/x/TaskRules.java"))
          .isEqualTo("src/main/java/com/example/shop/service/TaskRules.java");
    }

    @Test
    @DisplayName("javaPackage from the repo name; starter build files only for a backend")
    void packageAndStarters() {
      assertThat(AppGenerator.javaPackage("company-manager-api"))
          .isEqualTo("com.example.companymanager");
      assertThat(AppGenerator.javaPackage("Shop_2-web")).isEqualTo("com.example.shop2");
      assertThat(AppGenerator.javaPackage("42-api")).isEqualTo("com.example.app42");
      assertThat(AppGenerator.appTitle("team-task-tracker-web")).isEqualTo("Team task tracker");
      assertThat(AppGenerator.appTitle("notes")).isEqualTo("Notes");
      Set<String> templated =
          Set.of(
              "src/main/java/p/service/TaskService.java",
              "src/main/java/p/service/TaskRules.java",
              "src/pages/TaskListPage.tsx",
              CrudWeb.CUSTOM_ROUTES);
      assertThat(
              AppGenerator.crudCovers(
                  templated, "src/main/java/p/service/impl/TaskServiceImpl.java"))
          .isTrue();
      assertThat(AppGenerator.crudCovers(templated, "src/pages/tasks/TaskListPage.tsx")).isTrue();
      assertThat(AppGenerator.crudCovers(templated, "src/main/java/p/service/TaskRules.java"))
          .isFalse();
      assertThat(AppGenerator.crudCovers(templated, CrudWeb.CUSTOM_ROUTES)).isFalse();
      assertThat(AppGenerator.crudCovers(templated, "src/pages/WeekPage.tsx")).isFalse();
      // Run 69: a planned test of a templated screen; the template's own test covers it.
      Set<String> mobile =
          Set.of(
              "app/owners/[id].tsx",
              "src/fields.ts",
              CrudMobile.CUSTOM_SCREENS,
              "src/pages/TaskListPage.tsx");
      assertThat(AppGenerator.crudCovers(mobile, "test/app/owners/[id].test.tsx")).isTrue();
      assertThat(AppGenerator.crudCovers(mobile, "app/owners/[id].test.tsx")).isTrue();
      assertThat(AppGenerator.crudCovers(mobile, "test/src/fields.test.ts")).isTrue();
      assertThat(AppGenerator.crudCovers(mobile, "src/__tests__/pages/TaskListPage.test.tsx"))
          .isTrue();
      assertThat(AppGenerator.crudCovers(mobile, "test/app/vaccinations-due.test.tsx")).isFalse();
      assertThat(AppGenerator.crudCovers(mobile, "test/src/customScreens.test.ts")).isFalse();
      assertThat(AppGenerator.testedPath("test/app/owners/[id].test.tsx"))
          .isEqualTo("app/owners/[id]");
      assertThat(AppGenerator.testedPath("app/owners/[id].tsx")).isNull();
      assertThat(AnswerText.answerPreview("  I would\n  change   x  "))
          .isEqualTo("; answer (24 chars): I would change x");
      assertThat(AnswerText.answerPreview("y".repeat(500))).hasSize(322);
      // Run 48: rules (and their tests) planned in a subpackage go to the template's rules file.
      assertThat(AppGenerator.placed(templated, "src/main/java/p/service/task/TaskRules.java"))
          .isEqualTo("src/main/java/p/service/TaskRules.java");
      assertThat(AppGenerator.placed(templated, "src/test/java/p/service/task/TaskRulesTest.java"))
          .isEqualTo("src/test/java/p/service/TaskRulesTest.java");
      assertThat(AppGenerator.placed(templated, "src/test/java/p/service/TaskRulesTest.java"))
          .isEqualTo("src/test/java/p/service/TaskRulesTest.java");
      assertThat(AppGenerator.placed(templated, "src/main/java/p/service/TaskRules.java"))
          .isEqualTo("src/main/java/p/service/TaskRules.java");
      assertThat(AppGenerator.placed(templated, "src/main/java/p/service/ReportService.java"))
          .isEqualTo("src/main/java/p/service/ReportService.java");
      assertThat(AppGenerator.placed(templated, "src/pages/tasks/TaskListPage.tsx"))
          .isEqualTo("src/pages/tasks/TaskListPage.tsx");
      // Files the coder may rewrite are never covered, nor stood for by a namesake elsewhere.
      String rules = "src/main/java/p/service/TaskRules.java";
      assertThat(
              AppGenerator.crudCovers(Set.of(CrudMobile.CUSTOM_SCREENS), CrudMobile.CUSTOM_SCREENS))
          .isFalse();
      assertThat(
              AppGenerator.crudCovers(Set.of(CrudWeb.CUSTOM_DASHBOARD), CrudWeb.CUSTOM_DASHBOARD))
          .isFalse();
      assertThat(AppGenerator.crudCovers(Set.of(rules), "src/main/java/q/TaskRules.java"))
          .isFalse();
      assertThat(AppGenerator.crudCovers(Set.of(CrudWeb.CUSTOM_ROUTES), "src/x/customRoutes.tsx"))
          .isFalse();
      assertThat(AppGenerator.crudCovers(Set.of(CrudMobile.CUSTOM_SCREENS), "lib/customScreens.ts"))
          .isFalse();
      assertThat(
              AppGenerator.crudCovers(Set.of(CrudWeb.CUSTOM_ROUTES), "src/customRoutes.test.tsx"))
          .isFalse();
      assertThat(AppGenerator.crudCovers(Set.of("src/api.ts"), "src/__tests__/api.test.ts"))
          .isTrue();
      assertThat(AppGenerator.crudCovers(Set.of("src/x/api.ts"), "src/__tests__/api.test.ts"))
          .isFalse();
      // Only a rules class is placed: a namesake of another templated file stays where planned.
      assertThat(
              AppGenerator.placed(
                  Set.of("src/main/java/p/service/TaskService.java"),
                  "src/main/java/p/service/x/TaskService.java"))
          .isEqualTo("src/main/java/p/service/x/TaskService.java");
      assertThat(AppGenerator.placed(Set.of(rules), "src/test/java/p/x/TaskRulesTest.kt"))
          .isEqualTo("src/test/java/p/x/TaskRulesTest.kt");
      assertThat(AppGenerator.placed(Set.of(rules), "src/main/java/p/x/TaskRulesTest.java"))
          .isEqualTo("src/main/java/p/x/TaskRulesTest.java");
      assertThat(AppGenerator.javaPackage("---")).isEqualTo("com.example.app");
      AppGenerator g = generator(p -> "", p -> "");
      Map<String, String> starters = g.starterFiles(spec(AppType.BACKEND, ""));
      assertThat(starters)
          .containsKeys(
              "build.gradle.kts",
              "settings.gradle.kts",
              "src/main/resources/application.properties",
              "src/main/java/com/example/shop/Application.java");
      assertThat(starters.get("build.gradle.kts"))
          .contains("id(\"org.springframework.boot\") version \"4.2.0\"")
          .contains("JavaLanguageVersion.of(21)")
          .contains("com.h2database:h2")
          .doesNotContain("jacoco");
      props.getCreateApp().setCoverageMinimum(0.6);
      assertThat(g.starterFiles(spec(AppType.BACKEND, "")).get("build.gradle.kts"))
          .contains("minimum = \"0.6\".toBigDecimal()");
      assertThat(g.starterFiles(spec(AppType.REACT, "")))
          .containsKeys("package.json", "src/main.tsx");
      assertThat(g.starterFiles(spec(AppType.REACT_NATIVE, ""))).containsKey("app.json");
      assertThat(
              g.scaffolded(
                  spec(AppType.BACKEND, ""), "src/main/java/com/example/shop/ShopApplication.java"))
          .isTrue();
      assertThat(g.scaffolded(spec(AppType.REACT, ""), "src/App.tsx")).isFalse();
    }

    @Test
    void anLlmBackendGetsTheChatCompletionsClientAndItsNotes() {
      AppGenerator g = generator(p -> "", p -> "");
      Spec llm =
          new Spec(
              "Calls a chat completions API",
              "shop-api",
              AppType.BACKEND,
              8180,
              "",
              "com.example.shop",
              null,
              null,
              true);
      String client = "src/main/java/com/example/shop/llm/ChatCompletionsClient.java";
      assertThat(g.starterFiles(llm))
          .containsKeys(
              client, "src/test/java/com/example/shop/llm/ChatCompletionsClientTest.java");
      assertThat(g.starterFiles(llm).get(client)).startsWith("package com.example.shop.llm;");
      assertThat(g.starterFiles(spec(AppType.BACKEND, ""))).doesNotContainKey(client);
      assertThat(g.techNotes(llm)).contains("com.example.shop.llm.ChatCompletionsClient");
      assertThat(g.techNotes(spec(AppType.BACKEND, ""))).doesNotContain("ChatCompletionsClient");
      assertThat(
              g.scaffolded(llm, "src/main/java/com/example/shop/client/ChatCompletionsClient.java"))
          .isTrue();
      assertThat(
              g.scaffolded(
                  spec(AppType.BACKEND, ""),
                  "src/main/java/com/example/shop/ChatCompletionsClient.java"))
          .isFalse();
    }

    @Test
    @DisplayName("techNotes and buildCommand per type")
    void stack() {
      AppGenerator g = generator(p -> "", p -> "");
      assertThat(g.techNotes(AppType.BACKEND, 9001, "com.example.shop"))
          .contains("package com.example.shop")
          .contains("src/main/java/com/example/shop/")
          .contains("Use Lombok wherever it fits")
          .contains("DTOs stay records")
          .contains("Spring Boot 4.2.0")
          .contains("This is Spring Boot 4, not 3")
          .contains("Java 21")
          .contains("io.spring.dependency-management 1.1.7")
          .contains("server.port=9001")
          .contains("Gradle " + AppGenerator.gradleVersion());
      assertThat(g.techNotes(AppType.BACKEND, 9001, "com.example.shop", "3.5.16"))
          .contains("Spring Boot 3.5.16")
          .doesNotContain("This is Spring Boot 4");
      assertThat(g.techNotes(AppType.REACT, 9001, "p"))
          .contains("http://localhost:9001")
          .contains("Keep styles short")
          // Run 49: a min/required field blocked the submit, and the test typed before the load.
          .contains("<form noValidate onSubmit={submit}>")
          .contains("awaits the loaded data");
      assertThat(g.techNotes(AppType.REACT_NATIVE, 9001, "p"))
          .contains("http://localhost:9001/api");
      assertThat(g.buildCommand(AppType.BACKEND)).startsWith("./gradlew build");
      assertThat(g.buildCommand(AppType.REACT)).contains("vite build");
      assertThat(g.buildCommand(AppType.REACT_NATIVE)).contains("tsc").doesNotContain("vite");
    }

    @Test
    @DisplayName("writeFile: contract, current content and context in the prompt; answer cleaned")
    void writeFile() {
      AppGenerator g = generator(p -> "", p -> "```java\npackage a;\nclass A {}\n```");
      Map<String, String> files = new LinkedHashMap<>(Map.of("B.java", "public class B {}"));
      String out =
          g.writeFile(
              spec(AppType.BACKEND, "openapi: 3\n"),
              "1. A.java",
              files,
              "A.java",
              "Fix A.java",
              "old");
      assertThat(out).isEqualTo("package a;\nclass A {}");
      assertThat(coderPrompts.get(0))
          .contains("API contract (openapi.yaml")
          .contains("Current content of A.java:\nold")
          .contains("--- B.java")
          .contains("Fix A.java")
          .contains("Output ONLY the complete content of A.java");
    }

    @Test
    @DisplayName("writeFile: controllers annotated; frontend imports of the core go to @app/core")
    void writeFileToCore() {
      String controller =
          "package a;\n\n@RestController\n@RequestMapping(\"/api/items\")\npublic class"
              + " ItemController {\n  @GetMapping\n  public List<Item> list() {\n    return"
              + " null;\n  }\n}\n";
      AppGenerator api = generator(p -> "", p -> controller);
      Map<String, String> files = new LinkedHashMap<>();
      assertThat(
              api.writeFile(
                  spec(AppType.BACKEND, ""),
                  "p",
                  files,
                  "src/main/java/a/ItemController.java",
                  "t",
                  null))
          .contains("@Operation(summary = \"List items\")");
      assertThat(api.writeFile(spec(AppType.BACKEND, ""), "p", files, "notes.md", "t", null))
          .doesNotContain("@Operation");
      String page =
          "import { Task } from '../types';\nimport { request } from '../api/client';\n"
              + "export const load = () => request('/api/tasks');\n";
      AppGenerator web = generator(p -> "", p -> page);
      DomainModel model = DomainModel.parse(DomainModelTest.TASKS);
      String path = "src/pages/X.tsx";
      // With a model, the templates' core.
      assertThat(
              web.writeFile(
                  new Spec("d", "t-app", AppType.REACT, 8180, "", "p", model),
                  "p",
                  files,
                  path,
                  "t",
                  null))
          .contains("from '@app/core/types'")
          .contains("request('/tasks')");
      assertThat(
              web.writeFile(
                  new Spec("d", "t-app", AppType.REACT_NATIVE, 8180, "", "p", model),
                  "p",
                  files,
                  path,
                  "t",
                  null))
          .contains("from '@app/core/types'");
      // enhance_app's core as it is on disk.
      assertThat(
              web.writeFile(
                  new Spec(
                      "d",
                      "t-app",
                      AppType.REACT,
                      8180,
                      "",
                      "p",
                      null,
                      Map.of("src/types.ts", "export interface Task {}")),
                  "p",
                  files,
                  path,
                  "t",
                  null))
          .contains("from '@app/core/types'");
      // No core: left as written.
      assertThat(web.writeFile(spec(AppType.REACT, ""), "p", files, path, "t", null))
          .isEqualTo(page.strip());
      assertThat(
              web.writeFile(
                  new Spec("d", "t-api", AppType.BACKEND, 8180, "", "p", model),
                  "p",
                  files,
                  "src/x.ts",
                  "t",
                  null))
          .isEqualTo(page.strip());
    }

    @Test
    @DisplayName("inWorkspace: a frontend folder two levels below a workspace's core")
    void inWorkspace() throws Exception {
      Path ws = tmp.resolve("ws-app");
      Files.createDirectories(ws.resolve(Workspace.CORE_DIR));
      File web = Files.createDirectories(ws.resolve("apps/web")).toFile();
      assertThat(AppBuild.inWorkspace(spec(AppType.REACT, ""), web)).isTrue();
      assertThat(AppBuild.inWorkspace(spec(AppType.REACT_NATIVE, ""), web)).isTrue();
      assertThat(AppBuild.inWorkspace(spec(AppType.BACKEND, ""), web)).isFalse();
      File lone = Files.createDirectories(tmp.resolve("lone/apps/web")).toFile();
      assertThat(AppBuild.inWorkspace(spec(AppType.REACT, ""), lone)).isFalse();
    }
  }

  // ── Files and repos ───────────────────────────────────────────────────────

  @Nested
  @DisplayName("files")
  class FilesOnDisk {

    @Test
    @DisplayName("addProvidedFiles: wrapper for a backend, contract, .gitignore")
    void provided() throws Exception {
      File repo = tmp.resolve("r").toFile();
      assertThat(repo.mkdirs()).isTrue();
      Files.writeString(repo.toPath().resolve(".gitignore"), "*.log\n");
      AppGenerator g = generator(p -> "", p -> "");
      g.addProvidedFiles(repo, AppType.BACKEND, "openapi: 3\n");
      assertThat(new File(repo, "gradlew").canExecute()).isTrue();
      assertThat(
              Files.readString(repo.toPath().resolve("gradle/wrapper/gradle-wrapper.properties")))
          .contains("distributionUrl");
      assertThat(Files.readString(repo.toPath().resolve("openapi.yaml"))).isEqualTo("openapi: 3\n");
      assertThat(Files.readString(repo.toPath().resolve(".gitignore"))).startsWith("*.log\n");

      File web = tmp.resolve("w").toFile();
      assertThat(web.mkdirs()).isTrue();
      g.addProvidedFiles(web, AppType.REACT, "");
      assertThat(new File(web, "gradlew")).doesNotExist();
      assertThat(new File(web, "openapi.yaml")).doesNotExist();
      assertThat(new File(web, ".gitignore")).isFile();

      File plain = Files.writeString(tmp.resolve("plain"), "x").toFile();
      assertThatThrownBy(() -> g.addProvidedFiles(plain, AppType.REACT, ""))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("Cannot write provided files");
    }

    @Test
    @DisplayName("readFiles: tracked UTF-8 text only")
    void readFiles() throws Exception {
      File repo = tmp.resolve("repo").toFile();
      assertThat(repo.mkdirs()).isTrue();
      Path r = repo.toPath();
      Files.writeString(r.resolve("A.java"), "class A {}");
      Files.writeString(r.resolve("package-lock.json"), "{}");
      Files.writeString(r.resolve("openapi.yaml"), "openapi: 3");
      Files.write(r.resolve("logo.png"), new byte[] {1, 2});
      Files.write(r.resolve("latin1.txt"), new byte[] {(byte) 0xE9, (byte) 0xFF});
      Files.writeString(r.resolve("big.txt"), "x".repeat(AppGenerator.MAX_FILE_CHARS + 1));
      Files.writeString(r.resolve("untracked.txt"), "u");
      git.run(repo, "init", "--quiet", "-b", "main");
      git.run(
          repo,
          "add",
          "A.java",
          "package-lock.json",
          "openapi.yaml",
          "logo.png",
          "latin1.txt",
          "big.txt");
      git.run(repo, "commit", "--quiet", "-m", "x");
      Files.delete(r.resolve("A.java"));
      Files.writeString(r.resolve("B.ts"), "b");
      git.run(repo, "add", "B.ts");

      Map<String, String> files = generator(p -> "", p -> "").readFiles(repo);
      assertThat(files).containsOnlyKeys("B.ts");
    }

    @Test
    @DisplayName("writeFiles and delete stay inside the repo")
    void writeAndDelete() throws Exception {
      File repo = tmp.resolve("wd").toFile();
      Map<String, String> files = new LinkedHashMap<>();
      files.put("a/b.txt", "x");
      files.put("../escape.txt", "x");
      assertThat(AppGenerator.writeFiles(files, repo)).isEqualTo(1);
      assertThat(Files.readString(repo.toPath().resolve("a/b.txt"))).isEqualTo("x\n");
      assertThat(AppGenerator.delete(repo, "a/b.txt")).isTrue();
      assertThat(AppGenerator.delete(repo, "a/b.txt")).isFalse();
      assertThat(AppGenerator.delete(repo, "../escape.txt")).isFalse();
      assertThat(AppGenerator.delete(repo, "a")).isTrue();
    }

    @Test
    @DisplayName("writeFiles deletes a file whose content is null (a fix that moved it)")
    void writeFilesDeletesNull() throws Exception {
      File repo = tmp.resolve("wn").toFile();
      AppGenerator.writeFiles(Map.of("src/a.ts", "x"), repo);
      Map<String, String> moved = new LinkedHashMap<>();
      moved.put("src/a.ts", null);
      moved.put("src/a.tsx", "x");
      assertThat(AppGenerator.writeFiles(moved, repo)).isEqualTo(1);
      assertThat(repo.toPath().resolve("src/a.ts")).doesNotExist();
      assertThat(repo.toPath().resolve("src/a.tsx")).exists();
    }
  }

  // ── Build and repair ──────────────────────────────────────────────────────

  @Test
  void bootVersionAndLine() {
    assertThat(
            AppGenerator.bootVersion(
                Map.of("build.gradle.kts", "id(\"org.springframework.boot\") version \"4.2.0\""),
                "x"))
        .isEqualTo("4.2.0");
    assertThat(
            AppGenerator.bootVersion(
                Map.of("build.gradle", "id 'org.springframework.boot' version '3.5.16'"), "x"))
        .isEqualTo("3.5.16");
    assertThat(AppGenerator.bootVersion(Map.of(), "x")).isEqualTo("x");
    assertThat(AppGenerator.isBoot4("4.2.0")).isTrue();
    assertThat(AppGenerator.isBoot4("5.0.0")).isTrue();
    assertThat(AppGenerator.isBoot4("3.5.16")).isFalse();
    assertThat(AppGenerator.isBoot4(null)).isFalse();
    assertThat(AppGenerator.isBoot4("next")).isFalse();
  }
}

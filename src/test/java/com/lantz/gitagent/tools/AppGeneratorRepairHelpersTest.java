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

import static org.assertj.core.api.Assertions.assertThat;

import com.lantz.gitagent.GitFixture;
import com.lantz.gitagent.config.GitAgentProperties;
import com.lantz.gitagent.git.GitRunner;
import com.lantz.gitagent.tools.AppGenerator.BuildOutcome;
import com.lantz.gitagent.tools.AppGenerator.Spec;
import com.lantz.gitagent.tools.BuildVerifier.Result;
import com.lantz.gitagent.tools.BuildVerifier.Status;
import com.lantz.gitagent.tools.CreateAppTool.AppType;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** {@link AppGenerator}'s stack notes, templates, plans and prompts, with scripted models. */
@DisplayName("AppGenerator helpers")
class AppGeneratorRepairHelpersTest {

  @TempDir Path tmp;
  GitAgentProperties props;
  File repo;
  Map<String, String> files;
  final List<String> plannerPrompts = new CopyOnWriteArrayList<>();
  final List<String> coderPrompts = new CopyOnWriteArrayList<>();
  final List<String> repairPrompts = new CopyOnWriteArrayList<>();
  final List<String> commands = new CopyOnWriteArrayList<>();
  Function<File, Result> script = d -> new Result(Status.PASSED, "ok");

  private static final DomainModel TASKS = DomainModel.parse(DomainModelTest.TASKS);
  private static final String PKG = "com.example.shop";

  @BeforeEach
  void setUp() throws IOException {
    props = new GitAgentProperties();
    props.setWorkspace(tmp.resolve("ws").toString());
    props.getCreateApp().setExtraPath("");
    repo = tmp.resolve("app").toFile();
    Files.createDirectories(repo.toPath());
    files = new LinkedHashMap<>();
  }

  private AppGenerator generator(Function<String, String> planner, Function<String, String> coder) {
    BuildVerifier verifier =
        new BuildVerifier(props) {
          @Override
          public Result run(File dir, String command, Duration timeout, Map<String, String> env) {
            commands.add(command);
            return script.apply(dir);
          }
        };
    return new AppGenerator(
        new GitRunner(props),
        props,
        verifier,
        GitFixture.model(
            p -> {
              plannerPrompts.add(p);
              return planner.apply(p);
            }),
        GitFixture.model(
            p -> {
              coderPrompts.add(p);
              return coder.apply(p);
            }),
        GitFixture.model(
            p -> {
              repairPrompts.add(p);
              return coder.apply(p);
            }),
        GitFixture.model(p -> "escalation must not run"));
  }

  private AppGenerator generator() {
    return generator(p -> "", p -> "");
  }

  private static Spec spec(AppType type, DomainModel model, Map<String, String> core) {
    return new Spec("A shop", "shop-web", type, 8180, "", PKG, model, core);
  }

  // ── Stack notes ───────────────────────────────────────────────────────────

  @Test
  @DisplayName("techNotes: a frontend's own core is described; an empty or a backend's isn't")
  void techNotesCore() {
    AppGenerator g = generator();
    Map<String, String> core = Map.of("src/types.ts", "export interface Task { id: number }");
    String web = g.techNotes(AppType.REACT, 8180, PKG);
    assertThat(g.techNotes(spec(AppType.REACT, null, core)))
        .isEqualTo(web + "\n\n" + Workspace.notes(core, AppType.REACT));
    assertThat(g.techNotes(spec(AppType.REACT, null, Map.of()))).isEqualTo(web);
    assertThat(g.techNotes(spec(AppType.REACT, null, null))).isEqualTo(web);
    assertThat(g.techNotes(spec(AppType.BACKEND, null, core)))
        .isEqualTo(g.techNotes(AppType.BACKEND, 8180, PKG));
    assertThat(g.techNotes(spec(AppType.REACT_NATIVE, null, core)))
        .isEqualTo(
            g.techNotes(AppType.REACT_NATIVE, 8180, PKG)
                + "\n\n"
                + Workspace.notes(core, AppType.REACT_NATIVE));
  }

  @Test
  @DisplayName("techNotes: the LLM client's notes only for an app that has it")
  void techNotesLlmClient() {
    AppGenerator g = generator();
    String base = g.techNotes(AppType.BACKEND, 8180, PKG);
    Spec plain = new Spec("A shop", "shop-api", AppType.BACKEND, 8180, "", PKG, null, null, false);
    Spec llm = new Spec("A shop", "shop-api", AppType.BACKEND, 8180, "", PKG, null, null, true);
    assertThat(g.techNotes(plain)).isEqualTo(base);
    assertThat(g.techNotes(llm)).isEqualTo(base + " " + LlmClient.notes(PKG, "A shop"));
  }

  @Test
  @DisplayName("techNotes: an app with a domain model gets the CRUD templates' notes")
  void techNotesModel() {
    AppGenerator g = generator();
    Spec api = spec(AppType.BACKEND, TASKS, null);
    assertThat(g.techNotes(api))
        .isEqualTo(
            g.techNotes(AppType.BACKEND, 8180, PKG) + "\n\n" + CrudBackend.notes(TASKS, PKG));
    Spec web = spec(AppType.REACT, TASKS, null);
    assertThat(g.techNotes(web))
        .isEqualTo(
            g.techNotes(AppType.REACT, 8180, PKG)
                + "\n\n"
                + CrudWeb.notes(TASKS)
                + "\n\n"
                + Workspace.notes(g.coreFiles(web), AppType.REACT));
  }

  @Test
  @DisplayName("techNotes: the scaffold's notes follow the stack's, after one space")
  void techNotesScaffold() {
    AppGenerator g = generator();
    for (AppType type : AppType.values()) {
      assertThat(g.techNotes(type, 8180, PKG))
          .contains(". Already written for you (do not list or rewrite them): ");
    }
    // A backend without a package yet: its scaffold is checked against the empty package.
    Spec noPackage = new Spec("A shop", "shop-api", AppType.BACKEND, 8180, "", null);
    assertThat(g.scaffolded(noPackage, "build.gradle.kts")).isTrue();
    assertThat(g.scaffolded(noPackage, "src/x.txt")).isFalse();
  }

  // ── Templates ─────────────────────────────────────────────────────────────

  @Test
  @DisplayName("coreFiles: a frontend's own core, the templates' core, or none")
  void coreFiles() {
    AppGenerator g = generator();
    Map<String, String> core = Map.of("src/types.ts", "x");
    assertThat(g.coreFiles(spec(AppType.REACT, TASKS, core))).isSameAs(core);
    assertThat(g.coreFiles(spec(AppType.REACT, TASKS, null))).isNotEmpty();
    assertThat(g.coreFiles(spec(AppType.REACT_NATIVE, TASKS, null))).isNotEmpty();
    assertThat(g.coreFiles(spec(AppType.BACKEND, TASKS, null))).isEmpty();
    assertThat(g.coreFiles(spec(AppType.REACT, null, null))).isEmpty();
  }

  @Test
  @DisplayName("crudFiles: the backend's properties get the CRUD lines")
  void crudFilesProperties() {
    AppGenerator g = generator();
    Map<String, String> crud = g.crudFiles(spec(AppType.BACKEND, TASKS, null));
    assertThat(crud.get("src/main/resources/application.properties"))
        .endsWith(CrudBackend.PROPERTIES)
        .hasSizeGreaterThan(CrudBackend.PROPERTIES.length());
    assertThat(g.crudFiles(spec(AppType.BACKEND, null, null))).isEmpty();
  }

  @Test
  @DisplayName("scaffolded: the LLM client's files, and an Impl of a templated service")
  void scaffolded() {
    AppGenerator g = generator();
    String client = "src/main/java/com/example/shop/llm/ChatCompletionsClient.java";
    Spec llm = new Spec("A shop", "shop-api", AppType.BACKEND, 8180, "", PKG, null, null, true);
    Spec plain = new Spec("A shop", "shop-api", AppType.BACKEND, 8180, "", PKG, null, null, false);
    assertThat(g.scaffolded(llm, client)).isTrue();
    assertThat(g.scaffolded(plain, client)).isFalse();
    assertThat(g.scaffolded(llm, "src/main/java/com/example/shop/Other.java")).isFalse();
    Spec api = spec(AppType.BACKEND, TASKS, null);
    String service =
        g.crudFiles(api).keySet().stream()
            .filter(p -> p.endsWith("Service.java"))
            .findFirst()
            .orElseThrow();
    String impl =
        service.substring(0, service.lastIndexOf('/'))
            + "/impl/"
            + service.substring(service.lastIndexOf('/') + 1).replace(".java", "Impl.java");
    assertThat(g.scaffolded(api, impl)).isTrue();
    assertThat(g.scaffolded(spec(AppType.BACKEND, null, null), impl)).isFalse();
  }

  // ── Model-backed helpers ──────────────────────────────────────────────────

  @Test
  @DisplayName("domainModel: a usable first answer, or one usable retry")
  void domainModel() {
    DomainModel first = generator(p -> DomainModelTest.TASKS, p -> "").domainModel("tasks");
    assertThat(first).isNotNull();
    assertThat(first.summary()).isEqualTo(TASKS.summary());
    assertThat(plannerPrompts).hasSize(1);
    plannerPrompts.clear();
    DomainModel retried =
        generator(p -> p.contains("couldn't be used") ? DomainModelTest.TASKS : "no", p -> "")
            .domainModel("tasks");
    assertThat(retried).isNotNull();
    assertThat(plannerPrompts).hasSize(2);
  }

  @Test
  @DisplayName("writeCoreFile: the coder's file, cleaned")
  void writeCoreFile() {
    String out =
        generator(p -> "", p -> "```ts\nexport const a = 1;\n```")
            .writeCoreFile(
                new Spec("Core", "core", AppType.REACT, 0, "", null),
                "plan",
                Map.of("src/b.ts", "export const b = 2;"),
                "src/a.ts",
                "write a",
                null);
    assertThat(out).isEqualTo("export const a = 1;");
  }

  @Test
  @DisplayName("a blank contract adds no contract block to a file prompt")
  void blankContract() {
    AppGenerator g = generator(p -> "", p -> "export const a = 1;");
    g.writeFile(
        new Spec("A shop", "shop-web", AppType.REACT, 8180, "  \n", null),
        "plan",
        files,
        "src/a.ts",
        "write a",
        null);
    assertThat(coderPrompts.get(0)).doesNotContain("API contract (");
    g.writeFile(
        new Spec("A shop", "shop-web", AppType.REACT, 8180, "openapi: 3\n", null),
        "plan",
        files,
        "src/a.ts",
        "write a",
        null);
    assertThat(coderPrompts.get(1)).contains("API contract (" + AppGenerator.CONTRACT_FILE);
  }

  @Test
  @DisplayName("updateContract: UNCHANGED takes one call")
  void unchangedContractOneCall() {
    String current = "openapi: 3\npaths:\n  /a: {}\n";
    assertThat(generator(p -> "UNCHANGED", p -> "").updateContract("d", "c", current))
        .isEqualTo(current);
    assertThat(plannerPrompts).hasSize(1);
  }

  @Test
  @DisplayName("suggestName: the first non-blank line of the answer")
  void suggestNameSkipsBlankLines() {
    assertThat(
            generator(p -> "\n  \nteam-tracker\nother", p -> "").suggestName("A thing for teams"))
        .isEqualTo("team-tracker");
  }

  // ── Plans ─────────────────────────────────────────────────────────────────

  @Test
  @DisplayName("parsePlanPaths: files only, once each; known bare names count")
  void parsePlanPaths() {
    String plan =
        "1. src/a.ts — x\n"
            + "2. Dockerfile — image\n"
            + "3. src/ — a folder\n"
            + "4. README — no extension\n"
            + "5. src/a.ts — again\n"
            + "6. Makefile — make\n"
            + "7. build.gradle.kts — build\n"
            + "not a plan line\n";
    assertThat(AppGenerator.parsePlanPaths(plan))
        .containsExactly("src/a.ts", "Dockerfile", "Makefile", "build.gradle.kts");
    assertThat(
            AppGenerator.parsePlanPaths(
                "1. shop-api/src/a.ts — x\n2. frontend/src/b.ts — y", "shop-api"))
        .containsExactly("src/a.ts");
  }

  @Test
  @DisplayName("outline: only mapping and stereotype annotations are declarations")
  void outlineAnnotations() {
    String java =
        "@Service\npublic class A {\n  @Override\n  @GetMapping(\"/a\")\n  public String a() {\n"
            + "  }\n}\n";
    assertThat(AppGenerator.outline("src/A.java", java))
        .isEqualTo("@Service\npublic class A\n@GetMapping(\"/a\")\npublic String a()");
  }

  // ── checkLayer guards ─────────────────────────────────────────────────────

  @Test
  @DisplayName("checkLayer: off, builds off, or an empty layer → no compile")
  void checkLayerGuards() {
    AppGenerator g = generator();
    Spec web = new Spec("A shop", "shop-web", AppType.REACT, 8180, "", null);
    List<String> layer = List.of("src/a.ts");
    props.getCreateApp().setLayerChecks(false);
    assertThat(g.checkLayer(web, "plan", repo, files, layer, Set.of()).notes()).isEmpty();
    props.getCreateApp().setLayerChecks(true);
    props.getCreateApp().setBuildEnabled(false);
    assertThat(g.checkLayer(web, "plan", repo, files, layer, Set.of()).notes()).isEmpty();
    props.getCreateApp().setBuildEnabled(true);
    assertThat(g.checkLayer(web, "plan", repo, files, List.of(), Set.of()).notes()).isEmpty();
    assertThat(commands).isEmpty();
    g.checkLayer(web, "plan", repo, files, layer, Set.of());
    assertThat(commands).hasSize(1);
  }

  // ── Repair rounds ─────────────────────────────────────────────────────────

  private void put(String path, String content) {
    files.put(path, content);
    AppGenerator.writeFiles(Map.of(path, content), repo);
  }

  private static String read(File dir, String path) {
    try {
      Path p = dir.toPath().resolve(path);
      return Files.isRegularFile(p) ? Files.readString(p) : "";
    } catch (IOException e) {
      throw new java.io.UncheckedIOException(e);
    }
  }

  @Test
  @DisplayName("a test file the planner names in a code round gets the build's fix, not a test's")
  void testFileInACodeRound() {
    put("src/a.ts", "x");
    put("src/a.test.ts", "it('a', () => {});");
    props.getCreateApp().setRepairRounds(1);
    script = d -> new Result(Status.FAILED, "src/a.ts(1,1): error TS2304: bad");
    generator(p -> "1. src/a.test.ts — fix the test", p -> "")
        .buildAndRepair(
            new Spec("A shop", "shop-web", AppType.REACT, 8180, "", null), "plan", repo, files);
    assertThat(repairPrompts.get(0))
        .contains("Fix for this file: 1. src/a.test.ts — fix the test")
        .contains("Write the complete corrected content of: src/a.test.ts");
  }

  private static final String OPTIONAL_BUILD =
      "dependencies {\n"
          + "    // git-agent:optional start — just in case\n"
          + "    implementation(\"org.springframework.boot:spring-boot-starter-mail\")\n"
          + "    // git-agent:optional end\n"
          + "}\n";

  @Test
  @DisplayName("a failing backend keeps its optional dependencies untried")
  void failingBackendNotPruned() {
    put("build.gradle.kts", OPTIONAL_BUILD);
    props.getCreateApp().setRepairRounds(0);
    script = d -> new Result(Status.FAILED, "boom");
    BuildOutcome out =
        generator()
            .buildAndRepair(
                new Spec("A shop", "shop-api", AppType.BACKEND, 8180, "", PKG),
                "plan",
                repo,
                files);
    assertThat(out.dependencies()).isEmpty();
    assertThat(commands).hasSize(1);
  }

  @Test
  @DisplayName("a passing build's output naming a test is no reason to drop it")
  void passingOutputDropsNothing() {
    String test = "src/a.test.ts";
    put("src/a.ts", "x");
    put(test, "it('a', () => {});");
    props.getCreateApp().setRepairRounds(1);
    script =
        d ->
            read(d, "src/a.ts").contains("fixed")
                ? new Result(Status.PASSED, test + "(1,1): error TS0: only logged")
                : new Result(Status.FAILED, "src/a.ts(1,1): error TS2304: bad");
    BuildOutcome out =
        generator(p -> "1. src/a.ts — fix", p -> "const fixed = 1;")
            .buildAndRepair(
                new Spec("A shop", "shop-web", AppType.REACT, 8180, "", null), "plan", repo, files);
    assertThat(out.result().status()).isEqualTo(Status.PASSED);
    assertThat(files).containsKey(test);
    assertThat(out.touched()).containsExactly("src/a.ts");
  }

  @Test
  @DisplayName("outline: every kind of Java declaration line is kept, other lines aren't")
  void outlineJavaKinds() {
    String java =
        "package a;\nimport b.C;\nenum E {\nrecord R(int x) {\ninterface I {\nclass K {\n"
            + "protected int p;\nprivate int q;\nint plain;\nrequestMapping(x);\n";
    assertThat(AppGenerator.outline("src/A.java", java))
        .isEqualTo(
            "package a;\nenum E\nrecord R(int x)\ninterface I\nclass K\nprotected int p;\n"
                + "private int q;");
  }
}

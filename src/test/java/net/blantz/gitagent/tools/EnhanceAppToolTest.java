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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;

import dev.langchain4j.model.ollama.OllamaChatModel;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import net.blantz.gitagent.GitFixture;
import net.blantz.gitagent.config.GitAgentProperties;
import net.blantz.gitagent.git.GitRunner;
import net.blantz.gitagent.tools.CreateAppTool.AppType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

@DisplayName("EnhanceAppTool")
class EnhanceAppToolTest {

  private static final String CONTRACT = "openapi: 3.0.3\npaths:\n  /api/items: {}\n";

  @TempDir Path tmp;
  GitAgentProperties props;
  GitRunner git;
  final List<String> plannerPrompts = new CopyOnWriteArrayList<>();
  final List<String> coderPrompts = new CopyOnWriteArrayList<>();

  @BeforeEach
  void setUp() {
    props = new GitAgentProperties();
    props.setWorkspace(tmp.resolve("ws").toString());
    props.getCreateApp().setBuildEnabled(false);
    git = new GitRunner(props);
  }

  private EnhanceAppTool tool(Function<String, String> planner, Function<String, String> coder) {
    OllamaChatModel plannerModel =
        GitFixture.model(
            p -> {
              plannerPrompts.add(p);
              return planner.apply(p);
            });
    OllamaChatModel coderModel =
        GitFixture.model(
            p -> {
              coderPrompts.add(p);
              return coder.apply(p);
            });
    AppGenerator generator =
        new AppGenerator(git, props, new BuildVerifier(props), plannerModel, coderModel);
    return new EnhanceAppTool(git, props, generator, plannerModel);
  }

  /** A scaffolded repo under new/ with the given files, committed as create_app would. */
  private File app(String name, Map<String, String> files, String subject) throws Exception {
    File repo = tmp.resolve("ws/new").resolve(name).toFile();
    assertThat(repo.mkdirs()).isTrue();
    for (Map.Entry<String, String> f : files.entrySet()) {
      Path p = repo.toPath().resolve(f.getKey());
      Files.createDirectories(p.getParent());
      Files.writeString(p, f.getValue());
    }
    git.run(repo, "init", "--quiet", "-b", "main");
    git.run(repo, "add", ".");
    git.run(repo, "commit", "--quiet", "-m", subject);
    return repo;
  }

  private static String scaffold(String description) {
    return "chore: initial scaffold — " + description + " [git-agent]";
  }

  @Test
  @DisplayName("one repo: planned writes and deletes, committed on its branch, undo command given")
  void oneRepo() throws Exception {
    File repo =
        app(
            "shop-api",
            Map.of(
                "src/main/java/A.java", "public class A {}\n",
                "old.txt", "old\n",
                "src/main/resources/application.properties", "server.port=9100\n"),
            scaffold("A shop"));
    String head = git.run(repo, "rev-parse", "--short", "HEAD").strip();
    EnhanceAppTool t =
        tool(
            p ->
                "1. src/main/java/A.java — add a method\n2. src/main/java/B.java — new\n"
                    + "3. DELETE old.txt — unused\n4. DELETE missing.txt — gone",
            p ->
                p.contains("of: src/main/java/A.java")
                    ? "public class A { void m() {} }"
                    : "class B {}");

    String report = t.enhanceApp(" shop-api ", "add method m");

    assertThat(Files.readString(repo.toPath().resolve("src/main/java/A.java")))
        .isEqualTo("public class A { void m() {} }\n");
    assertThat(new File(repo, "src/main/java/B.java")).isFile();
    assertThat(new File(repo, "old.txt")).doesNotExist();
    assertThat(git.run(repo, "log", "--format=%s", "-1"))
        .isEqualTo("feat: add method m [git-agent]\n");
    assertThat(git.run(repo, "status", "--porcelain")).isEmpty();
    assertThat(plannerPrompts.get(0))
        .contains("App description: A shop")
        .contains("Change requested: add method m")
        .contains("server.port=9100")
        .contains("--- src/main/java/A.java")
        .doesNotContain("API contract (");
    assertThat(coderPrompts.get(0))
        .contains("Current content of src/main/java/A.java")
        .contains("Write the complete new content of: src/main/java/A.java");
    assertThat(coderPrompts.get(1))
        .contains("Write the complete content of the new file: src/main/java/B.java");
    assertThat(report)
        .startsWith("# App enhanced: shop-api")
        .contains("## shop-api (Spring Boot")
        .contains("**Written:** `src/main/java/A.java` `src/main/java/B.java` `DELETE old.txt` ")
        .doesNotContain("DELETE missing.txt`")
        .contains("**Build check:** skipped")
        .contains("git reset --hard " + head + "   # undo")
        .doesNotContain("API contract");
    // An app from before git-agent wrote docs gets them with its first change.
    assertThat(Files.readString(repo.toPath().resolve("README.md"))).startsWith("# shop-api");
    assertThat(git.run(repo, "show", "--stat", "--format=", "HEAD")).contains("CLAUDE.md");
  }

  @Test
  @DisplayName("a base name changes every repo of the set; an updated contract goes to each")
  void setWithContract() throws Exception {
    File api =
        app(
            "shop-api",
            Map.of("openapi.yaml", CONTRACT, "A.java", "class A {}"),
            scaffold("A shop"));
    File web =
        app("shop-web", Map.of("openapi.yaml", CONTRACT, "a.ts", "export const a = 1;"), "init");
    String updated = "openapi: 3.0.3\npaths:\n  /api/items: {}\n  /api/search: {}\n";
    EnhanceAppTool t =
        tool(
            p -> {
              if (p.startsWith("You maintain the OpenAPI contract")) {
                return updated;
              }
              return p.contains("Repo name: shop-api") ? "1. A.java — search" : "1. a.ts — search";
            },
            p -> p.contains("of: A.java") ? "class A { void search() {} }" : "export const a = 2;");

    String report = t.enhanceApp("shop", "add search");

    for (File repo : List.of(api, web)) {
      assertThat(Files.readString(repo.toPath().resolve("openapi.yaml"))).isEqualTo(updated);
      assertThat(git.run(repo, "status", "--porcelain")).isEmpty();
    }
    assertThat(report)
        .contains("**API contract:** updated in each repo")
        .contains("## shop-api (Spring Boot")
        .contains("## shop-web (React");
    assertThat(report.indexOf("## shop-api")).isLessThan(report.indexOf("## shop-web"));
    assertThat(coderPrompts).allSatisfy(p -> assertThat(p).contains("/api/search"));
    assertThat(plannerPrompts)
        .filteredOn(p -> p.contains("Repo name: shop-"))
        .hasSize(2)
        .allSatisfy(p -> assertThat(p).contains("API contract (openapi.yaml):\n" + updated));
    // The docs' generated blocks follow the change; the web app's names its API.
    assertThat(Files.readString(web.toPath().resolve("README.md")))
        .contains("Start shop-api first");
    assertThat(Files.readString(api.toPath().resolve("README.md"))).contains("shop-web");
  }

  @Test
  @DisplayName("enhanceRepos: given folders anywhere, the API first, as one app")
  void givenRepos() throws Exception {
    File web =
        app("x-app", Map.of("openapi.yaml", CONTRACT, "a.ts", "export const a = 1;"), "init");
    // Published through a pull request before git-agent#11: an empty "Start" commit comes first.
    File api =
        app(
            "x-app-api",
            Map.of("openapi.yaml", CONTRACT, "A.java", "class A {}"),
            "Start x-app-api (git-agent create_app, apps/app-requests#1)");
    git.run(api, "commit", "--quiet", "--allow-empty", "-m", scaffold("X"));
    EnhanceAppTool t =
        tool(
            p ->
                p.startsWith("You maintain the OpenAPI contract")
                    ? "UNCHANGED"
                    : p.contains("Repo name: x-app-api") ? "1. A.java — m" : "1. a.ts — m",
            p -> p.contains("of: A.java") ? "class A { void m() {} }" : "export const a = 2;");

    String report = t.enhanceRepos("x-app", List.of(web, api), "add m");

    assertThat(report).startsWith("# App enhanced: x-app");
    assertThat(plannerPrompts).anySatisfy(p -> assertThat(p).contains("App description: X\n"));
    assertThat(report.indexOf("## x-app-api")).isLessThan(report.indexOf("## x-app ("));
    assertThat(git.run(web, "log", "--format=%s", "-1")).isEqualTo("feat: add m [git-agent]\n");
    assertThatThrownBy(() -> t.enhanceRepos("x", List.of(web), " "))
        .hasMessage("description is required");
    assertThatThrownBy(() -> t.enhanceRepos("x", List.of(web), null))
        .hasMessage("description is required");
  }

  @Test
  @DisplayName("unchanged contract, nothing planned, nothing changed")
  void nothingToDo() throws Exception {
    app("shop-api", Map.of("openapi.yaml", CONTRACT, "A.java", "class A {}\n"), scaffold("A shop"));
    String report =
        tool(p -> p.startsWith("You maintain") ? "UNCHANGED" : "no list", p -> "")
            .enhanceApp("shop", "x");
    assertThat(report)
        .contains("**API contract:** unchanged")
        .contains("No changes planned for this repo.");

    String same =
        tool(
                p -> p.startsWith("You maintain") ? "UNCHANGED" : "1. A.java — same",
                p -> "class A {}")
            .enhanceApp("shop-api", "x");
    assertThat(same).contains("left every file as it was; nothing committed");
  }

  @Test
  @DisplayName("a build that still fails is committed tagged [does-not-compile]")
  void failedBuild() throws Exception {
    props.getCreateApp().setBuildEnabled(true);
    props.getCreateApp().setRepairRounds(0);
    props.getCreateApp().setWebBuildCommand("echo nope; exit 1");
    File repo =
        app(
            "ui",
            Map.of("package.json", "{}", "vite.config.ts", "target: 'http://localhost:9200'"),
            "first");
    String report =
        tool(p -> "1. src/a.ts — add", p -> "export const a = 1;").enhanceApp("ui", "add a");
    assertThat(git.run(repo, "log", "--format=%s", "-1"))
        .isEqualTo("feat: add a [git-agent] [does-not-compile]\n");
    assertThat(report).contains("## ui (React").contains("### Build output").contains("nope");
    assertThat(plannerPrompts.get(0))
        .contains("App description: the application in repo ui")
        .contains("http://localhost:9200");
  }

  private static final String BOOT3_BUILD =
      "plugins {\n    id(\"org.springframework.boot\") version \"3.5.16\"\n}\n"
          + "dependencies {\n"
          + "    implementation(\"org.springframework.boot:spring-boot-starter-web\")\n"
          + "    testImplementation(\"org.springframework.boot:spring-boot-starter-test\")\n}\n";

  private File boot3App() throws Exception {
    return app(
        "farm-api",
        Map.of(
            "build.gradle.kts",
            BOOT3_BUILD,
            "src/test/java/p/ATest.java",
            "import org.springframework.boot.test.mock.mockito.MockBean;\n"
                + "class ATest { @MockBean S s; }\n"),
        scaffold("A farm"));
  }

  @Test
  @DisplayName("a Boot 3 backend moves to Boot 4 in its own commit before the change")
  void bootMigration() throws Exception {
    props.getCreateApp().setBuildEnabled(true);
    props.getCreateApp().setRepairRounds(0);
    props.getCreateApp().setBackendBuildCommand("true");
    File repo = boot3App();

    String report =
        tool(p -> "1. src/main/java/p/B.java — new", p -> "class B {}").enhanceApp("farm-api", "b");

    assertThat(git.run(repo, "log", "--format=%s", "-2"))
        .isEqualTo("feat: b [git-agent]\nbuild: Spring Boot 3.5.16 → 4.2.0 [git-agent]\n");
    assertThat(Files.readString(repo.toPath().resolve("build.gradle.kts")))
        .contains("version \"4.2.0\"")
        .contains("spring-boot-starter-webmvc-test");
    assertThat(Files.readString(repo.toPath().resolve("src/test/java/p/ATest.java")))
        .contains("@MockitoBean");
    assertThat(report)
        .contains("**Spring Boot:** moved from 3.5.16 to 4.2.0 in `")
        .contains("` (2 files; ");
    assertThat(plannerPrompts.get(0)).contains("Spring Boot 4.2.0").contains("not 3");
  }

  @Test
  @DisplayName("the build that checks the Boot 4 move is given the migrated files")
  void bootMigrationBuildSeesTheMigratedFiles() throws Exception {
    props.getCreateApp().setBuildEnabled(true);
    props.getCreateApp().setRepairRounds(0);
    props.getCreateApp().setBackendBuildCommand("true");
    boot3App();
    OllamaChatModel model = GitFixture.model(p -> "none");
    AppGenerator generator =
        spy(new AppGenerator(git, props, new BuildVerifier(props), model, model));

    new EnhanceAppTool(git, props, generator, model).enhanceApp("farm-api", "b");

    verify(generator)
        .buildWithoutModel(
            any(),
            any(File.class),
            argThat(files -> files.get("build.gradle.kts").contains("version \"4.2.0\"")));
  }

  /** A contract followed by this many blank lines: the same contract once stripped. */
  private static final int PADDING = 35_000;

  private static String filler(String name) {
    StringBuilder sb = new StringBuilder();
    for (int i = 0; i < 1000; i++) {
      sb.append("// ").append(name).append(" line ").append(i).append('\n');
    }
    return sb.toString();
  }

  @Test
  @DisplayName("a contract the model rewrites only in its blank lines is still the one in the repo")
  void aContractChangedOnlyInWhitespaceIsTheOneInTheRepo() throws Exception {
    File repo =
        app(
            "pad-api",
            Map.of(
                "openapi.yaml", CONTRACT + "\n".repeat(PADDING),
                "src/main/java/p/A.java", "class A {}\n",
                "src/main/java/p/Other.java", filler("other") + "class Other {}\n"),
            scaffold("A pad"));

    String report =
        tool(
                p ->
                    p.startsWith("You maintain the OpenAPI contract")
                        ? CONTRACT
                        : "1. src/main/java/p/A.java — change",
                p -> "class A { int v; }")
            .enhanceApp("pad-api", "add v");

    assertThat(report).contains("**API contract:** unchanged");
    // The contract in the repo still takes up its room in the prompt, so the other file is left
    // out of it.
    assertThat(coderPrompts)
        .isNotEmpty()
        .noneMatch(p -> p.contains("// other line 500"))
        .allMatch(p -> p.contains("src/main/java/p/Other.java"));
    assertThat(Files.readString(repo.toPath().resolve("openapi.yaml")))
        .isEqualTo(CONTRACT + "\n".repeat(PADDING));
  }

  @Test
  @DisplayName("a workspace's core is changed with the contract of the repo, not the model's copy")
  void theCoreIsChangedWithTheContractInTheRepo() throws Exception {
    app(
        "padw-app",
        Map.of(
            "apps/web/package.json", "{}",
            "apps/web/openapi.yaml", CONTRACT + "\n".repeat(PADDING),
            "apps/web/src/a.ts", "export const a = 1;\n",
            "packages/core/src/types.ts", "export interface Item { id: number }\n",
            "packages/core/src/labels.ts", filler("other") + "export const o = 1;\n"),
        scaffold("A pad"));

    tool(
            p -> {
              if (p.startsWith("You maintain the OpenAPI contract")) {
                return CONTRACT;
              }
              return p.contains("share one TypeScript package")
                  ? "1. packages/core/src/types.ts — add rating"
                  : "none";
            },
            p -> "export interface Item { id: number; rating?: number }")
        .enhanceApp("padw", "add a rating");

    assertThat(coderPrompts)
        .isNotEmpty()
        .noneMatch(p -> p.contains("// other line 500"))
        .allMatch(p -> p.contains("src/labels.ts"));
  }

  @Test
  @DisplayName("a Boot 4 move of the build file alone is one file")
  void bootMigrationOneFile() throws Exception {
    props.getCreateApp().setBuildEnabled(true);
    props.getCreateApp().setRepairRounds(0);
    props.getCreateApp().setBackendBuildCommand("true");
    app("barn-api", Map.of("build.gradle.kts", BOOT3_BUILD), scaffold("A barn"));
    String report = tool(p -> "none", p -> "").enhanceApp("barn-api", "b");
    assertThat(report).contains("` (1 file; ");
  }

  @Test
  @DisplayName("repoRoot: a workspace's app folder belongs to the repo around it")
  void repoRoot() {
    assertThat(EnhanceAppTool.repoRoot(new File("/w/shop/apps/web")))
        .isEqualTo(new File("/w/shop"));
    assertThat(EnhanceAppTool.repoRoot(new File("/w/shop/lib/web")))
        .isEqualTo(new File("/w/shop/lib/web"));
    assertThat(EnhanceAppTool.repoRoot(new File("apps/web"))).isEqualTo(new File("apps/web"));
    assertThat(EnhanceAppTool.repoRoot(new File("web"))).isEqualTo(new File("web"));
  }

  @Test
  @DisplayName("a Boot 4 move that doesn't build is undone and the app enhanced on Boot 3")
  void bootMigrationThatFails() throws Exception {
    props.getCreateApp().setBuildEnabled(true);
    props.getCreateApp().setRepairRounds(0);
    props.getCreateApp().setBackendBuildCommand("echo broken; exit 1");
    File repo = boot3App();

    String report =
        tool(p -> "1. src/main/java/p/B.java — new", p -> "class B {}").enhanceApp("farm-api", "b");

    assertThat(git.run(repo, "log", "--format=%s"))
        .doesNotContain("Spring Boot 3.5.16 →")
        .startsWith("feat: b [git-agent] [does-not-compile]");
    assertThat(Files.readString(repo.toPath().resolve("build.gradle.kts"))).isEqualTo(BOOT3_BUILD);
    assertThat(report).contains("**Spring Boot:** stays on 3.5.16: the move to 4.2.0");
    assertThat(plannerPrompts.get(0)).contains("Spring Boot 3.5.16").doesNotContain("not 3:");
  }

  @Test
  @DisplayName("refusals: bad name, no description, unknown app, empty folder, dirty, not git")
  void refusals() throws Exception {
    EnhanceAppTool t = tool(p -> "", p -> "");
    assertThatThrownBy(() -> t.enhanceApp("../x", "d")).hasMessageContaining("Invalid name");
    assertThatThrownBy(() -> t.enhanceApp(null, "d")).hasMessageContaining("Invalid name");
    assertThatThrownBy(() -> t.enhanceApp("a", " ")).hasMessage("description is required");
    assertThatThrownBy(() -> t.enhanceApp("a", null)).hasMessage("description is required");
    assertThatThrownBy(() -> t.enhanceApp("nope", "d")).hasMessageContaining("(it is empty)");

    File dirty = app("dirty", Map.of("a.txt", "a"), "x");
    Files.writeString(dirty.toPath().resolve("a.txt"), "changed");
    assertThatThrownBy(() -> t.enhanceApp("dirty", "d"))
        .hasMessageContaining("uncommitted changes");
    assertThatThrownBy(() -> t.enhanceApp("nope", "d")).hasMessageContaining("there are: dirty");

    assertThat(tmp.resolve("ws/new/plain").toFile().mkdirs()).isTrue();
    assertThatThrownBy(() -> t.enhanceApp("plain", "d"))
        .hasMessageContaining("is not a git repository");
  }

  @Test
  @DisplayName("appFolders: a workspace's apps with a package.json, sorted; anything else as is")
  void appFoldersEdges() throws Exception {
    File ws = tmp.resolve("w").toFile();
    for (String app : List.of("zeta", "alpha")) {
      Files.createDirectories(ws.toPath().resolve("apps/" + app));
      Files.writeString(ws.toPath().resolve("apps/" + app + "/package.json"), "{}");
    }
    Files.createDirectories(ws.toPath().resolve("apps/docs"));
    Files.createDirectories(ws.toPath().resolve("packages/core"));
    assertThat(EnhanceAppTool.appFolders(List.of(ws)))
        .containsExactly(new File(ws, "apps/alpha"), new File(ws, "apps/zeta"));
    // No core: not a workspace.
    File noCore = tmp.resolve("n").toFile();
    Files.createDirectories(noCore.toPath().resolve("apps/web"));
    Files.writeString(noCore.toPath().resolve("apps/web/package.json"), "{}");
    assertThat(EnhanceAppTool.appFolders(List.of(noCore))).containsExactly(noCore);
    // A core but no app folder with a package.json.
    File noApps = tmp.resolve("e").toFile();
    Files.createDirectories(noApps.toPath().resolve("packages/core"));
    Files.createDirectories(noApps.toPath().resolve("apps/docs"));
    assertThat(EnhanceAppTool.appFolders(List.of(noApps))).containsExactly(noApps);
    File noAppsDir = tmp.resolve("f").toFile();
    Files.createDirectories(noAppsDir.toPath().resolve("packages/core"));
    assertThat(EnhanceAppTool.appFolders(List.of(noAppsDir))).containsExactly(noAppsDir);
  }

  @Test
  @DisplayName("enhanceRepos: the API first, whatever order the repos come in")
  void enhanceReposApiFirst() throws Exception {
    File web = app("shop-web", Map.of("package.json", "{}"), scaffold("A shop"));
    File api = app("shop-api", Map.of("A.java", "class A {}\n"), scaffold("A shop"));
    String report = tool(p -> "none", p -> "").enhanceRepos("shop", List.of(web, api), "x");
    assertThat(report.indexOf("## shop-api"))
        .isPositive()
        .isLessThan(report.indexOf("## shop-web"));
    assertThatThrownBy(() -> tool(p -> "", p -> "").enhanceRepos("shop", List.of(api), " "))
        .hasMessage("description is required");
  }

  @Test
  @DisplayName("an unknown app lists the apps there are, sorted")
  void unknownAppListsSorted() throws Exception {
    assertThat(tmp.resolve("ws/new/zz").toFile().mkdirs()).isTrue();
    assertThat(tmp.resolve("ws/new/aa").toFile().mkdirs()).isTrue();
    assertThat(tmp.resolve("ws/new/mm").toFile().mkdirs()).isTrue();
    assertThatThrownBy(() -> tool(p -> "", p -> "").enhanceApp("nope", "d"))
        .hasMessageEndingWith(" — there are: aa, mm, zz");
  }

  @Test
  @DisplayName("javaPackage from the application class, else from the repo name")
  void javaPackage() {
    assertThat(
            EnhanceAppTool.javaPackage(
                "shop-api",
                Map.of("README.md", "", "src/main/java/org/acme/shop/ShopApplication.java", "")))
        .isEqualTo("org.acme.shop");
    assertThat(EnhanceAppTool.javaPackage("shop-api", Map.of("src/main/java/x/A.java", "")))
        .isEqualTo("com.example.shop");
  }

  @Test
  @DisplayName("type from the suffix, else the build files")
  void type() {
    File plain = new File("x");
    assertThat(EnhanceAppTool.type(new File("a-mobile"), Map.of())).isEqualTo(AppType.REACT_NATIVE);
    assertThat(EnhanceAppTool.type(plain, Map.of("build.gradle", ""))).isEqualTo(AppType.BACKEND);
    assertThat(EnhanceAppTool.type(plain, Map.of("build.gradle.kts", "")))
        .isEqualTo(AppType.BACKEND);
    assertThat(EnhanceAppTool.type(plain, Map.of("package.json", "{\"expo\": \"1\"}")))
        .isEqualTo(AppType.REACT_NATIVE);
    assertThat(EnhanceAppTool.type(plain, Map.of("package.json", "{}"))).isEqualTo(AppType.REACT);
    assertThat(EnhanceAppTool.type(plain, Map.of())).isEqualTo(AppType.REACT);
  }

  @Test
  @DisplayName("a workspace (git-agent#5): each app folder is enhanced, named after the repo")
  void workspaceAppFolders() throws Exception {
    app("shop-api", Map.of("A.java", "class A {}\n"), scaffold("A shop"));
    File ws =
        app(
            "shop-app",
            Map.of(
                "package.json", "{\"workspaces\": [\"packages/*\", \"apps/*\"]}",
                "packages/core/src/types.ts", "export interface Item { id: number }\n",
                "apps/web/package.json", "{}",
                "apps/web/src/a.ts", "export const a = 1;\n",
                "apps/mobile/package.json", "{\"expo\": \"1\"}",
                "apps/mobile/app/index.tsx", "export default 1;\n"),
            scaffold("A shop"));
    EnhanceAppTool t =
        tool(
            p ->
                p.contains("Repo name: shop-app") && p.contains("--- src/a.ts")
                    ? "1. src/a.ts — b"
                    : "none",
            p -> "export const a = 2;");

    String report = t.enhanceApp("shop", "change a");

    assertThat(Files.readString(ws.toPath().resolve("apps/web/src/a.ts")))
        .isEqualTo("export const a = 2;\n");
    assertThat(report.indexOf("## shop-api"))
        .isLessThan(report.indexOf("## shop-app (React (Vite"));
    assertThat(report).contains("## shop-app (React Native");
    assertThat(git.run(ws, "status", "--porcelain")).isEmpty();
    assertThat(EnhanceAppTool.appFolders(List.of(new File(ws, "apps/web"))))
        .containsExactly(new File(ws, "apps/web"));
    assertThat(EnhanceAppTool.repoName(new File(ws, "apps/mobile"))).isEqualTo("shop-app");
    assertThat(EnhanceAppTool.repoName(ws)).isEqualTo("shop-app");
    assertThat(EnhanceAppTool.type(new File(ws, "apps/mobile"), Map.of()))
        .isEqualTo(AppType.REACT_NATIVE);
    assertThat(EnhanceAppTool.type(new File(ws, "apps/web"), Map.of())).isEqualTo(AppType.REACT);
  }

  @Test
  @DisplayName("a workspace's shared core gets the change first, once, and its apps see it")
  void workspaceCoreChangedFirst() throws Exception {
    File ws =
        app(
            "shop-app",
            Map.of(
                "package.json", "{\"workspaces\": [\"packages/*\", \"apps/*\"]}",
                "packages/core/src/types.ts", "export interface Item { id: number }\n",
                "packages/core/src/labels.ts", "export const LABELS = { id: 'Id' };\n",
                "packages/core/package.json", "{}",
                "apps/web/package.json", "{}",
                "apps/web/src/a.ts", "export const a = 1;\n",
                "apps/mobile/package.json", "{\"expo\": \"1\"}",
                "apps/mobile/app/index.tsx", "export default 1;\n"),
            scaffold("A shop"));
    EnhanceAppTool t =
        tool(
            p -> {
              if (p.contains("share one TypeScript package")) {
                return "1. packages/core/src/types.ts — add rating\n"
                    + "2. src/pages/ItemPage.tsx — not the core's\n"
                    + "3. DELETE src/labels.ts — no";
              }
              return p.contains("Repo name: shop-app") && p.contains("--- src/a.ts")
                  ? "1. src/a.ts — show the rating"
                  : "none";
            },
            p ->
                p.contains("src/types.ts")
                    ? "export interface Item { id: number; rating?: number }"
                    : "export const a = 2;");

    String report = t.enhanceRepos("shop", List.of(ws), "add a rating");

    assertThat(Files.readString(ws.toPath().resolve("packages/core/src/types.ts")))
        .isEqualTo("export interface Item { id: number; rating?: number }\n");
    assertThat(Files.readString(ws.toPath().resolve("packages/core/src/labels.ts")))
        .isEqualTo("export const LABELS = { id: 'Id' };\n");
    assertThat(plannerPrompts.stream().filter(p -> p.contains("share one TypeScript package")))
        .hasSize(1);
    assertThat(plannerPrompts)
        .anyMatch(
            p ->
                p.contains("--- src/a.ts")
                    && p.contains("@app/core/types")
                    && p.contains("rating"));
    assertThat(coderPrompts).anyMatch(p -> p.contains("@app/core/types") && p.contains("rating"));
    assertThat(report)
        .contains("## shop-app: shared core (`packages/core`)")
        .contains("**Written:** `src/types.ts`");
    assertThat(report.indexOf("shared core")).isLessThan(report.indexOf("## shop-app (React"));
    assertThat(git.run(ws, "status", "--porcelain")).isEmpty();
    assertThat(git.run(ws, "show", "--stat", "HEAD")).contains("packages/core/src/types.ts");
  }

  @Test
  @DisplayName(
      "a core that needs nothing is left alone, and a workspace with no core files skips it")
  void workspaceCoreUnchanged() throws Exception {
    File ws =
        app(
            "shop-app",
            Map.of(
                "packages/core/src/types.ts", "export interface Item { id: number }\n",
                "apps/web/package.json", "{}",
                "apps/web/src/a.ts", "export const a = 1;\n"),
            scaffold("A shop"));
    EnhanceAppTool t = tool(p -> "NONE", p -> "x");
    String report = t.enhanceRepos("shop", List.of(ws), "nothing");
    assertThat(report).contains("No changes planned for the core.");
    assertThat(git.run(ws, "status", "--porcelain")).isEmpty();

    File bare = tmp.resolve("bare").toFile();
    assertThat(new File(bare, Workspace.CORE_DIR).mkdirs()).isTrue();
    git.run(bare, "init", "--quiet");
    StringBuilder none = new StringBuilder();
    t.updateCore(bare, "d", "c", "", none);
    assertThat(none).isEmpty();
  }

  @Test
  @DisplayName("port from the contract, else the default")
  void portFromContractOrDefault() throws Exception {
    app(
        "p-api",
        Map.of(
            "openapi.yaml",
            "openapi: 3\nservers:\n  - url: http://localhost:9300\npaths:\n  /a: {}\n"),
        "x");
    tool(p -> "UNCHANGED", p -> "").enhanceApp("p", "x");
    assertThat(plannerPrompts.get(1)).contains("server.port=9300");

    plannerPrompts.clear();
    app("q", Map.of("README.md", "q"), "x");
    tool(p -> "", p -> "").enhanceApp("q", "x");
    assertThat(plannerPrompts.get(0)).contains("http://localhost:8180");
  }
}

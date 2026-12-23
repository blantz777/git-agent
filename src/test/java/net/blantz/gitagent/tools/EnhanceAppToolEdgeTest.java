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

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import dev.langchain4j.model.ollama.OllamaChatModel;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import net.blantz.gitagent.GitFixture;
import net.blantz.gitagent.config.GitAgentProperties;
import net.blantz.gitagent.git.GitRunner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;

@DisplayName("EnhanceAppTool: edges")
class EnhanceAppToolEdgeTest {

  private static final String CONTRACT = "openapi: 3.0.3\npaths:\n  /api/items: {}\n";
  private static final String UPDATED =
      "openapi: 3.0.3\npaths:\n  /api/items: {}\n  /api/search: {}\n";
  private static final String CORE_ASK = "share one TypeScript package";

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

  private File app(String name, Map<String, String> files) throws Exception {
    File repo = tmp.resolve("ws/new").resolve(name).toFile();
    assertThat(repo.mkdirs()).isTrue();
    for (Map.Entry<String, String> f : files.entrySet()) {
      Path p = repo.toPath().resolve(f.getKey());
      Files.createDirectories(p.getParent());
      Files.writeString(p, f.getValue());
    }
    git.run(repo, "init", "--quiet", "-b", "main");
    git.run(repo, "add", ".");
    git.run(repo, "commit", "--quiet", "-m", "chore: initial scaffold — A shop [git-agent]");
    return repo;
  }

  private List<String> appPlans() {
    return plannerPrompts.stream()
        .filter(p -> p.contains("Repo name: ") && !p.contains(CORE_ASK))
        .toList();
  }

  private List<String> corePlans() {
    return plannerPrompts.stream().filter(p -> p.contains(CORE_ASK)).toList();
  }

  @Test
  @DisplayName("an unknown app under an empty new/ folder says it is empty")
  void emptyNewFolder() {
    assertThat(tmp.resolve("ws/new").toFile().mkdirs()).isTrue();
    assertThatThrownBy(() -> tool(p -> "", p -> "").enhanceApp("nope", "d"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageEndingWith(" (it is empty)");
  }

  @Test
  @DisplayName("a repo with a packages/core folder but no app folders is no workspace")
  void coreWithoutAppsIsNoWorkspace() throws Exception {
    app(
        "lib-web",
        Map.of(
            "package.json", "{}",
            "packages/core/src/types.ts", "export interface Item { id: number }\n",
            "src/a.ts", "export const a = 1;\n"));
    String report = tool(p -> "none", p -> "").enhanceApp("lib-web", "c");
    assertThat(corePlans()).isEmpty();
    assertThat(appPlans()).hasSize(1);
    assertThat(appPlans().get(0)).doesNotContain("npm workspace");
    assertThat(report).doesNotContain("shared core").contains("No changes planned for this repo.");
  }

  @Test
  @DisplayName("a frontend with a Boot 3 build file is not moved to Boot 4")
  void frontendNotMigrated() throws Exception {
    String boot3 = "plugins {\n    id(\"org.springframework.boot\") version \"3.5.16\"\n}\n";
    File repo = app("farm-web", Map.of("build.gradle.kts", boot3, "package.json", "{}"));
    String report = tool(p -> "none", p -> "").enhanceApp("farm-web", "c");
    assertThat(report).doesNotContain("Spring Boot:");
    assertThat(Files.readString(repo.toPath().resolve("build.gradle.kts"))).isEqualTo(boot3);
    assertThat(git.run(repo, "rev-list", "--count", "HEAD").strip()).isEqualTo("1");
  }

  @Test
  @DisplayName("an updated contract with nothing planned is still written and committed")
  void contractOnly() throws Exception {
    File repo = app("shop-api", Map.of("openapi.yaml", CONTRACT, "A.java", "class A {}\n"));
    String report =
        tool(p -> p.startsWith("You maintain the OpenAPI contract") ? UPDATED : "none", p -> "")
            .enhanceApp("shop-api", "add search");
    assertThat(Files.readString(repo.toPath().resolve("openapi.yaml"))).isEqualTo(UPDATED);
    assertThat(git.run(repo, "log", "--format=%s", "-1"))
        .isEqualTo("feat: add search [git-agent]\n");
    assertThat(git.run(repo, "status", "--porcelain")).isEmpty();
    assertThat(report)
        .contains("**API contract:** updated in each repo")
        .doesNotContain("No changes planned")
        .doesNotContain("**Written:**")
        .contains("**Commit:** `");
  }

  @Test
  @DisplayName("blank answers and unwritable paths are not reported as written")
  void blankAndUnwritable() throws Exception {
    File repo =
        app("shop-api", Map.of("A.java", "class A {}\n", "old.txt", "old\n", "C.java", "c\n"));
    String report =
        tool(
                p -> "1. A.java — blank\n2. B.java — new\n3. old.txt/x.java — under a file",
                p -> p.contains("of: A.java") ? "" : "class B {}")
            .enhanceApp("shop-api", "c");
    assertThat(Files.readString(repo.toPath().resolve("A.java"))).isEqualTo("class A {}\n");
    assertThat(report).contains("**Written:** `B.java`   \n");
  }

  @Test
  @DisplayName("the port from application.properties reaches the stack notes")
  void portFromProperties() throws Exception {
    app(
        "port-api",
        Map.of("src/main/resources/application.properties", "server.port = 9101\n", "A.java", ""));
    tool(p -> "none", p -> "").enhanceApp("port-api", "c");
    assertThat(appPlans().get(0)).contains("server.port=9101");
  }

  /** A workspace repo: package.json, the given core and app files. */
  private File workspace(String name, Map<String, String> extra) throws Exception {
    Map<String, String> files = new LinkedHashMap<>();
    files.put("package.json", "{\"workspaces\": [\"packages/*\", \"apps/*\"]}");
    files.putAll(extra);
    return app(name, files);
  }

  @Test
  @DisplayName("a workspace's app folders: one named like an API still comes in folder order")
  void workspaceFolderOrder() throws Exception {
    workspace(
        "shop-app",
        Map.of(
            "packages/core/package.json", "{}",
            "apps/mobile/package.json", "{\"expo\": \"1\"}",
            "apps/mobile/app/m.tsx", "export const m = 1;\n",
            "apps/web/package.json", "{}",
            "apps/web/src/w.ts", "export const w = 1;\n",
            "apps/aa-api/package.json", "{}",
            "apps/aa-api/src/q.ts", "export const q = 1;\n",
            "apps/zz-api/package.json", "{}",
            "apps/zz-api/src/z.ts", "export const z = 1;\n"));
    tool(p -> "none", p -> "").enhanceApp("shop", "c");
    List<String> plans = appPlans();
    assertThat(plans).hasSize(4);
    assertThat(plans.get(0)).contains("--- src/q.ts");
    assertThat(plans.get(1)).contains("--- src/z.ts");
    assertThat(plans.get(2)).contains("--- app/m.tsx");
    assertThat(plans.get(3)).contains("--- src/w.ts");
    // A core with no core files adds no notes (nor an empty block) to the plans.
    assertThat(plans).allSatisfy(p -> assertThat(p).doesNotContain("\n\n\n\nChange requested"));
    assertThat(corePlans()).isEmpty();
  }

  @Test
  @DisplayName("enhanceRepos: the API first, the others in the order given")
  void enhanceReposOrder() throws Exception {
    File web = app("x-web", Map.of("package.json", "{}"));
    File mobile = app("x-mobile", Map.of("package.json", "{\"expo\": \"1\"}"));
    File api = app("x-api", Map.of("A.java", "class A {}\n"));
    String report = tool(p -> "none", p -> "").enhanceRepos("x", List.of(web, mobile, api), "c");
    int a = report.indexOf("## x-api");
    int w = report.indexOf("## x-web");
    int m = report.indexOf("## x-mobile");
    assertThat(a).isPositive().isLessThan(w);
    assertThat(w).isLessThan(m);
  }

  @Test
  @DisplayName("enhanceRepos: two APIs keep the order given")
  void enhanceReposTwoApis() throws Exception {
    File zed = app("z-api", Map.of("A.java", "class A {}\n"));
    File aye = app("a-api", Map.of("A.java", "class A {}\n"));
    String report = tool(p -> "none", p -> "").enhanceRepos("x", List.of(zed, aye), "c");
    assertThat(report.indexOf("## z-api")).isPositive().isLessThan(report.indexOf("## a-api"));
  }

  @Test
  @DisplayName("an app folder given alone, in a repo with no core, is enhanced as is")
  void appFolderWithoutCore() throws Exception {
    File ws =
        workspace(
            "solo-app", Map.of("apps/web/package.json", "{}", "apps/web/src/a.ts", "export {};\n"));
    String report =
        tool(p -> "none", p -> "").enhanceRepos("solo", List.of(new File(ws, "apps/web")), "c");
    assertThat(report).contains("No changes planned for this repo.").doesNotContain("shared core");
  }

  @Test
  @DisplayName("a workspace app's plan naming another app's file is left out")
  void otherAppsPathsDropped() throws Exception {
    File ws =
        workspace(
            "shop-app",
            Map.of(
                "packages/core/src/types.ts", "export interface Item { id: number }\n",
                "apps/web/package.json", "{}",
                "apps/web/src/a.ts", "export const a = 1;\n"));
    String report =
        tool(
                p ->
                    p.contains(CORE_ASK)
                        ? "NONE"
                        : "1. apps/mobile/app/x.tsx — not this app's\n2. src/a.ts — change",
                p -> "export const a = 2;")
            .enhanceApp("shop-app", "c");
    assertThat(new File(ws, "apps/mobile/app/x.tsx")).doesNotExist();
    assertThat(new File(ws, "apps/web/apps/mobile/app/x.tsx")).doesNotExist();
    assertThat(report).contains("**Written:** `src/a.ts`   \n");
    assertThat(coderPrompts).hasSize(1);
  }

  @Test
  @DisplayName("the core: contract block, new and existing files, blank and unwritable answers")
  void coreDetails() throws Exception {
    File ws =
        workspace(
            "shop-app",
            Map.of(
                "packages/core/package.json", "{\"name\": \"@app/core\"}",
                "packages/core/src/types.ts", "export interface Item { id: number }\n",
                "packages/core/src/labels.ts", "export const LABELS = {};\n",
                "packages/core/src/api/client.ts", "export const client = 1;\n",
                "apps/web/package.json", "{}",
                "apps/web/openapi.yaml", CONTRACT,
                "apps/web/src/a.ts", "export const a = 1;\n"));
    EnhanceAppTool t =
        tool(
            p -> {
              if (p.startsWith("You maintain the OpenAPI contract")) {
                return UPDATED;
              }
              if (p.contains(CORE_ASK)) {
                return "1. src/types.ts — add\n2. src/api/search.ts — new\n"
                    + "3. src/labels.ts — blank\n4. src/api/client.ts/x.ts — under a file";
              }
              return "none";
            },
            p -> p.contains("of: src/labels.ts") ? "" : "export const x = 1;");

    String report = t.enhanceApp("shop-app", "add search");

    assertThat(corePlans()).hasSize(1);
    assertThat(corePlans().get(0))
        .contains("API contract (openapi.yaml):\n" + UPDATED.strip() + "\n\n")
        .contains("--- src/types.ts")
        .doesNotContain("--- package.json");
    assertThat(coderPrompts)
        .anyMatch(p -> p.contains("Write the complete new content of: src/types.ts"))
        .anyMatch(p -> p.contains("Write the complete content of the new file: src/api/search.ts"));
    assertThat(Files.readString(ws.toPath().resolve("packages/core/src/labels.ts")))
        .isEqualTo("export const LABELS = {};\n");
    assertThat(report).contains("**Written:** `src/types.ts` `src/api/search.ts`  \n");
  }

  @Test
  @DisplayName("the core plan has no contract block without a contract")
  void coreWithoutContract() throws Exception {
    workspace(
        "shop-app",
        Map.of(
            "packages/core/src/types.ts", "export interface Item { id: number }\n",
            "apps/web/package.json", "{}",
            "apps/web/src/a.ts", "export const a = 1;\n"));
    tool(p -> "NONE", p -> "").enhanceApp("shop-app", "c");
    assertThat(corePlans()).hasSize(1);
    assertThat(corePlans().get(0)).doesNotContain("API contract (");
  }

  @Test
  @DisplayName("a repo without a contract file is not read for one")
  void noContractFileIsNotAReadFailure() throws Exception {
    app("plain-api", Map.of("A.java", "class A {}\n"));
    Logger logger = (Logger) LoggerFactory.getLogger(EnhanceAppTool.class);
    ListAppender<ILoggingEvent> appender = new ListAppender<>();
    appender.start();
    logger.addAppender(appender);
    try {
      tool(p -> "none", p -> "").enhanceApp("plain-api", "c");
    } finally {
      logger.detachAppender(appender);
    }
    assertThat(appender.list).noneMatch(e -> e.getLevel() == Level.WARN);
  }
}

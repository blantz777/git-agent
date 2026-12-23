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
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

@DisplayName("CreateAppTool")
class CreateAppToolTest {

  // ── parseTypes ────────────────────────────────────────────────────────────

  @Nested
  @DisplayName("parseTypes")
  class ParseTypes {

    @Test
    @DisplayName("react → [REACT]")
    void singleReact() {
      assertThat(CreateAppTool.parseTypes("react")).containsExactly(AppType.REACT);
    }

    @Test
    @DisplayName("react-native → [REACT_NATIVE]")
    void singleReactNative() {
      assertThat(CreateAppTool.parseTypes("react-native")).containsExactly(AppType.REACT_NATIVE);
    }

    @Test
    @DisplayName("reactnative alias → [REACT_NATIVE]")
    void reactNativeAlias() {
      assertThat(CreateAppTool.parseTypes("reactnative")).containsExactly(AppType.REACT_NATIVE);
    }

    @Test
    @DisplayName("mobile alias → [REACT_NATIVE]")
    void mobileAlias() {
      assertThat(CreateAppTool.parseTypes("mobile")).containsExactly(AppType.REACT_NATIVE);
    }

    @Test
    @DisplayName("backend → [BACKEND]")
    void singleBackend() {
      assertThat(CreateAppTool.parseTypes("backend")).containsExactly(AppType.BACKEND);
    }

    @Test
    @DisplayName("api alias → [BACKEND]")
    void apiAlias() {
      assertThat(CreateAppTool.parseTypes("api")).containsExactly(AppType.BACKEND);
    }

    @Test
    @DisplayName("server alias → [BACKEND]")
    void serverAlias() {
      assertThat(CreateAppTool.parseTypes("server")).containsExactly(AppType.BACKEND);
    }

    @Test
    @DisplayName("spring alias → [BACKEND]")
    void springAlias() {
      assertThat(CreateAppTool.parseTypes("spring")).containsExactly(AppType.BACKEND);
    }

    @Test
    @DisplayName("react+backend → [REACT, BACKEND]")
    void reactPlusBackend() {
      assertThat(CreateAppTool.parseTypes("react+backend"))
          .containsExactly(AppType.REACT, AppType.BACKEND);
    }

    @Test
    @DisplayName("react,backend → [REACT, BACKEND] (comma separator)")
    void reactCommaBackend() {
      assertThat(CreateAppTool.parseTypes("react,backend"))
          .containsExactly(AppType.REACT, AppType.BACKEND);
    }

    @Test
    @DisplayName("react+react-native+backend → all three types")
    void allThreeTypes() {
      assertThat(CreateAppTool.parseTypes("react+react-native+backend"))
          .containsExactly(AppType.REACT, AppType.REACT_NATIVE, AppType.BACKEND);
    }

    @Test
    @DisplayName("duplicates are deduplicated")
    void duplicatesDeduped() {
      assertThat(CreateAppTool.parseTypes("react+react")).containsExactly(AppType.REACT);
    }

    @Test
    @DisplayName("aliases of the same type are deduplicated")
    void aliasDuplicatesDeduped() {
      assertThat(CreateAppTool.parseTypes("mobile+react-native+api+backend"))
          .containsExactly(AppType.REACT_NATIVE, AppType.BACKEND);
    }

    @Test
    @DisplayName("tokens are trimmed of whitespace")
    void whitespaceAroundTokens() {
      assertThat(CreateAppTool.parseTypes("react , backend"))
          .containsExactly(AppType.REACT, AppType.BACKEND);
    }

    @Test
    @DisplayName("case-insensitive")
    void caseInsensitive() {
      assertThat(CreateAppTool.parseTypes("REACT+BACKEND"))
          .containsExactly(AppType.REACT, AppType.BACKEND);
    }

    @Test
    @DisplayName("unknown token alone throws IllegalArgumentException")
    void unknownTokenAloneThrows() {
      assertThatThrownBy(() -> CreateAppTool.parseTypes("angular"))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("angular");
    }

    @Test
    @DisplayName("all unknown tokens throws IllegalArgumentException")
    void allUnknownThrows() {
      assertThatThrownBy(() -> CreateAppTool.parseTypes("angular+vue"))
          .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("unknown token mixed with valid is ignored (valid tokens returned)")
    void unknownMixedWithValidIgnored() {
      // Unknown tokens are logged and skipped; valid ones are returned
      assertThat(CreateAppTool.parseTypes("react+angular")).containsExactly(AppType.REACT);
    }
  }

  // ── parseFiles ────────────────────────────────────────────────────────────

  @Nested
  @DisplayName("parseFiles")
  class ParseFiles {

    @Test
    @DisplayName("parses single file block")
    void singleFile() {
      String input =
          """
          === FILE: src/App.tsx ===
          export default function App() { return <div/>; }
          === END ===
          """;
      Map<String, String> files = CreateAppTool.parseFiles(input);
      assertThat(files).containsKey("src/App.tsx");
      assertThat(files.get("src/App.tsx")).contains("export default function App");
    }

    @Test
    @DisplayName("parses multiple file blocks")
    void multipleFiles() {
      String input =
          """
          === FILE: package.json ===
          { "name": "app" }
          === END ===
          === FILE: src/index.ts ===
          console.log("hello");
          === END ===
          """;
      Map<String, String> files = CreateAppTool.parseFiles(input);
      assertThat(files).hasSize(2).containsKeys("package.json", "src/index.ts");
    }

    @Test
    @DisplayName("preserves insertion order")
    void preservesOrder() {
      String input =
          """
          === FILE: a.txt ===
          a
          === END ===
          === FILE: b.txt ===
          b
          === END ===
          === FILE: c.txt ===
          c
          === END ===
          """;
      assertThat(CreateAppTool.parseFiles(input).keySet())
          .containsExactly("a.txt", "b.txt", "c.txt");
    }

    @Test
    @DisplayName("strips trailing === from path line")
    void stripsTrailingEqualsFromPath() {
      String input = "=== FILE: src/App.tsx ===\ncontent\n=== END ===\n";
      Map<String, String> files = CreateAppTool.parseFiles(input);
      assertThat(files).containsKey("src/App.tsx");
    }

    @Test
    @DisplayName("content does not include END marker")
    void contentExcludesEndMarker() {
      String input = "=== FILE: a.txt ===\nhello\n=== END ===\n";
      assertThat(CreateAppTool.parseFiles(input).get("a.txt")).doesNotContain("=== END ===");
    }

    @Test
    @DisplayName("multi-line file content is preserved")
    void multiLineContent() {
      String input =
          """
          === FILE: Main.java ===
          package com.example;
          public class Main {
            public static void main(String[] args) {}
          }
          === END ===
          """;
      String content = CreateAppTool.parseFiles(input).get("Main.java");
      assertThat(content).contains("package com.example").contains("public class Main");
    }

    @Test
    @DisplayName("null input returns empty map")
    void nullInputReturnsEmpty() {
      assertThat(CreateAppTool.parseFiles(null)).isEmpty();
    }

    @Test
    @DisplayName("blank input returns empty map")
    void blankInputReturnsEmpty() {
      assertThat(CreateAppTool.parseFiles("   ")).isEmpty();
    }

    @Test
    @DisplayName("input with no FILE markers returns empty map")
    void noMarkersReturnsEmpty() {
      assertThat(CreateAppTool.parseFiles("Here is some text with no file markers.")).isEmpty();
    }

    @Test
    @DisplayName("last file block without END marker is still parsed")
    void lastBlockWithoutEndMarker() {
      String input = "=== FILE: a.txt ===\ncontent here\n";
      assertThat(CreateAppTool.parseFiles(input)).containsKey("a.txt");
    }
  }

  @Nested
  @DisplayName("parseFiles content cleaning")
  class ParseFilesCleaning {

    @Test
    @DisplayName("content goes through LlmText.code: single trailing newline, fences unwrapped")
    void contentIsCleaned() {
      String input =
          "=== FILE: a.ts ===\n```ts\nconst a = 1;\n```\n\n=== END ===\n=== FILE: b.txt ===\nb\n\n\n=== END ===";
      Map<String, String> files = CreateAppTool.parseFiles(input);
      assertThat(files.get("a.ts")).isEqualTo("const a = 1;\n");
      assertThat(files.get("b.txt")).isEqualTo("b\n");
    }

    @Test
    @DisplayName("path line without newline or with empty path is skipped")
    void malformedSectionsSkipped() {
      assertThat(CreateAppTool.parseFiles("=== FILE: a.txt")).isEmpty();
      assertThat(CreateAppTool.parseFiles("=== FILE:  ===\ncontent\n=== END ===")).isEmpty();
    }

    @Test
    @DisplayName("empty body gives empty content")
    void emptyBody() {
      assertThat(CreateAppTool.parseFiles("=== FILE: e.txt ===\n=== END ==="))
          .containsEntry("e.txt", "");
    }
  }

  @Nested
  @DisplayName("parsePlanPaths / isBinary / priorFilesContext")
  class PlanHelpers {

    @Test
    @DisplayName("extracts file paths in plan order, ignoring directories and prose")
    void parsePlanPaths() {
      String plan =
          String.join(
              "\n",
              "Here is the plan:",
              "1. package.json — npm manifest",
              "2) `src/main.tsx` — entry",
              "3. **vite.config.ts** — config",
              "4. src/ — source directory",
              "5. Dockerfile — container",
              "6. README — no extension, not a known name",
              "7. package.json — duplicate",
              "8. src/App.tsx: main component",
              "9. gradlew",
              "- src/notNumbered.ts — bullet, ignored",
              "10. app/[id].tsx — dynamic route",
              "11. bin/run — script without extension");
      assertThat(CreateAppTool.parsePlanPaths(plan))
          .containsExactly(
              "package.json",
              "src/main.tsx",
              "vite.config.ts",
              "Dockerfile",
              "src/App.tsx",
              "gradlew",
              "app/[id].tsx",
              "bin/run");
    }

    @Test
    @DisplayName("'path:' form — '1. src/App.tsx: main component' → src/App.tsx")
    void colonAfterPath() {
      assertThat(CreateAppTool.parsePlanPaths("1. src/App.tsx: main component"))
          .containsExactly("src/App.tsx");
      assertThat(CreateAppTool.parsePlanPaths("1. `src/App.tsx`: main component"))
          .containsExactly("src/App.tsx");
    }

    @Test
    @DisplayName("isBinary by extension, case-insensitive")
    void isBinary() {
      assertThat(CreateAppTool.isBinary("public/logo.PNG")).isTrue();
      assertThat(CreateAppTool.isBinary("gradle/wrapper/gradle-wrapper.jar")).isTrue();
      assertThat(CreateAppTool.isBinary("src/App.tsx")).isFalse();
      assertThat(CreateAppTool.isBinary("Makefile")).isFalse();
    }
  }

  // ── createApp end-to-end ──────────────────────────────────────────────────

  @Nested
  @DisplayName("createApp")
  class CreateApp {

    @TempDir Path tmp;
    GitAgentProperties props;
    GitRunner git;
    final List<String> coderPrompts = new CopyOnWriteArrayList<>();

    @BeforeEach
    void setUp() {
      props = new GitAgentProperties();
      props.setWorkspace(tmp.resolve("ws").toString());
      props.setNewRepoUrlTemplate("ssh://git.example.test/{name}.git");
      props.getCreateApp().setBuildEnabled(false);
      // The coder writes every file here; crudTemplates() turns the templates on.
      props.getCreateApp().setCrudTemplates(false);
      git = new GitRunner(props);
    }

    @Test
    @DisplayName("CRUD templates: git-agent writes the CRUD, the coder only the rules and extras")
    void crudTemplates() throws Exception {
      props.getCreateApp().setCrudTemplates(true);
      String pkg = "src/main/java/com/example/items/";
      List<String> plannerPrompts = new CopyOnWriteArrayList<>();
      CreateAppTool t =
          tool(
              p -> {
                plannerPrompts.add(p);
                if (p.contains("list the kinds of data")) {
                  return plannerPrompts.size() == 1
                      ? "{\"entities\": []}"
                      : "{\"entities\": [{\"name\": \"Item\", \"fields\": [{\"name\":"
                          + " \"name\", \"type\": \"string\", \"required\": true}]}]}";
                }
                return "1. "
                    + pkg
                    + "service/ItemRules.java — names are unique per day\n2. "
                    + pkg
                    + "service/impl/ItemServiceImpl.java — the service\n3. "
                    + pkg
                    + "controller/ReportController.java — a report\n4. "
                    + pkg
                    + "service/item/ItemRules.java — the rules again, in a subpackage\n";
              },
              p -> "package com.example.items;\n\npublic class Written {}\n");

      String report = t.createApp("Items with a report", "items", "backend");

      // The first model answer had no entities; the retry said so.
      assertThat(plannerPrompts.get(1)).contains("couldn't be used: no entities");
      assertThat(plannerPrompts.get(0)).contains("\"icon\", one of dashboard, list, person");
      assertThat(report).contains("**CRUD templates:** written by git-agent for 1 entities (Item)");
      File repo = newDir("items");
      assertThat(new File(repo, pkg + "model/Item.java")).exists();
      assertThat(new File(repo, pkg + "service/ItemService.java")).exists();
      assertThat(new File(repo, pkg + "service/impl/ItemServiceImpl.java")).doesNotExist();
      // Run 48: rules planned in a subpackage are the template's rules file, written once.
      assertThat(new File(repo, pkg + "service/item")).doesNotExist();
      // The planner was told what is written and where rules go.
      assertThat(plannerPrompts.get(2)).contains("com.example.items.service.<Entity>Rules");
      // The coder rewrote the rules from their template and wrote the report; nothing else.
      assertThat(coderPrompts).hasSize(2);
      assertThat(coderPrompts.get(0))
          .contains("Current content of " + pkg + "service/ItemRules.java")
          .contains("Rewrite " + pkg + "service/ItemRules.java");
      assertThat(coderPrompts.get(1)).contains(pkg + "controller/ReportController.java");
    }

    @Test
    @DisplayName("a runaway file (cut off at the token limit) is asked for again, shorter")
    void runawayFileAskedAgain() throws Exception {
      String runaway = "export function f() {\n  return 1;\n}\n".repeat(300);
      CreateAppTool t =
          tool(
              p -> "1. src/api/overdue.ts — the overdue loans call\n",
              p ->
                  p.contains("Keep it short")
                      ? "export function listOverdue() {\n  return [];\n}\n"
                      : runaway);

      t.createApp("A library", "lib", "react");

      // Run 52: a 10-line API module came back as 1,400 lines, cut off mid-function.
      assertThat(newDir("lib").toPath().resolve("apps/web/src/api/overdue.ts"))
          .content()
          .contains("listOverdue")
          .hasLineCount(3);
      assertThat(coderPrompts).anyMatch(p -> p.contains("Keep it short"));
    }

    @Test
    @DisplayName("CRUD templates: a mobile app gets its screens from the templates too")
    void crudTemplatesMobile() throws Exception {
      props.getCreateApp().setCrudTemplates(true);
      CreateAppTool t =
          tool(
              p ->
                  p.contains("list the kinds of data")
                      ? "{\"entities\": [{\"name\": \"Item\", \"fields\": [{\"name\":"
                          + " \"name\", \"type\": \"string\", \"required\": true}]}]}"
                      : "1. src/types/models.ts — the item type\n",
              p -> "export interface Item { id: number }\n");

      String report = t.createApp("Items on the phone", "items", "react-native");

      // Run 68: the mobile app had no model, and the coder wrote every screen and service.
      assertThat(report).contains("**CRUD templates:** written by git-agent for 1 entities (Item)");
      File repo = newDir("items");
      assertThat(new File(repo, "apps/mobile/src/fields.ts")).isFile();
      assertThat(new File(repo, "apps/mobile/app/items/index.tsx")).isFile();
      assertThat(new File(repo, "apps/mobile/app/items/[id].tsx")).isFile();
      assertThat(new File(repo, "packages/core/src/types.ts")).isFile();
    }

    @Test
    @DisplayName("CRUD templates: no entities twice means the coder writes everything")
    void crudTemplatesFallBack() throws Exception {
      props.getCreateApp().setCrudTemplates(true);
      CreateAppTool t =
          tool(
              p -> p.contains("list the kinds of data") ? "no json" : "1. src/App.tsx — the app\n",
              p -> "export function App() { return null; }\n");

      String report = t.createApp("A todo app", "todo", "react");

      assertThat(report).contains("**CRUD templates:** not used");
      assertThat(newDir("todo").toPath().resolve("apps/web/src/App.tsx")).exists();
      assertThat(newDir("todo").toPath().resolve("apps/web/src/types.ts")).doesNotExist();
    }

    @Test
    @DisplayName("CRUD templates: nothing beyond the CRUD to write is fine")
    void crudTemplatesOnly() throws Exception {
      props.getCreateApp().setCrudTemplates(true);
      CreateAppTool t =
          tool(
              p ->
                  p.contains("list the kinds of data")
                      ? "{\"entities\": [{\"name\": \"Note\", \"fields\": [{\"name\":"
                          + " \"title\", \"type\": \"string\"}]}]}"
                      : "Nothing else is needed.",
              p -> "x");

      String report = t.createApp("Notes", "notes", "react");

      assertThat(report).contains("for 1 entities (Note)");
      assertThat(coderPrompts).isEmpty();
      assertThat(newDir("notes").toPath().resolve("apps/web/src/pages/NoteListPage.tsx")).exists();
      // The CRUD logic is the workspace's core (git-agent#5), and the app imports it.
      assertThat(newDir("notes").toPath().resolve("packages/core/src/api/notes.ts")).exists();
      assertThat(newDir("notes").toPath().resolve("apps/web/src/pages/NoteListPage.tsx"))
          .content()
          .contains("from '@app/core/api/notes'");
      assertThat(newDir("notes").toPath().resolve("package.json"))
          .content()
          .contains("\"workspaces\"");
      assertThat(newDir("notes").toPath().resolve("apps/web/src/App.tsx").toFile())
          .content()
          .contains("<span className=\"brand-name\">Notes</span>");
    }

    private CreateAppTool tool(String plan, Function<String, String> coder) {
      return tool(p -> "<think>designing</think>" + plan, coder);
    }

    private CreateAppTool tool(Function<String, String> planner, Function<String, String> coder) {
      OllamaChatModel plannerModel = GitFixture.model(planner);
      OllamaChatModel coderModel =
          GitFixture.model(
              p -> {
                coderPrompts.add(p);
                return coder.apply(p);
              });
      AppGenerator generator =
          new AppGenerator(git, props, new BuildVerifier(props), plannerModel, coderModel);
      return new CreateAppTool(git, props, generator, plannerModel, coderModel);
    }

    private File newDir(String name) {
      return tmp.resolve("ws/new").resolve(name).toFile();
    }

    @Test
    @DisplayName("layers are compiled and repaired as they're written; tests see the code")
    void layeredGeneration() throws Exception {
      props.getCreateApp().setBuildEnabled(true);
      props.getCreateApp().setRepairRounds(0);
      // "Compiles" unless a .ts file under src/ contains BAD; tsc-style error per such file.
      props
          .getCreateApp()
          .setWebLayerCheckCommand(
              "out=$(grep -rl BAD src --include=*.ts | sed 's/$/(1,1): error TS2304: bad/');"
                  + " [ -z \"$out\" ] || { echo \"$out\"; exit 1; }");
      props.getCreateApp().setWebBuildCommand("exit 0");
      String plan =
          "1. src/types/models.ts — types\n2. src/api/client.ts — client\n"
              + "3. src/__tests__/client.test.ts — test";
      CreateAppTool t =
          tool(
              plan,
              p -> {
                if (p.contains("Compiler errors for it")) {
                  return "export const client = 1;";
                }
                if (p.contains("Now write the complete content of: src/api/client.ts")) {
                  return "export const client = BAD;";
                }
                if (p.contains("The code this test covers")) {
                  return "test('x', () => {});";
                }
                return "export type Model = { id: number };";
              });
      String report = t.createApp("A todo app", "todo", "react");
      File repo = newDir("todo");
      coderPrompts.forEach(
          p ->
              System.out.println(
                  "DIAG PROMPT END: "
                      + p.substring(Math.max(0, p.length() - 160)).replace('\n', ' ')));
      System.out.println("DIAG REPORT: " + report.replace('\n', ' '));
      assertThat(Files.readString(repo.toPath().resolve("apps/web/src/api/client.ts")))
          .isEqualTo("export const client = 1;\n");
      assertThat(report)
          .contains("**Layer checks**")
          .contains(
              "- repositories, clients and utilities: 1 error → 0 (rewrote src/api/client.ts)");
      assertThat(coderPrompts)
          .anyMatch(
              p ->
                  p.contains("The code this test covers")
                      && p.contains("=== FILE: src/api/client.ts ==="));
    }

    @Test
    @DisplayName("per-file generation from the plan; binary and blank files skipped; committed")
    void perFileGeneration() throws Exception {
      String plan =
          "1. package.json — manifest\n2. src/App.tsx: component\n3. public/logo.png — logo\n"
              + "4. src/empty.ts — coder returns nothing\n5. src/late.ts — empty, then written\n"
              + "6. README.md — written by git-agent, not the coder";
      java.util.concurrent.atomic.AtomicInteger lateAsks =
          new java.util.concurrent.atomic.AtomicInteger();
      CreateAppTool t =
          tool(
              plan,
              p -> {
                if (p.contains("Now write the complete content of: src/late.ts")) {
                  return lateAsks.incrementAndGet() == 1 ? "" : "export const late = 1;";
                }
                if (p.contains("Now write the complete content of: package.json")) {
                  return "```json\n{ \"name\": \"todo\" }\n```";
                }
                if (p.contains("Now write the complete content of: src/App.tsx")) {
                  return "export const App = () => null;";
                }
                return "<think>nothing</think>";
              });

      String report = t.createApp("A todo app", " todo ", "react");

      File repo = newDir("todo");
      // package.json is the scaffold's: the coder is never asked for it. The web app is the
      // workspace's apps/web (git-agent#5).
      File web = new File(repo, "apps/web");
      assertThat(Files.readString(web.toPath().resolve("package.json")))
          .contains("\"name\": \"todo\"")
          .contains("\"@app/core\"")
          .contains("\"vite\"");
      assertThat(Files.readString(web.toPath().resolve("src/App.tsx")))
          .isEqualTo("export const App = () => null;\n");
      assertThat(new File(web, "public/logo.png")).doesNotExist();
      assertThat(new File(web, "src/empty.ts")).doesNotExist();
      assertThat(Files.readString(web.toPath().resolve("src/late.ts")))
          .isEqualTo("export const late = 1;\n");
      assertThat(new File(repo, "packages/core/src/index.ts")).isFile();
      assertThat(lateAsks).hasValue(2);
      assertThat(git.run(repo, "log", "--format=%s"))
          .isEqualTo("chore: initial scaffold — A todo app [git-agent]\n");
      assertThat(git.run(repo, "rev-parse", "--abbrev-ref", "HEAD").strip()).isEqualTo("main");
      assertThat(git.run(repo, "status", "--porcelain")).isEmpty();

      // package.json is scaffolded and logo.png binary: neither sent to the coder; empty.ts and
      // late.ts asked twice
      assertThat(coderPrompts).hasSize(5);
      assertThat(coderPrompts).noneMatch(p -> p.contains("complete content of: package.json"));
      assertThat(coderPrompts).noneMatch(p -> p.contains("complete content of: README.md"));
      // README.md and CLAUDE.md come from the app's own files, without a model.
      assertThat(Files.readString(web.toPath().resolve("README.md")))
          .startsWith("# todo\n\nA todo app")
          .contains("npm run dev");
      assertThat(Files.readString(web.toPath().resolve("CLAUDE.md")))
          .contains("export function App");
      assertThat(coderPrompts.get(0))
          .contains("Declarations of the other files")
          .contains("--- package.json")
          .contains("=== FILE: package.json ===")
          .contains("Tech stack: Vite 8 + React 19")
          .contains("proxies /api to the backend at http://localhost:8180")
          .contains("Already written for you")
          .doesNotContain("API contract");
      assertThat(Files.readString(repo.toPath().resolve(".gitignore"))).contains("node_modules/");
      assertThat(new File(repo, "gradlew")).doesNotExist();
      assertThat(report)
          .startsWith("# App scaffolded: todo")
          .contains("## todo (React (Vite + TypeScript))")
          .contains("**Local path:** `" + repo.getAbsolutePath() + "`")
          .contains("**Files written:** 9")
          .contains("**Backend port:** 8180")
          .contains("**Build check:** skipped (disabled by git-agent.create-app.build-enabled)")
          .contains("npm install && npm run dev")
          .contains("**Not generated (binary or failed):** `public/logo.png` `src/empty.ts`")
          .contains("git remote add origin ssh://git.example.test/todo.git");
    }

    @Test
    @DisplayName(
        "plan without paths → single multi-file call; escaping and unwritable paths skipped")
    void fallbackSingleCall() throws Exception {
      String generated =
          "<think>all files</think>"
              + "=== FILE: build.gradle.kts ===\nplugins {}\n=== END ===\n"
              + "=== FILE: gradlew ===\nfake\n=== END ===\n"
              + "=== FILE: ../escape.txt ===\nbad\n=== END ===\n"
              + "=== FILE: .git/config ===\nbad\n=== END ===\n"
              + "=== FILE: a ===\nfile a\n=== END ===\n"
              + "=== FILE: a/b.txt ===\nunder a file\n=== END ===\n"
              + "=== FILE: empty.txt ===\n=== END ===\n";
      CreateAppTool t = tool("A Spring Boot app with a controller.", p -> generated);

      String report = t.createApp("An API", "svc", "backend");

      File repo = newDir("svc");
      assertThat(coderPrompts).hasSize(1);
      assertThat(coderPrompts.get(0)).contains("=== FILE: path/to/file.ext ===");
      assertThat(Files.readString(repo.toPath().resolve("build.gradle.kts")))
          .contains("spring-boot-starter-web")
          .contains("id(\"com.diffplug.spotless\") version")
          .contains("annotationProcessor(\"org.projectlombok:lombok\")")
          .contains("testAnnotationProcessor(\"org.projectlombok:lombok\")")
          // Every build reformats first; formatting never fails it.
          .contains("isEnforceCheck = false")
          .contains("tasks.compileJava { dependsOn(tasks.spotlessApply) }")
          .doesNotContain("plugins {}");
      assertThat(repo.toPath().resolve("lombok.config"))
          .content()
          .contains("lombok.addLombokGeneratedAnnotation = true");
      assertThat(Files.readString(repo.toPath().resolve("settings.gradle.kts")))
          .isEqualTo("rootProject.name = \"svc\"\n");
      assertThat(Files.readString(repo.toPath().resolve("a"))).isEqualTo("file a\n");
      assertThat(Files.readString(repo.toPath().resolve("empty.txt"))).isEqualTo("\n");
      assertThat(tmp.resolve("ws/new/escape.txt")).doesNotExist();
      assertThat(report).contains("**Files written:** 11").doesNotContain("Not generated");
      assertThat(Files.readString(repo.toPath().resolve("gradlew"))).isNotEqualTo("fake\n");
      assertThat(git.run(repo, "ls-files")).doesNotContain("escape").contains("build.gradle.kts");
    }

    @Test
    @DisplayName("written == 0 throws and leaves no directory")
    void nothingWritten_throws_noDirectory() {
      CreateAppTool t = tool("no paths here", p -> "=== FILE: ../x.txt ===\nx\n=== END ===");
      assertThatThrownBy(() -> t.createApp("x", "empty-app", "react"))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("no usable files for empty-app");
      assertThat(newDir("empty-app")).doesNotExist();
    }

    @Test
    @DisplayName("multiple types → one suffixed repo each")
    void multipleTypes() {
      CreateAppTool t = tool("1. NOTES.md — readme", p -> "# readme");
      String report = t.createApp("x", "shop", "react+backend");
      assertThat(newDir("shop-app")).isDirectory();
      assertThat(newDir("shop-api")).isDirectory();
      assertThat(newDir("shop")).doesNotExist();
      assertThat(report)
          .contains("## shop-app (React")
          .contains("## shop-api (Spring Boot")
          .contains("ssh://git.example.test/shop-api.git");
      // Each half of the pair names the other in its README.
      assertThat(newDir("shop-app").toPath().resolve("apps/web/README.md"))
          .content()
          .contains("Start shop-api first");
      assertThat(newDir("shop-api").toPath().resolve("README.md"))
          .content()
          .contains("./gradlew bootRun");
    }

    @Test
    @DisplayName("a base name that already ends in the suffix isn't given it twice")
    void noDoubleSuffix() {
      assertThat(CreateAppTool.repoName("vet-app", AppType.REACT, true)).isEqualTo("vet-app");
      assertThat(CreateAppTool.repoName("vet-app", AppType.BACKEND, true)).isEqualTo("vet-app-api");
      assertThat(CreateAppTool.repoName("vet", AppType.REACT, true)).isEqualTo("vet-app");
      assertThat(CreateAppTool.repoName("vet", AppType.REACT, false)).isEqualTo("vet");
    }

    @Test
    @DisplayName("web + mobile + API: one workspace repo for both frontends, committed once")
    void webAndMobileShareAWorkspace() {
      CreateAppTool t = tool("1. NOTES.md — readme", p -> "# readme");

      String report = t.createApp("x", "shop", "react+react-native+backend");

      File ws = newDir("shop-app");
      assertThat(new File(ws, "apps/web/package.json")).isFile();
      assertThat(new File(ws, "apps/mobile/app.json")).isFile();
      assertThat(new File(ws, "packages/core")).isDirectory();
      assertThat(newDir("shop-mobile")).doesNotExist();
      assertThat(git.run(ws, "log", "--format=%s"))
          .isEqualTo("chore: initial scaffold — x [git-agent]\n");
      assertThat(git.run(ws, "status", "--porcelain")).isEmpty();
      assertThat(report)
          .contains("## shop-app (React (Vite")
          .contains("## shop-app (React Native")
          .contains("npx expo start --ios");
      assertThat(report.indexOf("(React (Vite")).isLessThan(report.indexOf("(React Native"));
    }

    @Test
    @DisplayName("multiple types are generated at the same time; the report keeps their order")
    void multipleTypesInParallel() {
      java.util.concurrent.CountDownLatch apiStarted = new java.util.concurrent.CountDownLatch(1);
      java.util.concurrent.atomic.AtomicBoolean overlapped =
          new java.util.concurrent.atomic.AtomicBoolean();
      CreateAppTool t =
          tool(
              "1. NOTES.md — readme",
              p -> {
                if (p.contains("Repo name: shop-api")) {
                  apiStarted.countDown();
                } else {
                  try {
                    overlapped.set(apiStarted.await(10, java.util.concurrent.TimeUnit.SECONDS));
                  } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                  }
                }
                return "# readme";
              });
      String report = t.createApp("x", "shop", "react+backend");
      assertThat(overlapped).isTrue();
      assertThat(report.indexOf("## shop-app")).isLessThan(report.indexOf("## shop-api"));
      props.getCreateApp().setParallelTypes(false);
      assertThat(props.getCreateApp().isParallelTypes()).isFalse();
    }

    @Test
    @DisplayName("one type failing fails the call")
    void parallelFailure() {
      CreateAppTool t =
          tool(
              "no paths here",
              p -> p.contains("shop-api") ? "=== FILE: ../x ===\nx\n=== END ===" : "");
      assertThatThrownBy(() -> t.createApp("x", "shop", "react+backend"))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("no usable files");
    }

    @Test
    @DisplayName("existing directory refused before anything is generated")
    void existingDirectoryRefused() {
      assertThat(newDir("shop-api").mkdirs()).isTrue();
      CreateAppTool t = tool("1. NOTES.md — readme", p -> "# readme");
      assertThatThrownBy(() -> t.createApp("x", "shop", "react+backend"))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("Directory already exists");
      assertThat(newDir("shop-app")).doesNotExist();
      assertThat(coderPrompts).isEmpty();
    }

    @Test
    @DisplayName("cannot create the repo directory → IllegalStateException")
    void mkdirsFails() throws Exception {
      Path file = Files.writeString(tmp.resolve("plain"), "x");
      props.setWorkspace(file.toString());
      CreateAppTool t = tool("1. NOTES.md — readme", p -> "# readme");
      assertThatThrownBy(() -> t.createApp("x", "app", "react"))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("Cannot create");
    }

    @Test
    @DisplayName("invalid ports are rejected")
    void invalidPort() {
      CreateAppTool t = tool("", p -> "");
      for (int bad : new int[] {80, 1023, 65_536}) {
        assertThatThrownBy(() -> t.createApp("d", "a", "react", bad))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("Invalid port");
      }
    }

    @Test
    @DisplayName("ports 1024 and 65535 pass the check (here an existing repo stops the call)")
    void edgePorts() {
      assertThat(newDir("a").mkdirs()).isTrue();
      CreateAppTool t = tool("", p -> "");
      for (int ok : new int[] {1024, 65_535}) {
        assertThatThrownBy(() -> t.createApp("d", "a", "react", ok))
            .hasMessageContaining("Directory already exists");
      }
    }

    @Test
    @DisplayName("no free name among 99 tries → IllegalStateException, before any model call")
    void noFreeName() {
      assertThat(newDir("busy").mkdirs()).isTrue();
      for (int n = 2; n <= 99; n++) {
        assertThat(newDir("busy-" + n).mkdirs()).isTrue();
      }
      CreateAppTool t = tool(p -> "busy", p -> "");
      assertThatThrownBy(() -> t.createApp("d", null, "react", null))
          .isInstanceOf(IllegalStateException.class)
          .hasMessage("No free repo name for busy");
      assertThat(coderPrompts).isEmpty();
    }

    @Test
    @DisplayName("contractDescription: the fixed CRUD and the entities added with a model")
    void contractDescription() {
      assertThat(CreateAppTool.contractDescription("Shop", null)).isEqualTo("Shop");
      DomainModel model = DomainModel.parse(DomainModelTest.TASKS);
      assertThat(CreateAppTool.contractDescription("Shop", model))
          .startsWith("Shop\n\nEvery entity's CRUD is fixed: GET /api/<plural>")
          .endsWith("The entities:\n" + model.summary());
    }

    @Test
    @DisplayName("no baseName → the planner's name, made free with a suffix")
    void chosenName() {
      assertThat(newDir("pet-store-api").mkdirs()).isTrue();
      CreateAppTool t =
          tool(
              p ->
                  p.startsWith("Suggest a short git repository name")
                      ? "Pet Store!"
                      : "1. NOTES.md — x",
              p -> "# readme");
      String report = t.createApp("Sell pets", " ", "backend+react", 0);
      assertThat(newDir("pet-store-2-api")).isDirectory();
      assertThat(newDir("pet-store-2-app")).isDirectory();
      assertThat(report)
          .startsWith("# App scaffolded: pet-store-2")
          .contains("**Name:** chosen from the description")
          .contains("**API contract:** none");
    }

    @Test
    @DisplayName("backend + frontend: one contract in both repos and every prompt; wrapper added")
    void contractAndWrapper() throws Exception {
      String contract = "openapi: 3.0.3\npaths:\n  /api/items:\n    get: {}\n";
      CreateAppTool t =
          tool(
              p -> {
                if (p.startsWith("You are an API designer")) {
                  assertThat(p).contains("url http://localhost:9090");
                  return "```yaml\n" + contract + "```";
                }
                assertThat(p).contains("The REST API is fixed by this OpenAPI contract");
                return "1. NOTES.md — readme\n2. gradlew — wrapper\n3. openapi.yaml — contract";
              },
              p -> "# readme");
      String report = t.createApp("Items", "items", "react+backend", 9090);
      for (String path : new String[] {"items-app/apps/web", "items-api"}) {
        assertThat(Files.readString(newDir(path).toPath().resolve("openapi.yaml")))
            .isEqualTo(contract);
      }
      assertThat(new File(newDir("items-api"), "gradlew").canExecute()).isTrue();
      assertThat(new File(newDir("items-api"), "gradle/wrapper/gradle-wrapper.jar")).isFile();
      assertThat(new File(newDir("items-app"), "gradlew")).doesNotExist();
      assertThat(coderPrompts).hasSize(2).allSatisfy(p -> assertThat(p).contains("API contract"));
      assertThat(coderPrompts.get(1)).contains("server.port=9090");
      assertThat(report)
          .contains("**Backend port:** 9090")
          .contains("**API contract:** `openapi.yaml` in each repo")
          .contains("./gradlew bootRun   # http://localhost:9090");
    }

    @Test
    @DisplayName("a build that still fails is committed tagged [does-not-compile]")
    void failedBuildTagged() throws Exception {
      props.getCreateApp().setBuildEnabled(true);
      props.getCreateApp().setRepairRounds(0);
      props.getCreateApp().setMobileBuildCommand("echo broken >&2; exit 1");
      // The mobile app is a workspace folder (git-agent#5); this test's fake build has no core.
      props.getCreateApp().setCoreCheck(false);
      CreateAppTool t = tool("1. App.tsx — app", p -> "export default 1;");
      String report = t.createApp("x", "m", "mobile");
      assertThat(git.run(newDir("m"), "log", "--format=%s"))
          .isEqualTo("chore: initial scaffold — x [git-agent] [does-not-compile]\n");
      assertThat(report)
          .contains("**Build check:** FAILED")
          .contains("### Build output")
          .contains("broken")
          .contains("npx expo start");
    }

    @Test
    @DisplayName("invalid baseName, description and type are rejected")
    void invalidInputs() {
      CreateAppTool t = tool("", p -> "");
      for (String bad : new String[] {"../x", "-x", "a/b", "a b", "x".repeat(101)}) {
        assertThatThrownBy(() -> t.createApp("desc", bad, "react"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("Invalid baseName");
      }
      assertThatThrownBy(() -> t.createApp(null, "a", "react"))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessage("description is required");
      assertThatThrownBy(() -> t.createApp(" ", "a", "react"))
          .isInstanceOf(IllegalArgumentException.class);
      assertThatThrownBy(() -> t.createApp("d", "a", null))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("No valid type");
    }
  }
}

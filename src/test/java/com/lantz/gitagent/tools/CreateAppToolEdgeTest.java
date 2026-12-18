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
import dev.langchain4j.model.ollama.OllamaChatModel;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

@DisplayName("CreateAppTool: edges")
class CreateAppToolEdgeTest {

  private static final String LLM_NOTE = "The app calls a chat completions API";

  @TempDir Path tmp;
  GitAgentProperties props;
  GitRunner git;
  final List<String> plannerPrompts = new CopyOnWriteArrayList<>();
  final List<String> coderPrompts = new CopyOnWriteArrayList<>();
  final List<Boolean> coderOnVirtualThread = new CopyOnWriteArrayList<>();

  @BeforeEach
  void setUp() {
    props = new GitAgentProperties();
    props.setWorkspace(tmp.resolve("ws").toString());
    props.setNewRepoUrlTemplate("ssh://git.example.test/{name}.git");
    props.getCreateApp().setBuildEnabled(false);
    props.getCreateApp().setCrudTemplates(false);
    git = new GitRunner(props);
  }

  private CreateAppTool tool(Function<String, String> planner, Function<String, String> coder) {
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
              coderOnVirtualThread.add(Thread.currentThread().isVirtual());
              return coder.apply(p);
            });
    AppGenerator generator =
        new AppGenerator(git, props, new BuildVerifier(props), plannerModel, coderModel);
    return new CreateAppTool(git, props, generator, plannerModel, coderModel);
  }

  private File newDir(String name) {
    return tmp.resolve("ws/new").resolve(name).toFile();
  }

  private List<String> appPlans() {
    return plannerPrompts.stream().filter(p -> p.contains("Repo name: ")).toList();
  }

  @Test
  @DisplayName("web + mobile without an API: no contract, no templates line, no layer checks")
  void frontendsOnly() {
    String report =
        tool(p -> "1. src/App.tsx — app", p -> "export const App = 1;")
            .createApp("Shop", "shop", "react+react-native");
    assertThat(report)
        .doesNotContain("API contract")
        .doesNotContain("**Name:**")
        .doesNotContain("CRUD templates")
        .doesNotContain("**Layer checks**");
    assertThat(appPlans()).hasSize(2).noneMatch(p -> p.contains("The REST API is fixed"));
    assertThat(coderPrompts)
        .isNotEmpty()
        .noneMatch(p -> p.contains("The code this test covers"))
        .allMatch(p -> p.contains("Now write the complete content of: src/App.tsx"));
    // One workspace repo for both: scaffolded on the calling thread.
    assertThat(coderOnVirtualThread).isNotEmpty().containsOnly(false);
  }

  @Test
  @DisplayName(
      "a backend alone: no contract, no workspace files; an LLM description gets the client")
  void backendAloneWithLlm() {
    String report =
        tool(p -> "1. NOTES.md — notes", p -> "# notes")
            .createApp("Answers questions with a language model", "ask", "backend");
    assertThat(report).doesNotContain("API contract");
    assertThat(appPlans()).hasSize(1);
    assertThat(appPlans().get(0)).contains(LLM_NOTE);
    assertThat(new File(newDir("ask"), "packages")).doesNotExist();
    assertThat(new File(newDir("ask"), "package.json")).doesNotExist();
    assertThat(new File(newDir("ask"), "apps")).doesNotExist();
  }

  @Test
  @DisplayName("a frontend never gets the LLM client, whatever the description")
  void frontendWithLlmDescription() {
    tool(p -> "1. src/App.tsx — app", p -> "export const App = 1;")
        .createApp("Answers questions with a language model", "ask", "react");
    assertThat(appPlans()).hasSize(1);
    assertThat(appPlans().get(0)).doesNotContain(LLM_NOTE);
  }

  @Test
  @DisplayName("a backend without an LLM in the description gets no client")
  void backendWithoutLlm() {
    tool(p -> "1. NOTES.md — notes", p -> "# notes").createApp("Keeps a list", "list", "backend");
    assertThat(appPlans().get(0)).doesNotContain(LLM_NOTE);
  }

  private static String lines(String name, int count) {
    StringBuilder sb = new StringBuilder();
    for (int i = 0; i < count; i++) {
      sb.append("export const ").append(name).append(i).append(" = ").append(i).append(";\n");
    }
    return sb.toString();
  }

  @Test
  @DisplayName("a runaway file keeps its first answer unless the shorter one is shorter")
  void runawayShorterOnlyWhenShorter() throws Exception {
    String a = lines("a", 900);
    String b = lines("b", 900);
    String c = lines("c", 900);
    tool(
            p -> "1. src/api/a.ts — a\n2. src/api/b.ts — b\n3. src/api/c.ts — c\n",
            p -> {
              boolean shorter = p.contains("Keep it short");
              if (p.contains("complete content of: src/api/a.ts")) {
                return shorter ? "" : a;
              }
              if (p.contains("complete content of: src/api/b.ts")) {
                return shorter ? lines("bb", 1000) : b;
              }
              return shorter ? lines("cc", 900) : c;
            })
        .createApp("A library", "lib", "react");
    Path api = newDir("lib").toPath().resolve("apps/web/src/api");
    assertThat(Files.readString(api.resolve("a.ts"))).isEqualTo(a);
    assertThat(Files.readString(api.resolve("b.ts"))).isEqualTo(b);
    assertThat(Files.readString(api.resolve("c.ts"))).isEqualTo(c);
    assertThat(coderPrompts.stream().filter(p -> p.contains("Keep it short"))).hasSize(3);
  }

  @Test
  @DisplayName("parallel-types off: every repo is scaffolded on the calling thread")
  void sequentialWhenParallelOff() {
    props.getCreateApp().setParallelTypes(false);
    String report =
        tool(p -> "1. NOTES.md — readme", p -> "# readme").createApp("x", "shop", "react+backend");
    assertThat(coderOnVirtualThread).hasSize(2).containsOnly(false);
    assertThat(report.indexOf("## shop-app")).isLessThan(report.indexOf("## shop-api"));
  }

  @Test
  @DisplayName("each layer is checked once, after its last file")
  void oneCheckPerLayer() throws Exception {
    Path count = tmp.resolve("checks.txt");
    props.getCreateApp().setBuildEnabled(true);
    props.getCreateApp().setRepairRounds(0);
    props.getCreateApp().setWebLayerCheckCommand("echo checked >> '" + count + "'");
    props.getCreateApp().setWebBuildCommand("exit 0");
    tool(
            p ->
                "1. src/types/models.ts — types\n2. src/types/extra.ts — more types\n"
                    + "3. src/api/client.ts — client\n4. src/api/more.ts — more",
            p -> "export const x = 1;")
        .createApp("A todo app", "todo", "react");
    assertThat(Files.readAllLines(count)).hasSize(2);
  }

  @Test
  @DisplayName("CRUD templates: the core is the templates' only, without a stand-in index")
  void crudCoreWithoutIndex() {
    props.getCreateApp().setCrudTemplates(true);
    tool(
            p ->
                p.contains("list the kinds of data")
                    ? "{\"entities\": [{\"name\": \"Note\", \"fields\": [{\"name\":"
                        + " \"title\", \"type\": \"string\"}]}]}"
                    : "Nothing else is needed.",
            p -> "x")
        .createApp("Notes", "notes", "react");
    assertThat(newDir("notes").toPath().resolve("packages/core/src/types.ts")).exists();
    assertThat(newDir("notes").toPath().resolve("packages/core/src/index.ts")).doesNotExist();
  }
}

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
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.spy;

import dev.langchain4j.model.ollama.OllamaChatModel;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import net.blantz.gitagent.GitFixture;
import net.blantz.gitagent.config.GitAgentProperties;
import net.blantz.gitagent.git.GitRunner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.InOrder;
import org.springframework.test.util.ReflectionTestUtils;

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

  @Test
  @DisplayName("a planned file the scaffold wrote, which nothing stands in for, is left as written")
  void aScaffoldFileIsNotWrittenAgain() throws Exception {
    tool(p -> "1. lombok.config — x\n2. NOTES.md — notes", p -> "# notes")
        .createApp("A thing", "thing", "backend");
    assertThat(coderPrompts)
        .anyMatch(p -> p.contains("of: NOTES.md"))
        .noneMatch(p -> p.contains("of: lombok.config"));
    assertThat(Files.readString(newDir("thing").toPath().resolve("lombok.config")))
        .isEqualTo(Scaffolds.read("backend/lombok.config"));
  }

  @Test
  @DisplayName("the provided files are written before the files are generated, and again after")
  void providedFilesBeforeAndAfterTheFiles() {
    OllamaChatModel model =
        GitFixture.model(p -> p.contains("Repo name") ? "1. NOTES.md — n" : "x");
    AppGenerator generator =
        spy(new AppGenerator(git, props, new BuildVerifier(props), model, model));
    new CreateAppTool(git, props, generator, model, model).createApp("A thing", "thing", "backend");
    InOrder order = inOrder(generator);
    order
        .verify(generator)
        .addProvidedFiles(any(File.class), eq(CreateAppTool.AppType.BACKEND), anyString());
    order.verify(generator).checkLayer(any(), anyString(), any(File.class), any(), any(), any());
    order
        .verify(generator)
        .addProvidedFiles(any(File.class), eq(CreateAppTool.AppType.BACKEND), anyString());
    order.verify(generator).buildAndRepair(any(), anyString(), any(File.class), any());
  }

  @Test
  @DisplayName("a frontend added to an existing workspace leaves the workspace's root as it is")
  void anExistingWorkspaceRootIsKept() throws Exception {
    Path root = newDir("shop-app").toPath();
    Files.createDirectories(root.resolve("packages/core/src"));
    Files.writeString(root.resolve("package.json"), "{\"mine\": true}\n");
    Files.writeString(root.resolve("packages/core/src/index.ts"), "export const mine = 1;\n");
    AppGenerator.Spec spec =
        new AppGenerator.Spec("Shop", "shop-app", CreateAppTool.AppType.REACT_NATIVE, 0, "", null);

    ReflectionTestUtils.invokeMethod(
        tool(p -> "1. NOTES.md — notes", p -> "# notes"), "scaffold", spec, null);

    assertThat(Files.readString(root.resolve("package.json"))).isEqualTo("{\"mine\": true}\n");
    assertThat(Files.readString(root.resolve("packages/core/src/index.ts")))
        .isEqualTo("export const mine = 1;\n");
    assertThat(root.resolve("apps/mobile/app.json")).exists();
  }

  @Test
  @DisplayName("an interrupt while waiting for the parallel scaffolds fails the call and is kept")
  void interruptedWhileScaffolding() {
    CountDownLatch started = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    CreateAppTool t =
        tool(
            p -> {
              started.countDown();
              try {
                release.await(20, TimeUnit.SECONDS);
              } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
              }
              return "1. NOTES.md — notes";
            },
            p -> "# notes");
    List<AppGenerator.Spec> specs =
        List.of(
            new AppGenerator.Spec(
                "Q", "q-api", CreateAppTool.AppType.BACKEND, 8080, "", "com.example.q"),
            new AppGenerator.Spec("Q", "q-app", CreateAppTool.AppType.REACT, 0, "", null));
    Thread caller = Thread.currentThread();
    Thread releaser =
        Thread.ofPlatform()
            .daemon()
            .start(
                () -> {
                  // The scaffolds go on once the caller has given up waiting and waits for them.
                  try {
                    started.await(20, TimeUnit.SECONDS);
                    int parked = 0;
                    long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
                    while (parked < 3 && System.nanoTime() < until) {
                      Thread.sleep(20);
                      parked = caller.getState() == Thread.State.WAITING ? parked + 1 : 0;
                    }
                  } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                  }
                  release.countDown();
                });
    Thread.currentThread().interrupt();
    try {
      assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(t, "scaffoldAll", specs))
          .isInstanceOf(IllegalStateException.class)
          .hasMessage("Interrupted while scaffolding");
      assertThat(Thread.currentThread().isInterrupted()).isTrue();
    } finally {
      Thread.interrupted();
      releaser.interrupt();
    }
  }
}

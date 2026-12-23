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

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import net.blantz.gitagent.tools.CreateAppTool.AppType;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * The model-free generators' whole output, checked against golden files: the scaffolds and CRUD
 * templates of {@link CrudSampleTest}'s sample apps (whose real test is building them), their
 * planner notes, and the README and CLAUDE.md that {@link AppDocs} writes for them. A template
 * change shows here as a diff of the files it changes.
 *
 * <p>After an intended change, rewrite the golden files with {@code GOLDEN_UPDATE=1 ./gradlew
 * :git-agent:test --tests '*CrudGoldenTest'} and review the diff of {@code
 * src/test/resources/golden}.
 */
class CrudGoldenTest {

  private static final Path GOLDEN = Path.of("src/test/resources/golden");
  private static final String HEADER = "=== FILE: ";

  static Stream<Arguments> parts() {
    List<Arguments> parts = new ArrayList<>();
    for (String model : List.of("kitchen", "tasks", "clinic", "meals")) {
      for (String part : List.of("api", "web", "mobile", "notes", "outlines")) {
        parts.add(Arguments.of(model, part));
      }
    }
    parts.add(Arguments.of("meals", "scaffolds"));
    parts.add(Arguments.of("bare", "docs"));
    return parts.stream();
  }

  @ParameterizedTest(name = "{0}-{1}")
  @MethodSource("parts")
  void matchesGolden(String name, String part) throws IOException {
    Map<String, String> actual = generate(name, part);
    Path file = GOLDEN.resolve(name + "-" + part + ".txt");
    if (System.getenv("GOLDEN_UPDATE") != null) {
      Files.createDirectories(GOLDEN);
      Files.writeString(file, dump(actual));
    }
    Map<String, String> expected = parse(Files.readString(file));
    assertThat(actual.keySet())
        .as(file + ": the files")
        .containsExactlyElementsOf(expected.keySet());
    actual.forEach(
        (path, text) -> assertThat(text).as(file + ": " + path).isEqualTo(expected.get(path)));
  }

  // The contract's summaries name the endpoints in the API's docs; the last is only in the
  // contract.
  private static final String CONTRACT =
      """
      openapi: 3.0.3
      info: {title: x, version: '1'}
      paths:
        /api/pets:
          get: {summary: Every pet on file}
          post: {operationId: addPet}
        /api/only-here:
          get: {summary: Not in the code}
      """;

  /**
   * One part of a sample app: the scaffolds and workspace root (once, they differ only by name), an
   * app's templated files and its docs, or the planner notes.
   */
  static Map<String, String> generate(String name, String part) {
    if ("bare".equals(name)) {
      return bareDocs();
    }
    DomainModel model = DomainModel.parse(CrudSampleTest.MODELS.get(name));
    String pkg = "com.example." + name;
    String title = DomainModel.words(name);
    Scaffolds.Values values =
        new Scaffolds.Values(name + "-api", 8180, pkg, "4.2.0", "1.1.7", 21, 0.8, 0.6);
    Scaffolds.Values appValues = values.withRepoName(name + "-app");
    Map<String, String> out = new LinkedHashMap<>();
    Workspace.Split split = Workspace.split(CrudWeb.files(model, title));
    switch (part) {
      case "scaffolds" -> {
        Scaffolds.files(AppType.BACKEND, values).forEach((p, t) -> out.put("api/" + p, t));
        Scaffolds.files(AppType.REACT, appValues).forEach((p, t) -> out.put("web/" + p, t));
        Scaffolds.files(AppType.REACT_NATIVE, appValues)
            .forEach((p, t) -> out.put("mobile/" + p, t));
        Workspace.rootFiles(name + "-app", 0.6).forEach((p, t) -> out.put("root/" + p, t));
      }
      case "api" -> {
        Map<String, String> crud = CrudBackend.files(model, pkg);
        out.putAll(crud);
        Map<String, String> api = new LinkedHashMap<>(Scaffolds.files(AppType.BACKEND, values));
        api.merge(
            "src/main/resources/application.properties", CrudBackend.PROPERTIES, String::concat);
        api.putAll(crud);
        docs(
            out,
            new AppGenerator.Spec(
                title, name + "-api", AppType.BACKEND, 8180, CONTRACT, pkg, model),
            api,
            name + "-app");
      }
      case "web" -> {
        split.core().forEach((p, t) -> out.put(Workspace.CORE_DIR + "/" + p, t));
        out.putAll(split.app());
        Map<String, String> web = new LinkedHashMap<>(Scaffolds.files(AppType.REACT, appValues));
        web.putAll(split.app());
        docs(
            out,
            new AppGenerator.Spec(title, name + "-app", AppType.REACT, 8180, CONTRACT, pkg, model),
            web,
            name + "-api");
      }
      case "mobile" -> {
        Map<String, String> crud = CrudMobile.files(model, title);
        out.putAll(crud);
        Map<String, String> mobile =
            new LinkedHashMap<>(Scaffolds.files(AppType.REACT_NATIVE, appValues));
        mobile.putAll(crud);
        docs(
            out,
            new AppGenerator.Spec(title, name + "-app", AppType.REACT_NATIVE, 8180, "", pkg, model),
            mobile,
            null);
      }
      case "outlines" -> {
        // What a planner and coder see of each file (AppGenerator.outline), on real code.
        Map<String, String> all = new LinkedHashMap<>(Scaffolds.files(AppType.BACKEND, values));
        all.putAll(CrudBackend.files(model, pkg));
        split.core().forEach((p, t) -> all.put(Workspace.CORE_DIR + "/" + p, t));
        all.putAll(Scaffolds.files(AppType.REACT, appValues));
        all.putAll(split.app());
        Scaffolds.files(AppType.REACT_NATIVE, appValues)
            .forEach((p, t) -> all.put("mobile/" + p, t));
        CrudMobile.files(model, title).forEach((p, t) -> all.put("mobile/" + p, t));
        all.forEach((p, t) -> out.put(p, FileOutlines.outline(p, t)));
      }
      default -> {
        out.put("CrudBackend.notes", CrudBackend.notes(model, pkg));
        out.put("CrudWeb.notes", CrudWeb.notes(model));
        out.put("CrudMobile.notes", CrudMobile.notes(model));
        out.put("Workspace.notes(REACT)", Workspace.notes(split.core(), AppType.REACT));
        out.put(
            "Workspace.notes(REACT_NATIVE)", Workspace.notes(split.core(), AppType.REACT_NATIVE));
        for (AppType type : AppType.values()) {
          out.put("Scaffolds.notes(" + type + ")", Scaffolds.notes(type, values));
        }
      }
    }
    return out;
  }

  // A contract whose summaries name some of the controller's endpoints: a path item that isn't a
  // map, a key that isn't a method, an operation with only an operationId.
  private static final String BARE_CONTRACT =
      """
      openapi: 3.0.3
      paths:
        /api/items:
          parameters: []
          get: {summary: "All | every item"}
          post: {operationId: makeItem}
        /api/odd: just text
        /api/items/{id}:
          delete: {summary: Remove one}
      """;

  private static final String BARE_CONTROLLER =
      """
      package com.x.web;

      @RestController
      @RequestMapping("api/items")
      public class ItemController {
        @GetMapping
        public List<Item> list() { return null; }
        @PostMapping
        @ResponseStatus(HttpStatus.CREATED)
        public Item create(@RequestBody Item item) { return item; }
        @DeleteMapping("{id}")
        public void remove(@PathVariable long id) {}
        @PutMapping(value = "/{id}")
        public Item replaceAll(@PathVariable long id) { return null; }
        @PatchMapping("")
        public void touchEverything() {}
      }
      """;

  /**
   * README and CLAUDE.md of apps with none of what the templates add: no Lombok, Spotless, gate,
   * springdoc, rules, error handler or seeder; no API client, routes or styles; a contract or none,
   * a sibling or none.
   */
  private static Map<String, String> bareDocs() {
    Map<String, String> out = new LinkedHashMap<>();
    Map<String, String> api = new LinkedHashMap<>();
    api.put(
        "build.gradle.kts", "plugins { id(\"org.springframework.boot\") version \"3.5.16\" }\n");
    api.put("src/main/java/com/x/web/ItemController.java", BARE_CONTROLLER);
    api.put("src/main/java/com/x/Main.java", "class Main {}");
    api.put("src/test/java/com/x/web/ItemControllerTest.java", "class ItemControllerTest {}");
    api.put("src/main/java/com/other/Elsewhere.java", "class Elsewhere {}");
    api.put("README.md", "old");
    for (int i = 1; i <= 12; i++) {
      api.put("src/main/java/com/x/twelve/T" + (char) ('a' + i) + ".java", "");
      api.put("src/main/java/com/x/thirteen/T" + (char) ('a' + i) + ".java", "");
    }
    api.put("src/main/java/com/x/thirteen/Tz.java", "");
    AppGenerator.Spec backend =
        new AppGenerator.Spec(
            "An API.\n", "bare-api", AppType.BACKEND, 9000, BARE_CONTRACT, "com.x");
    put(out, "backend", AppDocs.fresh(backend, api, null));
    // Without controllers, the contract's endpoints; without either, none.
    Map<String, String> noControllers = Map.of("build.gradle.kts", "plugins {}");
    put(out, "backend-contract-only", AppDocs.fresh(backend, noControllers, "bare-web"));
    put(
        out,
        "backend-nothing",
        AppDocs.fresh(
            new AppGenerator.Spec("An API.", "bare-api", AppType.BACKEND, 9000, " ", "com.x"),
            noControllers,
            null));
    put(
        out,
        "backend-bad-contract",
        AppDocs.fresh(
            new AppGenerator.Spec("An API.", "bare-api", AppType.BACKEND, 9000, "a: [", "com.x"),
            noControllers,
            null));
    put(
        out,
        "backend-list-contract",
        AppDocs.fresh(
            new AppGenerator.Spec("An API.", "bare-api", AppType.BACKEND, 9000, "- a", "com.x"),
            noControllers,
            null));
    Map<String, String> web = new LinkedHashMap<>();
    web.put("package.json", "{\"name\": \"bare\"}");
    web.put("src/main.tsx", "");
    web.put("src/App.tsx", "export function App() { return null; }");
    web.put("src/vite-env.d.ts", "");
    web.put("src/pages/Home.css", "");
    web.put("src/pages/Home.tsx", "");
    web.put("src/pages/Home.test.tsx", "");
    web.put("other/x.ts", "");
    put(
        out,
        "web",
        AppDocs.fresh(
            new AppGenerator.Spec("A web app.", "bare-web", AppType.REACT, 9000, null, "com.x"),
            web,
            null));
    put(
        out,
        "web-sibling",
        AppDocs.fresh(
            new AppGenerator.Spec("A web app.", "bare-web", AppType.REACT, 9000, "x: 1", "com.x"),
            web,
            "bare-api"));
    Map<String, String> mobile = new LinkedHashMap<>();
    mobile.put("app/index.tsx", "");
    mobile.put("app.json", "{}");
    mobile.put("src/a b.ts", "");
    mobile.put("index.ts", "");
    put(
        out,
        "mobile",
        AppDocs.fresh(
            new AppGenerator.Spec("Mobile.", "bare-mobile", AppType.REACT_NATIVE, 9000, null, "x"),
            mobile,
            null));
    put(
        out,
        "mobile-sibling",
        AppDocs.fresh(
            new AppGenerator.Spec("Mobile.", "bare-mobile", AppType.REACT_NATIVE, 9000, "", "x"),
            mobile,
            "bare-api"));
    return out;
  }

  private static void put(Map<String, String> out, String name, Map<String, String> docs) {
    docs.forEach((p, t) -> out.put(name + "/" + p, t));
  }

  private static void docs(
      Map<String, String> out, AppGenerator.Spec spec, Map<String, String> files, String sibling) {
    AppDocs.fresh(spec, files, sibling).forEach((p, t) -> out.put("docs/" + p, t));
  }

  static String dump(Map<String, String> files) {
    StringBuilder sb = new StringBuilder();
    files.forEach(
        (path, text) -> sb.append(HEADER).append(path).append('\n').append(text).append('\n'));
    return sb.toString();
  }

  static Map<String, String> parse(String golden) {
    Map<String, String> files = new LinkedHashMap<>();
    String path = null;
    StringBuilder text = new StringBuilder();
    for (String line : golden.split("\n", -1)) {
      if (line.startsWith(HEADER)) {
        if (path != null) {
          files.put(path, text.substring(0, text.length() - 1));
        }
        path = line.substring(HEADER.length());
        text.setLength(0);
      } else {
        text.append(line).append('\n');
      }
    }
    if (path != null) {
      // The dump ends each file with one '\n', and split leaves an empty last element.
      files.put(path, text.substring(0, text.length() - 2));
    }
    return files;
  }
}

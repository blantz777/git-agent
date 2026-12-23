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

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.blantz.gitagent.tools.CreateAppTool.AppType;
import org.junit.jupiter.api.Test;

class AppDocsTest {

  private static final DomainModel TASKS = DomainModel.parse(DomainModelTest.TASKS);

  private static final String CONTROLLER =
      """
      package com.example.tasks.controller;

      @RestController
      @RequestMapping("/api/tasks")
      public class TaskController {
        @GetMapping
        public List<TaskDto> list() { return null; }

        @GetMapping("/{id}")
        public TaskDto get(@PathVariable Long id) { return null; }

        @PostMapping
        @ResponseStatus(HttpStatus.CREATED)
        public TaskDto create(@RequestBody TaskDto dto) { return null; }

        @PutMapping(value = "/{id}")
        public TaskDto update(@PathVariable Long id, @RequestBody TaskDto dto) { return null; }

        @DeleteMapping(path = "/{id}")
        public void delete(@PathVariable Long id) {}
      }
      """;

  private static final String REPORT_CONTROLLER =
      """
      @RestController
      public class OverdueController {
        @GetMapping("/api/tasks/overdue")
        public List<TaskDto> overdueTasks() { return null; }
      }
      """;

  private static final String CONTRACT =
      """
      openapi: 3.0.3
      info: { title: Tasks, version: "1" }
      paths:
        /api/tasks:
          get:
            summary: List the tasks
          post:
            summary: Create a task
        /api/tasks/{id}/comments:
          get:
            summary: A task's comments
      """;

  private static final String BUILD =
      """
      plugins {
          id("org.springframework.boot") version "3.5.16"
          id("com.diffplug.spotless") version "8.10.4"
          jacoco
      }
      java { toolchain { languageVersion = JavaLanguageVersion.of(21) } }
      dependencies { compileOnly("org.projectlombok:lombok") }
      tasks.jacocoTestCoverageVerification {
          violationRules { rule { limit { counter = "LINE"; minimum = "0.9".toBigDecimal() } } }
      }
      """;

  private static final String VITE =
      """
      export default defineConfig({
        server: { port: 5173, proxy: { '/api': 'http://localhost:8180' } },
        test: { coverage: { enabled: true, thresholds: { lines: 92.5 } } },
      });
      """;

  private static final String APP =
      """
      <Routes>
        <Route path="/" element={<DashboardPage />} />
        <Route path="/tasks" element={<TaskListPage />} />
        <Route path="/tasks/:id/edit" element={<TaskFormPage />} />
        {customRoutes.map((route) => (
          <Route key={route.path} path={route.path} element={route.element} />
        ))}
        <Route path="*" element={<p>Page not found.</p>} />
      </Routes>
      """;

  private static final String CUSTOM_ROUTES =
      """
      export const customRoutes: CustomRoute[] = [
        {
          path: '/tasks/overdue',
          label: 'Overdue Tasks',
          icon: 'clock',
          element: <OverdueTasksPage />,
        },
      ];
      """;

  private static AppGenerator.Spec api(String contract, DomainModel model) {
    return new AppGenerator.Spec(
        "Track a team's tasks",
        "tasks-api",
        AppType.BACKEND,
        8180,
        contract,
        "com.example.tasks",
        model);
  }

  private static AppGenerator.Spec web(DomainModel model) {
    return new AppGenerator.Spec(
        "Track a team's tasks", "tasks-web", AppType.REACT, 8180, "", "com.example.tasks", model);
  }

  private static Map<String, String> apiFiles() {
    Map<String, String> files = new LinkedHashMap<>();
    files.put("build.gradle.kts", BUILD);
    files.put("src/main/java/com/example/tasks/Application.java", "class Application {}");
    files.put("src/main/java/com/example/tasks/model/Task.java", "class Task {}");
    files.put("src/main/java/com/example/tasks/model/TaskStatus.java", "enum TaskStatus {}");
    files.put("src/main/java/com/example/tasks/service/TaskService.java", "class TaskService {}");
    files.put("src/main/java/com/example/tasks/service/TaskRules.java", "class TaskRules {}");
    files.put("src/main/java/com/example/tasks/controller/TaskController.java", CONTROLLER);
    files.put(
        "src/main/java/com/example/tasks/controller/OverdueController.java", REPORT_CONTROLLER);
    files.put("src/main/java/com/example/tasks/config/DataSeeder.java", "class DataSeeder {}");
    files.put("src/main/java/com/example/tasks/exception/ApiExceptionHandler.java", "class H {}");
    files.put("src/test/java/com/example/tasks/service/TaskServiceTest.java", "class T {}");
    return files;
  }

  private static Map<String, String> webFiles() {
    Map<String, String> files = new LinkedHashMap<>();
    files.put("package.json", "{ \"dependencies\": { \"react\": \"18.3.1\" } }");
    files.put("vite.config.ts", VITE);
    files.put("src/App.tsx", APP);
    files.put("src/customRoutes.tsx", CUSTOM_ROUTES);
    files.put("src/customDashboard.tsx", "export const dashboardCards = [];");
    files.put("src/api/client.ts", "export function request() {}");
    files.put("src/api/tasks.ts", "export function listTasks() {}");
    files.put("src/api/tasks.test.ts", "test");
    files.put("src/pages/TaskListPage.tsx", "export function TaskListPage() {}");
    files.put("src/pages/OverdueTasksPage.tsx", "export function OverdueTasksPage() {}");
    files.put("src/components/OverdueTasksCard.tsx", "export function OverdueTasksCard() {}");
    files.put("src/index.css", ".card {}");
    return files;
  }

  // ── Endpoints ─────────────────────────────────────────────────────────────

  @Test
  void endpointsComeFromTheControllers() {
    List<AppDocs.Endpoint> endpoints = AppDocs.endpoints(apiFiles(), "");

    assertThat(endpoints)
        .extracting(e -> e.method() + " " + e.path())
        .containsExactly(
            "GET /api/tasks",
            "POST /api/tasks",
            "GET /api/tasks/overdue",
            "GET /api/tasks/{id}",
            "PUT /api/tasks/{id}",
            "DELETE /api/tasks/{id}");
    assertThat(endpoints.get(0).what()).isEqualTo("List");
    assertThat(endpoints.get(2).what()).isEqualTo("Overdue tasks");
  }

  @Test
  void theContractNamesWhatAnEndpointDoes() {
    List<AppDocs.Endpoint> endpoints = AppDocs.endpoints(apiFiles(), CONTRACT);

    assertThat(endpoints.get(0).what()).isEqualTo("List the tasks");
    assertThat(endpoints.get(1).what()).isEqualTo("Create a task");
    // An endpoint the contract has but the code doesn't is left out: the code is what runs.
    assertThat(endpoints).noneMatch(e -> e.path().endsWith("/comments"));
  }

  @Test
  void withoutControllersTheContractListsTheEndpoints() {
    List<AppDocs.Endpoint> endpoints = AppDocs.endpoints(Map.of(), CONTRACT);

    assertThat(endpoints)
        .extracting(e -> e.method() + " " + e.path() + " " + e.what())
        .containsExactly(
            "GET /api/tasks List the tasks",
            "POST /api/tasks Create a task",
            "GET /api/tasks/{id}/comments A task's comments");
    assertThat(AppDocs.endpoints(Map.of(), "not: [valid")).isEmpty();
    assertThat(AppDocs.endpoints(Map.of(), "paths: nope")).isEmpty();
  }

  // ── Gates and pages ───────────────────────────────────────────────────────

  @Test
  void readsTheCoverageGatesFromTheBuildFiles() {
    assertThat(AppDocs.coverageGate(AppType.BACKEND, apiFiles())).isEqualTo("90");
    assertThat(AppDocs.coverageGate(AppType.REACT, webFiles())).isEqualTo("92.5");
    assertThat(AppDocs.coverageGate(AppType.BACKEND, Map.of("build.gradle.kts", ""))).isEmpty();
    assertThat(AppDocs.coverageGate(AppType.REACT_NATIVE, webFiles())).isEmpty();
  }

  @Test
  void pagesComeFromTheRoutes() {
    assertThat(AppDocs.pages(webFiles()))
        .extracting(p -> p.path() + " " + p.page())
        .containsExactly(
            "/ DashboardPage",
            "/tasks TaskListPage",
            "/tasks/:id/edit TaskFormPage",
            "/tasks/overdue OverdueTasksPage");
  }

  // ── README ────────────────────────────────────────────────────────────────

  @Test
  void backendReadme() {
    String readme = AppDocs.docs(api(CONTRACT, TASKS), apiFiles(), "tasks-web").get("README.md");

    assertThat(readme)
        .startsWith("# tasks-api\n\nTrack a team's tasks")
        .contains("Spring Boot 3.5.16")
        .contains("./gradlew bootRun")
        .contains("http://localhost:8180")
        .contains("./gradlew build")
        .contains("at least 90% of lines")
        .contains("| GET | `/api/tasks` | List the tasks |")
        .contains("| GET | `/api/tasks/overdue` | Overdue tasks |")
        .contains("tasks-web")
        .contains("`openapi.yaml`")
        // The entities, with what each is for.
        .contains("| Member | Add someone to the team so tasks can be assigned to them. |")
        .contains("email email required unique");
  }

  @Test
  void aDocumentedApiLinksItsSwaggerUi() {
    Map<String, String> files = apiFiles();
    files.put("build.gradle.kts", BUILD + "\nimplementation(\"org.springdoc:springdoc-openapi\")");

    assertThat(AppDocs.docs(api("", null), files, null).get("README.md"))
        .contains("Swagger UI: http://localhost:8180/swagger-ui.html");
    assertThat(AppDocs.docs(api("", null), apiFiles(), null).get("README.md"))
        .doesNotContain("Swagger");
  }

  @Test
  void webReadme() {
    String readme = AppDocs.docs(web(TASKS), webFiles(), "tasks-api").get("README.md");

    assertThat(readme)
        .contains("React 18")
        .contains("npm install")
        .contains("npm run dev")
        .contains("http://localhost:5173")
        .contains("`/api` → http://localhost:8180")
        .contains("npm test")
        .contains("at least 92.5% of lines")
        .contains("npm run build")
        .contains("Start tasks-api first")
        .contains("| `/tasks/overdue` | Overdue tasks |")
        .doesNotContain("| GET |");
  }

  @Test
  void readmeWithoutAModelOrSibling() {
    String readme = AppDocs.docs(api("", null), apiFiles(), null).get("README.md");

    assertThat(readme)
        .doesNotContain("## Entities")
        .doesNotContain("openapi.yaml")
        .doesNotContain("Start ")
        .contains("| DELETE | `/api/tasks/{id}` | Delete |");
  }

  @Test
  void mobileReadme() {
    AppGenerator.Spec mobile =
        new AppGenerator.Spec(
            "Notes on the go", "notes-mobile", AppType.REACT_NATIVE, 8180, "", "");
    Map<String, String> docs = AppDocs.docs(mobile, Map.of("package.json", "{}"), "notes-api");

    assertThat(docs.get("README.md")).contains("Expo").contains("npx expo start");
    assertThat(docs.get("CLAUDE.md")).contains("npx tsc --noEmit");
  }

  // ── CLAUDE.md ─────────────────────────────────────────────────────────────

  @Test
  void backendClaudeMd() {
    String claude = AppDocs.docs(api(CONTRACT, TASKS), apiFiles(), "tasks-web").get("CLAUDE.md");

    assertThat(claude)
        .contains("`com.example.tasks`")
        .contains("`model/`")
        .contains("Task, TaskStatus")
        .contains("`service/`")
        .contains("<Entity>Rules")
        .contains("Spotless")
        .contains("Lombok")
        .contains("records")
        .contains("@WebMvcTest")
        .contains("Spring's `ObjectMapper`")
        .contains("at least 90% of lines")
        .contains("change `openapi.yaml` and tasks-web together")
        .doesNotContain("Spring Boot 4:")
        .doesNotContain("TaskServiceTest");
  }

  @Test
  void backendClaudeMdOnBoot4() {
    Map<String, String> files = apiFiles();
    files.put("build.gradle.kts", BUILD.replace("3.5.16", "4.2.0"));
    String claude = AppDocs.docs(api(CONTRACT, TASKS), files, "tasks-web").get("CLAUDE.md");

    assertThat(claude)
        .contains("Spring Boot 4: `@WebMvcTest`")
        .contains("`tools.jackson.databind.ObjectMapper`");
  }

  @Test
  void webClaudeMd() {
    String claude = AppDocs.docs(web(TASKS), webFiles(), "tasks-api").get("CLAUDE.md");

    assertThat(claude)
        .contains("`api/`")
        .contains("client, tasks")
        .contains("`pages/`")
        .contains("`@/`")
        .contains("export function App")
        .contains("src/customRoutes.tsx")
        .contains("src/customDashboard.tsx")
        .contains("request()")
        .contains("vi.mock")
        .contains("MemoryRouter")
        .contains("at least 92.5% of lines");
  }

  @Test
  void claudeMdLeavesOutConventionsTheAppDoesNotHave() {
    Map<String, String> bare = new LinkedHashMap<>(webFiles());
    bare.remove("src/customRoutes.tsx");
    bare.remove("src/customDashboard.tsx");
    bare.remove("src/api/client.ts");
    String claude = AppDocs.docs(web(null), bare, null).get("CLAUDE.md");

    assertThat(claude)
        .doesNotContain("customRoutes")
        .doesNotContain("customDashboard")
        .doesNotContain("request()")
        .doesNotContain("openapi.yaml");
  }

  // ── Keeping them current ──────────────────────────────────────────────────

  @Test
  void refreshReplacesOnlyTheGeneratedBlocks() {
    Map<String, String> files = apiFiles();
    Map<String, String> first = AppDocs.docs(api("", TASKS), files, null);
    String edited =
        first.get("README.md").replace("Track a team's tasks", "Track a team's tasks, by hand")
            + "\n## Notes\n\nOur own notes.\n";
    files.put("README.md", edited);
    files.put("CLAUDE.md", first.get("CLAUDE.md"));
    files.put(
        "src/main/java/com/example/tasks/controller/LabelController.java",
        "@RequestMapping(\"/api/labels\") class LabelController { @GetMapping List<X> list() {} }");

    // enhance_app has no domain model: the entities block stays as create_app wrote it.
    Map<String, String> again = AppDocs.docs(api("", null), files, null);

    assertThat(again.get("README.md"))
        .contains("Track a team's tasks, by hand")
        .contains("Our own notes.")
        .contains("| GET | `/api/labels` | List |")
        .contains("| Member |");
    assertThat(again.get("CLAUDE.md")).contains("LabelController");
  }

  @Test
  void refreshKeepsAHandWrittenFileWithoutBlocks() {
    assertThat(
            AppDocs.merged("# Mine\n", "<!-- git-agent:x start -->\nnew\n<!-- git-agent:x end -->"))
        .isEqualTo("# Mine\n");
    assertThat(AppDocs.merged(null, "fresh")).isEqualTo("fresh");
  }

  @Test
  void createAppWritesFreshDocsOverAnyPlannedOnes() {
    Map<String, String> files = apiFiles();
    files.put("README.md", "# Something the coder wrote\n");

    assertThat(AppDocs.fresh(api("", TASKS), files, null).get("README.md"))
        .startsWith("# tasks-api");
    assertThat(AppDocs.covers("README.md")).isTrue();
    assertThat(AppDocs.covers("CLAUDE.md")).isTrue();
    assertThat(AppDocs.covers("docs/README.md")).isFalse();
  }

  // ── Siblings ──────────────────────────────────────────────────────────────

  @Test
  void theSiblingIsTheOtherHalfOfThePair() {
    Map<String, AppType> repos = new LinkedHashMap<>();
    repos.put("t-api", AppType.BACKEND);
    repos.put("t-mobile", AppType.REACT_NATIVE);
    repos.put("t-web", AppType.REACT);

    assertThat(AppDocs.sibling(AppType.BACKEND, repos)).isEqualTo("t-web");
    assertThat(AppDocs.sibling(AppType.REACT, repos)).isEqualTo("t-api");
    assertThat(AppDocs.sibling(AppType.REACT_NATIVE, repos)).isEqualTo("t-api");
    assertThat(AppDocs.sibling(AppType.BACKEND, Map.of("m", AppType.REACT_NATIVE))).isEqualTo("m");
    assertThat(AppDocs.sibling(AppType.REACT, Map.of("w", AppType.REACT))).isNull();
  }
}

package com.lantz.gitagent.tools;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** The shape of the generated web app; {@link CrudSampleTest} writes whole apps to build. */
class CrudWebTest {

  private final DomainModel model = DomainModel.parse(DomainModelTest.TASKS);
  private final Map<String, String> files = CrudWeb.files(model, "Team tasks");

  @Test
  void filesPerEntity() {
    assertThat(files)
        .containsKeys(
            "src/types.ts",
            "src/labels.ts",
            "src/api/client.ts",
            "src/api/tasks.ts",
            "src/api/tasks.test.ts",
            "src/pages/TaskListPage.tsx",
            "src/pages/TaskFormPage.tsx",
            "src/pages/ProjectDetailPage.tsx",
            "src/pages/ProjectDetailPage.test.tsx",
            "src/customRoutes.tsx",
            "src/customDashboard.tsx",
            "src/icons.tsx",
            "src/icons.test.tsx",
            "src/pages/DashboardPage.tsx",
            "src/pages/DashboardPage.test.tsx",
            "src/App.tsx",
            "src/App.test.tsx",
            "src/index.css",
            "src/test/samples.ts");
    // Nothing refers to a task: no detail page.
    assertThat(files).doesNotContainKey("src/pages/TaskDetailPage.tsx");
    assertThat(files.keySet().stream().filter(CrudWeb::rewritable))
        .containsExactly(CrudWeb.CUSTOM_ROUTES, CrudWeb.CUSTOM_DASHBOARD);
  }

  @Test
  void typesAndApi() {
    assertThat(files.get("src/types.ts"))
        .contains("export type Priority = 'LOW' | 'MEDIUM' | 'HIGH';")
        .contains("export const PRIORITY_VALUES: Priority[]")
        .contains("  projectId: number;\n  assigneeId: number | null;\n  title: string;")
        .contains("export type TaskInput = Omit<Task, 'id'>;");
    assertThat(files.get("src/api/tasks.ts"))
        .contains("export interface TaskFilter {\n  projectId?: number;\n  assigneeId?: number;")
        .contains("request<Task[]>(`/tasks${query({ ...filter })}`)");
    assertThat(files.get("src/api/members.ts"))
        .contains("export function listMembers(): Promise<Member[]>")
        .doesNotContain("query");
    assertThat(files.get("src/labels.ts")).contains("return row.title;");
  }

  @Test
  void pages() {
    assertThat(files.get("src/pages/TaskFormPage.tsx"))
        .contains("<select id=\"task-priority\" value={form.priority}")
        .contains("assigneeId: form.assigneeId === '' ? null : Number(form.assigneeId),")
        .contains("projectId: Number(form.projectId),")
        .contains("<option value=\"\">None</option>");
    assertThat(files.get("src/pages/ProjectDetailPage.tsx"))
        .contains("listTasks({ projectId: key })")
        .contains("<h2>Tasks</h2>");
    assertThat(files.get("src/App.tsx"))
        .contains("<span className=\"brand-name\">Team tasks</span>")
        .contains("<Route path=\"/projects/:id\" element={<ProjectDetailPage />} />")
        .contains("<span className=\"brand-mark\">T</span>");
  }

  @Test
  void twoReferencesToOneEntity() {
    DomainModel games =
        DomainModel.parse(
            """
            {"entities": [
              {"name": "Team", "fields": [{"name": "name", "type": "string", "required": true}]},
              {"name": "Game", "fields": [
                {"name": "home", "type": "ref", "ref": "Team", "required": true},
                {"name": "away", "type": "ref", "ref": "Team", "required": true}
              ]}
            ]}
            """);
    Map<String, String> web = CrudWeb.files(games, "Games");
    assertThat(web.get("src/pages/TeamDetailPage.tsx"))
        .contains("<h2>Games (home)</h2>")
        .contains("<h2>Games (away)</h2>")
        .contains("listGames({ homeId: key })");
    // A game has no text to name it: its id does.
    assertThat(web.get("src/labels.ts")).contains("return `#${row.id}`;");
    assertThat(CrudWeb.labelText(games, games.entity("Game"), 3)).isEqualTo("#3");
  }

  @Test
  void notesNameThePagesAndTheRoutesHook() {
    assertThat(CrudWeb.notes(model))
        .contains("for each of Member, Project, Task")
        .contains("src/customRoutes.tsx")
        .contains("- Project (/api/projects):")
        // Run 54: the examples (a week view, a report) became pages nobody asked for.
        .contains("add no page the description doesn't name")
        .doesNotContain("WeekPage")
        .doesNotContain("week view");
    assertThat(Set.copyOf(files.keySet())).hasSize(files.size());
  }

  @Test
  void kitchenSink() {
    // Every field type and flag: the samples build these for real; here, every file is written.
    Map<String, String> all = CrudWeb.files(DomainModel.parse(DomainModelTest.KITCHEN), "Kitchen");
    assertThat(all.values()).allMatch(content -> !content.isBlank());
  }

  @Test
  void shellAndDashboard() {
    assertThat(files.get("src/App.tsx"))
        .contains("<aside className=\"sidebar\">")
        .contains("<Icon name=\"person\" />")
        .contains("<Icon name=\"dashboard\" />")
        .contains("<Route path=\"/\" element={<DashboardPage />} />")
        .doesNotContain("<Navigate");
    assertThat(files.get("src/pages/DashboardPage.tsx"))
        .contains("listMembers()")
        .contains("listProjects()")
        .contains("className=\"stats\"")
        .contains("dashboardCards.map(")
        // The last entity with a date: the latest rows by it.
        .contains("<h2>Recent projects</h2>")
        .contains(".sort((a, b) => (b.dueDate ?? '').localeCompare(a.dueDate ?? ''))");
    // Run 65: the app's own cards (with their own API calls) stay out of these tests.
    assertThat(files.get("src/pages/DashboardPage.test.tsx"))
        .contains("dashboardCards.splice(0);")
        .contains("dashboardCards.splice(0, dashboardCards.length, ...ownCards);");
    assertThat(files.get("src/App.test.tsx")).contains("dashboardCards.splice(0);");
    assertThat(files.get(CrudWeb.CUSTOM_DASHBOARD))
        .contains("export const dashboardCards: DashboardCard[] = [];");
    assertThat(files.get("src/icons.tsx")).contains("export type IconName =").contains("'syringe'");
  }

  @Test
  void styledFormsAndLists() {
    assertThat(files.get("src/pages/MemberFormPage.tsx"))
        .contains("<Link className=\"back\" to=\"/members\">")
        .contains("Add someone to the team so tasks can be assigned to them.")
        .contains("placeholder=\"Ada Lovelace\"")
        .contains("Must be unique across all members.")
        .contains("{editing ? 'Save changes' : 'Create member'}")
        .contains("className=\"form card\"");
    assertThat(files.get("src/pages/TaskFormPage.tsx")).contains("Must be above zero.");
    assertThat(files.get("src/pages/ProjectFormPage.tsx"))
        .contains("Can't be in the past.")
        .doesNotContain("className=\"subtitle\"");
    assertThat(files.get("src/pages/TaskListPage.tsx"))
        .contains("aria-label=\"Filter tasks\"")
        .contains("<span className=\"badge\">{words(row.priority)}</span>")
        .contains("No tasks match.");
  }
}

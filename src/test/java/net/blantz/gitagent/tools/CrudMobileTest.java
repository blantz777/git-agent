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

import java.util.Map;
import org.junit.jupiter.api.Test;

class CrudMobileTest {

  private static final DomainModel TASKS = DomainModel.parse(DomainModelTest.TASKS);
  private static final DomainModel KITCHEN = DomainModel.parse(DomainModelTest.KITCHEN);

  @Test
  void screensPerEntityOverTheCore() {
    Map<String, String> files = CrudMobile.files(TASKS, "Tasks");

    assertThat(files)
        .containsKeys(
            "src/form.ts",
            "src/components/EntityList.tsx",
            "src/components/EntityForm.tsx",
            "src/fields.ts",
            CrudMobile.CUSTOM_SCREENS,
            "app/index.tsx",
            "app/tasks/index.tsx",
            "app/tasks/new.tsx",
            "app/tasks/[id].tsx",
            "test/tasks.test.tsx",
            "app/members/index.tsx");
    assertThat(files.get("app/tasks/index.tsx"))
        .contains("import { listTasks } from '@app/core/api/tasks'")
        .contains("import { taskLabel } from '@app/core/labels'")
        .contains("href={(row) => `/tasks/${row.id}`}");
    assertThat(files.get("app/tasks/[id].tsx"))
        .contains("load={() => getTask(key)}")
        .contains("remove={() => deleteTask(key)}");
    assertThat(files.get("app/index.tsx"))
        .contains("{ href: '/projects', label: 'Projects' }")
        .contains("title: 'Tasks'");
  }

  @Test
  void eachFieldHasItsKindAndAReferenceItsOptions() {
    String fields = CrudMobile.files(TASKS, "Tasks").get("src/fields.ts");

    assertThat(fields)
        .contains("export const taskFields: FieldSpec[] = [")
        .contains(
            "{ key: 'projectId', label: 'Project', kind: 'ref', required: true, options: () =>"
                + " listProjects().then((rows) => rows.map((r) => ({ value: r.id, label:"
                + " projectLabel(r) }))) }")
        .contains("kind: 'choice', required: true, choices: ['LOW', 'MEDIUM', 'HIGH']")
        .contains("kind: 'decimal'")
        .contains("kind: 'email'")
        .contains("kind: 'multiline'")
        .contains("kind: 'date'")
        .contains("import { listProjects } from '@app/core/api/projects';");
    // Each module once, however many fields refer to it.
    assertThat(fields.split("import \\{ listProjects \\}", -1)).hasSize(2);
  }

  @Test
  void testsMockTheRelatedModulesAndTheRouter() {
    String test = CrudMobile.files(TASKS, "Tasks").get("test/tasks.test.tsx");

    assertThat(test)
        .contains("jest.mock('@app/core/api/tasks');")
        .contains("jest.mock('@app/core/api/projects');")
        .contains("jest.mock('@app/core/api/members');")
        .contains("jest.mocked(listProjects).mockResolvedValue([sampleProject(1)]);")
        .contains("const mockBack = jest.fn();")
        .contains("await render(<New />);")
        .contains("await fireEvent.press(screen.getByLabelText('priority:LOW'));")
        .contains("await fireEvent.press(await screen.findByLabelText('projectId:1'));")
        .contains("await waitFor(() => expect(createTask).toHaveBeenCalledTimes(1));")
        .contains("findByDisplayValue(String(row.title))");
  }

  @Test
  void anEntityWithOnlyPickedFieldsWaitsForItsLoad() {
    String json =
        """
        {"entities": [
          {"name": "Flag", "fields": [{"name": "on", "type": "boolean"}]}
        ]}
        """;

    String test = CrudMobile.files(DomainModel.parse(json), "Flags").get("test/flags.test.tsx");

    assertThat(test).contains("await waitFor(() => expect(getFlag).toHaveBeenCalledWith(1));");
  }

  @Test
  void theEditScreenWaitsForTheFirstFieldShownInATextInput_notAPickedOne() {
    String json =
        """
        {"entities": [
          {"name": "Job", "fields": [
            {"name": "status", "type": "enum", "values": ["OPEN", "DONE"]},
            {"name": "title", "type": "string"}
          ]}
        ]}
        """;

    String test = CrudMobile.files(DomainModel.parse(json), "Jobs").get("test/jobs.test.tsx");

    assertThat(test)
        .contains("findByDisplayValue(String(row.title))")
        .doesNotContain("findByDisplayValue(String(row.status))");
  }

  @Test
  void eachImportOfTheFieldSpecsIsWrittenOnce_whateverNumberOfReferences() {
    java.util.List<String> imports =
        CrudMobile.files(KITCHEN, "Kitchen")
            .get("src/fields.ts")
            .lines()
            .filter(l -> l.startsWith("import "))
            .toList();

    assertThat(imports).isNotEmpty().doesNotHaveDuplicates();
  }

  @Test
  void aSelfReferenceMocksNothingTwice() {
    Map<String, String> files = CrudMobile.files(KITCHEN, "Kitchen");

    files.forEach(
        (path, text) -> {
          if (path.startsWith("test/") && path.endsWith(".test.tsx")) {
            for (String line : text.lines().filter(l -> l.startsWith("jest.mock('@app")).toList()) {
              assertThat(text.split(java.util.regex.Pattern.quote(line), -1)).hasSize(2);
            }
          }
        });
  }

  @Test
  void theCoderIsToldWhatIsWrittenAndWhereItsScreensGo() {
    assertThat(CrudMobile.notes(TASKS))
        .contains("/members, /projects, /tasks")
        .contains(CrudMobile.CUSTOM_SCREENS)
        .contains("`await render(...)`");
    assertThat(CrudMobile.rewritable(CrudMobile.CUSTOM_SCREENS)).isTrue();
    assertThat(CrudMobile.rewritable("app/index.tsx")).isFalse();
  }
}

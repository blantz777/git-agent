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
import java.util.Set;
import org.junit.jupiter.api.Test;

/** The shape of the generated backend; {@link CrudSampleTest} writes whole apps to build. */
class CrudBackendTest {

  private static final String MAIN = "src/main/java/com/example/t/";
  private static final String TEST = "src/test/java/com/example/t/";

  private final Map<String, String> files =
      CrudBackend.files(DomainModel.parse(DomainModelTest.TASKS), "com.example.t");

  @Test
  void filesPerEntity() {
    assertThat(files)
        .containsKeys(
            MAIN + "model/Task.java",
            MAIN + "model/Priority.java",
            MAIN + "model/TaskStatus.java",
            MAIN + "dto/TaskDto.java",
            MAIN + "repository/TaskRepository.java",
            MAIN + "service/TaskService.java",
            MAIN + "service/TaskRules.java",
            MAIN + "controller/TaskController.java",
            MAIN + "exception/ApiExceptionHandler.java",
            MAIN + "config/DataSeeder.java",
            TEST + "service/TaskServiceTest.java",
            TEST + "controller/TaskControllerTest.java",
            TEST + "exception/ApiExceptionHandlerTest.java");
    assertThat(files.keySet().stream().filter(CrudBackend::rewritable))
        .containsExactlyInAnyOrder(
            MAIN + "service/TaskRules.java",
            MAIN + "service/MemberRules.java",
            MAIN + "service/ProjectRules.java");
  }

  @Test
  void serviceChecks() {
    String member = files.get(MAIN + "service/MemberService.java");
    assertThat(member)
        .contains("repository.existsByEmail(dto.email())")
        .contains("repository.existsByEmailAndIdNot(dto.email(), id)")
        .contains("taskRepository.existsByAssigneeId(id)")
        .contains("409 if other rows still refer to it")
        // A file's own package isn't imported.
        .doesNotContain("import com.example.t.service.");
    String task = files.get(MAIN + "service/TaskService.java");
    assertThat(task)
        .contains("public List<TaskDto> list(Long projectId, Long assigneeId)")
        .contains("HttpStatus.BAD_REQUEST, \"Project \" + dto.projectId() + \" not found\"")
        .contains("rules.check(before, entity);")
        .doesNotContain("409 if other rows");
    assertThat(files.get(MAIN + "dto/TaskDto.java"))
        .contains("@NotNull Long projectId")
        .contains("@NotBlank @Size(max = 255) String title")
        .contains("@Positive BigDecimal estimateHours");
    assertThat(files.get(MAIN + "dto/ProjectDto.java"))
        .contains("@FutureOrPresent LocalDate dueDate");
    assertThat(files.get(MAIN + "controller/TaskController.java"))
        .contains("@RequestMapping(\"/api/tasks\")")
        .contains("@RequestParam(name = \"projectId\", required = false) Long projectId");
  }

  @Test
  void entitiesUseLombok() {
    String task = files.get(MAIN + "model/Task.java");
    assertThat(task)
        .contains("import lombok.Data;")
        .contains("@Data\n@Entity\n")
        .doesNotContain("public Long getId()")
        .doesNotContain("public void set");
    // A reference stays out of toString, equals and hashCode: no walk through related rows.
    assertThat(task)
        .contains(
            "    @ToString.Exclude\n    @EqualsAndHashCode.Exclude\n    @ManyToOne(optional ="
                + " false)\n");
    // DTOs stay records.
    assertThat(files.get(MAIN + "dto/TaskDto.java")).contains("public record TaskDto(");
  }

  @Test
  void clashingNamesAreQualified() {
    Map<String, String> table =
        CrudBackend.files(
            DomainModel.parse(
                "{\"entities\": [{\"name\": \"Column\", \"fields\": [{\"name\": \"k\", \"type\":"
                    + " \"enum\", \"enum\": \"EnumType\", \"values\": [\"A\"]}]}]}"),
            "p");
    assertThat(table.get("src/main/java/p/model/Column.java"))
        .contains("@Enumerated(jakarta.persistence.EnumType.STRING)")
        .doesNotContain("import jakarta.persistence.Column;")
        .contains("public class Column {");
  }

  @Test
  void imports() {
    CrudBackend.Imports im = new CrudBackend.Imports(Set.of("Table"));
    assertThat(im.use("jakarta.persistence.Table")).isEqualTo("jakarta.persistence.Table");
    assertThat(im.use("p.model.Table")).isEqualTo("Table");
    assertThat(im.use("java.util.List")).isEqualTo("List");
    assertThat(im.use("java.util.List")).isEqualTo("List");
    assertThat(im.use("java.awt.List")).isEqualTo("java.awt.List");
    assertThat(im.use("java.lang.String")).isEqualTo("String");
    im.statik("org.mockito.Mockito.when");
    assertThat(im.block("p.model"))
        .isEqualTo("import static org.mockito.Mockito.when;\n\nimport java.util.List;\n");
    assertThat(new CrudBackend.Imports(Set.of()).block("x")).isEmpty();
  }

  @Test
  void notesNameTheFilesAndTheRulesHook() {
    String notes = CrudBackend.notes(DomainModel.parse(DomainModelTest.TASKS), "com.example.t");
    assertThat(notes)
        .contains("for each of Member, Project, Task")
        .contains("com.example.t.service.<Entity>Rules")
        .contains("- Task (/api/tasks):")
        // Run 54: examples in the notes became endpoints nobody asked for.
        .contains("Each extra endpoint the description names, and no other")
        .doesNotContain("week view");
    assertThat(CrudBackend.snake("mealPlans")).isEqualTo("meal_plans");
  }

  @Test
  void kitchenSink() {
    // Every field type and flag: the samples build these for real; here, every file is written.
    Map<String, String> all = CrudBackend.files(DomainModel.parse(DomainModelTest.KITCHEN), "k");
    assertThat(all.values()).allMatch(content -> !content.isBlank());
  }
}

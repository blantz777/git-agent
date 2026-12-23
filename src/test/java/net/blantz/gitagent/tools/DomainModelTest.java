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

import java.util.List;
import net.blantz.gitagent.tools.DomainModel.Entity;
import net.blantz.gitagent.tools.DomainModel.Field;
import net.blantz.gitagent.tools.DomainModel.Type;
import org.junit.jupiter.api.Test;

class DomainModelTest {

  static final String TASKS =
      """
      Here is the model:
      ```json
      {"entities": [
        {"name": "task", "icon": "Clipboard", "fields": [
          {"name": "project", "type": "ref", "ref": "Project", "required": true},
          {"name": "assignee", "type": "ref", "ref": "Member"},
          {"name": "title", "type": "string", "required": true},
          {"name": "priority", "type": "enum", "values": ["low", "MEDIUM", "High"], "required": true},
          {"name": "status", "type": "enum", "enum": "TaskStatus", "values": ["TODO", "IN_PROGRESS", "DONE"]},
          {"name": "estimate_hours", "type": "decimal", "positive": true}
        ]},
        {"name": "Member", "icon": "person", "purpose": "Add someone to the team so tasks can be assigned to them.", "fields": [
          {"name": "id", "type": "int"},
          {"name": "name", "type": "string", "required": true, "example": "Ada Lovelace"},
          {"name": "email", "type": "email", "required": true, "unique": true, "example": "ada@example.com"}
        ]},
        {"name": "Project", "fields": [
          {"name": "name", "type": "string", "required": true, "unique": true},
          {"name": "description", "type": "text"},
          {"name": "dueDate", "type": "date", "notPast": true}
        ]}
      ]}
      ```
      """;

  /** Every field type, required and not, every flag, a self-reference, two references to one. */
  static final String KITCHEN =
      """
      {"entities": [
        {"name": "Visit", "fields": [
          {"name": "host", "type": "ref", "ref": "Owner", "required": true},
          {"name": "guestId", "type": "ref", "ref": "Owner"},
          {"name": "score", "type": "int"}
        ]},
        {"name": "Owner", "fields": [
          {"name": "name", "type": "string", "required": true, "unique": true},
          {"name": "nickname", "type": "string"},
          {"name": "email", "type": "email", "required": true, "unique": true},
          {"name": "backup email", "type": "email"},
          {"name": "bio", "type": "text", "required": true},
          {"name": "notes", "type": "text"},
          {"name": "age", "type": "int", "required": true, "positive": true, "unique": true},
          {"name": "rank", "type": "int"},
          {"name": "budget", "type": "decimal", "required": true},
          {"name": "rating", "type": "decimal", "positive": true},
          {"name": "active", "type": "boolean", "required": true},
          {"name": "vip", "type": "boolean"},
          {"name": "born", "type": "date", "required": true},
          {"name": "due", "type": "date", "notPast": true},
          {"name": "seen at", "type": "datetime", "required": true},
          {"name": "next visit", "type": "datetime", "notPast": true},
          {"name": "level", "type": "enum", "values": ["LOW", "HIGH"], "required": true},
          {"name": "mood", "type": "enum", "values": ["HAPPY", "SAD"]},
          {"name": "mentor", "type": "ref", "ref": "Owner"},
          {"name": "default", "type": "string"}
        ]}
      ]}
      """;

  @Test
  void edges() {
    assertThat(DomainModel.plural("Person")).isEqualTo("people");
    assertThat(DomainModel.plural("SalesPerson")).isEqualTo("salesPeople");
    assertThat(DomainModel.pascal("2nd place")).isEqualTo("X2ndPlace");
    assertThat(DomainModel.pascal(" - ")).isEmpty();
    assertThat(DomainModel.camel("")).isEmpty();
    assertThat(DomainModel.words("")).isEmpty();
    assertThat(DomainModel.constant("1st")).isEqualTo("V_1ST");
    assertThat(DomainModel.constant("")).isEmpty();
    assertThatThrownBy(() -> DomainModel.parse(null)).hasMessageContaining("no JSON");
    assertThatThrownBy(() -> DomainModel.parse("} {")).hasMessageContaining("no JSON");
    assertThatThrownBy(() -> DomainModel.parse("{\"entities\": {}}"))
        .hasMessageContaining("no entities");
    assertThatThrownBy(() -> DomainModel.parse("{\"entities\": [{\"name\": \"\"}]}"))
        .hasMessageContaining("empty or reserved");
    DomainModel model =
        DomainModel.parse(
            """
            {"entities": [{"name": "A", "fields": [
              {"name": "", "type": "string"},
              {"name": "title", "type": "int"},
              {"name": "title", "type": "string"},
              {"name": "Id", "type": "ref", "ref": "A"},
              {"name": "kind", "type": "enum", "values": ["x", "", "X"]}
            ]},
            {"name": "B", "fields": [{"name": "kind", "type": "enum", "values": ["X"]}]}]}
            """);
    // A field named twice keeps the first; a reference named "Id" is an id, dropped.
    assertThat(model.entity("A").fields()).extracting(Field::name).containsExactly("title", "kind");
    assertThat(model.entity("A").label()).isNull();
    assertThat(model.entity("A").field("kind").values()).containsExactly("X");
    // The same enum name with the same values is shared.
    assertThat(model.enums()).hasSize(1);
  }

  @Test
  void parse_kitchenSink() {
    DomainModel model = DomainModel.parse(KITCHEN);
    assertThat(model.entities()).extracting(Entity::name).containsExactly("Owner", "Visit");
    assertThat(model.entity("Visit").field("guest").ref()).isEqualTo("Owner");
    assertThat(model.entity("Owner").field("defaultValue")).isNotNull();
    assertThat(model.children("Owner"))
        .containsExactly(
            List.of("Owner", "mentor"), List.of("Visit", "host"), List.of("Visit", "guest"));
    assertThat(model.summary())
        .contains("age int required unique positive")
        .contains("due date not past");
    assertThat(model.entity("Owner").field("nope")).isNull();
    assertThat(model.entity("Nope")).isNull();
  }

  @Test
  void parse_normalizesAndOrdersByReferences() {
    DomainModel model = DomainModel.parse(TASKS);
    // Referenced entities first: a task needs its project and member.
    assertThat(model.entities())
        .extracting(Entity::name)
        .containsExactly("Member", "Project", "Task");
    Entity task = model.entity("Task");
    assertThat(task.plural()).isEqualTo("tasks");
    assertThat(task.fields())
        .extracting(Field::name)
        .containsExactly("project", "assignee", "title", "priority", "status", "estimateHours");
    Field priority = task.field("priority");
    assertThat(priority.type()).isEqualTo(Type.ENUM);
    assertThat(priority.enumName()).isEqualTo("Priority");
    assertThat(priority.values()).containsExactly("LOW", "MEDIUM", "HIGH");
    assertThat(task.field("status").enumName()).isEqualTo("TaskStatus");
    assertThat(task.field("assignee").required()).isFalse();
    assertThat(task.field("project").ref()).isEqualTo("Project");
    assertThat(task.field("estimateHours").positive()).isTrue();
    // "id" is the model's own: dropped.
    assertThat(model.entity("Member").fields())
        .extracting(Field::name)
        .containsExactly("name", "email");
    assertThat(model.entity("Member").field("email").unique()).isTrue();
    assertThat(model.entity("Project").field("dueDate").notPast()).isTrue();
    assertThat(task.label()).isEqualTo("title");
    assertThat(model.children("Project")).containsExactly(List.of("Task", "project"));
    assertThat(model.children("Member")).containsExactly(List.of("Task", "assignee"));
    assertThat(model.children("Task")).isEmpty();
    assertThat(model.enums())
        .extracting(DomainModel.EnumType::name)
        .containsExactly("Priority", "TaskStatus");
  }

  @Test
  void naming() {
    assertThat(DomainModel.plural("Category")).isEqualTo("categories");
    assertThat(DomainModel.plural("Day")).isEqualTo("days");
    assertThat(DomainModel.plural("Address")).isEqualTo("addresses");
    assertThat(DomainModel.plural("MealPlan")).isEqualTo("mealPlans");
    assertThat(DomainModel.plural("Person")).isEqualTo("people");
    assertThat(DomainModel.pascal("meal_plan")).isEqualTo("MealPlan");
    assertThat(DomainModel.pascal("meal plan")).isEqualTo("MealPlan");
    assertThat(DomainModel.camel("Birth-Date")).isEqualTo("birthDate");
    assertThat(DomainModel.kebab("mealPlans")).isEqualTo("meal-plans");
    assertThat(DomainModel.words("estimateHours")).isEqualTo("Estimate hours");
    assertThat(DomainModel.constant("in progress")).isEqualTo("IN_PROGRESS");
  }

  @Test
  void parse_typesAndLabels() {
    DomainModel model =
        DomainModel.parse(
            """
            {"entities": [{"name": "Reading", "fields": [
              {"name": "value", "type": "number"},
              {"name": "count", "type": "integer"},
              {"name": "ok", "type": "bool"},
              {"name": "at", "type": "timestamp"},
              {"name": "notes", "type": "longtext"},
              {"name": "price", "type": "money"},
              {"name": "mystery", "type": "blob"}
            ]}]}
            """);
    Entity reading = model.entity("Reading");
    assertThat(reading.fields())
        .extracting(Field::type)
        .containsExactly(
            Type.DECIMAL,
            Type.INT,
            Type.BOOLEAN,
            Type.DATETIME,
            Type.TEXT,
            Type.DECIMAL,
            Type.STRING);
    // An unknown type is a string, so it names the row.
    assertThat(reading.label()).isEqualTo("mystery");
    // No text field at all: the id names the row.
    assertThat(
            DomainModel.parse(
                    "{\"entities\": [{\"name\": \"N\", \"fields\": [{\"name\": \"n\","
                        + " \"type\": \"int\"}]}]}")
                .entity("N")
                .label())
        .isNull();
  }

  @Test
  void parse_rejects() {
    assertThatThrownBy(() -> DomainModel.parse("no json here"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> DomainModel.parse("{\"entities\": []}"))
        .hasMessageContaining("no entities");
    assertThatThrownBy(
            () ->
                DomainModel.parse(
                    "{\"entities\": [{\"name\": \"A\", \"fields\": [{\"name\": \"b\", \"type\":"
                        + " \"ref\", \"ref\": \"Nope\"}]}]}"))
        .hasMessageContaining("Nope");
    assertThatThrownBy(
            () ->
                DomainModel.parse(
                    "{\"entities\": [{\"name\": \"A\", \"fields\": [{\"name\": \"s\", \"type\":"
                        + " \"enum\"}]}]}"))
        .hasMessageContaining("values");
    assertThatThrownBy(
            () ->
                DomainModel.parse(
                    "{\"entities\": [{\"name\": \"A\", \"fields\": []}, {\"name\": \"a\","
                        + " \"fields\": []}]}"))
        .hasMessageContaining("twice");
    assertThatThrownBy(() -> DomainModel.parse("{\"entities\": [{\"name\": \"A\"}]}"))
        .hasMessageContaining("fields");
    // Two required references in a loop can't be created.
    assertThatThrownBy(
            () ->
                DomainModel.parse(
                    """
                    {"entities": [
                      {"name": "A", "fields": [{"name": "b", "type": "ref", "ref": "B", "required": true}]},
                      {"name": "B", "fields": [{"name": "a", "type": "ref", "ref": "A", "required": true}]}
                    ]}
                    """))
        .hasMessageContaining("loop");
    // A reserved Java or TypeScript word as an entity name.
    assertThatThrownBy(
            () -> DomainModel.parse("{\"entities\": [{\"name\": \"Class\", \"fields\": []}]}"))
        .hasMessageContaining("reserved");
  }

  @Test
  void parse_optionalLoopAllowed() {
    DomainModel model =
        DomainModel.parse(
            """
            {"entities": [
              {"name": "A", "fields": [{"name": "b", "type": "ref", "ref": "B"}]},
              {"name": "B", "fields": [{"name": "a", "type": "ref", "ref": "A", "required": true}]}
            ]}
            """);
    assertThat(model.entities()).extracting(Entity::name).containsExactly("A", "B");
  }

  @Test
  void summary_forPrompts() {
    String summary = DomainModel.parse(TASKS).summary();
    assertThat(summary)
        .contains("Member (/api/members): name string required, email email required unique")
        .contains("Task (/api/tasks): project → Project required, assignee → Member,")
        .contains("priority Priority [LOW, MEDIUM, HIGH] required");
  }

  @Test
  void iconPurposeAndExamples() {
    DomainModel m = DomainModel.parse(TASKS);
    assertThat(m.entity("Member").icon()).isEqualTo("person");
    assertThat(m.entity("Member").purpose())
        .isEqualTo("Add someone to the team so tasks can be assigned to them.");
    assertThat(m.entity("Member").field("name").example()).isEqualTo("Ada Lovelace");
    assertThat(m.entity("Task").icon()).isEqualTo("clipboard");
    // None given, or one not in the set: the plain list icon and no purpose or example.
    assertThat(m.entity("Project").icon()).isEqualTo("list");
    assertThat(m.entity("Project").purpose()).isEmpty();
    assertThat(m.entity("Project").field("name").example()).isEmpty();
    DomainModel odd =
        DomainModel.parse(
            "{\"entities\": [{\"name\": \"A\", \"icon\": \"rocket\", \"purpose\":"
                + " \"  Keep <b>{x}</b> \\\"safe\\\"  \", \"fields\": [{\"name\": \"n\","
                + " \"example\": \"say \\\"hi\\\" {now} <b>\"}, {\"name\": \"d\", \"type\":"
                + " \"date\", \"example\": \"2026-01-01\"}]}]}");
    assertThat(odd.entity("A").icon()).isEqualTo("list");
    // Text that lands in JSX and attributes keeps no quotes, braces or angle brackets.
    assertThat(odd.entity("A").purpose()).isEqualTo("Keep bx/b safe");
    assertThat(odd.entity("A").field("n").example()).isEqualTo("say hi now b");
    // A date input shows no placeholder.
    assertThat(odd.entity("A").field("d").example()).isEmpty();
    assertThat(DomainModel.ICONS).contains("dashboard", "person", "pet", "syringe", "list");
  }

  private static String allTypes(String entity, boolean flags) {
    String f =
        ", \"required\": %s, \"unique\": %s, \"positive\": %s, \"notPast\": %s, \"example\": \"ex\"}"
            .formatted(flags, flags, flags, flags);
    return """
        {"name": "%s", "fields": [
          {"name": "s", "type": "string"%s,
          {"name": "e", "type": "email"%s,
          {"name": "t", "type": "text"%s,
          {"name": "i", "type": "int"%s,
          {"name": "d", "type": "decimal"%s,
          {"name": "b", "type": "boolean"%s,
          {"name": "on", "type": "date"%s,
          {"name": "at", "type": "datetime"%s,
          {"name": "state", "type": "enum", "values": ["open"]%s,
          {"name": "ownerId", "type": "ref", "ref": "owner"%s
        ]}
        """
        .formatted(entity, f, f, f, f, f, f, f, f, f, f);
  }

  private static Field field(
      String name,
      Type type,
      boolean required,
      boolean unique,
      boolean positive,
      boolean notPast,
      String example) {
    return new Field(
        name, type, null, List.of(), null, required, unique, positive, notPast, example);
  }

  @Test
  void parse_eachTypeKeepsOnlyTheRulesThatFitIt() {
    DomainModel model =
        DomainModel.parse(
            "{\"entities\": [{\"name\": \"Owner\", \"fields\": []}, "
                + allTypes("Strict", true)
                + ", "
                + allTypes("Loose", false)
                + "]}");
    assertThat(model.entity("Strict").fields())
        .containsExactly(
            field("s", Type.STRING, true, true, false, false, "ex"),
            field("e", Type.EMAIL, true, true, false, false, "ex"),
            field("t", Type.TEXT, true, false, false, false, "ex"),
            field("i", Type.INT, true, true, true, false, "ex"),
            field("d", Type.DECIMAL, true, false, true, false, "ex"),
            field("b", Type.BOOLEAN, true, false, false, false, ""),
            field("on", Type.DATE, true, false, false, true, ""),
            field("at", Type.DATETIME, true, false, false, true, ""),
            new Field(
                "state", Type.ENUM, "State", List.of("OPEN"), null, true, false, false, false, ""),
            new Field("owner", Type.REF, null, List.of(), "Owner", true, false, false, false, ""));
    assertThat(model.entity("Loose").fields())
        .containsExactly(
            field("s", Type.STRING, false, false, false, false, "ex"),
            field("e", Type.EMAIL, false, false, false, false, "ex"),
            field("t", Type.TEXT, false, false, false, false, "ex"),
            field("i", Type.INT, false, false, false, false, "ex"),
            field("d", Type.DECIMAL, false, false, false, false, "ex"),
            field("b", Type.BOOLEAN, false, false, false, false, ""),
            field("on", Type.DATE, false, false, false, false, ""),
            field("at", Type.DATETIME, false, false, false, false, ""),
            new Field(
                "state", Type.ENUM, "State", List.of("OPEN"), null, false, false, false, false, ""),
            new Field("owner", Type.REF, null, List.of(), "Owner", false, false, false, false, ""));
    // Not a reference: the name keeps its Id.
    assertThat(
            DomainModel.parse(
                    "{\"entities\": [{\"name\": \"A\", \"fields\": [{\"name\": \"orderId\","
                        + " \"type\": \"int\", \"ref\": \"B\"}]}]}")
                .entity("A")
                .fields())
        .containsExactly(field("orderId", Type.INT, false, false, false, false, ""));
  }

  @Test
  void parse_enumsShareANameOnlyWithTheSameValues() {
    DomainModel model =
        DomainModel.parse(
            """
            {"entities": [
              {"name": "Task", "fields": [{"name": "status", "type": "enum", "values": ["open", "done"]}]},
              {"name": "Bug", "fields": [{"name": "status", "type": "enum", "values": ["open", "done"]}]},
              {"name": "Order", "fields": [{"name": "status", "type": "enum", "values": ["new", "paid"]}]}
            ]}
            """);
    assertThat(model.entity("Task").field("status").enumName()).isEqualTo("Status");
    assertThat(model.entity("Bug").field("status").enumName()).isEqualTo("Status");
    assertThat(model.entity("Order").field("status").enumName()).isEqualTo("OrderStatus");
    assertThat(model.entity("Order").field("status").values()).containsExactly("NEW", "PAID");
  }

  private static Entity entity(String name, Field... fields) {
    return new Entity(name, List.of(fields), "list", "");
  }

  @Test
  void labelsPreferANameTitleOrLabelThatIsShortText() {
    Field code = field("code", Type.STRING, false, false, false, false, "");
    Field mail = field("mail", Type.EMAIL, false, false, false, false, "");
    assertThat(
            entity("A", code, field("title", Type.STRING, false, false, false, false, "")).label())
        .isEqualTo("title");
    assertThat(entity("A", mail, field("name", Type.TEXT, false, false, false, false, "")).label())
        .isEqualTo("mail");
    assertThat(entity("A", mail, code).label()).isEqualTo("mail");
    assertThat(entity("A", field("n", Type.TEXT, false, false, false, false, ""), code).label())
        .isEqualTo("code");
  }

  @Test
  void parse_ordersByReferencesAndLetsOnlyOptionalOnesWait() {
    String twoWay =
        """
        {"entities": [
          {"name": "A", "fields": [{"name": "b", "type": "ref", "ref": "B"}]},
          {"name": "B", "fields": [{"name": "c", "type": "ref", "ref": "C"}]},
          {"name": "C", "fields": [{"name": "parent", "type": "ref", "ref": "C"}]}
        ]}
        """;
    assertThat(DomainModel.parse(twoWay).entities())
        .extracting(Entity::name)
        .containsExactly("C", "B", "A");
    assertThatThrownBy(
            () ->
                DomainModel.parse(
                    "{\"entities\": [{\"name\": \"C\", \"fields\": [{\"name\": \"parent\","
                        + " \"type\": \"ref\", \"ref\": \"C\", \"required\": true}]}]}"))
        .hasMessage("required references form a loop among C");
    // Optional loop: the one whose required references are met goes first.
    assertThat(
            DomainModel.parse(
                    """
                    {"entities": [
                      {"name": "A", "fields": [{"name": "b", "type": "ref", "ref": "B", "required": true}]},
                      {"name": "B", "fields": [{"name": "a", "type": "ref", "ref": "A"}]}
                    ]}
                    """)
                .entities())
        .extracting(Entity::name)
        .containsExactly("B", "A");
  }

  @Test
  void parse_entitiesMustBeAList() {
    assertThatThrownBy(
            () -> DomainModel.parse("{\"entities\": {\"name\": \"Task\", \"fields\": []}}"))
        .hasMessage("no entities");
    assertThatThrownBy(() -> DomainModel.parse("} {")).hasMessage("no JSON object in the answer");
  }

  @Test
  void plainTextIsCutAtItsLengthWithoutATrailingSpace() {
    assertThat(DomainModel.plainText("a".repeat(70), 60)).isEqualTo("a".repeat(60));
    assertThat(DomainModel.plainText("a".repeat(59) + " bcd", 60)).isEqualTo("a".repeat(59));
    assertThat(DomainModel.plainText(" " + "a".repeat(60) + " ", 60)).isEqualTo("a".repeat(60));
  }
}

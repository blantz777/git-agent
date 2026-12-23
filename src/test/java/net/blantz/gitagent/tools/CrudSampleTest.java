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

import java.io.File;
import java.util.LinkedHashMap;
import java.util.Map;
import net.blantz.gitagent.tools.CreateAppTool.AppType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * Writes whole sample apps (scaffold plus CRUD templates) for a real build, when {@code
 * CRUD_SAMPLE_DIR} is set: {@code <dir>/<model>-api} and the workspace {@code <dir>/<model>-app}
 * (packages/core, apps/web, apps/mobile). The build of those apps is the templates' real test; the
 * unit tests only check their shape.
 */
@EnabledIfEnvironmentVariable(named = "CRUD_SAMPLE_DIR", matches = ".+")
class CrudSampleTest {

  static final Map<String, String> MODELS =
      Map.of(
          "kitchen",
          DomainModelTest.KITCHEN,
          "tasks",
          DomainModelTest.TASKS,
          // git-agent#10: rows named by a long text, a date or a date-time, not their id.
          "clinic",
          """
          {"entities": [
            {"name": "Pet", "fields": [{"name": "name", "type": "string", "required": true}]},
            {"name": "Visit", "fields": [
              {"name": "pet", "type": "ref", "ref": "Pet", "required": true},
              {"name": "visitDate", "type": "date", "required": true},
              {"name": "reason", "type": "text", "required": true},
              {"name": "cost", "type": "decimal", "positive": true}
            ]},
            {"name": "Dose", "fields": [
              {"name": "pet", "type": "ref", "ref": "Pet"},
              {"name": "givenOn", "type": "date", "required": true}
            ]},
            {"name": "Slot", "fields": [{"name": "startsAt", "type": "datetime"}]}
          ]}
          """,
          "meals",
          """
          {"entities": [
            {"name": "Recipe", "fields": [
              {"name": "title", "type": "string", "required": true, "unique": true},
              {"name": "servings", "type": "int", "required": true, "positive": true},
              {"name": "prepMinutes", "type": "int", "positive": true},
              {"name": "category", "type": "enum", "values": ["BREAKFAST", "LUNCH", "DINNER"]},
              {"name": "vegetarian", "type": "boolean"}
            ]},
            {"name": "Ingredient", "fields": [
              {"name": "recipe", "type": "ref", "ref": "Recipe", "required": true},
              {"name": "name", "type": "string", "required": true},
              {"name": "quantity", "type": "decimal", "required": true, "positive": true},
              {"name": "unit", "type": "enum", "values": ["G", "ML", "PIECE"], "required": true}
            ]},
            {"name": "MealPlan", "fields": [
              {"name": "date", "type": "date", "required": true},
              {"name": "slot", "type": "enum", "enum": "Category", "values": ["BREAKFAST", "LUNCH", "DINNER"], "required": true},
              {"name": "recipe", "type": "ref", "ref": "Recipe", "required": true},
              {"name": "at", "type": "datetime"},
              {"name": "notes", "type": "text"}
            ]},
            {"name": "Table", "fields": [
              {"name": "order", "type": "int", "unique": true},
              {"name": "kind", "type": "enum", "enum": "EnumType", "values": ["ROUND", "SQUARE"]},
              {"name": "column", "type": "string"}
            ]},
            {"name": "Person", "fields": [
              {"name": "email", "type": "email", "unique": true},
              {"name": "manager", "type": "ref", "ref": "Person"}
            ]}
          ]}
          """);

  @Test
  void writeSamples() {
    File dir = new File(System.getenv("CRUD_SAMPLE_DIR"));
    MODELS.forEach(
        (name, json) -> {
          DomainModel model = DomainModel.parse(json);
          String pkg = "com.example." + name;
          Scaffolds.Values values =
              new Scaffolds.Values(name + "-api", 8180, pkg, "4.2.0", "1.1.7", 21, 0.8, 0.6);
          Map<String, String> api = new LinkedHashMap<>(Scaffolds.files(AppType.BACKEND, values));
          api.merge(
              "src/main/resources/application.properties", CrudBackend.PROPERTIES, String::concat);
          api.putAll(CrudBackend.files(model, pkg));
          AppGenerator.writeFiles(api, new File(dir, name + "-api"));
          // The frontends: one workspace (git-agent#5), the core shared by web and mobile.
          File ws = new File(dir, name + "-app");
          AppGenerator.writeFiles(Workspace.rootFiles(name + "-app", 0.6), ws);
          Workspace.Split split = Workspace.split(CrudWeb.files(model, DomainModel.words(name)));
          AppGenerator.writeFiles(split.core(), new File(ws, Workspace.CORE_DIR));
          Map<String, String> web =
              new LinkedHashMap<>(
                  Scaffolds.files(AppType.REACT, values.withRepoName(name + "-app")));
          web.putAll(split.app());
          AppGenerator.writeFiles(web, new File(ws, Workspace.appDir(AppType.REACT)));
          Map<String, String> mobile =
              new LinkedHashMap<>(
                  Scaffolds.files(AppType.REACT_NATIVE, values.withRepoName(name + "-app")));
          mobile.putAll(CrudMobile.files(model, DomainModel.words(name)));
          AppGenerator.writeFiles(mobile, new File(ws, Workspace.appDir(AppType.REACT_NATIVE)));
        });
  }
}

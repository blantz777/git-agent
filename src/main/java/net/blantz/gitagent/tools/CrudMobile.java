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

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;
import net.blantz.gitagent.tools.DomainModel.Entity;
import net.blantz.gitagent.tools.DomainModel.Field;

/**
 * The mobile app's CRUD (git-agent#5): Expo Router screens over the workspace core ({@code
 * @app/core}), written without a model like {@link CrudWeb}'s pages. The screens are thin: each
 * entity has a list, a new and an edit screen and a field list ({@code src/fields.ts}); two
 * generic components do the work, {@code EntityList} and {@code EntityForm} (text, number, date,
 * switch, choice chips, and a pick from related rows), with the form's values handled by {@code
 * src/form.ts}. All of it is tested with Jest and the React Native Testing Library. The coder writes
 * only screens the description asks for beyond the CRUD, listed in {@link #CUSTOM_SCREENS}.
 */
final class CrudMobile {

  /** The app's own screens for the home menu; the coder rewrites it. */
  static final String CUSTOM_SCREENS = "src/customScreens.ts";

  private CrudMobile() {}

  /**
   * The mobile app's templated files.
   *
   * @param model the entities
   * @param title the app's title
   * @return path → content, relative to the app's folder
   */
  static Map<String, String> files(DomainModel model, String title) {
    Map<String, String> files = new LinkedHashMap<>();
    files.put("src/form.ts", FORM);
    files.put("test/form.test.ts", FORM_TEST);
    files.put("src/components/EntityList.tsx", ENTITY_LIST);
    files.put("test/EntityList.test.tsx", ENTITY_LIST_TEST);
    files.put("src/components/EntityForm.tsx", ENTITY_FORM);
    files.put("test/EntityForm.test.tsx", ENTITY_FORM_TEST);
    files.put("src/fields.ts", fields(model));
    files.put(CUSTOM_SCREENS, CUSTOM);
    files.put("app/index.tsx", home(model, title));
    files.put("test/home.test.tsx", homeTest(model));
    for (Entity e : model.entities()) {
      Screens s = new Screens(e);
      files.put("app/" + s.route + "/index.tsx", s.list());
      files.put("app/" + s.route + "/new.tsx", s.create());
      files.put("app/" + s.route + "/[id].tsx", s.edit());
      files.put("test/" + s.route + ".test.tsx", s.test());
    }
    return files;
  }

  /**
   * Whether the coder may rewrite a templated file: the custom screens list.
   *
   * @param path the file's path
   * @return whether it is the coder's
   */
  static boolean rewritable(String path) {
    return CUSTOM_SCREENS.equals(path);
  }

  /**
   * What the planner and coder are told about the mobile app.
   *
   * @param model the entities
   * @return the note
   */
  static String notes(DomainModel model) {
    String routes =
        model.entities().stream()
            .map(e -> "/" + DomainModel.kebab(e.plural()))
            .collect(Collectors.joining(", "));
    return "The CRUD screens for every entity are already written, with passing tests (do not list"
        + " or rewrite them): app/index.tsx (the home menu), and per entity app/<plural>/index.tsx"
        + " (a list), app/<plural>/new.tsx and app/<plural>/[id].tsx (forms), at "
        + routes
        + "; they use src/components/EntityList.tsx, src/components/EntityForm.tsx, src/form.ts"
        + " and src/fields.ts. Beyond those, write only the screens the description names, each a"
        + " file in app/ (Expo Router: app/<name>.tsx is the route /<name>) using React Native"
        + " components (View, Text, FlatList, Pressable; no HTML, no CSS files) and the API modules"
        + " of @app/core, with a Jest test in test/<name>.test.tsx (React Native Testing Library:"
        + " `await render(...)`, screen.findByText; mock the API module with"
        + " jest.mock('@app/core/api/<plural>') and expo-router with jest.mock('expo-router', ...)"
        + " as the other tests do; never jest.mock('react-native'), spy on the one API instead:"
        + " jest.spyOn(Share, 'share')), plus a rewrite of "
        + CUSTOM_SCREENS
        + ", which lists them for the home menu: `export const customScreens: CustomScreen[] = ["
        + "{ href: '/<name>', label: '<Label>' }]`.";
  }

  // ── Per entity ────────────────────────────────────────────────────────────

  private static final class Screens {
    private final Entity e;
    private final String name;
    private final String var;
    private final String plural;
    private final String route;
    private final String words;
    private final String pluralWords;

    Screens(Entity e) {
      this.e = e;
      this.name = e.name();
      this.var = DomainModel.camel(name);
      this.plural = e.plural();
      this.route = DomainModel.kebab(plural);
      this.words = DomainModel.words(var).toLowerCase(Locale.ROOT);
      this.pluralWords = DomainModel.words(plural);
    }

    private String cap() {
      return Character.toUpperCase(plural.charAt(0)) + plural.substring(1);
    }

    String list() {
      return "import { Stack } from 'expo-router';\n"
          + "import { list"
          + cap()
          + " } from '@app/core/api/"
          + plural
          + "';\n"
          + "import { "
          + var
          + "Label } from '@app/core/labels';\n"
          + "import { EntityList } from '../../src/components/EntityList';\n\n"
          + "/** Every "
          + words
          + ", each opening its form. */\n"
          + "export default function "
          + name
          + "ListScreen() {\n"
          + "  return (\n    <>\n      <Stack.Screen options={{ title: '"
          + pluralWords
          + "' }} />\n      <EntityList\n        load={() => list"
          + cap()
          + "()}\n        label={"
          + var
          + "Label}\n        href={(row) => `/"
          + route
          + "/${row.id}`}\n        newHref=\"/"
          + route
          + "/new\"\n        empty=\"No "
          + pluralWords.toLowerCase(Locale.ROOT)
          + " yet.\"\n      />\n    </>\n  );\n}\n";
    }

    String create() {
      return "import { Stack, useRouter } from 'expo-router';\n"
          + "import { create"
          + name
          + " } from '@app/core/api/"
          + plural
          + "';\n"
          + "import type { "
          + name
          + "Input } from '@app/core/types';\n"
          + "import { EntityForm } from '../../src/components/EntityForm';\n"
          + "import { "
          + var
          + "Fields } from '../../src/fields';\n\n"
          + "/** Adds a "
          + words
          + ". */\n"
          + "export default function New"
          + name
          + "Screen() {\n  const router = useRouter();\n  return (\n    <>\n"
          + "      <Stack.Screen options={{ title: 'New "
          + words
          + "' }} />\n      <EntityForm\n        fields={"
          + var
          + "Fields}\n        save={(input) => create"
          + name
          + "(input as unknown as "
          + name
          + "Input)}\n        done={() => router.back()}\n        submitLabel=\"Create "
          + words
          + "\"\n      />\n    </>\n  );\n}\n";
    }

    String edit() {
      return "import { Stack, useLocalSearchParams, useRouter } from 'expo-router';\n"
          + "import { delete"
          + name
          + ", get"
          + name
          + ", update"
          + name
          + " } from '@app/core/api/"
          + plural
          + "';\n"
          + "import type { "
          + name
          + "Input } from '@app/core/types';\n"
          + "import { EntityForm } from '../../src/components/EntityForm';\n"
          + "import { "
          + var
          + "Fields } from '../../src/fields';\n\n"
          + "/** Changes or deletes a "
          + words
          + ". */\n"
          + "export default function Edit"
          + name
          + "Screen() {\n  const router = useRouter();\n"
          + "  const { id } = useLocalSearchParams<{ id: string }>();\n"
          + "  const key = Number(id);\n  return (\n    <>\n"
          + "      <Stack.Screen options={{ title: 'Edit "
          + words
          + "' }} />\n      <EntityForm\n        fields={"
          + var
          + "Fields}\n        load={() => get"
          + name
          + "(key)}\n        save={(input) => update"
          + name
          + "(key, input as unknown as "
          + name
          + "Input)}\n        remove={() => delete"
          + name
          + "(key)}\n        done={() => router.back()}\n        submitLabel=\"Save changes\"\n"
          + "      />\n    </>\n  );\n}\n";
    }

    String test() {
      String api = "@app/core/api/" + plural;
      return "import { fireEvent, render, screen, waitFor } from '@testing-library/react-native';\n"
          + "import { create"
          + name
          + ", delete"
          + name
          + ", get"
          + name
          + ", list"
          + cap()
          + ", update"
          + name
          + " } from '"
          + api
          + "';\n"
          + "import { "
          + samplesImport()
          + " } from '@app/core/test/samples';\n"
          + relatedImports()
          + "import List from '../app/"
          + route
          + "/index';\n"
          + "import New from '../app/"
          + route
          + "/new';\n"
          + "import Edit from '../app/"
          + route
          + "/[id]';\n\n"
          + "const mockBack = jest.fn();\n"
          + "jest.mock('"
          + api
          + "');\n"
          + relatedMocks()
          + ROUTER_MOCK
          + "\nbeforeEach(() => {\n  jest.clearAllMocks();\n"
          + relatedStubs()
          + "});\n\n"
          + "test('lists "
          + pluralWords.toLowerCase(Locale.ROOT)
          + "', async () => {\n"
          + "  jest.mocked(list"
          + cap()
          + ").mockResolvedValue([sample"
          + name
          + "(1)]);\n"
          + "  await render(<List />);\n"
          + "  expect(await screen.findByLabelText('/"
          + route
          + "/1')).toBeTruthy();\n"
          + "  expect(screen.getByLabelText('/"
          + route
          + "/new')).toBeTruthy();\n});\n\n"
          + "test('creates a "
          + words
          + " from a filled form', async () => {\n"
          + "  const row = sample"
          + name
          + "(1);\n"
          + "  jest.mocked(create"
          + name
          + ").mockResolvedValue(row);\n"
          + "  await render(<New />);\n"
          + "  await fill(row);\n"
          + "  await fireEvent.press(screen.getByText('Create "
          + words
          + "'));\n"
          + "  await waitFor(() => expect(create"
          + name
          + ").toHaveBeenCalledTimes(1));\n"
          + "  expect(mockBack).toHaveBeenCalled();\n});\n\n"
          + "test('saves and deletes a "
          + words
          + "', async () => {\n"
          + "  const row = sample"
          + name
          + "(1);\n"
          + "  jest.mocked(get"
          + name
          + ").mockResolvedValue(row);\n"
          + "  jest.mocked(update"
          + name
          + ").mockResolvedValue(row);\n"
          + "  jest.mocked(delete"
          + name
          + ").mockResolvedValue(undefined);\n"
          + "  await render(<Edit />);\n"
          + loaded()
          + "  await fireEvent.press(screen.getByText('Save changes'));\n"
          + "  await waitFor(() => expect(update"
          + name
          + ").toHaveBeenCalledWith(1, expect.any(Object)));\n"
          + "  await fireEvent.press(screen.getByText('Delete'));\n"
          + "  await waitFor(() => expect(delete"
          + name
          + ").toHaveBeenCalledWith(1));\n});\n\n"
          + fill()
          + "\n";
    }

    // Waits for the edit form to show the loaded row: a field shown in a text input, else the
    // load itself and one more turn.
    private String loaded() {
      for (Field f : e.fields()) {
        if (f.type() != DomainModel.Type.ENUM
            && f.type() != DomainModel.Type.BOOLEAN
            && f.type() != DomainModel.Type.REF) {
          return "  expect(await screen.findByDisplayValue(String(row."
              + f.name()
              + "))).toBeTruthy();\n";
        }
      }
      return "  await waitFor(() => expect(get"
          + name
          + ").toHaveBeenCalledWith(1));\n  await new Promise((r) => setTimeout(r, 0));\n";
    }

    // The entities this one refers to, each once: their API modules feed the reference pickers.
    private java.util.List<String> related() {
      return e.refs().stream().map(Field::ref).distinct().toList();
    }

    private static String capOf(String plural) {
      return Character.toUpperCase(plural.charAt(0)) + plural.substring(1);
    }

    private String samplesImport() {
      java.util.Set<String> names = new java.util.TreeSet<>();
      names.add("sample" + name);
      related().forEach(r -> names.add("sample" + r));
      return String.join(", ", names);
    }

    private String relatedImports() {
      StringBuilder sb = new StringBuilder();
      for (String r : related()) {
        if (!r.equals(name)) {
          String rp = DomainModel.plural(r);
          sb.append("import { list")
              .append(capOf(rp))
              .append(" } from '@app/core/api/")
              .append(rp)
              .append("';\n");
        }
      }
      return sb.toString();
    }

    private String relatedMocks() {
      StringBuilder sb = new StringBuilder();
      for (String r : related()) {
        if (!r.equals(name)) {
          sb.append("jest.mock('@app/core/api/").append(DomainModel.plural(r)).append("');\n");
        }
      }
      return sb.toString();
    }

    private String relatedStubs() {
      StringBuilder sb = new StringBuilder();
      for (String r : related()) {
        sb.append("  jest.mocked(list")
            .append(capOf(DomainModel.plural(r)))
            .append(").mockResolvedValue([sample")
            .append(r)
            .append("(1)]);\n");
      }
      return sb.toString();
    }

    // Fills every field the sample row has a value for; a reference picks its first option.
    private String fill() {
      StringBuilder sb =
          new StringBuilder(
              "async function fill(row: object) {\n"
                  + "  for (const [key, value] of Object.entries(row)) {\n"
                  + "    if (key === 'id' || value === null || value === undefined) continue;\n"
                  + "    const input = screen.queryByLabelText(key);\n"
                  + "    if (input && typeof value !== 'boolean') {\n"
                  + "      await fireEvent.changeText(input, String(value));\n"
                  + "    } else if (typeof value === 'boolean' && input) {\n"
                  + "      await fireEvent(input, 'valueChange', value);\n"
                  + "    }\n  }\n");
      for (Field f : e.fields()) {
        if (f.type() == DomainModel.Type.ENUM) {
          sb.append("  await fireEvent.press(screen.getByLabelText('")
              .append(f.name())
              .append(":")
              .append(f.values().get(0))
              .append("'));\n");
        } else if (f.type() == DomainModel.Type.REF) {
          sb.append("  await fireEvent.press(await screen.findByLabelText('")
              .append(f.name())
              .append("Id:1'));\n");
        }
      }
      return sb.append("}\n").toString();
    }
  }

  private static final String ROUTER_MOCK = Templates.text("mobile/router-mock.ts");

  // ── Fields ────────────────────────────────────────────────────────────────

  private static String fields(DomainModel model) {
    StringBuilder imports = new StringBuilder("import type { FieldSpec } from './form';\n");
    StringBuilder body = new StringBuilder();
    for (Entity e : model.entities()) {
      String var = DomainModel.camel(e.name());
      body.append("\n/** How each of a ")
          .append(DomainModel.words(var).toLowerCase(Locale.ROOT))
          .append("'s fields is edited. */\nexport const ")
          .append(var)
          .append("Fields: FieldSpec[] = [\n");
      for (Field f : e.fields()) {
        body.append("  ").append(spec(f)).append(",\n");
      }
      body.append("];\n");
      for (Field f : e.refs()) {
        String refVar = DomainModel.camel(f.refEntity());
        String refPlural = DomainModel.plural(f.refEntity());
        String cap = Character.toUpperCase(refPlural.charAt(0)) + refPlural.substring(1);
        String importLine = "import { list" + cap + " } from '@app/core/api/" + refPlural + "';\n";
        if (!imports.toString().contains(importLine)) {
          imports.append(importLine);
          imports.append("import { ").append(refVar).append("Label } from '@app/core/labels';\n");
        }
      }
    }
    return imports + body.toString();
  }

  private static String spec(Field f) {
    String key = f.type() == DomainModel.Type.REF ? f.name() + "Id" : f.name();
    String label = DomainModel.words(f.name());
    String kind =
        switch (f.type()) {
          case STRING -> "text";
          case TEXT -> "multiline";
          case EMAIL -> "email";
          case INT -> "integer";
          case DECIMAL -> "decimal";
          case BOOLEAN -> "boolean";
          case DATE -> "date";
          case DATETIME -> "datetime";
          case ENUM -> "choice";
          case REF -> "ref";
        };
    StringBuilder sb =
        new StringBuilder("{ key: '")
            .append(key)
            .append("', label: '")
            .append(label)
            .append("', kind: '")
            .append(kind)
            .append("', required: ")
            .append(f.required());
    if (f.type() == DomainModel.Type.ENUM) {
      sb.append(", choices: [")
          .append(f.values().stream().map(v -> "'" + v + "'").collect(Collectors.joining(", ")))
          .append("]");
    }
    if (f.type() == DomainModel.Type.REF) {
      String refVar = DomainModel.camel(f.refEntity());
      String refPlural = DomainModel.plural(f.refEntity());
      String cap = Character.toUpperCase(refPlural.charAt(0)) + refPlural.substring(1);
      sb.append(", options: () => list")
          .append(cap)
          .append("().then((rows) => rows.map((r) => ({ value: r.id, label: ")
          .append(refVar)
          .append("Label(r) })))");
    }
    return sb.append(" }").toString();
  }

  // ── Home ──────────────────────────────────────────────────────────────────

  private static String home(DomainModel model, String title) {
    String entries =
        model.entities().stream()
            .map(
                e ->
                    "  { href: '/"
                        + DomainModel.kebab(e.plural())
                        + "', label: '"
                        + DomainModel.words(e.plural())
                        + "' },\n")
            .collect(Collectors.joining());
    return "import { Link, Stack } from 'expo-router';\n"
        + "import { ScrollView, StyleSheet, Text } from 'react-native';\n"
        + "import { customScreens } from '../src/customScreens';\n\n"
        + "const ENTITIES = [\n"
        + entries
        + "];\n\n"
        + "/** The home menu: every entity's list, then the app's own screens. */\n"
        + "export default function Home() {\n  return (\n"
        + "    <ScrollView contentContainerStyle={styles.menu}>\n"
        + "      <Stack.Screen options={{ title: '"
        + title.replace("'", "\\'")
        + "' }} />\n"
        + "      {[...ENTITIES, ...customScreens].map((item) => (\n"
        + "        <Link key={item.href} href={item.href} style={styles.item}>\n"
        + "          <Text>{item.label}</Text>\n        </Link>\n      ))}\n"
        + "    </ScrollView>\n  );\n}\n\n"
        + "const styles = StyleSheet.create({\n"
        + "  menu: { padding: 16, gap: 8 },\n"
        + "  item: { padding: 14, borderRadius: 10, backgroundColor: '#eef4f3', fontSize: 17 },\n"
        + "});\n";
  }

  private static String homeTest(DomainModel model) {
    Entity first = model.entities().get(0);
    return "import { render, screen } from '@testing-library/react-native';\n"
        + "import Home from '../app/index';\n\n"
        + "const mockBack = jest.fn();\n"
        + ROUTER_MOCK
        + "\ntest('the home menu links every entity', async () => {\n"
        + "  await render(<Home />);\n"
        + "  expect(screen.getByLabelText('/"
        + DomainModel.kebab(first.plural())
        + "')).toBeTruthy();\n"
        + "  expect(mockBack).not.toHaveBeenCalled();\n});\n";
  }

  // ── Shared code ───────────────────────────────────────────────────────────

  private static final String CUSTOM = Templates.text("mobile/custom.tsx");

  private static final String FORM = Templates.text("mobile/form.ts");

  private static final String FORM_TEST = Templates.text("mobile/form.test.ts");

  private static final String ENTITY_LIST = Templates.text("mobile/entity-list.tsx");

  private static final String ENTITY_LIST_TEST = Templates.text("mobile/entity-list.test.tsx");

  private static final String ENTITY_FORM = Templates.text("mobile/entity-form.tsx");

  private static final String ENTITY_FORM_TEST = Templates.text("mobile/entity-form.test.tsx");
}

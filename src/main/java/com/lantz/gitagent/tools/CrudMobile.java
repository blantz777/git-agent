package com.lantz.gitagent.tools;

import com.lantz.gitagent.tools.DomainModel.Entity;
import com.lantz.gitagent.tools.DomainModel.Field;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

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
        + " as the other tests do), plus a rewrite of "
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

  private static final String ROUTER_MOCK =
      """
      jest.mock('expo-router', () => {
        const { Text } = jest.requireActual('react-native');
        return {
          Link: ({ href, children }: { href: string; children: unknown }) => (
            <Text accessibilityLabel={String(href)}>{children as string}</Text>
          ),
          Stack: { Screen: () => null },
          useRouter: () => ({ back: mockBack }),
          useLocalSearchParams: () => ({ id: '1' }),
        };
      });
      """;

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
        String refVar = DomainModel.camel(f.ref());
        String refPlural = DomainModel.plural(f.ref());
        String cap = Character.toUpperCase(refPlural.charAt(0)) + refPlural.substring(1);
        String importLine = "import { list" + cap + " } from '@app/core/api/" + refPlural + "';\n";
        if (imports.indexOf(importLine) < 0) {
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
      String refVar = DomainModel.camel(f.ref());
      String refPlural = DomainModel.plural(f.ref());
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

  private static final String CUSTOM =
      """
      /** A screen of the app's own, in the home menu after the CRUD lists. */
      export interface CustomScreen {
        href: string;
        label: string;
      }

      /** The app's own screens (files in app/). */
      export const customScreens: CustomScreen[] = [];
      """;

  private static final String FORM =
      """
      /** How a field is edited. */
      export type Kind =
        | 'text'
        | 'multiline'
        | 'email'
        | 'integer'
        | 'decimal'
        | 'boolean'
        | 'date'
        | 'datetime'
        | 'choice'
        | 'ref';

      /** One field of a form. */
      export interface FieldSpec {
        key: string;
        label: string;
        kind: Kind;
        required: boolean;
        choices?: readonly string[];
        options?: () => Promise<{ value: number; label: string }[]>;
      }

      /** A form's values: text for most fields, a flag for a switch. */
      export type FormValues = Record<string, string | boolean>;

      /** The form's values for a row, or empty ones for a new row. */
      export function toForm(fields: FieldSpec[], row?: Record<string, unknown>): FormValues {
        const values: FormValues = {};
        for (const f of fields) {
          const value = row?.[f.key];
          values[f.key] =
            f.kind === 'boolean' ? value === true : value === null || value === undefined ? '' : String(value);
        }
        return values;
      }

      /** The input to save, or the first problem with the values. */
      export function fromForm(
        fields: FieldSpec[],
        values: FormValues,
      ): { input?: Record<string, unknown>; error?: string } {
        const input: Record<string, unknown> = {};
        for (const f of fields) {
          const value = values[f.key];
          if (f.kind === 'boolean') {
            input[f.key] = value === true;
            continue;
          }
          const text = String(value ?? '').trim();
          if (text === '') {
            if (f.required) return { error: `${f.label} is required.` };
            input[f.key] = null;
            continue;
          }
          if (f.kind === 'integer' || f.kind === 'decimal' || f.kind === 'ref') {
            const n = Number(text);
            if (!Number.isFinite(n) || (f.kind !== 'decimal' && !Number.isInteger(n))) {
              return { error: `${f.label} must be a ${f.kind === 'decimal' ? 'number' : 'whole number'}.` };
            }
            input[f.key] = n;
          } else {
            input[f.key] = text;
          }
        }
        return { input };
      }
      """;

  private static final String FORM_TEST =
      """
      import { fromForm, toForm, type FieldSpec } from '../src/form';

      const fields: FieldSpec[] = [
        { key: 'name', label: 'Name', kind: 'text', required: true },
        { key: 'count', label: 'Count', kind: 'integer', required: false },
        { key: 'price', label: 'Price', kind: 'decimal', required: false },
        { key: 'done', label: 'Done', kind: 'boolean', required: false },
        { key: 'ownerId', label: 'Owner', kind: 'ref', required: false },
      ];

      test('a row becomes text, and empty values for a new one', () => {
        expect(toForm(fields, { name: 'A', count: 2, price: null, done: true, ownerId: 3 })).toEqual({
          name: 'A',
          count: '2',
          price: '',
          done: true,
          ownerId: '3',
        });
        expect(toForm(fields)).toEqual({ name: '', count: '', price: '', done: false, ownerId: '' });
      });

      test('values become the input, with numbers and nulls', () => {
        expect(fromForm(fields, { name: ' A ', count: '2', price: '1.5', done: true, ownerId: '' })).toEqual({
          input: { name: 'A', count: 2, price: 1.5, done: true, ownerId: null },
        });
      });

      test('a missing required value or a bad number is the problem', () => {
        expect(fromForm(fields, { name: '', count: '', price: '', done: false, ownerId: '' }).error).toBe(
          'Name is required.',
        );
        expect(fromForm(fields, { name: 'A', count: '2.5', price: '', done: false, ownerId: '' }).error).toBe(
          'Count must be a whole number.',
        );
        expect(fromForm(fields, { name: 'A', count: '', price: 'x', done: false, ownerId: '' }).error).toBe(
          'Price must be a number.',
        );
      });
      """;

  private static final String ENTITY_LIST =
      """
      import { useEffect, useState } from 'react';
      import { FlatList, StyleSheet, Text, View } from 'react-native';
      import { Link } from 'expo-router';
      import { message } from '@app/core/format';

      interface Props<T extends { id: number }> {
        load: () => Promise<T[]>;
        label: (row: T) => string;
        href: (row: T) => string;
        newHref: string;
        empty: string;
      }

      /** Loads rows and lists them, each a link to its form, with a link to add one. */
      export function EntityList<T extends { id: number }>({ load, label, href, newHref, empty }: Props<T>) {
        const [rows, setRows] = useState<T[] | null>(null);
        const [error, setError] = useState('');

        useEffect(() => {
          let live = true;
          load().then(
            (loaded) => live && setRows(loaded),
            (err: unknown) => live && setError(message(err)),
          );
          return () => {
            live = false;
          };
          // Loads once: screens pass a new function on every render.
          // eslint-disable-next-line react-hooks/exhaustive-deps
        }, []);

        return (
          <View style={styles.page}>
            <Link href={newHref} style={styles.add}>
              <Text>Add</Text>
            </Link>
            {!!error && <Text accessibilityRole="alert">{error}</Text>}
            {!rows && !error && <Text>Loading…</Text>}
            {rows && rows.length === 0 && <Text>{empty}</Text>}
            {rows && (
              <FlatList
                data={rows}
                keyExtractor={(row) => String(row.id)}
                renderItem={({ item }) => (
                  <Link href={href(item)} style={styles.row}>
                    <Text>{label(item)}</Text>
                  </Link>
                )}
              />
            )}
          </View>
        );
      }

      const styles = StyleSheet.create({
        page: { flex: 1, padding: 16, gap: 8 },
        add: { alignSelf: 'flex-end', padding: 8, color: '#0f8b7d', fontWeight: '600' },
        row: { paddingVertical: 14, borderBottomWidth: 1, borderBottomColor: '#e5e5e5', fontSize: 17 },
      });
      """;

  private static final String ENTITY_LIST_TEST =
      """
      import { render, screen } from '@testing-library/react-native';
      import { EntityList } from '../src/components/EntityList';

      jest.mock('expo-router', () => {
        const { Text } = jest.requireActual('react-native');
        return {
          Link: ({ href, children }: { href: string; children: unknown }) => (
            <Text accessibilityLabel={String(href)}>{children as string}</Text>
          ),
        };
      });

      const props = {
        label: (r: { id: number }) => `Row ${r.id}`,
        href: (r: { id: number }) => `/rows/${r.id}`,
        newHref: '/rows/new',
        empty: 'No rows yet.',
      };

      test('lists rows, each linking to its form', async () => {
        await render(<EntityList {...props} load={() => Promise.resolve([{ id: 1 }, { id: 2 }])} />);
        expect(await screen.findByText('Row 2')).toBeTruthy();
        expect(screen.getByLabelText('/rows/1')).toBeTruthy();
        expect(screen.getByLabelText('/rows/new')).toBeTruthy();
      });

      test('says when there are none, and shows a failure', async () => {
        await render(<EntityList {...props} load={() => Promise.resolve([])} />);
        expect(await screen.findByText('No rows yet.')).toBeTruthy();
        await render(<EntityList {...props} load={() => Promise.reject(new Error('Down'))} />);
        expect(await screen.findByText('Down')).toBeTruthy();
      });
      """;

  private static final String ENTITY_FORM =
      """
      import { useEffect, useState } from 'react';
      import { Pressable, ScrollView, StyleSheet, Switch, Text, TextInput, View } from 'react-native';
      import { message, words } from '@app/core/format';
      import { fromForm, toForm, type FieldSpec, type FormValues } from '../form';

      interface Props {
        fields: FieldSpec[];
        load?: () => Promise<object>;
        save: (input: Record<string, unknown>) => Promise<unknown>;
        remove?: () => Promise<unknown>;
        done: () => void;
        submitLabel: string;
      }

      /** A form over the fields: loads the row to edit, checks the values, saves or deletes. */
      export function EntityForm({ fields, load, save, remove, done, submitLabel }: Props) {
        const [values, setValues] = useState<FormValues>(() => toForm(fields));
        const [options, setOptions] = useState<Record<string, { value: number; label: string }[]>>({});
        const [error, setError] = useState('');
        const [busy, setBusy] = useState(false);

        useEffect(() => {
          let live = true;
          load?.().then(
            (row) => live && setValues(toForm(fields, row as Record<string, unknown>)),
            (err: unknown) => live && setError(message(err)),
          );
          fields
            .filter((f) => f.options)
            .forEach((f) =>
              f.options!().then(
                (list) => live && setOptions((o) => ({ ...o, [f.key]: list })),
                () => undefined,
              ),
            );
          return () => {
            live = false;
          };
          // Loads once: screens pass a new function on every render.
          // eslint-disable-next-line react-hooks/exhaustive-deps
        }, []);

        const set = (key: string, value: string | boolean) => setValues((v) => ({ ...v, [key]: value }));

        const run = async (action: () => Promise<unknown>) => {
          setBusy(true);
          setError('');
          try {
            await action();
            done();
          } catch (err) {
            setError(message(err));
          } finally {
            setBusy(false);
          }
        };

        const submit = () => {
          const { input, error: problem } = fromForm(fields, values);
          if (problem || !input) {
            setError(problem ?? '');
            return;
          }
          void run(() => save(input));
        };

        return (
          <ScrollView contentContainerStyle={styles.form}>
            {fields.map((f) => (
              <View key={f.key} style={styles.field}>
                <Text style={styles.label}>
                  {f.label}
                  {f.required ? ' *' : ''}
                </Text>
                {f.kind === 'boolean' ? (
                  <Switch
                    accessibilityLabel={f.key}
                    value={values[f.key] === true}
                    onValueChange={(v) => set(f.key, v)}
                  />
                ) : f.kind === 'choice' || f.kind === 'ref' ? (
                  <View style={styles.chips}>
                    {(f.kind === 'choice'
                      ? (f.choices ?? []).map((c) => ({ value: c, label: words(c) }))
                      : (options[f.key] ?? []).map((o) => ({ value: String(o.value), label: o.label }))
                    ).map((c) => (
                      <Pressable
                        key={c.value}
                        accessibilityLabel={`${f.key}:${c.value}`}
                        accessibilityState={{ selected: values[f.key] === c.value }}
                        onPress={() => set(f.key, c.value)}
                        style={[styles.chip, values[f.key] === c.value && styles.chosen]}
                      >
                        <Text>{c.label}</Text>
                      </Pressable>
                    ))}
                  </View>
                ) : (
                  <TextInput
                    accessibilityLabel={f.key}
                    value={String(values[f.key] ?? '')}
                    onChangeText={(t) => set(f.key, t)}
                    multiline={f.kind === 'multiline'}
                    keyboardType={
                      f.kind === 'integer' || f.kind === 'decimal'
                        ? 'numeric'
                        : f.kind === 'email'
                          ? 'email-address'
                          : 'default'
                    }
                    placeholder={f.kind === 'date' ? 'YYYY-MM-DD' : f.kind === 'datetime' ? 'YYYY-MM-DDTHH:MM' : ''}
                    autoCapitalize={f.kind === 'email' ? 'none' : 'sentences'}
                    style={styles.input}
                  />
                )}
              </View>
            ))}
            {!!error && (
              <Text accessibilityRole="alert" style={styles.error}>
                {error}
              </Text>
            )}
            <Pressable accessibilityRole="button" disabled={busy} onPress={submit} style={styles.button}>
              <Text style={styles.buttonText}>{submitLabel}</Text>
            </Pressable>
            {remove && (
              <Pressable
                accessibilityRole="button"
                disabled={busy}
                onPress={() => void run(remove)}
                style={styles.delete}
              >
                <Text>Delete</Text>
              </Pressable>
            )}
          </ScrollView>
        );
      }

      const styles = StyleSheet.create({
        form: { padding: 16, gap: 14 },
        field: { gap: 6 },
        label: { fontWeight: '600' },
        input: { borderWidth: 1, borderColor: '#cfcfcf', borderRadius: 8, padding: 10, fontSize: 16 },
        chips: { flexDirection: 'row', flexWrap: 'wrap', gap: 8 },
        chip: { paddingVertical: 6, paddingHorizontal: 12, borderRadius: 16, backgroundColor: '#eee' },
        chosen: { backgroundColor: '#bfe3de' },
        error: { color: '#b3261e' },
        button: { padding: 14, borderRadius: 10, backgroundColor: '#0f8b7d', alignItems: 'center' },
        buttonText: { color: '#fff', fontWeight: '600' },
        delete: { padding: 14, alignItems: 'center' },
      });
      """;

  private static final String ENTITY_FORM_TEST =
      """
      import { fireEvent, render, screen, waitFor } from '@testing-library/react-native';
      import { EntityForm } from '../src/components/EntityForm';
      import type { FieldSpec } from '../src/form';

      const fields: FieldSpec[] = [
        { key: 'name', label: 'Name', kind: 'text', required: true },
        { key: 'size', label: 'Size', kind: 'choice', required: false, choices: ['SMALL', 'LARGE'] },
        { key: 'ownerId', label: 'Owner', kind: 'ref', required: false, options: () => Promise.resolve([{ value: 7, label: 'Ann' }]) },
        { key: 'done', label: 'Done', kind: 'boolean', required: false },
      ];

      test('checks, saves the values and is done', async () => {
        const save = jest.fn(() => Promise.resolve());
        const done = jest.fn();
        await render(<EntityForm fields={fields} save={save} done={done} submitLabel="Create" />);
        await fireEvent.press(screen.getByText('Create'));
        expect(await screen.findByText('Name is required.')).toBeTruthy();
        await fireEvent.changeText(screen.getByLabelText('name'), 'Box');
        await fireEvent.press(screen.getByLabelText('size:LARGE'));
        await fireEvent.press(await screen.findByLabelText('ownerId:7'));
        await fireEvent(screen.getByLabelText('done'), 'valueChange', true);
        await fireEvent.press(screen.getByText('Create'));
        await waitFor(() => expect(done).toHaveBeenCalled());
        expect(save).toHaveBeenCalledWith({ name: 'Box', size: 'LARGE', ownerId: 7, done: true });
      });

      test('loads the row, shows a failed save, and deletes', async () => {
        const save = jest.fn(() => Promise.reject(new Error('Taken')));
        const remove = jest.fn(() => Promise.resolve());
        const done = jest.fn();
        await render(
          <EntityForm
            fields={fields}
            load={() => Promise.resolve({ name: 'Old', size: 'SMALL', ownerId: null, done: false })}
            save={save}
            remove={remove}
            done={done}
            submitLabel="Save"
          />,
        );
        expect(await screen.findByDisplayValue('Old')).toBeTruthy();
        await fireEvent.press(screen.getByText('Save'));
        expect(await screen.findByText('Taken')).toBeTruthy();
        await fireEvent.press(screen.getByText('Delete'));
        await waitFor(() => expect(remove).toHaveBeenCalled());
        expect(done).toHaveBeenCalled();
      });

      test('a row that fails to load says why', async () => {
        await render(
          <EntityForm fields={fields} load={() => Promise.reject(new Error('Gone'))} save={jest.fn()} done={jest.fn()} submitLabel="Save" />,
        );
        expect(await screen.findByText('Gone')).toBeTruthy();
      });
      """;
}

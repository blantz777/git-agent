package com.lantz.gitagent.tools;

import com.lantz.gitagent.tools.DomainModel.Entity;
import com.lantz.gitagent.tools.DomainModel.Field;
import com.lantz.gitagent.tools.DomainModel.Type;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * The React CRUD code git-agent writes for each entity of a {@link DomainModel}, with tests that
 * pass and cover it: the types, a fetch client that reads the API's {@code {"message"}} errors, an
 * API module per entity, a list page (with delete), a form page (create and edit), a detail page
 * for an entity others refer to (listing those), the routes and menu, and the styles. Pages beyond
 * those go in {@code src/customRoutes.tsx}, which is the coder's to fill in.
 */
final class CrudWeb {

  /** The file the coder rewrites to add pages. */
  static final String CUSTOM_ROUTES = "src/customRoutes.tsx";

  private CrudWeb() {}

  /**
   * The files for every entity.
   *
   * @param model the entities
   * @param title the app's name, for the menu
   * @return path → content
   */
  static Map<String, String> files(DomainModel model, String title) {
    Map<String, String> files = new LinkedHashMap<>();
    files.put("src/types.ts", types(model));
    files.put("src/labels.ts", labels(model));
    files.put("src/format.ts", FORMAT);
    files.put("src/format.test.ts", FORMAT_TEST);
    files.put("src/api/client.ts", CLIENT);
    files.put("src/api/client.test.ts", CLIENT_TEST);
    files.put("src/test/samples.ts", samples(model));
    for (Entity e : model.entities()) {
      EntityFiles g = new EntityFiles(model, e);
      files.put("src/api/" + e.plural() + ".ts", g.api());
      files.put("src/api/" + e.plural() + ".test.ts", g.apiTest());
      files.put("src/pages/" + e.name() + "ListPage.tsx", g.listPage());
      files.put("src/pages/" + e.name() + "ListPage.test.tsx", g.listPageTest());
      files.put("src/pages/" + e.name() + "FormPage.tsx", g.formPage());
      files.put("src/pages/" + e.name() + "FormPage.test.tsx", g.formPageTest());
      if (!model.children(e.name()).isEmpty()) {
        files.put("src/pages/" + e.name() + "DetailPage.tsx", g.detailPage());
        files.put("src/pages/" + e.name() + "DetailPage.test.tsx", g.detailPageTest());
      }
    }
    files.put(CUSTOM_ROUTES, CUSTOM);
    files.put("src/App.tsx", app(model, title));
    files.put("src/App.test.tsx", appTest(model));
    files.put("src/index.css", CSS);
    return files;
  }

  /**
   * Whether the coder may rewrite a templated file: the custom routes.
   *
   * @param path the file's path
   * @return whether it is the coder's to fill in
   */
  static boolean rewritable(String path) {
    return CUSTOM_ROUTES.equals(path);
  }

  /**
   * One paragraph for the planner and the coder: what is written and where the app's own pages go.
   *
   * @param model the entities
   * @return the note
   */
  static String notes(DomainModel model) {
    String names = model.entities().stream().map(Entity::name).collect(Collectors.joining(", "));
    return "The CRUD pages for every entity are already written, with passing tests (do not list"
        + " or rewrite these files): src/types.ts (an interface per entity, <Entity>Input without"
        + " the id, and a union type plus <ENUM>_VALUES array per enum), src/labels.ts"
        + " (<entity>Label(row) names a row), src/format.ts (message(error), show(value),"
        + " words(ENUM_VALUE)), src/api/client.ts (request<T>(path, init) on /api, throwing"
        + " ApiError with the server's message; query(params)), and for each of "
        + names
        + ": src/api/<plural>.ts (list<Plural>(filter by <ref>Id), get<Entity>(id),"
        + " create<Entity>(input), update<Entity>(id, input), delete<Entity>(id)), and"
        + " src/pages/<Entity>ListPage.tsx, <Entity>FormPage.tsx and, for an entity others refer"
        + " to, <Entity>DetailPage.tsx; src/App.tsx routes /<plural>, /<plural>/new,"
        + " /<plural>/:id/edit and /<plural>/:id, with a menu; src/index.css styles tables,"
        + " forms, .page-header, .button, .error and .details. The entities:\n"
        + model.summary()
        + "Beyond those, write only the pages the description names, and add no page the"
        + " description doesn't name: each is a new page in src/pages/ named for what the"
        + " description calls it, using the API modules above, with its test (mock the API"
        + " module with vi.mock and render the page in a MemoryRouter), plus a rewrite of "
        + CUSTOM_ROUTES
        + ", which lists them: `export const customRoutes: CustomRoute[] = [{ path:"
        + " '/<path>', label: '<Label>', element: <<Name>Page /> }]` (label puts it in the menu; leave"
        + " it out for a page reached by a link). An API call the CRUD modules don't have goes"
        + " in a new module in src/api/ that calls request() from './client'.";
  }

  // ── Per-entity code ───────────────────────────────────────────────────────

  private static final class EntityFiles {
    private final DomainModel model;
    private final Entity e;
    private final String name;
    private final String var;
    private final String plural;
    private final String path;
    private final String words;
    private final String pluralWords;

    EntityFiles(DomainModel model, Entity e) {
      this.model = model;
      this.e = e;
      this.name = e.name();
      this.var = DomainModel.camel(name);
      this.plural = e.plural();
      this.path = "/" + DomainModel.kebab(plural);
      this.words = DomainModel.words(var).toLowerCase(Locale.ROOT);
      this.pluralWords = DomainModel.words(plural);
    }

    private String pluralCap() {
      return cap(plural);
    }

    // The entities this one refers to, each once.
    private Set<String> refEntities() {
      Set<String> refs = new LinkedHashSet<>();
      e.refs().forEach(f -> refs.add(f.ref()));
      return refs;
    }

    // ── API module ──
    String api() {
      String filter =
          e.refs().isEmpty()
              ? ""
              : "export interface "
                  + name
                  + "Filter {\n"
                  + e.refs().stream()
                      .map(f -> "  " + f.name() + "Id?: number;\n")
                      .collect(Collectors.joining())
                  + "}\n\n";
      String list =
          e.refs().isEmpty()
              ? "export function list"
                  + pluralCap()
                  + "(): Promise<"
                  + name
                  + "[]> {\n  return request<"
                  + name
                  + "[]>('"
                  + path
                  + "');\n}\n"
              : "export function list"
                  + pluralCap()
                  + "(filter: "
                  + name
                  + "Filter = {}): Promise<"
                  + name
                  + "[]> {\n  return request<"
                  + name
                  + "[]>(`"
                  + path
                  + "${query({ ...filter })}`);\n}\n";
      return "import { "
          + (e.refs().isEmpty() ? "" : "query, ")
          + "request } from './client';\nimport type { "
          + name
          + ", "
          + name
          + "Input } from '../types';\n\n"
          + filter
          + list
          + "\nexport function get"
          + name
          + "(id: number): Promise<"
          + name
          + "> {\n  return request<"
          + name
          + ">(`"
          + path
          + "/${id}`);\n}\n\nexport function create"
          + name
          + "(input: "
          + name
          + "Input): Promise<"
          + name
          + "> {\n  return request<"
          + name
          + ">('"
          + path
          + "', { method: 'POST', body: JSON.stringify(input) });\n}\n\nexport function update"
          + name
          + "(id: number, input: "
          + name
          + "Input): Promise<"
          + name
          + "> {\n  return request<"
          + name
          + ">(`"
          + path
          + "/${id}`, { method: 'PUT', body: JSON.stringify(input) });\n}\n\nexport function"
          + " delete"
          + name
          + "(id: number): Promise<void> {\n  return request<void>(`"
          + path
          + "/${id}`, { method: 'DELETE' });\n}\n";
    }

    String apiTest() {
      String listCall =
          e.refs().isEmpty()
              ? "list" + pluralCap() + "()"
              : "list" + pluralCap() + "({ " + e.refs().get(0).name() + "Id: 1 })";
      String listUrl =
          "/api" + path + (e.refs().isEmpty() ? "" : "?" + e.refs().get(0).name() + "Id=1");
      return "import { afterEach, describe, expect, it, vi } from 'vitest';\nimport {\n  create"
          + name
          + ",\n  delete"
          + name
          + ",\n  get"
          + name
          + ",\n  list"
          + pluralCap()
          + ",\n  update"
          + name
          + ",\n} from './"
          + plural
          + "';\nimport { sample"
          + name
          + ", sample"
          + name
          + "Input } from '../test/samples';\n\n"
          + "function reply(status: number, body?: unknown): Promise<Response> {\n"
          + "  return Promise.resolve(\n    new Response(body === undefined ? null :"
          + " JSON.stringify(body), {\n      status,\n      headers: { 'Content-Type':"
          + " 'application/json' },\n    }),\n  );\n}\n\ndescribe('"
          + plural
          + " API', () => {\n  afterEach(() => {\n    vi.unstubAllGlobals();\n  });\n\n"
          + "  it('lists', async () => {\n    const fetch = vi.fn(() => reply(200, [sample"
          + name
          + "(1)]));\n    vi.stubGlobal('fetch', fetch);\n\n    await expect("
          + listCall
          + ").resolves.toEqual([sample"
          + name
          + "(1)]);\n    expect(fetch).toHaveBeenCalledWith('"
          + listUrl
          + "', expect.anything());\n  });\n\n  it('gets one', async () => {\n"
          + "    vi.stubGlobal('fetch', vi.fn(() => reply(200, sample"
          + name
          + "(1))));\n\n    await expect(get"
          + name
          + "(1)).resolves.toEqual(sample"
          + name
          + "(1));\n  });\n\n  it('creates', async () => {\n    const fetch = vi.fn(() =>"
          + " reply(201, sample"
          + name
          + "(1)));\n    vi.stubGlobal('fetch', fetch);\n\n    await create"
          + name
          + "(sample"
          + name
          + "Input());\n    expect(fetch).toHaveBeenCalledWith(\n      '/api"
          + path
          + "',\n      expect.objectContaining({ method: 'POST', body:"
          + " JSON.stringify(sample"
          + name
          + "Input()) }),\n    );\n  });\n\n  it('updates', async () => {\n    const fetch ="
          + " vi.fn(() => reply(200, sample"
          + name
          + "(1)));\n    vi.stubGlobal('fetch', fetch);\n\n    await update"
          + name
          + "(1, sample"
          + name
          + "Input());\n    expect(fetch).toHaveBeenCalledWith('/api"
          + path
          + "/1', expect.objectContaining({ method: 'PUT' }));\n  });\n\n"
          + "  it('deletes', async () => {\n    const fetch = vi.fn(() => reply(204));\n"
          + "    vi.stubGlobal('fetch', fetch);\n\n    await expect(delete"
          + name
          + "(1)).resolves.toBeUndefined();\n    expect(fetch).toHaveBeenCalledWith('/api"
          + path
          + "/1', expect.objectContaining({ method: 'DELETE' }));\n  });\n});\n";
    }

    // ── List page ──
    String listPage() {
      Set<String> refs = refEntities();
      List<Field> columns = e.fields().stream().filter(f -> f.type() != Type.TEXT).toList();
      StringBuilder imports = new StringBuilder();
      imports.append("import { useEffect, useState } from 'react';\n");
      imports.append("import { Link } from 'react-router-dom';\n");
      imports
          .append("import { delete")
          .append(name)
          .append(", list")
          .append(pluralCap())
          .append(" } from '../api/")
          .append(plural)
          .append("';\n");
      for (String r : refs) {
        if (!r.equals(name)) {
          String rp = DomainModel.plural(r);
          imports
              .append("import { list")
              .append(cap(rp))
              .append(" } from '../api/")
              .append(rp)
              .append("';\n");
        }
      }
      String label0 = e.label();
      List<String> helpers = new ArrayList<>(List.of("message"));
      if (!e.refs().isEmpty()) {
        helpers.add("nameOf");
      }
      if (columns.stream()
          .anyMatch(
              f -> f.type() != Type.REF && f.type() != Type.ENUM && !f.name().equals(label0))) {
        helpers.add("show");
      }
      if (columns.stream().anyMatch(f -> f.type() == Type.ENUM)) {
        helpers.add("words");
      }
      imports
          .append("import { ")
          .append(String.join(", ", helpers))
          .append(" } from '../format';\nimport { ")
          .append(labelImports(refs))
          .append(" } from '../labels';\nimport type { ")
          .append(typeImports(refs))
          .append(" } from '../types';\n");
      StringBuilder state = new StringBuilder();
      state
          .append("  const [rows, setRows] = useState<")
          .append(name)
          .append("[] | null>(null);\n");
      for (String r : refs) {
        if (!r.equals(name)) {
          String rp = DomainModel.plural(r);
          state
              .append("  const [")
              .append(rp)
              .append(", set")
              .append(cap(rp))
              .append("] = useState<")
              .append(r)
              .append("[]>([]);\n");
        }
      }
      state.append("  const [error, setError] = useState<string | null>(null);\n");
      List<String> calls = new ArrayList<>();
      List<String> results = new ArrayList<>();
      StringBuilder sets = new StringBuilder();
      calls.add("list" + pluralCap() + "()");
      results.add("found");
      sets.append("        setRows(found);\n");
      for (String r : refs) {
        if (!r.equals(name)) {
          String rp = DomainModel.plural(r);
          calls.add("list" + cap(rp) + "()");
          results.add(rp + "Found");
          sets.append("        set").append(cap(rp)).append('(').append(rp).append("Found);\n");
        }
      }
      String detail = model.children(name).isEmpty() ? null : path + "/${row.id}";
      StringBuilder head = new StringBuilder();
      StringBuilder cells = new StringBuilder();
      String label = e.label();
      if (label == null) {
        head.append("              <th>#</th>\n");
        cells
            .append("                <td>")
            .append(link(detail, "{" + var + "Label(row)}"))
            .append("</td>\n");
      }
      for (Field f : columns) {
        head.append("              <th>").append(DomainModel.words(f.name())).append("</th>\n");
        String value;
        if (f.name().equals(label)) {
          value = link(detail, "{row." + f.name() + "}");
        } else if (f.type() == Type.REF) {
          String rows = f.ref().equals(name) ? "rows ?? []" : DomainModel.plural(f.ref());
          value =
              "{nameOf("
                  + rows
                  + ", row."
                  + f.name()
                  + "Id, "
                  + DomainModel.camel(f.ref())
                  + "Label)}";
        } else if (f.type() == Type.ENUM) {
          value = "{row." + f.name() + " ? words(row." + f.name() + ") : '—'}";
        } else {
          value = "{show(row." + f.name() + ")}";
        }
        cells.append("                <td>").append(value).append("</td>\n");
      }
      return imports
          + "\n/** Lists the "
          + pluralWords.toLowerCase(Locale.ROOT)
          + ", with links to edit and buttons to delete them. */\nexport function "
          + name
          + "ListPage() {\n"
          + state
          + "\n  useEffect(() => {\n    Promise.all(["
          + String.join(", ", calls)
          + "])\n      .then((["
          + String.join(", ", results)
          + "]) => {\n"
          + sets
          + "      })\n      .catch((e: unknown) => setError(message(e)));\n  }, []);\n\n"
          + "  async function remove(row: "
          + name
          + ") {\n    if (!window.confirm(`Delete "
          + words
          + " ${"
          + var
          + "Label(row)}?`)) {\n      return;\n    }\n    try {\n      await delete"
          + name
          + "(row.id);\n      setRows((current) => (current ?? []).filter((r) => r.id !=="
          + " row.id));\n    } catch (e) {\n      setError(message(e));\n    }\n  }\n\n"
          + "  return (\n    <section>\n      <header className=\"page-header\">\n        <h1>"
          + pluralWords
          + "</h1>\n        <Link className=\"button\" to=\""
          + path
          + "/new\">\n          New "
          + words
          + "\n        </Link>\n      </header>\n      {error && (\n        <p role=\"alert\""
          + " className=\"error\">\n          {error}\n        </p>\n      )}\n"
          + "      {rows === null && !error && <p>Loading…</p>}\n"
          + "      {rows !== null && rows.length === 0 && <p>No "
          + pluralWords.toLowerCase(Locale.ROOT)
          + " yet.</p>}\n      {rows !== null && rows.length > 0 && (\n        <table>\n"
          + "          <thead>\n            <tr>\n"
          + head
          + "              <th aria-label=\"Actions\" />\n            </tr>\n          </thead>\n"
          + "          <tbody>\n            {rows.map((row) => (\n              <tr key={row.id}>\n"
          + cells
          + "                <td className=\"actions\">\n                  <Link to={`"
          + path
          + "/${row.id}/edit`}>Edit</Link>\n                  <button type=\"button\""
          + " onClick={() => remove(row)}>\n                    Delete\n                  </button>\n"
          + "                </td>\n              </tr>\n            ))}\n          </tbody>\n"
          + "        </table>\n      )}\n    </section>\n  );\n}\n";
    }

    private String link(String detail, String text) {
      return detail == null ? text : "<Link to={`" + detail + "`}>" + text + "</Link>";
    }

    private String labelImports(Set<String> refs) {
      Set<String> names = new LinkedHashSet<>();
      names.add(var + "Label");
      refs.forEach(r -> names.add(DomainModel.camel(r) + "Label"));
      return String.join(", ", names.stream().sorted().toList());
    }

    private String typeImports(Set<String> refs) {
      Set<String> names = new LinkedHashSet<>();
      names.add(name);
      names.addAll(refs);
      return String.join(", ", names.stream().sorted().toList());
    }

    String listPageTest() {
      Set<String> refs = refEntities();
      StringBuilder mocks = new StringBuilder();
      mocks.append("vi.mock('../api/").append(plural).append("');\n");
      String firstImport =
          "import { delete" + name + ", list" + pluralCap() + " } from '../api/" + plural + "';\n";
      StringBuilder imports = new StringBuilder(firstImport);
      StringBuilder ready = new StringBuilder();
      ready
          .append("    vi.mocked(list")
          .append(pluralCap())
          .append(").mockResolvedValue([sample")
          .append(name)
          .append("(1)]);\n");
      List<String> sampleNames = new ArrayList<>();
      sampleNames.add("sample" + name);
      for (String r : refs) {
        if (!r.equals(name)) {
          String rp = DomainModel.plural(r);
          mocks.append("vi.mock('../api/").append(rp).append("');\n");
          imports
              .append("import { list")
              .append(cap(rp))
              .append(" } from '../api/")
              .append(rp)
              .append("';\n");
          ready
              .append("    vi.mocked(list")
              .append(cap(rp))
              .append(").mockResolvedValue([sample")
              .append(r)
              .append("(1)]);\n");
          sampleNames.add("sample" + r);
        }
      }
      String rowText = labelText(model, e, 1);
      return "import { fireEvent, render, screen, waitFor } from '@testing-library/react';\n"
          + "import { MemoryRouter } from 'react-router-dom';\nimport { beforeEach, describe,"
          + " expect, it, vi } from 'vitest';\n"
          + imports
          + "import { "
          + String.join(", ", sampleNames.stream().sorted().toList())
          + " } from '../test/samples';\nimport { "
          + name
          + "ListPage } from './"
          + name
          + "ListPage';\n\n"
          + mocks
          + "\nfunction renderPage() {\n  render(\n    <MemoryRouter>\n      <"
          + name
          + "ListPage />\n    </MemoryRouter>,\n  );\n}\n\ndescribe('"
          + name
          + "ListPage', () => {\n  beforeEach(() => {\n    vi.resetAllMocks();\n"
          + ready
          + "  });\n\n  it('lists the "
          + pluralWords.toLowerCase(Locale.ROOT)
          + "', async () => {\n    renderPage();\n\n    expect((await screen.findAllByText('"
          + rowText
          + "')).length).toBeGreaterThan(0);\n    expect(screen.getByRole('link', { name: 'Edit'"
          + " })).toHaveAttribute('href', '"
          + path
          + "/1/edit');\n  });\n\n  it('says when there are none', async () => {\n"
          + "    vi.mocked(list"
          + pluralCap()
          + ").mockResolvedValue([]);\n    renderPage();\n\n    expect(await screen.findByText('No "
          + pluralWords.toLowerCase(Locale.ROOT)
          + " yet.')).toBeInTheDocument();\n  });\n\n  it('deletes one when confirmed', async ()"
          + " => {\n    vi.spyOn(window, 'confirm').mockReturnValue(true);\n    vi.mocked(delete"
          + name
          + ").mockResolvedValue(undefined);\n    renderPage();\n\n    fireEvent.click(await"
          + " screen.findByRole('button', { name: 'Delete' }));\n\n    await waitFor(() =>"
          + " expect(screen.queryByText('"
          + rowText
          + "')).not.toBeInTheDocument());\n    expect(delete"
          + name
          + ").toHaveBeenCalledWith(1);\n  });\n\n  it('keeps it when not confirmed', async ()"
          + " => {\n    vi.spyOn(window, 'confirm').mockReturnValue(false);\n    renderPage();\n\n"
          + "    fireEvent.click(await screen.findByRole('button', { name: 'Delete' }));\n\n"
          + "    expect(delete"
          + name
          + ").not.toHaveBeenCalled();\n  });\n\n  it('shows why a delete failed', async () =>"
          + " {\n    vi.spyOn(window, 'confirm').mockReturnValue(true);\n    vi.mocked(delete"
          + name
          + ").mockRejectedValue(new Error('Still in use'));\n    renderPage();\n\n"
          + "    fireEvent.click(await screen.findByRole('button', { name: 'Delete' }));\n\n"
          + "    expect(await screen.findByRole('alert')).toHaveTextContent('Still in use');\n"
          + "  });\n\n  it('shows why loading failed', async () => {\n    vi.mocked(list"
          + pluralCap()
          + ").mockRejectedValue(new Error('Server down'));\n    renderPage();\n\n"
          + "    expect(await screen.findByRole('alert')).toHaveTextContent('Server down');\n"
          + "  });\n});\n";
    }

    // ── Form page ──
    String formPage() {
      Set<String> refs = refEntities();
      StringBuilder imports = new StringBuilder();
      imports.append("import { useEffect, useState, type FormEvent } from 'react';\n");
      imports.append("import { Link, useNavigate, useParams } from 'react-router-dom';\n");
      imports
          .append("import { create")
          .append(name)
          .append(", get")
          .append(name)
          .append(", update")
          .append(name)
          .append(" } from '../api/")
          .append(plural)
          .append("';\n");
      for (String r : refs) {
        String rp = DomainModel.plural(r);
        if (!r.equals(name)) {
          imports
              .append("import { list")
              .append(cap(rp))
              .append(" } from '../api/")
              .append(rp)
              .append("';\n");
        } else {
          // A reference to its own kind: the list comes from the same module.
          imports.setLength(0);
          imports.append("import { useEffect, useState, type FormEvent } from 'react';\n");
          imports.append("import { Link, useNavigate, useParams } from 'react-router-dom';\n");
          imports
              .append("import { create")
              .append(name)
              .append(", get")
              .append(name)
              .append(", list")
              .append(pluralCap())
              .append(", update")
              .append(name)
              .append(" } from '../api/")
              .append(plural)
              .append("';\n");
          for (String other : refs) {
            if (!other.equals(name)) {
              String op = DomainModel.plural(other);
              imports
                  .append("import { list")
                  .append(cap(op))
                  .append(" } from '../api/")
                  .append(op)
                  .append("';\n");
            }
          }
          break;
        }
      }
      boolean enums = e.fields().stream().anyMatch(f -> f.type() == Type.ENUM);
      imports
          .append("import { message")
          .append(enums ? ", words" : "")
          .append(" } from '../format';\n");
      if (!refs.isEmpty()) {
        imports
            .append("import { ")
            .append(
                refs.stream()
                    .map(r -> DomainModel.camel(r) + "Label")
                    .sorted()
                    .collect(Collectors.joining(", ")))
            .append(" } from '../labels';\n");
      }
      Set<String> valueImports = new LinkedHashSet<>();
      Set<String> typeImports = new LinkedHashSet<>();
      typeImports.add(name);
      typeImports.add(name + "Input");
      typeImports.addAll(refs);
      for (Field f : e.fields()) {
        if (f.type() == Type.ENUM) {
          valueImports.add(enumConst(f.enumName()));
          typeImports.add(f.enumName());
        }
      }
      if (!valueImports.isEmpty()) {
        imports
            .append("import { ")
            .append(String.join(", ", valueImports.stream().sorted().toList()))
            .append(" } from '../types';\n");
      }
      imports
          .append("import type { ")
          .append(String.join(", ", typeImports.stream().sorted().toList()))
          .append(" } from '../types';\n");

      StringBuilder formType = new StringBuilder("interface Form {\n");
      StringBuilder empty = new StringBuilder("const EMPTY: Form = {\n");
      StringBuilder toForm = new StringBuilder();
      StringBuilder toInput = new StringBuilder();
      StringBuilder inputs = new StringBuilder();
      for (Field f : e.fields()) {
        String key = formKey(f);
        boolean bool = f.type() == Type.BOOLEAN;
        formType
            .append("  ")
            .append(key)
            .append(": ")
            .append(bool ? "boolean" : "string")
            .append(";\n");
        empty.append("  ").append(key).append(": ").append(bool ? "false" : "''").append(",\n");
        toForm.append("    ").append(key).append(": ").append(toFormValue(f)).append(",\n");
        toInput.append("    ").append(key).append(": ").append(toInputValue(f)).append(",\n");
        inputs.append(input(f));
      }
      formType.append("}\n");
      empty.append("};\n");
      StringBuilder state = new StringBuilder();
      StringBuilder loads = new StringBuilder();
      for (String r : refs) {
        String rp = DomainModel.plural(r);
        state
            .append("  const [")
            .append(rp)
            .append("Options, set")
            .append(cap(rp))
            .append("Options] = useState<")
            .append(r)
            .append("[]>([]);\n");
        loads
            .append("    list")
            .append(cap(rp))
            .append("()\n      .then(set")
            .append(cap(rp))
            .append("Options)\n      .catch((e: unknown) => setError(message(e)));\n");
      }
      String loadEffect = loads.isEmpty() ? "" : "\n  useEffect(() => {\n" + loads + "  }, []);\n";
      return imports
          + "\n"
          + formType
          + "\n"
          + empty
          + "\nfunction toForm(row: "
          + name
          + "): Form {\n  return {\n"
          + toForm
          + "  };\n}\n\nfunction toInput(form: Form): "
          + name
          + "Input {\n  return {\n"
          + toInput
          + "  };\n}\n\n/** Creates a "
          + words
          + ", or edits one when the route has its id. */\nexport function "
          + name
          + "FormPage() {\n  const { id } = useParams();\n  const editing = id !== undefined;\n"
          + "  const navigate = useNavigate();\n  const [form, setForm] = useState<Form>(EMPTY);\n"
          + state
          + "  const [error, setError] = useState<string | null>(null);\n"
          + "  const [loading, setLoading] = useState(editing);\n"
          + loadEffect
          + "\n  useEffect(() => {\n    if (id === undefined) {\n      return;\n    }\n    get"
          + name
          + "(Number(id))\n      .then((row) => setForm(toForm(row)))\n      .catch((e: unknown)"
          + " => setError(message(e)))\n      .finally(() => setLoading(false));\n  }, [id]);\n\n"
          + "  function set<K extends keyof Form>(key: K, value: Form[K]) {\n"
          + "    setForm((current) => ({ ...current, [key]: value }));\n  }\n\n"
          + "  async function submit(event: FormEvent) {\n    event.preventDefault();\n"
          + "    setError(null);\n    try {\n      if (editing) {\n        await update"
          + name
          + "(Number(id), toInput(form));\n      } else {\n        await create"
          + name
          + "(toInput(form));\n      }\n      navigate('"
          + path
          + "');\n    } catch (e) {\n      setError(message(e));\n    }\n  }\n\n"
          + "  if (loading) {\n    return <p>Loading…</p>;\n  }\n\n  return (\n    <section>\n"
          + "      <h1>{editing ? 'Edit "
          + words
          + "' : 'New "
          + words
          + "'}</h1>\n      {error && (\n        <p role=\"alert\" className=\"error\">\n"
          + "          {error}\n        </p>\n      )}\n      <form className=\"form\""
          + " onSubmit={submit}>\n"
          + inputs
          + "        <div className=\"form-actions\">\n          <button type=\"submit\">Save</button>\n"
          + "          <Link to=\""
          + path
          + "\">Cancel</Link>\n        </div>\n      </form>\n    </section>\n  );\n}\n";
    }

    private String formKey(Field f) {
      return f.type() == Type.REF ? f.name() + "Id" : f.name();
    }

    private String toFormValue(Field f) {
      String v = "row." + formKey(f);
      return switch (f.type()) {
        case BOOLEAN -> v + " ?? false";
        case STRING, TEXT, EMAIL, DATE -> v + " ?? ''";
        case DATETIME -> "(" + v + " ?? '').slice(0, 16)";
        case ENUM -> v + " ?? ''";
        case INT, DECIMAL, REF -> v + " === null ? '' : String(" + v + ")";
      };
    }

    private String toInputValue(Field f) {
      String v = "form." + formKey(f);
      boolean req = f.required();
      return switch (f.type()) {
        case BOOLEAN -> v;
        case STRING, TEXT, EMAIL, DATE, DATETIME -> req ? v : v + " === '' ? null : " + v;
        case ENUM ->
            req
                ? v + " as " + f.enumName()
                : v + " === '' ? null : (" + v + " as " + f.enumName() + ")";
        case INT, DECIMAL, REF ->
            req ? "Number(" + v + ")" : v + " === '' ? null : Number(" + v + ")";
      };
    }

    private String input(Field f) {
      String key = formKey(f);
      String id = DomainModel.kebab(var) + "-" + DomainModel.kebab(key);
      String label = DomainModel.words(f.name());
      String req = f.required() ? " required" : "";
      String onChange = "onChange={(e) => set('" + key + "', e.target.value)}";
      String control =
          switch (f.type()) {
            case BOOLEAN ->
                "<input\n            id=\""
                    + id
                    + "\"\n            type=\"checkbox\"\n            checked={form."
                    + key
                    + "}\n            onChange={(e) => set('"
                    + key
                    + "', e.target.checked)}\n          />";
            case TEXT ->
                "<textarea id=\"" + id + "\" value={form." + key + "} " + onChange + req + " />";
            case ENUM ->
                "<select id=\""
                    + id
                    + "\" value={form."
                    + key
                    + "} "
                    + onChange
                    + req
                    + ">\n            <option value=\"\">Choose…</option>\n            {"
                    + enumConst(f.enumName())
                    + ".map((value) => (\n              <option key={value} value={value}>\n"
                    + "                {words(value)}\n              </option>\n            ))}\n"
                    + "          </select>";
            case REF ->
                "<select id=\""
                    + id
                    + "\" value={form."
                    + key
                    + "} "
                    + onChange
                    + req
                    + ">\n            <option value=\"\">"
                    + (f.required() ? "Choose…" : "None")
                    + "</option>\n            {"
                    + DomainModel.plural(f.ref())
                    + "Options.map((option) => (\n              <option key={option.id}"
                    + " value={option.id}>\n                {"
                    + DomainModel.camel(f.ref())
                    + "Label(option)}\n              </option>\n            ))}\n          </select>";
            default ->
                "<input\n            id=\""
                    + id
                    + "\"\n            type=\""
                    + inputType(f)
                    + "\"\n"
                    + (f.type() == Type.DECIMAL ? "            step=\"any\"\n" : "")
                    + "            value={form."
                    + key
                    + "}\n            "
                    + onChange
                    + "\n"
                    + (req.isEmpty() ? "" : "            required\n")
                    + "          />";
          };
      return "        <div className=\"field"
          + (f.type() == Type.BOOLEAN ? " field-check" : "")
          + "\">\n          <label htmlFor=\""
          + id
          + "\">"
          + label
          + "</label>\n          "
          + control
          + "\n        </div>\n";
    }

    private String inputType(Field f) {
      return switch (f.type()) {
        case EMAIL -> "email";
        case INT, DECIMAL -> "number";
        case DATE -> "date";
        case DATETIME -> "datetime-local";
        default -> "text";
      };
    }

    String formPageTest() {
      Set<String> refs = refEntities();
      StringBuilder mocks = new StringBuilder();
      mocks.append("vi.mock('../api/").append(plural).append("');\n");
      String firstImport =
          "import { create"
              + name
              + ", get"
              + name
              + (refs.contains(name) ? ", list" + pluralCap() : "")
              + ", update"
              + name
              + " } from '../api/"
              + plural
              + "';\n";
      StringBuilder imports = new StringBuilder(firstImport);
      StringBuilder ready = new StringBuilder();
      Set<String> sampleNames = new LinkedHashSet<>();
      sampleNames.add("sample" + name);
      for (String r : refs) {
        String rp = DomainModel.plural(r);
        if (!r.equals(name)) {
          mocks.append("vi.mock('../api/").append(rp).append("');\n");
          imports
              .append("import { list")
              .append(cap(rp))
              .append(" } from '../api/")
              .append(rp)
              .append("';\n");
        }
        ready
            .append("    vi.mocked(list")
            .append(cap(rp))
            .append(").mockResolvedValue([sample")
            .append(r)
            .append("(1)]);\n");
        sampleNames.add("sample" + r);
      }
      String label = e.label();
      String fill =
          label == null
              ? ""
              : "    fireEvent.change(screen.getByLabelText('"
                  + DomainModel.words(label)
                  + "'), { target: { value: 'Changed' } });\n";
      String created =
          label == null
              ? "    await waitFor(() => expect(create" + name + ").toHaveBeenCalled());\n"
              : "    await waitFor(() =>\n      expect(create"
                  + name
                  + ").toHaveBeenCalledWith(expect.objectContaining({ "
                  + label
                  + ": 'Changed' })),\n    );\n";
      String shown =
          label == null
              ? "    await screen.findByRole('button', { name: 'Save' });\n"
              : "    expect((await screen.findAllByDisplayValue('"
                  + labelText(model, e, 1)
                  + "')).length).toBeGreaterThan(0);\n";
      return "import { fireEvent, render, screen, waitFor } from '@testing-library/react';\n"
          + "import { MemoryRouter, Route, Routes } from 'react-router-dom';\nimport {"
          + " beforeEach, describe, expect, it, vi } from 'vitest';\n"
          + imports
          + "import { "
          + String.join(", ", sampleNames.stream().sorted().toList())
          + " } from '../test/samples';\nimport { "
          + name
          + "FormPage } from './"
          + name
          + "FormPage';\n\n"
          + mocks
          + "\nfunction renderAt(url: string) {\n  render(\n    <MemoryRouter initialEntries={[url]}>\n"
          + "      <Routes>\n        <Route path=\""
          + path
          + "/new\" element={<"
          + name
          + "FormPage />} />\n        <Route path=\""
          + path
          + "/:id/edit\" element={<"
          + name
          + "FormPage />} />\n        <Route path=\""
          + path
          + "\" element={<p>Back to the list</p>} />\n      </Routes>\n    </MemoryRouter>,\n"
          + "  );\n}\n\nfunction submit() {\n  fireEvent.submit(screen.getByRole('button', {"
          + " name: 'Save' }).closest('form')!);\n}\n\ndescribe('"
          + name
          + "FormPage', () => {\n  beforeEach(() => {\n    vi.resetAllMocks();\n"
          + ready
          + "  });\n\n  it('creates a "
          + words
          + "', async () => {\n    vi.mocked(create"
          + name
          + ").mockResolvedValue(sample"
          + name
          + "(1));\n    renderAt('"
          + path
          + "/new');\n\n"
          + fill
          + "    submit();\n\n"
          + created
          + "    expect(await screen.findByText('Back to the list')).toBeInTheDocument();\n"
          + "  });\n\n  it('edits a "
          + words
          + "', async () => {\n    vi.mocked(get"
          + name
          + ").mockResolvedValue(sample"
          + name
          + "(1));\n    vi.mocked(update"
          + name
          + ").mockResolvedValue(sample"
          + name
          + "(1));\n    renderAt('"
          + path
          + "/1/edit');\n\n"
          + shown
          + "    submit();\n\n    await waitFor(() => expect(update"
          + name
          + ").toHaveBeenCalledWith(1, expect.anything()));\n  });\n\n"
          + "  it('shows why saving failed', async () => {\n    vi.mocked(create"
          + name
          + ").mockRejectedValue(new Error('Not valid'));\n    renderAt('"
          + path
          + "/new');\n\n    submit();\n\n    expect(await"
          + " screen.findByRole('alert')).toHaveTextContent('Not valid');\n  });\n\n"
          + "  it('shows why loading failed', async () => {\n    vi.mocked(get"
          + name
          + ").mockRejectedValue(new Error('Gone'));\n    renderAt('"
          + path
          + "/9/edit');\n\n    expect(await"
          + " screen.findByRole('alert')).toHaveTextContent('Gone');\n  });\n});\n";
    }

    // ── Detail page ──
    String detailPage() {
      List<List<String>> children = model.children(name);
      Set<String> childEntities = new LinkedHashSet<>();
      children.forEach(c -> childEntities.add(c.get(0)));
      StringBuilder imports = new StringBuilder();
      imports.append("import { useEffect, useState } from 'react';\n");
      imports.append("import { Link, useParams } from 'react-router-dom';\n");
      boolean selfChild = childEntities.contains(name);
      imports
          .append("import { get")
          .append(name)
          .append(selfChild ? ", list" + pluralCap() : "")
          .append(" } from '../api/")
          .append(plural)
          .append("';\n");
      for (String c : childEntities) {
        if (!c.equals(name)) {
          String cp = DomainModel.plural(c);
          imports
              .append("import { list")
              .append(cap(cp))
              .append(" } from '../api/")
              .append(cp)
              .append("';\n");
        }
      }
      List<Field> shown = e.fields().stream().filter(f -> f.type() != Type.REF).toList();
      boolean enums = shown.stream().anyMatch(f -> f.type() == Type.ENUM);
      imports
          .append("import { message")
          .append(shown.isEmpty() ? "" : ", show")
          .append(enums ? ", words" : "")
          .append(" } from '../format';\n");
      Set<String> labelNames = new LinkedHashSet<>();
      labelNames.add(var + "Label");
      childEntities.forEach(c -> labelNames.add(DomainModel.camel(c) + "Label"));
      imports
          .append("import { ")
          .append(String.join(", ", labelNames.stream().sorted().toList()))
          .append(" } from '../labels';\n");
      Set<String> types = new LinkedHashSet<>();
      types.add(name);
      types.addAll(childEntities);
      imports
          .append("import type { ")
          .append(String.join(", ", types.stream().sorted().toList()))
          .append(" } from '../types';\n");
      StringBuilder state = new StringBuilder();
      List<String> calls = new ArrayList<>();
      List<String> results = new ArrayList<>();
      StringBuilder sets = new StringBuilder();
      StringBuilder sections = new StringBuilder();
      calls.add("get" + name + "(key)");
      results.add("found");
      sets.append("        setRow(found);\n");
      for (List<String> c : children) {
        String child = c.get(0);
        String field = c.get(1);
        long sameEntity = children.stream().filter(x -> x.get(0).equals(child)).count();
        String stateName =
            DomainModel.camel(DomainModel.plural(child))
                + (sameEntity > 1 ? "As" + cap(field) : "");
        state
            .append("  const [")
            .append(stateName)
            .append(", set")
            .append(cap(stateName))
            .append("] = useState<")
            .append(child)
            .append("[]>([]);\n");
        calls.add("list" + cap(DomainModel.plural(child)) + "({ " + field + "Id: key })");
        results.add(stateName + "Found");
        sets.append("        set")
            .append(cap(stateName))
            .append('(')
            .append(stateName)
            .append("Found);\n");
        String heading =
            DomainModel.words(DomainModel.plural(child))
                + (sameEntity > 1
                    ? " (" + DomainModel.words(field).toLowerCase(Locale.ROOT) + ")"
                    : "");
        String childPath = "/" + DomainModel.kebab(DomainModel.plural(child));
        String target =
            model.children(child).isEmpty()
                ? childPath + "/${item.id}/edit"
                : childPath + "/${item.id}";
        sections
            .append("      <h2>")
            .append(heading)
            .append("</h2>\n      {")
            .append(stateName)
            .append(
                ".length === 0 ? (\n        <p>None yet.</p>\n      ) : (\n        <ul>\n          {")
            .append(stateName)
            .append(".map((item) => (\n            <li key={item.id}>\n              <Link to={`")
            .append(target)
            .append("`}>{")
            .append(DomainModel.camel(child))
            .append(
                "Label(item)}</Link>\n            </li>\n          ))}\n        </ul>\n      )}\n");
      }
      StringBuilder details = new StringBuilder();
      for (Field f : shown) {
        String value =
            f.type() == Type.ENUM
                ? "{row." + f.name() + " ? words(row." + f.name() + ") : '—'}"
                : "{show(row." + f.name() + ")}";
        details
            .append("        <dt>")
            .append(DomainModel.words(f.name()))
            .append("</dt>\n        <dd>")
            .append(value)
            .append("</dd>\n");
      }
      return imports
          + "\n/** One "
          + words
          + ", with the rows that refer to it. */\nexport function "
          + name
          + "DetailPage() {\n  const { id } = useParams();\n  const [row, setRow] = useState<"
          + name
          + " | null>(null);\n"
          + state
          + "  const [error, setError] = useState<string | null>(null);\n\n  useEffect(() => {\n"
          + "    const key = Number(id);\n    Promise.all(["
          + String.join(", ", calls)
          + "])\n      .then((["
          + String.join(", ", results)
          + "]) => {\n"
          + sets
          + "      })\n      .catch((e: unknown) => setError(message(e)));\n  }, [id]);\n\n"
          + "  if (error) {\n    return (\n      <p role=\"alert\" className=\"error\">\n"
          + "        {error}\n      </p>\n    );\n  }\n  if (row === null) {\n"
          + "    return <p>Loading…</p>;\n  }\n\n  return (\n    <section>\n"
          + "      <header className=\"page-header\">\n        <h1>{"
          + var
          + "Label(row)}</h1>\n        <Link className=\"button\" to={`"
          + path
          + "/${row.id}/edit`}>\n          Edit\n        </Link>\n      </header>\n"
          + (details.isEmpty()
              ? ""
              : "      <dl className=\"details\">\n" + details + "      </dl>\n")
          + sections
          + "    </section>\n  );\n}\n";
    }

    String detailPageTest() {
      List<List<String>> children = model.children(name);
      Set<String> childEntities = new LinkedHashSet<>();
      children.forEach(c -> childEntities.add(c.get(0)));
      StringBuilder mocks = new StringBuilder();
      mocks.append("vi.mock('../api/").append(plural).append("');\n");
      String firstImport =
          "import { get"
              + name
              + (childEntities.contains(name) ? ", list" + pluralCap() : "")
              + " } from '../api/"
              + plural
              + "';\n";
      StringBuilder imports = new StringBuilder(firstImport);
      StringBuilder ready = new StringBuilder();
      Set<String> sampleNames = new LinkedHashSet<>();
      sampleNames.add("sample" + name);
      for (String c : childEntities) {
        String cp = DomainModel.plural(c);
        if (!c.equals(name)) {
          mocks.append("vi.mock('../api/").append(cp).append("');\n");
          imports
              .append("import { list")
              .append(cap(cp))
              .append(" } from '../api/")
              .append(cp)
              .append("';\n");
        }
        ready
            .append("    vi.mocked(list")
            .append(cap(cp))
            .append(").mockResolvedValue([sample")
            .append(c)
            .append("(2)]);\n");
        sampleNames.add("sample" + c);
      }
      String firstChild = children.get(0).get(0);
      return "import { render, screen } from '@testing-library/react';\n"
          + "import { MemoryRouter, Route, Routes } from 'react-router-dom';\nimport {"
          + " beforeEach, describe, expect, it, vi } from 'vitest';\n"
          + imports
          + "import { "
          + String.join(", ", sampleNames.stream().sorted().toList())
          + " } from '../test/samples';\nimport { "
          + name
          + "DetailPage } from './"
          + name
          + "DetailPage';\n\n"
          + mocks
          + "\nfunction renderPage() {\n  render(\n    <MemoryRouter initialEntries={['"
          + path
          + "/1']}>\n      <Routes>\n        <Route path=\""
          + path
          + "/:id\" element={<"
          + name
          + "DetailPage />} />\n      </Routes>\n    </MemoryRouter>,\n  );\n}\n\ndescribe('"
          + name
          + "DetailPage', () => {\n  beforeEach(() => {\n    vi.resetAllMocks();\n"
          + "    vi.mocked(get"
          + name
          + ").mockResolvedValue(sample"
          + name
          + "(1));\n"
          + ready
          + "  });\n\n  it('shows the "
          + words
          + " and what refers to it', async () => {\n    renderPage();\n\n"
          + "    expect(await screen.findByRole('heading', { level: 1 })).toHaveTextContent('"
          + labelText(model, e, 1)
          + "');\n    expect(screen.getAllByText('"
          + labelText(model, model.entity(firstChild), 2)
          + "').length).toBeGreaterThan(0);\n  });\n\n  it('says when nothing refers to it',"
          + " async () => {\n"
          + childEntities.stream()
              .map(
                  c ->
                      "    vi.mocked(list"
                          + cap(DomainModel.plural(c))
                          + ").mockResolvedValue([]);\n")
              .collect(Collectors.joining())
          + "    renderPage();\n\n    expect((await screen.findAllByText('None"
          + " yet.')).length).toBeGreaterThan(0);\n  });\n\n  it('shows why loading failed',"
          + " async () => {\n    vi.mocked(get"
          + name
          + ").mockRejectedValue(new Error('Gone'));\n    renderPage();\n\n    expect(await"
          + " screen.findByRole('alert')).toHaveTextContent('Gone');\n  });\n});\n";
    }
  }

  // ── Shared files ──────────────────────────────────────────────────────────

  private static String types(DomainModel model) {
    StringBuilder sb =
        new StringBuilder("/** The API's data, as JSON. Dates are ISO strings. */\n");
    for (DomainModel.EnumType en : model.enums()) {
      sb.append("\nexport type ")
          .append(en.name())
          .append(" = ")
          .append(en.values().stream().map(v -> "'" + v + "'").collect(Collectors.joining(" | ")))
          .append(";\nexport const ")
          .append(enumConst(en.name()))
          .append(": ")
          .append(en.name())
          .append("[] = [")
          .append(en.values().stream().map(v -> "'" + v + "'").collect(Collectors.joining(", ")))
          .append("];\n");
    }
    for (Entity e : model.entities()) {
      sb.append("\nexport interface ").append(e.name()).append(" {\n  id: number;\n");
      for (Field f : e.fields()) {
        sb.append("  ")
            .append(f.type() == Type.REF ? f.name() + "Id" : f.name())
            .append(": ")
            .append(tsType(f))
            .append(f.required() ? "" : " | null")
            .append(";\n");
      }
      sb.append("}\n\nexport type ")
          .append(e.name())
          .append("Input = Omit<")
          .append(e.name())
          .append(", 'id'>;\n");
    }
    return sb.toString();
  }

  private static String tsType(Field f) {
    return switch (f.type()) {
      case STRING, TEXT, EMAIL, DATE, DATETIME -> "string";
      case INT, DECIMAL, REF -> "number";
      case BOOLEAN -> "boolean";
      case ENUM -> f.enumName();
    };
  }

  private static String enumConst(String enumName) {
    return DomainModel.constant(enumName) + "_VALUES";
  }

  private static String labels(DomainModel model) {
    StringBuilder sb = new StringBuilder("import type { ");
    sb.append(
        model.entities().stream().map(Entity::name).sorted().collect(Collectors.joining(", ")));
    sb.append(" } from './types';\n");
    for (Entity e : model.entities()) {
      String label = e.label();
      sb.append("\n/** What names a ")
          .append(DomainModel.words(DomainModel.camel(e.name())).toLowerCase(Locale.ROOT))
          .append(" in lists and menus. */\nexport function ")
          .append(DomainModel.camel(e.name()))
          .append("Label(row: ")
          .append(e.name())
          .append("): string {\n  return ")
          .append(
              label == null
                  ? "`#${row.id}`"
                  : e.field(label).required()
                      ? "row." + label
                      : "row." + label + " ?? `#${row.id}`")
          .append(";\n}\n");
    }
    return sb.toString();
  }

  // What a sample row's label shows, as the tests look for it.
  static String labelText(DomainModel model, Entity e, int n) {
    String label = e.label();
    return label == null ? "#" + n : sampleString(e, e.field(label), n);
  }

  private static String sampleString(Entity e, Field f, int n) {
    return switch (f.type()) {
      case EMAIL -> DomainModel.camel(e.name()).toLowerCase(Locale.ROOT) + n + "@example.com";
      case TEXT -> DomainModel.words(f.name()) + " text " + n;
      default ->
          f.name().equals(e.label())
              ? DomainModel.words(DomainModel.camel(e.name())) + " " + n
              : DomainModel.words(f.name()) + " " + n;
    };
  }

  private static String samples(DomainModel model) {
    StringBuilder sb = new StringBuilder("import type { ");
    List<String> types = new ArrayList<>();
    for (Entity e : model.entities()) {
      types.add(e.name());
      types.add(e.name() + "Input");
    }
    sb.append(String.join(", ", types.stream().sorted().toList()))
        .append(
            " } from '../types';\n\n// Rows for tests: n picks the id and tells the text apart.\n");
    for (Entity e : model.entities()) {
      sb.append("\nexport function sample")
          .append(e.name())
          .append("(n: number): ")
          .append(e.name())
          .append(" {\n  return { id: n, ...sample")
          .append(e.name())
          .append("Input(n) };\n}\n\nexport function sample")
          .append(e.name())
          .append("Input(n = 1): ")
          .append(e.name())
          .append("Input {\n  return {\n");
      for (Field f : e.fields()) {
        sb.append("    ")
            .append(f.type() == Type.REF ? f.name() + "Id" : f.name())
            .append(": ")
            .append(sampleTs(e, f))
            .append(",\n");
      }
      sb.append("  };\n}\n");
    }
    return sb.toString();
  }

  private static String sampleTs(Entity e, Field f) {
    return switch (f.type()) {
      case EMAIL ->
          "`" + DomainModel.camel(e.name()).toLowerCase(Locale.ROOT) + "${n}@example.com`";
      case STRING, TEXT -> {
        String text = sampleString(e, f, 0);
        yield "`" + text.substring(0, text.length() - 1) + "${n}`";
      }
      case INT -> "n";
      case DECIMAL -> "n + 0.5";
      case BOOLEAN -> "n % 2 === 1";
      case DATE -> "'2030-01-0' + n";
      case DATETIME -> "'2030-01-0' + n + 'T09:00:00'";
      case ENUM -> "'" + f.values().get(0) + "'";
      case REF -> "1";
    };
  }

  private static String app(DomainModel model, String title) {
    String firstImport =
        "import { BrowserRouter, Navigate, NavLink, Route, Routes } from 'react-router-dom';\n";
    StringBuilder imports = new StringBuilder(firstImport);
    imports.append("import { customRoutes } from './customRoutes';\n");
    StringBuilder links = new StringBuilder();
    StringBuilder routes = new StringBuilder();
    for (Entity e : model.entities()) {
      String path = "/" + DomainModel.kebab(e.plural());
      boolean detail = !model.children(e.name()).isEmpty();
      imports
          .append("import { ")
          .append(e.name())
          .append("FormPage } from './pages/")
          .append(e.name())
          .append("FormPage';\n");
      imports
          .append("import { ")
          .append(e.name())
          .append("ListPage } from './pages/")
          .append(e.name())
          .append("ListPage';\n");
      if (detail) {
        imports
            .append("import { ")
            .append(e.name())
            .append("DetailPage } from './pages/")
            .append(e.name())
            .append("DetailPage';\n");
      }
      links
          .append("        <NavLink to=\"")
          .append(path)
          .append("\">")
          .append(DomainModel.words(e.plural()))
          .append("</NavLink>\n");
      routes
          .append("          <Route path=\"")
          .append(path)
          .append("\" element={<")
          .append(e.name())
          .append("ListPage />} />\n");
      routes
          .append("          <Route path=\"")
          .append(path)
          .append("/new\" element={<")
          .append(e.name())
          .append("FormPage />} />\n");
      routes
          .append("          <Route path=\"")
          .append(path)
          .append("/:id/edit\" element={<")
          .append(e.name())
          .append("FormPage />} />\n");
      if (detail) {
        routes
            .append("          <Route path=\"")
            .append(path)
            .append("/:id\" element={<")
            .append(e.name())
            .append("DetailPage />} />\n");
      }
    }
    imports.append("import './index.css';\n");
    String first = "/" + DomainModel.kebab(model.entities().get(0).plural());
    return imports
        + "\n/** The menu and every page, inside whatever router the caller gives. */\n"
        + "export function AppRoutes() {\n  return (\n    <div className=\"app\">\n"
        + "      <nav className=\"nav\">\n        <span className=\"brand\">"
        + title.replace("<", "").replace("{", "")
        + "</span>\n"
        + links
        + "        {customRoutes\n          .filter((route) => route.label)\n"
        + "          .map((route) => (\n            <NavLink key={route.path} to={route.path}>\n"
        + "              {route.label}\n            </NavLink>\n          ))}\n      </nav>\n"
        + "      <main className=\"content\">\n        <Routes>\n          <Route path=\"/\""
        + " element={<Navigate to=\""
        + first
        + "\" replace />} />\n"
        + routes
        + "          {customRoutes.map((route) => (\n            <Route key={route.path}"
        + " path={route.path} element={route.element} />\n          ))}\n"
        + "          <Route path=\"*\" element={<p>Page not found.</p>} />\n        </Routes>\n"
        + "      </main>\n    </div>\n  );\n}\n\n/** The app, routed by the browser's address. */\n"
        + "export function App() {\n  return (\n    <BrowserRouter>\n      <AppRoutes />\n"
        + "    </BrowserRouter>\n  );\n}\n";
  }

  private static String appTest(DomainModel model) {
    StringBuilder mocks = new StringBuilder();
    StringBuilder imports = new StringBuilder();
    StringBuilder ready = new StringBuilder();
    for (Entity e : model.entities()) {
      mocks.append("vi.mock('./api/").append(e.plural()).append("');\n");
      imports
          .append("import { list")
          .append(cap(e.plural()))
          .append(" } from './api/")
          .append(e.plural())
          .append("';\n");
      ready
          .append("    vi.mocked(list")
          .append(cap(e.plural()))
          .append(").mockResolvedValue([]);\n");
    }
    Entity first = model.entities().get(0);
    String firstPlural = DomainModel.words(first.plural());
    return "import { render, screen } from '@testing-library/react';\n"
        + "import { MemoryRouter } from 'react-router-dom';\nimport { beforeEach, describe,"
        + " expect, it, vi } from 'vitest';\nimport { App, AppRoutes } from './App';\n"
        + imports
        + "\n"
        + mocks
        + "\ndescribe('App', () => {\n  beforeEach(() => {\n"
        + ready
        + "  });\n\n  it('opens on the first list', async () => {\n    render(<App />);\n\n"
        + "    expect(await screen.findByRole('heading', { name: '"
        + firstPlural
        + "' })).toBeInTheDocument();\n  });\n\n  it('has a menu entry per entity', () => {\n"
        + "    render(\n      <MemoryRouter initialEntries={['/nowhere']}>\n        <AppRoutes />\n"
        + "      </MemoryRouter>,\n    );\n\n    expect(screen.getByText('Page not"
        + " found.')).toBeInTheDocument();\n"
        + model.entities().stream()
            .map(
                e ->
                    "    expect(screen.getByRole('link', { name: '"
                        + DomainModel.words(e.plural())
                        + "' })).toBeInTheDocument();\n")
            .collect(Collectors.joining())
        + "  });\n});\n";
  }

  private static String cap(String s) {
    return Character.toUpperCase(s.charAt(0)) + s.substring(1);
  }

  // ── Fixed files ───────────────────────────────────────────────────────────

  private static final String CUSTOM =
      """
      import type { ReactElement } from 'react';

      /** A page beyond the CRUD ones; a label also puts it in the menu. */
      export interface CustomRoute {
        path: string;
        element: ReactElement;
        label?: string;
      }

      /** The app's own pages, routed after the CRUD ones. */
      export const customRoutes: CustomRoute[] = [];
      """;

  private static final String FORMAT =
      """
      /** The text of an error, for the user. */
      export function message(error: unknown): string {
        return error instanceof Error ? error.message : String(error);
      }

      /** A value for display: a dash when empty, Yes or No for a flag. */
      export function show(value: string | number | boolean | null | undefined): string {
        if (value === null || value === undefined || value === '') {
          return '—';
        }
        if (typeof value === 'boolean') {
          return value ? 'Yes' : 'No';
        }
        return String(value);
      }

      /** An enum value as words: IN_PROGRESS → In progress. */
      export function words(value: string): string {
        const text = value.replace(/_/g, ' ').toLowerCase();
        return text.charAt(0).toUpperCase() + text.slice(1);
      }

      /** The label of the row with this id among rows, a dash for none. */
      export function nameOf<T extends { id: number }>(
        rows: T[],
        id: number | null,
        label: (row: T) => string,
      ): string {
        if (id === null) {
          return '—';
        }
        const row = rows.find((r) => r.id === id);
        return row ? label(row) : `#${id}`;
      }
      """;

  private static final String FORMAT_TEST =
      """
      import { describe, expect, it } from 'vitest';
      import { message, nameOf, show, words } from './format';

      describe('format', () => {
        it('reads an error', () => {
          expect(message(new Error('Broken'))).toBe('Broken');
          expect(message('plain')).toBe('plain');
        });

        it('shows values', () => {
          expect(show(null)).toBe('—');
          expect(show('')).toBe('—');
          expect(show(true)).toBe('Yes');
          expect(show(false)).toBe('No');
          expect(show(3)).toBe('3');
        });

        it('turns enum values into words', () => {
          expect(words('IN_PROGRESS')).toBe('In progress');
        });

        it('names a row by id', () => {
          const rows = [{ id: 1, name: 'One' }];
          expect(nameOf(rows, 1, (r) => r.name)).toBe('One');
          expect(nameOf(rows, 2, (r) => r.name)).toBe('#2');
          expect(nameOf(rows, null, (r) => r.name)).toBe('—');
        });
      });
      """;

  private static final String CLIENT =
      """
      /** An error the API answered with: its status and message. */
      export class ApiError extends Error {
        readonly status: number;

        constructor(status: number, message: string) {
          super(message);
          this.name = 'ApiError';
          this.status = status;
        }
      }

      /** Calls the API at /api + path; throws ApiError with the server's message on failure. */
      export async function request<T>(path: string, init: RequestInit = {}): Promise<T> {
        const response = await fetch(`/api${path}`, {
          ...init,
          headers: { 'Content-Type': 'application/json', ...init.headers },
        });
        if (!response.ok) {
          let text = `Request failed (${response.status})`;
          try {
            const body = (await response.json()) as { message?: string };
            if (body.message) {
              text = body.message;
            }
          } catch {
            // Not JSON: keep the status text.
          }
          throw new ApiError(response.status, text);
        }
        if (response.status === 204) {
          return undefined as T;
        }
        return (await response.json()) as T;
      }

      /** A query string from the set values: { a: 1, b: undefined } → ?a=1. */
      export function query(params: Record<string, string | number | null | undefined>): string {
        const search = new URLSearchParams();
        Object.entries(params).forEach(([key, value]) => {
          if (value !== null && value !== undefined && value !== '') {
            search.set(key, String(value));
          }
        });
        const text = search.toString();
        return text ? `?${text}` : '';
      }
      """;

  private static final String CLIENT_TEST =
      """
      import { afterEach, describe, expect, it, vi } from 'vitest';
      import { ApiError, query, request } from './client';

      describe('client', () => {
        afterEach(() => {
          vi.unstubAllGlobals();
        });

        it('returns the JSON body', async () => {
          vi.stubGlobal('fetch', vi.fn(() => Promise.resolve(new Response('{"a":1}', { status: 200 }))));
          await expect(request('/x')).resolves.toEqual({ a: 1 });
        });

        it("throws the server's message", async () => {
          vi.stubGlobal(
            'fetch',
            vi.fn(() => Promise.resolve(new Response('{"status":409,"message":"Taken"}', { status: 409 }))),
          );
          await expect(request('/x')).rejects.toEqual(new ApiError(409, 'Taken'));
        });

        it('throws the status when the body is not JSON', async () => {
          vi.stubGlobal('fetch', vi.fn(() => Promise.resolve(new Response('oops', { status: 500 }))));
          await expect(request('/x')).rejects.toThrow('Request failed (500)');
        });

        it('builds a query string from the set values', () => {
          expect(query({ a: 1, b: undefined, c: null, d: '' })).toBe('?a=1');
          expect(query({})).toBe('');
        });
      });
      """;

  private static final String CSS =
      """
      :root {
        font-family: system-ui, -apple-system, 'Segoe UI', sans-serif;
        color: #1f2933;
        background: #f5f7fa;
        --accent: #2f6fde;
        --border: #d9dee5;
      }

      body {
        margin: 0;
      }

      .app {
        display: flex;
        min-height: 100vh;
      }

      .nav {
        display: flex;
        flex-direction: column;
        gap: 0.25rem;
        width: 13rem;
        padding: 1rem;
        background: #1f2933;
      }

      .nav a {
        color: #d9dee5;
        text-decoration: none;
        padding: 0.4rem 0.6rem;
        border-radius: 4px;
      }

      .nav a.active,
      .nav a:hover {
        background: #323f4b;
        color: #fff;
      }

      .brand {
        color: #fff;
        font-weight: 600;
        margin-bottom: 1rem;
      }

      .content {
        flex: 1;
        padding: 1.5rem 2rem;
        max-width: 70rem;
      }

      .page-header {
        display: flex;
        align-items: center;
        justify-content: space-between;
      }

      table {
        width: 100%;
        border-collapse: collapse;
        background: #fff;
      }

      th,
      td {
        text-align: left;
        padding: 0.5rem 0.75rem;
        border-bottom: 1px solid var(--border);
      }

      .actions {
        display: flex;
        gap: 0.75rem;
        justify-content: flex-end;
      }

      a {
        color: var(--accent);
      }

      button,
      .button {
        font: inherit;
        padding: 0.4rem 0.9rem;
        border: 1px solid var(--accent);
        border-radius: 4px;
        background: var(--accent);
        color: #fff;
        cursor: pointer;
        text-decoration: none;
      }

      .actions button {
        background: #fff;
        color: #c2410c;
        border-color: #c2410c;
      }

      .form {
        display: grid;
        gap: 1rem;
        max-width: 32rem;
      }

      .field {
        display: grid;
        gap: 0.3rem;
      }

      .field-check {
        display: flex;
        flex-direction: row-reverse;
        justify-content: flex-end;
        gap: 0.5rem;
      }

      input,
      select,
      textarea {
        font: inherit;
        padding: 0.4rem;
        border: 1px solid var(--border);
        border-radius: 4px;
      }

      .form-actions {
        display: flex;
        gap: 1rem;
        align-items: center;
      }

      .error {
        color: #b91c1c;
        background: #fef2f2;
        padding: 0.5rem 0.75rem;
        border-radius: 4px;
      }

      .details {
        display: grid;
        grid-template-columns: max-content 1fr;
        gap: 0.4rem 1.5rem;
      }

      .details dt {
        font-weight: 600;
      }
      """;
}

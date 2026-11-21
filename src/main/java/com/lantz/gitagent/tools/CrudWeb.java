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

  /** The file the coder rewrites to add dashboard cards. */
  static final String CUSTOM_DASHBOARD = "src/customDashboard.tsx";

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
    files.put("src/labels.test.ts", labelsTest(model));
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
    files.put(CUSTOM_DASHBOARD, CUSTOM_CARDS);
    files.put("src/icons.tsx", icons());
    files.put("src/icons.test.tsx", ICONS_TEST);
    files.put("src/pages/DashboardPage.tsx", dashboard(model, title));
    files.put("src/pages/DashboardPage.test.tsx", dashboardTest(model));
    files.put("src/App.tsx", app(model, title));
    files.put("src/App.test.tsx", appTest(model));
    files.put("src/index.css", CSS);
    return files;
  }

  /**
   * Whether the coder may rewrite a templated file: the custom routes and dashboard cards.
   *
   * @param path the file's path
   * @return whether it is the coder's to fill in
   */
  static boolean rewritable(String path) {
    return CUSTOM_ROUTES.equals(path) || CUSTOM_DASHBOARD.equals(path);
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
        + " words(ENUM_VALUE), matches(row, filter)), src/api/client.ts (request<T>(path, init) on"
        + " /api, throwing"
        + " ApiError with the server's message; query(params)), and for each of "
        + names
        + ": src/api/<plural>.ts (list<Plural>(filter by <ref>Id), get<Entity>(id),"
        + " create<Entity>(input), update<Entity>(id, input), delete<Entity>(id)), and"
        + " src/pages/<Entity>ListPage.tsx, <Entity>FormPage.tsx and, for an entity others refer"
        + " to, <Entity>DetailPage.tsx; src/pages/DashboardPage.tsx at / (a count per entity,"
        + " the latest rows, then the app's own cards); src/icons.tsx (<Icon name=\"...\" />,"
        + " names: "
        + String.join(", ", DomainModel.ICONS)
        + "); src/App.tsx routes /<plural>, /<plural>/new, /<plural>/:id/edit and"
        + " /<plural>/:id, with a sidebar; src/index.css styles .card, .card-header, .muted,"
        + " .subtitle, .badge (plus .ok, .warn, .danger for a state such as due soon or"
        + " overdue), tables, forms, .page-header, .button, .error and .details. The"
        + " entities:\n"
        + model.summary()
        + "Beyond those, write only the pages the description names, and add no page the"
        + " description doesn't name: each is a new page in src/pages/ named for what the"
        + " description calls it, using the API modules above, with its test (mock the API"
        + " module with vi.mock and render the page in a MemoryRouter), plus a rewrite of "
        + CUSTOM_ROUTES
        + ", which lists them: `export const customRoutes: CustomRoute[] = [{ path:"
        + " '/<path>', label: '<Label>', icon: '<icon>', element: <<Name>Page /> }]` (label puts"
        + " it in the menu; leave it out for a page reached by a link). Each such page also gets a"
        + " short card on the dashboard: a <Name>Card component in src/components/ (the first"
        + " few rows, using the same API module) with its test, plus a rewrite of "
        + CUSTOM_DASHBOARD
        + ": `export const dashboardCards: DashboardCard[] = [{ key: '<key>', title: '<Title>',"
        + " link: '/<path>', element: <<Name>Card /> }]`. An API call the CRUD modules don't"
        + " have goes in a new module in src/api/ that calls request() from './client'.";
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
      List<String> helpers = new ArrayList<>(List.of("matches", "message"));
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
      state.append("  const [filter, setFilter] = useState('');\n");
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
      String fallback = e.fallbackLabel();
      if (label == null && (fallback == null || !columns.contains(e.field(fallback)))) {
        // A long text isn't a column of its own, so its cut form names the row here.
        head.append("              <th>")
            .append(fallback == null ? "#" : DomainModel.words(fallback))
            .append("</th>\n");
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
        } else if (f.name().equals(fallback)) {
          // git-agent#10: the long text or date that names the row links to it.
          value = link(detail, "{" + var + "Label(row)}");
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
          value =
              "{row."
                  + f.name()
                  + " ? <span className=\"badge\">{words(row."
                  + f.name()
                  + ")}</span> : '—'}";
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
          + "  const shown = (rows ?? []).filter((row) => matches(row, filter));\n\n"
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
          + " yet.</p>}\n      {rows !== null && rows.length > 0 && (\n"
          + "        <div className=\"card table-card\">\n          <input\n"
          + "            className=\"filter\"\n            type=\"search\"\n"
          + "            aria-label=\"Filter "
          + pluralWords.toLowerCase(Locale.ROOT)
          + "\"\n            placeholder=\"Filter…\"\n            value={filter}\n"
          + "            onChange={(e) => setFilter(e.target.value)}\n          />\n"
          + "          {shown.length === 0 ? (\n            <p className=\"muted\">No "
          + pluralWords.toLowerCase(Locale.ROOT)
          + " match.</p>\n          ) : (\n        <table>\n"
          + "          <thead>\n            <tr>\n"
          + head
          + "              <th aria-label=\"Actions\" />\n            </tr>\n          </thead>\n"
          + "          <tbody>\n            {shown.map((row) => (\n              <tr key={row.id}>\n"
          + cells
          + "                <td className=\"actions\">\n                  <Link to={`"
          + path
          + "/${row.id}/edit`}>Edit</Link>\n                  <button type=\"button\""
          + " onClick={() => remove(row)}>\n                    Delete\n                  </button>\n"
          + "                </td>\n              </tr>\n            ))}\n          </tbody>\n"
          + "        </table>\n          )}\n        </div>\n      )}\n    </section>\n  );\n}\n";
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
          + "/1/edit');\n  });\n\n  it('filters the rows', async () => {\n    renderPage();\n\n"
          + "    fireEvent.change(await screen.findByLabelText('Filter "
          + pluralWords.toLowerCase(Locale.ROOT)
          + "'), {\n      target: { value: 'no such thing' },\n    });\n\n"
          + "    expect(screen.getByText('No "
          + pluralWords.toLowerCase(Locale.ROOT)
          + " match.')).toBeInTheDocument();\n  });\n\n  it('says when there are none', async () => {\n"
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
          + "      <Link className=\"back\" to=\""
          + path
          + "\">\n        ‹ "
          + pluralWords
          + "\n      </Link>\n      <h1>{editing ? 'Edit "
          + words
          + "' : 'New "
          + words
          + "'}</h1>\n"
          + (e.purpose().isEmpty()
              ? ""
              : "      <p className=\"subtitle\">" + e.purpose() + "</p>\n")
          + "      {error && (\n        <p role=\"alert\" className=\"error\">\n"
          + "          {error}\n        </p>\n      )}\n      <form className=\"form card\""
          + " onSubmit={submit}>\n"
          + inputs
          + "        <div className=\"form-actions\">\n          <button type=\"submit\">"
          + "{editing ? 'Save changes' : 'Create "
          + words
          + "'}</button>\n          <Link className=\"button secondary\" to=\""
          + path
          + "\">\n            Cancel\n          </Link>\n        </div>\n      </form>\n"
          + "    </section>\n  );\n}\n";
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
                "<textarea id=\""
                    + id
                    + "\" value={form."
                    + key
                    + "} "
                    + onChange
                    + placeholder(f, " ", "")
                    + req
                    + " />";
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
                    + placeholder(f, "            ", "\n")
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
          + "\n"
          + hint(f)
          + "        </div>\n";
    }

    // A placeholder attribute with the field's example, between lead and tail; empty without one.
    private String placeholder(Field f, String lead, String tail) {
      return f.example().isEmpty() ? "" : lead + "placeholder=\"" + f.example() + "\"" + tail;
    }

    // The rules a field's input must follow, under it.
    private String hint(Field f) {
      List<String> rules = new ArrayList<>();
      if (f.unique()) {
        rules.add("Must be unique across all " + pluralWords.toLowerCase(Locale.ROOT) + ".");
      }
      if (f.positive()) {
        rules.add("Must be above zero.");
      }
      if (f.notPast()) {
        rules.add("Can't be in the past.");
      }
      return rules.isEmpty()
          ? ""
          : "          <small className=\"hint\">" + String.join(" ", rules) + "</small>\n";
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
              ? "    await screen.findByRole('button', { name: 'Save changes' });\n"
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
          + "  );\n}\n\nfunction submit() {\n  fireEvent.submit(document.querySelector('form')!);\n"
          + "}\n\ndescribe('"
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
          + "/new');\n\n    expect(screen.getByRole('button', { name: 'Create "
          + words
          + "' })).toBeInTheDocument();\n"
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
            .append("      <article className=\"card\">\n        <h2>")
            .append(heading)
            .append("</h2>\n        {")
            .append(stateName)
            .append(
                ".length === 0 ? (\n          <p className=\"muted\">None yet.</p>\n        ) : (\n"
                    + "          <ul className=\"recent\">\n            {")
            .append(stateName)
            .append(
                ".map((item) => (\n              <li key={item.id}>\n                <Link to={`")
            .append(target)
            .append("`}>{")
            .append(DomainModel.camel(child))
            .append(
                "Label(item)}</Link>\n              </li>\n            ))}\n          </ul>\n"
                    + "        )}\n      </article>\n");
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
          + "      <Link className=\"back\" to=\""
          + path
          + "\">\n        ‹ "
          + pluralWords
          + "\n      </Link>\n"
          + "      <header className=\"page-header\">\n        <h1>{"
          + var
          + "Label(row)}</h1>\n        <Link className=\"button\" to={`"
          + path
          + "/${row.id}/edit`}>\n          Edit\n        </Link>\n      </header>\n"
          + (details.isEmpty()
              ? ""
              : "      <dl className=\"details card\">\n" + details + "      </dl>\n")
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

  // Each label rule (a name field, a required one, an optional one falling back to #id) and each
  // enum's values: in the workspace core these have no page tests around them (git-agent#5).
  private static String labelsTest(DomainModel model) {
    java.util.Set<String> labelImports = new java.util.TreeSet<>();
    java.util.Set<String> sampleImports = new java.util.TreeSet<>();
    StringBuilder checks = new StringBuilder();
    for (Entity e : model.entities()) {
      String var = DomainModel.camel(e.name());
      String fn = var + "Label";
      labelImports.add(fn);
      sampleImports.add("sample" + e.name());
      String row = "sample" + e.name() + "(1)";
      String label = e.label();
      String fallback = e.fallbackLabel();
      if (label == null && fallback == null) {
        checks.append("    expect(").append(fn).append("(").append(row).append(")).toBe('#1');\n");
      } else if (label == null) {
        // git-agent#10: the long text (cut to fit) or the date names the row.
        String sample = "sample" + e.name();
        checks
            .append("    expect(")
            .append(fn)
            .append("(")
            .append(row)
            .append(")).toBe('")
            .append(labelText(model, e, 1))
            .append("');\n");
        if (e.field(fallback).type() == Type.TEXT) {
          checks
              .append("    expect(")
              .append(fn)
              .append("({ ...")
              .append(sample)
              .append("(3), ")
              .append(fallback)
              .append(": 'x'.repeat(80) })).toBe('x'.repeat(59) + '…');\n");
        }
        if (!e.field(fallback).required()) {
          checks
              .append("    expect(")
              .append(fn)
              .append("({ ...")
              .append(sample)
              .append("(2), ")
              .append(fallback)
              .append(": null })).toBe('#2');\n");
        }
      } else {
        checks
            .append("    expect(")
            .append(fn)
            .append("(")
            .append(row)
            .append(")).toBe(")
            .append(row)
            .append(".")
            .append(label)
            .append(");\n");
        if (!e.field(label).required()) {
          checks
              .append("    expect(")
              .append(fn)
              .append("({ ...sample")
              .append(e.name())
              .append("(2), ")
              .append(label)
              .append(": null })).toBe('#2');\n");
        }
      }
    }
    StringBuilder enums = new StringBuilder();
    java.util.Set<String> valueImports = new java.util.TreeSet<>();
    for (DomainModel.EnumType en : model.enums()) {
      valueImports.add(enumConst(en.name()));
      enums
          .append("    expect(")
          .append(enumConst(en.name()))
          .append(").toEqual([")
          .append(en.values().stream().map(v -> "'" + v + "'").collect(Collectors.joining(", ")))
          .append("]);\n");
    }
    StringBuilder sb =
        new StringBuilder("import { describe, expect, it } from 'vitest';\n")
            .append("import { ")
            .append(String.join(", ", labelImports))
            .append(" } from './labels';\n")
            .append("import { ")
            .append(String.join(", ", sampleImports))
            .append(" } from './test/samples';\n");
    if (!valueImports.isEmpty()) {
      sb.append("import { ").append(String.join(", ", valueImports)).append(" } from './types';\n");
    }
    sb.append("\ndescribe('labels', () => {\n  it('names each row', () => {\n")
        .append(checks)
        .append("  });\n");
    if (!valueImports.isEmpty()) {
      sb.append("\n  it(\"lists each enum's values\", () => {\n").append(enums).append("  });\n");
    }
    return sb.append("});\n").toString();
  }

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
    boolean cuts =
        model.entities().stream()
            .anyMatch(
                e -> e.fallbackLabel() != null && e.field(e.fallbackLabel()).type() == Type.TEXT);
    if (cuts) {
      sb.append(
          "\n/** A long text cut to fit a list or a menu. */\nfunction cut(text: string): string {\n"
              + "  return text.length > 60 ? text.slice(0, 59) + '…' : text;\n}\n");
    }
    for (Entity e : model.entities()) {
      String label = e.label();
      String fallback = e.fallbackLabel();
      sb.append("\n/** What names a ")
          .append(DomainModel.words(DomainModel.camel(e.name())).toLowerCase(Locale.ROOT))
          .append(" in lists and menus. */\nexport function ")
          .append(DomainModel.camel(e.name()))
          .append("Label(row: ")
          .append(e.name())
          .append("): string {\n  return ")
          .append(
              label == null
                  ? fallbackLabel(e, fallback)
                  : e.field(label).required()
                      ? "row." + label
                      : "row." + label + " ?? `#${row.id}`")
          .append(";\n}\n");
    }
    return sb.toString();
  }

  // A row's name from its long text or date field (git-agent#10), else its id.
  private static String fallbackLabel(Entity e, String fallback) {
    if (fallback == null) {
      return "`#${row.id}`";
    }
    Field f = e.field(fallback);
    String value =
        switch (f.type()) {
          case TEXT -> "cut(row." + fallback + ")";
          case DATETIME -> "row." + fallback + ".slice(0, 16).replace('T', ' ')";
          default -> "row." + fallback;
        };
    return f.required() ? value : "row." + fallback + " ? " + value + " : `#${row.id}`";
  }

  // What a sample row's label shows, as the tests look for it.
  static String labelText(DomainModel model, Entity e, int n) {
    String label = e.label();
    if (label != null) {
      return sampleString(e, e.field(label), n);
    }
    String fallback = e.fallbackLabel();
    if (fallback == null) {
      return "#" + n;
    }
    Field f = e.field(fallback);
    return switch (f.type()) {
      case TEXT -> sampleString(e, f, n);
      case DATETIME -> "2030-01-0" + n + " 09:00";
      default -> "2030-01-0" + n;
    };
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
        "import { BrowserRouter, NavLink, Route, Routes } from 'react-router-dom';\n";
    StringBuilder imports = new StringBuilder(firstImport);
    imports.append("import { customRoutes } from './customRoutes';\n");
    imports.append("import { Icon } from './icons';\n");
    imports.append("import { DashboardPage } from './pages/DashboardPage';\n");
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
          .append("          <NavLink to=\"")
          .append(path)
          .append("\">\n            <Icon name=\"")
          .append(e.icon())
          .append("\" />\n            ")
          .append(DomainModel.words(e.plural()))
          .append("\n          </NavLink>\n");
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
    String name = jsxText(title);
    String mark = name.isBlank() ? "A" : name.strip().substring(0, 1).toUpperCase(Locale.ROOT);
    return imports
        + "\n/** The sidebar and every page, inside whatever router the caller gives. */\n"
        + "export function AppRoutes() {\n  return (\n    <div className=\"app\">\n"
        + "      <aside className=\"sidebar\">\n        <div className=\"brand\">\n"
        + "          <span className=\"brand-mark\">"
        + mark
        + "</span>\n          <span className=\"brand-name\">"
        + name
        + "</span>\n        </div>\n        <nav className=\"nav\">\n"
        + "          <NavLink to=\"/\" end>\n            <Icon name=\"dashboard\" />\n"
        + "            Dashboard\n          </NavLink>\n"
        + links
        + "          {customRoutes\n            .filter((route) => route.label)\n"
        + "            .map((route) => (\n              <NavLink key={route.path}"
        + " to={route.path}>\n                <Icon name={route.icon ?? 'list'} />\n"
        + "                {route.label}\n              </NavLink>\n            ))}\n"
        + "        </nav>\n      </aside>\n"
        + "      <main className=\"content\">\n        <Routes>\n          <Route path=\"/\""
        + " element={<DashboardPage />} />\n"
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
    return "import { render, screen } from '@testing-library/react';\n"
        + "import { MemoryRouter } from 'react-router-dom';\nimport { afterEach, beforeEach,"
        + " describe, expect, it, vi } from 'vitest';\nimport { App, AppRoutes } from './App';\n"
        + "import { dashboardCards } from './customDashboard';\n"
        + imports
        + "\n"
        + mocks
        + "\n// The app's own dashboard cards have their own tests; these set them aside.\n"
        + "const ownCards = [...dashboardCards];\n\ndescribe('App', () => {\n  beforeEach(() =>"
        + " {\n    dashboardCards.splice(0);\n"
        + ready
        + "  });\n\n  afterEach(() => {\n    dashboardCards.splice(0, dashboardCards.length,"
        + " ...ownCards);\n  });\n\n  it('opens on the dashboard', async () => {\n    render(<App />);\n\n"
        + "    expect(await screen.findByRole('heading', { name: 'Dashboard' }))"
        + ".toBeInTheDocument();\n  });\n\n  it('has a menu entry per entity', () => {\n"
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

  // ── Icons and dashboard ───────────────────────────────────────────────────

  // Simple strokes on a 24-unit grid, one per DomainModel.ICONS name.
  private static final Map<String, String> ICON_PATHS =
      Map.ofEntries(
          Map.entry("dashboard", "M3 3h7v7H3zM14 3h7v7h-7zM3 14h7v7H3zM14 14h7v7h-7z"),
          Map.entry("list", "M8 6h13M8 12h13M8 18h13M3.5 6h.5M3.5 12h.5M3.5 18h.5"),
          Map.entry("person", "M8 8a4 4 0 1 0 8 0a4 4 0 1 0 -8 0M4 21a8 8 0 0 1 16 0"),
          Map.entry(
              "people",
              "M5 8a4 4 0 1 0 8 0a4 4 0 1 0 -8 0M2 21a7 7 0 0 1 14 0M16 4a4 4 0 0 1 0 8M18 14a6 6 0 0 1 4 7"),
          Map.entry(
              "pet",
              "M4.2 10a1.8 1.8 0 1 0 3.6 0a1.8 1.8 0 1 0 -3.6 0M8.2 6a1.8 1.8 0 1 0 3.6 0a1.8 1.8 0 1 0 -3.6 0M12.2 6a1.8 1.8 0 1 0 3.6 0a1.8 1.8 0 1 0 -3.6 0M16.2 10a1.8 1.8 0 1 0 3.6 0a1.8 1.8 0 1 0 -3.6 0M8 17c0-3 2-5 4-5s4 2 4 5-2 3-4 3-4 0-4-3z"),
          Map.entry("calendar", "M4 6h16v15H4zM4 10h16M8 3v4M16 3v4"),
          Map.entry("clock", "M3 12a9 9 0 1 0 18 0a9 9 0 1 0 -18 0M12 7v5l3 2"),
          Map.entry("syringe", "M14 4l6 6M17 7l-9 9H4v-4l9-9M9 10l5 5M4 20l2-2"),
          Map.entry(
              "heart", "M12 20s-8-5-8-11a4.5 4.5 0 0 1 8-2.5A4.5 4.5 0 0 1 20 9c0 6-8 11-8 11z"),
          Map.entry("money", "M3 6h18v12H3zM9 12a3 3 0 1 0 6 0a3 3 0 1 0 -6 0"),
          Map.entry("receipt", "M6 3h12v18l-3-2-3 2-3-2-3 2zM9 8h6M9 12h6"),
          Map.entry("box", "M3 7l9-4 9 4v10l-9 4-9-4zM3 7l9 4 9-4M12 11v10"),
          Map.entry(
              "cart",
              "M3 4h2l2.5 11h11L21 7H6.5M7.5 20a1.5 1.5 0 1 0 3 0a1.5 1.5 0 1 0 -3 0M15.5 20a1.5 1.5 0 1 0 3 0a1.5 1.5 0 1 0 -3 0"),
          Map.entry(
              "book",
              "M4 4h6a2 2 0 0 1 2 2v14a2 2 0 0 0-2-2H4zM20 4h-6a2 2 0 0 0-2 2v14a2 2 0 0 1 2-2h6z"),
          Map.entry("ticket", "M3 7h18v3a2 2 0 0 0 0 4v3H3v-3a2 2 0 0 0 0-4zM14 7v10"),
          Map.entry("building", "M5 21V3h10v18M15 9h4v12M3 21h18M8 7h4M8 11h4M8 15h4"),
          Map.entry("home", "M3 11l9-7 9 7M5 9v12h14V9M10 21v-6h4v6"),
          Map.entry("briefcase", "M3 7h18v13H3zM8 7V4h8v3M3 12h18"),
          Map.entry("tag", "M3 3h8l10 10-8 8L3 11zM7 7h.5"),
          Map.entry("clipboard", "M8 3h8v3H8zM6 4H5v17h14V4h-1M8 11h8M8 15h6"),
          Map.entry("chart", "M4 4v16h16M8 16v-5M12 16V8M16 16v-3"),
          Map.entry(
              "star", "M12 3l2.8 5.7 6.2.9-4.5 4.4 1 6.2L12 17.3 6.5 20.2l1-6.2L3 9.6l6.2-.9z"),
          Map.entry("bell", "M6 16v-5a6 6 0 0 1 12 0v5l2 2H4zM10 20a2 2 0 0 0 4 0"));

  private static String icons() {
    StringBuilder names = new StringBuilder();
    StringBuilder paths = new StringBuilder();
    for (String icon : DomainModel.ICONS) {
      names.append(names.isEmpty() ? "" : " | ").append('\'').append(icon).append('\'');
      paths.append("  ").append(icon).append(": '").append(ICON_PATHS.get(icon)).append("',\n");
    }
    return "/** The icons the app draws: simple strokes in the text colour. */\nexport type IconName"
        + " = "
        + names
        + ";\n\nconst PATHS: Record<IconName, string> = {\n"
        + paths
        + "};\n\n/** Every icon's name. */\nexport const ICON_NAMES = Object.keys(PATHS) as"
        + " IconName[];\n\n/** One icon, hidden from screen readers: its link or button has the"
        + " words. */\nexport function Icon({ name }: { name: IconName }) {\n  return (\n    <svg\n"
        + "      className=\"icon\"\n      viewBox=\"0 0 24 24\"\n      width=\"20\"\n"
        + "      height=\"20\"\n      fill=\"none\"\n      stroke=\"currentColor\"\n"
        + "      strokeWidth=\"1.8\"\n      strokeLinecap=\"round\"\n"
        + "      strokeLinejoin=\"round\"\n      aria-hidden=\"true\"\n    >\n"
        + "      <path d={PATHS[name]} />\n    </svg>\n  );\n}\n";
  }

  // The entity the dashboard lists the latest of: the last one with a date, else the last one.
  private static Entity recentEntity(DomainModel model) {
    List<Entity> all = model.entities();
    for (int i = all.size() - 1; i >= 0; i--) {
      if (dateField(all.get(i)) != null) {
        return all.get(i);
      }
    }
    return all.get(all.size() - 1);
  }

  private static Field dateField(Entity e) {
    return e.fields().stream()
        .filter(f -> f.type() == Type.DATE || f.type() == Type.DATETIME)
        .findFirst()
        .orElse(null);
  }

  private static String dashboard(DomainModel model, String title) {
    Entity recent = recentEntity(model);
    Field date = dateField(recent);
    String recentVar = DomainModel.camel(recent.name());
    String recentPlural = recent.plural();
    String recentPath = "/" + DomainModel.kebab(recentPlural);
    String recentWords = DomainModel.words(recentPlural).toLowerCase(Locale.ROOT);
    boolean recentDetail = !model.children(recent.name()).isEmpty();
    StringBuilder imports = new StringBuilder("import { useEffect, useState } from 'react';\n");
    imports.append("import { Link } from 'react-router-dom';\n");
    StringBuilder counts = new StringBuilder();
    StringBuilder calls = new StringBuilder();
    StringBuilder results = new StringBuilder();
    StringBuilder setCounts = new StringBuilder();
    StringBuilder stats = new StringBuilder();
    for (Entity e : model.entities()) {
      String plural = e.plural();
      imports
          .append("import { list")
          .append(cap(plural))
          .append(" } from '../api/")
          .append(plural)
          .append("';\n");
      counts.append("  ").append(plural).append(": number;\n");
      calls.append(calls.isEmpty() ? "" : ", ").append("list").append(cap(plural)).append("()");
      results.append(results.isEmpty() ? "" : ", ").append(plural);
      setCounts
          .append(setCounts.isEmpty() ? "" : ", ")
          .append(plural)
          .append(": ")
          .append(plural)
          .append(".length");
      stats
          .append("        <Link className=\"stat card\" to=\"/")
          .append(DomainModel.kebab(plural))
          .append("\">\n          <span className=\"stat-label\">")
          .append(DomainModel.words(plural))
          .append("</span>\n          <span className=\"stat-value\">{counts ? counts.")
          .append(plural)
          .append(" : '…'}</span>\n          <span className=\"stat-note\">View all</span>\n")
          .append("        </Link>\n");
    }
    imports.append("import { dashboardCards } from '../customDashboard';\n");
    imports.append(
        date == null
            ? "import { message } from '../format';\n"
            : "import { message, show } from '../format';\n");
    imports.append("import { ").append(recentVar).append("Label } from '../labels';\n");
    imports.append("import type { ").append(recent.name()).append(" } from '../types';\n");
    String sort =
        date == null
            ? ".sort((a, b) => b.id - a.id)"
            : ".sort((a, b) => (b."
                + date.name()
                + " ?? '').localeCompare(a."
                + date.name()
                + " ?? ''))";
    String rowLink = recentPath + "/${row.id}" + (recentDetail ? "" : "/edit");
    String when =
        date == null
            ? ""
            : "\n                <span className=\"muted\">{show(row." + date.name() + ")}</span>";
    return imports
        + "\ninterface Counts {\n"
        + counts
        + "}\n\n/** The home page: how many of each there are, the app's own cards and the latest "
        + recentWords
        + ". */\nexport function DashboardPage() {\n"
        + "  const [counts, setCounts] = useState<Counts | null>(null);\n"
        + "  const [recent, setRecent] = useState<"
        + recent.name()
        + "[]>([]);\n  const [error, setError] = useState<string | null>(null);\n\n"
        + "  useEffect(() => {\n    Promise.all(["
        + calls
        + "])\n      .then((["
        + results
        + "]) => {\n        setCounts({ "
        + setCounts
        + " });\n        setRecent([..."
        + recentPlural
        + "]"
        + sort
        + ".slice(0, 5));\n      })\n      .catch((e: unknown) => setError(message(e)));\n"
        + "  }, []);\n\n  return (\n    <section>\n      <p className=\"eyebrow\">"
        + jsxText(title)
        + "</p>\n      <h1>Dashboard</h1>\n      <p className=\"subtitle\">Everything at a"
        + " glance.</p>\n      {error && (\n        <p role=\"alert\" className=\"error\">\n"
        + "          {error}\n        </p>\n      )}\n      <div className=\"stats\">\n"
        + stats
        + "      </div>\n      {dashboardCards.length > 0 && (\n        <div className=\"cards\">\n"
        + "          {dashboardCards.map((card) => (\n            <article key={card.key}"
        + " className=\"card\">\n              <header className=\"card-header\">\n"
        + "                <h2>{card.title}</h2>\n                {card.link && <Link"
        + " to={card.link}>View all →</Link>}\n              </header>\n"
        + "              {card.element}\n            </article>\n          ))}\n"
        + "        </div>\n      )}\n      <article className=\"card\">\n"
        + "        <header className=\"card-header\">\n          <h2>Recent "
        + recentWords
        + "</h2>\n          <Link to=\""
        + recentPath
        + "\">All</Link>\n        </header>\n        {recent.length === 0 ? (\n"
        + "          <p className=\"muted\">No "
        + recentWords
        + " yet.</p>\n        ) : (\n          <ul className=\"recent\">\n"
        + "            {recent.map((row) => (\n              <li key={row.id}>\n"
        + "                <Link to={`"
        + rowLink
        + "`}>{"
        + recentVar
        + "Label(row)}</Link>"
        + when
        + "\n              </li>\n            ))}\n          </ul>\n        )}\n"
        + "      </article>\n    </section>\n  );\n}\n";
  }

  private static String dashboardTest(DomainModel model) {
    Entity recent = recentEntity(model);
    Entity first = model.entities().get(0);
    StringBuilder imports = new StringBuilder();
    StringBuilder mocks = new StringBuilder();
    StringBuilder ready = new StringBuilder();
    List<String> samples = new ArrayList<>();
    for (Entity e : model.entities()) {
      String plural = e.plural();
      imports
          .append("import { list")
          .append(cap(plural))
          .append(" } from '../api/")
          .append(plural)
          .append("';\n");
      mocks.append("vi.mock('../api/").append(plural).append("');\n");
      String rows =
          e.equals(first)
              ? "[sample" + e.name() + "(1), sample" + e.name() + "(2)]"
              : "[sample" + e.name() + "(1)]";
      ready
          .append("    vi.mocked(list")
          .append(cap(plural))
          .append(").mockResolvedValue(")
          .append(rows)
          .append(");\n");
      samples.add("sample" + e.name());
    }
    String recentWords = DomainModel.words(recent.plural()).toLowerCase(Locale.ROOT);
    return "import { render, screen } from '@testing-library/react';\n"
        + "import { MemoryRouter } from 'react-router-dom';\nimport { afterEach, beforeEach,"
        + " describe, expect, it, vi } from 'vitest';\n"
        + imports
        + "import { dashboardCards } from '../customDashboard';\nimport { "
        + String.join(", ", samples.stream().sorted().toList())
        + " } from '../test/samples';\nimport { DashboardPage } from './DashboardPage';\n\n"
        + mocks
        + "\nfunction renderPage() {\n  render(\n    <MemoryRouter>\n      <DashboardPage />\n"
        + "    </MemoryRouter>,\n  );\n}\n\n// The app's own cards have their own tests; these set"
        + " them aside.\nconst ownCards = [...dashboardCards];\n\ndescribe('DashboardPage', () =>"
        + " {\n  beforeEach(() => {\n    vi.resetAllMocks();\n    dashboardCards.splice(0);\n"
        + ready
        + "  });\n\n  afterEach(() => {\n    dashboardCards.splice(0, dashboardCards.length,"
        + " ...ownCards);\n  });\n\n  it('counts each kind and lists the latest', async () => {\n"
        + "    renderPage();\n\n    expect(await screen.findByText('2')).toBeInTheDocument();\n"
        + "    expect(screen.getByRole('link', { name: /^"
        + DomainModel.words(first.plural())
        + "/ })).toHaveAttribute('href', '/"
        + DomainModel.kebab(first.plural())
        + "');\n    expect((await screen.findAllByText('"
        + labelText(model, recent, 1)
        + "')).length).toBeGreaterThan(0);\n  });\n\n  it('says when there are none yet',"
        + " async () => {\n    vi.mocked(list"
        + cap(recent.plural())
        + ").mockResolvedValue([]);\n    renderPage();\n\n    expect(await screen.findByText('No "
        + recentWords
        + " yet.')).toBeInTheDocument();\n  });\n\n  it('shows why loading failed', async ()"
        + " => {\n    vi.mocked(list"
        + cap(first.plural())
        + ").mockRejectedValue(new Error('Server down'));\n    renderPage();\n\n    expect(await"
        + " screen.findByRole('alert')).toHaveTextContent('Server down');\n  });\n\n"
        + "  it(\"shows the app's own cards\", async () => {\n    dashboardCards.push({ key:"
        + " 'test-card', title: 'Extra', link: '/extra', element: <p>Extra card</p> });\n"
        + "    renderPage();\n\n    expect(await screen.findByText('Extra"
        + " card')).toBeInTheDocument();\n    expect(screen.getByRole('link', { name: 'View all"
        + " →' })).toHaveAttribute('href', '/extra');\n  });\n});\n";
  }

  // Text for JSX: no braces or angle brackets.
  private static String jsxText(String text) {
    return text.replaceAll("[<>{}]", "");
  }

  private static String cap(String s) {
    return Character.toUpperCase(s.charAt(0)) + s.substring(1);
  }

  // ── Fixed files ───────────────────────────────────────────────────────────

  private static final String CUSTOM =
      """
      import type { ReactElement } from 'react';
      import type { IconName } from './icons';

      /** A page beyond the CRUD ones; a label also puts it in the menu, with its icon. */
      export interface CustomRoute {
        path: string;
        element: ReactElement;
        label?: string;
        icon?: IconName;
      }

      /** The app's own pages, routed after the CRUD ones. */
      export const customRoutes: CustomRoute[] = [];
      """;

  private static final String CUSTOM_CARDS =
      """
      import type { ReactElement } from 'react';

      /** A card the app adds to the dashboard, after the counts; link goes to its full page. */
      export interface DashboardCard {
        key: string;
        title: string;
        element: ReactElement;
        link?: string;
      }

      /** The app's own dashboard cards. */
      export const dashboardCards: DashboardCard[] = [];
      """;

  private static final String ICONS_TEST =
      """
      import { render } from '@testing-library/react';
      import { describe, expect, it } from 'vitest';
      import { ICON_NAMES, Icon } from './icons';

      describe('Icon', () => {
        it('draws every icon', () => {
          for (const name of ICON_NAMES) {
            const { container, unmount } = render(<Icon name={name} />);
            expect(container.querySelector('path')?.getAttribute('d')).toBeTruthy();
            unmount();
          }
        });
      });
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

      /** Whether any of a row's values contains the filter text, ignoring case. */
      export function matches(row: object, filter: string): boolean {
        const text = filter.trim().toLowerCase();
        return (
          text === '' ||
          Object.values(row).some((value) => String(value ?? '').toLowerCase().includes(text))
        );
      }
      """;

  private static final String FORMAT_TEST =
      """
      import { describe, expect, it } from 'vitest';
      import { matches, message, nameOf, show, words } from './format';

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

        it('matches a filter in any value', () => {
          const row = { id: 7, name: 'Biscuit', note: null };
          expect(matches(row, '')).toBe(true);
          expect(matches(row, ' bisc ')).toBe(true);
          expect(matches(row, '7')).toBe(true);
          expect(matches(row, 'luna')).toBe(false);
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

      let apiBase = '/api';

      /** Where the API is: '/api' behind the web dev server's proxy, a full URL on a phone. */
      export function setApiBase(base: string): void {
        apiBase = base.replace(/\\/+$/, '');
      }

      /** Calls the API at its base + path; throws ApiError with the server's message on failure. */
      export async function request<T>(path: string, init: RequestInit = {}): Promise<T> {
        const response = await fetch(`${apiBase}${path}`, {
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
      import { ApiError, query, request, setApiBase } from './client';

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

        it('calls the base set for a phone, then /api again', async () => {
          const fetch = vi.fn((_url: string) => Promise.resolve(new Response('{}', { status: 200 })));
          vi.stubGlobal('fetch', fetch);
          setApiBase('http://localhost:8180/api/');
          await request('/x');
          setApiBase('/api');
          await request('/y');
          expect(fetch.mock.calls.map((c) => c[0])).toEqual(['http://localhost:8180/api/x', '/api/y']);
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
        font-family: Inter, system-ui, -apple-system, 'Segoe UI', sans-serif;
        color: #1e293b;
        background: #f6f8fa;
        --accent: #0f8b7d;
        --accent-soft: #e6f4f2;
        --border: #e2e8f0;
        --muted: #64748b;
        --card: #fff;
      }

      body {
        margin: 0;
      }

      .app {
        display: flex;
        min-height: 100vh;
      }

      .sidebar {
        width: 15rem;
        padding: 1.25rem 1rem;
        background: var(--card);
        border-right: 1px solid var(--border);
      }

      .brand {
        display: flex;
        align-items: center;
        gap: 0.6rem;
        margin-bottom: 1.5rem;
        font-weight: 700;
        font-size: 1.15rem;
      }

      .brand-mark {
        display: grid;
        place-items: center;
        width: 2.2rem;
        height: 2.2rem;
        border-radius: 0.6rem;
        background: var(--accent);
        color: #fff;
      }

      .nav {
        display: flex;
        flex-direction: column;
        gap: 0.2rem;
      }

      .nav a {
        display: flex;
        align-items: center;
        gap: 0.7rem;
        padding: 0.55rem 0.7rem;
        border-radius: 0.5rem;
        color: #334155;
        text-decoration: none;
      }

      .nav a:hover {
        background: #f1f5f9;
      }

      .nav a.active {
        background: var(--accent-soft);
        color: var(--accent);
        font-weight: 600;
      }

      .icon {
        flex: none;
      }

      .content {
        flex: 1;
        padding: 2rem 2.5rem;
        max-width: 72rem;
      }

      h1 {
        margin: 0.2rem 0 0.4rem;
        font-size: 2rem;
        letter-spacing: -0.02em;
      }

      h2 {
        margin: 0;
        font-size: 1.1rem;
      }

      .eyebrow {
        margin: 0;
        color: var(--accent);
        font-size: 0.8rem;
        font-weight: 700;
        letter-spacing: 0.08em;
        text-transform: uppercase;
      }

      .subtitle,
      .muted {
        color: var(--muted);
      }

      .subtitle {
        margin: 0 0 1.5rem;
      }

      .card {
        background: var(--card);
        border: 1px solid var(--border);
        border-radius: 0.9rem;
        padding: 1.25rem;
        margin-bottom: 1.25rem;
      }

      .card-header {
        display: flex;
        align-items: center;
        justify-content: space-between;
        margin-bottom: 0.75rem;
      }

      .stats {
        display: grid;
        grid-template-columns: repeat(auto-fill, minmax(12rem, 1fr));
        gap: 1rem;
        margin-bottom: 1.25rem;
      }

      .stat {
        display: grid;
        gap: 0.3rem;
        margin: 0;
        color: inherit;
        text-decoration: none;
      }

      .stat-label {
        color: var(--muted);
        font-size: 0.75rem;
        font-weight: 600;
        letter-spacing: 0.06em;
        text-transform: uppercase;
      }

      .stat-value {
        font-size: 2rem;
        font-weight: 700;
      }

      .stat-note {
        color: var(--accent);
        font-size: 0.85rem;
      }

      .cards {
        display: grid;
        grid-template-columns: repeat(auto-fill, minmax(20rem, 1fr));
        gap: 1.25rem;
      }

      .recent {
        list-style: none;
        margin: 0;
        padding: 0;
      }

      .recent li {
        display: flex;
        justify-content: space-between;
        padding: 0.6rem 0;
        border-top: 1px solid var(--border);
      }

      .page-header {
        display: flex;
        align-items: center;
        justify-content: space-between;
        margin-bottom: 1rem;
      }

      .table-card {
        padding: 0.75rem 1.25rem;
      }

      .filter {
        width: 100%;
        max-width: 20rem;
        margin: 0.5rem 0;
      }

      table {
        width: 100%;
        border-collapse: collapse;
      }

      th,
      td {
        text-align: left;
        padding: 0.65rem 0.75rem;
        border-bottom: 1px solid var(--border);
      }

      th {
        color: var(--muted);
        font-size: 0.8rem;
        font-weight: 600;
      }

      .actions {
        display: flex;
        gap: 0.75rem;
        justify-content: flex-end;
        align-items: center;
      }

      a {
        color: var(--accent);
      }

      td a,
      .recent a,
      .card-header a {
        font-weight: 600;
        text-decoration: none;
      }

      button,
      .button {
        font: inherit;
        font-weight: 600;
        padding: 0.6rem 1.1rem;
        border: 1px solid var(--accent);
        border-radius: 0.6rem;
        background: var(--accent);
        color: #fff;
        cursor: pointer;
        text-decoration: none;
      }

      .button.secondary {
        background: var(--card);
        color: #1e293b;
        border-color: var(--border);
      }

      .actions button {
        padding: 0.3rem 0.7rem;
        background: var(--card);
        color: #b42318;
        border-color: #f2c7c3;
      }

      .back {
        display: inline-block;
        margin-bottom: 0.75rem;
        color: var(--muted);
        text-decoration: none;
      }

      .form {
        display: grid;
        gap: 1.1rem;
        max-width: 34rem;
      }

      .field {
        display: grid;
        gap: 0.35rem;
      }

      .field label {
        font-weight: 600;
      }

      .field-check {
        display: flex;
        flex-direction: row-reverse;
        justify-content: flex-end;
        gap: 0.5rem;
      }

      .hint {
        color: var(--muted);
      }

      input,
      select,
      textarea {
        font: inherit;
        padding: 0.65rem 0.8rem;
        border: 1px solid var(--border);
        border-radius: 0.6rem;
        background: #fff;
      }

      input:focus,
      select:focus,
      textarea:focus {
        outline: 2px solid var(--accent-soft);
        border-color: var(--accent);
      }

      .form-actions {
        display: flex;
        gap: 0.75rem;
        align-items: center;
      }

      .badge {
        display: inline-block;
        padding: 0.1rem 0.55rem;
        border-radius: 999px;
        background: #eef2ff;
        color: #4338ca;
        font-size: 0.75rem;
        font-weight: 600;
      }

      .badge.ok {
        background: #ecfdf3;
        color: #067647;
      }

      .badge.warn {
        background: #fffaeb;
        color: #b54708;
      }

      .badge.danger {
        background: #fef3f2;
        color: #b42318;
      }

      .error {
        color: #b42318;
        background: #fef3f2;
        padding: 0.6rem 0.8rem;
        border-radius: 0.6rem;
      }

      .details {
        display: grid;
        grid-template-columns: max-content 1fr;
        gap: 0.5rem 1.5rem;
      }

      .details dt {
        font-weight: 600;
        color: var(--muted);
      }
      """;
}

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
package com.lantz.gitagent.tools;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.lantz.gitagent.GitFixture;
import com.lantz.gitagent.config.GitAgentProperties;
import com.lantz.gitagent.git.GitRunner;
import com.lantz.gitagent.tools.AppGenerator.Action;
import com.lantz.gitagent.tools.AppGenerator.BuildOutcome;
import com.lantz.gitagent.tools.AppGenerator.Spec;
import com.lantz.gitagent.tools.CreateAppTool.AppType;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

@DisplayName("AppGenerator")
class AppGeneratorTest {

  @TempDir Path tmp;
  GitAgentProperties props;
  GitRunner git;
  final List<String> plannerPrompts = new CopyOnWriteArrayList<>();
  final List<String> coderPrompts = new CopyOnWriteArrayList<>();

  @BeforeEach
  void setUp() {
    props = new GitAgentProperties();
    props.setWorkspace(tmp.resolve("ws").toString());
    props.getCreateApp().setExtraPath("");
    git = new GitRunner(props);
  }

  private AppGenerator generator(Function<String, String> planner, Function<String, String> coder) {
    return new AppGenerator(
        git,
        props,
        new BuildVerifier(props),
        GitFixture.model(
            p -> {
              plannerPrompts.add(p);
              return planner.apply(p);
            }),
        GitFixture.model(
            p -> {
              coderPrompts.add(p);
              return coder.apply(p);
            }));
  }

  private static Spec spec(AppType type, String contract) {
    return new Spec("A shop", "shop-api", type, 8180, contract, "com.example.shop");
  }

  // ── Pure helpers ──────────────────────────────────────────────────────────

  @Nested
  @DisplayName("singleFile")
  class SingleFile {

    @Test
    @DisplayName("an import after code starts another file and is cut there")
    void importAfterCode() {
      String page = "import React from 'react';\n\nexport function Page() {\n  return null;\n}";
      String test = "import { describe, expect } from 'vitest';\ndescribe('x', () => {});";
      assertThat(AppGenerator.singleFile("src/pages/Page.tsx", page + "\n\n" + test))
          .isEqualTo(page);
      String directive = "'use client';\nimport a from 'a';\nconst x = a;";
      assertThat(AppGenerator.singleFile("src/a.tsx", directive)).isEqualTo(directive);
      String noTopImports = "const x = 1;\nimport b from 'b';";
      assertThat(AppGenerator.singleFile("src/b.ts", noTopImports)).isEqualTo("const x = 1;");
    }

    @Test
    @DisplayName("stray tags are dropped even with blank lines around them")
    void strayTagsAndBlanks() {
      assertThat(AppGenerator.singleFile("A.java", "\n<output>\n\nclass A {}\n</thinking>\n\n"))
          .isEqualTo("class A {}");
      assertThat(AppGenerator.singleFile("a.html", "<p>x</p>\n</div>\n")).endsWith("</div>");
    }

    @Test
    @DisplayName("closers after a script's last top-level brace are dropped")
    void trailingClosers() {
      String body =
          "export default function A() {\n  return (\n    <div>\n      x\n    </div>\n  );\n}";
      String junk = "\n</div>\n  );\n}\n</div>\n  );\n}\n";
      assertThat(AppGenerator.singleFile("src/A.tsx", body + junk)).isEqualTo(body);
      assertThat(AppGenerator.singleFile("src/A.tsx", body)).isEqualTo(body);
      String routes = "export const r = [\n  {\n    a: 1,\n  },\n];";
      assertThat(AppGenerator.singleFile("src/r.ts", routes)).isEqualTo(routes);
      assertThat(AppGenerator.singleFile("A.java", "class A {\n}\n}\n"))
          .isEqualTo("class A {\n}\n}");
    }

    @Test
    @DisplayName("a preface with no code after it is no file")
    void prefaceOnly() {
      String preface = "The call has 2 arguments. Here's the corrected file:";
      assertThat(AppGenerator.singleFile("src/A.tsx", preface)).isEmpty();
      assertThat(AppGenerator.singleFile("A.java", preface)).isEmpty();
      assertThat(AppGenerator.singleFile("a.yml", "key:")).isEqualTo("key:");
      assertThat(AppGenerator.singleFile("src/b.ts", "const a = 1;\n// note:")).endsWith("note:");
    }

    @Test
    @DisplayName("a TypeScript file sent twice is cut at its first import line, after code")
    void scriptSecondCopy() {
      String once =
          "// page\nimport { useState } from 'react';\nimport {\n  Link,\n  Route } from 'x';\n\n"
              + "export function Page() {\n  return null;\n}";
      assertThat(AppGenerator.singleFile("src/pages/Page.tsx", once + "\n" + once.substring(8)))
          .isEqualTo(once);
      // the same import twice among the imports isn't a second copy
      String dupImports = "import a from 'a';\nimport a from 'a';\nconst x = 1;";
      assertThat(AppGenerator.singleFile("src/a.ts", dupImports)).isEqualTo(dupImports);
      String noImports = "const x = 1;\nconst x = 1;";
      assertThat(AppGenerator.singleFile("src/a.js", noImports)).isEqualTo(noImports);
      String css = "import a;\nbody {}\nimport a;";
      assertThat(AppGenerator.singleFile("src/a.css", css)).isEqualTo(css);
      String comments = "import a from 'a';\n/* c\n * d */\n}\nimport a from 'a';";
      assertThat(AppGenerator.singleFile("src/a.ts", comments)).isEqualTo(comments);
    }

    @Test
    @DisplayName("a test's imports after its vi.mock calls are kept; a second copy is still cut")
    void testImportsAfterMocks() {
      String test =
          "import { vi } from 'vitest';\n"
              + "vi.mock('@/api/departmentApi', () => ({\n  listDepartments: vi.fn(),\n}));\n\n"
              + "// Import the mocked function\n"
              + "import { listDepartments } from '@/api/departmentApi';\n"
              + "describe('x', () => {\n  it('y', () => {});\n});";
      String path = "src/__tests__/DepartmentListPage.test.tsx";
      assertThat(AppGenerator.singleFile(path, test)).isEqualTo(test);
      assertThat(AppGenerator.singleFile(path, test + "\n" + test)).isEqualTo(test);
    }

    @Test
    @DisplayName("plain content is kept")
    void plain() {
      assertThat(AppGenerator.singleFile("a.ts", "export const a = 1;\n"))
          .isEqualTo("export const a = 1;");
    }

    @Test
    @DisplayName("a leading FILE line is dropped and a later marker cuts the rest")
    void markers() {
      String answer = "=== FILE: a.ts ===\nconst a = 1;\n=== END ===\n=== FILE: b.ts ===\nb\n";
      assertThat(AppGenerator.singleFile("a.ts", answer)).isEqualTo("const a = 1;");
      assertThat(AppGenerator.singleFile("a.ts", "x\n  === FILE: b.ts ===\ny")).isEqualTo("x");
    }

    @Test
    @DisplayName("a second copy of a Java class is cut at its package line")
    void secondJavaCopy() {
      String answer = "package a;\nclass A {}\npackage a;\nclass A { int x; }\n";
      assertThat(AppGenerator.singleFile("A.java", answer)).isEqualTo("package a;\nclass A {}");
      assertThat(AppGenerator.singleFile("A.txt", answer)).isEqualTo(answer.strip());
    }

    @Test
    @DisplayName("bare tag lines at the ends are dropped, except in markup files")
    void strayTags() {
      String answer = "<answer>\npackage a;\nclass A {}\n</parameter>\n  </antThinking>\n";
      assertThat(AppGenerator.singleFile("A.java", answer)).isEqualTo("package a;\nclass A {}");
      assertThat(AppGenerator.singleFile("A.java", "</x>\n<y>\n")).isEmpty();
      String html = "<html>\n<body></body>\n</html>\n";
      assertThat(AppGenerator.singleFile("index.html", html)).isEqualTo(html.strip());
      assertThat(AppGenerator.singleFile("App.tsx", ">\nimport x;\n</output>\n</invoke>"))
          .isEqualTo("import x;");
      assertThat(AppGenerator.singleFile("README.md", "> quote\n>\n")).isEqualTo("> quote\n>");
    }

    @Test
    @DisplayName("empty answer stays empty")
    void empty() {
      assertThat(AppGenerator.singleFile("a.ts", "")).isEmpty();
    }
  }

  @Nested
  @DisplayName("outline and filesContext")
  class Outline {

    @Test
    @DisplayName("Java: package, mapped or marking annotations, members")
    void java() {
      String src =
"""
          package com.x;
          import java.util.ArrayList;
import java.util.List;
          @RestController
          @RequestMapping("/api/items")
          public class ItemController {
            private final ItemService service;
            @Override
            @GetMapping
            public List<Item> list() {
              return service.all();
            }
            protected void p() {}
          }
          record R(int a) {}
          interface I {}
          class C {}
          enum E { A }
          @Entity
          @Autowired
          """;
      assertThat(AppGenerator.outline("src/ItemController.java", src).lines().toList())
          .containsExactly(
              "package com.x;",
              "@RestController",
              "@RequestMapping(\"/api/items\")",
              "public class ItemController",
              "private final ItemService service;",
              "@GetMapping",
              "public List<Item> list()",
              "protected void p() {}",
              "record R(int a) {}",
              "interface I {}",
              "class C {}",
              "enum E { A }",
              "@Entity");
      assertThat(AppGenerator.outline("A.kt", "public fun x() {")).isEqualTo("public fun x()");
    }

    @Test
    @DisplayName("TypeScript: exports only; other files: first lines; capped")
    void otherKinds() {
      String ts =
          "import x from 'y';\nexport function A() {\n  return 1;\n}\nexport const b =\n"
              + "const c = 1;\n";
      assertThat(AppGenerator.outline("src/a.tsx", ts))
          .isEqualTo("export function A()\nexport const b");
      assertThat(AppGenerator.outline("Makefile", "all:\n\techo")).isEqualTo("all:\n\techo");
      String many = "export const a = 1;\n".repeat(AppGenerator.SCRIPT_OUTLINE_LINES + 5);
      assertThat(AppGenerator.outline("x.js", many).lines())
          .hasSize(AppGenerator.SCRIPT_OUTLINE_LINES);
      String css = "many\n".repeat(AppGenerator.OUTLINE_LINES + 5);
      assertThat(AppGenerator.outline("x.txt", css).lines()).hasSize(AppGenerator.OUTLINE_LINES);
      assertThat(AppGenerator.outline("dir.d/file", "line")).isEqualTo("line");
    }

    @Test
    @DisplayName("TypeScript: members of exported objects and types, local props types")
    void scriptMembers() {
      String client =
          String.join(
              "\n",
              "import type { E } from './m';",
              "// a comment {",
              "export const employeeApi = {",
              "  async list(): Promise<E[]> {",
              "    const s = \"}\" + '{' + `x${1}`; // {",
              "    return x;",
              "  },",
              "  /** doc */",
              "  remove: (id: number) =>",
              "    api.delete(id),",
              "  get(id: number): Promise<E> {",
              "    return y;",
              "  },",
              "  " + "veryLong".repeat(30) + ": 1,",
              "};",
              "interface ListProps {",
              "  onAdd: () => void;",
              "  items: E[];",
              "}",
              "export default function List({ onAdd }: ListProps) {",
              "  return null;",
              "}",
              "export type Mode = 'a' | 'b';",
              "export class Svc {",
              "  run(): void {",
              "    const o = {",
              "      deep: 1,",
              "    };",
              "  }",
              "}",
              "export const Card = ({ title }: CardProps) => {",
              "  const [open, setOpen] = useState(false);",
              "};",
              "function local() {",
              "  return [",
              "  ];",
              "}");
      List<String> lines = AppGenerator.outline("src/api/client.ts", client).lines().toList();
      assertThat(lines)
          .startsWith(
              "export const employeeApi",
              "  async list(): Promise<E[]>",
              "  remove: (id: number)",
              "  get(id: number): Promise<E>")
          .contains(
              "}",
              "interface ListProps",
              "  onAdd: () => void;",
              "  items: E[];",
              "export default function List({ onAdd }: ListProps)",
              "export type Mode = 'a' | 'b';",
              "export class Svc",
              "  run(): void")
          .contains("export const Card = ({ title }: CardProps) =>")
          .noneMatch(l -> l.contains("deep") || l.contains("local") || l.contains("return"))
          .noneMatch(l -> l.contains("useState"))
          .noneMatch(l -> l.contains("api.delete") || l.contains("doc"));
      assertThat(lines.stream().filter(l -> l.startsWith("  veryLong")).findFirst().orElseThrow())
          .hasSize(163)
          .endsWith("…");
      // an extra closing brace doesn't go below the top level
      assertThat(AppGenerator.outline("a.ts", "}\nexport const z = 1;"))
          .isEqualTo("export const z = 1;");
      assertThat(AppGenerator.outline("a.ts", "const s = '\\'{';\nexport const z = 1;"))
          .isEqualTo("export const z = 1;");
      assertThat(AppGenerator.outline("a.ts", "export const q = { a: 1 };\n"))
          .isEqualTo("export const q = { a: 1 };");
    }

    @Test
    @DisplayName("CSS: the class names, once each")
    void cssClasses() {
      String css =
          "/* .commented { */\n.list, .item:hover {\n  color: red;\n}\n"
              + ".item .badge-x {\n}\n@media (x) {\n  .list { a: b; }\n}\n.a1.b2 { }\n";
      assertThat(AppGenerator.outline("src/A.module.css", css))
          .isEqualTo("classes: .list .item .badge-x .a1 .b2");
      assertThat(AppGenerator.outline("b.scss", "body { margin: 0.5em; }")).isEmpty();
    }

    @Test
    @DisplayName("generationOrder, Java: entities, repositories, services, controllers, seeder")
    void generationOrderJava() {
      String p = "src/main/java/com/x/";
      assertThat(
              AppGenerator.generationOrder(
                  List.of(
                      p + "XApplication.java",
                      p + "config/Cors.java",
                      p + "controller/DeptController.java",
                      p + "dto/DeptDto.java",
                      p + "entity/Dept.java",
                      p + "exception/Nope.java",
                      p + "misc/Thing.java",
                      p + "repository/DeptRepository.java",
                      p + "seed/Seeder.java",
                      p + "service/DeptService.java",
                      p + "service/DeptServiceImpl.java",
                      "src/main/resources/application.properties",
                      "src/main/kotlin/com/x/model/K.kt",
                      "src/test/java/com/x/DeptTest.java",
                      "build.gradle")))
          .containsExactly(
              "src/main/resources/application.properties",
              "build.gradle",
              p + "dto/DeptDto.java",
              p + "entity/Dept.java",
              "src/main/kotlin/com/x/model/K.kt",
              p + "config/Cors.java",
              p + "exception/Nope.java",
              p + "repository/DeptRepository.java",
              p + "service/DeptService.java",
              p + "service/DeptServiceImpl.java",
              p + "controller/DeptController.java",
              p + "misc/Thing.java",
              p + "seed/Seeder.java",
              p + "XApplication.java",
              "src/test/java/com/x/DeptTest.java");
    }

    @Test
    void returnTypeLines() {
      Map<String, String> files = new LinkedHashMap<>();
      files.put(
          "src/pages/P.tsx",
          "import { getByDept, other } from '@/services/dept';\n"
              + "const a = 1;\n"
              + "  const list = await getByDept(id);\n"
              + "  setEmployees(list);\n"
              + "  const x = other();\n"
              + "  setX(x);\n"
              + "  const y = local();\n"
              + "  setY(y);\n");
      files.put(
          "src/services/dept.ts",
          "export async function getByDept(\n  id: number,\n): Promise<Dept[]> {\n  return [];\n}\n"
              + "export const other = (): Other => ({});\n");
      String out =
          "src/pages/P.tsx(4,16): error TS2345: Argument of type 'Dept[]' is not assignable to"
              + " parameter of type 'SetStateAction<Emp[]>'.\n"
              + "src/pages/P.tsx(6,8): error TS2322: Type 'Other' is not assignable to type 'X'.\n"
              + "src/pages/P.tsx(8,8): error TS2322: Type 'Y' is not assignable to type 'Z'.\n"
              + "src/pages/P.tsx(99,1): error TS2322: Type 'Y' is not assignable to type 'Z'.\n"
              + "src/pages/Gone.tsx(1,1): error TS2322: Type 'Y' is not assignable to type 'Z'.\n";
      assertThat(AppGenerator.returnTypeLines(out, files))
          .isEqualTo(
              "\n980. src/services/dept.ts — getByDept is declared to return Dept[], but"
                  + " src/pages/P.tsx line 4 needs Emp[]: if its name or URL means Emp[], fix its"
                  + " return type here");
      assertThat(AppGenerator.returnTypeLines(null, files)).isEmpty();
      assertThat(AppGenerator.returnTypeLines("nothing", files)).isEmpty();
    }

    @Test
    void returnTypeLinesForVoidHookFunctions() {
      Map<String, String> files = new LinkedHashMap<>();
      files.put(
          "src/pages/Edit.tsx",
          "import { useRecords } from '../hooks/useRecords';\n"
              + "const { records, fetchRecord } = useRecords();\n"
              + "  const record = await fetchRecord(id);\n"
              + "  setRecord(record);\n"
              + "  const other = await notAHook(id);\n"
              + "  setOther(other);\n");
      files.put(
          "src/hooks/useRecords.ts",
          "export function useRecords() {\n  const fetchRecord = async (id: number) => {};\n}\n");
      String out =
          "src/pages/Edit.tsx(4,13): error TS2345: Argument of type 'void' is not assignable to"
              + " parameter of type 'SetStateAction<Rec | null>'.\n"
              + "src/pages/Edit.tsx(6,12): error TS2345: Argument of type 'void' is not assignable to"
              + " parameter of type 'SetStateAction<Other>'.\n";
      assertThat(AppGenerator.returnTypeLines(out, files))
          .isEqualTo(
              "\n980. src/hooks/useRecords.ts — fetchRecord returns nothing (void), but"
                  + " src/pages/Edit.tsx line 4 uses its result as Rec | null: make fetchRecord"
                  + " also return the value it loads (keep setting its state)");
      assertThat(AppGenerator.hookFile("src/pages/Edit.tsx", "const x = 1;", "f", files)).isNull();
    }

    @Test
    void declaresReturn() {
      assertThat(AppGenerator.declaresReturn(null, "f", "A")).isFalse();
      assertThat(AppGenerator.declaresReturn("function f(): A {", "f", "A")).isTrue();
      assertThat(AppGenerator.declaresReturn("function f<T>(x: T): Promise<A> {", "f", "A"))
          .isTrue();
      assertThat(AppGenerator.declaresReturn("const f = async (): Promise<A[]> =>", "f", "A[]"))
          .isTrue();
      assertThat(AppGenerator.declaresReturn("function f(): B {", "f", "A")).isFalse();
      assertThat(AppGenerator.declaresReturn("function f() {", "f", "A")).isFalse();
      assertThat(AppGenerator.declaresReturn("function g(): A {", "f", "A")).isFalse();
    }

    @Test
    @DisplayName("childrenPropLines: the component's file, through the renderer's import")
    void childrenPropLines() {
      Map<String, String> files = new LinkedHashMap<>();
      files.put(
          "src/App.tsx",
          "import { MainLayout } from '@/components/layout/MainLayout';\n"
              + "import Side from './Side';\n"
              + "import { Ext } from 'ext';\n"
              + "export function App() {\n"
              + "  return (\n"
              + "    <MainLayout>\n"
              + "      <Side><Ext>x</Ext><Nope>y</Nope></Side>\n"
              + "    </MainLayout>\n"
              + "  );\n"
              + "}\n");
      files.put("src/components/layout/MainLayout.tsx", "export function MainLayout() {}\n");
      files.put("src/Side/index.tsx", "export default function Side() {}\n");
      String err =
          "): error TS2559: Type '{ children: Element; }' has no properties in common with type"
              + " 'IntrinsicAttributes'.\n";
      String out =
          "src/App.tsx(6,5"
              + err
              + "src/App.tsx(7,7"
              + err
              + "src/App.tsx(7,13"
              + err
              + "src/App.tsx(7,28"
              + err
              + "src/App.tsx(7,1"
              + err
              + "src/App.tsx(70,1"
              + err
              + "src/App.tsx(1,500"
              + err
              + "src/Gone.tsx(1,1"
              + err;
      assertThat(AppGenerator.childrenPropLines(out, files))
          .isEqualTo(
              "\n990. src/components/layout/MainLayout.tsx — MainLayout (rendered with children in"
                  + " src/App.tsx): add a children: React.ReactNode prop and render {children} in it"
                  + "\n991. src/Side/index.tsx — Side (rendered with children in src/App.tsx): add a"
                  + " children: React.ReactNode prop and render {children} in it");
      assertThat(AppGenerator.childrenPropLines(null, files)).isEmpty();
    }

    @Test
    @DisplayName("tidyExports: one default export, each name exported once")
    void tidyExports() {
      String page =
          "export function P() {\n  return null;\n}\n\n"
              + "export default P;\nexport { P };\nexport { P as default };\n"
              + "export { P as P };\nexport { P, Q, R as S };\nexport default P;\n";
      assertThat(AppGenerator.tidyExports("src/P.tsx", page))
          .isEqualTo(
              "export function P() {\n  return null;\n}\n\n"
                  + "export default P;\nexport { Q, R as S };\n");
      String declared = "export default function App() {}\nexport default App;\nexport { App };\n";
      assertThat(AppGenerator.tidyExports("src/App.tsx", declared))
          .isEqualTo("export default function App() {}\nexport { App };\n");
      String fine = "const a = 1;\nexport { a };\nexport default a;\nexport { b } from './b';\n";
      assertThat(AppGenerator.tidyExports("src/a.ts", fine)).isSameAs(fine);
      assertThat(AppGenerator.tidyExports("src/a.ts", "export { , };\n")).isEmpty();
      assertThat(AppGenerator.tidyExports("A.java", "export default P;\nexport default P;\n"))
          .isEqualTo("export default P;\nexport default P;\n");
      assertThat(AppGenerator.tidyExports("src/a.ts", " ")).isEqualTo(" ");
      // Run 28: every page ended in a self-alias, "export const P = P;" (TS2300, TS2448, TS7022).
      String alias =
          "export function P() {\n  return null;\n}\n\nexport default P;\n"
              + "export const P = P;\nconst Q = Q;\nexport const R = P;\n";
      assertThat(AppGenerator.tidyExports("src/P.tsx", alias))
          .isEqualTo(
              "export function P() {\n  return null;\n}\n\nexport default P;\n"
                  + "export const R = P;\n");
    }

    @Test
    @DisplayName("TS: the keys a hook returns")
    void hookReturns() {
      String hook =
          "import { useState } from 'react';\n"
              + "export function useDept(id: number) {\n"
              + "  const [d, setD] = useState(null);\n"
              + "  if (!id) {\n"
              + "    return { d: null };\n"
              + "  }\n"
              + "  const remove = async () => {\n"
              + "    await api.remove(id);\n"
              + "  };\n"
              + "  return {\n"
              + "    d,\n"
              + "    loading: false,\n"
              + "    remove,\n"
              + "    refresh() {\n"
              + "      load();\n"
              + "    },\n"
              + "    ...rest,\n"
              + "  };\n"
              + "}\n"
              + "export const useList = (\n"
              + "  page: number,\n"
              + ") => {\n"
              + "  return { items, total };\n"
              + "};\n"
              + "export function f(): void;\n"
              + "export const g = () => {\n"
              + "  return null;\n"
              + "};\n"
              + "export default function Page() {\n"
              + "  return (<div />);\n"
              + "}\n";
      assertThat(AppGenerator.outline("src/hooks/useDept.ts", hook))
          .isEqualTo(
              "export function useDept(id: number)\n"
                  + "  returns { d, loading, remove, refresh, ...rest }\n"
                  + "export const useList\n"
                  + "  returns { items, total }\n"
                  + "export function f(): void;\n"
                  + "export const g = () =>\n"
                  + "export default function Page()");
    }

    @Test
    @DisplayName("generationOrder: used files first, App and entry point late, tests last")
    void generationOrder() {
      assertThat(
              AppGenerator.generationOrder(
                  List.of(
                      "package.json",
                      "src/main.tsx",
                      "src/App.tsx",
                      "src/App.test.tsx",
                      "src/pages/Home.tsx",
                      "src/hooks/useX.ts",
                      "src/components/Btn.tsx",
                      "src/api/client.ts",
                      "src/types/models.ts",
                      "src/index.css",
                      "src/Makefile",
                      "src/main/java/p/A.java",
                      "src/test/java/p/ATest.java",
                      "src/store/s.ts",
                      "src/index.ts")))
          .containsExactly(
              "package.json",
              "src/types/models.ts",
              "src/index.css",
              "src/Makefile",
              "src/api/client.ts",
              "src/hooks/useX.ts",
              "src/store/s.ts",
              "src/components/Btn.tsx",
              "src/pages/Home.tsx",
              "src/main/java/p/A.java",
              "src/App.tsx",
              "src/main.tsx",
              "src/index.ts",
              "src/App.test.tsx",
              "src/test/java/p/ATest.java");
    }

    @Test
    @DisplayName("filesContext: none, declarations of all, hinted file first, budget respected")
    void filesContext() {
      assertThat(AppGenerator.filesContext(Map.of("a.ts", "x"), "a.ts", 1000, "")).isEmpty();
      Map<String, String> files = new LinkedHashMap<>();
      files.put("src/ItemService.java", "public class ItemService {}");
      files.put("src/Other.java", "public class Other {}");
      files.put("src/Big.java", "public class Big {}\n" + "x".repeat(5000));
      String ctx = AppGenerator.filesContext(files, "src/Other.java", 2000, "uses ItemService");
      assertThat(ctx)
          .startsWith("Declarations of the other files:")
          .contains("--- src/ItemService.java\npublic class ItemService {}")
          .contains("--- src/Big.java")
          .doesNotContain("--- src/Other.java")
          .contains("Full text of related files:")
          .contains("=== FILE: src/ItemService.java ===")
          .doesNotContain("xxxxx");
      String none = AppGenerator.filesContext(files, "", 60, null);
      assertThat(none).doesNotContain("Full text").contains("(declarations cut for length)");
      assertThat(AppGenerator.filesContext(Map.of("ab", "x", "c", "y"), "c", 1000, "ab"))
          .contains("=== FILE: ab ===");
    }

    @Test
    @DisplayName("filesContext: exact layout, hinted files first then newest first, exact budget")
    void filesContextExact() {
      Map<String, String> files = new LinkedHashMap<>();
      files.put("src/Alpha.ts", "export const a = 1;\n");
      files.put("src/Beta.ts", "export const b = 2;");
      files.put("src/Gamma.ts", "export const c = 3;");
      files.put("src/Me.ts", "export const m = 0;");
      String decls =
          "Declarations of the other files:\n\n"
              + "--- src/Alpha.ts\nexport const a = 1;\n"
              + "--- src/Beta.ts\nexport const b = 2;\n"
              + "--- src/Gamma.ts\nexport const c = 3;\n\n";
      String beta = "=== FILE: src/Beta.ts ===\nexport const b = 2;\n=== END ===\n\n";
      String gamma = "=== FILE: src/Gamma.ts ===\nexport const c = 3;\n=== END ===\n\n";
      String alpha = "=== FILE: src/Alpha.ts ===\nexport const a = 1;\n=== END ===\n\n";
      String all = decls + "Full text of related files:\n\n" + beta + gamma + alpha;
      // "Me" is too short a name to count as mentioned; "Beta" is mentioned.
      String hint = "Beta fails; Me too";
      assertThat(AppGenerator.filesContext(files, "src/Me.ts", 10_000, hint)).isEqualTo(all);
      // A block that ends exactly at the budget is taken (the heading added after it is then
      // cut off with the end); one character less and it is left out.
      int fits = decls.length() + beta.length() + gamma.length() + alpha.length();
      assertThat(AppGenerator.filesContext(files, "src/Me.ts", fits, hint))
          .isEqualTo(all.substring(0, fits) + "\n(declarations cut for length)\n\n");
      assertThat(AppGenerator.filesContext(files, "src/Me.ts", fits - 1, hint))
          .isEqualTo(decls + "Full text of related files:\n\n" + beta + gamma);
      // No hint: newest first.
      assertThat(AppGenerator.filesContext(files, "src/Me.ts", 10_000, " "))
          .isEqualTo(decls + "Full text of related files:\n\n" + gamma + beta + alpha);
      // Declarations alone over the budget are cut at it.
      assertThat(AppGenerator.filesContext(files, "src/Me.ts", decls.length(), null))
          .isEqualTo(decls);
      assertThat(AppGenerator.filesContext(files, "src/Me.ts", 20, null))
          .isEqualTo(decls.substring(0, 20) + "\n(declarations cut for length)\n\n");
      // A three-letter name counts; a dot file is named by its whole name.
      Map<String, String> short3 = new LinkedHashMap<>();
      short3.put("src/Abc.ts", "x");
      short3.put("src/.envrc", "y");
      short3.put("src/Zz.ts", "z");
      assertThat(AppGenerator.filesContext(short3, "", 10_000, "Abc and .envrc"))
          .contains(
              "Full text of related files:\n\n=== FILE: src/.envrc ===\ny\n=== END ===\n\n"
                  + "=== FILE: src/Abc.ts ===\nx\n=== END ===\n\n"
                  + "=== FILE: src/Zz.ts ===");
    }
  }

  @Nested
  @DisplayName("plans")
  class Plans {

    @Test
    @DisplayName("parseActions: writes, deletes, provided and binary files left out, one per path")
    void parseActions() {
      String plan =
          """
          1. src/A.java — add a method
          2. DELETE src/Old.java — unused
          3. **DELETE** `src/Gone.ts`: remove
          4. gradlew — wrapper
          5. openapi.yaml — contract
          6. public/logo.png — logo
          7. src/A.java — again
          Some prose without a number.
          """;
      assertThat(AppGenerator.parseActions(plan))
          .containsExactly(
              new Action("src/A.java", false),
              new Action("src/Old.java", true),
              new Action("src/Gone.ts", true));
    }

    @Test
    @DisplayName(
        "parseActions / parsePlanPaths for a repo: repo-name prefix dropped, other parts out")
    void repoPaths() {
      String plan =
          """
          1. hr-api/build.gradle.kts — build
          2. ./hr-api/src/main/java/A.java — class
          3. frontend/src/App.tsx — not this repo
          4. DELETE hr-api/src/Old.java — unused
          5. DELETE web/x.ts — not this repo
          6. src/api/client.ts — nested api folder is fine
          7. hr-api/ — the folder itself
          """;
      assertThat(AppGenerator.parseActions(plan, "hr-api"))
          .containsExactly(
              new Action("build.gradle.kts", false),
              new Action("src/main/java/A.java", false),
              new Action("src/Old.java", true),
              new Action("src/api/client.ts", false));
      assertThat(AppGenerator.parsePlanPaths(plan, "hr-api"))
          .contains("build.gradle.kts")
          .doesNotContain("frontend/src/App.tsx");
      assertThat(AppGenerator.inRepo("frontend/a.ts", null)).isEqualTo("frontend/a.ts");
      assertThat(AppGenerator.inRepo("hr-api/", "hr-api")).isNull();
    }

    @Test
    @DisplayName("missingClassLines: one create line per class missing from the app's packages")
    void missingClasses() {
      String out =
          "Handler.java:4: error: cannot find symbol\n"
              + "  symbol:   class ConflictException\n"
              + "  location: package com.example.shop.service\n"
              + "Handler.java:9: error: cannot find symbol\n"
              + "  symbol:   class ConflictException\n"
              + "  location: package com.example.shop.service\n"
              + "  symbol:   class Thing\n"
              + "  location: package com.example.shop\n"
              + "  symbol:   class Present\n"
              + "  location: package com.example.shop\n"
              + "  symbol:   class Lombok\n"
              + "  location: package lombok\n";
      Map<String, String> files = Map.of("src/main/java/com/example/shop/Present.java", "x");
      String lines = AppGenerator.missingClassLines(out, "com.example.shop", files);
      assertThat(AppGenerator.parseActions(lines, "shop-api"))
          .containsExactly(
              new Action("src/main/java/com/example/shop/service/ConflictException.java", false),
              new Action("src/main/java/com/example/shop/Thing.java", false));
      assertThat(lines)
          .contains("create class ConflictException in package com.example.shop.service");
      assertThat(AppGenerator.missingClassLines(out, null, files)).isEmpty();
      assertThat(AppGenerator.missingClassLines(null, "com.example.shop", files)).isEmpty();
      assertThat(AppGenerator.missingClassLines("ok", "com.example.shop", files)).isEmpty();
    }

    @Test
    @DisplayName("missingClassLines: a class missing from the user's own package (location: class)")
    void missingClassesInClass() {
      String miss = "  symbol:   class %s\n  location: class %s\n";
      String out =
          String.format(miss, "FooServiceImpl", "FooServiceTest")
              + String.format(miss, "FooServiceImpl", "com.example.shop.service.FooServiceTest")
              + String.format(miss, "TestData", "FooServiceTest")
              + String.format(miss, "BarService", "FooServiceTest")
              + String.format(miss, "BazController", "NoFileTest")
              + String.format(miss, "BazController", "NoPackageTest")
              + String.format(miss, "BazController", "OtherTest")
              + String.format(miss, "QuxMapper", "NullTest");
      Map<String, String> files = new LinkedHashMap<>();
      files.put(
          "src/test/java/com/example/shop/service/FooServiceTest.java",
          "package com.example.shop.service;\nclass FooServiceTest {}");
      files.put("src/main/java/com/example/shop/service/Services.java", "interface BarService {}");
      files.put("src/test/java/x/NoPackageTest.java", "class NoPackageTest {}");
      files.put("src/test/java/other/OtherTest.java", "package other;\nclass OtherTest {}");
      files.put("src/test/java/x/NullTest.java", null);
      files.put("notes.txt", "class QuxMapper");
      String lines = AppGenerator.missingClassLines(out, "com.example.shop", files);
      assertThat(AppGenerator.parseActions(lines, "shop-api"))
          .containsExactly(
              new Action("src/main/java/com/example/shop/service/FooServiceImpl.java", false));
      assertThat(lines).startsWith("\n900. ").contains("create class FooServiceImpl");
      assertThat(AppGenerator.packageOf("com.example.shop.service.FooServiceTest", files))
          .isEqualTo("com.example.shop.service");
      assertThat(AppGenerator.definesClass(files, "QuxMapper")).isFalse();
      assertThat(AppGenerator.definesClass(files, "BarService")).isTrue();
      assertThat(AppGenerator.definesClass(files, "Services")).isTrue();
    }

    @Test
    @DisplayName("namedFileLines: a fix line per project file (with a folder) the build names")
    void namedFiles() {
      Map<String, String> files = new java.util.LinkedHashMap<>();
      files.put("src/pages/A.tsx", "x");
      files.put("src/pages/B.tsx", "x");
      files.put("package.json", "x");
      String out = "src/pages/A.tsx(209,8): error TS17008\nnpm warn package.json\n";
      String lines = AppGenerator.namedFileLines(out, files);
      assertThat(AppGenerator.parseActions(lines, "x-web"))
          .containsExactly(new Action("src/pages/A.tsx", false));
      assertThat(lines).contains("fix the errors the build output reports");
      assertThat(AppGenerator.parseActions("1. src/pages/A.tsx — planner's" + lines, "x-web"))
          .hasSize(1);
      assertThat(AppGenerator.namedFileLines(null, files)).isEmpty();
      assertThat(AppGenerator.namedFileLines("ok", files)).isEmpty();
    }

    @Test
    @DisplayName("errorFiles: files on error lines only, not warnings or Error-named files")
    void errorFiles() {
      Map<String, String> files = new LinkedHashMap<>();
      files.put("src/components/ErrorAlert.tsx", "x");
      files.put("src/__tests__/a.test.ts", "x");
      files.put("src/test/java/p/FooTest.java", "x");
      files.put("package.json", "x");
      String out =
          "src/components/ErrorAlert.tsx(1,1): warning: unused\n"
              + "src/__tests__/a.test.ts(35,41): error TS2345: bad\n"
              + "/abs/src/test/java/p/FooTest.java:30: warning: [removal]\n"
              + "package.json error\n";
      assertThat(AppGenerator.errorFiles(out, files)).containsExactly("src/__tests__/a.test.ts");
      assertThat(AppGenerator.errorFiles("/abs/src/test/java/p/FooTest.java:3: error: x", files))
          .containsExactly("src/test/java/p/FooTest.java");
      assertThat(AppGenerator.errorFiles(null, files)).isEmpty();
      // Run 37: vitest names failing test files without the word "error", so each round fixed
      // only the one or two whose messages happened to say it, of six failing.
      files.put("src/pages/A.test.tsx", "x");
      files.put("src/pages/B.test.tsx", "x");
      files.put("src/pages/C.test.tsx", "x");
      String vitest =
          " ❯ src/pages/A.test.tsx (6 tests | 2 failed) 1200ms\n"
              + " FAIL  src/pages/B.test.tsx > B > saves\n"
              + " ✓ src/pages/C.test.tsx (4 tests) 300ms\n";
      assertThat(AppGenerator.errorFiles(vitest, files))
          .containsExactly("src/pages/A.test.tsx", "src/pages/B.test.tsx");
      // Run 41: Gradle's failed tests say AssertionError, never "error" as a word, so a round
      // with only failing tests asked the planner, which rewrote five templated files.
      files.put("src/test/java/p/BarTest.java", "x");
      String gradle =
          "FAILED src/test/java/p/FooTest.java FooTest.a(): java.lang.AssertionError: JSON path\n"
              + "COVERAGE src/main/java/p/Foo.java missed 3 of 53 lines\n"
              + "FAILED src/test/java/p/BarTest.java BarTest.b(): java.lang.IllegalStateException:"
              + " Failed to load ApplicationContext\n";
      assertThat(AppGenerator.errorFiles(gradle, files))
          .containsExactly("src/test/java/p/FooTest.java");
    }

    @Test
    @DisplayName("checkedJson: strict JSON, trailing commas removed, tsconfig lenient")
    void checkedJson() {
      assertThat(AppGenerator.checkedJson("a.ts", "{,")).isEqualTo("{,");
      assertThat(AppGenerator.checkedJson("package.json", "")).isEmpty();
      assertThat(AppGenerator.checkedJson("package.json", "{\"a\": 1}")).isEqualTo("{\"a\": 1}");
      assertThat(AppGenerator.checkedJson("package.json", "{\"a\": [1,],\n \"b\": 2,\n}"))
          .isEqualTo("{\"a\": [1],\n \"b\": 2\n}");
      assertThat(AppGenerator.checkedJson("package.json", "{\"a\": ")).isEmpty();
      String tsconfig = "{\n  // comment\n  \"compilerOptions\": {\"strict\": true,},\n}";
      assertThat(AppGenerator.checkedJson("app/tsconfig.node.json", tsconfig)).isEqualTo(tsconfig);
      assertThat(AppGenerator.checkedJson("tsconfig.json", "{ nope")).isEmpty();
    }

    @Test
    @DisplayName("restore: old content back, new files deleted")
    void restore() throws Exception {
      Path dir = Files.createDirectories(tmp.resolve("restore"));
      Files.writeString(dir.resolve("a.txt"), "changed");
      Files.writeString(dir.resolve("b.txt"), "new");
      Map<String, String> files = new LinkedHashMap<>(Map.of("a.txt", "changed", "b.txt", "new"));
      Map<String, String> before = new LinkedHashMap<>();
      before.put("a.txt", "old");
      before.put("b.txt", null);
      AppGenerator.restore(before, files, dir.toFile());
      assertThat(files).containsOnly(Map.entry("a.txt", "old"));
      assertThat(Files.readString(dir.resolve("a.txt"))).isEqualTo("old\n");
      assertThat(dir.resolve("b.txt")).doesNotExist();
    }

    @Test
    @DisplayName("names: folder paths anywhere; top-level files only as a compiler location")
    void names() {
      assertThat(AppGenerator.names("x src/a.ts y", "src/a.ts")).isTrue();
      assertThat(AppGenerator.names("tsconfig.json(25,18): error TS6053", "tsconfig.json"))
          .isTrue();
      assertThat(AppGenerator.names("/abs/build.gradle.kts:12: error", "build.gradle.kts"))
          .isTrue();
      assertThat(AppGenerator.names("npm warn package.json something", "package.json")).isFalse();
      assertThat(AppGenerator.names("see mytsconfig.json(1,1)", "tsconfig.json")).isFalse();
      Map<String, String> files = new LinkedHashMap<>(Map.of("tsconfig.json", "{}"));
      assertThat(AppGenerator.errorFiles("tsconfig.json(25,18): error TS6053: x", files))
          .containsExactly("tsconfig.json");
      assertThat(AppGenerator.namedFileLines("tsconfig.json(25,18): error TS6053: x", files))
          .contains("tsconfig.json — fix the errors");
    }

    @Test
    @DisplayName("missingMethodLines: a line on the app class that lacks the method")
    void missingMethods() {
      Map<String, String> files = new LinkedHashMap<>();
      files.put("src/main/java/p/exception/RuleException.java", "x");
      files.put("src/test/java/p/RuleExceptionTest.java", "x");
      String out =
          "/abs/src/main/java/p/Handler.java:44: error: cannot find symbol\n"
              + "        ex.getErrors();\n"
              + "  symbol:   method getErrors()\n"
              + "  location: variable ex of type RuleException\n"
              + "/abs/src/main/java/p/Handler.java:45: error: cannot find symbol\n"
              + "  symbol:   method code(int)\n"
              + "  location: class p.exception.RuleException\n"
              + "  symbol:   method size()\n"
              + "  location: variable list of type List<String>\n";
      String lines = AppGenerator.missingMethodLines(out, files);
      assertThat(AppGenerator.parseActions(lines, "x-api"))
          .containsExactly(new Action("src/main/java/p/exception/RuleException.java", false));
      assertThat(lines).contains("getErrors(), code(int)").startsWith("\n980. ");
      assertThat(AppGenerator.missingMethodLines(null, files)).isEmpty();
      assertThat(AppGenerator.missingMethodLines("ok", files)).isEmpty();
    }

    @Test
    @DisplayName("isTestFile")
    void isTestFile() {
      assertThat(AppGenerator.isTestFile("src/test/java/p/FooTest.java")).isTrue();
      assertThat(AppGenerator.isTestFile("app/src/test/A.java")).isTrue();
      assertThat(AppGenerator.isTestFile("__tests__/a.ts")).isTrue();
      assertThat(AppGenerator.isTestFile("src/__tests__/a.ts")).isTrue();
      assertThat(AppGenerator.isTestFile("src/a.test.tsx")).isTrue();
      assertThat(AppGenerator.isTestFile("src/a.spec.ts")).isTrue();
      assertThat(AppGenerator.isTestFile("src/main/java/p/Foo.java")).isFalse();
      assertThat(AppGenerator.isTestFile("src/types/models.ts")).isFalse();
    }

    @Test
    @DisplayName("testRepairLines and codeUnderTest")
    void testRepair() {
      String lines = AppGenerator.testRepairLines(Set.of("src/__tests__/a.test.ts"));
      assertThat(AppGenerator.parseActions(lines, "x-web"))
          .containsExactly(new Action("src/__tests__/a.test.ts", false));
      Map<String, String> files = new LinkedHashMap<>();
      files.put("src/__tests__/a.test.ts", "import { ApiException } from '../types/models';");
      files.put("src/types/models.ts", "export class ApiException { constructor(m: string) {} }");
      files.put("src/types/other.ts", "unrelated");
      files.put("src/__tests__/models.test.ts", "a test is never code under test");
      files.put("src/x.ts", "a short stem is never matched");
      String code = AppGenerator.codeUnderTest("src/__tests__/a.test.ts", files);
      assertThat(code)
          .contains("src/types/models.ts")
          .contains("constructor(m: string)")
          .doesNotContain("other.ts")
          .doesNotContain("never");
      files.put("src/types/big.ts", "y".repeat(AppGenerator.CODE_UNDER_TEST_CHARS));
      files.put("src/__tests__/b.test.ts", "big");
      assertThat(AppGenerator.codeUnderTest("src/__tests__/b.test.ts", files))
          .startsWith("(no app file found by name");
      assertThat(AppGenerator.codeUnderTest("missing.ts", files)).startsWith("(no app file");
    }

    @Test
    @DisplayName("testTask: a new test sees its subject and what the subject uses")
    void testTask() {
      Map<String, String> files = new LinkedHashMap<>();
      files.put(
          "src/main/java/p/service/DepartmentServiceImpl.java",
          "class DepartmentServiceImpl { DepartmentRepository repo; DepartmentDto find(Long id) {} }");
      files.put("src/main/java/p/service/DepartmentService.java", "interface DepartmentService {}");
      files.put(
          "src/main/java/p/repo/DepartmentRepository.java", "interface DepartmentRepository {}");
      files.put("src/main/java/p/dto/DepartmentDto.java", "record DepartmentDto(Long id) {}");
      files.put("src/main/java/p/dto/RoleDto.java", "record RoleDto(Long id) {}");
      String task =
          AppGenerator.testTask("src/test/java/p/service/DepartmentServiceTest.java", files);
      assertThat(task)
          .contains("=== FILE: src/main/java/p/service/DepartmentServiceImpl.java ===")
          .contains("DepartmentRepository.java")
          .contains("DepartmentDto.java")
          .doesNotContain("RoleDto")
          .contains("exactly as they are declared")
          .contains("at most 6 tests, each running a different branch")
          .endsWith(
              "Now write the complete content of: src/test/java/p/service/DepartmentServiceTest.java");
      assertThat(AppGenerator.testSubject("src/pages/__tests__/ListPage.test.tsx"))
          .isEqualTo("ListPage");
      assertThat(AppGenerator.testSubject("src/a/FooTests.java")).isEqualTo("Foo");
      assertThat(AppGenerator.testSubject("src/a/bar.spec.ts")).isEqualTo("bar");
      assertThat(AppGenerator.testTask("src/x.test.ts", files)).contains("(no app file found");
    }

    @Test
    @DisplayName("layerName: the generation layers' names")
    void layerNames() {
      assertThat(AppGenerator.layerName("src/types/models.ts")).isEqualTo("types");
      assertThat(AppGenerator.layerName("src/main/java/p/service/A.java"))
          .isEqualTo("services and hooks");
      assertThat(AppGenerator.layerName("src/test/java/p/ATest.java")).isEqualTo("tests");
      assertThat(AppGenerator.layerName("src/pages/A.tsx")).isEqualTo("pages and other code");
    }

    @Test
    @DisplayName("focus: at most MAX_REPAIR_FILES, new and named files first")
    void focus() {
      List<Action> few = List.of(new Action("a", false));
      assertThat(AppGenerator.focus(few, "", Map.of())).isSameAs(few);
      Map<String, String> files = new java.util.HashMap<>();
      List<Action> many = new java.util.ArrayList<>();
      for (int i = 0; i < 14; i++) {
        files.put("src/F" + i + ".java", "x");
        many.add(new Action("src/F" + i + ".java", false));
      }
      many.add(new Action("new.java", false));
      List<Action> kept = AppGenerator.focus(many, "error in src/F12.java and src/F13.java", files);
      assertThat(kept).hasSize(AppGenerator.MAX_REPAIR_FILES);
      assertThat(kept.subList(0, 3))
          .extracting(Action::path)
          .containsExactly("src/F12.java", "src/F13.java", "new.java");
      assertThat(AppGenerator.focus(many, null, files)).hasSize(AppGenerator.MAX_REPAIR_FILES);
    }

    @Test
    @DisplayName("withoutTemplated: git-agent's own files are left alone unless they fail")
    void withoutTemplated() {
      List<Action> actions =
          List.of(
              new Action("src/main/java/p/service/TaskService.java", false),
              new Action("src/main/java/p/service/TaskRules.java", false),
              new Action("src/main/java/p/Application.java", true),
              new Action("src/main/java/p/config/DataSeeder.java", false),
              new Action("src/main/java/p/service/ProgressService.java", false));
      Set<String> templated =
          Set.of(
              "src/main/java/p/service/TaskService.java",
              "src/main/java/p/Application.java",
              "src/main/java/p/config/DataSeeder.java");
      assertThat(
              AppGenerator.withoutTemplated(
                  actions, templated, Set.of("src/main/java/p/config/DataSeeder.java")))
          .extracting(Action::path)
          .containsExactly(
              "src/main/java/p/service/TaskRules.java",
              "src/main/java/p/config/DataSeeder.java",
              "src/main/java/p/service/ProgressService.java");
      assertThat(AppGenerator.withoutTemplated(actions, Set.of(), Set.of())).isSameAs(actions);
    }

    @Test
    @DisplayName("planLine finds the line naming a path, or falls back to the path")
    void planLine() {
      assertThat(AppGenerator.planLine("1. a.ts — fix it\n2. b.ts — more", "b.ts"))
          .isEqualTo("2. b.ts — more");
      assertThat(AppGenerator.planLine("1. a.ts", "c.ts")).isEqualTo("c.ts");
    }

    @Test
    @DisplayName("packagePath moves a Java source to its package's folder (run 85's misspelling)")
    void packagePath() {
      String source = "package com.example.resumecustomizer.service;\n\nclass ResumeRules {}\n";
      assertThat(
              AppGenerator.packagePath(
                  "src/main/java/com/example/resomizer/service/ResumeRules.java", source))
          .isEqualTo("src/main/java/com/example/resumecustomizer/service/ResumeRules.java");
      assertThat(
              AppGenerator.packagePath(
                  "api/src/test/java/com/x/FooTest.java", "package com.y;\nclass FooTest {}"))
          .isEqualTo("api/src/test/java/com/y/FooTest.java");
      String right = "src/main/java/com/example/resumecustomizer/service/ResumeRules.java";
      assertThat(AppGenerator.packagePath(right, source)).isEqualTo(right);
      assertThat(AppGenerator.packagePath("src/main/java/a/Foo.java", "class Foo {}"))
          .isEqualTo("src/main/java/a/Foo.java");
      assertThat(AppGenerator.packagePath("src/App.tsx", source)).isEqualTo("src/App.tsx");
    }

    @Test
    @DisplayName("slug")
    void slug() {
      assertThat(AppGenerator.slug("  Pet Store!! App ", 30)).isEqualTo("pet-store-app");
      assertThat(AppGenerator.slug("abcdef-ghij", 7)).isEqualTo("abcdef");
      assertThat(AppGenerator.slug("!!!", 10)).isEmpty();
    }

    @Test
    @DisplayName("gitignore: added to empty, merged into partial, unchanged when complete")
    void gitignore() {
      assertThat(AppGenerator.gitignore(""))
          .startsWith("# added by git-agent")
          .contains("build/\n")
          .contains("node_modules/\n");
      String partial = AppGenerator.gitignore("build/\n*.log\n");
      assertThat(partial).startsWith("build/\n*.log\n\n# added by git-agent");
      assertThat(partial.lines().filter("build/"::equals)).hasSize(1);
      String full = String.join("\n", AppGenerator.IGNORED) + "\n";
      assertThat(AppGenerator.gitignore(full)).isEqualTo(full);
    }

    @Test
    @DisplayName("contractProblem")
    void contractProblem() {
      assertThat(AppGenerator.contractProblem("openapi: 3.0.3\npaths:\n  /a: {}\n")).isNull();
      assertThat(AppGenerator.contractProblem("- a\n- b")).isEqualTo("not a YAML mapping");
      assertThat(AppGenerator.contractProblem("paths:\n  /a: {}")).isEqualTo("no openapi version");
      assertThat(AppGenerator.contractProblem("openapi: 3\npaths: {}")).isEqualTo("no paths");
      assertThat(AppGenerator.contractProblem("openapi: 3\npaths: x")).isEqualTo("no paths");
      assertThat(AppGenerator.contractProblem("a: [")).startsWith("invalid YAML");
    }

    @Test
    @DisplayName("isBinary and the bundled Gradle version")
    void misc() {
      assertThat(AppGenerator.isBinary("x/y.PNG")).isTrue();
      assertThat(AppGenerator.isBinary("Makefile")).isFalse();
      assertThat(AppGenerator.gradleVersion()).matches("\\d+(\\.\\d+)+");
    }
  }

  // ── Model-backed parts ────────────────────────────────────────────────────

  @Nested
  @DisplayName("contract, name, stack")
  class ModelBacked {

    @Test
    @DisplayName("contract: valid first time, valid on retry, or empty after two bad answers")
    void contract() {
      assertThat(
              generator(p -> "openapi: 3.0.3\npaths:\n  /api/a: {}", p -> "").contract("d", 9000))
          .isEqualTo("openapi: 3.0.3\npaths:\n  /api/a: {}\n");
      assertThat(plannerPrompts.get(0)).contains("url http://localhost:9000");

      plannerPrompts.clear();
      String retried =
          generator(
                  p -> p.contains("not a valid contract") ? "openapi: 3\npaths:\n  /b: {}" : "nope",
                  p -> "")
              .contract("d", 9000);
      assertThat(retried).isEqualTo("openapi: 3\npaths:\n  /b: {}\n");
      assertThat(plannerPrompts.get(1)).contains("(not a YAML mapping)");

      assertThat(generator(p -> "nope", p -> "").contract("d", 9000)).isEmpty();
    }

    @Test
    @DisplayName("updateContract: UNCHANGED, updated, or kept when the update is invalid")
    void updateContract() {
      String current = "openapi: 3\npaths:\n  /a: {}\n";
      assertThat(generator(p -> "UNCHANGED", p -> "").updateContract("d", "c", current))
          .isEqualTo(current);
      assertThat(
              generator(p -> "openapi: 3\npaths:\n  /b: {}", p -> "")
                  .updateContract("d", "c", current))
          .isEqualTo("openapi: 3\npaths:\n  /b: {}\n");
      assertThat(generator(p -> "bad", p -> "").updateContract("d", "c", current))
          .isEqualTo(current);
    }

    @Test
    @DisplayName("suggestName: the planner's, else the description's words, else 'app'")
    void suggestName() {
      assertThat(generator(p -> "<think>hm</think>\n\nPet Store\nmore", p -> "").suggestName("x"))
          .isEqualTo("pet-store");
      assertThat(generator(p -> "", p -> "").suggestName("A to-do list for teams and more"))
          .isEqualTo("a-to-do-list-for");
      assertThat(generator(p -> "!!", p -> "").suggestName("??")).isEqualTo("app");
    }

    @Test
    @DisplayName("templated and rewritable: CRUD and scaffold sources, but for the coder's files")
    void templatedAndRewritable() {
      AppGenerator g = generator(p -> "", p -> "");
      DomainModel model = DomainModel.parse(DomainModelTest.TASKS);
      Spec api =
          new Spec("Tasks", "shop-api", AppType.BACKEND, 8180, "", "com.example.shop", model);
      Set<String> backend = g.templated(api);
      assertThat(backend)
          .contains(
              "src/main/java/com/example/shop/Application.java",
              "src/main/java/com/example/shop/service/TaskService.java")
          .doesNotContain(
              "src/main/java/com/example/shop/service/TaskRules.java",
              "build.gradle.kts",
              "src/main/resources/application.properties")
          .allMatch(p -> p.endsWith(".java"));
      assertThat(g.rewritable(api, "src/main/java/com/example/shop/service/TaskRules.java"))
          .isTrue();
      assertThat(g.rewritable(api, "src/main/java/com/example/shop/service/TaskService.java"))
          .isFalse();
      Spec web = new Spec("Tasks", "shop-app", AppType.REACT, 8180, "", "com.example.shop", model);
      assertThat(g.templated(web))
          .contains("src/pages/TaskListPage.tsx", "src/main.tsx", "vite.config.ts")
          .doesNotContain(CrudWeb.CUSTOM_ROUTES, CrudWeb.CUSTOM_DASHBOARD, "index.html");
      assertThat(g.rewritable(web, CrudWeb.CUSTOM_ROUTES)).isTrue();
      assertThat(g.rewritable(web, CrudWeb.CUSTOM_DASHBOARD)).isTrue();
      Spec mobile =
          new Spec("Tasks", "shop-app", AppType.REACT_NATIVE, 8180, "", "com.example.shop", model);
      assertThat(g.templated(mobile)).doesNotContain(CrudMobile.CUSTOM_SCREENS).isNotEmpty();
      assertThat(g.rewritable(mobile, CrudMobile.CUSTOM_SCREENS)).isTrue();
      assertThat(g.rewritable(mobile, "src/fields.ts")).isFalse();
      // Without a model nothing is templated or the coder's alone.
      Spec plain = spec(AppType.REACT, "");
      assertThat(g.templated(plain)).isEmpty();
      assertThat(g.rewritable(plain, CrudWeb.CUSTOM_ROUTES)).isFalse();
      assertThat(g.rewritable(spec(AppType.REACT_NATIVE, ""), CrudMobile.CUSTOM_SCREENS)).isFalse();
      assertThat(g.placed(plain, "src/main/java/p/service/x/TaskRules.java"))
          .isEqualTo("src/main/java/p/service/x/TaskRules.java");
      assertThat(g.placed(api, "src/main/java/p/service/x/TaskRules.java"))
          .isEqualTo("src/main/java/com/example/shop/service/TaskRules.java");
    }

    @Test
    @DisplayName("javaPackage from the repo name; starter build files only for a backend")
    void packageAndStarters() {
      assertThat(AppGenerator.javaPackage("company-manager-api"))
          .isEqualTo("com.example.companymanager");
      assertThat(AppGenerator.javaPackage("Shop_2-web")).isEqualTo("com.example.shop2");
      assertThat(AppGenerator.javaPackage("42-api")).isEqualTo("com.example.app42");
      assertThat(AppGenerator.appTitle("team-task-tracker-web")).isEqualTo("Team task tracker");
      assertThat(AppGenerator.appTitle("notes")).isEqualTo("Notes");
      Set<String> templated =
          Set.of(
              "src/main/java/p/service/TaskService.java",
              "src/main/java/p/service/TaskRules.java",
              "src/pages/TaskListPage.tsx",
              CrudWeb.CUSTOM_ROUTES);
      assertThat(
              AppGenerator.crudCovers(
                  templated, "src/main/java/p/service/impl/TaskServiceImpl.java"))
          .isTrue();
      assertThat(AppGenerator.crudCovers(templated, "src/pages/tasks/TaskListPage.tsx")).isTrue();
      assertThat(AppGenerator.crudCovers(templated, "src/main/java/p/service/TaskRules.java"))
          .isFalse();
      assertThat(AppGenerator.crudCovers(templated, CrudWeb.CUSTOM_ROUTES)).isFalse();
      assertThat(AppGenerator.crudCovers(templated, "src/pages/WeekPage.tsx")).isFalse();
      // Run 69: a planned test of a templated screen; the template's own test covers it.
      Set<String> mobile =
          Set.of(
              "app/owners/[id].tsx",
              "src/fields.ts",
              CrudMobile.CUSTOM_SCREENS,
              "src/pages/TaskListPage.tsx");
      assertThat(AppGenerator.crudCovers(mobile, "test/app/owners/[id].test.tsx")).isTrue();
      assertThat(AppGenerator.crudCovers(mobile, "app/owners/[id].test.tsx")).isTrue();
      assertThat(AppGenerator.crudCovers(mobile, "test/src/fields.test.ts")).isTrue();
      assertThat(AppGenerator.crudCovers(mobile, "src/__tests__/pages/TaskListPage.test.tsx"))
          .isTrue();
      assertThat(AppGenerator.crudCovers(mobile, "test/app/vaccinations-due.test.tsx")).isFalse();
      assertThat(AppGenerator.crudCovers(mobile, "test/src/customScreens.test.ts")).isFalse();
      assertThat(AppGenerator.testedPath("test/app/owners/[id].test.tsx"))
          .isEqualTo("app/owners/[id]");
      assertThat(AppGenerator.testedPath("app/owners/[id].tsx")).isNull();
      assertThat(AppGenerator.answerPreview("  I would\n  change   x  "))
          .isEqualTo("; answer (24 chars): I would change x");
      assertThat(AppGenerator.answerPreview("y".repeat(500))).hasSize(322);
      // Run 48: rules (and their tests) planned in a subpackage go to the template's rules file.
      assertThat(AppGenerator.placed(templated, "src/main/java/p/service/task/TaskRules.java"))
          .isEqualTo("src/main/java/p/service/TaskRules.java");
      assertThat(AppGenerator.placed(templated, "src/test/java/p/service/task/TaskRulesTest.java"))
          .isEqualTo("src/test/java/p/service/TaskRulesTest.java");
      assertThat(AppGenerator.placed(templated, "src/test/java/p/service/TaskRulesTest.java"))
          .isEqualTo("src/test/java/p/service/TaskRulesTest.java");
      assertThat(AppGenerator.placed(templated, "src/main/java/p/service/TaskRules.java"))
          .isEqualTo("src/main/java/p/service/TaskRules.java");
      assertThat(AppGenerator.placed(templated, "src/main/java/p/service/ReportService.java"))
          .isEqualTo("src/main/java/p/service/ReportService.java");
      assertThat(AppGenerator.placed(templated, "src/pages/tasks/TaskListPage.tsx"))
          .isEqualTo("src/pages/tasks/TaskListPage.tsx");
      // Files the coder may rewrite are never covered, nor stood for by a namesake elsewhere.
      String rules = "src/main/java/p/service/TaskRules.java";
      assertThat(
              AppGenerator.crudCovers(Set.of(CrudMobile.CUSTOM_SCREENS), CrudMobile.CUSTOM_SCREENS))
          .isFalse();
      assertThat(
              AppGenerator.crudCovers(Set.of(CrudWeb.CUSTOM_DASHBOARD), CrudWeb.CUSTOM_DASHBOARD))
          .isFalse();
      assertThat(AppGenerator.crudCovers(Set.of(rules), "src/main/java/q/TaskRules.java"))
          .isFalse();
      assertThat(AppGenerator.crudCovers(Set.of(CrudWeb.CUSTOM_ROUTES), "src/x/customRoutes.tsx"))
          .isFalse();
      assertThat(AppGenerator.crudCovers(Set.of(CrudMobile.CUSTOM_SCREENS), "lib/customScreens.ts"))
          .isFalse();
      assertThat(
              AppGenerator.crudCovers(Set.of(CrudWeb.CUSTOM_ROUTES), "src/customRoutes.test.tsx"))
          .isFalse();
      assertThat(AppGenerator.crudCovers(Set.of("src/api.ts"), "src/__tests__/api.test.ts"))
          .isTrue();
      assertThat(AppGenerator.crudCovers(Set.of("src/x/api.ts"), "src/__tests__/api.test.ts"))
          .isFalse();
      // Only a rules class is placed: a namesake of another templated file stays where planned.
      assertThat(
              AppGenerator.placed(
                  Set.of("src/main/java/p/service/TaskService.java"),
                  "src/main/java/p/service/x/TaskService.java"))
          .isEqualTo("src/main/java/p/service/x/TaskService.java");
      assertThat(AppGenerator.placed(Set.of(rules), "src/test/java/p/x/TaskRulesTest.kt"))
          .isEqualTo("src/test/java/p/x/TaskRulesTest.kt");
      assertThat(AppGenerator.placed(Set.of(rules), "src/main/java/p/x/TaskRulesTest.java"))
          .isEqualTo("src/main/java/p/x/TaskRulesTest.java");
      assertThat(AppGenerator.javaPackage("---")).isEqualTo("com.example.app");
      AppGenerator g = generator(p -> "", p -> "");
      Map<String, String> starters = g.starterFiles(spec(AppType.BACKEND, ""));
      assertThat(starters)
          .containsKeys(
              "build.gradle.kts",
              "settings.gradle.kts",
              "src/main/resources/application.properties",
              "src/main/java/com/example/shop/Application.java");
      assertThat(starters.get("build.gradle.kts"))
          .contains("id(\"org.springframework.boot\") version \"4.2.0\"")
          .contains("JavaLanguageVersion.of(21)")
          .contains("com.h2database:h2")
          .doesNotContain("jacoco");
      props.getCreateApp().setCoverageMinimum(0.6);
      assertThat(g.starterFiles(spec(AppType.BACKEND, "")).get("build.gradle.kts"))
          .contains("minimum = \"0.6\".toBigDecimal()");
      assertThat(g.starterFiles(spec(AppType.REACT, "")))
          .containsKeys("package.json", "src/main.tsx");
      assertThat(g.starterFiles(spec(AppType.REACT_NATIVE, ""))).containsKey("app.json");
      assertThat(
              g.scaffolded(
                  spec(AppType.BACKEND, ""), "src/main/java/com/example/shop/ShopApplication.java"))
          .isTrue();
      assertThat(g.scaffolded(spec(AppType.REACT, ""), "src/App.tsx")).isFalse();
    }

    @Test
    void anLlmBackendGetsTheChatCompletionsClientAndItsNotes() {
      AppGenerator g = generator(p -> "", p -> "");
      Spec llm =
          new Spec(
              "Calls a chat completions API",
              "shop-api",
              AppType.BACKEND,
              8180,
              "",
              "com.example.shop",
              null,
              null,
              true);
      String client = "src/main/java/com/example/shop/llm/ChatCompletionsClient.java";
      assertThat(g.starterFiles(llm))
          .containsKeys(
              client, "src/test/java/com/example/shop/llm/ChatCompletionsClientTest.java");
      assertThat(g.starterFiles(llm).get(client)).startsWith("package com.example.shop.llm;");
      assertThat(g.starterFiles(spec(AppType.BACKEND, ""))).doesNotContainKey(client);
      assertThat(g.techNotes(llm)).contains("com.example.shop.llm.ChatCompletionsClient");
      assertThat(g.techNotes(spec(AppType.BACKEND, ""))).doesNotContain("ChatCompletionsClient");
      assertThat(
              g.scaffolded(llm, "src/main/java/com/example/shop/client/ChatCompletionsClient.java"))
          .isTrue();
      assertThat(
              g.scaffolded(
                  spec(AppType.BACKEND, ""),
                  "src/main/java/com/example/shop/ChatCompletionsClient.java"))
          .isFalse();
    }

    @Test
    void codeFrameLinesNameTheMainFilesFailedTestsStopIn() {
      String service = "src/main/java/p/service/TailorService.java";
      Map<String, String> files = Map.of(service, "class TailorService {}", "README.md", "");
      String output =
          "FAILED src/test/java/p/service/TailorServiceTest.java TailorServiceTest.ok(): x (at"
              + " p.service.TailorService.tailor(TailorService.java:144))\n"
              + "FAILED … (at p.service.TailorService$Inner.run(TailorService.java:150))\n"
              + "FAILED … (at p.service.TailorServiceTest.ok(TailorServiceTest.java:20))\n"
              + "FAILED … (at p.web.Gone.run(Gone.java:3))\n"
              + "FAILED … (at p.service.TailorService.run(Lambda.java:9))";
      assertThat(AppGenerator.codeFrameLines(output, files, 2))
          .isEqualTo(
              "\n3. "
                  + service
                  + " — the failing tests stop in this code (TailorService.java:144); if what they"
                  + " expect is what the app should do, fix this code, else leave it as it is");
      assertThat(AppGenerator.codeFrameLines("no frames", files, 0)).isEmpty();
      assertThat(AppGenerator.stubbingHint("Strict stubbing argument mismatch. Please check"))
          .contains("any(Object.class)");
      assertThat(AppGenerator.stubbingHint("AssertionFailedError")).isEmpty();
      assertThat(
              AppGenerator.stubbingHint(
                  "Invariant Violation: TurboModuleRegistry.getEnforcing(...): 'DevMenu'"))
          .contains("jest.spyOn(Share, 'share')");
      assertThat(AppGenerator.stubbingHint("mockShare.mockResolvedValue is not a function"))
          .contains("Never jest.mock('react-native'");
    }

    @Test
    @DisplayName("techNotes and buildCommand per type")
    void stack() {
      AppGenerator g = generator(p -> "", p -> "");
      assertThat(g.techNotes(AppType.BACKEND, 9001, "com.example.shop"))
          .contains("package com.example.shop")
          .contains("src/main/java/com/example/shop/")
          .contains("Use Lombok wherever it fits")
          .contains("DTOs stay records")
          .contains("Spring Boot 4.2.0")
          .contains("This is Spring Boot 4, not 3")
          .contains("Java 21")
          .contains("io.spring.dependency-management 1.1.7")
          .contains("server.port=9001")
          .contains("Gradle " + AppGenerator.gradleVersion());
      assertThat(g.techNotes(AppType.BACKEND, 9001, "com.example.shop", "3.5.16"))
          .contains("Spring Boot 3.5.16")
          .doesNotContain("This is Spring Boot 4");
      assertThat(g.techNotes(AppType.REACT, 9001, "p"))
          .contains("http://localhost:9001")
          .contains("Keep styles short")
          // Run 49: a min/required field blocked the submit, and the test typed before the load.
          .contains("<form noValidate onSubmit={submit}>")
          .contains("awaits the loaded data");
      assertThat(g.techNotes(AppType.REACT_NATIVE, 9001, "p"))
          .contains("http://localhost:9001/api");
      assertThat(g.buildCommand(AppType.BACKEND)).startsWith("./gradlew build");
      assertThat(g.buildCommand(AppType.REACT)).contains("vite build");
      assertThat(g.buildCommand(AppType.REACT_NATIVE)).contains("tsc").doesNotContain("vite");
    }

    @Test
    @DisplayName("writeFile: contract, current content and context in the prompt; answer cleaned")
    void writeFile() {
      AppGenerator g = generator(p -> "", p -> "```java\npackage a;\nclass A {}\n```");
      Map<String, String> files = new LinkedHashMap<>(Map.of("B.java", "public class B {}"));
      String out =
          g.writeFile(
              spec(AppType.BACKEND, "openapi: 3\n"),
              "1. A.java",
              files,
              "A.java",
              "Fix A.java",
              "old");
      assertThat(out).isEqualTo("package a;\nclass A {}");
      assertThat(coderPrompts.get(0))
          .contains("API contract (openapi.yaml")
          .contains("Current content of A.java:\nold")
          .contains("--- B.java")
          .contains("Fix A.java")
          .contains("Output ONLY the complete content of A.java");
    }

    @Test
    @DisplayName("writeFile: controllers annotated; frontend imports of the core go to @app/core")
    void writeFileToCore() {
      String controller =
          "package a;\n\n@RestController\n@RequestMapping(\"/api/items\")\npublic class"
              + " ItemController {\n  @GetMapping\n  public List<Item> list() {\n    return"
              + " null;\n  }\n}\n";
      AppGenerator api = generator(p -> "", p -> controller);
      Map<String, String> files = new LinkedHashMap<>();
      assertThat(
              api.writeFile(
                  spec(AppType.BACKEND, ""),
                  "p",
                  files,
                  "src/main/java/a/ItemController.java",
                  "t",
                  null))
          .contains("@Operation(summary = \"List items\")");
      assertThat(api.writeFile(spec(AppType.BACKEND, ""), "p", files, "notes.md", "t", null))
          .doesNotContain("@Operation");
      String page =
          "import { Task } from '../types';\nimport { request } from '../api/client';\n"
              + "export const load = () => request('/api/tasks');\n";
      AppGenerator web = generator(p -> "", p -> page);
      DomainModel model = DomainModel.parse(DomainModelTest.TASKS);
      String path = "src/pages/X.tsx";
      // With a model, the templates' core.
      assertThat(
              web.writeFile(
                  new Spec("d", "t-app", AppType.REACT, 8180, "", "p", model),
                  "p",
                  files,
                  path,
                  "t",
                  null))
          .contains("from '@app/core/types'")
          .contains("request('/tasks')");
      assertThat(
              web.writeFile(
                  new Spec("d", "t-app", AppType.REACT_NATIVE, 8180, "", "p", model),
                  "p",
                  files,
                  path,
                  "t",
                  null))
          .contains("from '@app/core/types'");
      // enhance_app's core as it is on disk.
      assertThat(
              web.writeFile(
                  new Spec(
                      "d",
                      "t-app",
                      AppType.REACT,
                      8180,
                      "",
                      "p",
                      null,
                      Map.of("src/types.ts", "export interface Task {}")),
                  "p",
                  files,
                  path,
                  "t",
                  null))
          .contains("from '@app/core/types'");
      // No core: left as written.
      assertThat(web.writeFile(spec(AppType.REACT, ""), "p", files, path, "t", null))
          .isEqualTo(page.strip());
      assertThat(
              web.writeFile(
                  new Spec("d", "t-api", AppType.BACKEND, 8180, "", "p", model),
                  "p",
                  files,
                  "src/x.ts",
                  "t",
                  null))
          .isEqualTo(page.strip());
    }

    @Test
    @DisplayName("inWorkspace: a frontend folder two levels below a workspace's core")
    void inWorkspace() throws Exception {
      Path ws = tmp.resolve("ws-app");
      Files.createDirectories(ws.resolve(Workspace.CORE_DIR));
      File web = Files.createDirectories(ws.resolve("apps/web")).toFile();
      assertThat(AppGenerator.inWorkspace(spec(AppType.REACT, ""), web)).isTrue();
      assertThat(AppGenerator.inWorkspace(spec(AppType.REACT_NATIVE, ""), web)).isTrue();
      assertThat(AppGenerator.inWorkspace(spec(AppType.BACKEND, ""), web)).isFalse();
      File lone = Files.createDirectories(tmp.resolve("lone/apps/web")).toFile();
      assertThat(AppGenerator.inWorkspace(spec(AppType.REACT, ""), lone)).isFalse();
    }
  }

  // ── Files and repos ───────────────────────────────────────────────────────

  @Nested
  @DisplayName("files")
  class FilesOnDisk {

    @Test
    @DisplayName("addProvidedFiles: wrapper for a backend, contract, .gitignore")
    void provided() throws Exception {
      File repo = tmp.resolve("r").toFile();
      assertThat(repo.mkdirs()).isTrue();
      Files.writeString(repo.toPath().resolve(".gitignore"), "*.log\n");
      AppGenerator g = generator(p -> "", p -> "");
      g.addProvidedFiles(repo, AppType.BACKEND, "openapi: 3\n");
      assertThat(new File(repo, "gradlew").canExecute()).isTrue();
      assertThat(
              Files.readString(repo.toPath().resolve("gradle/wrapper/gradle-wrapper.properties")))
          .contains("distributionUrl");
      assertThat(Files.readString(repo.toPath().resolve("openapi.yaml"))).isEqualTo("openapi: 3\n");
      assertThat(Files.readString(repo.toPath().resolve(".gitignore"))).startsWith("*.log\n");

      File web = tmp.resolve("w").toFile();
      assertThat(web.mkdirs()).isTrue();
      g.addProvidedFiles(web, AppType.REACT, "");
      assertThat(new File(web, "gradlew")).doesNotExist();
      assertThat(new File(web, "openapi.yaml")).doesNotExist();
      assertThat(new File(web, ".gitignore")).isFile();

      File plain = Files.writeString(tmp.resolve("plain"), "x").toFile();
      assertThatThrownBy(() -> g.addProvidedFiles(plain, AppType.REACT, ""))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("Cannot write provided files");
    }

    @Test
    @DisplayName("readFiles: tracked UTF-8 text only")
    void readFiles() throws Exception {
      File repo = tmp.resolve("repo").toFile();
      assertThat(repo.mkdirs()).isTrue();
      Path r = repo.toPath();
      Files.writeString(r.resolve("A.java"), "class A {}");
      Files.writeString(r.resolve("package-lock.json"), "{}");
      Files.writeString(r.resolve("openapi.yaml"), "openapi: 3");
      Files.write(r.resolve("logo.png"), new byte[] {1, 2});
      Files.write(r.resolve("latin1.txt"), new byte[] {(byte) 0xE9, (byte) 0xFF});
      Files.writeString(r.resolve("big.txt"), "x".repeat(AppGenerator.MAX_FILE_CHARS + 1));
      Files.writeString(r.resolve("untracked.txt"), "u");
      git.run(repo, "init", "--quiet", "-b", "main");
      git.run(
          repo,
          "add",
          "A.java",
          "package-lock.json",
          "openapi.yaml",
          "logo.png",
          "latin1.txt",
          "big.txt");
      git.run(repo, "commit", "--quiet", "-m", "x");
      Files.delete(r.resolve("A.java"));
      Files.writeString(r.resolve("B.ts"), "b");
      git.run(repo, "add", "B.ts");

      Map<String, String> files = generator(p -> "", p -> "").readFiles(repo);
      assertThat(files).containsOnlyKeys("B.ts");
    }

    @Test
    @DisplayName("writeFiles and delete stay inside the repo")
    void writeAndDelete() throws Exception {
      File repo = tmp.resolve("wd").toFile();
      Map<String, String> files = new LinkedHashMap<>();
      files.put("a/b.txt", "x");
      files.put("../escape.txt", "x");
      assertThat(AppGenerator.writeFiles(files, repo)).isEqualTo(1);
      assertThat(Files.readString(repo.toPath().resolve("a/b.txt"))).isEqualTo("x\n");
      assertThat(AppGenerator.delete(repo, "a/b.txt")).isTrue();
      assertThat(AppGenerator.delete(repo, "a/b.txt")).isFalse();
      assertThat(AppGenerator.delete(repo, "../escape.txt")).isFalse();
      assertThat(AppGenerator.delete(repo, "a")).isTrue();
    }

    @Test
    @DisplayName("writeFiles deletes a file whose content is null (a fix that moved it)")
    void writeFilesDeletesNull() throws Exception {
      File repo = tmp.resolve("wn").toFile();
      AppGenerator.writeFiles(Map.of("src/a.ts", "x"), repo);
      Map<String, String> moved = new LinkedHashMap<>();
      moved.put("src/a.ts", null);
      moved.put("src/a.tsx", "x");
      assertThat(AppGenerator.writeFiles(moved, repo)).isEqualTo(1);
      assertThat(repo.toPath().resolve("src/a.ts")).doesNotExist();
      assertThat(repo.toPath().resolve("src/a.tsx")).exists();
    }
  }

  // ── Build and repair ──────────────────────────────────────────────────────

  @Nested
  @DisplayName("buildAndRepair")
  class BuildAndRepair {

    File repo;
    Map<String, String> files;

    @BeforeEach
    void repo() throws Exception {
      repo = tmp.resolve("app").toFile();
      assertThat(repo.mkdirs()).isTrue();
      Files.writeString(repo.toPath().resolve("bad.txt"), "bad");
      files = new LinkedHashMap<>(Map.of("bad.txt", "bad"));
    }

    @Test
    @DisplayName("disabled → skipped")
    void disabled() {
      props.getCreateApp().setBuildEnabled(false);
      BuildOutcome out =
          generator(p -> "", p -> "").buildAndRepair(spec(AppType.BACKEND, ""), "", repo, files);
      assertThat(out.result().status()).isEqualTo(BuildVerifier.Status.SKIPPED);
      assertThat(out.report()).startsWith("**Build check:** skipped");
    }

    @Test
    @DisplayName("Java files the build reformatted (Spotless) are read back")
    void readsBackReformattedJava() throws Exception {
      Files.createDirectories(repo.toPath().resolve("src/main/java"));
      Files.writeString(repo.toPath().resolve("src/main/java/A.java"), "class A {}");
      Files.writeString(repo.toPath().resolve("b.txt"), "b");
      files.put("src/main/java/A.java", "class A {}");
      files.put("b.txt", "b");
      files.put("src/main/java/Gone.java", "class Gone {}");
      props
          .getCreateApp()
          .setBackendBuildCommand(
              "printf 'class A {\\n}\\n' > src/main/java/A.java && printf c > b.txt");
      generator(p -> "", p -> "").buildAndRepair(spec(AppType.BACKEND, ""), "", repo, files);
      // The model's next round sees the lines the build's errors count.
      assertThat(files.get("src/main/java/A.java")).isEqualTo("class A {\n}\n");
      assertThat(files.get("b.txt")).isEqualTo("b");
      assertThat(files.get("src/main/java/Gone.java")).isEqualTo("class Gone {}");
    }

    @Test
    @DisplayName("passes first time → no repair")
    void passes() {
      props.getCreateApp().setBackendBuildCommand("true");
      BuildOutcome out =
          generator(p -> "", p -> "").buildAndRepair(spec(AppType.BACKEND, ""), "", repo, files);
      assertThat(out.result().status()).isEqualTo(BuildVerifier.Status.PASSED);
      assertThat(out.rounds()).isZero();
      assertThat(out.report()).isEqualTo("**Build check:** passed  \n");
      assertThat(plannerPrompts).isEmpty();
    }

    private static final String OPTIONAL_BUILD =
        "dependencies {\n"
            + "    implementation(\"org.springframework.boot:spring-boot-starter-webmvc\")\n"
            + "    // git-agent:optional start — just in case\n"
            + "    implementation(\"org.springframework.boot:spring-boot-starter-restclient\")\n"
            + "    implementation(\"org.springframework.boot:spring-boot-starter-cache\")\n"
            + "    implementation(\"org.springframework.boot:spring-boot-starter-mail\")\n"
            + "    // git-agent:optional end\n"
            + "}\n";

    private void optionalBuild(String command) throws Exception {
      Files.writeString(repo.toPath().resolve("build.gradle.kts"), OPTIONAL_BUILD);
      files.put("build.gradle.kts", OPTIONAL_BUILD);
      files.put("src/main/java/p/Llm.java", "class Llm { RestClient client; }");
      props.getCreateApp().setBackendBuildCommand(command);
    }

    @Test
    @DisplayName("git-agent#28: a passing backend loses the optional dependencies it doesn't use")
    void prunesUnusedOptionalDependencies() throws Exception {
      optionalBuild("true");
      BuildOutcome out =
          generator(p -> "", p -> "").buildAndRepair(spec(AppType.BACKEND, ""), "", repo, files);
      String build = Files.readString(repo.toPath().resolve("build.gradle.kts"));
      assertThat(build).isEqualTo(files.get("build.gradle.kts"));
      assertThat(build)
          .contains("starter-restclient")
          .doesNotContain("starter-cache")
          .doesNotContain("starter-mail")
          .contains("git-agent:optional start");
      assertThat(out.report())
          .isEqualTo(
              "**Build check:** passed  \n\n**Optional dependencies:** kept"
                  + " spring-boot-starter-restclient (the code uses them); removed"
                  + " spring-boot-starter-cache, spring-boot-starter-mail (unused; the build passes"
                  + " without them)\n");
    }

    @Test
    @DisplayName("git-agent#28: one the build needs after all is kept, the others go one at a time")
    void keepsWhatTheBuildNeeds() throws Exception {
      optionalBuild("grep -q starter-cache build.gradle.kts");
      BuildOutcome out =
          generator(p -> "", p -> "").buildAndRepair(spec(AppType.BACKEND, ""), "", repo, files);
      assertThat(files.get("build.gradle.kts")).contains("starter-cache").doesNotContain("mail");
      assertThat(Files.readString(repo.toPath().resolve("build.gradle.kts")))
          .isEqualTo(files.get("build.gradle.kts"));
      assertThat(out.dependencies())
          .contains("kept spring-boot-starter-cache (the build fails without them)")
          .contains("removed spring-boot-starter-mail");
    }

    @Test
    @DisplayName("git-agent#28: a lone unused one the build needs stays; a web app isn't pruned")
    void loneNeededAndWebApps() throws Exception {
      optionalBuild("grep -q starter-mail build.gradle.kts");
      files.put("src/main/java/p/Cached.java", "@EnableCaching class Cached {}");
      BuildOutcome out =
          generator(p -> "", p -> "").buildAndRepair(spec(AppType.BACKEND, ""), "", repo, files);
      assertThat(files.get("build.gradle.kts")).isEqualTo(OPTIONAL_BUILD);
      assertThat(out.dependencies())
          .isEqualTo(
              "kept spring-boot-starter-restclient, spring-boot-starter-cache (the code uses"
                  + " them); kept spring-boot-starter-mail (the build fails without them)");
      props.getCreateApp().setWebBuildCommand("true");
      BuildOutcome web =
          generator(p -> "", p -> "").buildAndRepair(spec(AppType.REACT, ""), "", repo, files);
      assertThat(web.dependencies()).isEmpty();
    }

    @Test
    @DisplayName("git-agent#28: a build file without the block, or none at all, is left alone")
    void noBlock() throws Exception {
      props.getCreateApp().setBackendBuildCommand("true");
      files.put("build.gradle.kts", "dependencies {\n}\n");
      AppGenerator g = generator(p -> "", p -> "");
      assertThat(g.buildAndRepair(spec(AppType.BACKEND, ""), "", repo, files).dependencies())
          .isEmpty();
      files.remove("build.gradle.kts");
      assertThat(g.buildAndRepair(spec(AppType.BACKEND, ""), "", repo, files).dependencies())
          .isEmpty();
    }

    @Test
    @DisplayName("fails, then the planner's fixes (write and delete) make it pass")
    void repaired() throws Exception {
      props
          .getCreateApp()
          .setWebBuildCommand(
              "test -f good.txt && test ! -f bad.txt || { echo missing good.txt; exit 1; }");
      AppGenerator g =
          generator(
              p ->
                  "1. good.txt — create it\n2. DELETE bad.txt — unused\n3. DELETE nothing.txt — gone",
              p -> "good");
      BuildOutcome out = g.buildAndRepair(spec(AppType.REACT, ""), "plan", repo, files);
      assertThat(out.result().status()).isEqualTo(BuildVerifier.Status.PASSED);
      assertThat(out.rounds()).isEqualTo(1);
      assertThat(out.touched()).containsExactly("good.txt", "bad.txt");
      assertThat(files).containsOnlyKeys("good.txt");
      assertThat(Files.readString(repo.toPath().resolve("good.txt"))).isEqualTo("good\n");
      assertThat(plannerPrompts.get(0)).contains("missing good.txt").contains("bad.txt");
      assertThat(coderPrompts.get(0))
          .contains("The build failed")
          .contains("Fix for this file: 1. good.txt — create it")
          .contains("Write the complete corrected content of: good.txt");
      assertThat(out.report())
          .isEqualTo(
              "**Build check:** passed after 1 repair round (`good.txt` `bad.txt`)  \n\n"
                  + "Repair rounds:\n"
                  + "- first build: compiles; a build step fails\n"
                  + "- round 1 (3 files): passes\n");
    }

    @Test
    @DisplayName("only tests fail → no planner; the test is fixed against the code it uses")
    void testsOnly() throws Exception {
      Path test = repo.toPath().resolve("src/test/java/p/FooTest.java");
      Files.createDirectories(test.getParent());
      Files.writeString(test, "bad");
      files.put("src/test/java/p/FooTest.java", "class FooTest { FooService s; }");
      files.put("src/main/java/p/FooService.java", "interface FooService { int listAll(); }");
      props
          .getCreateApp()
          .setBackendBuildCommand(
              "grep -q good src/test/java/p/FooTest.java"
                  + " || { echo \"$PWD/src/test/java/p/FooTest.java:3: error: cannot find\"; exit 1; }");
      AppGenerator g = generator(p -> "1. bad.txt — planner must not run", p -> "good");
      BuildOutcome out = g.buildAndRepair(spec(AppType.BACKEND, ""), "plan", repo, files);
      assertThat(out.result().status()).isEqualTo(BuildVerifier.Status.PASSED);
      assertThat(out.touched()).containsExactly("src/test/java/p/FooTest.java");
      assertThat(plannerPrompts).isEmpty();
      assertThat(coderPrompts.get(0))
          .contains("every error is in a test")
          .contains("interface FooService { int listAll(); }")
          .contains("Write the complete corrected content of: src/test/java/p/FooTest.java");
    }

    @Test
    @DisplayName(
        "a tests-only round that didn't help → the next may fix the code the tests stop in")
    void testsOnly_stalledOpensTheCodeUnderTest() throws Exception {
      String test = "src/test/java/p/FooTest.java";
      String service = "src/main/java/p/FooService.java";
      Files.createDirectories(repo.toPath().resolve("src/test/java/p"));
      Files.createDirectories(repo.toPath().resolve("src/main/java/p"));
      Files.writeString(repo.toPath().resolve(test), "bad");
      Files.writeString(repo.toPath().resolve(service), "broken");
      files.put(test, "class FooTest { FooService s; }");
      files.put(service, "class FooService { int run() { return 0; } }");
      props
          .getCreateApp()
          .setBackendBuildCommand(
              "grep -q fixed src/main/java/p/FooService.java || { echo \"$PWD/"
                  + test
                  + ":3: error: Strict stubbing argument mismatch (at p.FooService.run(FooService.java:7))\";"
                  + " exit 1; }");
      AppGenerator g =
          generator(
              p -> "1. bad.txt — planner must not run",
              p ->
                  p.contains("Write the complete corrected content of: " + service)
                      ? "class FooService { int run() { return 1; } } // fixed"
                      : "class FooTest { FooService s; }");
      BuildOutcome out = g.buildAndRepair(spec(AppType.BACKEND, ""), "plan", repo, files);
      assertThat(out.result().status()).isEqualTo(BuildVerifier.Status.PASSED);
      assertThat(plannerPrompts).isEmpty();
      assertThat(coderPrompts.get(0))
          .contains("every error is in a test")
          .contains("means a stub's arguments don't match")
          .doesNotContain("the failing tests stop in this code");
      assertThat(coderPrompts)
          .anySatisfy(
              p ->
                  assertThat(p)
                      .contains("the failing tests stop in this code (FooService.java:7)")
                      .contains("Write the complete corrected content of: " + service));
      assertThat(files.get(service)).contains("// fixed");
    }

    @Test
    @DisplayName("only the coverage gate fails → no planner; tests are written for untested files")
    void coverageGate() throws Exception {
      Files.createDirectories(repo.toPath().resolve("src/pages"));
      files.remove("bad.txt");
      files.put("src/pages/RolesPage.tsx", "export function RolesPage() { return 1; }");
      files.put("src/pages/HomePage.tsx", "export function HomePage() { return 2; }");
      files.put("src/pages/HomePage.test.tsx", "import { HomePage } from './HomePage';");
      props
          .getCreateApp()
          .setWebBuildCommand(
              "test -f src/pages/RolesPage.test.tsx || { echo ' Test Files  1 passed (1)';"
                  + " echo 'ERROR: Coverage for lines (40%) does not meet global threshold (60%)';"
                  + " exit 1; }");
      AppGenerator g = generator(p -> "1. bad.txt — planner must not run", p -> "it('renders');");
      BuildOutcome out = g.buildAndRepair(spec(AppType.REACT, ""), "plan", repo, files);
      assertThat(out.result().status()).isEqualTo(BuildVerifier.Status.PASSED);
      assertThat(out.touched()).containsExactly("src/pages/RolesPage.test.tsx");
      assertThat(plannerPrompts).isEmpty();
      assertThat(coderPrompts.get(0))
          .contains("Write the tests for it")
          .contains("export function RolesPage() { return 1; }")
          .contains("Now write the complete content of: src/pages/RolesPage.test.tsx");
      assertThat(out.report())
          .contains("- first build: all tests pass; coverage is 20 points short")
          .contains("- round 1 (coverage, new tests: 1 file): passes");
    }

    @Test
    @DisplayName("a coverage round keeps the new tests that pass and drops those that fail")
    void coverageGate_dropsFailingNewTests() throws Exception {
      Files.createDirectories(repo.toPath().resolve("src/pages"));
      files.remove("bad.txt");
      files.put("src/pages/RolesPage.tsx", "export function RolesPage() { return 1; }");
      files.put("src/pages/TeamPage.tsx", "export function TeamPage() { return 22; }");
      files.put("src/pages/HomePage.test.tsx", "import { HomePage } from './HomePage';");
      props.getCreateApp().setRepairRounds(1);
      props
          .getCreateApp()
          .setWebBuildCommand(
              "if test -f src/pages/TeamPage.test.tsx; then"
                  + " echo ' FAIL  src/pages/TeamPage.test.tsx > TeamPage > renders'; exit 1;"
                  + " elif test -f src/pages/RolesPage.test.tsx; then exit 0;"
                  + " else echo 'ERROR: Coverage for lines (40%) does not meet global threshold"
                  + " (60%)'; exit 1; fi");
      BuildOutcome out =
          generator(p -> "planner must not run", p -> "it('renders');")
              .buildAndRepair(spec(AppType.REACT, ""), "plan", repo, files);
      assertThat(out.result().status()).isEqualTo(BuildVerifier.Status.PASSED);
      assertThat(files).containsKey("src/pages/RolesPage.test.tsx");
      assertThat(files).doesNotContainKey("src/pages/TeamPage.test.tsx");
      assertThat(repo.toPath().resolve("src/pages/TeamPage.test.tsx")).doesNotExist();
      assertThat(out.report())
          .contains(
              "- round 1 (coverage, new tests: 2 files): passes — kept 1 of 2 new tests (dropped"
                  + " the failing src/pages/TeamPage.test.tsx)");
    }

    @Test
    @DisplayName("a coverage round's one new test file keeps its passing cases (run 87)")
    void coverageGate_dropsFailingCases() throws Exception {
      Files.createDirectories(repo.toPath().resolve("src/pages"));
      files.remove("bad.txt");
      files.put("src/pages/RolesPage.tsx", "export function RolesPage() { return 1; }");
      files.put("src/pages/HomePage.test.tsx", "import { HomePage } from './HomePage';");
      props.getCreateApp().setRepairRounds(1);
      props
          .getCreateApp()
          .setWebBuildCommand(
              "if grep -q breaks src/pages/RolesPage.test.tsx 2>/dev/null; then"
                  + " echo '   × breaks 1015ms'; exit 1;"
                  + " elif test -f src/pages/RolesPage.test.tsx; then exit 0;"
                  + " else echo 'ERROR: Coverage for lines (40%) does not meet global threshold"
                  + " (60%)'; exit 1; fi");
      BuildOutcome out =
          generator(
                  p -> "planner must not run",
                  p -> "it('renders', () => {});\nit('breaks', () => { f(')'); });\n")
              .buildAndRepair(spec(AppType.REACT, ""), "plan", repo, files);
      assertThat(out.result().status()).isEqualTo(BuildVerifier.Status.PASSED);
      assertThat(files.get("src/pages/RolesPage.test.tsx"))
          .contains("it('renders'")
          .doesNotContain("breaks");
      assertThat(out.report())
          .contains(
              "- round 1 (coverage, new tests: 1 file): passes — dropped 1 failing new test"
                  + " case(s), kept the rest");
    }

    @Test
    @DisplayName("rounds that can't fix a failing test case → the case is dropped if then passes")
    void dropsUnfixedCases() throws Exception {
      Files.createDirectories(repo.toPath().resolve("src/pages"));
      files.remove("bad.txt");
      String test = "src/pages/RolesPage.test.tsx";
      String content = "it('renders', () => {});\nit('hangs', () => { wait(); });\n";
      files.put(test, content);
      Files.writeString(repo.toPath().resolve(test), content);
      props.getCreateApp().setRepairRounds(1);
      props
          .getCreateApp()
          .setWebBuildCommand(
              "if grep -q hangs "
                  + test
                  + "; then echo 'FAIL "
                  + test
                  + "';"
                  + " echo '  ● RolesPage › hangs'; exit 1; fi");
      BuildOutcome out =
          generator(p -> "planner must not run", p -> content)
              .buildAndRepair(spec(AppType.REACT, ""), "plan", repo, files);
      assertThat(out.result().status()).isEqualTo(BuildVerifier.Status.PASSED);
      assertThat(files.get(test)).contains("it('renders'").doesNotContain("hangs");
      assertThat(out.report())
          .contains(
              "- after round 1: dropped 1 failing test case(s) the rounds couldn't fix (hangs):"
                  + " passes");

      files.put(test, content);
      Files.writeString(repo.toPath().resolve(test), content);
      props.getCreateApp().setDropFailingTests(false);
      out =
          generator(p -> "planner must not run", p -> content)
              .buildAndRepair(spec(AppType.REACT, ""), "plan", repo, files);
      assertThat(out.result().status()).isEqualTo(BuildVerifier.Status.FAILED);
      assertThat(files.get(test)).contains("hangs");
    }

    @Test
    @DisplayName("a test suite that fails to run names no case → its file goes if then passes")
    void dropsSuiteThatFailsToRun() throws Exception {
      Files.createDirectories(repo.toPath().resolve("test"));
      files.remove("bad.txt");
      String test = "test/tailor.test.tsx";
      String content = "jest.mock('react-native', () => ({}));\nit('renders', () => {});\n";
      files.put(test, content);
      Files.writeString(repo.toPath().resolve(test), content);
      props.getCreateApp().setRepairRounds(1);
      props
          .getCreateApp()
          .setWebBuildCommand(
              "if test -f "
                  + test
                  + "; then echo 'FAIL "
                  + test
                  + "';"
                  + " echo '  ● Test suite failed to run'; exit 1; fi");
      BuildOutcome out =
          generator(p -> "planner must not run", p -> content)
              .buildAndRepair(spec(AppType.REACT, ""), "plan", repo, files);
      assertThat(out.result().status()).isEqualTo(BuildVerifier.Status.PASSED);
      assertThat(files).doesNotContainKey(test);
      assertThat(out.report())
          .contains(
              "- after round 1: dropped the test file(s) that still failed (" + test + "): passes");
    }

    @Test
    @DisplayName("a test file named only in a warning keeps its passing cases (run 91)")
    void dropKeepsFilesNamedOnlyInWarnings() throws Exception {
      Files.createDirectories(repo.toPath().resolve("src/pages"));
      files.remove("bad.txt");
      String a = "src/pages/A.test.tsx";
      String b = "src/pages/B.test.tsx";
      String content = "it('renders', () => {});\nit('breaks', () => { f(); });\n";
      String other = "it('works', () => {});\n";
      files.put(a, content);
      files.put(b, other);
      Files.writeString(repo.toPath().resolve(a), content);
      Files.writeString(repo.toPath().resolve(b), other);
      props.getCreateApp().setRepairRounds(1);
      props
          .getCreateApp()
          .setWebBuildCommand(
              "test -f "
                  + b
                  + " || exit 1; if grep -q breaks "
                  + a
                  + "; then"
                  + " echo 'stderr | "
                  + b
                  + " > B > works'; echo ' FAIL  "
                  + a
                  + " > A > breaks';"
                  + " exit 1; fi");
      BuildOutcome out =
          generator(p -> "planner must not run", p -> content)
              .buildAndRepair(spec(AppType.REACT, ""), "plan", repo, files);
      assertThat(out.result().status()).isEqualTo(BuildVerifier.Status.PASSED);
      assertThat(files.get(b)).isEqualTo(other);
      assertThat(files.get(a)).doesNotContain("breaks");
    }

    @Test
    @DisplayName("failing names that match no case in the files → nothing is dropped")
    void dropFindsNoCase() throws Exception {
      Files.createDirectories(repo.toPath().resolve("src/pages"));
      files.remove("bad.txt");
      String a = "src/pages/A.test.tsx";
      String content = "it('renders', () => {});\n";
      files.put(a, content);
      Files.writeString(repo.toPath().resolve(a), content);
      props.getCreateApp().setRepairRounds(1);
      props.getCreateApp().setWebBuildCommand("echo ' FAIL  " + a + " > A > ghost'; exit 1");
      BuildOutcome out =
          generator(p -> "planner must not run", p -> content)
              .buildAndRepair(spec(AppType.REACT, ""), "plan", repo, files);
      assertThat(out.result().status()).isEqualTo(BuildVerifier.Status.FAILED);
      assertThat(files).containsKey(a);
      assertThat(out.report()).doesNotContain("dropped");
    }

    @Test
    @DisplayName("dropping the failing cases doesn't make the build pass → they stay")
    void keepsCasesWhenDropDoesNotPass() throws Exception {
      Files.createDirectories(repo.toPath().resolve("src/pages"));
      files.remove("bad.txt");
      String test = "src/pages/RolesPage.test.tsx";
      String content = "it('renders', () => {});\nit('hangs', () => { wait(); });\n";
      files.put(test, content);
      Files.writeString(repo.toPath().resolve(test), content);
      props.getCreateApp().setRepairRounds(1);
      props
          .getCreateApp()
          .setWebBuildCommand("echo 'FAIL " + test + "'; echo '  ● RolesPage › hangs'; exit 1");
      BuildOutcome out =
          generator(p -> "planner must not run", p -> content)
              .buildAndRepair(spec(AppType.REACT, ""), "plan", repo, files);
      assertThat(out.result().status()).isEqualTo(BuildVerifier.Status.FAILED);
      assertThat(files.get(test)).contains("hangs");
      assertThat(out.report()).doesNotContain("dropped");
    }

    @Test
    @DisplayName("coverage short and every file tested → the round stops")
    void coverageGate_nothingUntested() {
      files.remove("bad.txt");
      files.put("src/a.ts", "export const a = 1;");
      files.put("src/a.test.ts", "import { a } from './a';");
      props
          .getCreateApp()
          .setWebBuildCommand(
              "echo 'ERROR: Coverage for lines (40%) does not meet global threshold (60%)'; exit 1");
      BuildOutcome out =
          generator(p -> "planner must not run", p -> "coder must not run")
              .buildAndRepair(spec(AppType.REACT, ""), "plan", repo, files);
      assertThat(out.result().status()).isEqualTo(BuildVerifier.Status.FAILED);
      assertThat(plannerPrompts).isEmpty();
      assertThat(out.report()).contains("round 1: no file to change; stopped");
    }

    @Test
    @DisplayName("a package off the npm allowlist isn't added, and the report says so")
    void packageOffTheAllowlist() throws Exception {
      files.remove("bad.txt");
      files.put("package.json", "{\"dependencies\": {}}");
      Files.writeString(repo.toPath().resolve("package.json"), "{\"dependencies\": {}}");
      props.getCreateApp().setRepairRounds(1);
      props
          .getCreateApp()
          .setWebBuildCommand(
              "echo \"src/a.ts(1,8): error TS2307: Cannot find module 'left-pad' or its\"; exit 1");
      BuildOutcome out =
          generator(p -> "nothing to list", p -> "x")
              .buildAndRepair(spec(AppType.REACT, ""), "plan", repo, files);
      assertThat(out.result().status()).isEqualTo(BuildVerifier.Status.FAILED);
      assertThat(files.get("package.json")).doesNotContain("left-pad");
      assertThat(out.report())
          .contains(
              "round 1, not fixed without a model: package.json: did not add left-pad (imported,"
                  + " not listed): not on git-agent.create-app.npm-allowlist");
    }

    @Test
    @DisplayName(
        "repair rounds rewrite files with the repair coder, first-pass files with the coder")
    void repairsUseRepairCoder() throws Exception {
      Files.createDirectories(repo.toPath().resolve("src"));
      Files.writeString(repo.toPath().resolve("src/a.ts"), "x");
      files.put("src/a.ts", "x");
      props.getCreateApp().setRepairRounds(1);
      props
          .getCreateApp()
          .setWebBuildCommand(
              "grep -q fixed src/a.ts || { echo 'src/a.ts(1,1): error TS1: bad'; exit 1; }");
      List<String> repairPrompts = new ArrayList<>();
      AppGenerator g =
          new AppGenerator(
              git,
              props,
              new BuildVerifier(props),
              GitFixture.model(p -> "1. src/a.ts — fix"),
              GitFixture.model(p -> "first-pass coder must not repair"),
              GitFixture.model(
                  p -> {
                    repairPrompts.add(p);
                    return "const fixed = 1;";
                  }),
              GitFixture.model(p -> "escalation must not run"));
      BuildOutcome out = g.buildAndRepair(spec(AppType.REACT, ""), "plan", repo, files);
      assertThat(out.result().status()).isEqualTo(BuildVerifier.Status.PASSED);
      assertThat(repairPrompts).hasSize(1);
      assertThat(files.get("src/a.ts")).isEqualTo("const fixed = 1;");
    }

    @Test
    @DisplayName("a repair coder that answers nothing (all thinking) falls back to the plain coder")
    void emptyRepairAnswerFallsBackToCoder() throws Exception {
      // Run 101: the thinking repair coder used its whole num_predict thinking and answered "",
      // for the edits and again for the whole file (about 7 minutes each).
      String path = "src/a.ts";
      String longFile =
          String.join("\n", java.util.Collections.nCopies(45, "const keep = 1;"))
              + "\nconst x = BAD;\n";
      List<String> repairPrompts = new ArrayList<>();
      for (String current : List.of(longFile, "const y = BAD;")) {
        files.put(path, current);
        repairPrompts.clear();
        AppGenerator g =
            new AppGenerator(
                git,
                props,
                new BuildVerifier(props),
                GitFixture.model(p -> ""),
                GitFixture.model(p -> "const fixed = 2;"),
                GitFixture.model(
                    p -> {
                      repairPrompts.add(p);
                      return "";
                    }),
                GitFixture.model(p -> "escalation must not run"));
        assertThat(g.fixFile(spec(AppType.REACT, ""), "plan", files, path, "bad x"))
            .isEqualTo("const fixed = 2;");
        assertThat(repairPrompts).hasSize(1);
      }
    }

    @Test
    @DisplayName("a repair-coder call that fails (a timeout) falls back to the plain coder")
    void failedRepairCallFallsBackToCoder() throws Exception {
      Files.createDirectories(repo.toPath().resolve("src"));
      Files.writeString(repo.toPath().resolve("src/a.ts"), "x");
      files.put("src/a.ts", "x");
      props.getCreateApp().setRepairRounds(1);
      props
          .getCreateApp()
          .setWebBuildCommand(
              "grep -q fixed src/a.ts || { echo 'src/a.ts(1,1): error TS1: bad'; exit 1; }");
      AppGenerator g =
          new AppGenerator(
              git,
              props,
              new BuildVerifier(props),
              GitFixture.model(p -> "1. src/a.ts — fix"),
              GitFixture.model(p -> "const fixed = 2;"),
              GitFixture.model(
                  p -> {
                    throw new IllegalStateException("request timed out");
                  }),
              GitFixture.model(p -> "escalation must not run"));
      BuildOutcome out = g.buildAndRepair(spec(AppType.REACT, ""), "plan", repo, files);
      assertThat(out.result().status()).isEqualTo(BuildVerifier.Status.PASSED);
      assertThat(files.get("src/a.ts")).isEqualTo("const fixed = 2;");
    }

    @Test
    @DisplayName("withoutRepeatedMembers: a method written again after the class closed goes")
    void repeatedMembers() {
      // Run 102: the class closed, then check(...) came again with another "}".
      List<String> file =
          List.of(
              "package a;",
              "public class Rules {",
              "  public void check(A before, A after) {",
              "    run();",
              "  }",
              "}",
              "",
              "public void check(A before, A after) {",
              "    run();",
              "  }",
              "}");
      assertThat(AppGenerator.withoutRepeatedMembers(file)).isEqualTo(file.subList(0, 6));
      assertThat(AppGenerator.singleFile("src/main/java/a/Rules.java", String.join("\n", file)))
          .isEqualTo(String.join("\n", file.subList(0, 6)));
      // A method the class doesn't have, a second type, a brace at the end or none: kept.
      List<String> other =
          List.of("class A {", "  void a() {", "  }", "}", "public void b() {", "}");
      assertThat(AppGenerator.withoutRepeatedMembers(other)).isEqualTo(other);
      List<String> second =
          List.of("class A {", "  public void a() {", "  }", "}", "public class a() {", "}");
      assertThat(AppGenerator.withoutRepeatedMembers(second)).isEqualTo(second);
      List<String> field = List.of("class A {", "  int a;", "}", "", "int x;");
      assertThat(AppGenerator.withoutRepeatedMembers(field)).isEqualTo(field);
      List<String> end = List.of("class A {", "}", "");
      assertThat(AppGenerator.withoutRepeatedMembers(end)).isEqualTo(end);
      List<String> open = List.of("class A {", "  }");
      assertThat(AppGenerator.withoutRepeatedMembers(open)).isEqualTo(open);
    }

    @Test
    @DisplayName("withoutLeadingScriptProse: a script answer's sentence before its imports goes")
    void leadingScriptProse() {
      // Run 99: a web test's repair answer began with a sentence (TS1434 at 1:1).
      List<String> answer =
          List.of(
              "Here is the corrected test file with the mocks fixed:",
              "",
              "```ts",
              "import { a } from './a';",
              "",
              "describe('a', () => {});");
      assertThat(AppGenerator.withoutLeadingScriptProse(answer))
          .containsExactly("import { a } from './a';", "", "describe('a', () => {});");
      // A comment, a directive or code before the imports stays, and so does a file with none.
      for (String head :
          List.of("// a test", "/**", "'use client';", "vi.mock('./a');", "const x = 1;")) {
        List<String> kept = List.of(head, "import { a } from './a';");
        assertThat(AppGenerator.withoutLeadingScriptProse(kept)).isEqualTo(kept);
      }
      List<String> bare = List.of("Some words", "const a = 1;");
      assertThat(AppGenerator.withoutLeadingScriptProse(bare)).isEqualTo(bare);
      List<String> blankOnly = List.of("", "```", "export const a = 1;");
      assertThat(AppGenerator.withoutLeadingScriptProse(blankOnly)).isEqualTo(blankOnly);
      List<String> top = List.of("import a from 'a';", "a();");
      assertThat(AppGenerator.withoutLeadingScriptProse(top)).isEqualTo(top);
      assertThat(
              AppGenerator.singleFile(
                  "src/a.test.ts", "I fixed the mocks.\n\nimport { a } from './a';\n\na();\n"))
          .isEqualTo("import { a } from './a';\n\na();");
      assertThat(
              AppGenerator.singleFile(
                  "src/a.ts", "I fixed it.\n\nimport { b } from './b';\n\nexport const a = b;\n"))
          .isEqualTo("import { b } from './b';\n\nexport const a = b;");
    }

    @Test
    @DisplayName("withoutLeadingProse: a Java answer's reasoning before its package line goes")
    void leadingProse() {
      // Run 67: a repair answer began with three paragraphs of reasoning, then the class.
      List<String> answer =
          List.of(
              "The error is that `XDto` cannot be found.",
              "",
              "1. Add an import",
              "package a.b;",
              "",
              "class A {}");
      assertThat(AppGenerator.withoutLeadingProse(answer))
          .containsExactly("package a.b;", "", "class A {}");
      // A licence or comment header stays, and so does a file with no package line.
      List<String> header =
          List.of("/*", " * Licence", " */", "// note", "package a;", "class A {}");
      assertThat(AppGenerator.withoutLeadingProse(header)).isEqualTo(header);
      List<String> bare = List.of("Some words", "class A {}");
      assertThat(AppGenerator.withoutLeadingProse(bare)).isEqualTo(bare);
      assertThat(
              AppGenerator.singleFile(
                  "src/main/java/a/b/A.java", "I'll fix it.\n\npackage a.b;\n\nclass A {}\n"))
          .isEqualTo("package a.b;\n\nclass A {}");
    }

    @Test
    @DisplayName("withoutTrailingProse: markdown notes after the code go; code after it stays")
    void trailingProse() {
      List<String> notes = List.of("class A {", "}", "", "- **Note**: x", "## Why", "1. y");
      assertThat(AppGenerator.withoutTrailingProse(notes, false)).containsExactly("class A {", "}");
      List<String> javaProse = List.of("class A {", "}", "The class above does x.");
      assertThat(AppGenerator.withoutTrailingProse(javaProse, true))
          .containsExactly("class A {", "}");
      assertThat(AppGenerator.withoutTrailingProse(javaProse, false)).isEqualTo(javaProse);
      for (String code :
          List.of("record B() {}", "@Deprecated", "// end", "/* x */", "int x;", "{")) {
        List<String> more = List.of("class A {", "}", code);
        assertThat(AppGenerator.withoutTrailingProse(more, true)).isEqualTo(more);
      }
      List<String> ends = List.of("const a = 1;", "};");
      assertThat(AppGenerator.withoutTrailingProse(ends, false)).isEqualTo(ends);
      List<String> none = List.of("const a = 1;", "- x");
      assertThat(AppGenerator.withoutTrailingProse(none, false)).isEqualTo(none);
      assertThat(AppGenerator.singleFile("src/A.java", "class A {\n}\n\n- **Note**: x"))
          .isEqualTo("class A {\n}");
    }

    @Test
    @DisplayName("fixFile: a long file is fixed by edit blocks; bad edits fall back to a rewrite")
    void fixFileByEdits() throws Exception {
      String path = "src/a.ts";
      String longFile =
          String.join("\n", java.util.Collections.nCopies(45, "const keep = 1;"))
              + "\nconst x = BAD;\n";
      files.put(path, longFile);
      AppGenerator edits =
          generator(
              p -> "",
              p -> "<<<<<<< SEARCH\nconst x = BAD;\n=======\nconst x = 2;\n>>>>>>> REPLACE");
      String fixed =
          edits.fixFile(
              spec(AppType.REACT, ""),
              "plan",
              files,
              path,
              "bad x\n\nWrite the complete corrected content of: src/a.ts");
      assertThat(fixed).contains("const x = 2;").contains("const keep = 1;").doesNotContain("BAD");
      assertThat(coderPrompts.get(0))
          .contains("<<<<<<< SEARCH")
          .doesNotContain("Write the complete corrected content of");
      coderPrompts.clear();
      AppGenerator rewrite =
          generator(
              p -> "", p -> p.contains("<<<<<<< SEARCH") ? "no edits here" : "const all = 1;");
      assertThat(rewrite.fixFile(spec(AppType.REACT, ""), "plan", files, path, "bad x"))
          .isEqualTo("const all = 1;");
      assertThat(coderPrompts).hasSize(2);
      coderPrompts.clear();
      props.getCreateApp().setEditRepairs(false);
      assertThat(rewrite.fixFile(spec(AppType.REACT, ""), "plan", files, path, "bad x"))
          .isEqualTo("const all = 1;");
      assertThat(coderPrompts).hasSize(1);
      files.put("src/short.ts", "const y = BAD;");
      props.getCreateApp().setEditRepairs(true);
      coderPrompts.clear();
      assertThat(rewrite.fixFile(spec(AppType.REACT, ""), "plan", files, "src/short.ts", "bad y"))
          .isEqualTo("const all = 1;");
      assertThat(coderPrompts).hasSize(1);
    }

    @Test
    @DisplayName("fixFile: an edit answer that is the whole file is used, not asked for again")
    void fixFileWholeAnswerReused() throws Exception {
      // Run 36: answers with no edit blocks were whole files; each was thrown away and asked for
      // again with thinking on, 4 to 30 minutes apiece (about an hour of the API's repairs).
      String path = "src/a.ts";
      String longFile =
          String.join("\n", java.util.Collections.nCopies(45, "const keep = 1;"))
              + "\nconst x = BAD;\n";
      files.put(path, longFile);
      String whole = longFile.replace("BAD", "2");
      AppGenerator g = generator(p -> "", p -> "Here is the file:\n```ts\n" + whole + "```\n");
      assertThat(g.fixFile(spec(AppType.REACT, ""), "plan", files, path, "bad x"))
          .contains("const x = 2;")
          .contains("const keep = 1;");
      assertThat(coderPrompts).hasSize(1);
      // A fragment is not the file: rewrite it whole.
      coderPrompts.clear();
      AppGenerator fragment =
          generator(
              p -> "",
              p -> p.contains("<<<<<<< SEARCH") ? "```ts\nconst x = 2;\n```" : "const all = 1;");
      assertThat(fragment.fixFile(spec(AppType.REACT, ""), "plan", files, path, "bad x"))
          .isEqualTo("const all = 1;");
      assertThat(coderPrompts).hasSize(2);
      // The file unchanged, or no code at all: rewrite it whole.
      for (String answer : List.of("```ts\n" + longFile + "```", "   ")) {
        coderPrompts.clear();
        AppGenerator same =
            generator(p -> "", p -> p.contains("<<<<<<< SEARCH") ? answer : "const all = 1;");
        assertThat(same.fixFile(spec(AppType.REACT, ""), "plan", files, path, "bad x"))
            .isEqualTo("const all = 1;");
        assertThat(coderPrompts).hasSize(2);
      }
    }

    @Test
    @DisplayName("repairs stop when the app's repair-minutes budget is spent")
    void repairBudgetStops() throws Exception {
      Files.createDirectories(repo.toPath().resolve("src"));
      Files.writeString(repo.toPath().resolve("src/a.ts"), "x");
      files.put("src/a.ts", "x");
      props.getCreateApp().setRepairRounds(5);
      props.getCreateApp().setStallRounds(0);
      props.getCreateApp().setRepairMinutes(60);
      props.getCreateApp().setWebBuildCommand("echo 'src/a.ts(1,1): error TS1: bad'; exit 1");
      AppGenerator g = generator(p -> "1. src/a.ts — fix", p -> "const y = 1;");
      long[] now = {0};
      // Each look at the clock is 25 minutes later. Round 1 always runs; rounds 2 and 3 start at
      // 25 and 50 minutes; round 4 would start at 75.
      g.setClock(() -> now[0] += 25 * 60_000L);
      BuildOutcome out = g.buildAndRepair(spec(AppType.REACT, ""), "plan", repo, files);
      assertThat(out.rounds()).isEqualTo(3);
      assertThat(out.notes())
          .containsExactly(
              "first build: the app's code doesn't compile, 1 error line — `src/a.ts(1,1): error TS1: bad`",
              "round 1 (1 file): the app's code doesn't compile, 1 error line — `src/a.ts(1,1): error TS1: bad`",
              "round 2 (1 file): the app's code doesn't compile, 1 error line — `src/a.ts(1,1): error TS1: bad`",
              "round 3 (1 file): the app's code doesn't compile, 1 error line — `src/a.ts(1,1): error TS1: bad`",
              "stopped after round 3: the 60-minute repair budget ran out");
      // 0 minutes: no budget.
      props.getCreateApp().setRepairMinutes(0);
      BuildOutcome all = g.buildAndRepair(spec(AppType.REACT, ""), "plan", repo, files);
      assertThat(all.rounds()).isEqualTo(5);
    }

    @Test
    @DisplayName("checkLayer: off, empty, or compiling and repairing the layer")
    void checkLayer() throws Exception {
      String path = "src/main/java/p/A.java";
      files.put(path, "class A { BAD }");
      Files.createDirectories(repo.toPath().resolve("src/main/java/p"));
      Files.writeString(repo.toPath().resolve(path), "class A { BAD }");
      props
          .getCreateApp()
          .setBackendLayerCheckCommand(
              "grep -q BAD "
                  + path
                  + " && { echo \"$PWD/"
                  + path
                  + ":1: error: bad\"; exit 1; }; exit 0");
      AppGenerator g = generator(p -> "", p -> "class A {}");
      props.getCreateApp().setLayerChecks(false);
      assertThat(
              g.checkLayer(spec(AppType.BACKEND, ""), "plan", repo, files, List.of(path), Set.of())
                  .notes())
          .isEmpty();
      props.getCreateApp().setLayerChecks(true);
      assertThat(
              g.checkLayer(spec(AppType.BACKEND, ""), "plan", repo, files, List.of(), Set.of())
                  .notes())
          .isEmpty();
      LayerCheck.Outcome o =
          g.checkLayer(spec(AppType.BACKEND, ""), "plan", repo, files, List.of(path), Set.of());
      assertThat(o.notes())
          .containsExactly("pages and other code: 1 error → 0 (rewrote " + path + ")");
      assertThat(Files.readString(repo.toPath().resolve(path))).isEqualTo("class A {}\n");
      assertThat(coderPrompts.get(0)).contains("Compiler errors for it").contains(":1: error: bad");
      assertThat(g.layerCheckCommand(AppType.REACT)).contains("tsc --noEmit");
      assertThat(g.layerCheckCommand(AppType.REACT_NATIVE))
          .isEqualTo(props.getCreateApp().getMobileLayerCheckCommand());
    }

    @Test
    @DisplayName("after an undone round: the escalation model diagnoses, best of two repairs wins")
    void stuckRoundEscalatesAndTriesTwo() throws Exception {
      Files.createDirectories(repo.toPath().resolve("src"));
      Files.writeString(repo.toPath().resolve("src/a.ts"), "x");
      files.put("src/a.ts", "x");
      props.getCreateApp().setRepairRounds(2);
      props
          .getCreateApp()
          .setWebBuildCommand(
              "grep -q fixed src/a.ts && exit 0; if grep -q worse src/a.ts; then echo 'npm error"
                  + " code ETARGET'; else echo 'src/a.ts(1,1): error TS1: bad'; fi; exit 1");
      List<String> escalated = new ArrayList<>();
      AppGenerator g =
          new AppGenerator(
              git,
              props,
              new BuildVerifier(props),
              GitFixture.model(p -> "1. src/a.ts — fix"),
              GitFixture.model(p -> "const fixed = 1;"),
              GitFixture.model(p -> "worse"),
              GitFixture.model(
                  p -> {
                    escalated.add(p);
                    return "1. src/a.ts — fix it properly";
                  }));
      BuildOutcome out = g.buildAndRepair(spec(AppType.REACT, ""), "plan", repo, files);
      assertThat(out.result().status()).isEqualTo(BuildVerifier.Status.PASSED);
      assertThat(escalated).hasSize(1);
      assertThat(files.get("src/a.ts")).isEqualTo("const fixed = 1;");
      assertThat(out.notes().get(1)).contains("worse, so undone");
      assertThat(out.notes().get(2))
          .startsWith("round 2 (1 file; escalated diagnosis; best of 2: plain coder): passes");
      assertThat(out.touched()).containsExactly("src/a.ts");
      assertThat(out.notes())
          .containsExactly(
              "first build: the app's code doesn't compile, 1 error line — `src/a.ts(1,1): error TS1: bad`",
              "round 1 (1 file): dependencies or build setup fail, 1 error line — `npm error code ETARGET`"
                  + " — worse, so undone (back to: the app's code doesn't compile, 1 error line)",
              "round 2 (1 file; escalated diagnosis; best of 2: plain coder): passes");
    }

    @Test
    @DisplayName("best of two off: a stuck round runs the repair coder alone")
    void stuckRoundWithoutBestOfTwo() throws Exception {
      Files.createDirectories(repo.toPath().resolve("src"));
      Files.writeString(repo.toPath().resolve("src/a.ts"), "x");
      files.put("src/a.ts", "x");
      props.getCreateApp().setRepairRounds(2);
      props.getCreateApp().setBestOfTwo(false);
      props.getCreateApp().setEscalate(false);
      props
          .getCreateApp()
          .setWebBuildCommand(
              "grep -q worse src/a.ts && { echo 'npm error code ETARGET'; exit 1; };"
                  + " echo 'src/a.ts(1,1): error TS1: bad'; exit 1");
      List<String> plainCalls = new ArrayList<>();
      AppGenerator g =
          new AppGenerator(
              git,
              props,
              new BuildVerifier(props),
              GitFixture.model(p -> "1. src/a.ts — fix"),
              GitFixture.model(
                  p -> {
                    plainCalls.add(p);
                    return "never";
                  }),
              GitFixture.model(p -> "worse"),
              GitFixture.model(p -> "escalation must not run"));
      BuildOutcome out = g.buildAndRepair(spec(AppType.REACT, ""), "plan", repo, files);
      assertThat(plainCalls).isEmpty();
      assertThat(out.notes()).allMatch(n -> !n.contains("best of 2") && !n.contains("escalated"));
      assertThat(files.get("src/a.ts")).isEqualTo("x");
      assertThat(out.notes())
          .containsExactly(
              "first build: the app's code doesn't compile, 1 error line — `src/a.ts(1,1): error TS1: bad`",
              "round 1 (1 file): dependencies or build setup fail, 1 error line — `npm error code ETARGET`"
                  + " — worse, so undone (back to: the app's code doesn't compile, 1 error line)",
              "round 2 (1 file): dependencies or build setup fail, 1 error line — `npm error code ETARGET`"
                  + " — worse, so undone (back to: the app's code doesn't compile, 1 error line)");
    }

    @Test
    @DisplayName("two rounds in a row without progress stop the repairs")
    void stalledRoundsStop() throws Exception {
      Files.createDirectories(repo.toPath().resolve("src"));
      Files.writeString(repo.toPath().resolve("src/a.ts"), "x");
      files.put("src/a.ts", "x");
      props.getCreateApp().setRepairRounds(5);
      props.getCreateApp().setWebBuildCommand("echo 'src/a.ts(1,1): error TS1: bad'; exit 1");
      List<String> coderCalls = new ArrayList<>();
      AppGenerator g =
          generator(
              p -> "1. src/a.ts — fix",
              p -> {
                coderCalls.add(p);
                return "const y = " + coderCalls.size() + ";";
              });
      BuildOutcome out = g.buildAndRepair(spec(AppType.REACT, ""), "plan", repo, files);
      assertThat(out.rounds()).isEqualTo(2);
      assertThat(coderCalls).hasSize(2);
      assertThat(out.notes())
          .containsExactly(
              "first build: the app's code doesn't compile, 1 error line — `src/a.ts(1,1): error TS1: bad`",
              "round 1 (1 file): the app's code doesn't compile, 1 error line — `src/a.ts(1,1): error TS1: bad`",
              "round 2 (1 file): the app's code doesn't compile, 1 error line — `src/a.ts(1,1): error TS1: bad`",
              "stopped after round 2: 2 rounds in a row didn't improve the build");
    }

    @Test
    @DisplayName("stall-rounds 0 keeps every round")
    void stalledRoundsOff() throws Exception {
      Files.createDirectories(repo.toPath().resolve("src"));
      Files.writeString(repo.toPath().resolve("src/a.ts"), "x");
      files.put("src/a.ts", "x");
      props.getCreateApp().setRepairRounds(3);
      props.getCreateApp().setStallRounds(0);
      props.getCreateApp().setWebBuildCommand("echo 'src/a.ts(1,1): error TS1: bad'; exit 1");
      AppGenerator g = generator(p -> "1. src/a.ts — fix", p -> "const y = 1;");
      BuildOutcome out = g.buildAndRepair(spec(AppType.REACT, ""), "plan", repo, files);
      assertThat(out.rounds()).isEqualTo(3);
      assertThat(out.notes())
          .containsExactly(
              "first build: the app's code doesn't compile, 1 error line — `src/a.ts(1,1): error TS1: bad`",
              "round 1 (1 file): the app's code doesn't compile, 1 error line — `src/a.ts(1,1): error TS1: bad`",
              "round 2 (1 file): the app's code doesn't compile, 1 error line — `src/a.ts(1,1): error TS1: bad`",
              "round 3 (1 file): the app's code doesn't compile, 1 error line — `src/a.ts(1,1): error TS1: bad`");
    }

    @Test
    @DisplayName("a round that makes the build worse is undone")
    void worseRoundUndone() throws Exception {
      Files.createDirectories(repo.toPath().resolve("src"));
      Files.writeString(repo.toPath().resolve("src/a.ts"), "x");
      files.put("src/a.ts", "x");
      props.getCreateApp().setRepairRounds(1);
      props
          .getCreateApp()
          .setWebBuildCommand(
              "if grep -q worse src/a.ts; then echo 'npm error code ETARGET'; else"
                  + " echo 'src/a.ts(1,1): error TS1: bad'; fi; exit 1");
      AppGenerator g = generator(p -> "1. src/a.ts — fix\n2. src/new.ts — create", p -> "worse");
      BuildOutcome out = g.buildAndRepair(spec(AppType.REACT, ""), "plan", repo, files);
      assertThat(out.result().output()).contains("error TS1");
      assertThat(files).containsEntry("src/a.ts", "x").doesNotContainKey("src/new.ts");
      assertThat(Files.readString(repo.toPath().resolve("src/a.ts"))).isEqualTo("x\n");
      assertThat(repo.toPath().resolve("src/new.ts")).doesNotExist();
      assertThat(out.touched()).isEmpty();
      assertThat(out.notes())
          .containsExactly(
              "first build: the app's code doesn't compile, 1 error line — `src/a.ts(1,1): error"
                  + " TS1: bad`",
              "round 1 (2 files): dependencies or build setup fail, 1 error line — `npm error code"
                  + " ETARGET` — worse, so undone (back to: the app's code doesn't compile, 1 error"
                  + " line)");
    }

    @Test
    @DisplayName("a wrong import is corrected without a model, then the build passes")
    void importCorrected() throws Exception {
      String test = "src/test/java/com/example/shop/ThingTest.java";
      Path testFile = repo.toPath().resolve(test);
      Files.createDirectories(testFile.getParent());
      Files.writeString(testFile, "import com.example.shop.Thing;\n");
      files.put(test, "import com.example.shop.Thing;\n");
      files.put(
          "src/main/java/com/example/shop/model/Thing.java", "package com.example.shop.model;");
      props
          .getCreateApp()
          .setBackendBuildCommand(
              "grep -q 'import com.example.shop.model.Thing;' "
                  + test
                  + " || { printf '%s\\n' \"$PWD/"
                  + test
                  + ":1: error: cannot find symbol\" 'import com.example.shop.Thing;'; exit 1; }");
      AppGenerator g = generator(p -> "1. bad.txt — planner must not run", p -> "");
      BuildOutcome out = g.buildAndRepair(spec(AppType.BACKEND, ""), "plan", repo, files);
      assertThat(out.result().status()).isEqualTo(BuildVerifier.Status.PASSED);
      assertThat(plannerPrompts).isEmpty();
      assertThat(out.touched()).containsExactly(test);
      assertThat(Files.readString(testFile)).contains("import com.example.shop.model.Thing;");
      assertThat(out.notes().get(1))
          .startsWith("round 1, fixed without a model (" + test + ": com.example.shop.Thing →")
          .endsWith("): passes");
    }

    @Test
    @DisplayName("fixes without a model run once more after the last round")
    void fixedAfterLastRound() throws Exception {
      String src = "src/test/java/p/ATest.java";
      Path file = repo.toPath().resolve(src);
      Files.createDirectories(file.getParent());
      Files.writeString(file, "x");
      files.put(src, "x");
      props.getCreateApp().setRepairRounds(1);
      props
          .getCreateApp()
          .setBackendBuildCommand(
              "grep -q 'value(5.5d)' " + src + " || { echo '" + src + ":1: error: x'; exit 1; }");
      AppGenerator g =
          generator(
              p -> "1. " + src + " — fix",
              p ->
                  "class ATest {\n  void t() {\n    m.andExpect(jsonPath(\"$.min\", is(5.5d)));\n  }\n}\n");
      BuildOutcome out = g.buildAndRepair(spec(AppType.BACKEND, ""), "plan", repo, files);
      assertThat(out.result().status()).isEqualTo(BuildVerifier.Status.PASSED);
      assertThat(out.rounds()).isEqualTo(1);
      assertThat(Files.readString(file)).contains("jsonPath(\"$.min\").value(5.5d)");
      assertThat(out.notes().get(out.notes().size() - 1))
          .startsWith("after round 1, fixed without a model (" + src + ": compares 1 decimal")
          .endsWith("): passes");
    }

    @Test
    @DisplayName("testClasspath: none without a wrapper; CP lines from the init-script task")
    void testClasspath() throws Exception {
      AppGenerator g = generator(p -> "", p -> "");
      assertThat(g.testClasspath(repo)).isEmpty();
      Path gradlew = repo.toPath().resolve("gradlew");
      Files.writeString(
          gradlew,
          "#!/bin/sh\ntest -f \"$4\" && echo 'CP /x/a.jar' && echo noise && echo 'CP /x/b'\n");
      assertThat(gradlew.toFile().setExecutable(true)).isTrue();
      assertThat(g.testClasspath(repo))
          .containsExactly(new java.io.File("/x/a.jar"), new java.io.File("/x/b"));
    }

    @Test
    @DisplayName("testClasspath in the sandbox: the script in the app's build/, jars copied there")
    void testClasspathSandboxed() throws Exception {
      com.lantz.gitagent.sandbox.FakeTart tart =
          com.lantz.gitagent.sandbox.FakeTart.in(Files.createDirectories(tmp.resolve("fake")));
      props.getSandbox().setEnabled(true);
      props.getSandbox().setTart(tart.command.toString());
      props.getSandbox().setStopTimeout(java.time.Duration.ofSeconds(10));
      AppGenerator g =
          new AppGenerator(
              git,
              props,
              new BuildVerifier(props, null, new com.lantz.gitagent.sandbox.TartSandbox(props)),
              GitFixture.model(p -> ""),
              GitFixture.model(p -> ""));
      Files.writeString(repo.toPath().resolve("gradlew"), "#!/bin/sh\n");

      assertThat(g.testClasspath(repo)).isEmpty();

      // Written for the run, removed after it.
      assertThat(repo.toPath().resolve(AppGenerator.SANDBOX_CLASSPATH_DIR + "/classpath.gradle"))
          .doesNotExist();
      assertThat(repo.toPath().resolve(AppGenerator.SANDBOX_CLASSPATH_DIR)).isDirectory();
      assertThat(tart.calls())
          .anyMatch(
              c ->
                  c.contains(
                      "--init-script '"
                          + AppGenerator.SANDBOX_CLASSPATH_DIR
                          + "/classpath.gradle' gitAgentClasspath -PgitAgentCopyTo="
                          + AppGenerator.SANDBOX_CLASSPATH_DIR
                          + "/jars"));
    }

    @Test
    @DisplayName("no files named → stops after one round, still failing")
    void nothingToFix() {
      props.getCreateApp().setMobileBuildCommand("exit 1");
      BuildOutcome out =
          generator(p -> "I don't know", p -> "")
              .buildAndRepair(spec(AppType.REACT_NATIVE, ""), "", repo, files);
      assertThat(out.result().status()).isEqualTo(BuildVerifier.Status.FAILED);
      assertThat(out.rounds()).isEqualTo(1);
      assertThat(out.report())
          .isEqualTo(
              "**Build check:** FAILED — see build output below after 1 repair round  \n\n"
                  + "Repair rounds:\n"
                  + "- first build: compiles; a build step fails\n"
                  + "- round 1: no file to change; stopped\n");
    }

    @Test
    @DisplayName("rounds run out; blank coder answers touch nothing")
    void roundsRunOut() {
      props.getCreateApp().setBackendBuildCommand("exit 1");
      props.getCreateApp().setRepairRounds(2);
      BuildOutcome out =
          generator(p -> "1. x.txt — fix", p -> "")
              .buildAndRepair(spec(AppType.BACKEND, ""), "", repo, files);
      assertThat(out.rounds()).isEqualTo(2);
      assertThat(out.touched()).isEmpty();
      assertThat(out.report()).contains("after 2 repair rounds  \n");
    }

    @Test
    @DisplayName("extra-path goes in front of PATH")
    void extraPath() throws Exception {
      Path bin = Files.createDirectories(tmp.resolve("bin"));
      Path tool = Files.writeString(bin.resolve("only-here"), "#!/bin/sh\nexit 0\n");
      assertThat(tool.toFile().setExecutable(true)).isTrue();
      props.getCreateApp().setExtraPath(" " + bin + " ");
      props.getCreateApp().setBackendBuildCommand("only-here");
      assertThat(
              generator(p -> "", p -> "")
                  .buildAndRepair(spec(AppType.BACKEND, ""), "", repo, files)
                  .result()
                  .status())
          .isEqualTo(BuildVerifier.Status.PASSED);
      props.getCreateApp().setExtraPath(null);
      props.getCreateApp().setRepairRounds(0);
      assertThat(
              generator(p -> "", p -> "")
                  .buildAndRepair(spec(AppType.BACKEND, ""), "", repo, files)
                  .result()
                  .status())
          .isEqualTo(BuildVerifier.Status.FAILED);
    }
  }

  @Test
  void bootVersionAndLine() {
    assertThat(
            AppGenerator.bootVersion(
                Map.of("build.gradle.kts", "id(\"org.springframework.boot\") version \"4.2.0\""),
                "x"))
        .isEqualTo("4.2.0");
    assertThat(
            AppGenerator.bootVersion(
                Map.of("build.gradle", "id 'org.springframework.boot' version '3.5.16'"), "x"))
        .isEqualTo("3.5.16");
    assertThat(AppGenerator.bootVersion(Map.of(), "x")).isEqualTo("x");
    assertThat(AppGenerator.isBoot4("4.2.0")).isTrue();
    assertThat(AppGenerator.isBoot4("5.0.0")).isTrue();
    assertThat(AppGenerator.isBoot4("3.5.16")).isFalse();
    assertThat(AppGenerator.isBoot4(null)).isFalse();
    assertThat(AppGenerator.isBoot4("next")).isFalse();
  }
}

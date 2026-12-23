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

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Tests of {@link FileOutlines}, moved with its code out of the AppGenerator tests (git-agent#38).
 */
class FileOutlinesTest {

  @Test
  @DisplayName("a blank hint names no file, even a file whose name is blank")
  void blankHintMentionsNothing() {
    Map<String, String> all = new LinkedHashMap<>();
    all.put("   .txt", "spaces");
    all.put("b.txt", "bee");
    String out = FileOutlines.filesContext(all, "none", 10_000, "    ");
    assertThat(out.indexOf(AppGenerator.FILE_MARKER + "b.txt"))
        .isPositive()
        .isLessThan(out.indexOf(AppGenerator.FILE_MARKER + "   .txt"));
  }

  // ── scriptOutline ─────────────────────────────────────────────────────────

  @Test
  @DisplayName("scriptOutline skips comment lines whole, even a doc line that closes a brace")
  void outlineCommentsSkipped() {
    for (String comment : List.of("  * }", "  /* } */")) {
      assertThat(
              FileOutlines.scriptOutline(
                  "export interface A {\n  x: number;\n" + comment + "\n}\nexport const b = 1;"))
          .containsExactly("export interface A", "  x: number;", "export const b = 1;");
    }
  }

  @Test
  @DisplayName("scriptOutline lists the keys of the returned object, not of a nested return")
  void outlineNestedReturn() {
    String hook =
        "export function useX() {\n  return {\n    a,\n    load: () => {\n      return { x };\n"
            + "    },\n  };\n}";
    assertThat(FileOutlines.scriptOutline(hook))
        .containsExactly("export function useX()", "  returns { a, load }");
  }

  @Test
  @DisplayName("scriptOutline keeps the returned keys through the statements after the return")
  void outlineReturnThenStatement() {
    assertThat(
            FileOutlines.scriptOutline(
                "export function f() {\n  return { a, b };\n  const z = 1;\n}"))
        .containsExactly("export function f()", "  returns { a, b }");
  }

  @Test
  @DisplayName("scriptOutline: a function whose opening line ends in a comment's ';' is still open")
  void outlineCommentSemicolon() {
    String hook = "export function f() { // ok;\n  return {\n    a,\n    b,\n  };\n}";
    assertThat(FileOutlines.scriptOutline(hook))
        .containsExactly("export function f() { // ok;", "  returns { a, b }");
  }

  @Test
  @DisplayName("scriptOutline: a function closed on its line stays the one whose return is read")
  void outlineOneLineFunction() {
    // Pinned as it is: the next block's return is listed under the one-line function.
    assertThat(
            FileOutlines.scriptOutline(
                "export function f() {}\nhelper(() => {\n  return { a, b };\n});"))
        .containsExactly("export function f() {}", "  returns { a, b }");
  }

  @Test
  @DisplayName("outline: only mapping and stereotype annotations are declarations")
  void outlineAnnotations() {
    String java =
        "@Service\npublic class A {\n  @Override\n  @GetMapping(\"/a\")\n  public String a() {\n"
            + "  }\n}\n";
    assertThat(FileOutlines.outline("src/A.java", java))
        .isEqualTo("@Service\npublic class A\n@GetMapping(\"/a\")\npublic String a()");
  }

  @Test
  @DisplayName("outline: every kind of Java declaration line is kept, other lines aren't")
  void outlineJavaKinds() {
    String java =
        "package a;\nimport b.C;\nenum E {\nrecord R(int x) {\ninterface I {\nclass K {\n"
            + "protected int p;\nprivate int q;\nint plain;\nrequestMapping(x);\n";
    assertThat(FileOutlines.outline("src/A.java", java))
        .isEqualTo(
            "package a;\nenum E\nrecord R(int x)\ninterface I\nclass K\nprotected int p;\n"
                + "private int q;");
  }

  @Test
  @DisplayName("outline: at most OUTLINE_LINES declarations of a Java file")
  void javaOutlineCap() {
    StringBuilder java = new StringBuilder("public class A {\n");
    for (int i = 0; i < FileOutlines.OUTLINE_LINES + 5; i++) {
      java.append("  public int f").append(i).append(";\n");
    }
    java.append("}\n");
    assertThat(FileOutlines.outline("src/A.java", java.toString()).lines())
        .hasSize(FileOutlines.OUTLINE_LINES);
  }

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
    assertThat(FileOutlines.outline("src/ItemController.java", src).lines().toList())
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
    assertThat(FileOutlines.outline("A.kt", "public fun x() {")).isEqualTo("public fun x()");
  }

  @Test
  @DisplayName("TypeScript: exports only; other files: first lines; capped")
  void otherKinds() {
    String ts =
        "import x from 'y';\nexport function A() {\n  return 1;\n}\nexport const b =\n"
            + "const c = 1;\n";
    assertThat(FileOutlines.outline("src/a.tsx", ts))
        .isEqualTo("export function A()\nexport const b");
    assertThat(FileOutlines.outline("Makefile", "all:\n\techo")).isEqualTo("all:\n\techo");
    String many = "export const a = 1;\n".repeat(FileOutlines.SCRIPT_OUTLINE_LINES + 5);
    assertThat(FileOutlines.outline("x.js", many).lines())
        .hasSize(FileOutlines.SCRIPT_OUTLINE_LINES);
    String css = "many\n".repeat(FileOutlines.OUTLINE_LINES + 5);
    assertThat(FileOutlines.outline("x.txt", css).lines()).hasSize(FileOutlines.OUTLINE_LINES);
    assertThat(FileOutlines.outline("dir.d/file", "line")).isEqualTo("line");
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
    List<String> lines = FileOutlines.outline("src/api/client.ts", client).lines().toList();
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
    assertThat(FileOutlines.outline("a.ts", "}\nexport const z = 1;"))
        .isEqualTo("export const z = 1;");
    assertThat(FileOutlines.outline("a.ts", "const s = '\\'{';\nexport const z = 1;"))
        .isEqualTo("export const z = 1;");
    assertThat(FileOutlines.outline("a.ts", "export const q = { a: 1 };\n"))
        .isEqualTo("export const q = { a: 1 };");
  }

  @Test
  @DisplayName("CSS: the class names, once each")
  void cssClasses() {
    String css =
        "/* .commented { */\n.list, .item:hover {\n  color: red;\n}\n"
            + ".item .badge-x {\n}\n@media (x) {\n  .list { a: b; }\n}\n.a1.b2 { }\n";
    assertThat(FileOutlines.outline("src/A.module.css", css))
        .isEqualTo("classes: .list .item .badge-x .a1 .b2");
    assertThat(FileOutlines.outline("b.scss", "body { margin: 0.5em; }")).isEmpty();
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
    assertThat(FileOutlines.outline("src/hooks/useDept.ts", hook))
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
  @DisplayName("filesContext: none, declarations of all, hinted file first, budget respected")
  void filesContext() {
    assertThat(FileOutlines.filesContext(Map.of("a.ts", "x"), "a.ts", 1000, "")).isEmpty();
    Map<String, String> files = new LinkedHashMap<>();
    files.put("src/ItemService.java", "public class ItemService {}");
    files.put("src/Other.java", "public class Other {}");
    files.put("src/Big.java", "public class Big {}\n" + "x".repeat(5000));
    String ctx = FileOutlines.filesContext(files, "src/Other.java", 2000, "uses ItemService");
    assertThat(ctx)
        .startsWith("Declarations of the other files:")
        .contains("--- src/ItemService.java\npublic class ItemService {}")
        .contains("--- src/Big.java")
        .doesNotContain("--- src/Other.java")
        .contains("Full text of related files:")
        .contains("=== FILE: src/ItemService.java ===")
        .doesNotContain("xxxxx");
    String none = FileOutlines.filesContext(files, "", 60, null);
    assertThat(none).doesNotContain("Full text").contains("(declarations cut for length)");
    assertThat(FileOutlines.filesContext(Map.of("ab", "x", "c", "y"), "c", 1000, "ab"))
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
    assertThat(FileOutlines.filesContext(files, "src/Me.ts", 10_000, hint)).isEqualTo(all);
    // A block that ends exactly at the budget is taken (the heading added after it is then
    // cut off with the end); one character less and it is left out.
    int fits = decls.length() + beta.length() + gamma.length() + alpha.length();
    assertThat(FileOutlines.filesContext(files, "src/Me.ts", fits, hint))
        .isEqualTo(all.substring(0, fits) + "\n(declarations cut for length)\n\n");
    assertThat(FileOutlines.filesContext(files, "src/Me.ts", fits - 1, hint))
        .isEqualTo(decls + "Full text of related files:\n\n" + beta + gamma);
    // No hint: newest first.
    assertThat(FileOutlines.filesContext(files, "src/Me.ts", 10_000, " "))
        .isEqualTo(decls + "Full text of related files:\n\n" + gamma + beta + alpha);
    // Declarations alone over the budget are cut at it.
    assertThat(FileOutlines.filesContext(files, "src/Me.ts", decls.length(), null))
        .isEqualTo(decls);
    assertThat(FileOutlines.filesContext(files, "src/Me.ts", 20, null))
        .isEqualTo(decls.substring(0, 20) + "\n(declarations cut for length)\n\n");
    // A three-letter name counts; a dot file is named by its whole name.
    Map<String, String> short3 = new LinkedHashMap<>();
    short3.put("src/Abc.ts", "x");
    short3.put("src/.envrc", "y");
    short3.put("src/Zz.ts", "z");
    assertThat(FileOutlines.filesContext(short3, "", 10_000, "Abc and .envrc"))
        .contains(
            "Full text of related files:\n\n=== FILE: src/.envrc ===\ny\n=== END ===\n\n"
                + "=== FILE: src/Abc.ts ===\nx\n=== END ===\n\n"
                + "=== FILE: src/Zz.ts ===");
  }

  @Test
  @DisplayName("quoted braces of every kind don't open a block")
  void quotedBraces() {
    for (String q : List.of("'", "\"", "`")) {
      assertThat(
              FileOutlines.scriptOutline(
                  "export const a = " + q + "{" + q + ";\nexport const b = 1;"))
          .containsExactly("export const a = " + q + "{" + q + ";", "export const b = 1;");
    }
  }

  @Test
  @DisplayName("braceDelta: quotes close on their own quote, escapes skip one character")
  void braceCounting() {
    for (String first :
        List.of(
            "export const s = 'ab'; f({",
            "export const s = 'a\\'b'; f({",
            "export const p = a/b; f({",
            "export const u = \"a{\"; g({")) {
      assertThat(FileOutlines.scriptOutline(first + "\nexport const hidden = 1;\n});"))
          .as(first)
          .hasSize(1);
    }
    assertThat(FileOutlines.scriptOutline("export const a = 'a{';\nexport const b = 1;"))
        .containsExactly("export const a = 'a{';", "export const b = 1;");
    assertThat(FileOutlines.scriptOutline("export const q = 2 /"))
        .containsExactly("export const q = 2 /");
  }

  @Test
  @DisplayName("which top-level lines start a function whose returned keys are listed")
  void functionStarts() {
    String tail = "\nconst v = {\n  return { k };\n};";
    assertThat(FileOutlines.scriptOutline("export const f = x => }y = {" + tail))
        .containsExactly("export const f = x => }y", "  returns { k }");
    assertThat(FileOutlines.scriptOutline("type T = string" + tail))
        .containsExactly("type T = string");
    assertThat(FileOutlines.scriptOutline("export const f = () => 1;" + tail))
        .containsExactly("export const f = () => 1;");
    assertThat(FileOutlines.scriptOutline("export function f() { a;\n  return { k };\n}"))
        .containsExactly("export function f() { a;", "  returns { k }");
    assertThat(
            FileOutlines.scriptOutline(
                "export const f = x => y = {\n  return { k };\n  name: 1,\n};"))
        .containsExactly("export const f = x => y", "  name: 1,", "}");
  }

  @Test
  @DisplayName("only a hook's own top-level return is listed")
  void onlyOwnReturn() {
    assertThat(
            FileOutlines.scriptOutline("export function useH() {\n  return { a };\n  foo, bar;\n}"))
        .containsExactly("export function useH()", "  returns { a }");
    assertThat(
            FileOutlines.scriptOutline(
                "export function useI() {\n  return { a };\n  if (x) {\n    zed,\n  }\n}"))
        .containsExactly("export function useI()", "  returns { a }");
    assertThat(
            FileOutlines.scriptOutline(
                "export function useJ() {\n  return {\n    a,\n    b: {\n      c: 1,\n"
                    + "    },\n  };\n}"))
        .containsExactly("export function useJ()", "  returns { a, b }");
    assertThat(
            FileOutlines.scriptOutline(
                "export function useK() {\n  return { a };\n}\nexport function useL() {\n"
                    + "  if (x) {\n  }\n}"))
        .containsExactly("export function useK()", "  returns { a }", "export function useL()");
  }

  @Test
  @DisplayName("comment lines are skipped, even ones holding braces")
  void comments() {
    String hook = "export function useX() {\n  return { a, b };\n/* } */\n}";
    assertThat(FileOutlines.scriptOutline(hook)).containsExactly("export function useX()");
    String star = "export function useX() {\n  return { a, b };\n* }\n}";
    assertThat(FileOutlines.scriptOutline(star)).containsExactly("export function useX()");
    for (String note : List.of("// note;", "* note;", "/* note;")) {
      String afterOneLiner =
          "export function f() { return 1; }\n" + note + "\nconst v = {\n  return { k };\n};";
      assertThat(FileOutlines.scriptOutline(afterOneLiner))
          .as(note)
          .containsExactly("export function f() { return 1; }", "  returns { k }");
    }
    assertThat(
            FileOutlines.scriptOutline(
                "// export const hidden = 1;\n/* export const h */\n * export x\n\nexport const"
                    + " v = 1;"))
        .containsExactly("export const v = 1;");
  }

  @Test
  @DisplayName("a hook's returned keys, on one line or many")
  void returnedKeys() {
    String one =
        "export function useA() {\n  const [x, setX] = useState(0);\n"
            + "  return { x, setX, reload: load };\n}\nexport const after = 1;";
    assertThat(FileOutlines.scriptOutline(one))
        .containsExactly(
            "export function useA()", "  returns { x, setX, reload }", "export const after = 1;");
    String many =
        "export const useB = () => {\n  return {\n    loading,\n    ...state,\n"
            + "    remove(id) {\n      go(id);\n    },\n  };\n};";
    assertThat(FileOutlines.scriptOutline(many))
        .containsExactly("export const useB = () =>", "  returns { loading, ...state, remove }");
    String open = "export function useC() {\n  return { a, b\n  };\n}";
    assertThat(FileOutlines.scriptOutline(open))
        .containsExactly("export function useC()", "  returns { a }");
    String arrow = "export const f = () => 1;\n  return { a };\nexport const g = 2;";
    assertThat(FileOutlines.scriptOutline(arrow))
        .containsExactly("export const f = () => 1;", "export const g = 2;");
    String nested = "export function useE() {\n  if (x) {\n    return { a, b };\n  }\n}";
    assertThat(FileOutlines.scriptOutline(nested)).containsExactly("export function useE()");
    String keys = "k".repeat(150) + ", " + "m".repeat(149) + ", n";
    List<String> longKeys =
        FileOutlines.scriptOutline("export function useF() {\n  return { " + keys + " };\n}");
    assertThat(longKeys.get(1))
        .isEqualTo("  returns { " + keys.substring(0, 300) + "… }")
        .hasSize("  returns { ".length() + 300 + 1 + 2);
    String exact = "k".repeat(150) + ", " + "m".repeat(148);
    assertThat(
            FileOutlines.scriptOutline("export function useG() {\n  return { " + exact + " };\n}")
                .get(1))
        .isEqualTo("  returns { " + exact + " }");
  }

  @Test
  @DisplayName("members of exported blocks, cut at 160 characters")
  void members() {
    String api =
        "export const api = {\n  list: () => get('/x'),\n  remove(id: number) {\n"
            + "    return del(id);\n  },\n};\nexport const z = 1;";
    assertThat(FileOutlines.scriptOutline(api))
        .containsExactly(
            "export const api",
            "  list: () => get('/x'),",
            "  remove(id: number)",
            "}",
            "export const z = 1;");
    String member = "a".repeat(155) + ": string;";
    assertThat(FileOutlines.scriptOutline("export interface P {\n  " + member + "\n}").get(1))
        .isEqualTo("  " + member.substring(0, 160) + "…");
    String fits = "a".repeat(151) + ": string;";
    assertThat(FileOutlines.scriptOutline("export interface P {\n  " + fits + "\n}").get(1))
        .isEqualTo("  " + fits);
    assertThat(FileOutlines.scriptOutline("interface Props {\n  name: string;\n}\nconst x = 1;"))
        .containsExactly("interface Props", "  name: string;", "}");
    assertThat(FileOutlines.scriptOutline("export function f() {\n  name: string;\n}"))
        .containsExactly("export function f()");
    assertThat(FileOutlines.scriptOutline("export type T = { a: 1 };\n  b: 2;"))
        .containsExactly("export type T = { a: 1 };");
  }
}

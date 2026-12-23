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

import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Tests of {@link AnswerText}, moved with its code out of the AppGenerator tests (git-agent#38).
 */
class AnswerTextTest {

  // ── Text helpers ──────────────────────────────────────────────────────────

  @Test
  @DisplayName("a second package line is cut only from a Java file")
  void packageOnlyInJava() {
    String kotlin = "package a\n\nclass A\npackage b\nx";
    assertThat(AnswerText.singleFile("A.kt", kotlin)).isEqualTo(kotlin);
    assertThat(AnswerText.singleFile("A.java", kotlin)).isEqualTo("package a\n\nclass A");
  }

  @Test
  @DisplayName("blank, comment and tag lines between imports are not code")
  void importsSeparatedByNonCode() {
    String between =
        "import a from 'a';\n\n// c\n/* c */\n* c\n}\nimport b from 'b';\nexport const x = 1;";
    assertThat(AnswerText.singleFile("src/a.ts", between)).isEqualTo(between);
    String tag = "import a from 'a';\n</thinking>\nimport b from 'b';\nexport const x = 1;";
    assertThat(AnswerText.singleFile("src/a.ts", tag)).isEqualTo(tag);
    String directive = "import a from 'a';\n'use strict';\nimport b from 'b';";
    assertThat(AnswerText.singleFile("src/a.ts", directive)).isEqualTo(directive);
    String code = "import a from 'a';\nconst x = a;\nimport b from 'b';";
    assertThat(AnswerText.singleFile("src/a.ts", code))
        .isEqualTo("import a from 'a';\nconst x = a;");
  }

  @Test
  @DisplayName("an import after code only starts another copy in a script, not in Java")
  void javaImportAfterCode() {
    String java = "package a;\n\nimport b.B;\nclass A {}\nimport c.C;";
    assertThat(AnswerText.singleFile("A.java", java)).isEqualTo(java);
  }

  @Test
  @DisplayName("runaway: more than RUNAWAY_LINES lines")
  void runaway() {
    String exact = String.join("\n", Collections.nCopies(AnswerText.RUNAWAY_LINES, "x"));
    assertThat(AnswerText.runaway(exact)).isFalse();
    assertThat(AnswerText.runaway(exact + "\nx")).isTrue();
  }

  @Test
  @DisplayName("an import after code starts another file and is cut there")
  void importAfterCode() {
    String page = "import React from 'react';\n\nexport function Page() {\n  return null;\n}";
    String test = "import { describe, expect } from 'vitest';\ndescribe('x', () => {});";
    assertThat(AnswerText.singleFile("src/pages/Page.tsx", page + "\n\n" + test)).isEqualTo(page);
    String directive = "'use client';\nimport a from 'a';\nconst x = a;";
    assertThat(AnswerText.singleFile("src/a.tsx", directive)).isEqualTo(directive);
    String noTopImports = "const x = 1;\nimport b from 'b';";
    assertThat(AnswerText.singleFile("src/b.ts", noTopImports)).isEqualTo("const x = 1;");
  }

  @Test
  @DisplayName("stray tags are dropped even with blank lines around them")
  void strayTagsAndBlanks() {
    assertThat(AnswerText.singleFile("A.java", "\n<output>\n\nclass A {}\n</thinking>\n\n"))
        .isEqualTo("class A {}");
    assertThat(AnswerText.singleFile("a.html", "<p>x</p>\n</div>\n")).endsWith("</div>");
  }

  @Test
  @DisplayName("closers after a script's last top-level brace are dropped")
  void trailingClosers() {
    String body =
        "export default function A() {\n  return (\n    <div>\n      x\n    </div>\n  );\n}";
    String junk = "\n</div>\n  );\n}\n</div>\n  );\n}\n";
    assertThat(AnswerText.singleFile("src/A.tsx", body + junk)).isEqualTo(body);
    assertThat(AnswerText.singleFile("src/A.tsx", body)).isEqualTo(body);
    String routes = "export const r = [\n  {\n    a: 1,\n  },\n];";
    assertThat(AnswerText.singleFile("src/r.ts", routes)).isEqualTo(routes);
    assertThat(AnswerText.singleFile("A.java", "class A {\n}\n}\n")).isEqualTo("class A {\n}\n}");
  }

  @Test
  @DisplayName("a preface with no code after it is no file")
  void prefaceOnly() {
    String preface = "The call has 2 arguments. Here's the corrected file:";
    assertThat(AnswerText.singleFile("src/A.tsx", preface)).isEmpty();
    assertThat(AnswerText.singleFile("A.java", preface)).isEmpty();
    assertThat(AnswerText.singleFile("a.yml", "key:")).isEqualTo("key:");
    assertThat(AnswerText.singleFile("src/b.ts", "const a = 1;\n// note:")).endsWith("note:");
  }

  @Test
  @DisplayName("a TypeScript file sent twice is cut at its first import line, after code")
  void scriptSecondCopy() {
    String once =
        "// page\nimport { useState } from 'react';\nimport {\n  Link,\n  Route } from 'x';\n\n"
            + "export function Page() {\n  return null;\n}";
    assertThat(AnswerText.singleFile("src/pages/Page.tsx", once + "\n" + once.substring(8)))
        .isEqualTo(once);
    // the same import twice among the imports isn't a second copy
    String dupImports = "import a from 'a';\nimport a from 'a';\nconst x = 1;";
    assertThat(AnswerText.singleFile("src/a.ts", dupImports)).isEqualTo(dupImports);
    String noImports = "const x = 1;\nconst x = 1;";
    assertThat(AnswerText.singleFile("src/a.js", noImports)).isEqualTo(noImports);
    String css = "import a;\nbody {}\nimport a;";
    assertThat(AnswerText.singleFile("src/a.css", css)).isEqualTo(css);
    String comments = "import a from 'a';\n/* c\n * d */\n}\nimport a from 'a';";
    assertThat(AnswerText.singleFile("src/a.ts", comments)).isEqualTo(comments);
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
    assertThat(AnswerText.singleFile(path, test)).isEqualTo(test);
    assertThat(AnswerText.singleFile(path, test + "\n" + test)).isEqualTo(test);
  }

  @Test
  @DisplayName("plain content is kept")
  void plain() {
    assertThat(AnswerText.singleFile("a.ts", "export const a = 1;\n"))
        .isEqualTo("export const a = 1;");
  }

  @Test
  @DisplayName("a leading FILE line is dropped and a later marker cuts the rest")
  void markers() {
    String answer = "=== FILE: a.ts ===\nconst a = 1;\n=== END ===\n=== FILE: b.ts ===\nb\n";
    assertThat(AnswerText.singleFile("a.ts", answer)).isEqualTo("const a = 1;");
    assertThat(AnswerText.singleFile("a.ts", "x\n  === FILE: b.ts ===\ny")).isEqualTo("x");
  }

  @Test
  @DisplayName("a second copy of a Java class is cut at its package line")
  void secondJavaCopy() {
    String answer = "package a;\nclass A {}\npackage a;\nclass A { int x; }\n";
    assertThat(AnswerText.singleFile("A.java", answer)).isEqualTo("package a;\nclass A {}");
    assertThat(AnswerText.singleFile("A.txt", answer)).isEqualTo(answer.strip());
  }

  @Test
  @DisplayName("bare tag lines at the ends are dropped, except in markup files")
  void strayTags() {
    String answer = "<answer>\npackage a;\nclass A {}\n</parameter>\n  </antThinking>\n";
    assertThat(AnswerText.singleFile("A.java", answer)).isEqualTo("package a;\nclass A {}");
    assertThat(AnswerText.singleFile("A.java", "</x>\n<y>\n")).isEmpty();
    String html = "<html>\n<body></body>\n</html>\n";
    assertThat(AnswerText.singleFile("index.html", html)).isEqualTo(html.strip());
    assertThat(AnswerText.singleFile("App.tsx", ">\nimport x;\n</output>\n</invoke>"))
        .isEqualTo("import x;");
    assertThat(AnswerText.singleFile("README.md", "> quote\n>\n")).isEqualTo("> quote\n>");
  }

  @Test
  @DisplayName("empty answer stays empty")
  void empty() {
    assertThat(AnswerText.singleFile("a.ts", "")).isEmpty();
  }

  @Test
  @DisplayName("tidyExports: one default export, each name exported once")
  void tidyExports() {
    String page =
        "export function P() {\n  return null;\n}\n\n"
            + "export default P;\nexport { P };\nexport { P as default };\n"
            + "export { P as P };\nexport { P, Q, R as S };\nexport default P;\n";
    assertThat(AnswerText.tidyExports("src/P.tsx", page))
        .isEqualTo(
            "export function P() {\n  return null;\n}\n\n"
                + "export default P;\nexport { Q, R as S };\n");
    String declared = "export default function App() {}\nexport default App;\nexport { App };\n";
    assertThat(AnswerText.tidyExports("src/App.tsx", declared))
        .isEqualTo("export default function App() {}\nexport { App };\n");
    String fine = "const a = 1;\nexport { a };\nexport default a;\nexport { b } from './b';\n";
    assertThat(AnswerText.tidyExports("src/a.ts", fine)).isSameAs(fine);
    assertThat(AnswerText.tidyExports("src/a.ts", "export { , };\n")).isEmpty();
    assertThat(AnswerText.tidyExports("A.java", "export default P;\nexport default P;\n"))
        .isEqualTo("export default P;\nexport default P;\n");
    assertThat(AnswerText.tidyExports("src/a.ts", " ")).isEqualTo(" ");
    // Run 28: every page ended in a self-alias, "export const P = P;" (TS2300, TS2448, TS7022).
    String alias =
        "export function P() {\n  return null;\n}\n\nexport default P;\n"
            + "export const P = P;\nconst Q = Q;\nexport const R = P;\n";
    assertThat(AnswerText.tidyExports("src/P.tsx", alias))
        .isEqualTo(
            "export function P() {\n  return null;\n}\n\nexport default P;\n"
                + "export const R = P;\n");
  }

  @Test
  @DisplayName("checkedJson: strict JSON, trailing commas removed, tsconfig lenient")
  void checkedJson() {
    assertThat(AnswerText.checkedJson("a.ts", "{,")).isEqualTo("{,");
    assertThat(AnswerText.checkedJson("package.json", "")).isEmpty();
    assertThat(AnswerText.checkedJson("package.json", "{\"a\": 1}")).isEqualTo("{\"a\": 1}");
    assertThat(AnswerText.checkedJson("package.json", "{\"a\": [1,],\n \"b\": 2,\n}"))
        .isEqualTo("{\"a\": [1],\n \"b\": 2\n}");
    assertThat(AnswerText.checkedJson("package.json", "{\"a\": ")).isEmpty();
    String tsconfig = "{\n  // comment\n  \"compilerOptions\": {\"strict\": true,},\n}";
    assertThat(AnswerText.checkedJson("app/tsconfig.node.json", tsconfig)).isEqualTo(tsconfig);
    assertThat(AnswerText.checkedJson("tsconfig.json", "{ nope")).isEmpty();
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
    assertThat(AnswerText.withoutRepeatedMembers(file)).isEqualTo(file.subList(0, 6));
    assertThat(AnswerText.singleFile("src/main/java/a/Rules.java", String.join("\n", file)))
        .isEqualTo(String.join("\n", file.subList(0, 6)));
    // A method the class doesn't have, a second type, a brace at the end or none: kept.
    List<String> other = List.of("class A {", "  void a() {", "  }", "}", "public void b() {", "}");
    assertThat(AnswerText.withoutRepeatedMembers(other)).isEqualTo(other);
    List<String> second =
        List.of("class A {", "  public void a() {", "  }", "}", "public class a() {", "}");
    assertThat(AnswerText.withoutRepeatedMembers(second)).isEqualTo(second);
    List<String> field = List.of("class A {", "  int a;", "}", "", "int x;");
    assertThat(AnswerText.withoutRepeatedMembers(field)).isEqualTo(field);
    List<String> end = List.of("class A {", "}", "");
    assertThat(AnswerText.withoutRepeatedMembers(end)).isEqualTo(end);
    List<String> open = List.of("class A {", "  }");
    assertThat(AnswerText.withoutRepeatedMembers(open)).isEqualTo(open);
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
    assertThat(AnswerText.withoutLeadingScriptProse(answer))
        .containsExactly("import { a } from './a';", "", "describe('a', () => {});");
    // A comment, a directive or code before the imports stays, and so does a file with none.
    for (String head :
        List.of("// a test", "/**", "'use client';", "vi.mock('./a');", "const x = 1;")) {
      List<String> kept = List.of(head, "import { a } from './a';");
      assertThat(AnswerText.withoutLeadingScriptProse(kept)).isEqualTo(kept);
    }
    List<String> bare = List.of("Some words", "const a = 1;");
    assertThat(AnswerText.withoutLeadingScriptProse(bare)).isEqualTo(bare);
    List<String> blankOnly = List.of("", "```", "export const a = 1;");
    assertThat(AnswerText.withoutLeadingScriptProse(blankOnly)).isEqualTo(blankOnly);
    List<String> top = List.of("import a from 'a';", "a();");
    assertThat(AnswerText.withoutLeadingScriptProse(top)).isEqualTo(top);
    assertThat(
            AnswerText.singleFile(
                "src/a.test.ts", "I fixed the mocks.\n\nimport { a } from './a';\n\na();\n"))
        .isEqualTo("import { a } from './a';\n\na();");
    assertThat(
            AnswerText.singleFile(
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
    assertThat(AnswerText.withoutLeadingProse(answer))
        .containsExactly("package a.b;", "", "class A {}");
    // A licence or comment header stays, and so does a file with no package line.
    List<String> header = List.of("/*", " * Licence", " */", "// note", "package a;", "class A {}");
    assertThat(AnswerText.withoutLeadingProse(header)).isEqualTo(header);
    List<String> bare = List.of("Some words", "class A {}");
    assertThat(AnswerText.withoutLeadingProse(bare)).isEqualTo(bare);
    assertThat(
            AnswerText.singleFile(
                "src/main/java/a/b/A.java", "I'll fix it.\n\npackage a.b;\n\nclass A {}\n"))
        .isEqualTo("package a.b;\n\nclass A {}");
  }

  @Test
  @DisplayName("withoutTrailingProse: markdown notes after the code go; code after it stays")
  void trailingProse() {
    List<String> notes = List.of("class A {", "}", "", "- **Note**: x", "## Why", "1. y");
    assertThat(AnswerText.withoutTrailingProse(notes, false)).containsExactly("class A {", "}");
    List<String> javaProse = List.of("class A {", "}", "The class above does x.");
    assertThat(AnswerText.withoutTrailingProse(javaProse, true)).containsExactly("class A {", "}");
    assertThat(AnswerText.withoutTrailingProse(javaProse, false)).isEqualTo(javaProse);
    for (String code :
        List.of("record B() {}", "@Deprecated", "// end", "/* x */", "int x;", "{")) {
      List<String> more = List.of("class A {", "}", code);
      assertThat(AnswerText.withoutTrailingProse(more, true)).isEqualTo(more);
    }
    List<String> ends = List.of("const a = 1;", "};");
    assertThat(AnswerText.withoutTrailingProse(ends, false)).isEqualTo(ends);
    List<String> none = List.of("const a = 1;", "- x");
    assertThat(AnswerText.withoutTrailingProse(none, false)).isEqualTo(none);
    assertThat(AnswerText.singleFile("src/A.java", "class A {\n}\n\n- **Note**: x"))
        .isEqualTo("class A {\n}");
  }

  @Test
  @DisplayName("only script files are tidied")
  void scriptOnly() {
    String twice = "export default A;\nexport default B;";
    assertThat(AnswerText.tidyExports("a.java", twice)).isEqualTo(twice);
    assertThat(AnswerText.tidyExports("ts", twice)).isEqualTo(twice);
    assertThat(AnswerText.tidyExports("a.ts", twice)).isEqualTo("export default A;\n");
    assertThat(AnswerText.tidyExports("a.ts", "  \n ")).isEqualTo("  \n ");
  }

  @Test
  @DisplayName("a default in an export list goes when a default declaration exists")
  void defaultInList() {
    assertThat(
            AnswerText.tidyExports(
                "a.tsx", "export default function P() {}\nexport { P as default };\n"))
        .isEqualTo("export default function P() {}\n");
  }

  @Test
  @DisplayName("a default in an export list stays when nothing else is the default")
  void onlyDefaultInList() {
    String content = "function P() {}\nexport { P as default };";
    assertThat(AnswerText.tidyExports("a.tsx", content)).isSameAs(content);
    assertThat(AnswerText.tidyExports("a.ts", "const a = 1;\nexport {  };"))
        .isEqualTo("const a = 1;\n");
    assertThat(AnswerText.checkedJson("a.json", "  ")).isEqualTo("  ");
  }

  @Test
  @DisplayName("an export list that stays as it is leaves the file untouched")
  void unchangedList() {
    String content = "const A = 1;\n  export { A };";
    assertThat(AnswerText.tidyExports("a.ts", content)).isSameAs(content);
  }

  @Test
  @DisplayName("checkedJson leaves other files and valid JSON alone")
  void json() {
    assertThat(AnswerText.checkedJson("a.txt", "{,")).isEqualTo("{,");
    String tricky = "{\"a\": \",}\"}";
    assertThat(AnswerText.checkedJson("package.json", tricky)).isEqualTo(tricky);
    assertThat(AnswerText.checkedJson("package.json", "{\"a\": 1,}")).isEqualTo("{\"a\": 1}");
  }

  @Test
  @DisplayName("leading prose before an import is dropped only in scripts")
  void leadingScriptProse2() {
    assertThat(AnswerText.singleFile("notes.txt", "Some prose here.\nimport x"))
        .isEqualTo("Some prose here.\nimport x");
  }

  @Test
  @DisplayName("a second package line cuts only a Java file")
  void secondPackage() {
    String kt = "package a\nval x = 1\npackage b\nval y = 2";
    assertThat(AnswerText.singleFile("a.kt", kt)).isEqualTo(kt);
  }

  @Test
  @DisplayName("comments, blank lines, imports and stray tags are not code")
  void notCode() {
    String commented = "// header\nimport a from 'a';\nconst x = a;";
    assertThat(AnswerText.singleFile("a.ts", commented)).isEqualTo(commented);
    String tag = "import a from 'a';\n>\nimport b from 'b';\nconst x = a + b;";
    assertThat(AnswerText.singleFile("a.ts", tag)).isEqualTo(tag);
    String blank = "import a from 'a';\n\nimport b from 'b';\nconst x = a + b;";
    assertThat(AnswerText.singleFile("a.ts", blank)).isEqualTo(blank);
    String two = "import a from 'a';\nimport b from 'b';\nconst x = 1;";
    assertThat(AnswerText.singleFile("a.ts", two)).isEqualTo(two);
    String closer = "import a from 'a';\n});\nimport b from 'b';\nconst x = 1;";
    assertThat(AnswerText.singleFile("a.ts", closer)).isEqualTo(closer);
    String multi = "import {\n  a,\n  b\n} from 'x';\nimport c from 'c';\nconst y = 1;";
    assertThat(AnswerText.singleFile("a.ts", multi)).isEqualTo(multi);
  }

  @Test
  @DisplayName("a side-effect import is not code either")
  void sideEffectImport() {
    String css = "import a from 'a';\nimport './x.css';\nimport b from 'b';\nconst y = 1;";
    assertThat(AnswerText.singleFile("a.ts", css)).isEqualTo(css);
  }

  @Test
  @DisplayName("Java-only filters leave a script alone")
  void javaOnly() {
    String ts = "Here it is\npackage stuff;\nconst a = 1;";
    assertThat(AnswerText.singleFile("a.ts", ts)).isEqualTo(ts);
  }

  @Test
  @DisplayName("trailing notes go from source files only")
  void trailingNotes() {
    assertThat(AnswerText.singleFile("a.txt", "}\n- note")).isEqualTo("}\n- note");
    assertThat(AnswerText.singleFile("A.java", "class A {\n}\n- note")).isEqualTo("class A {\n}");
    assertThat(AnswerText.singleFile("a.ts", "const a = {\n};\n- note"))
        .isEqualTo("const a = {\n};");
  }

  @Test
  @DisplayName("withoutTrailingClosers cuts after the first top-level closer of the run")
  void trailingClosers2() {
    List<String> code = List.of("function a() {", "}", "const b = 1;");
    assertThat(AnswerText.withoutTrailingClosers(code)).isEqualTo(code);
    assertThat(AnswerText.withoutTrailingClosers(List.of("const a = {", "  b: 1", "};", ")", "};")))
        .containsExactly("const a = {", "  b: 1", "};");
    assertThat(AnswerText.withoutTrailingClosers(List.of("function a() {", "}", "</div>", "}")))
        .containsExactly("function a() {", "}");
    assertThat(AnswerText.withoutTrailingClosers(List.of("function a() {", "}", "</div>", "", ")")))
        .containsExactly("function a() {", "}");
  }

  @Test
  @DisplayName("withoutRepeatedMembers needs a closing brace")
  void repeatedMembers2() {
    List<String> lines = List.of("public void check(A a) {");
    assertThat(AnswerText.withoutRepeatedMembers(lines)).isEqualTo(lines);
  }

  @Test
  @DisplayName("withoutLeadingScriptProse starts at the first import or export")
  void leadingScript() {
    assertThat(
            AnswerText.withoutLeadingScriptProse(
                List.of("Here is the code.", "export const a = 1;")))
        .containsExactly("export const a = 1;");
    assertThat(AnswerText.withoutLeadingScriptProse(List.of("Here.", "import a from 'a';")))
        .containsExactly("import a from 'a';");
  }

  @Test
  @DisplayName("withoutLeadingProse keeps blank lines before the package")
  void leadingJava() {
    List<String> lines = List.of("", "package a;", "class A {}");
    assertThat(AnswerText.withoutLeadingProse(lines)).isEqualTo(lines);
    assertThat(AnswerText.withoutLeadingProse(List.of("Fixed it.", "package a;")))
        .containsExactly("package a;");
  }

  @Test
  @DisplayName("withoutTrailingProse finds a closer on the first line")
  void trailingProse2() {
    assertThat(AnswerText.withoutTrailingProse(List.of("}", "- note"), false)).containsExactly("}");
    assertThat(AnswerText.withoutTrailingProse(List.of("}", "just words"), true))
        .containsExactly("}");
    assertThat(AnswerText.withoutTrailingProse(List.of("}", "just words"), false))
        .containsExactly("}", "just words");
  }
}

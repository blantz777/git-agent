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

import com.lantz.gitagent.GitFixture;
import com.lantz.gitagent.config.GitAgentProperties;
import com.lantz.gitagent.git.GitRunner;
import com.lantz.gitagent.tools.AppGenerator.BuildOutcome;
import com.lantz.gitagent.tools.AppGenerator.Spec;
import com.lantz.gitagent.tools.CreateAppTool.AppType;
import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

@DisplayName("AppGenerator text helpers")
class AppGeneratorTextTest {

  @TempDir Path tmp;
  GitAgentProperties props;

  @BeforeEach
  void setUp() {
    props = new GitAgentProperties();
    props.setWorkspace(tmp.resolve("ws").toString());
    props.getCreateApp().setExtraPath("");
  }

  private static Map<String, String> map(String... kv) {
    Map<String, String> m = new LinkedHashMap<>();
    for (int i = 0; i < kv.length; i += 2) {
      m.put(kv[i], kv[i + 1]);
    }
    return m;
  }

  @Nested
  @DisplayName("tidyExports and checkedJson")
  class Exports {

    @Test
    @DisplayName("only script files are tidied")
    void scriptOnly() {
      String twice = "export default A;\nexport default B;";
      assertThat(AppGenerator.tidyExports("a.java", twice)).isEqualTo(twice);
      assertThat(AppGenerator.tidyExports("ts", twice)).isEqualTo(twice);
      assertThat(AppGenerator.tidyExports("a.ts", twice)).isEqualTo("export default A;\n");
      assertThat(AppGenerator.tidyExports("a.ts", "  \n ")).isEqualTo("  \n ");
    }

    @Test
    @DisplayName("a default in an export list goes when a default declaration exists")
    void defaultInList() {
      assertThat(
              AppGenerator.tidyExports(
                  "a.tsx", "export default function P() {}\nexport { P as default };\n"))
          .isEqualTo("export default function P() {}\n");
    }

    @Test
    @DisplayName("a default in an export list stays when nothing else is the default")
    void onlyDefaultInList() {
      String content = "function P() {}\nexport { P as default };";
      assertThat(AppGenerator.tidyExports("a.tsx", content)).isSameAs(content);
      assertThat(AppGenerator.tidyExports("a.ts", "const a = 1;\nexport {  };"))
          .isEqualTo("const a = 1;\n");
      assertThat(AppGenerator.checkedJson("a.json", "  ")).isEqualTo("  ");
    }

    @Test
    @DisplayName("an export list that stays as it is leaves the file untouched")
    void unchangedList() {
      String content = "const A = 1;\n  export { A };";
      assertThat(AppGenerator.tidyExports("a.ts", content)).isSameAs(content);
    }

    @Test
    @DisplayName("checkedJson leaves other files and valid JSON alone")
    void json() {
      assertThat(AppGenerator.checkedJson("a.txt", "{,")).isEqualTo("{,");
      String tricky = "{\"a\": \",}\"}";
      assertThat(AppGenerator.checkedJson("package.json", tricky)).isEqualTo(tricky);
      assertThat(AppGenerator.checkedJson("package.json", "{\"a\": 1,}")).isEqualTo("{\"a\": 1}");
    }
  }

  @Nested
  @DisplayName("singleFile and its line filters")
  class SingleFile {

    @Test
    @DisplayName("leading prose before an import is dropped only in scripts")
    void leadingScriptProse() {
      assertThat(AppGenerator.singleFile("notes.txt", "Some prose here.\nimport x"))
          .isEqualTo("Some prose here.\nimport x");
    }

    @Test
    @DisplayName("a second package line cuts only a Java file")
    void secondPackage() {
      String kt = "package a\nval x = 1\npackage b\nval y = 2";
      assertThat(AppGenerator.singleFile("a.kt", kt)).isEqualTo(kt);
    }

    @Test
    @DisplayName("comments, blank lines, imports and stray tags are not code")
    void notCode() {
      String commented = "// header\nimport a from 'a';\nconst x = a;";
      assertThat(AppGenerator.singleFile("a.ts", commented)).isEqualTo(commented);
      String tag = "import a from 'a';\n>\nimport b from 'b';\nconst x = a + b;";
      assertThat(AppGenerator.singleFile("a.ts", tag)).isEqualTo(tag);
      String blank = "import a from 'a';\n\nimport b from 'b';\nconst x = a + b;";
      assertThat(AppGenerator.singleFile("a.ts", blank)).isEqualTo(blank);
      String two = "import a from 'a';\nimport b from 'b';\nconst x = 1;";
      assertThat(AppGenerator.singleFile("a.ts", two)).isEqualTo(two);
      String closer = "import a from 'a';\n});\nimport b from 'b';\nconst x = 1;";
      assertThat(AppGenerator.singleFile("a.ts", closer)).isEqualTo(closer);
      String multi = "import {\n  a,\n  b\n} from 'x';\nimport c from 'c';\nconst y = 1;";
      assertThat(AppGenerator.singleFile("a.ts", multi)).isEqualTo(multi);
    }

    @Test
    @DisplayName("a side-effect import is not code either")
    void sideEffectImport() {
      String css = "import a from 'a';\nimport './x.css';\nimport b from 'b';\nconst y = 1;";
      assertThat(AppGenerator.singleFile("a.ts", css)).isEqualTo(css);
    }

    @Test
    @DisplayName("Java-only filters leave a script alone")
    void javaOnly() {
      String ts = "Here it is\npackage stuff;\nconst a = 1;";
      assertThat(AppGenerator.singleFile("a.ts", ts)).isEqualTo(ts);
    }

    @Test
    @DisplayName("trailing notes go from source files only")
    void trailingNotes() {
      assertThat(AppGenerator.singleFile("a.txt", "}\n- note")).isEqualTo("}\n- note");
      assertThat(AppGenerator.singleFile("A.java", "class A {\n}\n- note"))
          .isEqualTo("class A {\n}");
      assertThat(AppGenerator.singleFile("a.ts", "const a = {\n};\n- note"))
          .isEqualTo("const a = {\n};");
    }

    @Test
    @DisplayName("withoutTrailingClosers cuts after the first top-level closer of the run")
    void trailingClosers() {
      List<String> code = List.of("function a() {", "}", "const b = 1;");
      assertThat(AppGenerator.withoutTrailingClosers(code)).isEqualTo(code);
      assertThat(
              AppGenerator.withoutTrailingClosers(
                  List.of("const a = {", "  b: 1", "};", ")", "};")))
          .containsExactly("const a = {", "  b: 1", "};");
      assertThat(AppGenerator.withoutTrailingClosers(List.of("function a() {", "}", "</div>", "}")))
          .containsExactly("function a() {", "}");
      assertThat(
              AppGenerator.withoutTrailingClosers(
                  List.of("function a() {", "}", "</div>", "", ")")))
          .containsExactly("function a() {", "}");
    }

    @Test
    @DisplayName("withoutRepeatedMembers needs a closing brace")
    void repeatedMembers() {
      List<String> lines = List.of("public void check(A a) {");
      assertThat(AppGenerator.withoutRepeatedMembers(lines)).isEqualTo(lines);
    }

    @Test
    @DisplayName("withoutLeadingScriptProse starts at the first import or export")
    void leadingScript() {
      assertThat(
              AppGenerator.withoutLeadingScriptProse(
                  List.of("Here is the code.", "export const a = 1;")))
          .containsExactly("export const a = 1;");
      assertThat(AppGenerator.withoutLeadingScriptProse(List.of("Here.", "import a from 'a';")))
          .containsExactly("import a from 'a';");
    }

    @Test
    @DisplayName("withoutLeadingProse keeps blank lines before the package")
    void leadingJava() {
      List<String> lines = List.of("", "package a;", "class A {}");
      assertThat(AppGenerator.withoutLeadingProse(lines)).isEqualTo(lines);
      assertThat(AppGenerator.withoutLeadingProse(List.of("Fixed it.", "package a;")))
          .containsExactly("package a;");
    }

    @Test
    @DisplayName("withoutTrailingProse finds a closer on the first line")
    void trailingProse() {
      assertThat(AppGenerator.withoutTrailingProse(List.of("}", "- note"), false))
          .containsExactly("}");
      assertThat(AppGenerator.withoutTrailingProse(List.of("}", "just words"), true))
          .containsExactly("}");
      assertThat(AppGenerator.withoutTrailingProse(List.of("}", "just words"), false))
          .containsExactly("}", "just words");
    }
  }

  @Nested
  @DisplayName("outlines and file context")
  class Outlines {

    @Test
    @DisplayName("quoted braces of every kind don't open a block")
    void quotedBraces() {
      for (String q : List.of("'", "\"", "`")) {
        assertThat(
                AppGenerator.scriptOutline(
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
        assertThat(AppGenerator.scriptOutline(first + "\nexport const hidden = 1;\n});"))
            .as(first)
            .hasSize(1);
      }
      assertThat(AppGenerator.scriptOutline("export const a = 'a{';\nexport const b = 1;"))
          .containsExactly("export const a = 'a{';", "export const b = 1;");
      assertThat(AppGenerator.scriptOutline("export const q = 2 /"))
          .containsExactly("export const q = 2 /");
    }

    @Test
    @DisplayName("which top-level lines start a function whose returned keys are listed")
    void functionStarts() {
      String tail = "\nconst v = {\n  return { k };\n};";
      assertThat(AppGenerator.scriptOutline("export const f = x => }y = {" + tail))
          .containsExactly("export const f = x => }y", "  returns { k }");
      assertThat(AppGenerator.scriptOutline("type T = string" + tail))
          .containsExactly("type T = string");
      assertThat(AppGenerator.scriptOutline("export const f = () => 1;" + tail))
          .containsExactly("export const f = () => 1;");
      assertThat(AppGenerator.scriptOutline("export function f() { a;\n  return { k };\n}"))
          .containsExactly("export function f() { a;", "  returns { k }");
      assertThat(
              AppGenerator.scriptOutline(
                  "export const f = x => y = {\n  return { k };\n  name: 1,\n};"))
          .containsExactly("export const f = x => y", "  name: 1,", "}");
    }

    @Test
    @DisplayName("only a hook's own top-level return is listed")
    void onlyOwnReturn() {
      assertThat(
              AppGenerator.scriptOutline(
                  "export function useH() {\n  return { a };\n  foo, bar;\n}"))
          .containsExactly("export function useH()", "  returns { a }");
      assertThat(
              AppGenerator.scriptOutline(
                  "export function useI() {\n  return { a };\n  if (x) {\n    zed,\n  }\n}"))
          .containsExactly("export function useI()", "  returns { a }");
      assertThat(
              AppGenerator.scriptOutline(
                  "export function useJ() {\n  return {\n    a,\n    b: {\n      c: 1,\n"
                      + "    },\n  };\n}"))
          .containsExactly("export function useJ()", "  returns { a, b }");
      assertThat(
              AppGenerator.scriptOutline(
                  "export function useK() {\n  return { a };\n}\nexport function useL() {\n"
                      + "  if (x) {\n  }\n}"))
          .containsExactly("export function useK()", "  returns { a }", "export function useL()");
    }

    @Test
    @DisplayName("comment lines are skipped, even ones holding braces")
    void comments() {
      String hook = "export function useX() {\n  return { a, b };\n/* } */\n}";
      assertThat(AppGenerator.scriptOutline(hook)).containsExactly("export function useX()");
      String star = "export function useX() {\n  return { a, b };\n* }\n}";
      assertThat(AppGenerator.scriptOutline(star)).containsExactly("export function useX()");
      for (String note : List.of("// note;", "* note;", "/* note;")) {
        String afterOneLiner =
            "export function f() { return 1; }\n" + note + "\nconst v = {\n  return { k };\n};";
        assertThat(AppGenerator.scriptOutline(afterOneLiner))
            .as(note)
            .containsExactly("export function f() { return 1; }", "  returns { k }");
      }
      assertThat(
              AppGenerator.scriptOutline(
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
      assertThat(AppGenerator.scriptOutline(one))
          .containsExactly(
              "export function useA()", "  returns { x, setX, reload }", "export const after = 1;");
      String many =
          "export const useB = () => {\n  return {\n    loading,\n    ...state,\n"
              + "    remove(id) {\n      go(id);\n    },\n  };\n};";
      assertThat(AppGenerator.scriptOutline(many))
          .containsExactly("export const useB = () =>", "  returns { loading, ...state, remove }");
      String open = "export function useC() {\n  return { a, b\n  };\n}";
      assertThat(AppGenerator.scriptOutline(open))
          .containsExactly("export function useC()", "  returns { a }");
      String arrow = "export const f = () => 1;\n  return { a };\nexport const g = 2;";
      assertThat(AppGenerator.scriptOutline(arrow))
          .containsExactly("export const f = () => 1;", "export const g = 2;");
      String nested = "export function useE() {\n  if (x) {\n    return { a, b };\n  }\n}";
      assertThat(AppGenerator.scriptOutline(nested)).containsExactly("export function useE()");
      String keys = "k".repeat(150) + ", " + "m".repeat(149) + ", n";
      List<String> longKeys =
          AppGenerator.scriptOutline("export function useF() {\n  return { " + keys + " };\n}");
      assertThat(longKeys.get(1))
          .isEqualTo("  returns { " + keys.substring(0, 300) + "… }")
          .hasSize("  returns { ".length() + 300 + 1 + 2);
      String exact = "k".repeat(150) + ", " + "m".repeat(148);
      assertThat(
              AppGenerator.scriptOutline("export function useG() {\n  return { " + exact + " };\n}")
                  .get(1))
          .isEqualTo("  returns { " + exact + " }");
    }

    @Test
    @DisplayName("members of exported blocks, cut at 160 characters")
    void members() {
      String api =
          "export const api = {\n  list: () => get('/x'),\n  remove(id: number) {\n"
              + "    return del(id);\n  },\n};\nexport const z = 1;";
      assertThat(AppGenerator.scriptOutline(api))
          .containsExactly(
              "export const api",
              "  list: () => get('/x'),",
              "  remove(id: number)",
              "}",
              "export const z = 1;");
      String member = "a".repeat(155) + ": string;";
      assertThat(AppGenerator.scriptOutline("export interface P {\n  " + member + "\n}").get(1))
          .isEqualTo("  " + member.substring(0, 160) + "…");
      String fits = "a".repeat(151) + ": string;";
      assertThat(AppGenerator.scriptOutline("export interface P {\n  " + fits + "\n}").get(1))
          .isEqualTo("  " + fits);
      assertThat(AppGenerator.scriptOutline("interface Props {\n  name: string;\n}\nconst x = 1;"))
          .containsExactly("interface Props", "  name: string;", "}");
      assertThat(AppGenerator.scriptOutline("export function f() {\n  name: string;\n}"))
          .containsExactly("export function f()");
      assertThat(AppGenerator.scriptOutline("export type T = { a: 1 };\n  b: 2;"))
          .containsExactly("export type T = { a: 1 };");
    }

    @Test
    @DisplayName("filesContext puts files the hint names first, stems of three or more letters")
    void hintOrder() {
      Map<String, String> files = map("src/ab.ts", "export const ab = 1;", "src/zzz.ts", "x");
      String ctx = AppGenerator.filesContext(files, "none", 10_000, "fix ab here");
      assertThat(ctx.indexOf("=== FILE: src/zzz.ts"))
          .isLessThan(ctx.indexOf("=== FILE: src/ab.ts"));
      String nul = AppGenerator.filesContext(files, "none", 10_000, null);
      assertThat(nul.indexOf("=== FILE: src/zzz.ts"))
          .isLessThan(nul.indexOf("=== FILE: src/ab.ts"));
      Map<String, String> three = map("src/abc.ts", "1", "src/zzz.ts", "2");
      String named = AppGenerator.filesContext(three, "none", 10_000, "abc");
      assertThat(named.indexOf("=== FILE: src/abc.ts"))
          .isLessThan(named.indexOf("=== FILE: src/zzz.ts"));
    }

    @Test
    @DisplayName("codeUnderTest finds files by a whole-word stem of three or more characters")
    void refersTo() {
      Map<String, String> files =
          map(
              "src/test/java/p/T.java",
              "load a.env now; uses Makefile and Ab",
              ".env",
              "K=V",
              "Makefile",
              "all:",
              "src/Ab.ts",
              "ab");
      String ctx = AppGenerator.codeUnderTest("src/test/java/p/T.java", files);
      assertThat(ctx)
          .contains("=== FILE: .env ===")
          .contains("=== FILE: Makefile ===")
          .doesNotContain("src/Ab.ts");
    }

    @Test
    @DisplayName("generationOrder handles odd paths")
    void order() {
      assertThat(AppGenerator.generationOrder(List.of("src//foo.ts", "src/types/a.ts")))
          .containsExactly("src/types/a.ts", "src//foo.ts");
      assertThat(
              AppGenerator.generationOrder(
                  List.of("src/main/java/p/x./FooApplication", "src/main/java/p/seed/S.java")))
          .containsExactly("src/main/java/p/seed/S.java", "src/main/java/p/x./FooApplication");
      assertThat(
              AppGenerator.generationOrder(
                  List.of("src/main/java/p/web/Foo", "src/main/java/p/service/Bar")))
          .containsExactly("src/main/java/p/service/Bar", "src/main/java/p/web/Foo");
    }
  }

  @Nested
  @DisplayName("repair plan lines")
  class RepairLines {

    @Test
    @DisplayName("missingClassLines: classes in the app's packages, numbered")
    void missingClasses() {
      Map<String, String> files =
          map(
              "src/main/java/com/example/shop/web/BarController.java",
              "package com.example.shop.web;\nclass BarController {}",
              "src/main/java/org/other/Ext.java",
              "package org.other;\nclass Ext {}");
      String out =
          "symbol:   class FooService\n  location: class com.example.shop.web.BarController\n"
              + "symbol:   class OtherService\n  location: class org.other.Ext\n"
              + "symbol:   class GoneException\n  location: package com.example.shop.error\n"
              + "symbol:   class Outside\n  location: package org.other\n";
      assertThat(AppGenerator.missingClassLines(out, "com.example.shop", files))
          .isEqualTo(
              "\n900. src/main/java/com/example/shop/web/FooService.java — create class FooService"
                  + " in package com.example.shop.web: the build uses it but no file defines it"
                  + "\n901. src/main/java/com/example/shop/error/GoneException.java — create class"
                  + " GoneException in package com.example.shop.error: the build uses it but no"
                  + " file defines it");
      assertThat(AppGenerator.missingClassLines(null, "com.example.shop", files)).isEmpty();
      assertThat(AppGenerator.missingClassLines(out, null, files)).isEmpty();
      String nullPkg = "symbol:   class Foo\n  location: package null.x\n";
      assertThat(AppGenerator.missingClassLines(nullPkg, null, files)).isEmpty();
      Map<String, String> base =
          map("src/main/java/com/example/shop/Bar.java", "package com.example.shop;\nclass Bar {}");
      String exact =
          "symbol:   class FooService\n  location: class com.example.shop.Bar\n"
              + "symbol:   class GoneException\n  location: package com.example.shop\n";
      assertThat(AppGenerator.missingClassLines(exact, "com.example.shop", base))
          .isEqualTo(
              "\n900. src/main/java/com/example/shop/FooService.java — create class FooService"
                  + " in package com.example.shop: the build uses it but no file defines it"
                  + "\n901. src/main/java/com/example/shop/GoneException.java — create class"
                  + " GoneException in package com.example.shop: the build uses it but no file"
                  + " defines it");
      assertThat(AppGenerator.packageOf("x.Nope", files)).isNull();
      assertThat(AppGenerator.packageOf("x.Nope", Map.of())).isNull();
    }

    @Test
    @DisplayName("missingMethodLines: the main class's file only, numbered")
    void missingMethods() {
      Map<String, String> files =
          map(
              "src/main/java/p/Foo.java", "",
              "src/test/java/p/Foo.java", "",
              "src/main/java/p/Bar.java", "",
              "src/main/java/p/Baz.java", "");
      String out =
          "symbol:   method getErrors()\n  location: variable ex of type p.Foo\n"
              + "symbol:   method run(int)\n  location: class p.Baz\n";
      assertThat(AppGenerator.missingMethodLines(out, files))
          .isEqualTo(
              "\n980. src/main/java/p/Foo.java — add the method(s) the build calls on this class"
                  + " but it lacks: getErrors() (or, if one doesn't belong here, the caller must"
                  + " change)\n981. src/main/java/p/Baz.java — add the method(s) the build calls"
                  + " on this class but it lacks: run(int) (or, if one doesn't belong here, the"
                  + " caller must change)");
    }

    @Test
    @DisplayName("childrenPropLines skips a location past the file's end")
    void childrenPastEnd() {
      String out =
          "src/App.tsx(2,1): error TS2559: Type '{ children: Element; }' has no properties in"
              + " common with type 'IntrinsicAttributes'.";
      assertThat(AppGenerator.childrenPropLines(out, map("src/App.tsx", "<Main>x</Main>")))
          .isEmpty();
    }

    @Test
    @DisplayName("importedFile resolves relative and alias imports only")
    void imported() {
      assertThat(
              AppGenerator.importedFile(
                  "src/App.tsx", "import X from 'react';", "X", map("src/react.tsx", "")))
          .isNull();
      assertThat(
              AppGenerator.importedFile("App.tsx", "import X from './X';", "X", map("X.tsx", "")))
          .isEqualTo("X.tsx");
      assertThat(AppGenerator.importedFile("src/App.tsx", "const X = 1;", "X", map())).isNull();
      assertThat(
              AppGenerator.importedFile(
                  "src/App.tsx", "import X from './X';", "X", map("src/Y.tsx", "")))
          .isNull();
    }

    @Test
    @DisplayName("returnTypeLines: a hook's function only when the value is void")
    void returnTypes() {
      String page =
          "import { useThing } from './useThing';\nconst { load } = useThing();\n"
              + "const x = await load();\n";
      Map<String, String> files = map("src/P.tsx", page, "src/useThing.ts", "");
      String out =
          "src/P.tsx(3,7): error TS2322: Type 'string' is not assignable to type 'number'.";
      assertThat(AppGenerator.returnTypeLines(out, files)).isEmpty();
      String unimported = "const x = await load();\n";
      assertThat(
              AppGenerator.returnTypeLines(
                  "src/Q.tsx(1,7): error TS2322: Type 'A' is not assignable to type 'B'.",
                  Map.of("src/Q.tsx", unimported)))
          .isEmpty();
    }

    @Test
    @DisplayName("returnTypeLines: a callee whose declared type differs is not named; two are")
    void returnTypeNumbering() {
      String page =
          "import { getA } from './a';\nimport { getB } from './b';\n"
              + "const a = await getA();\nconst b = await getB();\n";
      Map<String, String> files =
          map(
              "src/P.tsx",
              page,
              "src/a.ts",
              "export async function getA(): Promise<A> {",
              "src/b.ts",
              "export async function getB(): Promise<B> {");
      String out =
          "src/P.tsx(3,7): error TS2322: Type 'A' is not assignable to type 'X'.\n"
              + "src/P.tsx(4,7): error TS2322: Type 'B' is not assignable to type 'Y'.";
      assertThat(AppGenerator.returnTypeLines(out, files))
          .startsWith("\n980. src/a.ts — getA is declared to return A")
          .contains("\n981. src/b.ts — getB is declared to return B");
      String other = "src/P.tsx(3,7): error TS2322: Type 'C' is not assignable to type 'X'.";
      assertThat(AppGenerator.returnTypeLines(other, files)).isEmpty();
    }

    @Test
    @DisplayName("numbered lines count up")
    void numbering() {
      assertThat(
              AppGenerator.namedFileLines(
                  "src/a.ts(1,1): error\nsrc/b.ts(2,2): error",
                  map("src/a.ts", "", "src/b.ts", "")))
          .isEqualTo(
              "\n950. src/a.ts — fix the errors the build output reports in this file"
                  + "\n951. src/b.ts — fix the errors the build output reports in this file");
      assertThat(AppGenerator.testRepairLines(new LinkedHashSet<>(List.of("A", "B"))))
          .isEqualTo(
              "\n1. A — fix this test to call the code as it is declared"
                  + "\n2. B — fix this test to call the code as it is declared");
      Map<String, String> files =
          map("src/main/java/p/Foo.java", "", "src/main/java/p/Bar.java", "");
      String frames =
          "(at p.Foo.a(Foo.java:3))\n(at p.Gone.b(Gone.java:4))\n(at p.Bar.c(Other.java:5))\n"
              + "(at p.Bar.d(Bar.java:6))";
      assertThat(AppGenerator.codeFrameLines(frames, files, 2))
          .isEqualTo(
              "\n3. src/main/java/p/Foo.java — the failing tests stop in this code (Foo.java:3);"
                  + " if what they expect is what the app should do, fix this code, else leave it"
                  + " as it is\n4. src/main/java/p/Bar.java — the failing tests stop in this code"
                  + " (Bar.java:6); if what they expect is what the app should do, fix this code,"
                  + " else leave it as it is");
      assertThat(AppGenerator.names("see /x.ts here", "/x.ts")).isFalse();
    }
  }

  @Nested
  @DisplayName("placed")
  class Placed {

    @Test
    @DisplayName("a non-test name under src/test stays a main rules file")
    void testFolderMainName() {
      Set<String> templated = Set.of("src/main/java/p/service/TaskRules.java");
      assertThat(AppGenerator.placed(templated, "src/test/java/p/x/TaskRules.java"))
          .isEqualTo("src/main/java/p/service/TaskRules.java");
    }
  }

  // ── Through an instance ─────────────────────────────────────────────────

  private final AtomicInteger coderCalls = new AtomicInteger();

  private AppGenerator generator(List<String> answers, BuildVerifier verifier) {
    return new AppGenerator(
        new GitRunner(props),
        props,
        verifier,
        GitFixture.model(p -> ""),
        GitFixture.model(
            p -> {
              int i = coderCalls.getAndIncrement();
              return answers.get(Math.min(i, answers.size() - 1));
            }));
  }

  @Nested
  @DisplayName("fixFile and writeFile")
  class Fixing {

    private final Spec backend =
        new Spec("A shop", "shop-api", AppType.BACKEND, 8180, "", "com.example.shop");

    private String fix(String answer) {
      props.getCreateApp().setEditRepairs(true);
      props.getCreateApp().setEditMinLines(1);
      String current = "one\ntwo\nthree\nfour\nfive";
      AppGenerator g = generator(List.of(answer, "SECOND"), new BuildVerifier(props));
      return g.fixFile(backend, "plan", map("notes.txt", current), "notes.txt", "fix it");
    }

    @Test
    @DisplayName("a whole-file answer of at least the share of lines is used")
    void wholeAnswer() {
      assertThat(fix("uno\ndos\ntres")).isEqualTo("uno\ndos\ntres");
      assertThat(coderCalls.get()).isEqualTo(1);
    }

    @Test
    @DisplayName("a shorter answer is rewritten whole by the repair coder")
    void shortAnswerRepairCoder() {
      props.getCreateApp().setEditRepairs(true);
      props.getCreateApp().setEditMinLines(1);
      AtomicInteger repairCalls = new AtomicInteger();
      AppGenerator g =
          new AppGenerator(
              new GitRunner(props),
              props,
              new BuildVerifier(props),
              GitFixture.model(p -> ""),
              GitFixture.model(p -> "CODER"),
              GitFixture.model(p -> repairCalls.getAndIncrement() == 0 ? "uno\ndos" : "REPAIR"),
              GitFixture.model(p -> ""));
      String current = "one\ntwo\nthree\nfour\nfive";
      assertThat(g.fixFile(backend, "plan", map("notes.txt", current), "notes.txt", "fix it"))
          .isEqualTo("REPAIR");
    }

    @Test
    @DisplayName("a shorter answer is rewritten whole")
    void shortAnswer() {
      assertThat(fix("uno\ndos")).isEqualTo("SECOND");
      assertThat(coderCalls.get()).isEqualTo(2);
    }

    @Test
    @DisplayName("without a core, a frontend file's /api paths stay")
    void noCore() {
      String code =
          "import { request } from '@app/core/api/client';\n"
              + "export const x = () => request('/api/items');";
      AppGenerator g = generator(List.of(code), new BuildVerifier(props));
      Spec web = new Spec("A shop", "shop-web", AppType.REACT, 8180, "", "com.example.shop");
      assertThat(g.writeFile(web, "plan", map(), "src/api/x.ts", "write it", null))
          .contains("request('/api/items')");
    }
  }

  // ── pruneOptional ───────────────────────────────────────────────────────

  /** A verifier whose build passes when the build file on disk satisfies a predicate. */
  static final class FakeVerifier extends BuildVerifier {
    final Predicate<String> passes;
    final List<String> builds = new ArrayList<>();

    FakeVerifier(GitAgentProperties props, Predicate<String> passes) {
      super(props);
      this.passes = passes;
    }

    @Override
    public Result run(File treeDir, String command, Duration timeout, Map<String, String> env) {
      String build;
      try {
        build = Files.readString(treeDir.toPath().resolve("build.gradle.kts"));
      } catch (IOException e) {
        throw new UncheckedIOException(e);
      }
      builds.add(build);
      return new Result(passes.test(build) ? Status.PASSED : Status.FAILED, "out");
    }
  }

  private static final String MAIL = "spring-boot-starter-mail";
  private static final String ASPECT = "spring-boot-starter-aspectj";
  private static final String CACHE = "spring-boot-starter-cache";

  private static String buildFile(String... artifacts) {
    StringBuilder sb =
        new StringBuilder("dependencies {\n    " + OptionalDependencies.START + "\n");
    for (String a : artifacts) {
      sb.append("    implementation(\"org.springframework.boot:").append(a).append("\")\n");
    }
    return sb.append("    ").append(OptionalDependencies.END).append("\n}\n").toString();
  }

  @Nested
  @DisplayName("pruneOptional")
  class Prune {

    private final Spec spec =
        new Spec("A shop", "shop-api", AppType.BACKEND, 8180, "", "com.example.shop");
    private final BuildOutcome out =
        new BuildOutcome(
            new BuildVerifier.Result(BuildVerifier.Status.PASSED, "ok"), 1, List.of(), List.of());

    private String prune(FakeVerifier v, Map<String, String> files) {
      File repo = tmp.resolve("repo").toFile();
      repo.mkdirs();
      return generator(List.of(""), v)
          .pruneOptional(spec, repo, "build", files, out)
          .dependencies();
    }

    @Test
    @DisplayName("nothing listed: the outcome as it was, no build")
    void nothingListed() {
      FakeVerifier v = new FakeVerifier(props, b -> true);
      File repo = tmp.toFile();
      AppGenerator g = generator(List.of(""), v);
      assertThat(g.pruneOptional(spec, repo, "build", map(), out)).isSameAs(out);
      assertThat(g.pruneOptional(spec, repo, "build", map("build.gradle.kts", "x"), out))
          .isSameAs(out);
      assertThat(v.builds).isEmpty();
    }

    @Test
    @DisplayName("used dependencies are kept without a build")
    void usedOnly() {
      FakeVerifier v = new FakeVerifier(props, b -> true);
      Map<String, String> files =
          map(
              "build.gradle.kts",
              buildFile(CACHE),
              "src/main/java/p/App.java",
              "@EnableCaching class App {}");
      assertThat(prune(v, files)).isEqualTo("kept " + CACHE + " (the code uses them)");
      assertThat(v.builds).isEmpty();
    }

    @Test
    @DisplayName("unused ones that build without them all go in one build")
    void allRemoved() {
      FakeVerifier v = new FakeVerifier(props, b -> true);
      Map<String, String> files = map("build.gradle.kts", buildFile(MAIL, ASPECT));
      assertThat(prune(v, files))
          .isEqualTo(
              "removed " + MAIL + ", " + ASPECT + " (unused; the build passes without them)");
      assertThat(v.builds).hasSize(1);
      assertThat(files.get("build.gradle.kts")).doesNotContain(MAIL).doesNotContain(ASPECT);
    }

    @Test
    @DisplayName("when the build fails without all, each is tried alone")
    void oneAtATime() {
      FakeVerifier v = new FakeVerifier(props, b -> b.contains(MAIL));
      Map<String, String> files = map("build.gradle.kts", buildFile(MAIL, ASPECT));
      assertThat(prune(v, files))
          .isEqualTo(
              "kept "
                  + MAIL
                  + " (the build fails without them); removed "
                  + ASPECT
                  + " (unused; the build passes without them)");
      assertThat(v.builds).hasSize(3);
    }

    @Test
    @DisplayName("a single candidate that fails is kept after one build")
    void singleNeeded() {
      FakeVerifier v = new FakeVerifier(props, b -> b.contains(MAIL));
      Map<String, String> files = map("build.gradle.kts", buildFile(MAIL));
      assertThat(prune(v, files)).isEqualTo("kept " + MAIL + " (the build fails without them)");
      assertThat(v.builds).hasSize(1);
      assertThat(files.get("build.gradle.kts")).contains(MAIL);
    }
  }
}

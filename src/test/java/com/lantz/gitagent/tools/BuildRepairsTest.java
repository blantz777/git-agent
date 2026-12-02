package com.lantz.gitagent.tools;

import static org.assertj.core.api.Assertions.assertThat;

import com.lantz.gitagent.config.GitAgentProperties;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BuildRepairsTest {

  @TempDir Path tmp;

  private static BuildVerifier.Result failed(String out) {
    return new BuildVerifier.Result(BuildVerifier.Status.FAILED, out);
  }

  private Path results() throws Exception {
    return Files.createDirectories(tmp.resolve("build/test-results/test"));
  }

  @Test
  void withTestFailures_readsTheReports() throws Exception {
    Path dir = results();
    Files.writeString(
        dir.resolve("TEST-com.example.shop.FooTest.xml"),
        "<testsuite><testcase classname='com.example.shop.FooTest' name='ok'/>"
            + "<testcase classname='com.example.shop.FooTest' name='bad'>"
            + "<failure message='expected: 1&#10;but was: 2' type='AssertionError'>"
            + "AssertionError\n  at org.junit.Assert.fail(Assert.java:1)\n"
            + "  at com.example.shop.Foo.run(Foo.java:12)\n</failure></testcase>"
            + "<testcase classname='com.example.shop.BarTest' name='boom'>"
            + "<error message='' type='java.lang.NullPointerException'>NPE</error></testcase>"
            + "</testsuite>");
    Files.writeString(dir.resolve("TEST-broken.xml"), "<not xml");
    Files.writeString(dir.resolve("notes.txt"), "x");
    Map<String, String> files = Map.of("src/test/java/com/example/shop/FooTest.java", "x");
    BuildVerifier.Result r =
        BuildRepairs.withTestFailures(
            failed("84 tests completed, 2 failed"), tmp.toFile(), files, "com.example.shop");
    assertThat(r.output())
        .contains("Failed tests (build/test-results):")
        .contains(
            "FAILED src/test/java/com/example/shop/FooTest.java FooTest.bad: expected: 1 (at"
                + " com.example.shop.Foo.run(Foo.java:12))")
        .contains("FAILED com.example.shop.BarTest BarTest.boom: java.lang.NullPointerException");
    BuildScore score = BuildScore.of(r, files);
    assertThat(score.stage()).isEqualTo(BuildScore.LATER);
    assertThat(score.errors()).isEqualTo(2);
    assertThat(score.describe()).isEqualTo("compiles; a later step fails, 2 failed tests");
  }

  @Test
  void withTestFailures_leftAlone() throws Exception {
    BuildVerifier.Result passed = new BuildVerifier.Result(BuildVerifier.Status.PASSED, "ok");
    assertThat(BuildRepairs.withTestFailures(passed, tmp.toFile(), Map.of(), "p")).isSameAs(passed);
    BuildVerifier.Result compile = failed("Foo.java:3: error: x");
    assertThat(BuildRepairs.withTestFailures(compile, tmp.toFile(), Map.of(), "p"))
        .isSameAs(compile);
    BuildVerifier.Result tests = failed("1 test completed, 1 failed");
    assertThat(BuildRepairs.withTestFailures(tests, tmp.toFile(), Map.of(), null)).isSameAs(tests);
    // no reports directory
    assertThat(BuildRepairs.withTestFailures(tests, tmp.toFile(), Map.of(), "p")).isSameAs(tests);
    // reports, but nothing failed
    Files.writeString(
        results().resolve("TEST-a.xml"),
        "<testsuite><testcase classname='a.B' name='c'/></testsuite>");
    assertThat(BuildRepairs.withTestFailures(tests, tmp.toFile(), Map.of(), "p")).isSameAs(tests);
  }

  @Test
  void testFailures_capAndLongMessages() throws Exception {
    Path dir = results();
    StringBuilder xml = new StringBuilder("<testsuite>");
    for (int i = 0; i < BuildRepairs.MAX_FAILURES + 5; i++) {
      xml.append("<testcase classname='a.B' name='t")
          .append(i)
          .append("'><failure message='")
          .append("m".repeat(BuildRepairs.MAX_MESSAGE + 10))
          .append("'>no frame</failure></testcase>");
    }
    Files.writeString(dir.resolve("TEST-a.B.xml"), xml.append("</testsuite>").toString());
    var lines = BuildRepairs.testFailures(dir.toFile(), Map.of(), "p");
    assertThat(lines).hasSize(BuildRepairs.MAX_FAILURES);
    assertThat(lines.get(0)).endsWith("…").doesNotContain("(at");
  }

  @Test
  void testFailures_rootCause() throws Exception {
    Path dir = results();
    Files.writeString(
        dir.resolve("TEST-a.AppTests.xml"),
        "<testsuite><testcase classname='a.AppTests' name='ctx'>"
            + "<failure message='Failed to load ApplicationContext' type='ISE'>ISE\n"
            + "Caused by: org.x.BeanCreationException: bean\n  at a.b(C.java:1)\n"
            + "Caused by: org.x.PropertyReferenceException: No property 'departmentId' found\n"
            + "</failure></testcase></testsuite>");
    var lines = BuildRepairs.testFailures(dir.toFile(), Map.of(), "p");
    assertThat(lines)
        .containsExactly(
            "FAILED a.AppTests AppTests.ctx: Failed to load ApplicationContext — root cause:"
                + " org.x.PropertyReferenceException: No property 'departmentId' found");
  }

  @Test
  void missingPackages_added() {
    Map<String, String> files = new LinkedHashMap<>();
    files.put(
        "package.json",
        "{\"dependencies\": {\"@mui/material\": \"^6.1.0\", \"react\": \"^18\"},"
            + " \"devDependencies\": {\"@types/x\": \"^1\"}}");
    String out =
        "src/A.tsx(1,8): error TS2307: Cannot find module '@mui/icons-material/Delete' or its"
            + " corresponding type declarations.\n"
            + "src/A.tsx(2,8): error TS2307: Cannot find module '@mui/icons-material' or its\n"
            + "src/B.tsx(2,8): error TS2307: Cannot find module 'axios' or its\n"
            + "src/B.tsx(3,8): error TS2307: Cannot find module 'left-pad' or its\n"
            + "src/B.tsx(4,8): error TS2307: Cannot find module '@types/x' or its\n"
            + "src/B.tsx(4,8): error TS2307: Cannot find module '@other/y' or its\n"
            + "src/B.tsx(5,8): error TS2307: Cannot find module './local' or its\n"
            + "src/B.tsx(6,8): error TS2307: Cannot find module '@/alias' or its\n"
            + "src/B.tsx(7,8): error TS2307: Cannot find module 'react' or its\n"
            + "src/B.tsx(8,8): error TS2307: Cannot find module 'node:fs' or its\n";
    ImportFixer.Fixes fixes = BuildRepairs.missingPackages(out, files);
    assertThat(fixes.changed()).containsOnlyKeys("package.json");
    assertThat(files.get("package.json"))
        .contains("\"axios\" : \"1.7.9\"")
        .doesNotContain("icons-material")
        .doesNotContain("left-pad")
        .doesNotContain("@other/y")
        .doesNotContain("latest")
        .doesNotContain("local")
        .doesNotContain("alias")
        .doesNotContain("\"node\"");
    assertThat(fixes.notes())
        .containsExactly(
            "package.json: added axios 1.7.9 (imported, not listed)",
            "package.json: did not add @mui/icons-material, left-pad, @other/y (imported, not"
                + " listed): not on git-agent.create-app.npm-allowlist; add it there with a pinned"
                + " version (name@1.2.3), or change the code not to need it");
    ImportFixer.Fixes again = BuildRepairs.missingPackages(out, files);
    assertThat(again.changed()).isEmpty();
    assertThat(again.notes()).singleElement().asString().startsWith(BuildRepairs.NOT_ADDED);
  }

  @Test
  void missingPackages_customAllowlist() {
    Map<String, String> files =
        new LinkedHashMap<>(Map.of("package.json", "{\"dependencies\": {}}"));
    String out = "x(1,1): error TS2307: Cannot find module 'left-pad' or its";
    BuildRepairs.missingPackages(out, files, Map.of("left-pad", "1.3.0"));
    assertThat(files.get("package.json")).contains("\"left-pad\" : \"1.3.0\"");
  }

  @Test
  void missingPackages_viteConfigImport() {
    Map<String, String> files =
        new LinkedHashMap<>(Map.of("package.json", "{\"devDependencies\": {\"vite\": \"^5\"}}"));
    String out =
        "Error [ERR_MODULE_NOT_FOUND]: Cannot find package '@vitejs/plugin-react' imported from"
            + " /x/vite.config.ts.timestamp-1.mjs\n";
    BuildRepairs.missingPackages(out, files);
    assertThat(files.get("package.json")).contains("\"@vitejs/plugin-react\" : \"6.3.0\"");
  }

  @Test
  void jsxInTs() {
    Map<String, String> files = new LinkedHashMap<>();
    files.put("src/routes/index.ts", "export const r = [{ element: <List />, x: <a>b</a> }];\n");
    files.put("src/types.ts", "export const n = a < B && c > d;\n");
    files.put("src/ok.ts", "const x = <List />;\n");
    files.put("src/types.d.ts", "declare const x: Array<Foo>;\n");
    String out =
        "src/routes/index.ts(15,29): error TS1005: '>' expected.\n"
            + "src/types.ts(1,1): error TS1005: ';' expected.\n"
            + "src/types.d.ts(1,1): error TS1005: ';' expected.\n";
    ImportFixer.Fixes fixes = BuildRepairs.jsxInTs(out, files);
    assertThat(fixes.changed()).containsOnlyKeys("src/routes/index.ts", "src/routes/index.tsx");
    assertThat(fixes.changed().get("src/routes/index.ts")).isNull();
    assertThat(files).doesNotContainKey("src/routes/index.ts");
    assertThat(files.get("src/routes/index.tsx")).contains("<List />");
    assertThat(fixes.notes())
        .containsExactly("src/routes/index.ts: renamed to src/routes/index.tsx (it has JSX)");
    assertThat(BuildRepairs.jsxInTs(null, files).changed()).isEmpty();
  }

  @Test
  void overloadedBodyStubs() {
    String test = "src/test/java/p/TailorServiceTest.java";
    Map<String, String> files = new LinkedHashMap<>();
    files.put(
        test,
        "RestClient.RequestBodySpec bodySpec;\n"
            + "when(bodySpec.body(any())).thenReturn(bodySpec);\n"
            + "when(bodySpec.body( any() )).thenReturn(bodySpec);\n"
            + "when(bodySpec.body(any(Map.class))).thenReturn(bodySpec);\n");
    files.put("src/test/java/p/OtherTest.java", "when(x.body(any())).thenReturn(x);");
    files.put("README.md", "RestClient .body(any())");
    files.put("src/test/java/p/Empty.java", null);
    String output =
        "Strict stubbing argument mismatch. Please check:\n - this invocation of 'body' method:";

    assertThat(BuildRepairs.overloadedBodyStubs("AssertionFailedError", files).changed()).isEmpty();
    ImportFixer.Fixes fixes = BuildRepairs.overloadedBodyStubs(output, files);
    assertThat(fixes.changed()).containsOnlyKeys(test);
    files.remove("src/test/java/p/Empty.java");
    assertThat(files.get(test))
        .isEqualTo(
            "RestClient.RequestBodySpec bodySpec;\n"
                + "when(bodySpec.body(any(Object.class))).thenReturn(bodySpec);\n"
                + "when(bodySpec.body(any(Object.class))).thenReturn(bodySpec);\n"
                + "when(bodySpec.body(any(Map.class))).thenReturn(bodySpec);\n");
    assertThat(fixes.notes())
        .containsExactly(test + ": stubs RestClient's body(Object) with any(Object.class) (2)");
    assertThat(
            BuildRepairs.overloadedBodyStubs(
                    "Strict stubbing argument mismatch, 'get' method", files)
                .changed())
        .isEmpty();
  }

  @Test
  void jsonPathNumbers() {
    String test = "src/test/java/p/ATest.java";
    Map<String, String> files = new LinkedHashMap<>();
    files.put(
        test,
        ".andExpect(jsonPath(\"$.budget\", is(2000000.0)))\n"
            + ".andExpect(jsonPath(\"$[0].salary\", closeTo(130000.0, 0.001)))\n"
            + ".andExpect(jsonPath(\"$.min\", equalTo(5.5d)))\n"
            + ".andExpect(jsonPath(\"$.id\", is(1)))\n"
            + ".andExpect(jsonPath(\"$.name\", is(\"x\")))\n"
            + ".andExpect(jsonPath(\"$.share\").value(closeTo(0.0, 0.001)))\n"
            + ".andExpect(jsonPath(\"$.done\").value(closeTo(1.0, 0.001), Double.class))\n");
    files.put("README.md", "jsonPath(\"$\", is(1.0))");
    ImportFixer.Fixes fixes = BuildRepairs.jsonPathNumbers(files);
    assertThat(fixes.changed()).containsOnlyKeys(test);
    assertThat(files.get(test))
        .isEqualTo(
            ".andExpect(jsonPath(\"$.budget\").value(2000000.0))\n"
                + ".andExpect(jsonPath(\"$[0].salary\").value(closeTo(130000.0, 0.001),"
                + " Double.class))\n"
                + ".andExpect(jsonPath(\"$.min\").value(5.5d))\n"
                + ".andExpect(jsonPath(\"$.id\", is(1)))\n"
                + ".andExpect(jsonPath(\"$.name\", is(\"x\")))\n"
                // Run 41: a whole BigDecimal is JSON 0 or 1, an Integer closeTo can't take.
                + ".andExpect(jsonPath(\"$.share\").value(closeTo(0.0, 0.001), Double.class))\n"
                + ".andExpect(jsonPath(\"$.done\").value(closeTo(1.0, 0.001), Double.class))\n");
    assertThat(fixes.notes())
        .containsExactly(test + ": compares 4 decimal jsonPath value(s) with value(…)");
  }

  @Test
  void misplacedNamedImports() {
    String routes = "src/routes/index.tsx";
    Map<String, String> files = new LinkedHashMap<>();
    files.put(
        routes,
        "import { List, Create, Edit } from '@/pages/List';\n"
            + "import { Gone } from '@/pages/List';\n"
            + "import { Detail } from '../pages/List';\n");
    files.put("src/pages/List.tsx", "export function List() {}\n");
    files.put("src/pages/Create.tsx", "export function Create() {}\n");
    files.put("src/pages/Edit.tsx", "function Edit() {}\nexport default Edit;\n");
    files.put("src/pages/detail/Detail.tsx", "const Detail = () => null;\nexport { Detail };\n");
    files.put("src/pages/Detail.test.tsx", "export function Detail() {}\n");
    files.put(
        "src/routes/more.tsx",
        "import { Create } from '@/pages/Create';\nexport {\n  Create,\n};\n");
    String out =
        routes
            + "(1,16): error TS2305: Module '\"@/pages/List\"' has no exported member 'Create'.\n"
            + routes
            + "(1,24): error TS2614: Module '\"@/pages/List\"' has no exported member 'Edit'."
            + " Did you mean to use 'import Edit from \"@/pages/List\"' instead?\n"
            + routes
            + "(2,10): error TS2305: Module '\"@/pages/List\"' has no exported member 'Gone'.\n"
            + routes
            + "(3,10): error TS2724: '\"../pages/List\"' has no exported member named 'Detail'."
            + " Did you mean 'List'?\n";
    ImportFixer.Fixes fixes = BuildRepairs.misplacedNamedImports(out, files);
    assertThat(fixes.changed()).containsOnlyKeys(routes);
    assertThat(files.get(routes))
        .isEqualTo(
            "import { List } from '@/pages/List';\n"
                + "import { Create } from '@/pages/Create';\n"
                + "import Edit from '@/pages/Edit';\n"
                + "import { Gone } from '@/pages/List';\n"
                + "import { Detail } from '../pages/detail/Detail';\n");
    assertThat(fixes.notes())
        .containsExactly(routes + ": imports Create, Edit, Detail from the files that export them");
    assertThat(BuildRepairs.misplacedNamedImports(null, files).changed()).isEmpty();
  }

  @Test
  void misplacedNamedImports_specsAndEntries() {
    Map<String, String> files = new LinkedHashMap<>();
    files.put("src/pages/Home.tsx", "import { A as B, Same, , Lib, Top } from '@/pages/Other';\n");
    files.put("src/pages/Same.tsx", "export const Same = 1;\n");
    files.put("lib/Lib.ts", "export const Lib = 1;\n");
    files.put("Top.ts", "export function Top() {}\n");
    files.put("styles.css", "export const Same = 1;\n");
    files.put("src/pages/Home2.tsx", "export { Lib } from '../lib';\n");
    files.put("main.ts", "import { Same } from './pages/Other';\n");
    String out =
        "src/pages/Home.tsx(1,10): error TS2305: Module '\"@/pages/Other\"' has no exported member 'B'.\n"
            + "src/pages/Home.tsx(1,18): error TS2305: Module '\"@/pages/Other\"' has no exported member 'Same'.\n"
            + "src/pages/Home.tsx(1,26): error TS2305: Module '\"@/pages/Other\"' has no exported member 'Lib'.\n"
            + "src/pages/Home.tsx(1,31): error TS2305: Module '\"@/pages/Other\"' has no exported member 'Top'.\n"
            + "main.ts(1,10): error TS2305: Module '\"./pages/Other\"' has no exported member 'Same'.\n";
    BuildRepairs.misplacedNamedImports(out, files);
    assertThat(files.get("src/pages/Home.tsx"))
        .isEqualTo(
            "import { A as B } from '@/pages/Other';\n"
                + "import { Same } from '@/pages/Same';\n"
                + "import { Lib } from '../../lib/Lib';\n"
                + "import { Top } from '../../Top';\n");
    assertThat(files.get("main.ts")).isEqualTo("import { Same } from './src/pages/Same';\n");
  }

  @Test
  void trailingProse() {
    Map<String, String> files = new LinkedHashMap<>();
    files.put("src/test/java/p/ATest.java", "class ATest {\n}\n- **Stubbing**: `x` — y\n");
    files.put("src/A.tsx", "export default A;\n");
    files.put("README.md", "}\n- x\n");
    files.put("src/Null.ts", null);
    files.put("src/main/java/p/B.java", "The fix is to add X.\n\npackage p;\n\nclass B {\n}\n");
    files.put(
        "src/main/java/p/C.java",
        "class C {\n  public void c() {\n  }\n}\npublic void c() {\n  }\n}\n");
    ImportFixer.Fixes fixes = BuildRepairs.trailingProse(files);
    assertThat(fixes.changed())
        .containsOnlyKeys(
            "src/test/java/p/ATest.java", "src/main/java/p/B.java", "src/main/java/p/C.java");
    assertThat(files.get("src/main/java/p/C.java"))
        .isEqualTo("class C {\n  public void c() {\n  }\n}\n");
    assertThat(files.get("src/test/java/p/ATest.java")).isEqualTo("class ATest {\n}\n");
    assertThat(files.get("src/main/java/p/B.java")).isEqualTo("package p;\n\nclass B {\n}\n");
    assertThat(fixes.notes())
        .containsExactly(
            "src/test/java/p/ATest.java: dropped the notes around its code",
            "src/main/java/p/B.java: dropped the notes around its code",
            "src/main/java/p/C.java: dropped the notes around its code");
  }

  @Test
  void cssModuleImports() {
    Map<String, String> files = new LinkedHashMap<>();
    files.put(
        "src/components/Header.tsx",
        "import { NavLink } from 'react-router-dom';\nimport styles from './Header.css';\n");
    files.put("src/components/Header.css", ".nav {}");
    files.put("src/pages/List.tsx", "import s from \"../styles/shared.css\";\n");
    files.put("src/pages/Other.tsx", "import '../styles/shared.css';\n");
    files.put("src/styles/shared.css", ".row {}");
    files.put("src/pages/Gone.tsx", "import g from './Gone.css';\n");
    files.put("src/pages/Ok.tsx", "import m from './Ok.module.css';\nimport './plain.css';\n");
    files.put("src/Null.tsx", null);
    ImportFixer.Fixes fixes = BuildRepairs.cssModuleImports(files);
    assertThat(files.get("src/components/Header.tsx"))
        .contains("import styles from './Header.module.css';");
    assertThat(files).doesNotContainKey("src/components/Header.css");
    assertThat(files.get("src/components/Header.module.css")).isEqualTo(".nav {}");
    assertThat(fixes.changed()).containsEntry("src/components/Header.css", null);
    // Still imported for its side effects elsewhere: copied, not moved.
    assertThat(files.get("src/pages/List.tsx"))
        .isEqualTo("import s from \"../styles/shared.module.css\";\n");
    assertThat(files.get("src/styles/shared.css")).isEqualTo(".row {}");
    assertThat(files.get("src/styles/shared.module.css")).isEqualTo(".row {}");
    // No stylesheet yet: only the import changes (missingStylesheets writes it).
    assertThat(files.get("src/pages/Gone.tsx")).isEqualTo("import g from './Gone.module.css';\n");
    assertThat(files.get("src/pages/Ok.tsx"))
        .isEqualTo("import m from './Ok.module.css';\nimport './plain.css';\n");
    assertThat(fixes.notes())
        .containsExactly(
            "src/components/Header.tsx: imports its styles as a CSS module (Header.module.css)",
            "src/pages/List.tsx: imports its styles as a CSS module (shared.module.css)",
            "src/pages/Gone.tsx: imports its styles as a CSS module (Gone.module.css)",
            "src/components/Header.css: renamed to src/components/Header.module.css",
            "src/styles/shared.css: copied to src/styles/shared.module.css");
    assertThat(BuildRepairs.cssModuleImports(files).changed()).isEmpty();
  }

  @Test
  void missingStylesheets() {
    Map<String, String> files = new LinkedHashMap<>();
    // Run 95: the stylesheet was written one folder up.
    files.put(
        "src/pages/CoursesSeatsPage.tsx",
        "import x from './a';\nimport styles from './CoursesSeatsPage.module.css';\n");
    files.put("src/CoursesSeatsPage.module.css", ".seats {}");
    files.put("src/components/Card.tsx", "import '../styles/card.css';\n");
    files.put("src/styles/x/Deep.module.css", ".d {}");
    files.put("src/Deep.tsx", "import d from './Deep.module.css';\n");
    // Two namesakes: written empty instead.
    files.put("src/a/Twin.module.css", "");
    files.put("src/b/Twin.module.css", "");
    files.put("src/Twin.tsx", "import t from './Twin.module.css';\n");
    files.put("Root.tsx", "import r from './Root.css';\n");
    files.put("src/Out.tsx", "import o from '../../outside.css';\n");
    files.put("src/Ok.tsx", "import k from './CoursesSeatsPage.module.css';\n");
    files.put("src/Null.tsx", null);
    ImportFixer.Fixes fixes = BuildRepairs.missingStylesheets(files);
    assertThat(files.get("src/pages/CoursesSeatsPage.tsx"))
        .isEqualTo("import x from './a';\nimport styles from '../CoursesSeatsPage.module.css';\n");
    assertThat(files.get("src/Deep.tsx"))
        .isEqualTo("import d from './styles/x/Deep.module.css';\n");
    assertThat(files.get("src/styles/card.css")).isEqualTo("/* Styles for Card.tsx. */\n");
    assertThat(files.get("src/Twin.module.css")).isEqualTo("/* Styles for Twin.tsx. */\n");
    assertThat(files.get("Root.css")).isEqualTo("/* Styles for Root.tsx. */\n");
    assertThat(files.get("src/Out.tsx")).isEqualTo("import o from '../../outside.css';\n");
    assertThat(fixes.notes())
        .containsExactly(
            "src/pages/CoursesSeatsPage.tsx: imports src/CoursesSeatsPage.module.css"
                + " (./CoursesSeatsPage.module.css didn't exist)",
            "src/styles/card.css: written empty (imported by src/components/Card.tsx)",
            "src/Deep.tsx: imports src/styles/x/Deep.module.css (./Deep.module.css didn't exist)",
            "src/Twin.module.css: written empty (imported by src/Twin.tsx)",
            "Root.css: written empty (imported by Root.tsx)");
    assertThat(BuildRepairs.missingStylesheets(files).changed()).isEmpty();
  }

  @Test
  void missingPackages_cases() {
    String out = "x(1,1): error TS2307: Cannot find module 'axios' or its";
    Map<String, String> devScope =
        new LinkedHashMap<>(Map.of("package.json", "{\"devDependencies\": {\"@mui/a\": \"^5\"}}"));
    ImportFixer.Fixes scoped =
        BuildRepairs.missingPackages(
            "x(1,1): error TS2307: Cannot find module '@mui/b' or its", devScope);
    assertThat(scoped.changed()).isEmpty();
    assertThat(devScope.get("package.json")).doesNotContain("@mui/b");
    assertThat(BuildRepairs.missingPackages(out, new LinkedHashMap<>()).changed()).isEmpty();
    Map<String, String> ok = new LinkedHashMap<>(Map.of("package.json", "{}"));
    assertThat(BuildRepairs.missingPackages(null, ok).changed()).isEmpty();
    assertThat(BuildRepairs.missingPackages("no errors", ok).changed()).isEmpty();
    Map<String, String> bad = new LinkedHashMap<>(Map.of("package.json", "{ nope"));
    assertThat(BuildRepairs.missingPackages(out, bad).changed()).isEmpty();
    Map<String, String> array = new LinkedHashMap<>(Map.of("package.json", "[]"));
    assertThat(BuildRepairs.missingPackages(out, array).changed()).isEmpty();
  }

  @Test
  void unknownPackages_renamedRemovedOrLatest() {
    Map<String, String> files = new LinkedHashMap<>();
    files.put(
        "package.json",
        "{\"dependencies\": {\"react\": \"^18\", \"nope-pkg\": \"^1\", \"vite\": \"^9.9.9\"},"
            + " \"devDependencies\": {\"vitest-ui\": \"^1.6.0\", \"react-router-dom\": \"^6\"}}");
    String out =
        "npm error 404 Not Found - GET https://registry.npmjs.org/vitest-ui - Not found\n"
            + "npm error 404 Not Found - GET https://registry.npmjs.org/nope-pkg - Not found\n"
            + "npm error 404 Not Found - GET https://registry.npmjs.org/@x%2fgone - Not found\n"
            + "npm error notarget No matching version found for vite@^9.9.9.\n";
    ImportFixer.Fixes fixes = BuildRepairs.unknownPackages(out, files);
    assertThat(fixes.changed()).containsOnlyKeys("package.json");
    assertThat(files.get("package.json"))
        .contains("\"@vitest/ui\" : \"5.1.2\"")
        .contains("\"vite\" : \"^9.9.9\"")
        .contains("\"react-router-dom\" : \"^6\"")
        .doesNotContain("latest")
        .doesNotContain("nope-pkg")
        .doesNotContain("vitest-ui")
        .doesNotContain("\"react-router\"");
    assertThat(fixes.notes()).hasSize(2);
    assertThat(fixes.notes().get(0)).contains("removed nope-pkg").contains("@vitest/ui 5.1.2");
    assertThat(fixes.notes().get(1))
        .startsWith(BuildRepairs.NOT_ADDED + "vite@^9.9.9 (npm couldn't install");
    assertThat(BuildRepairs.unknownPackages(out, files).changed()).isEmpty();
  }

  @Test
  void unknownPackages_pinnedVersionAndUnlistedRename() {
    String out =
        "npm error notarget No matching version found for axios@^99.0.0.\n"
            + "npm error 404 Not Found - GET https://registry.npmjs.org/vitest-ui - Not found\n";
    Map<String, String> files =
        new LinkedHashMap<>(
            Map.of(
                "package.json",
                "{\"dependencies\": {\"axios\": \"^99.0.0\"},"
                    + " \"devDependencies\": {\"vitest-ui\": \"^1\"}}"));
    ImportFixer.Fixes fixes = BuildRepairs.unknownPackages(out, files, Map.of("axios", "1.7.9"));
    assertThat(files.get("package.json"))
        .contains("\"axios\" : \"1.7.9\"")
        .doesNotContain("vitest-ui")
        .doesNotContain("@vitest/ui");
    assertThat(fixes.notes().get(0))
        .contains("axios ^99.0.0 → 1.7.9")
        .contains("removed vitest-ui");
    assertThat(fixes.notes().get(1)).startsWith(BuildRepairs.NOT_ADDED + "@vitest/ui");
    Map<String, String> pinned =
        new LinkedHashMap<>(Map.of("package.json", "{\"dependencies\": {\"axios\": \"1.7.9\"}}"));
    assertThat(
            BuildRepairs.unknownPackages(
                    "npm error notarget No matching version found for axios@1.7.9.",
                    pinned,
                    Map.of("axios", "1.7.9"))
                .changed())
        .isEmpty();
  }

  @Test
  void npmAllowlistParsed() {
    assertThat(
            GitAgentProperties.CreateApp.parseNpmAllowlist(
                " a@1.0.0, @s/b@2.0.0 ,noversion, c@ ,@scoped/noversion"))
        .containsExactly(Map.entry("a", "1.0.0"), Map.entry("@s/b", "2.0.0"));
    assertThat(GitAgentProperties.CreateApp.parseNpmAllowlist(null)).isEmpty();
    GitAgentProperties.CreateApp cfg = new GitAgentProperties.CreateApp();
    assertThat(cfg.npmAllowlistMap()).containsEntry("axios", "1.7.9");
    cfg.setNpmAllowlist("x@1");
    assertThat(cfg.getNpmAllowlist()).isEqualTo("x@1");
    assertThat(cfg.npmAllowlistMap()).containsOnlyKeys("x");
  }

  @Test
  void unknownPackages_cases() {
    String out =
        "npm error 404 Not Found - GET https://registry.npmjs.org/testing-library-react - x";
    Map<String, String> custom =
        new LinkedHashMap<>(
            Map.of("package.json", "{\"devDependencies\": {\"testing-library-react\": \"next\"}}"));
    BuildRepairs.unknownPackages(out, custom);
    assertThat(custom.get("package.json")).contains("\"@testing-library/react\" : \"16.3.3\"");
    assertThat(BuildRepairs.unknownPackages(out, new LinkedHashMap<>()).changed()).isEmpty();
    Map<String, String> ok = new LinkedHashMap<>(Map.of("package.json", "{}"));
    assertThat(BuildRepairs.unknownPackages(null, ok).changed()).isEmpty();
    assertThat(BuildRepairs.unknownPackages("fine", ok).changed()).isEmpty();
    assertThat(BuildRepairs.unknownPackages(out, ok).changed()).isEmpty();
    Map<String, String> bad = new LinkedHashMap<>(Map.of("package.json", "{ nope"));
    assertThat(BuildRepairs.unknownPackages(out, bad).changed()).isEmpty();
    Map<String, String> array = new LinkedHashMap<>(Map.of("package.json", "[]"));
    assertThat(BuildRepairs.unknownPackages(out, array).changed()).isEmpty();
  }

  @Test
  void rootCause() {
    assertThat(BuildRepairs.rootCause("no cause\n  at a.b(C.java:1)")).isEmpty();
    assertThat(
            BuildRepairs.rootCause(
                "ISE\nCaused by: x.A: first\nCaused by: x.B: Ambiguous mapping. Cannot map\n"
                    + "a.Extra#m(Long)\nto {GET [/a]}: already a.Other#n(Long) mapped.\n"
                    + "\tat a.b(C.java:1)\n"))
        .isEqualTo(
            " — root cause: x.B: Ambiguous mapping. Cannot map a.Extra#m(Long) to {GET [/a]}:"
                + " already a.Other#n(Long) mapped.");
    assertThat(BuildRepairs.rootCause("Caused by: x.C: c\n... 12 more\nmore"))
        .isEqualTo(" — root cause: x.C: c");
    assertThat(BuildRepairs.rootCause("Caused by: x.D: d\n\nafter"))
        .isEqualTo(" — root cause: x.D: d");
    assertThat(BuildRepairs.rootCause("Caused by: " + "z".repeat(BuildRepairs.MAX_CAUSE + 5)))
        .endsWith("…");
  }

  @Test
  void unwantedCalls() {
    String trace =
        "org.mockito.exceptions.verification.WantedButNotInvoked: \n"
            + "Wanted but not invoked:\n"
            + "repo.deleteById(1L);\n"
            + "-> at p.FooTest.testDelete(FooTest.java:141)\n\n"
            + "However, there were exactly 3 interactions with this mock:\n"
            + "repo.findById(1L);\n"
            + "-> at p.Foo.delete(Foo.java:60)\n\n"
            + "repo.delete(\n    p.Department@68e24e7\n);\n"
            + "-> at p.Foo.delete(Foo.java:62)\n\n"
            + "repo.saveAll(\n    a,\n    b\n);\n"
            + "-> at p.Foo.delete(Foo.java:63)\n\n"
            + "repo.flush();\n"
            + "-> at p.Foo.delete(Foo.java:64)\n";
    assertThat(BuildRepairs.unwantedCalls(trace))
        .isEqualTo(
            " — verify at p.FooTest.testDelete(FooTest.java:141) wants repo.deleteById(…) but the"
                + " code called repo.findById(1 arg), repo.delete(1 arg), repo.saveAll(2 args),"
                + " repo.flush(0 args)");
    assertThat(BuildRepairs.unwantedCalls("AssertionError")).isEmpty();
    assertThat(BuildRepairs.unwantedCalls(trace.substring(0, trace.indexOf("However")))).isEmpty();
    assertThat(
            BuildRepairs.unwantedCalls(
                trace
                    .replace("repo.findById", "x.findById")
                    .replace("repo.delete(", "x.delete(")
                    .replace("repo.saveAll", "x.saveAll")
                    .replace("repo.flush", "x.flush")))
        .isEmpty();
  }

  @Test
  void routerDomImports_inAReactRouter8App() {
    Map<String, String> files = new LinkedHashMap<>();
    files.put(
        "package.json",
        "{\"dependencies\": {\"react\": \"19.3.0\", \"react-router\": \"8.5.2\","
            + " \"react-router-dom\": \"7.18.7\"}}");
    files.put(
        "src/App.tsx",
        "import { BrowserRouter, Routes, Route } from 'react-router-dom';\nexport const A = 1;\n");
    files.put(
        "src/main.tsx",
        "import { RouterProvider, createBrowserRouter } from \"react-router-dom\"\nx();\n");
    files.put("src/ok.tsx", "import { Link } from 'react-router';\n");
    files.put("src/styles.css", "import { Link } from 'react-router-dom';\n");

    ImportFixer.Fixes fixes = BuildRepairs.routerDomImports(files);

    assertThat(fixes.changed()).containsOnlyKeys("src/App.tsx", "src/main.tsx", "package.json");
    assertThat(files.get("src/App.tsx"))
        .startsWith("import { BrowserRouter, Routes, Route } from 'react-router';\n");
    assertThat(files.get("src/main.tsx"))
        .startsWith(
            "import { createBrowserRouter } from \"react-router\";\n"
                + "import { RouterProvider } from \"react-router/dom\";\n");
    assertThat(files.get("package.json"))
        .contains("\"react-router\": \"8.5.2\"}")
        .doesNotContain("react-router-dom");
    assertThat(fixes.notes()).hasSize(3);
    assertThat(BuildRepairs.routerDomImports(files).changed()).isEmpty();
  }

  @Test
  void routerDomImports_dependencyOnlyAndDomOnly() {
    Map<String, String> files = new LinkedHashMap<>();
    files.put(
        "package.json",
        "{\"dependencies\": {\"react-router-dom\": \"7.18.7\", \"react-router\": \"8.5.2\"}}");
    files.put("src/main.tsx", "import { HydratedRouter } from 'react-router-dom';\n");
    ImportFixer.Fixes fixes = BuildRepairs.routerDomImports(files);
    assertThat(files.get("package.json"))
        .isEqualTo("{\"dependencies\": {\"react-router\": \"8.5.2\"}}");
    assertThat(files.get("src/main.tsx"))
        .isEqualTo("import { HydratedRouter } from 'react-router/dom';\n");
    assertThat(fixes.changed()).hasSize(2);
  }

  @Test
  void routerDomImports_leavesAReactRouter7AppAlone() {
    Map<String, String> files = new LinkedHashMap<>();
    files.put("package.json", "{\"dependencies\": {\"react-router-dom\": \"7.18.7\"}}");
    files.put("src/App.tsx", "import { Routes } from 'react-router-dom';\n");
    assertThat(BuildRepairs.routerDomImports(files).changed()).isEmpty();
    assertThat(BuildRepairs.routerDomImports(new LinkedHashMap<>()).changed()).isEmpty();
  }

  @Test
  void routeParamsInTests() {
    Map<String, String> files = new LinkedHashMap<>();
    files.put(
        "src/App.tsx",
        """
        import { Routes, Route } from 'react-router-dom';
        export function App() {
          return (
            <Routes>
              <Route path="/departments" element={<DepartmentListPage />} />
              <Route
                path="/departments/:id"
                element={
                  <DepartmentDetailPage />
                }
              />
            </Routes>
          );
        }
        """);
    files.put(
        "src/routes.tsx",
        "export const routes = [{ path: '/roles/:roleId/edit', element: <RoleEditPage /> }];\n");
    files.put(
        "src/pages/DepartmentDetailPage.tsx",
        "export function DepartmentDetailPage() {\n  const { id } = useParams();\n}\n");
    files.put(
        "src/pages/RoleEditPage.tsx",
        "export const RoleEditPage = () => {\n  const p = useParams();\n};\n");
    files.put("src/pages/DepartmentListPage.tsx", "export function DepartmentListPage() {}\n");
    String detail = "tests/pages/DepartmentDetailPage.test.tsx";
    files.put(
        detail,
        """
        import { MemoryRouter } from 'react-router-dom';
        function renderPage(entry = '/departments/1') {
          return render(
            <MemoryRouter initialEntries={[entry]}>
              <DepartmentDetailPage />
            </MemoryRouter>,
          );
        }
        """);
    String role = "src/pages/RoleEditPage.test.tsx";
    files.put(
        role,
        "import { render } from '@testing-library/react';\n"
            + "render(<MemoryRouter initialEntries={['/roles/3/edit']}><RoleEditPage mode=\"x\" />"
            + "</MemoryRouter>);\n");
    String routed = "tests/pages/Routed.test.tsx";
    files.put(
        routed,
        "render(<MemoryRouter><Routes><Route path=\"/departments/:id\" element={"
            + "<DepartmentDetailPage />} /></Routes></MemoryRouter>);\n");
    String list = "tests/pages/List.test.tsx";
    files.put(list, "render(<MemoryRouter><DepartmentListPage /></MemoryRouter>);\n");

    ImportFixer.Fixes fixes = BuildRepairs.routeParamsInTests(files);

    assertThat(fixes.changed()).containsOnlyKeys(detail, role);
    assertThat(files.get(detail))
        .contains("import { MemoryRouter, Routes, Route } from 'react-router-dom';")
        .contains(
            "    <MemoryRouter initialEntries={[entry]}>\n"
                + "      <Routes>\n"
                + "        <Route path=\"/departments/:id\" element={<DepartmentDetailPage />} />\n"
                + "      </Routes>\n"
                + "    </MemoryRouter>,");
    assertThat(files.get(role))
        .startsWith("import { Routes, Route } from 'react-router';\n")
        .contains(
            "<MemoryRouter initialEntries={['/roles/3/edit']}><Routes>"
                + "<Route path=\"/roles/:roleId/edit\" element={<RoleEditPage mode=\"x\" />} />"
                + "</Routes></MemoryRouter>");
    assertThat(fixes.notes())
        .containsExactly(
            detail
                + ": renders DepartmentDetailPage on its route /departments/:id (it reads"
                + " useParams)",
            role + ": renders RoleEditPage on its route /roles/:roleId/edit (it reads useParams)");
    assertThat(BuildRepairs.routeParamsInTests(files).changed()).isEmpty();
  }

  @Test
  void ambiguousTextQueries() {
    Map<String, String> files = new LinkedHashMap<>();
    String page = "src/__tests__/EmployeeCreatePage.test.tsx";
    files.put(
        page,
        "expect(screen.getByText('Create Employee')).toBeInTheDocument();\n"
            + "const submitButton = screen.getByText('Create Employee');\n"
            + "await user.click(screen.getByText(\"Create Employee\"));\n"
            + "fireEvent.click(getByText('Create Employee'));\n"
            + "expect(screen.getByText('Other')).toBeInTheDocument();\n");
    String other = "src/__tests__/Other.test.tsx";
    files.put(other, "screen.getByText('Save');\n");
    String out =
        " FAIL  src/__tests__/EmployeeCreatePage.test.tsx > Page > renders\n"
            + "TestingLibraryElementError: Found multiple elements with the text: Create Employee\n"
            + " FAIL  src/__tests__/EmployeeCreatePage.test.tsx > Page > submits\n"
            + "TestingLibraryElementError: Found multiple elements with the text: Create Employee\n"
            + " FAIL  src/__tests__/Other.test.tsx > Other > x\n"
            + "TestingLibraryElementError: Found multiple elements with the role \"alert\"\n"
            + " FAIL  src/__tests__/Gone.test.tsx > Gone > x\n"
            + "TestingLibraryElementError: Found multiple elements with the text: Save\n";

    ImportFixer.Fixes fixes = BuildRepairs.ambiguousTextQueries(out, files);

    assertThat(fixes.changed()).containsOnlyKeys(page);
    assertThat(files.get(page))
        .isEqualTo(
            "expect(screen.getAllByText('Create Employee')[0]).toBeInTheDocument();\n"
                + "const submitButton = screen.getByRole('button', { name: 'Create Employee' });\n"
                + "await user.click(screen.getByRole('button', { name: \"Create Employee\" }));\n"
                + "fireEvent.click(getByRole('button', { name: 'Create Employee' }));\n"
                + "expect(screen.getByText('Other')).toBeInTheDocument();\n");
    assertThat(fixes.notes())
        .containsExactly(
            page + ": tells apart the elements that say \"Create Employee\" (the button by role)");
    assertThat(files.get(other)).isEqualTo("screen.getByText('Save');\n");
    assertThat(BuildRepairs.ambiguousTextQueries(null, files).changed()).isEmpty();
  }

  @Test
  void vitestMessages_bothFormats() {
    String out =
        " FAIL  src/a.test.tsx > A > b\n"
            + "TestingLibraryElementError: Found multiple elements with the text: Save\n"
            + " ❯ tests/pages/VenueDetailPage.test.tsx (12 tests | 8 failed) 8153ms\n"
            + "   × VenueDetailPage > shows loading state while fetching 1049ms\n"
            + "     → Found multiple elements with the text: Community Hall\n"
            + "   × VenueDetailPage > renders 1004ms\n"
            + "     → Found multiple elements with the text: City Park Pavilion\n"
            + " ❯ tests/b.test.ts (3 tests | 1 failed) 20ms\n"
            + "     → expected 1 to be 2\n"
            + "Found multiple elements with the text: Nowhere\n";
    java.util.regex.Pattern ambiguous =
        java.util.regex.Pattern.compile("Found multiple elements with the text: (.+?)\\s*$");
    assertThat(BuildRepairs.vitestMessages(out, ambiguous))
        .containsExactly(
            Map.entry("src/a.test.tsx", Set.of("Save")),
            Map.entry(
                "tests/pages/VenueDetailPage.test.tsx",
                Set.of("Community Hall", "City Park Pavilion")),
            Map.entry("tests/b.test.ts", Set.of("Nowhere")));
    assertThat(BuildRepairs.vitestMessages(null, ambiguous)).isEmpty();
    assertThat(BuildRepairs.vitestMessages("Found multiple elements with the text: X\n", ambiguous))
        .isEmpty();
    // The summary format is enough for ambiguousTextQueries to act.
    Map<String, String> files = new LinkedHashMap<>();
    String venue = "tests/pages/VenueDetailPage.test.tsx";
    files.put(venue, "expect(screen.getByText('Community Hall')).toBeInTheDocument();\n");
    assertThat(BuildRepairs.ambiguousTextQueries(out, files).changed()).containsOnlyKeys(venue);
    assertThat(files.get(venue))
        .isEqualTo("expect(screen.getAllByText('Community Hall')[0]).toBeInTheDocument();\n");
  }

  @Test
  void helpersOtherRepairsShare() {
    assertThat(BuildRepairs.withoutVoidLines("a.ts", null)).isNull();
    assertThat(BuildRepairs.withoutVoidLines("a.ts", "void Box;\nconst x = 1;\n"))
        .isEqualTo("const x = 1;\n");
    assertThat(BuildRepairs.withoutConflictMarkers("a.ts", null)).isNull();
    assertThat(BuildRepairs.withoutConflictMarkers("a.ts", ">>>>>>> theirs\nx\n")).isEqualTo("x\n");
    assertThat(BuildRepairs.withNamedImport("import {} from 'react';\n", "useId", "react"))
        .isEqualTo("import { useId } from 'react';\n");
    assertThat(
            BuildRepairs.withNamedImport(
                "import type { FC } from 'react';\nimport R, { a, } from 'react';\n",
                "useId",
                "react"))
        .isEqualTo("import type { FC } from 'react';\nimport R, { a, useId } from 'react';\n");
  }

  @Test
  void keptRepairsLeaveWhatTheyDontRecognize() {
    Map<String, String> files = new LinkedHashMap<>();
    files.put("src/test/java/p/NullTest.java", null);
    files.put("src/test/java/p/PlainTest.java", "class PlainTest {}\n");
    files.put("src/a.ts", "export const a = 1;\n");
    // Errors about files that are gone, or lines that aren't imports, change nothing.
    String tsc =
        "src/gone.ts(1,1): error TS1005: '>' expected.\n"
            + "src/gone.tsx(1,1): error TS2305: Module '\"./x\"' has no exported member 'X'.\n"
            + "src/a.ts(1,1): error TS2305: Module '\"./x\"' has no exported member 'X'.\n"
            + "src/a.ts(9,1): error TS2305: Module '\"./x\"' has no exported member 'X'.\n";
    assertThat(BuildRepairs.jsxInTs(tsc, files).changed()).isEmpty();
    assertThat(BuildRepairs.misplacedNamedImports(tsc, files).changed()).isEmpty();
    assertThat(BuildRepairs.jsonPathNumbers(files).changed()).isEmpty();

    Map<String, String> routes = new LinkedHashMap<>();
    routes.put(
        "src/App.tsx",
        "<Route path=\"/a/:id\" element={<APage />} />\n"
            + "<Route path=\"/b/:id\" element={<BPage />} />\n"
            + "<Route path=\"/c/:id\" element={<CPage />} />\n");
    routes.put("src/pages/APage.tsx", "export function APage() { return null; }\n");
    routes.put("src/pages/BPage.test.tsx", "function BPage() { useParams(); }\n");
    routes.put("src/pages/CPage.tsx", "export const CPage = () => useParams();\n");
    String test = "src/pages/X.test.tsx";
    routes.put(test, "render(<MemoryRouter><APage /></MemoryRouter>);\n");
    assertThat(BuildRepairs.routeParamsInTests(routes).changed()).isEmpty();

    Map<String, String> tests = new LinkedHashMap<>();
    tests.put(test, "screen.getByText('Other');\n");
    String out =
        " FAIL  src/pages/X.test.tsx > X > b\n"
            + "Error: Found multiple elements with the text: Save\n";
    assertThat(BuildRepairs.ambiguousTextQueries(out, tests).changed()).isEmpty();
  }

  @Test
  void unnecessaryStubsAndSummary() {
    String trace =
        "org.mockito.exceptions.misusing.UnnecessaryStubbingException: \n"
            + "Unnecessary stubbings detected.\n"
            + "  1. -> at p.FooTest.a(FooTest.java:12)\n"
            + "  2. -> at p.FooTest.b(FooTest.java:20)\n"
            + "\tat org.mockito.X.y(X.java:1)";
    assertThat(BuildRepairs.unnecessaryStubs(trace))
        .isEqualTo(
            " — unnecessary stubbing at p.FooTest.a(FooTest.java:12) — unnecessary stubbing at"
                + " p.FooTest.b(FooTest.java:20)");
    assertThat(BuildRepairs.unnecessaryStubs("AssertionError")).isEmpty();
    StringBuilder many = new StringBuilder("UnnecessaryStubbingException");
    for (int i = 0; i < BuildRepairs.MAX_STUBS + 2; i++) {
      many.append("\n -> at p.T.m(T.java:").append(i).append(')');
    }
    assertThat(BuildRepairs.unnecessaryStubs(many.toString()).split("unnecessary stubbing at"))
        .hasSize(BuildRepairs.MAX_STUBS + 1);

    assertThat(BuildRepairs.summary("expected 1\nbut was 2")).isEqualTo("expected 1");
    assertThat(
            BuildRepairs.summary(
                "x.WantedButNotInvoked: \nWanted but not invoked:\nrepo.deleteById(1L);\n"
                    + "-> at p.T.t(T.java:3)\n\tat p.U.u(U.java:1)\nHowever, there was 1:\n"
                    + "repo.delete(x);"))
        .isEqualTo(
            "x.WantedButNotInvoked: Wanted but not invoked: repo.deleteById(1L); However, there"
                + " was 1: repo.delete(x);");
    assertThat(BuildRepairs.summary("")).isEmpty();
  }
}

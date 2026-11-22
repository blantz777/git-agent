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

  private static final String TSCONFIG =
      "{\n  // comment\n  \"compilerOptions\": {\"strict\": true,},\n"
          + "  \"references\": [{\"path\": \"./tsconfig.node.json\"}, {\"path\": \"./tsconfig.app\"}],\n}";

  @Test
  void tsconfigReferences_dropsTheMissingOne() {
    Map<String, String> files = new LinkedHashMap<>();
    files.put("tsconfig.json", TSCONFIG);
    files.put("app/tsconfig.json", "{\"references\": [{\"path\": \"./tsconfig.node.json\"}]}");
    String out =
        "tsconfig.json(4,18): error TS6053: File '/abs/repo/tsconfig.node.json' not found.\n"
            + "app/tsconfig.json(1,20): error TS6053: File '/abs/repo/app/tsconfig.node.json' not"
            + " found.\n"
            + "other/tsconfig.json(1,1): error TS6053: File '/x/y.json' not found.\n";
    ImportFixer.Fixes fixes = BuildRepairs.tsconfigReferences(out, files);
    assertThat(fixes.changed()).containsOnlyKeys("tsconfig.json", "app/tsconfig.json");
    assertThat(files.get("tsconfig.json"))
        .contains("tsconfig.app")
        .doesNotContain("tsconfig.node.json")
        .contains("\"strict\" : true");
    assertThat(files.get("app/tsconfig.json")).doesNotContain("references");
    assertThat(fixes.notes())
        .containsExactly(
            "tsconfig.json: dropped the reference to missing tsconfig.node.json",
            "app/tsconfig.json: dropped the reference to missing tsconfig.node.json");
    assertThat(BuildRepairs.tsconfigReferences(null, files).changed()).isEmpty();
  }

  @Test
  void withoutReference_cases() {
    assertThat(BuildRepairs.withoutReference("{ nope", "a.json")).isNull();
    assertThat(BuildRepairs.withoutReference("[]", "a.json")).isNull();
    assertThat(BuildRepairs.withoutReference("{\"references\": {}}", "a.json")).isNull();
    assertThat(BuildRepairs.withoutReference("{\"references\": [{\"path\": \"b\"}]}", "a.json"))
        .isNull();
    assertThat(BuildRepairs.withoutReference("{\"references\": [{\"path\": \"./a\"}]}", "a.json"))
        .isEqualTo("{ }\n");
    assertThat(BuildRepairs.withoutReference("{\"references\": [{}]}", "a.json")).isNull();
  }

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

  private static final String RTL_OUT =
      "src/__tests__/App.test.tsx(2,18): error TS2305: Module '\"@testing-library/react\"' has no"
          + " exported member 'screen'.";

  @Test
  void testingLibraryDom_addedWhenMissing() {
    Map<String, String> files = new LinkedHashMap<>();
    files.put("package.json", "{\"name\": \"x\", \"devDependencies\": {\"vite\": \"^5\"}}");
    ImportFixer.Fixes fixes = BuildRepairs.testingLibraryDom(RTL_OUT, files);
    assertThat(fixes.changed()).containsOnlyKeys("package.json");
    assertThat(files.get("package.json"))
        .contains("\"@testing-library/dom\" : \"" + BuildRepairs.TESTING_LIBRARY_DOM_VERSION + "\"")
        .contains("vite");
    assertThat(fixes.notes()).singleElement().asString().contains("@testing-library/dom");
    // now present: nothing more to do
    assertThat(BuildRepairs.testingLibraryDom(RTL_OUT, files).changed()).isEmpty();
  }

  @Test
  void testingLibraryDom_cases() {
    Map<String, String> noDev = new LinkedHashMap<>(Map.of("package.json", "{\"name\": \"x\"}"));
    assertThat(BuildRepairs.testingLibraryDom(RTL_OUT, noDev).changed())
        .containsKey("package.json");
    assertThat(noDev.get("package.json")).contains("devDependencies");
    Map<String, String> inDeps =
        new LinkedHashMap<>(
            Map.of("package.json", "{\"dependencies\": {\"@testing-library/dom\": \"^10\"}}"));
    assertThat(BuildRepairs.testingLibraryDom(RTL_OUT, inDeps).changed()).isEmpty();
    Map<String, String> bad = new LinkedHashMap<>(Map.of("package.json", "{ nope"));
    assertThat(BuildRepairs.testingLibraryDom(RTL_OUT, bad).changed()).isEmpty();
    Map<String, String> array = new LinkedHashMap<>(Map.of("package.json", "[]"));
    assertThat(BuildRepairs.testingLibraryDom(RTL_OUT, array).changed()).isEmpty();
    assertThat(BuildRepairs.testingLibraryDom(RTL_OUT, new LinkedHashMap<>()).changed()).isEmpty();
    assertThat(BuildRepairs.testingLibraryDom("other error", noDev).changed()).isEmpty();
    assertThat(BuildRepairs.testingLibraryDom(null, noDev).changed()).isEmpty();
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
    assertThat(files.get("package.json")).contains("\"@vitejs/plugin-react\" : \"4.3.4\"");
  }

  @Test
  void viteClientTypes() {
    String env =
        "src/api/c.ts(10,30): error TS2339: Property 'env' does not exist on type 'ImportMeta'.";
    String css =
        "src/A.tsx(5,20): error TS2307: Cannot find module './A.css' or its corresponding type";
    Map<String, String> none =
        new LinkedHashMap<>(Map.of("package.json", "{\"devDependencies\": {\"vite\": \"^5\"}}"));
    ImportFixer.Fixes added = BuildRepairs.viteClientTypes(env, none);
    assertThat(none).containsEntry(BuildRepairs.VITE_ENV, BuildRepairs.VITE_REFERENCE + "\n");
    assertThat(added.notes()).containsExactly("src/vite-env.d.ts: added (Vite client types)");
    assertThat(BuildRepairs.viteClientTypes(env, none).changed()).isEmpty();
    Map<String, String> other = new LinkedHashMap<>(none);
    other.put(BuildRepairs.VITE_ENV, "declare module '*.css';\n");
    BuildRepairs.viteClientTypes(css, other);
    assertThat(other.get(BuildRepairs.VITE_ENV))
        .isEqualTo(BuildRepairs.VITE_REFERENCE + "\ndeclare module '*.css';\n");
    Map<String, String> notVite = new LinkedHashMap<>(Map.of("package.json", "{}"));
    assertThat(BuildRepairs.viteClientTypes(env, notVite).changed()).isEmpty();
    assertThat(BuildRepairs.viteClientTypes(env, new LinkedHashMap<>()).changed()).isEmpty();
    assertThat(BuildRepairs.viteClientTypes(null, none).changed()).isEmpty();
    assertThat(BuildRepairs.viteClientTypes("other", other).changed()).isEmpty();
  }

  @Test
  void tsconfigBaseUrl() {
    String out = "tsconfig.json(18,15): error TS5090: Non-relative paths are not allowed";
    Map<String, String> files =
        new LinkedHashMap<>(
            Map.of("tsconfig.json", "{\"compilerOptions\": {\"paths\": {\"@/*\": [\"src/*\"]}}}"));
    ImportFixer.Fixes fixes = BuildRepairs.tsconfigBaseUrl(out + "\n" + out, files);
    assertThat(files.get("tsconfig.json")).contains("\"baseUrl\" : \".\"");
    assertThat(fixes.notes())
        .containsExactly("tsconfig.json: baseUrl \".\" (its paths are non-relative)");
    assertThat(BuildRepairs.tsconfigBaseUrl(out, files).changed()).isEmpty();
    assertThat(BuildRepairs.tsconfigBaseUrl(null, files).changed()).isEmpty();
    assertThat(BuildRepairs.tsconfigBaseUrl(out, new LinkedHashMap<>()).changed()).isEmpty();
    Map<String, String> bad = new LinkedHashMap<>(Map.of("tsconfig.json", "{ nope"));
    assertThat(BuildRepairs.tsconfigBaseUrl(out, bad).changed()).isEmpty();
    Map<String, String> noOptions = new LinkedHashMap<>(Map.of("tsconfig.json", "{}"));
    assertThat(BuildRepairs.tsconfigBaseUrl(out, noOptions).changed()).isEmpty();
  }

  @Test
  void jsonPathDeltas() {
    String test = "src/test/java/p/ATest.java";
    Map<String, String> files = new LinkedHashMap<>();
    files.put(
        test,
        ".andExpect(jsonPath(\"$.min\").value(45000.00, 0.001))\n"
            + ".andExpect(jsonPath(\"$.max\").value( 9.5d , 0.01 ))\n"
            + ".andExpect(jsonPath(\"$.id\").value(1))\n");
    files.put("src/test/java/p/BTest.java", "value(1, 2)");
    files.put("README.md", "jsonPath(\"$\").value(1, 2)");
    ImportFixer.Fixes fixes = BuildRepairs.jsonPathDeltas(files);
    assertThat(fixes.changed()).containsOnlyKeys(test);
    assertThat(files.get(test))
        .isEqualTo(
            ".andExpect(jsonPath(\"$.min\").value(45000.00))\n"
                + ".andExpect(jsonPath(\"$.max\").value( 9.5d))\n"
                + ".andExpect(jsonPath(\"$.id\").value(1))\n");
    assertThat(fixes.notes()).containsExactly(test + ": dropped 2 jsonPath value delta(s)");
  }

  @Test
  void relationIdQueries_derived() {
    String repo = "src/main/java/p/repository/EmployeeRepository.java";
    String out =
        "root cause: org.hibernate.query.sqm.PathElementException: Could not resolve attribute"
            + " 'departmentId' of 'p.entity.Employee'";
    Map<String, String> files = new LinkedHashMap<>();
    files.put(
        "src/main/java/p/entity/Employee.java",
        "class Employee { private Department department; }");
    files.put(
        repo,
        "interface EmployeeRepository extends JpaRepository<Employee, Long> {\n"
            + "    List<Employee> findByDepartmentId(Long departmentId);\n}\n");
    files.put("src/main/java/p/repository/OtherRepository.java", "JpaRepository<Other, Long>");
    ImportFixer.Fixes fixes = BuildRepairs.relationIdQueries(out, files);
    assertThat(fixes.changed()).containsOnlyKeys(repo);
    assertThat(files.get(repo))
        .contains(
            "    @org.springframework.data.jpa.repository.Query(\"SELECT e FROM Employee e WHERE"
                + " e.department.id = :departmentId\")\n"
                + "    List<Employee> findByDepartmentId("
                + "@org.springframework.data.repository.query.Param(\"departmentId\") Long"
                + " departmentId);");
    assertThat(fixes.notes()).containsExactly(repo + ": findByDepartmentId queries department.id");
    assertThat(BuildRepairs.relationIdQueries(out, files).changed()).isEmpty();
    assertThat(BuildRepairs.relationIdQueries(null, files).changed()).isEmpty();
    Map<String, String> noRelation = new LinkedHashMap<>(files);
    noRelation.put("src/main/java/p/entity/Employee.java", "class Employee { Long departmentId; }");
    noRelation.put(
        repo, "JpaRepository<Employee, Long> { List<Employee> findByDepartmentId(Long id); }");
    assertThat(BuildRepairs.relationIdQueries(out, noRelation).changed()).isEmpty();
  }

  @Test
  void relationIdQueries_inQuery() {
    String repo = "src/main/java/p/SalaryRecordRepository.java";
    String out = "Could not resolve attribute 'employeeId' of 'p.SalaryRecord'";
    Map<String, String> files = new LinkedHashMap<>();
    files.put("src/main/java/p/SalaryRecord.java", "class SalaryRecord {\n  Employee employee;\n}");
    files.put(
        repo,
        "interface R extends JpaRepository<SalaryRecord, Long> {\n"
            + "  @Query(\"SELECT sr FROM SalaryRecord sr WHERE sr.employeeId = :employeeId\")\n"
            + "  List<SalaryRecord> byEmployee(Long employeeId);\n}");
    ImportFixer.Fixes fixes = BuildRepairs.relationIdQueries(out, files);
    assertThat(files.get(repo))
        .contains("WHERE sr.employee.id = :employeeId\")")
        .contains("byEmployee(Long employeeId)");
    assertThat(fixes.notes())
        .containsExactly(repo + ": its @Query uses employee.id, not employeeId");
  }

  @Test
  void voidLines() {
    Map<String, String> files = new LinkedHashMap<>();
    files.put(
        "src/A.tsx", "export default A;\n\nvoid Box;\nvoid navigate;  \nconst x = 1;\n  void y;\n");
    files.put("src/B.java", "void run;\n");
    ImportFixer.Fixes fixes = BuildRepairs.voidLines(files);
    assertThat(files.get("src/A.tsx")).isEqualTo("export default A;\n\nconst x = 1;\n  void y;\n");
    assertThat(files.get("src/B.java")).isEqualTo("void run;\n");
    assertThat(fixes.notes()).containsExactly("src/A.tsx: dropped its top-level void lines");
    assertThat(BuildRepairs.withoutVoidLines("a.ts", null)).isNull();
  }

  @Test
  void conflictMarkers() {
    Map<String, String> files = new LinkedHashMap<>();
    files.put("src/useA.ts", "const a = 1;\n\nuseEffect(() => {\n=======\n  run();\n}, []);\n");
    files.put(
        "src/B.java",
        "class B {\n<<<<<<< SEARCH\n  int x = 1;\n=======\n  int x = 2;\n>>>>>>> REPLACE\n}\n");
    files.put("src/C.tsx", "// =======\nconst s = '=======';\n");
    files.put("README.md", "Title\n=======\n");
    files.put("src/Deleted.ts", null);
    ImportFixer.Fixes fixes = BuildRepairs.conflictMarkers(files);
    assertThat(files.get("src/useA.ts"))
        .isEqualTo("const a = 1;\n\nuseEffect(() => {\n  run();\n}, []);\n");
    assertThat(files.get("src/B.java")).isEqualTo("class B {\n  int x = 2;\n}\n");
    assertThat(files.get("src/C.tsx")).isEqualTo("// =======\nconst s = '=======';\n");
    assertThat(files.get("README.md")).isEqualTo("Title\n=======\n");
    assertThat(fixes.notes())
        .containsExactly(
            "src/useA.ts: dropped merge-conflict marker lines",
            "src/B.java: dropped merge-conflict marker lines");
    assertThat(BuildRepairs.withoutConflictMarkers("a.ts", null)).isNull();
    assertThat(BuildRepairs.withoutConflictMarkers("a.ts", ">>>>>>> theirs\nx\n")).isEqualTo("x\n");
  }

  @Test
  void doubledCssOpeners() {
    // Run 36: ".field {" written twice left the block unclosed; postcss stopped the bundle there.
    Map<String, String> files = new LinkedHashMap<>();
    files.put("src/A.module.css", ".field {\n  .field {\n  display: flex;\n}\n\n.b {\n}\n");
    // Balanced: real nesting is left alone.
    files.put("src/B.css", ".a {\n  .a {\n    color: red;\n  }\n}\n");
    files.put("src/C.ts", "if (x) {\n  if (x) {\n}\n");
    files.put("src/Deleted.css", null);
    ImportFixer.Fixes fixes = BuildRepairs.doubledCssOpeners(files);
    assertThat(files.get("src/A.module.css"))
        .isEqualTo(".field {\n  display: flex;\n}\n\n.b {\n}\n");
    assertThat(files.get("src/B.css")).isEqualTo(".a {\n  .a {\n    color: red;\n  }\n}\n");
    assertThat(files.get("src/C.ts")).isEqualTo("if (x) {\n  if (x) {\n}\n");
    assertThat(fixes.notes())
        .containsExactly("src/A.module.css: dropped a repeated \".field {\" line (unclosed block)");
    // Unclosed, but no repeated opener: left for the model.
    Map<String, String> other = new LinkedHashMap<>(Map.of("src/D.css", ".a {\n  color: red;\n"));
    assertThat(BuildRepairs.doubledCssOpeners(other).changed()).isEmpty();
  }

  @Test
  void jestDomMatchers_setupFile() {
    String out =
        "src/App.test.tsx(104,7): error TS2339: Property 'toBeInTheDocument' does not exist on"
            + " type 'Assertion<HTMLElement>'.\n";
    Map<String, String> files = new LinkedHashMap<>();
    files.put("package.json", "{\"devDependencies\": {\"vitest\": \"^2\"}}");
    files.put("vite.config.ts", "test: { setupFiles: \"./src/setupTests.ts\" }");
    files.put("src/App.test.tsx", "x");
    ImportFixer.Fixes fixes = BuildRepairs.jestDomMatchers(out, files);
    assertThat(files.get("src/setupTests.ts")).isEqualTo(BuildRepairs.JEST_DOM_IMPORT + "\n");
    assertThat(files.get("package.json")).contains("\"@testing-library/jest-dom\" : \"^6.6.3\"");
    assertThat(fixes.notes()).hasSize(2);
    files.put("src/setupTests.ts", "import '@testing-library/jest-dom';\nimport x from 'y';\n");
    BuildRepairs.jestDomMatchers(out, files);
    assertThat(files.get("src/setupTests.ts"))
        .isEqualTo(BuildRepairs.JEST_DOM_IMPORT + "\nimport x from 'y';\n");
    assertThat(BuildRepairs.jestDomMatchers(out, files).changed()).isEmpty();
    assertThat(BuildRepairs.jestDomMatchers(null, files).changed()).isEmpty();
    assertThat(BuildRepairs.jestDomMatchers("other", files).changed()).isEmpty();
    assertThat(BuildRepairs.jestDomMatchers(out, new LinkedHashMap<>()).changed()).isEmpty();
  }

  @Test
  void jestDomMatchers_inTests() {
    String out =
        "src/B.test.tsx(1,1): error TS2339: Property 'toHaveClass' does not exist on type"
            + " 'Assertion<X>'.\n"
            + "src/Gone.test.tsx(1,1): error TS2339: Property 'toHaveClass' does not exist on type"
            + " 'Assertion<X>'.\n";
    Map<String, String> files = new LinkedHashMap<>();
    files.put("package.json", "{\"devDependencies\": {\"@testing-library/jest-dom\": \"^6\"}}");
    files.put("vitest.config.ts", "export default {}");
    files.put("src/B.test.tsx", "import { it } from 'vitest';\n");
    ImportFixer.Fixes fixes = BuildRepairs.jestDomMatchers(out, files);
    assertThat(fixes.changed()).containsOnlyKeys("src/B.test.tsx");
    assertThat(files.get("src/B.test.tsx")).startsWith(BuildRepairs.JEST_DOM_IMPORT + "\nimport");
  }

  @Test
  void nodeTypes() {
    Map<String, String> files =
        new LinkedHashMap<>(Map.of("package.json", "{\"devDependencies\": {\"vite\": \"^5\"}}"));
    String out = "vite.config.ts(9,25): error TS2304: Cannot find name '__dirname'.";
    BuildRepairs.nodeTypes(out, files);
    assertThat(files.get("package.json")).contains("\"@types/node\" : \"22.10.0\"");
    assertThat(BuildRepairs.nodeTypes(out, files).changed()).isEmpty();
    assertThat(
            BuildRepairs.nodeTypes(
                    "vite.config.ts(3,18): error TS2307: Cannot find module 'path' or its",
                    new LinkedHashMap<>(Map.of("package.json", "{}")))
                .notes())
        .containsExactly("package.json: added @types/node 22.10.0 (vite.config uses Node)");
    assertThat(BuildRepairs.nodeTypes(null, files).changed()).isEmpty();
    assertThat(BuildRepairs.nodeTypes(out, new LinkedHashMap<>()).changed()).isEmpty();
    assertThat(
            BuildRepairs.nodeTypes(out, new LinkedHashMap<>(Map.of("package.json", "{ no")))
                .changed())
        .isEmpty();
    assertThat(
            BuildRepairs.nodeTypes(out, new LinkedHashMap<>(Map.of("package.json", "[]")))
                .changed())
        .isEmpty();
  }

  @Test
  void deepMocked() {
    String out =
        "src/a.test.ts(74,19): error TS2339: Property 'mockResolvedValue' does not exist on type x\n"
            + "src/a.test.ts(75,19): error TS2339: Property 'mockRejectedValue' does not exist on\n"
            + "src/b.test.ts(1,1): error TS2339: Property 'mockResolvedValue' does not exist on\n"
            + "src/gone.test.ts(1,1): error TS2339: Property 'mockResolvedValue' does not exist\n";
    Map<String, String> files = new LinkedHashMap<>();
    files.put("src/a.test.ts", "const mockApi = vi.mocked(apiClient);\n");
    files.put("src/b.test.ts", "const m = vi.mocked(api, true);\n");
    ImportFixer.Fixes fixes = BuildRepairs.deepMocked(out, files);
    assertThat(fixes.changed()).containsOnlyKeys("src/a.test.ts");
    assertThat(files.get("src/a.test.ts"))
        .isEqualTo("const mockApi = vi.mocked(apiClient, true);\n");
    assertThat(BuildRepairs.deepMocked(null, files).changed()).isEmpty();
  }

  @Test
  void calledPathPrefixes() {
    String block =
        " FAIL  %s > Api > %s\n"
            + "AssertionError: expected \"spy\" to be called with arguments: [ '%s' ]\n"
            + "\n"
            + "  Array [\n"
            + "-   \"%s\",\n"
            + "+   \"%s\",\n"
            + "  ]\n\n";
    String out =
        String.format(block, "src/a.test.ts", "lists", "/api/items", "/api/items", "/items")
            + String.format(
                block, "src/a.test.ts", "gets", "/api/items/1", "/api/items/1", "/items/1")
            + String.format(block, "src/b.test.ts", "x", "/api/x", "/api/x", "/other")
            + String.format(block, "src/c.test.ts", "x", "/api/x", "/api/x", "/x")
            + String.format(block, "src/c.test.ts", "y", "/v1/y", "/v1/y", "/y")
            + String.format(block, "src/gone.test.ts", "x", "/api/x", "/api/x", "/x");
    Map<String, String> files = new LinkedHashMap<>();
    files.put(
        "src/a.test.ts",
        "expect(mockGet).toHaveBeenCalledWith('/api/items');\n"
            + "expect(mockPut).toHaveBeenCalledWith(`/api/items/${id}`, body);\n"
            + "expect(url).toBe('/api/items');\n");
    files.put("src/b.test.ts", "expect(m).toHaveBeenCalledWith('/api/x');\n");
    files.put("src/c.test.ts", "expect(m).toHaveBeenCalledWith('/api/x');\n");
    ImportFixer.Fixes fixes = BuildRepairs.calledPathPrefixes(out, files);
    assertThat(fixes.changed()).containsOnlyKeys("src/a.test.ts");
    assertThat(files.get("src/a.test.ts"))
        .isEqualTo(
            "expect(mockGet).toHaveBeenCalledWith('/items');\n"
                + "expect(mockPut).toHaveBeenCalledWith(`/items/${id}`, body);\n"
                + "expect(url).toBe('/api/items');\n");
    assertThat(fixes.notes())
        .containsExactly(
            "src/a.test.ts: expects the paths the code calls with (without /api, which its client"
                + " adds)");
    assertThat(BuildRepairs.calledPathPrefixes(null, files).changed()).isEmpty();
  }

  @Test
  void doubledPathPrefixes() {
    String block =
        " FAIL  %s > Api > %s\n"
            + "AssertionError: expected \"spy\" to be called with arguments: [ '%s' ]\n"
            + "\n"
            + "  Array [\n"
            + "-   \"%s\",\n"
            + "+   \"%s\",\n"
            + "  ]\n\n";
    String out =
        String.format(block, "tests/items.test.ts", "lists", "/items", "/items", "/api/items")
            + " FAIL  tests/items.test.ts > Api > gets\n"
            + "  Array [\n"
            + "-   \"/api/items/1\",\n"
            + "-   ObjectContaining {\n"
            + "+   \"/api/api/items/1\",\n"
            + "+   Object {\n"
            + "  ]\n\n"
            + String.format(block, "tests/b.test.ts", "x", "/x", "/x", "/v1/x")
            + String.format(block, "tests/gone.test.ts", "x", "/x", "/x", "/api/x");
    Map<String, String> files = new LinkedHashMap<>();
    files.put("src/api/client.ts", "const BASE = '/api';\nfetch(`${BASE}${path}`);\n");
    files.put(
        "tests/items.test.ts",
        "const { list } = await import('@/api/itemsApi');\n"
            + "expect(get).toHaveBeenCalledWith('/items');\n");
    files.put(
        "src/api/itemsApi.ts",
        "import { get } from './client';\n"
            + "export const list = () => get('/api/items');\n"
            + "export const one = (id: number) => get(`/api/items/${id}`);\n"
            + "export const raw = () => fetch('/api/raw');\n");
    files.put("src/api/b.ts", "export const x = () => get('/v1/x');\n");
    files.put("tests/b.test.ts", "import { x } from '../src/api/b';\n");
    ImportFixer.Fixes fixes = BuildRepairs.doubledPathPrefixes(out, files);
    assertThat(fixes.changed()).containsOnlyKeys("src/api/itemsApi.ts");
    assertThat(files.get("src/api/itemsApi.ts"))
        .isEqualTo(
            "import { get } from './client';\n"
                + "export const list = () => get('/items');\n"
                + "export const one = (id: number) => get(`/items/${id}`);\n"
                + "export const raw = () => fetch('/api/raw');\n");
    assertThat(fixes.notes())
        .containsExactly(
            "src/api/itemsApi.ts: calls its client without /api, which the client adds");
    // Without a client that adds the prefix, the code may be right: nothing changes.
    files.remove("src/api/client.ts");
    files.put("src/api/itemsApi.ts", "export const list = () => get('/api/items');\n");
    assertThat(BuildRepairs.doubledPathPrefixes(out, files).changed()).isEmpty();
    assertThat(BuildRepairs.doubledPathPrefixes(null, files).changed()).isEmpty();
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
  void testClassNames() {
    Map<String, String> files = new LinkedHashMap<>();
    String controller = "src/test/java/p/controller/FooControllerTest.java";
    String service = "src/test/java/p/service/FooServiceTest.java";
    files.put(
        controller, "package p.controller;\n\nclass FooServiceTest {\n  FooServiceTest() {}\n}\n");
    files.put(service, "package p.service;\n\npublic class FooServiceImplTest {\n}\n");
    files.put("src/test/java/p/BarTest.java", "class BarTest {}\n");
    files.put("src/test/java/p/TwoTest.java", "class A {}\nclass B {}\n");
    files.put("src/main/java/p/Odd.java", "class Other {}\n");
    ImportFixer.Fixes fixes = BuildRepairs.testClassNames(files);
    assertThat(fixes.changed()).containsOnlyKeys(controller, service);
    assertThat(files.get(controller))
        .isEqualTo(
            "package p.controller;\n\nclass FooControllerTest {\n  FooControllerTest() {}\n}\n");
    assertThat(files.get(service)).contains("public class FooServiceTest {");
    assertThat(fixes.notes())
        .containsExactly(
            controller + ": class FooServiceTest renamed after its file",
            service + ": class FooServiceImplTest renamed after its file");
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
  void javaTimeJson() {
    String test = "src/test/java/p/AControllerTest.java";
    String other = "src/test/java/p/BControllerTest.java";
    String body =
        "package p;\n\nimport com.fasterxml.jackson.databind.ObjectMapper;\n"
            + "import java.time.LocalDate;\n\nclass %s {\n"
            + "  void setUp() {\n"
            + "    objectMapper = new ObjectMapper();\n"
            + "    mockMvc = MockMvcBuilders.standaloneSetup(new AController(service)).build();\n"
            + "  }\n}\n";
    Map<String, String> files = new LinkedHashMap<>();
    files.put(test, String.format(body, "AControllerTest"));
    files.put(other, String.format(body, "BControllerTest"));
    String out =
        "FAILED "
            + test
            + " AControllerTest.creates(): com.fasterxml.jackson.databind.exc."
            + "InvalidDefinitionException: Java 8 date/time type `java.time.LocalDate` not"
            + " supported by default\n";
    ImportFixer.Fixes fixes = BuildRepairs.javaTimeJson(out, files);
    assertThat(fixes.changed()).containsOnlyKeys(test);
    String mapper =
        "JsonMapper.builder().findAndAddModules()"
            + ".disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS).build()";
    assertThat(files.get(test))
        .contains("objectMapper = " + mapper + ";")
        .contains(
            "standaloneSetup(new AController(service))"
                + ".setMessageConverters(new StringHttpMessageConverter(),"
                + " new MappingJackson2HttpMessageConverter("
                + mapper
                + ")).build();")
        .contains("import com.fasterxml.jackson.databind.json.JsonMapper;")
        .contains("import com.fasterxml.jackson.databind.SerializationFeature;")
        .contains("import org.springframework.http.converter.StringHttpMessageConverter;")
        .contains(
            "import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;");
    assertThat(fixes.notes())
        .containsExactly(test + ": reads and writes java.time values as ISO strings");
    assertThat(BuildRepairs.javaTimeJson(out, files).changed()).isEmpty();
    assertThat(BuildRepairs.javaTimeJson(null, files).changed()).isEmpty();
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
  void run28Fixes_edgeCases() {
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
    assertThat(BuildRepairs.testClassNames(files).changed()).isEmpty();
    assertThat(BuildRepairs.jsonPathNumbers(files).changed()).isEmpty();
    String failed =
        "FAILED src/test/java/p/GoneTest.java GoneTest.a(): x JSON path \"$\"\n"
            + "FAILED src/test/java/p/PlainTest.java PlainTest.a(): x JSON path \"$\"\n"
            + "FAILED src/test/java/p/NullTest.java NullTest.a(): x JSON path \"$\"\n"
            + "FAILED src/test/java/p/TimeTest.java TimeTest.a(): x JSON path \"$\"\n";
    files.put("src/test/java/p/TimeTest.java", "import java.time.LocalDate;\nclass TimeTest {}\n");
    assertThat(BuildRepairs.javaTimeJson(failed, files).changed()).isEmpty();
    // An import that is already there isn't added twice.
    files.put(
        "src/test/java/p/TimeTest.java",
        "import com.fasterxml.jackson.databind.json.JsonMapper;\nimport java.time.LocalDate;\n"
            + "class TimeTest { ObjectMapper m = new ObjectMapper(); }\n");
    assertThat(
            BuildRepairs.javaTimeJson(failed, files).changed().get("src/test/java/p/TimeTest.java"))
        .containsOnlyOnce("import com.fasterxml.jackson.databind.json.JsonMapper;")
        .contains("import com.fasterxml.jackson.databind.SerializationFeature;")
        .doesNotContain("StringHttpMessageConverter");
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
  void doubledPathPrefixes_edgeCases() {
    String block = " FAIL  %s > Api > x\n  Array [\n-   \"%s\",\n+   \"%s\",\n  ]\n\n";
    Map<String, String> files = new LinkedHashMap<>();
    files.put("src/client.ts", "const BASE = '/api';\n");
    files.put("src/itemsApi.ts", "get('/api/items');\n");
    files.put("src/other.ts", null);
    files.put("tests/a.test.ts", "import { x } from 'vitest';\nimport { l } from '@/itemsApi';\n");
    files.put("tests/b.test.ts", "import { l } from '../src/itemsApi';\n");
    files.put("tests/c.test.ts", "import { l } from '@/itemsApi';\n");
    files.put("tests/d.test.ts", "import { l } from '@/client';\n");
    String out =
        String.format(block, "tests/a.test.ts", "/items", "/api/items")
            + String.format(block, "tests/b.test.ts", "/items", "/api/items")
            + String.format(block, "tests/c.test.ts", "/items", "/api/items")
            + String.format(block, "tests/c.test.ts", "/x", "/y")
            + String.format(block, "tests/d.test.ts", "/x", "/api/x")
            + String.format(block, "tests/null.test.ts", "/x", "/api/x")
            + " FAIL  tests/e.test.ts > x\n-   \"/a\",\n  other\n"
            + " FAIL  tests/e.test.ts > y\n-   \"/a\",\n";
    ImportFixer.Fixes fixes = BuildRepairs.doubledPathPrefixes(out, files);
    assertThat(fixes.changed()).containsOnlyKeys("src/itemsApi.ts");
    assertThat(fixes.notes()).hasSize(1);
  }

  @Test
  void trailingProse() {
    Map<String, String> files = new LinkedHashMap<>();
    files.put("src/test/java/p/ATest.java", "class ATest {\n}\n- **Stubbing**: `x` — y\n");
    files.put("src/A.tsx", "export default A;\n");
    files.put("README.md", "}\n- x\n");
    files.put("src/Null.ts", null);
    files.put("src/main/java/p/B.java", "The fix is to add X.\n\npackage p;\n\nclass B {\n}\n");
    ImportFixer.Fixes fixes = BuildRepairs.trailingProse(files);
    assertThat(fixes.changed())
        .containsOnlyKeys("src/test/java/p/ATest.java", "src/main/java/p/B.java");
    assertThat(files.get("src/test/java/p/ATest.java")).isEqualTo("class ATest {\n}\n");
    assertThat(files.get("src/main/java/p/B.java")).isEqualTo("package p;\n\nclass B {\n}\n");
    assertThat(fixes.notes())
        .containsExactly(
            "src/test/java/p/ATest.java: dropped the notes around its code",
            "src/main/java/p/B.java: dropped the notes around its code");
  }

  @Test
  void hamcrestWildcard() {
    String test = "src/test/java/p/ATest.java";
    Map<String, String> files = new LinkedHashMap<>();
    files.put(
        test,
        "import static org.hamcrest.Matchers.*;\n"
            + "import static org.mockito.ArgumentMatchers.*;\n"
            + "class ATest { void a() { jsonPath(\"$\", hasSize(2)); x(is(1)); y(any(B.class));"
            + " z.isEmpty(); } }\n");
    files.put("src/test/java/p/BTest.java", "import static org.hamcrest.Matchers.*;\n");
    files.put(
        "src/test/java/p/CTest.java",
        "import static org.mockito.Mockito.*;\nimport static org.hamcrest.Matchers.hasSize;\n");
    files.put("src/Null.java", null);
    ImportFixer.Fixes fixes = BuildRepairs.hamcrestWildcard(files);
    assertThat(fixes.changed()).containsOnlyKeys(test);
    assertThat(files.get(test))
        .startsWith(
            "import static org.hamcrest.Matchers.is;\n"
                + "import static org.hamcrest.Matchers.hasSize;\n"
                + "import static org.mockito.ArgumentMatchers.*;")
        .doesNotContain("Matchers.empty");
    assertThat(fixes.notes()).singleElement().asString().contains("any was ambiguous");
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
    files.put(
        "src/pages/A.tsx",
        "import styles from \"./A.module.css\";\nimport '../index.css';\nimport x from './x';\n");
    files.put(
        "src/pages/B.tsx", "import styles from './A.module.css';\nimport '../../../out.css';\n");
    files.put("src/index.css", "body {}");
    files.put("src/Null.tsx", null);
    files.put("README.md", "import './gone.css';");
    ImportFixer.Fixes fixes = BuildRepairs.missingStylesheets(files);
    assertThat(fixes.changed()).containsOnlyKeys("src/pages/A.module.css");
    assertThat(files.get("src/pages/A.module.css")).isEqualTo("/* Styles for A.tsx. */\n");
    assertThat(fixes.notes())
        .containsExactly("src/pages/A.module.css: written empty (imported by src/pages/A.tsx)");
    Map<String, String> root = new LinkedHashMap<>(Map.of("App.tsx", "import './App.css';"));
    assertThat(BuildRepairs.missingStylesheets(root).changed()).containsOnlyKeys("App.css");
  }

  @Test
  void responseStatusGetStatus() {
    String test = "src/test/java/p/ATest.java";
    Map<String, String> files = new LinkedHashMap<>();
    files.put(
        test, "assertEquals(NOT_FOUND, exception.getStatus());\nassertEquals(1, e.getStatus());\n");
    String error =
        "/abs/"
            + test
            + ":%d: error: cannot find symbol\n        assertEquals(…);\n           ^\n"
            + "  symbol:   method getStatus()\n"
            + "  location: variable %s of type ResponseStatusException\n";
    String out =
        String.format(error, 1, "exception")
            + String.format(error, 2, "exception")
            + String.format(error, 3, "e")
            + String.format(error.replace(test, "src/Gone.java"), 1, "x");
    ImportFixer.Fixes fixes = BuildRepairs.responseStatusGetStatus(out, files);
    assertThat(files.get(test))
        .isEqualTo(
            "assertEquals(NOT_FOUND, exception.getStatusCode());\nassertEquals(1, e.getStatusCode());\n");
    assertThat(fixes.notes()).hasSize(1);
    assertThat(BuildRepairs.responseStatusGetStatus(null, files).changed()).isEmpty();
  }

  @Test
  void jackson2Imports() {
    String test = "src/test/java/p/ATest.java";
    Map<String, String> files = new LinkedHashMap<>();
    files.put(
        test, "import tools.jackson.databind.ObjectMapper;\nimport static tools.jackson.x.Y.z;\n");
    files.put(
        "src/test/java/p/BTest.java", "import com.fasterxml.jackson.databind.ObjectMapper;\n");
    String out =
        "/abs/"
            + test
            + ":1: error: package tools.jackson.databind does not exist\n"
            + "/abs/"
            + test
            + ":2: error: package tools.jackson.x does not exist\n"
            + "/abs/src/test/java/p/BTest.java:1: error: package tools.jackson.y does not exist\n"
            + "/abs/src/Gone.java:1: error: package tools.jackson.y does not exist\n";
    ImportFixer.Fixes fixes = BuildRepairs.jackson2Imports(out, files);
    assertThat(fixes.changed()).containsOnlyKeys(test);
    assertThat(files.get(test))
        .isEqualTo(
            "import com.fasterxml.jackson.databind.ObjectMapper;\n"
                + "import static com.fasterxml.jackson.x.Y.z;\n");
    assertThat(BuildRepairs.jackson2Imports(null, files).changed()).isEmpty();
  }

  private static final String BOOT4_BUILD =
      "plugins {\n    id(\"org.springframework.boot\") version \"4.2.0\"\n}\n";

  @Test
  void jackson3ImportsOnBoot4() {
    String test = "src/test/java/p/ATest.java";
    Map<String, String> files = new LinkedHashMap<>();
    files.put("build.gradle.kts", BOOT4_BUILD);
    files.put(
        test,
        "import com.fasterxml.jackson.annotation.JsonIgnore;\n"
            + "import com.fasterxml.jackson.core.JsonProcessingException;\n"
            + "import com.fasterxml.jackson.databind.ObjectMapper;\n"
            + "class ATest { void a() throws JsonProcessingException {} }\n");
    files.put("src/test/java/p/Same.java", "import tools.jackson.databind.ObjectMapper;\n");
    String out =
        "/abs/"
            + test
            + ":3: error: package com.fasterxml.jackson.databind does not exist\n"
            + "/abs/src/test/java/p/Same.java:1: error: package com.fasterxml.jackson.core does"
            + " not exist\n"
            + "/abs/"
            + test
            + ":1: error: package tools.jackson.databind does not exist\n";
    ImportFixer.Fixes fixes = BuildRepairs.jackson2Imports(out, files);
    assertThat(fixes.changed()).containsOnlyKeys(test);
    assertThat(fixes.notes()).singleElement().asString().contains("Jackson 3");
    assertThat(files.get(test))
        .isEqualTo(
            "import com.fasterxml.jackson.annotation.JsonIgnore;\n"
                + "import tools.jackson.core.JacksonException;\n"
                + "import tools.jackson.databind.ObjectMapper;\n"
                + "class ATest { void a() throws JacksonException {} }\n");
  }

  @Test
  void mockitoBeans() {
    String test = "src/test/java/p/AControllerTest.java";
    String body =
        "import org.springframework.boot.test.mock.mockito.MockBean;\n"
            + "import org.springframework.boot.test.mock.mockito.SpyBean;\n"
            + "class AControllerTest {\n  @MockBean AService s;\n  @SpyBean B b;\n}\n";
    Map<String, String> boot3 = new LinkedHashMap<>();
    boot3.put("build.gradle.kts", BOOT4_BUILD.replace("4.2.0", "3.5.16"));
    boot3.put(test, body);
    assertThat(BuildRepairs.mockitoBeans(boot3).changed()).isEmpty();

    Map<String, String> files = new LinkedHashMap<>();
    files.put("build.gradle.kts", BOOT4_BUILD);
    files.put(test, body);
    files.put("src/test/java/p/Plain.java", "class Plain {}\n");
    files.put("src/test/java/p/Null.java", null);
    files.put("notes.md", "@MockBean");
    ImportFixer.Fixes fixes = BuildRepairs.mockitoBeans(files);
    assertThat(fixes.changed()).containsOnlyKeys(test);
    assertThat(files.get(test))
        .isEqualTo(
            "import org.springframework.test.context.bean.override.mockito.MockitoBean;\n"
                + "import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;\n"
                + "class AControllerTest {\n  @MockitoBean AService s;\n"
                + "  @MockitoSpyBean B b;\n}\n");
    assertThat(BuildRepairs.mockitoBeans(files).changed()).isEmpty();
  }

  @Test
  void autoConfiguredMockMvcOnBoot4() {
    Map<String, String> files = new LinkedHashMap<>();
    files.put("build.gradle", "plugins { id 'org.springframework.boot' version '4.2.0' }\n");
    files.put(
        "src/test/java/p/AppTests.java",
        "package p;\n\n@SpringBootTest\nclass AppTests {\n  @Autowired MockMvc mvc;\n}\n");
    BuildRepairs.autoConfiguredMockMvc(files);
    assertThat(files.get("src/test/java/p/AppTests.java"))
        .contains("\n@org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc\n");
  }

  @Test
  void javaTimeJsonLeavesBoot4Alone() {
    String test = "src/test/java/p/AControllerTest.java";
    Map<String, String> files = new LinkedHashMap<>();
    files.put("build.gradle.kts", BOOT4_BUILD);
    files.put(test, "import java.time.LocalDate;\nclass A { Object m = new ObjectMapper(); }\n");
    String out = "FAILED " + test + " A.creates(): Java 8 date/time type `java.time.LocalDate`\n";
    assertThat(BuildRepairs.javaTimeJson(out, files).changed()).isEmpty();
  }

  @Test
  void jsonPathIsList() {
    Map<String, String> files =
        new LinkedHashMap<>(
            Map.of("src/test/java/p/ATest.java", ".andExpect(jsonPath(\"$\").isList())\n"));
    ImportFixer.Fixes fixes = BuildRepairs.jsonPathDeltas(files);
    assertThat(files.get("src/test/java/p/ATest.java"))
        .isEqualTo(".andExpect(jsonPath(\"$\").isArray())\n");
    assertThat(fixes.notes())
        .containsExactly("src/test/java/p/ATest.java: jsonPath isList() → isArray()");
  }

  @Test
  void namedAppExport() {
    Map<String, String> fn =
        new LinkedHashMap<>(
            Map.of("src/App.tsx", "export default function App() {\n  return null;\n}\n"));
    ImportFixer.Fixes fixes = BuildRepairs.namedAppExport(fn);
    assertThat(fn.get("src/App.tsx"))
        .isEqualTo("export function App() {\n  return null;\n}\n\nexport default App;\n");
    assertThat(fixes.notes())
        .containsExactly("src/App.tsx: exports App by name (src/main.tsx imports { App })");
    Map<String, String> constant =
        new LinkedHashMap<>(Map.of("src/App.tsx", "const App = () => null;\nexport default App;"));
    BuildRepairs.namedAppExport(constant);
    assertThat(constant.get("src/App.tsx"))
        .isEqualTo("const App = () => null;\nexport default App;\nexport { App };\n");
    for (String named :
        new String[] {
          "export function App() {}", "export const App = 1;", "export { App };", "x"
        }) {
      assertThat(
              BuildRepairs.namedAppExport(new LinkedHashMap<>(Map.of("src/App.tsx", named)))
                  .changed())
          .as(named)
          .isEmpty();
    }
    assertThat(BuildRepairs.namedAppExport(new LinkedHashMap<>()).changed()).isEmpty();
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
  void missingNamedImports_added() {
    Map<String, String> files = new LinkedHashMap<>();
    files.put("package.json", "{\"dependencies\": {\"react-router-dom\": \"^6\"}}");
    files.put("src/A.tsx", "import React from 'react';\nexport const A = 1;\n");
    files.put("src/B.tsx", "import { useEffect } from \"react\";\nimport x from './x';\n");
    files.put("src/C.tsx", "export const C = 1;\n");
    String out =
        "src/A.tsx(3,1): error TS2304: Cannot find name 'useState'.\n"
            + "src/A.tsx(4,1): error TS2304: Cannot find name 'useState'.\n"
            + "src/A.tsx(5,1): error TS2304: Cannot find name 'useNavigate'.\n"
            + "src/B.tsx(3,1): error TS2304: Cannot find name 'useMemo'.\n"
            + "src/C.tsx(3,1): error TS2304: Cannot find name 'useRef'.\n"
            + "src/C.tsx(4,1): error TS2304: Cannot find name 'somethingElse'.\n"
            + "src/Gone.tsx(4,1): error TS2304: Cannot find name 'useRef'.\n";
    ImportFixer.Fixes fixes = BuildRepairs.missingNamedImports(out, files);
    assertThat(fixes.changed()).containsOnlyKeys("src/A.tsx", "src/B.tsx", "src/C.tsx");
    assertThat(files.get("src/A.tsx"))
        .startsWith("import { useNavigate } from 'react-router-dom';\n")
        .contains("import React, { useState } from 'react';");
    assertThat(files.get("src/B.tsx")).startsWith("import { useEffect, useMemo } from \"react\";");
    assertThat(files.get("src/C.tsx")).startsWith("import { useRef } from 'react';\n");
    assertThat(fixes.notes()).hasSize(3);
  }

  @Test
  void missingNamedImports_cases() {
    Map<String, String> files = new LinkedHashMap<>();
    files.put("src/A.tsx", "export const A = 1;\n");
    String router = "src/A.tsx(5,1): error TS2304: Cannot find name 'Link'.";
    assertThat(BuildRepairs.missingNamedImports(router, files).changed()).isEmpty();
    assertThat(BuildRepairs.missingNamedImports(null, files).changed()).isEmpty();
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
  void unknownPackages_renamedRemovedOrLatest() {
    Map<String, String> files = new LinkedHashMap<>();
    files.put(
        "package.json",
        "{\"dependencies\": {\"react\": \"^18\", \"nope-pkg\": \"^1\", \"vite\": \"^9.9.9\"},"
            + " \"devDependencies\": {\"vitest-ui\": \"^1.6.0\", \"react-router\": \"next\","
            + " \"react-router-dom\": \"^6\"}}");
    String out =
        "npm error 404 Not Found - GET https://registry.npmjs.org/vitest-ui - Not found\n"
            + "npm error 404 Not Found - GET https://registry.npmjs.org/nope-pkg - Not found\n"
            + "npm error 404 Not Found - GET https://registry.npmjs.org/react-router - Not found\n"
            + "npm error 404 Not Found - GET https://registry.npmjs.org/@x%2fgone - Not found\n"
            + "npm error notarget No matching version found for vite@^9.9.9.\n";
    ImportFixer.Fixes fixes = BuildRepairs.unknownPackages(out, files);
    assertThat(fixes.changed()).containsOnlyKeys("package.json");
    assertThat(files.get("package.json"))
        .contains("\"@vitest/ui\" : \"2.1.8\"")
        .contains("\"vite\" : \"^9.9.9\"")
        .contains("\"react-router-dom\" : \"^6\"")
        .doesNotContain("latest")
        .doesNotContain("nope-pkg")
        .doesNotContain("vitest-ui")
        .doesNotContain("\"react-router\"");
    assertThat(fixes.notes()).hasSize(2);
    assertThat(fixes.notes().get(0)).contains("removed nope-pkg").contains("@vitest/ui 2.1.8");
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
    assertThat(custom.get("package.json")).contains("\"@testing-library/react\" : \"16.1.0\"");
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
  void randomPortTests() {
    Map<String, String> files = new LinkedHashMap<>();
    files.put(
        "src/test/java/A.java", "@SpringBootTest\nclass A {\n  @LocalServerPort int port;\n}\n");
    files.put(
        "src/test/java/B.java",
        "  @SpringBootTest()\nclass B {\n  @Value(\"${local.server.port}\") int port;\n}\n");
    files.put("src/test/java/C.java", "@SpringBootTest(webEnvironment = X)\n@LocalServerPort\n");
    files.put("src/test/java/D.java", "@SpringBootTest\nclass D {}\n");
    files.put("x.ts", "@LocalServerPort\n@SpringBootTest\n");
    files.put("src/test/java/E.java", null);
    ImportFixer.Fixes fixes = BuildRepairs.randomPortTests(files);
    assertThat(fixes.changed()).containsOnlyKeys("src/test/java/A.java", "src/test/java/B.java");
    assertThat(files.get("src/test/java/A.java"))
        .startsWith(
            "@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)\n");
    assertThat(files.get("src/test/java/B.java"))
        .startsWith(
            "  @SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)\n");
    assertThat(BuildRepairs.randomPortTests(files).changed()).isEmpty();
  }

  @Test
  void unbalancedChainCalls_closesEarlierLines() {
    String test =
        "class T {\n"
            + "  void t() throws Exception {\n"
            + "    mvc.perform(get(\"/a\"))\n"
            + "        .andExpect(jsonPath(\"$[0].id\", is(anyOf(isA(Long.class))))\n"
            + "        .andExpect(jsonPath(\"$(\", isString()))\n"
            + "        .andExpect(content().string(\n"
            + "            \"x\"))\n"
            + "        .andExpect(jsonPath(\"$[0].level\", is(1));\n"
            + "  }\n"
            + "}\n";
    Map<String, String> files = new LinkedHashMap<>();
    files.put("src/test/java/T.java", test);
    files.put("src/test/java/Other.java", null);
    String out =
        "/abs/repo/src/test/java/T.java:8: error: ')' or ',' expected\n"
            + "/abs/repo/src/test/java/Gone.java:8: error: ')' or ',' expected\n"
            + "/abs/repo/src/test/java/T.java:99: error: ')' or ',' expected\n";
    ImportFixer.Fixes fixes = BuildRepairs.unbalancedChainCalls(out, files);
    assertThat(fixes.changed()).containsOnlyKeys("src/test/java/T.java");
    assertThat(files.get("src/test/java/T.java"))
        .contains(".andExpect(jsonPath(\"$[0].id\", is(anyOf(isA(Long.class)))))\n")
        .contains(".andExpect(jsonPath(\"$(\", isString()))\n")
        .contains(".andExpect(content().string(\n")
        .contains(".andExpect(jsonPath(\"$[0].level\", is(1)));\n");
    assertThat(fixes.notes()).singleElement().asString().contains("[4, 8]");
    assertThat(BuildRepairs.unbalancedChainCalls(null, files).changed()).isEmpty();
    assertThat(BuildRepairs.parenDelta("a('(', \"\\\")\") // )")).isEqualTo(0);
  }

  @Test
  void hamcrestMatchers() {
    Map<String, String> files = new LinkedHashMap<>();
    files.put(
        "src/test/java/A.java",
        "package a;\nimport static org.hamcrest.Matchers.*;\nx(isString(), isList(), my.isMap());\n");
    files.put("src/test/java/B.java", "package b;\n\nclass B { Object m = isNumber(); }\n");
    files.put("src/test/java/C.java", "package c;\nclass C {}\n");
    files.put("src/test/java/D.java", null);
    files.put("x.ts", "isString()");
    String out = "A.java:3: error: cannot find symbol\n  symbol:   method isString()\n";
    ImportFixer.Fixes fixes = BuildRepairs.hamcrestMatchers(out, files);
    assertThat(fixes.changed()).containsOnlyKeys("src/test/java/A.java", "src/test/java/B.java");
    assertThat(files.get("src/test/java/A.java"))
        .isEqualTo(
            "package a;\nimport static org.hamcrest.Matchers.*;\n"
                + "x(instanceOf(String.class), instanceOf(java.util.List.class), my.isMap());\n");
    assertThat(files.get("src/test/java/B.java"))
        .isEqualTo(
            "package b;\n\nimport static org.hamcrest.Matchers.instanceOf;\n\n"
                + "class B { Object m = instanceOf(Number.class); }\n");
    assertThat(BuildRepairs.hamcrestMatchers("other", files).changed()).isEmpty();
    assertThat(BuildRepairs.hamcrestMatchers(null, files).changed()).isEmpty();
  }

  @Test
  void deferredDataSql() {
    Map<String, String> files = new LinkedHashMap<>();
    files.put(BuildRepairs.APPLICATION_PROPERTIES, "spring.jpa.hibernate.ddl-auto=create-drop");
    files.put("src/main/resources/data.sql", "INSERT INTO role VALUES (1);\n");
    ImportFixer.Fixes fixes = BuildRepairs.deferredDataSql(files);
    assertThat(fixes.changed()).containsOnlyKeys(BuildRepairs.APPLICATION_PROPERTIES);
    assertThat(files.get(BuildRepairs.APPLICATION_PROPERTIES))
        .isEqualTo(
            "spring.jpa.hibernate.ddl-auto=create-drop\n"
                + "spring.jpa.defer-datasource-initialization=true\n");
    assertThat(BuildRepairs.deferredDataSql(files).changed()).isEmpty();

    Map<String, String> ended = new LinkedHashMap<>(files);
    ended.put(BuildRepairs.APPLICATION_PROPERTIES, "spring.jpa.hibernate.ddl-auto = update\n");
    assertThat(BuildRepairs.deferredDataSql(ended).changed()).hasSize(1);
    assertThat(ended.get(BuildRepairs.APPLICATION_PROPERTIES))
        .endsWith("update\nspring.jpa.defer-datasource-initialization=true\n");

    Map<String, String> schema = new LinkedHashMap<>(files);
    schema.put(BuildRepairs.APPLICATION_PROPERTIES, "spring.jpa.hibernate.ddl-auto=create\n");
    schema.put("src/main/resources/schema.sql", "CREATE TABLE role (id INT);\n");
    assertThat(BuildRepairs.deferredDataSql(schema).changed()).isEmpty();

    Map<String, String> none = new LinkedHashMap<>(files);
    none.put(BuildRepairs.APPLICATION_PROPERTIES, "spring.jpa.hibernate.ddl-auto=none\n");
    assertThat(BuildRepairs.deferredDataSql(none).changed()).isEmpty();

    Map<String, String> noData = new LinkedHashMap<>();
    noData.put(BuildRepairs.APPLICATION_PROPERTIES, "spring.jpa.hibernate.ddl-auto=create\n");
    assertThat(BuildRepairs.deferredDataSql(noData).changed()).isEmpty();
    assertThat(BuildRepairs.deferredDataSql(new LinkedHashMap<>()).changed()).isEmpty();

    Map<String, String> empty = new LinkedHashMap<>(files);
    empty.put(BuildRepairs.APPLICATION_PROPERTIES, "");
    assertThat(BuildRepairs.deferredDataSql(empty).changed()).isEmpty();
  }

  @Test
  void responseStatusHandler() {
    String advice =
        "package p;\n\n"
            + "@RestControllerAdvice\n"
            + "public class Handler {\n"
            + "    @ExceptionHandler(MethodArgumentNotValidException.class)\n"
            + "    public Object bad(MethodArgumentNotValidException ex) { return null; }\n\n"
            + "    @ResponseStatus(HttpStatus.INTERNAL_SERVER_ERROR)\n"
            + "    @ExceptionHandler(Exception.class)\n"
            + "    public Object any(Exception ex) { return null; }\n"
            + "}\n";
    Map<String, String> files = new LinkedHashMap<>();
    files.put("src/main/java/p/Handler.java", advice);
    files.put(
        "src/main/java/p/Service.java",
        "class S { void f() { throw new ResponseStatusException(HttpStatus.NOT_FOUND); } }\n");
    files.put("src/main/java/p/Plain.java", "class Plain {}\n");
    files.put("src/main/java/p/Null.java", null);
    files.put("README.md", "@RestControllerAdvice @ExceptionHandler(Exception.class)");
    ImportFixer.Fixes fixes = BuildRepairs.responseStatusHandler(files);
    assertThat(fixes.changed()).containsOnlyKeys("src/main/java/p/Handler.java");
    String fixed = files.get("src/main/java/p/Handler.java");
    assertThat(fixed)
        .contains(
            "    @ExceptionHandler(org.springframework.web.server.ResponseStatusException.class)\n")
        .contains("ResponseEntity.status(ex.getStatusCode())")
        .contains("}\n\n    @ResponseStatus(HttpStatus.INTERNAL_SERVER_ERROR)\n");
    assertThat(fixed.indexOf("ResponseStatusException.class"))
        .isLessThan(fixed.indexOf("@ExceptionHandler(Exception.class)"));
    assertThat(BuildRepairs.responseStatusHandler(files).changed()).isEmpty();

    Map<String, String> unthrown = new LinkedHashMap<>();
    unthrown.put("src/main/java/p/Handler.java", advice);
    unthrown.put(
        "src/test/java/p/HandlerTest.java", "new ResponseStatusException(HttpStatus.NOT_FOUND)");
    unthrown.put("x.ts", "new ResponseStatusException(");
    assertThat(BuildRepairs.responseStatusHandler(unthrown).changed()).isEmpty();

    Map<String, String> specific = new LinkedHashMap<>(files);
    specific.put(
        "src/main/java/p/Handler.java",
        "@RestControllerAdvice\nclass H {\n  @ExceptionHandler(NotFound.class)\n  void n() {}\n}\n");
    specific.put("src/main/java/p/Other.java", "class O { @ExceptionHandler(Exception.class) }");
    assertThat(BuildRepairs.responseStatusHandler(specific).changed()).isEmpty();

    Map<String, String> first = new LinkedHashMap<>(files);
    first.put(
        "src/main/java/p/Handler.java",
        "@ExceptionHandler({RuntimeException.class})\nObject any() { return null; }\n"
            + "@RestControllerAdvice\n");
    assertThat(BuildRepairs.responseStatusHandler(first).changed()).hasSize(1);
    assertThat(first.get("src/main/java/p/Handler.java"))
        .startsWith("@ExceptionHandler(org.springframework.web.server.ResponseStatusException");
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
  void duplicateMappingClasses() {
    String salary =
        "package p;\n\n"
            + "@RestController\npublic class SalaryController {\n  String s = \"}{\\\"\";\n"
            + "  char c = '}';\n}\n\n"
            + "@RestController\n@RequestMapping(\"/api/employees\")\n"
            + "class ExtraController {\n  @GetMapping(\"/{id}/x\")\n  void m() {}\n}\n";
    Map<String, String> files = new LinkedHashMap<>();
    files.put("src/main/java/p/SalaryController.java", salary);
    files.put("src/main/java/p/ExtraController.java", "class ExtraController {\n}\n");
    files.put("src/main/java/p/Open.java", "class ExtraController {\n");
    files.put("src/main/java/p/Null.java", null);
    files.put("x.ts", "class ExtraController {}");
    String out =
        "FAILED T T.t(): Failed to load — root cause: x: Ambiguous mapping. Cannot map"
            + " 'extraController' method p.ExtraController#m() to {GET [/api/employees/{id}/x]}";
    ImportFixer.Fixes fixes = BuildRepairs.duplicateMappingClasses(out, files);
    assertThat(fixes.changed()).containsOnlyKeys("src/main/java/p/SalaryController.java");
    assertThat(files.get("src/main/java/p/SalaryController.java"))
        .isEqualTo(salary.substring(0, salary.indexOf("@RestController\n@RequestMapping")))
        .contains("public class SalaryController");
    assertThat(BuildRepairs.duplicateMappingClasses(out, files).changed()).isEmpty();
    assertThat(BuildRepairs.duplicateMappingClasses(null, files).changed()).isEmpty();

    Map<String, String> last = new LinkedHashMap<>();
    last.put("src/main/java/p/A.java", "class A {}\nclass ExtraController {}");
    assertThat(BuildRepairs.duplicateMappingClasses(out, last).changed()).hasSize(1);
    assertThat(last.get("src/main/java/p/A.java")).isEqualTo("class A {}\n");
    assertThat(BuildRepairs.matchingBrace("{ \"{\" ", 0)).isEqualTo(-1);
  }

  @Test
  void autoConfiguredMockMvc() {
    Map<String, String> files = new LinkedHashMap<>();
    files.put(
        "src/test/java/p/AppTests.java",
        "package p;\n\n@SpringBootTest\nclass AppTests {\n  @Autowired MockMvc mvc;\n}\n");
    files.put("src/test/java/p/Done.java", "@AutoConfigureMockMvc\n@SpringBootTest\nMockMvc m;\n");
    files.put("src/test/java/p/Web.java", "@WebMvcTest(A.class)\nclass W { MockMvc m; }\n");
    files.put("src/test/java/p/Plain.java", "@SpringBootTest\nclass P {}\n");
    files.put("src/test/java/p/NoBoot.java", "class N { MockMvc m; }\n");
    files.put("src/test/java/p/Null.java", null);
    files.put("a.ts", "@SpringBootTest MockMvc ");
    ImportFixer.Fixes fixes = BuildRepairs.autoConfiguredMockMvc(files);
    assertThat(fixes.changed()).containsOnlyKeys("src/test/java/p/AppTests.java");
    assertThat(files.get("src/test/java/p/AppTests.java"))
        .contains(
            "\n@org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc\n"
                + "@SpringBootTest\n");
    assertThat(BuildRepairs.autoConfiguredMockMvc(files).changed()).isEmpty();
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

  @Test
  void httpStatusCodes() {
    Map<String, String> files = new LinkedHashMap<>();
    String handler =
        "class H {\n"
            + "  ResponseEntity<?> h(ResponseStatusException ex) {\n"
            + "    HttpStatus status = ex.getStatusCode();\n"
            + "    HttpStatus other = HttpStatus.valueOf(ex.getStatusCode().value());\n"
            + "    HttpStatus self = getStatusCode();\n"
            + "  }\n}";
    files.put("src/main/java/p/H.java", handler);
    String err = ": error: incompatible types: HttpStatusCode cannot be converted to HttpStatus\n";
    String out =
        "/abs/repo/src/main/java/p/H.java:3"
            + err
            + "/abs/repo/src/main/java/p/H.java:4"
            + err
            + "/abs/repo/src/main/java/p/H.java:5"
            + err
            + "/abs/repo/src/main/java/p/H.java:99"
            + err
            + "/abs/repo/src/main/java/p/Gone.java:3"
            + err;
    ImportFixer.Fixes fixes = BuildRepairs.httpStatusCodes(out, files);
    assertThat(fixes.notes())
        .containsExactly("src/main/java/p/H.java: HttpStatus.valueOf(….getStatusCode().value())");
    assertThat(files.get("src/main/java/p/H.java"))
        .contains(
            "HttpStatus status = org.springframework.http.HttpStatus.valueOf("
                + "ex.getStatusCode().value());")
        .contains("HttpStatus self = getStatusCode();");
    assertThat(BuildRepairs.httpStatusCodes(null, files).changed()).isEmpty();
  }

  @Test
  void emptyTestSuites() {
    Map<String, String> files = new LinkedHashMap<>();
    String cut = "tests/pages/EmployeeListPage.test.tsx";
    String real = "tests/pages/Other.test.tsx";
    String outside = "tests/pages/Kept.test.tsx";
    files.put(cut, "import { vi } from 'vitest';\nvi.mock('@/x', () => ({ a: vi.fn() }));\n");
    files.put(real, "describe('x', () => {\n  it('y', () => {});\n});\n");
    files.put(outside, "vi.mock('@/x');\n");
    String out =
        " FAIL  tests/pages/EmployeeListPage.test.tsx [ tests/pages/EmployeeListPage.test.tsx ]\n"
            + "Error: No test suite found in file /tmp/w/app/tests/pages/EmployeeListPage.test.tsx\n"
            + "Error: No test suite found in file /tmp/w/app/tests/pages/Other.test.tsx\n"
            + "Error: No test suite found in file /tmp/w/app/tests/pages/Missing.test.tsx\n";
    ImportFixer.Fixes fixes = BuildRepairs.emptyTestSuites(out, files);
    assertThat(fixes.changed()).containsOnlyKeys(cut);
    assertThat(fixes.changed().get(cut)).isNull();
    assertThat(files).doesNotContainKey(cut).containsKeys(real, outside);
    assertThat(fixes.notes()).containsExactly(cut + ": removed (it has no tests; it was cut off)");
    assertThat(BuildRepairs.emptyTestSuites(null, files).changed()).isEmpty();
  }

  @Test
  void unstableHookCallbacks() {
    Map<String, String> files = new LinkedHashMap<>();
    String hook = "src/hooks/useApiData.ts";
    files.put(
        hook,
        """
        import { useCallback, useEffect, useState } from 'react';

        export function useApiData<T>(
          fetcher: () => Promise<T>,
          dependencies: readonly unknown[] = [],
        ): Result<T> {
          const [data, setData] = useState<T | null>(null);
          const load = useCallback(async () => {
            const result = await fetcher();
            setData(result);
          }, [fetcher, ...dependencies]);

          useEffect(() => {
            load();
          }, [load]);
          return { data, refetch: load };
        }
        """);
    String effect = "src/hooks/usePoll.tsx";
    files.put(
        effect,
        """
        import React, { useEffect } from 'react';
        export function usePoll(onTick: (n: number) => void, ms: number) {
          useEffect(() => {
            const t = setInterval(() => onTick(1), ms);
            return () => clearInterval(t);
          }, [onTick, ms]);
        }
        """);
    String stable = "src/hooks/useStable.ts";
    files.put(
        stable,
        "import { useEffect } from 'react';\n"
            + "export function useStable(run: () => void) {\n"
            + "  useEffect(() => {\n    run();\n  }, []);\n}\n");
    String component = "src/pages/Page.tsx";
    files.put(
        component,
        "export function Page(onDone: () => void) {\n"
            + "  useEffect(() => {\n    onDone();\n  }, [onDone]);\n}\n");
    String test = "src/hooks/useApiData.test.ts";
    files.put(test, files.get(hook));

    ImportFixer.Fixes fixes = BuildRepairs.unstableHookCallbacks(files);

    assertThat(fixes.changed()).containsOnlyKeys(hook, effect);
    assertThat(files.get(hook))
        .contains("import { useCallback, useEffect, useState, useRef } from 'react';")
        .contains(
            "  const fetcherRef = useRef(fetcher);\n"
                + "  fetcherRef.current = fetcher;\n"
                + "  const load = useCallback(async () => {")
        .contains("const result = await fetcherRef.current();")
        .contains("}, [...dependencies]);")
        .contains("}, [load]);");
    assertThat(files.get(effect))
        .contains("import React, { useEffect, useRef } from 'react';")
        .contains(
            "  const onTickRef = useRef(onTick);\n  onTickRef.current = onTick;\n  useEffect(")
        .contains("setInterval(() => onTickRef.current(1), ms)")
        .contains("}, [ms]);");
    assertThat(fixes.notes())
        .containsExactly(
            hook + ": keeps fetcher in a ref (a new function each render re-ran the hook forever)",
            effect
                + ": keeps onTick in a ref (a new function each render re-ran the hook forever)");
    assertThat(BuildRepairs.unstableHookCallbacks(files).changed()).isEmpty();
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
        .startsWith("import { Routes, Route } from 'react-router-dom';\n")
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
  void alertNames() {
    Map<String, String> files = new LinkedHashMap<>();
    String page = "tests/pages/DepartmentDetailPage.test.tsx";
    files.put(
        page,
        "expect(\n  screen.getByRole('alert', { name: /Department not found\\.?/i }),\n)"
            + ".toBeInTheDocument();\n"
            + "await screen.findByRole(\"status\", { name: 'Saving' });\n"
            + "screen.getByRole('alert', { name: /x/, hidden: true });\n"
            + "screen.getByRole('button', { name: 'Save' });\n");
    String other = "tests/pages/Other.test.tsx";
    files.put(other, "screen.getByRole('alert', { name: /x/ });\n");
    String out =
        " FAIL  tests/pages/DepartmentDetailPage.test.tsx > Page > shows the error\n"
            + "TestingLibraryElementError: Unable to find role=\"alert\" and name"
            + " `/Department not found\\.?/i`\n"
            + " FAIL  tests/pages/Other.test.tsx > Other > x\n"
            + "AssertionError: expected 1 to be 2\n"
            + " FAIL  tests/pages/Gone.test.tsx > Gone > x\n"
            + "TestingLibraryElementError: Unable to find role=\"status\" and name `x`\n";
    ImportFixer.Fixes fixes = BuildRepairs.alertNames(out, files);
    assertThat(fixes.changed()).containsOnlyKeys(page);
    assertThat(files.get(page))
        .contains(
            "screen.getByText(/Department not found\\.?/i, { selector: '[role=\"alert\"],"
                + " [role=\"alert\"] *' })")
        .contains(
            "screen.findByText('Saving', { selector: '[role=\"status\"], [role=\"status\"] *' })")
        .contains("screen.getByRole('alert', { name: /x/, hidden: true });")
        .contains("screen.getByRole('button', { name: 'Save' });");
    assertThat(files.get(other)).isEqualTo("screen.getByRole('alert', { name: /x/ });\n");
    assertThat(fixes.notes())
        .containsExactly(
            page + ": finds alerts and statuses by their text (they take no name from it)");
    assertThat(BuildRepairs.alertNames(null, files).changed()).isEmpty();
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
  void slowTestTimers() {
    Map<String, String> files = new LinkedHashMap<>();
    String page = "src/__tests__/pages/EmployeeDetailPage.test.tsx";
    files.put(
        page,
        "const slow = new Promise<X[]>((resolve) => {\n"
            + "  setTimeout(() => resolve([]), 1000);\n"
            + "});\n"
            + "setTimeout(\n  () => {\n    done(f(1, 2));\n  },\n  2500,\n);\n"
            + "setTimeout(() => resolve([]), 200);\n"
            + "setTimeout(tick, delayMs);\n");
    String passing = "src/__tests__/Other.test.tsx";
    files.put(passing, "setTimeout(() => resolve([]), 1000);\n");
    String out =
        " FAIL  src/__tests__/pages/EmployeeDetailPage.test.tsx > Page > renders the loading state\n"
            + "TestingLibraryElementError: Unable to find an element with the text: Ada Lovelace\n"
            + " FAIL  src/__tests__/Gone.test.tsx > Gone > x\n";

    ImportFixer.Fixes fixes = BuildRepairs.slowTestTimers(out, files);

    assertThat(fixes.changed()).containsOnlyKeys(page);
    assertThat(files.get(page))
        .isEqualTo(
            "const slow = new Promise<X[]>((resolve) => {\n"
                + "  setTimeout(() => resolve([]), 50);\n"
                + "});\n"
                + "setTimeout(\n  () => {\n    done(f(1, 2));\n  },\n  50,\n);\n"
                + "setTimeout(() => resolve([]), 200);\n"
                + "setTimeout(tick, delayMs);\n");
    assertThat(fixes.notes())
        .containsExactly(
            page + ": shortens 2 test delays to 50 ms (waitFor gives up after 1000 ms)");
    assertThat(files.get(passing)).isEqualTo("setTimeout(() => resolve([]), 1000);\n");
    assertThat(BuildRepairs.slowTestTimers(null, files).changed()).isEmpty();
    // An unclosed call (a cut-off file) is left alone.
    files.put(page, "setTimeout(() => resolve([]), 1000\n");
    assertThat(BuildRepairs.slowTestTimers(out, files).changed()).isEmpty();
  }

  @Test
  void run29And30Fixes_edgeCases() {
    Map<String, String> hooks = new LinkedHashMap<>();
    // An arrow hook that already imports useRef; a callback in a non-hook call's array stays.
    hooks.put(
        "src/hooks/usePoll.ts",
        "import { useEffect, useRef } from 'react';\n"
            + "export const usePoll = (onTick: () => void, wrap: (f: () => void) => void) => {\n"
            + "  useEffect(() => {\n    onTick();\n  }, [onTick]);\n"
            + "  helper(() => {\n    wrap(onTick);\n  }, [wrap]);\n};\n");
    hooks.put("src/hooks/useNothing.ts", "export default function x(a: () => void) {}\n");
    ImportFixer.Fixes h = BuildRepairs.unstableHookCallbacks(hooks);
    assertThat(h.changed()).containsOnlyKeys("src/hooks/usePoll.ts");
    assertThat(hooks.get("src/hooks/usePoll.ts"))
        .startsWith("import { useEffect, useRef } from 'react';\n")
        .contains("onTickRef.current();")
        .contains("}, []);")
        .contains("}, [wrap]);");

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
        " FAIL  src/pages/X.test.tsx > X > a\n"
            + "Error: Unable to find role=\"alert\" and name `x`\n"
            + " FAIL  src/pages/X.test.tsx > X > b\n"
            + "Error: Found multiple elements with the text: Save\n";
    assertThat(BuildRepairs.alertNames(out, tests).changed()).isEmpty();
    assertThat(BuildRepairs.ambiguousTextQueries(out, tests).changed()).isEmpty();
  }

  @Test
  void concatenatedJavaTypes() {
    String dir = "src/main/java/com/example/w/";
    Map<String, String> files = new LinkedHashMap<>();
    files.put(
        dir + "service/impl/ProductServiceImpl.java",
        "package com.example.w.service.impl;\n\nclass ProductServiceImpl {\n}\n"
            + "package com.example.w.dto.product;\n\nimport java.math.BigDecimal;\n\n"
            + "public record ProductCreateRequest(String sku, BigDecimal unitCost) {}\n"
            + "package com.example.w.dto.product;\n\n"
            + "/** Stock. */\npublic record ProductStockItem(Long productId) {}\n");
    files.put(
        dir + "dto/product/ProductCreateRequest.java",
        "package com.example.w.dto.product;\n\nrecord ProductCreateRequest() {}\n");
    files.put(
        dir + "Fine.java",
        "package com.example.w;\n\n// package com.example.other;\nclass Fine {}\n");
    files.put(dir + "Gone.java", null);
    ImportFixer.Fixes fixes = BuildRepairs.concatenatedJavaTypes(files);
    assertThat(files.get(dir + "service/impl/ProductServiceImpl.java"))
        .isEqualTo("package com.example.w.service.impl;\n\nclass ProductServiceImpl {\n}\n");
    // A type that has its own file keeps it; one that doesn't gets one.
    assertThat(files.get(dir + "dto/product/ProductCreateRequest.java"))
        .isEqualTo("package com.example.w.dto.product;\n\nrecord ProductCreateRequest() {}\n");
    assertThat(files.get(dir + "dto/product/ProductStockItem.java"))
        .isEqualTo(
            "package com.example.w.dto.product;\n\n/** Stock. */\npublic record ProductStockItem(Long productId) {}\n");
    assertThat(fixes.changed())
        .containsOnlyKeys(
            dir + "service/impl/ProductServiceImpl.java",
            dir + "dto/product/ProductStockItem.java");
    assertThat(fixes.notes())
        .containsExactly(
            dir
                + "service/impl/ProductServiceImpl.java: moved out the types pasted after it"
                + " (ProductCreateRequest already had its file; ProductStockItem → "
                + dir
                + "dto/product/ProductStockItem.java)");
  }
}

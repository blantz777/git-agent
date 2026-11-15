package com.lantz.gitagent.tools;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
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
}

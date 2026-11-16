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
        .contains("\"@mui/icons-material\" : \"^6.1.0\"")
        .contains("\"axios\" : \"" + BuildRepairs.KNOWN_VERSIONS.get("axios") + "\"")
        .contains("\"left-pad\" : \"latest\"")
        .contains("\"@other/y\" : \"latest\"")
        .doesNotContain("local")
        .doesNotContain("alias")
        .doesNotContain("\"node\"");
    assertThat(fixes.notes()).singleElement().asString().contains("@mui/icons-material ^6.1.0");
    assertThat(BuildRepairs.missingPackages(out, files).changed()).isEmpty();
  }

  @Test
  void missingPackages_viteConfigImport() {
    Map<String, String> files =
        new LinkedHashMap<>(Map.of("package.json", "{\"devDependencies\": {\"vite\": \"^5\"}}"));
    String out =
        "Error [ERR_MODULE_NOT_FOUND]: Cannot find package '@vitejs/plugin-react' imported from"
            + " /x/vite.config.ts.timestamp-1.mjs\n";
    BuildRepairs.missingPackages(out, files);
    assertThat(files.get("package.json")).contains("\"@vitejs/plugin-react\" : \"^4.3.4\"");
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
  void missingPackages_cases() {
    String out = "x(1,1): error TS2307: Cannot find module 'axios' or its";
    Map<String, String> devScope =
        new LinkedHashMap<>(Map.of("package.json", "{\"devDependencies\": {\"@mui/a\": \"^5\"}}"));
    BuildRepairs.missingPackages(
        "x(1,1): error TS2307: Cannot find module '@mui/b' or its", devScope);
    assertThat(devScope.get("package.json")).contains("\"@mui/b\" : \"^5\"");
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
        .contains("\"@vitest/ui\" : \"latest\"")
        .contains("\"vite\" : \"latest\"")
        .contains("\"react-router-dom\" : \"^6\"")
        .doesNotContain("nope-pkg")
        .doesNotContain("vitest-ui")
        .doesNotContain("\"react-router\"");
    assertThat(fixes.notes()).singleElement().asString().contains("removed nope-pkg");
    assertThat(BuildRepairs.unknownPackages(out, files).changed()).isEmpty();
  }

  @Test
  void unknownPackages_cases() {
    String out =
        "npm error 404 Not Found - GET https://registry.npmjs.org/testing-library-react - x";
    Map<String, String> custom =
        new LinkedHashMap<>(
            Map.of("package.json", "{\"devDependencies\": {\"testing-library-react\": \"next\"}}"));
    BuildRepairs.unknownPackages(out, custom);
    assertThat(custom.get("package.json")).contains("\"@testing-library/react\" : \"next\"");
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
}

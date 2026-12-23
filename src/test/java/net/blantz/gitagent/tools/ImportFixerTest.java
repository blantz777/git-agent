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

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ImportFixerTest {

  @TempDir Path tmp;

  private static final String TEST = "src/test/java/p/FooTest.java";
  private static final String WRONG =
      "import org.springframework.test.context.junit.jupiter.MockitoExtension;";

  private static String javac(String file, String importLine) {
    return "/abs/repo/" + file + ":14: error: cannot find symbol\n" + importLine + "\n   ^\n";
  }

  private Path jar(String name, String... entries) throws Exception {
    Path jar = tmp.resolve(name);
    try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(jar))) {
      for (String e : entries) {
        zip.putNextEntry(new ZipEntry(e));
        zip.closeEntry();
      }
    }
    return jar;
  }

  @Test
  void badImports_bothJavacMessages() {
    Map<String, String> files = Map.of(TEST, "x", "src/main/java/p/Bar.java", "x");
    String out =
        javac(TEST, WRONG)
            + "/abs/repo/src/main/java/p/Bar.java:2: error: package a.b does not exist\n"
            + "import a.b.Thing;\n"
            + javac(TEST, WRONG)
            + "/elsewhere/Other.java:1: error: cannot find symbol\nimport x.Y;\n";
    assertThat(ImportFixer.badImports(out, files))
        .containsExactly(
            new ImportFixer.BadImport(
                TEST, "org.springframework.test.context.junit.jupiter", "MockitoExtension"),
            new ImportFixer.BadImport("src/main/java/p/Bar.java", "a.b", "Thing"));
    assertThat(ImportFixer.badImports(null, files)).isEmpty();
  }

  @Test
  void fix_fromAJar() throws Exception {
    Path jar =
        jar(
            "mockito.jar",
            "META-INF/MockitoExtension.class",
            "org/mockito/junit/jupiter/MockitoExtension.class",
            "org/mockito/junit/jupiter/MockitoExtension$Inner.class",
            "Top.class",
            "org/mockito/Other.class",
            "org/mockito/README.txt");
    Files.writeString(tmp.resolve("broken.jar"), "not a zip");
    Map<String, String> files = new LinkedHashMap<>();
    files.put(TEST, "package p;\n" + WRONG + "\nclass FooTest {}\n");
    ImportFixer fixer =
        new ImportFixer(
            dir ->
                List.of(
                    jar.toFile(),
                    tmp.resolve("broken.jar").toFile(),
                    tmp.toFile(),
                    tmp.resolve("gone.jar").toFile()));
    ImportFixer.Fixes fixes = fixer.fix(javac(TEST, WRONG), files, tmp.toFile(), "p");
    assertThat(fixes.changed()).containsOnlyKeys(TEST);
    assertThat(files.get(TEST))
        .contains("import org.mockito.junit.jupiter.MockitoExtension;")
        .doesNotContain("springframework");
    assertThat(fixes.notes())
        .containsExactly(
            TEST
                + ": org.springframework.test.context.junit.jupiter.MockitoExtension →"
                + " org.mockito.junit.jupiter.MockitoExtension");
  }

  @Test
  void fix_fromTheAppsOwnSources_andSkips() {
    Map<String, String> files = new LinkedHashMap<>();
    files.put("src/main/java/p/model/Thing.java", "package p.model;");
    files.put("src/main/java/q/Thing.java", "package q;");
    files.put("src/main/java/p/model/Widget.java", "package p.model;");
    files.put("src/main/resources/Widget.java.txt", "x");
    files.put(TEST, "import p.Widget;\nimport p.Thing;\nimport p.Gone;\n");
    files.put("src/main/java/p/Other.java", "no import line here");
    String out =
        javac(TEST, "import p.Widget;")
            + javac(TEST, "import p.Thing;")
            + javac(TEST, "import p.Gone;")
            + javac("src/main/java/p/Other.java", "import p.model.Widget2;")
            + javac("src/main/java/p/Other.java", "import r.Widget;");
    AtomicInteger calls = new AtomicInteger();
    ImportFixer fixer =
        new ImportFixer(
            dir -> {
              calls.incrementAndGet();
              return List.of();
            });
    ImportFixer.Fixes fixes = fixer.fix(out, files, new File("."), null);
    // Widget: one package → fixed; Thing: two packages → left; Gone: none → left;
    // Other.java: the wrong line isn't in the file → left.
    assertThat(fixes.changed()).containsOnlyKeys(TEST);
    assertThat(files.get(TEST)).contains("import p.model.Widget;").contains("import p.Thing;");
    assertThat(fixes.notes()).hasSize(1);
    assertThat(calls).hasValue(1);

    assertThat(fixer.fix("BUILD FAILED", files, new File("."), null).changed()).isEmpty();
    assertThat(calls).hasValue(1);
  }

  @Test
  void pick() {
    assertThat(ImportFixer.pick(new LinkedHashSet<>(List.of("a")))).isEqualTo("a");
    assertThat(ImportFixer.pick(new LinkedHashSet<>(List.of("a", "a.internal", "b.shaded.c"))))
        .isEqualTo("a");
    assertThat(ImportFixer.pick(new LinkedHashSet<>(List.of("a", "b")))).isNull();
    assertThat(ImportFixer.pick(new LinkedHashSet<>(List.of("a.impl", "b.internal")))).isNull();
    assertThat(ImportFixer.pick(new LinkedHashSet<>())).isNull();
  }

  @Test
  void fix_leavesTheAppsOwnPackageAlone() {
    Map<String, String> files = new LinkedHashMap<>();
    files.put(
        "src/main/java/com/example/shop/Svc.java", "import com.example.shop.exception.Gone;\n");
    files.put("src/main/java/com/example/shop/Other.java", "import com.example.shop.Gone;\n");
    Path jar = tmp.resolve("x.jar");
    ImportFixer fixer = new ImportFixer(dir -> List.of());
    String out =
        javac("src/main/java/com/example/shop/Svc.java", "import com.example.shop.exception.Gone;")
            + javac("src/main/java/com/example/shop/Other.java", "import com.example.shop.Gone;");
    files.put("src/main/java/jakarta/x/Gone.java", "package jakarta.x;");
    assertThat(fixer.fix(out, files, tmp.toFile(), "com.example.shop").changed()).isEmpty();
    // another of the app's own packages is fine
    files.put("src/main/java/com/example/shop/model/Gone.java", "package com.example.shop.model;");
    files.remove("src/main/java/jakarta/x/Gone.java");
    assertThat(fixer.fix(out, files, tmp.toFile(), "com.example.shop").changed()).hasSize(2);
    files.put(
        "src/main/java/com/example/shop/Svc.java", "import com.example.shop.exception.Gone;\n");
    files.put("src/main/java/jakarta/x/Gone.java", "package jakarta.x;");
    files.remove("src/main/java/com/example/shop/model/Gone.java");
    // without the app's package, the same import would be redirected to the library
    assertThat(fixer.fix(out, files, tmp.toFile(), null).changed())
        .containsKey("src/main/java/com/example/shop/Svc.java");
    assertThat(jar).doesNotExist();
  }

  private static String missing(String path, int line, String kind, String name) {
    return path
        + ":"
        + line
        + ": error: cannot find symbol\n        x\n        ^\n  symbol:   "
        + kind
        + " "
        + name
        + "\n  location: class FooTest\n";
  }

  @Test
  void missingImports_appJdkAndLibraries(@TempDir Path dir) throws IOException {
    Path lib =
        jarIn(
            dir,
            "spring.jar",
            "org/springframework/web/server/ResponseStatusException.class",
            "org/mockito/junit/jupiter/MockitoExtension.class",
            "a/Twice.class",
            "b/Twice.class");
    String test = "src/test/java/p/service/FooTest.java";
    Map<String, String> files = new LinkedHashMap<>();
    files.put("src/main/java/p/repository/DeptRepository.java", "package p.repository;");
    files.put("src/main/java/p/a/Dup.java", "package p.a;");
    files.put("src/main/java/p/b/Dup.java", "package p.b;");
    files.put("src/main/java/p/service/Same.java", "package p.service;");
    files.put(test, "package p.service;\n\nimport java.util.List;\n\nclass FooTest {}\n");
    files.put("src/test/java/p/BarTest.java", "class BarTest {}");
    files.put("src/test/java/p/HasTest.java", "package p;\nimport x.Optional;\nclass HasTest {}");
    String out =
        missing(test, 3, "class", "DeptRepository")
            + missing(test, 4, "variable", "Optional")
            + missing(test, 5, "class", "ResponseStatusException")
            + missing(test, 6, "class", "Dup")
            + missing(test, 7, "class", "Twice")
            + missing(test, 8, "class", "Nowhere")
            + missing(test, 9, "class", "Same")
            + missing(test, 10, "variable", "MAX_VALUE")
            + missing("src/test/java/p/BarTest.java", 1, "class", "LocalDate")
            + missing("src/test/java/p/HasTest.java", 1, "variable", "Optional")
            + missing("src/test/java/p/GoneTest.java", 1, "class", "LocalDate")
            // Run 103: a class in an annotation on the class itself has no location line.
            + "src/test/java/p/ExtTest.java:21: error: cannot find symbol\n"
            + "@ExtendWith(MockitoExtension.class)\n            ^\n"
            + "  symbol: class MockitoExtension\n1 error\n"
            // A member of a variable is not a class to import.
            + "src/test/java/p/BarTest.java:2: error: cannot find symbol\n x\n ^\n"
            + "  symbol:   variable Status\n  location: variable order of type Order\n";
    files.put(
        "src/test/java/p/ExtTest.java",
        "package p;\n\n@ExtendWith(MockitoExtension.class)\nclass ExtTest {}");
    AtomicInteger calls = new AtomicInteger();
    ImportFixer fixer =
        new ImportFixer(
            d -> {
              calls.incrementAndGet();
              return List.of(lib.toFile());
            });
    ImportFixer.Fixes fixes = fixer.fix(out, files, dir.toFile(), "p");
    assertThat(fixes.changed())
        .containsOnlyKeys(test, "src/test/java/p/BarTest.java", "src/test/java/p/ExtTest.java");
    assertThat(files.get("src/test/java/p/ExtTest.java"))
        .contains("import org.mockito.junit.jupiter.MockitoExtension;");
    assertThat(files.get(test))
        .isEqualTo(
            "package p.service;\n\nimport java.util.List;\nimport p.repository.DeptRepository;\n"
                + "import java.util.Optional;\n"
                + "import org.springframework.web.server.ResponseStatusException;\n\n"
                + "class FooTest {}\n");
    assertThat(files.get("src/test/java/p/BarTest.java"))
        .isEqualTo("import java.time.LocalDate;\n\nclass BarTest {}");
    assertThat(calls).hasValue(1);
    assertThat(fixer.missingImports(null, files, dir.toFile()).changed()).isEmpty();
    assertThat(ImportFixer.jdkPackage("Nowhere")).isNull();
    assertThat(ImportFixer.withImports("package q;\nclass A {}", List.of("import a.B;")))
        .isEqualTo("package q;\n\nimport a.B;\nclass A {}");
  }

  private static Path jarIn(Path dir, String name, String... entries) throws IOException {
    Path jar = dir.resolve(name);
    try (java.util.zip.ZipOutputStream zip =
        new java.util.zip.ZipOutputStream(Files.newOutputStream(jar))) {
      for (String e : entries) {
        zip.putNextEntry(new java.util.zip.ZipEntry(e));
        zip.closeEntry();
      }
    }
    return jar;
  }

  @Test
  void badImports_matchWholePathsOnly() {
    Map<String, String> files = Map.of("src/main/java/p/Bar.java", "x");
    String out =
        "src/main/java/p/Bar.java:2: error: package a.b does not exist\nimport a.b.Thing;\n"
            + "/abs/xsrc/main/java/p/Bar.java:3: error: package c.d does not exist\n"
            + "import c.d.Other;\n";
    assertThat(ImportFixer.badImports(out, files))
        .containsExactly(new ImportFixer.BadImport("src/main/java/p/Bar.java", "a.b", "Thing"));
  }

  @Test
  void index_wantedTopLevelClassesOfJavaSourcesAndJars() throws Exception {
    Path jar =
        jar(
            "lib.jar",
            "b/Foo.class",
            "a/Foo.scala",
            "META-INF/versions/9/c/Foo.class",
            "Foo.class",
            "b/Bar.class");
    Path zip = jar("lib.zip", "z/Foo.class");
    Map<String, String> files = new LinkedHashMap<>();
    files.put("src/main/java/p/Foo.java", "package p;");
    files.put("src/main/java/q/Foo.json", "{}");
    files.put("Foo.java", "class Foo {}");
    files.put("src/main/java/p/Bar.java", "package p;");
    assertThat(
            ImportFixer.index(
                List.of(new ImportFixer.BadImport("x", "y", "Foo")),
                files,
                List.of(jar.toFile(), zip.toFile())))
        .containsExactly(Map.entry("Foo", new LinkedHashSet<>(List.of("p", "b"))));
  }

  @Test
  void jdkPackageAndPick_edges() {
    // java.io and java.nio.file both have a FileSystem: no one package.
    assertThat(ImportFixer.jdkPackage("FileSystem")).isNull();
    assertThat(ImportFixer.jdkPackage("LocalDate")).isEqualTo("java.time");
    assertThat(ImportFixer.pick(new LinkedHashSet<>(List.of("a.internal"))))
        .isEqualTo("a.internal");
  }

  @Test
  void missingImports_absolutePathsAndDeletedFiles() {
    String test = "src/test/java/p/FooTest.java";
    Map<String, String> files = new LinkedHashMap<>();
    files.put(test, "package p;\n\nclass FooTest {}\n");
    files.put("src/test/java/p/GoneTest.java", null);
    String out =
        missing("/abs/repo/" + test, 3, "class", "LocalDate")
            + missing("src/test/java/p/GoneTest.java", 3, "class", "LocalDate");
    ImportFixer.Fixes fixes = new ImportFixer(d -> List.of()).missingImports(out, files, null);
    assertThat(fixes.changed())
        .containsExactly(
            Map.entry(test, "package p;\n\nimport java.time.LocalDate;\n\nclass FooTest {}\n"));
    assertThat(fixes.notes()).containsExactly(test + ": added import java.time.LocalDate;");
  }

  @Test
  void fix_aLibraryImportMovesToALibraryInAnApp() throws Exception {
    Path jar = jar("lib.jar", "org/mockito/junit/jupiter/MockitoExtension.class");
    Map<String, String> files = new LinkedHashMap<>();
    files.put(TEST, WRONG + "\n");
    files.put("src/test/java/p/GoneTest.java", null);
    ImportFixer fixer = new ImportFixer(d -> List.of(jar.toFile()));
    String out = javac(TEST, WRONG) + javac("src/test/java/p/GoneTest.java", WRONG);
    ImportFixer.Fixes fixes = fixer.fix(out, files, tmp.toFile(), "com.example");
    assertThat(fixes.changed())
        .containsExactly(Map.entry(TEST, "import org.mockito.junit.jupiter.MockitoExtension;\n"));
  }

  @Test
  void withoutAnAppPackageAnImportFromAPackageNamedNullStillMoves() {
    Map<String, String> files = new LinkedHashMap<>();
    files.put("src/main/java/p/model/Widget.java", "package p.model;");
    files.put(TEST, "import null.sub.Widget;\n");
    ImportFixer fixer = new ImportFixer(dir -> List.of());
    ImportFixer.Fixes fixes =
        fixer.fix(javac(TEST, "import null.sub.Widget;"), files, new File("."), null);
    assertThat(fixes.changed()).containsOnlyKeys(TEST);
    assertThat(files.get(TEST)).isEqualTo("import p.model.Widget;\n");
  }
}

package com.lantz.gitagent.tools;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.File;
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
}

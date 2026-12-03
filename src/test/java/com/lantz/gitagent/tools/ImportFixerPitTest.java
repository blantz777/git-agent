package com.lantz.gitagent.tools;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.File;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Which files and archives {@link ImportFixer#index} reads. */
class ImportFixerPitTest {

  @TempDir Path tmp;

  private static List<ImportFixer.BadImport> wanting(String name) {
    return List.of(new ImportFixer.BadImport("A.java", "", name));
  }

  @Test
  void aSourcePathStartingAtJavaCounts() {
    assertThat(ImportFixer.index(wanting("Foo"), Map.of("/java/a/Foo.java", ""), List.of()))
        .isEqualTo(Map.of("Foo", Set.of("a")));
  }

  @Test
  void aClassInTheDefaultPackageIsNoCandidate() {
    assertThat(ImportFixer.index(wanting("Foo"), Map.of("src/java//Foo.java", ""), List.of()))
        .isEmpty();
  }

  @Test
  void onlyJarsAreRead() throws Exception {
    File zip = tmp.resolve("classes.zip").toFile();
    try (OutputStream out = Files.newOutputStream(zip.toPath());
        ZipOutputStream z = new ZipOutputStream(out)) {
      z.putNextEntry(new ZipEntry("a/b/Foo.class"));
      z.write(new byte[] {1});
      z.closeEntry();
    }
    assertThat(ImportFixer.index(wanting("Foo"), Map.of(), List.of(zip))).isEmpty();
    File jar = tmp.resolve("classes.jar").toFile();
    Files.copy(zip.toPath(), jar.toPath());
    assertThat(ImportFixer.index(wanting("Foo"), Map.of(), List.of(jar)))
        .isEqualTo(Map.of("Foo", Set.of("a.b")));
  }
}

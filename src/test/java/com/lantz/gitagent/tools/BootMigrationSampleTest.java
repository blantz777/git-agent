package com.lantz.gitagent.tools;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * Migrates a copy of a real Boot 3 app to Boot 4 for a real build, when {@code BOOT_MIGRATION_DIR}
 * is set (the app's folder; it is changed in place). The build of that app is {@link
 * BootMigration}'s real test; {@link BootMigrationTest} only checks the rewrites.
 */
@EnabledIfEnvironmentVariable(named = "BOOT_MIGRATION_DIR", matches = ".+")
class BootMigrationSampleTest {

  @Test
  void migrateSample() throws IOException {
    Path dir = Path.of(System.getenv("BOOT_MIGRATION_DIR"));
    Map<String, String> files = new LinkedHashMap<>();
    try (Stream<Path> paths = Files.walk(dir)) {
      for (Path p : paths.filter(Files::isRegularFile).toList()) {
        String rel = dir.relativize(p).toString();
        if (rel.endsWith(".java") || rel.equals("build.gradle.kts")) {
          files.put(rel, Files.readString(p));
        }
      }
    }
    AppGenerator.writeFiles(BootMigration.migrate(files, "4.2.0"), new File(dir.toString()));
  }
}

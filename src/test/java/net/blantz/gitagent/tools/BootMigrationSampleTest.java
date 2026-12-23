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

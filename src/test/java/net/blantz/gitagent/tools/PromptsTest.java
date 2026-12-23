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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

class PromptsTest {

  @Test
  void readsAPromptAndFillsInItsValues() {
    assertThat(Prompts.text("review-pipeline/coder-system.txt")).startsWith("You are");
  }

  @Test
  void refusesAMissingPromptOrValue() {
    assertThatThrownBy(() -> Prompts.text("none/none.txt"))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("/prompts/none/none.txt");
    assertThatThrownBy(() -> Prompts.text("review-pipeline/coder-system.txt", Map.of("X", "y")))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("has no {{X}}");
  }

  @Test
  void everyPromptFileIsUsed() throws IOException {
    final Path root = Path.of("src/main/resources/prompts");
    final String sources;
    try (Stream<Path> java = Files.walk(Path.of("src/main/java"))) {
      sources =
          java.filter(p -> p.toString().endsWith(".java"))
              .map(
                  p -> {
                    try {
                      return Files.readString(p);
                    } catch (IOException e) {
                      throw new java.io.UncheckedIOException(e);
                    }
                  })
              .reduce("", String::concat);
    }
    try (Stream<Path> files = Files.walk(root)) {
      files
          .filter(Files::isRegularFile)
          .map(p -> root.relativize(p).toString())
          .forEach(
              rel -> {
                assertThat(sources).as(rel).contains("\"" + rel + "\"");
              });
    }
  }
}

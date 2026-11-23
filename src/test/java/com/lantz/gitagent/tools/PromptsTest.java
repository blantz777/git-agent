package com.lantz.gitagent.tools;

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
    assertThat(ReviewPipeline.CRITIC1_SYSTEM)
        .startsWith("You are a code reviewer focused on correctness.")
        .endsWith(ReviewReport.TWO_PARTS)
        .doesNotContain("{{");
    assertThat(ReviewPipeline.CRITIC2_SYSTEM).endsWith(ReviewReport.TWO_PARTS);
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

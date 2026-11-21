package com.lantz.gitagent.tools;

import static com.lantz.gitagent.GitFixture.BAR_PATH;
import static com.lantz.gitagent.GitFixture.FOO;
import static com.lantz.gitagent.GitFixture.FOO_PATH;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.lantz.gitagent.GitFixture;
import dev.langchain4j.model.ollama.OllamaChatModel;
import java.nio.file.Path;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DeepCodeReviewToolTest {

  @TempDir Path tmp;
  GitFixture fx;

  @BeforeEach
  void setUp() {
    fx = GitFixture.create(tmp);
  }

  private DeepCodeReviewTool tool(OllamaChatModel coder) {
    return new DeepCodeReviewTool(
        fx.workspace,
        new ReviewPipeline(
            fx.git, coder, GitFixture.model("c1 finding"), GitFixture.model("c2 finding")),
        fx.props);
  }

  /** Bar fails (e.g. context overflow), Foo gets a change; src/test is excluded. */
  @Test
  void wholeRepo_perFileFailureReported_runContinues() {
    OllamaChatModel coder =
        GitFixture.model(
            p -> {
              if (p.contains("File: " + BAR_PATH)) {
                throw new IllegalStateException("prompt too long");
              }
              return FOO.replace("return 1;", "return 2;");
            });
    String report = tool(coder).deepCodeReview("demo:main");

    assertThat(report)
        .startsWith("# Deep Code Review @ `main`")
        .contains("**Files reviewed:** 2\n")
        .contains("### `" + BAR_PATH + "`\n\n_Review failed: prompt too long_")
        .contains("### `" + FOO_PATH + "`\n\n#### Findings in the current file")
        .contains("+    return 2;")
        .contains("c1 finding")
        .contains("c2 finding")
        .doesNotContain("BarTest")
        .doesNotContain("Not reviewed");
    assertThat(fx.leftoverClones("deep-code-review")).isZero();
  }

  @Test
  void capLimitsFiles_restListed_noChangeReported() {
    fx.props.setDeepReviewMaxFiles(0); // clamped to 1
    String report =
        tool(GitFixture.model(p -> p.substring(p.indexOf("package com.example;"))))
            .deepCodeReview("demo:main:src/main/java");
    assertThat(report)
        .contains("**Files reviewed:** 1 of 2")
        .contains("### `" + BAR_PATH + "`\n\nCoder produced no suggested changes.")
        .contains("## Not reviewed (over the 1-file limit)")
        .contains("- `" + FOO_PATH + "`");
  }

  @Test
  void noJavaFiles_throws() {
    DeepCodeReviewTool t = tool(GitFixture.model(FOO));
    assertThatThrownBy(() -> t.deepCodeReview("demo:main:src/test"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("No .java source files");
    assertThat(fx.leftoverClones("deep-code-review")).isZero();
  }
}

package com.lantz.gitagent.tools;

import static org.assertj.core.api.Assertions.assertThat;

import com.lantz.gitagent.config.GitAgentProperties;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** {@link BuildVerifier}'s summary of a failed compile and its included builds without repos. */
class BuildVerifierPitTest {

  @TempDir Path tmp;

  @Test
  void aFailedCompileSaysSo() {
    assertThat(new BuildVerifier.Result(BuildVerifier.Status.FAILED, "x", false).summary())
        .isEqualTo("**Build check:** FAILED — see build output below");
  }

  @Test
  void withoutAWorkspaceNoSiblingIsLinked() throws Exception {
    File tree = Files.createDirectories(tmp.resolve("work/tree")).toFile();
    Files.writeString(tree.toPath().resolve("settings.gradle"), "includeBuild '../build-logic'\n");
    new BuildVerifier(new GitAgentProperties()).linkIncludedBuilds(tree);
    assertThat(tmp.resolve("work/build-logic")).doesNotExist();
  }
}

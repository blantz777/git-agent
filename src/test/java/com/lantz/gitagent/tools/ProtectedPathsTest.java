package com.lantz.gitagent.tools;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.lantz.gitagent.config.ProtectedPathSettings;
import java.util.List;
import org.junit.jupiter.api.Test;

class ProtectedPathsTest {

  private final ProtectedPathSettings settings = new ProtectedPathSettings();

  @Test
  void defaultsRefuseBuildScriptsWrapperAndWorkflows() {
    List<String> paths =
        List.of(
            "build.gradle",
            "./sub/build.gradle.kts",
            "settings.gradle",
            "a/b/settings.gradle.kts",
            "gradlew",
            "/gradlew.bat",
            "gradle/wrapper/gradle-wrapper.properties",
            "sub\\gradle\\wrapper\\gradle-wrapper.jar",
            ".forgejo/workflows/check.yml",
            "src/main/java/Foo.java",
            "build.gradle.bak",
            "docs/.forgejo/workflows/x.yml",
            "gradle/libs.versions.toml",
            "build.gradle");
    assertThat(ProtectedPaths.refused(paths, settings))
        .containsExactly(
            "build.gradle",
            "./sub/build.gradle.kts",
            "settings.gradle",
            "a/b/settings.gradle.kts",
            "gradlew",
            "/gradlew.bat",
            "gradle/wrapper/gradle-wrapper.properties",
            "sub\\gradle\\wrapper\\gradle-wrapper.jar",
            ".forgejo/workflows/check.yml");
  }

  @Test
  void allowedOrNoSettings() {
    settings.setAllowChanges(true);
    assertThat(settings.isAllowChanges()).isTrue();
    assertThat(ProtectedPaths.refused(List.of("build.gradle"), settings)).isEmpty();
    assertThat(ProtectedPaths.refused(List.of("build.gradle"), null)).isEmpty();
  }

  @Test
  void customGlobs() {
    settings.setPatterns(List.of("*.sh", "ci/**", "Make?ile", "deploy/**/run.sh"));
    assertThat(settings.getPatterns()).hasSize(4);
    assertThat(
            ProtectedPaths.refused(
                List.of(
                    "x.sh",
                    "a/x.sh",
                    "ci/a/b",
                    "Makefile",
                    "deploy/run.sh",
                    "deploy/a/b/run.sh",
                    "cix"),
                settings))
        .containsExactly("x.sh", "ci/a/b", "Makefile", "deploy/a/b/run.sh");
  }

  @Test
  void checkThrowsWithTheReason() {
    assertThatThrownBy(
            () -> ProtectedPaths.check(List.of("gradlew", "A.java"), settings, "fix_issue"))
        .isInstanceOf(ProtectedPaths.RefusedException.class)
        .hasMessageStartingWith("fix_issue would change `gradlew`, which git-agent doesn't");
    ProtectedPaths.check(List.of("A.java"), settings, "fix_issue");
  }
}

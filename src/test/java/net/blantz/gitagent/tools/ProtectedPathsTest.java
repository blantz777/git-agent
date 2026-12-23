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

import java.util.List;
import net.blantz.gitagent.config.ProtectedPathSettings;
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

  @Test
  void aLeadingDotSlashOrSlashIsIgnoredWhateverThePattern() {
    settings.setPatterns(List.of("secret.txt"));
    assertThat(
            ProtectedPaths.refused(
                List.of("./secret.txt", "/secret.txt", "././secret.txt"), settings))
        .containsExactly("./secret.txt", "/secret.txt", "././secret.txt");
    assertThat(ProtectedPaths.refused(List.of("//secret.txt", "x/secret.txt"), settings))
        .containsExactly("//secret.txt");
    assertThat(ProtectedPaths.normalized("././/a/./b")).isEqualTo("a/./b");
  }

  @Test
  void aDoubleStarAloneMatchesAnythingIncludingSlashes() {
    settings.setPatterns(List.of("log**"));
    assertThat(ProtectedPaths.refused(List.of("logs/old/a.txt", "log", "xlog"), settings))
        .containsExactly("logs/old/a.txt", "log");
    assertThat(ProtectedPaths.glob("a*b").matcher("a/xb").matches()).isFalse();
  }

  @Test
  void theGuardOffRefusesNothing() {
    assertThat(ProtectedPaths.refused(List.of("build.gradle"), null)).isEmpty();
    settings.setAllowChanges(true);
    assertThat(ProtectedPaths.refused(List.of("build.gradle"), settings)).isEmpty();
  }
}

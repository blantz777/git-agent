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

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class OptionalDependenciesTest {

  private static final String BUILD =
      "dependencies {\n"
          + "    implementation(\"org.springframework.boot:spring-boot-starter-webmvc\")\n"
          + "    // git-agent:optional start\n"
          + "    implementation(\"org.springframework.boot:spring-boot-starter-restclient\")\n"
          + "    implementation(\"org.apache.commons:commons-lang3:3.21.0\")\n"
          + "    // a comment inside\n"
          + "    // git-agent:optional end\n"
          + "    runtimeOnly(\"com.h2database:h2\")\n"
          + "}\n";

  @Test
  @DisplayName("listed: the block's dependencies by artifact, nothing outside it")
  void listed() {
    assertThat(OptionalDependencies.listed(BUILD))
        .containsOnlyKeys("spring-boot-starter-restclient", "commons-lang3");
    assertThat(OptionalDependencies.listed(BUILD).get("commons-lang3"))
        .isEqualTo("    implementation(\"org.apache.commons:commons-lang3:3.21.0\")");
    assertThat(OptionalDependencies.listed("dependencies {}")).isEmpty();
  }

  @Test
  @DisplayName(
      "used: a main Java source naming what it provides; tests and other files don't count")
  void used() {
    Map<String, String> files = new LinkedHashMap<>();
    files.put("src/test/java/p/ATest.java", "RestClient c; org.apache.commons.lang3.StringUtils");
    files.put("README.md", "RestClient");
    files.put("src/main/resources/notes.txt", "RestClient");
    assertThat(OptionalDependencies.used("spring-boot-starter-restclient", files)).isFalse();
    files.put("src/main/java/p/A.java", "class A { RestClient.Builder b; }");
    assertThat(OptionalDependencies.used("spring-boot-starter-restclient", files)).isTrue();
    assertThat(OptionalDependencies.used("commons-lang3", files)).isFalse();
    assertThat(OptionalDependencies.used("spring-boot-starter-mail", files)).isFalse();
    assertThat(OptionalDependencies.used("something-else", files)).isFalse();
    files.put("src/main/java/p/M.java", "class M { JavaMailSender s; }");
    files.put("src/main/java/p/C.java", "@Cacheable class C {}");
    files.put("src/main/java/p/X.java", "@Aspect class X {}");
    assertThat(OptionalDependencies.used("spring-boot-starter-mail", files)).isTrue();
    assertThat(OptionalDependencies.used("spring-boot-starter-cache", files)).isTrue();
    assertThat(OptionalDependencies.used("spring-boot-starter-aspectj", files)).isTrue();
  }

  @Test
  @DisplayName("without: drops exactly the given lines")
  void without() {
    String line = OptionalDependencies.listed(BUILD).get("spring-boot-starter-restclient");
    String out = OptionalDependencies.without(BUILD, List.of(line));
    assertThat(out).doesNotContain("restclient").contains("commons-lang3").endsWith("}\n");
    assertThat(OptionalDependencies.without(BUILD, List.of())).isEqualTo(BUILD);
  }

  @Test
  @DisplayName(
      "missingStarters: a missing bean's starter is added once, at the top of dependencies")
  void missingStarters() {
    Map<String, String> files = new LinkedHashMap<>();
    files.put("build.gradle.kts", "plugins {}\ndependencies {\n    runtimeOnly(\"h2\")\n}\n");
    String output =
        "NoSuchBeanDefinitionException: No qualifying bean of type"
            + " 'org.springframework.web.client.RestClient$Builder' available\n"
            + "No qualifying bean of type 'org.springframework.web.client.RestClient$Builder'\n"
            + "No qualifying bean of type 'com.example.app.FooService' available";
    ImportFixer.Fixes fixes = OptionalDependencies.missingStarters(output, files);
    assertThat(fixes.changed()).containsOnlyKeys("build.gradle.kts");
    assertThat(files.get("build.gradle.kts"))
        .isEqualTo(
            "plugins {}\ndependencies {\n"
                + "    implementation(\"org.springframework.boot:spring-boot-starter-restclient\")\n"
                + "    runtimeOnly(\"h2\")\n}\n");
    assertThat(fixes.notes())
        .containsExactly(
            "added spring-boot-starter-restclient to build.gradle.kts: the context had no"
                + " org.springframework.web.client.RestClient$Builder bean");
    // Already there now: nothing more to add.
    assertThat(OptionalDependencies.missingStarters(output, files).changed()).isEmpty();
  }

  @Test
  @DisplayName("missingStarters: no build file, no dependencies block, or no such error → nothing")
  void missingStartersNothing() {
    String output = "No qualifying bean of type 'org.springframework.mail.javamail.JavaMailSender'";
    assertThat(OptionalDependencies.missingStarters(output, new LinkedHashMap<>()).changed())
        .isEmpty();
    Map<String, String> files = new LinkedHashMap<>(Map.of("build.gradle.kts", "plugins {}\n"));
    assertThat(OptionalDependencies.missingStarters(output, files).changed()).isEmpty();
    files.put("build.gradle.kts", "dependencies {\n}\n");
    assertThat(OptionalDependencies.missingStarters("BUILD FAILED", files).changed()).isEmpty();
    assertThat(OptionalDependencies.missingStarters(output, files).notes())
        .containsExactly(
            "added spring-boot-starter-mail to build.gradle.kts: the context had no"
                + " org.springframework.mail.javamail.JavaMailSender bean");
  }
}

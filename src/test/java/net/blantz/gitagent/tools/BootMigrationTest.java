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
import java.util.Map;
import org.junit.jupiter.api.Test;

class BootMigrationTest {

  private static final String BUILD =
      """
      plugins {
          java
          id("org.springframework.boot") version "3.5.16"
      }

      dependencies {
          implementation("org.springframework.boot:spring-boot-starter-web")
          implementation("org.springframework.boot:spring-boot-starter-data-jpa")
          implementation("org.springdoc:springdoc-openapi-starter-webmvc-ui:2.9.1")
          testImplementation("org.springframework.boot:spring-boot-starter-test")
      }
      """;

  @Test
  void buildFile() {
    assertThat(BootMigration.buildFile(BUILD, "4.2.0"))
        .contains("id(\"org.springframework.boot\") version \"4.2.0\"")
        .contains("\"org.springframework.boot:spring-boot-starter-webmvc\"")
        .contains("springdoc-openapi-starter-webmvc-ui:3.2.1\"")
        .contains(
            "    testImplementation(\"org.springframework.boot:spring-boot-starter-webmvc-test\")\n"
                + "    testImplementation(\"org.springframework.boot:"
                + "spring-boot-starter-data-jpa-test\")\n")
        .doesNotContain("spring-boot-starter-test\"");
    String noJpa = BUILD.replace("data-jpa", "validation");
    assertThat(BootMigration.buildFile(noJpa, "4.2.0"))
        .contains("spring-boot-starter-webmvc-test")
        .doesNotContain("data-jpa-test");
    String noTests = BUILD.replace("testImplementation", "// none");
    assertThat(BootMigration.buildFile(noTests, "4.2.0")).doesNotContain("webmvc-test");
  }

  @Test
  void javaFile() {
    String test =
        """
        import com.fasterxml.jackson.annotation.JsonIgnore;
        import com.fasterxml.jackson.core.JsonProcessingException;
        import com.fasterxml.jackson.databind.ObjectMapper;
        import com.fasterxml.jackson.databind.SerializationFeature;
        import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
        import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
        import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
        import org.springframework.boot.test.mock.mockito.MockBean;
        import org.springframework.boot.test.mock.mockito.SpyBean;

        @WebMvcTest
        class ATest {
          @MockBean S s;
          @SpyBean T t;
          private final ObjectMapper mapper =
              new ObjectMapper()
                  .registerModule(new JavaTimeModule())
                  .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
          void a() throws JsonProcessingException {}
        }
        """;
    assertThat(BootMigration.java(test))
        .isEqualTo(
            """
            import com.fasterxml.jackson.annotation.JsonIgnore;
            import tools.jackson.core.JacksonException;
            import tools.jackson.databind.ObjectMapper;
            import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
            import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
            import org.springframework.test.context.bean.override.mockito.MockitoBean;
            import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

            @WebMvcTest
            class ATest {
              @MockitoBean S s;
              @MockitoSpyBean T t;
              private final ObjectMapper mapper =
                  new ObjectMapper();
              void a() throws JacksonException {}
            }
            """);
    String keeps =
        "import tools.jackson.databind.SerializationFeature;\nclass B { SerializationFeature f; }\n";
    assertThat(BootMigration.java(keeps)).isEqualTo(keeps);
  }

  @Test
  void migrateOnlyBoot3KotlinBuilds() {
    Map<String, String> files = new LinkedHashMap<>();
    files.put("src/main/java/p/A.java", "import com.fasterxml.jackson.databind.ObjectMapper;\n");
    files.put("src/main/java/p/B.java", "class B {}\n");
    files.put("src/main/java/p/Null.java", null);
    files.put("README.md", "@MockBean");
    assertThat(BootMigration.migrate(files, "4.2.0")).isEmpty();

    files.put("build.gradle.kts", BUILD);
    assertThat(BootMigration.migrate(files, "3.5.17")).isEmpty();
    Map<String, String> migrated = BootMigration.migrate(files, "4.2.0");
    assertThat(migrated).containsOnlyKeys("build.gradle.kts", "src/main/java/p/A.java");

    files.put("build.gradle.kts", BUILD.replace("3.5.16", "4.2.0"));
    assertThat(BootMigration.migrate(files, "4.2.0")).isEmpty();
    files.put("build.gradle.kts", "plugins { java }\n");
    assertThat(BootMigration.migrate(files, "4.2.0")).isEmpty();
  }

  @Test
  void aGroovyBuildFileIsNotMigrated() {
    Map<String, String> files = new LinkedHashMap<>();
    files.put("build.gradle", "plugins { id 'org.springframework.boot' version '3.5.16' }\n");
    files.put("src/main/java/p/A.java", "import com.fasterxml.jackson.databind.ObjectMapper;\n");
    assertThat(BootMigration.migrate(files, "4.2.0")).isEmpty();
  }
}

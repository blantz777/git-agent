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

import java.util.List;
import net.blantz.gitagent.tools.AppGenerator.Action;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** Tests of {@link PlanText}, moved with its code out of the AppGenerator tests (git-agent#38). */
class PlanTextTest {

  @Test
  @DisplayName("a plan line names a file only with a dot or folder in it, or a known bare name")
  void planPathsLookLikeFiles() {
    assertThat(
            PlanText.parsePlanPaths(
                "1. notes — x\n2. Makefile — y\n3. a.txt\n4. d/e — z\n5. dir/ — f"))
        .containsExactly("Makefile", "a.txt", "d/e");
  }

  // ── Plans ─────────────────────────────────────────────────────────────────

  @Test
  @DisplayName("parsePlanPaths: files only, once each; known bare names count")
  void parsePlanPaths() {
    String plan =
        "1. src/a.ts — x\n"
            + "2. Dockerfile — image\n"
            + "3. src/ — a folder\n"
            + "4. README — no extension\n"
            + "5. src/a.ts — again\n"
            + "6. Makefile — make\n"
            + "7. build.gradle.kts — build\n"
            + "not a plan line\n";
    assertThat(PlanText.parsePlanPaths(plan))
        .containsExactly("src/a.ts", "Dockerfile", "Makefile", "build.gradle.kts");
    assertThat(
            PlanText.parsePlanPaths(
                "1. shop-api/src/a.ts — x\n2. frontend/src/b.ts — y", "shop-api"))
        .containsExactly("src/a.ts");
  }

  @Test
  @DisplayName("generationOrder, Java: entities, repositories, services, controllers, seeder")
  void generationOrderJava() {
    String p = "src/main/java/com/x/";
    assertThat(
            PlanText.generationOrder(
                List.of(
                    p + "XApplication.java",
                    p + "config/Cors.java",
                    p + "controller/DeptController.java",
                    p + "dto/DeptDto.java",
                    p + "entity/Dept.java",
                    p + "exception/Nope.java",
                    p + "misc/Thing.java",
                    p + "repository/DeptRepository.java",
                    p + "seed/Seeder.java",
                    p + "service/DeptService.java",
                    p + "service/DeptServiceImpl.java",
                    "src/main/resources/application.properties",
                    "src/main/kotlin/com/x/model/K.kt",
                    "src/test/java/com/x/DeptTest.java",
                    "build.gradle")))
        .containsExactly(
            "src/main/resources/application.properties",
            "build.gradle",
            p + "dto/DeptDto.java",
            p + "entity/Dept.java",
            "src/main/kotlin/com/x/model/K.kt",
            p + "config/Cors.java",
            p + "exception/Nope.java",
            p + "repository/DeptRepository.java",
            p + "service/DeptService.java",
            p + "service/DeptServiceImpl.java",
            p + "controller/DeptController.java",
            p + "misc/Thing.java",
            p + "seed/Seeder.java",
            p + "XApplication.java",
            "src/test/java/com/x/DeptTest.java");
  }

  @Test
  @DisplayName("generationOrder: used files first, App and entry point late, tests last")
  void generationOrder() {
    assertThat(
            PlanText.generationOrder(
                List.of(
                    "package.json",
                    "src/main.tsx",
                    "src/App.tsx",
                    "src/App.test.tsx",
                    "src/pages/Home.tsx",
                    "src/hooks/useX.ts",
                    "src/components/Btn.tsx",
                    "src/api/client.ts",
                    "src/types/models.ts",
                    "src/index.css",
                    "src/Makefile",
                    "src/main/java/p/A.java",
                    "src/test/java/p/ATest.java",
                    "src/store/s.ts",
                    "src/index.ts")))
        .containsExactly(
            "package.json",
            "src/types/models.ts",
            "src/index.css",
            "src/Makefile",
            "src/api/client.ts",
            "src/hooks/useX.ts",
            "src/store/s.ts",
            "src/components/Btn.tsx",
            "src/pages/Home.tsx",
            "src/main/java/p/A.java",
            "src/App.tsx",
            "src/main.tsx",
            "src/index.ts",
            "src/App.test.tsx",
            "src/test/java/p/ATest.java");
  }

  @Test
  @DisplayName("parseActions: writes, deletes, provided and binary files left out, one per path")
  void parseActions() {
    String plan =
        """
        1. src/A.java — add a method
        2. DELETE src/Old.java — unused
        3. **DELETE** `src/Gone.ts`: remove
        4. gradlew — wrapper
        5. openapi.yaml — contract
        6. public/logo.png — logo
        7. src/A.java — again
        Some prose without a number.
        """;
    assertThat(PlanText.parseActions(plan))
        .containsExactly(
            new Action("src/A.java", false),
            new Action("src/Old.java", true),
            new Action("src/Gone.ts", true));
  }

  @Test
  @DisplayName(
      "parseActions / parsePlanPaths for a repo: repo-name prefix dropped, other parts out")
  void repoPaths() {
    String plan =
        """
        1. hr-api/build.gradle.kts — build
        2. ./hr-api/src/main/java/A.java — class
        3. frontend/src/App.tsx — not this repo
        4. DELETE hr-api/src/Old.java — unused
        5. DELETE web/x.ts — not this repo
        6. src/api/client.ts — nested api folder is fine
        7. hr-api/ — the folder itself
        """;
    assertThat(PlanText.parseActions(plan, "hr-api"))
        .containsExactly(
            new Action("build.gradle.kts", false),
            new Action("src/main/java/A.java", false),
            new Action("src/Old.java", true),
            new Action("src/api/client.ts", false));
    assertThat(PlanText.parsePlanPaths(plan, "hr-api"))
        .contains("build.gradle.kts")
        .doesNotContain("frontend/src/App.tsx");
    assertThat(PlanText.inRepo("frontend/a.ts", null)).isEqualTo("frontend/a.ts");
    assertThat(PlanText.inRepo("hr-api/", "hr-api")).isNull();
  }

  @Test
  @DisplayName("planLine finds the line naming a path, or falls back to the path")
  void planLine() {
    assertThat(PlanText.planLine("1. a.ts — fix it\n2. b.ts — more", "b.ts"))
        .isEqualTo("2. b.ts — more");
    assertThat(PlanText.planLine("1. a.ts", "c.ts")).isEqualTo("c.ts");
  }

  @Test
  @DisplayName("generationOrder handles odd paths")
  void order() {
    assertThat(PlanText.generationOrder(List.of("src//foo.ts", "src/types/a.ts")))
        .containsExactly("src/types/a.ts", "src//foo.ts");
    assertThat(
            PlanText.generationOrder(
                List.of("src/main/java/p/x./FooApplication", "src/main/java/p/seed/S.java")))
        .containsExactly("src/main/java/p/seed/S.java", "src/main/java/p/x./FooApplication");
    assertThat(
            PlanText.generationOrder(
                List.of("src/main/java/p/web/Foo", "src/main/java/p/service/Bar")))
        .containsExactly("src/main/java/p/service/Bar", "src/main/java/p/web/Foo");
  }
}

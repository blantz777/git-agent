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

class CoverageGateTest {

  @Test
  void shortfall_jacocoAndVitest() {
    assertThat(
            CoverageGate.shortfall(
                "> Task :jacocoTestCoverageVerification FAILED\n"
                    + "> Rule violated for bundle shop-api: lines covered ratio is 0.72, but"
                    + " expected minimum is 0.80\n"))
        .isEqualTo(8);
    assertThat(
            CoverageGate.shortfall(
                "ERROR: Coverage for lines (26.48%) does not meet global threshold (60%)\n"))
        .isEqualTo(34);
    // Rounded up: any shortfall counts as at least one point.
    assertThat(
            CoverageGate.shortfall(
                "ERROR: Coverage for lines (59.9%) does not meet global threshold (60%)"))
        .isEqualTo(1);
    // Several metrics: the largest gap counts.
    assertThat(
            CoverageGate.shortfall(
                "ERROR: Coverage for lines (50%) does not meet global threshold (60%)\n"
                    + "ERROR: Coverage for branches (20%) does not meet global threshold (60%)\n"))
        .isEqualTo(40);
    assertThat(CoverageGate.shortfall("BUILD SUCCESSFUL")).isZero();
    assertThat(CoverageGate.shortfall(null)).isZero();
  }

  @Test
  void untested_webFilesNoTestNames() {
    Map<String, String> files = new LinkedHashMap<>();
    files.put("src/pages/RolesPage.tsx", "export function RolesPage() { return <div/>; }\n");
    files.put(
        "src/pages/EmployeesPage.tsx", "export function EmployeesPage() {}\n" + "x\n".repeat(50));
    files.put("src/components/DataTable.tsx", "export function DataTable() {}\n");
    files.put("src/hooks/useAsyncQuery.ts", "export function useAsyncQuery() {}\n");
    files.put("src/types/models.ts", "export interface Role { id: number }\n");
    files.put("src/api/types.ts", "export type Id = number;\nexport interface A { b: string }\n");
    files.put("src/main.tsx", "createRoot(x).render(<App />);\n");
    files.put("src/vite-env.d.ts", "/// <reference types=\"vite/client\" />\n");
    files.put("src/setupTests.ts", "import '@testing-library/jest-dom/vitest';\n");
    files.put("src/App.module.css", ".a {}\n");
    files.put(
        "src/__tests__/components/DataTable.test.tsx",
        "import { DataTable } from '@/components/DataTable';\n");
    files.put("package.json", "{}");

    assertThat(CoverageGate.untested(files))
        .containsExactly(
            "src/pages/EmployeesPage.tsx", "src/pages/RolesPage.tsx", "src/hooks/useAsyncQuery.ts");
  }

  @Test
  void untested_backendClassesWithCode() {
    Map<String, String> files = new LinkedHashMap<>();
    String main = "src/main/java/com/example/shop/";
    files.put(main + "Application.java", "public class Application { main() }\n");
    files.put(main + "service/RoleService.java", "public interface RoleService { Role get(); }\n");
    files.put(main + "service/RoleServiceImpl.java", "public class RoleServiceImpl {}\n");
    files.put(main + "controller/RoleController.java", "public class RoleController {}\n");
    files.put(main + "model/Role.java", "@Entity public class Role {}\n");
    files.put(main + "dto/RoleRequest.java", "public record RoleRequest(String t) {}\n");
    files.put(main + "repository/RoleRepository.java", "public interface RoleRepository {}\n");
    files.put(main + "config/CorsConfig.java", "public class CorsConfig {}\n");
    files.put(
        main + "exception/GlobalExceptionHandler.java", "public class GlobalExceptionHandler {}\n");
    files.put(
        "src/test/java/com/example/shop/service/RoleServiceImplTest.java",
        "@InjectMocks RoleServiceImpl service;\n");
    files.put("src/main/resources/data.sql", "insert into role values (1);\n");

    assertThat(CoverageGate.untested(files))
        .containsExactly(
            main + "exception/GlobalExceptionHandler.java",
            main + "controller/RoleController.java");
  }

  @Test
  void testPath_followsTheAppsLayout() {
    Map<String, String> mirrored = new LinkedHashMap<>();
    mirrored.put("src/__tests__/components/DataTable.test.tsx", "");
    assertThat(CoverageGate.testPath("src/pages/RolesPage.tsx", mirrored))
        .isEqualTo("src/__tests__/pages/RolesPage.test.tsx");
    assertThat(CoverageGate.testPath("src/hooks/useAsyncQuery.ts", mirrored))
        .isEqualTo("src/__tests__/hooks/useAsyncQuery.test.ts");
    Map<String, String> beside = new LinkedHashMap<>();
    beside.put("src/components/DataTable.test.tsx", "");
    assertThat(CoverageGate.testPath("src/pages/RolesPage.tsx", beside))
        .isEqualTo("src/pages/RolesPage.test.tsx");
    assertThat(
            CoverageGate.testPath(
                "src/main/java/com/example/shop/controller/RoleController.java", beside))
        .isEqualTo("src/test/java/com/example/shop/controller/RoleControllerTest.java");
  }

  @Test
  void repairLines_oneNewTestPerUntestedFile_capped() {
    Map<String, String> files = new LinkedHashMap<>();
    for (int i = 0; i < CoverageGate.MAX_NEW_TESTS + 2; i++) {
      files.put("src/pages/P" + i + ".tsx", "export function P" + i + "() {}\n");
    }
    String lines = CoverageGate.repairLines(files);
    assertThat(lines.lines().filter(l -> !l.isBlank()).count())
        .isEqualTo(CoverageGate.MAX_NEW_TESTS);
    assertThat(lines)
        .contains(
            "1. src/pages/P0.test.tsx — write the test for src/pages/P0.tsx, which no test"
                + " covers (the build's coverage minimum is not met)");
    assertThat(CoverageGate.repairLines(Map.of())).isEmpty();
  }

  @Test
  void underCovered_jacocoLines_extendTheirTests() {
    // Run 38: every class had a test, coverage was 70% of 80%, and the round found nothing to do.
    String svc = "src/main/java/p/service/AthleteService.java";
    String ctl = "src/main/java/p/controller/AthleteController.java";
    String done = "src/main/java/p/service/DoneService.java";
    Map<String, String> files = new LinkedHashMap<>();
    files.put(svc, "class AthleteService {}");
    files.put(ctl, "class AthleteController {}");
    files.put(done, "class DoneService {}");
    files.put("src/test/java/p/service/AthleteServiceTest.java", "AthleteService");
    files.put("src/test/java/p/controller/AthleteControllerTest.java", "AthleteController");
    files.put("src/test/java/p/service/DoneServiceTest.java", "DoneService");
    String output =
        """
        COVERAGE src/main/java/p/controller/AthleteController.java missed 4 of 30 lines
        COVERAGE src/main/java/p/service/AthleteService.java missed 12 of 40 lines
        COVERAGE src/main/java/p/Unknown.java missed 9 of 9 lines
        Rule violated for bundle a: lines covered ratio is 0.7, but expected minimum is 0.8
        """;
    assertThat(CoverageGate.untested(files)).isEmpty();
    assertThat(CoverageGate.underCovered(output, files)).containsExactly(svc, ctl);
    assertThat(CoverageGate.newTests(files, output))
        .containsExactly(
            Map.entry("src/test/java/p/service/AthleteServiceTest.java", svc),
            Map.entry("src/test/java/p/controller/AthleteControllerTest.java", ctl));
    assertThat(CoverageGate.repairLines(files, output))
        .contains(
            "1. src/test/java/p/service/AthleteServiceTest.java — add tests for the lines of "
                + svc
                + " that no test runs yet (missed 12 of 40 lines); keep the tests it has");
  }

  @Test
  void underCovered_edges() {
    String svc = "src/main/java/p/service/A.java";
    String other = "src/main/java/p/service/B.java";
    String page = "src/pages/P.tsx";
    Map<String, String> files = new LinkedHashMap<>();
    files.put(svc, "class A {}");
    files.put(other, "class B {}");
    files.put(page, "export const P = 1;\n");
    // A's test sits in another package; B has none; P's test is under __tests__ with its own name.
    files.put("src/test/java/p/web/ATest.java", "A");
    files.put("src/__tests__/P.test.tsx", "P");
    String output =
        """
        COVERAGE src/main/java/p/service/A.java missed 3 of 9 lines
        COVERAGE src/main/java/p/service/B.java missed 9 of 9 lines
          P.tsx | 100.00 | 100.00 | 100.00 | 100.00 |
        """;
    assertThat(CoverageGate.underCovered(null, files)).isEmpty();
    // B is untested (a new test, not an extension); P's row is fully covered.
    assertThat(CoverageGate.underCovered(output, files)).containsExactly(svc);
    assertThat(CoverageGate.newTests(files, output))
        .containsExactly(
            Map.entry("src/test/java/p/service/BTest.java", other),
            Map.entry("src/test/java/p/web/ATest.java", svc));
    // An existing test with nothing about its file in the output (an older build's plan).
    files.remove(other);
    assertThat(CoverageGate.repairLines(files, null)).isEmpty();
  }

  @Test
  void underCovered_vitestTable_untestedFirst() {
    String a = "src/pages/AthletesPage.tsx";
    String b = "src/hooks/useAthletes.ts";
    String c = "src/api/client.ts";
    Map<String, String> files = new LinkedHashMap<>();
    files.put(a, "export function AthletesPage() {}\n".repeat(50));
    files.put(b, "export const useAthletes = () => 1;\n".repeat(10));
    files.put(c, "export const client = 1;\n");
    files.put("src/pages/AthletesPage.test.tsx", "AthletesPage");
    files.put("src/hooks/useAthletes.test.ts", "useAthletes");
    String output =
        """
        % Coverage report from v8
        -------------------|---------|----------|---------|---------|-------------------
        File               | % Stmts | % Branch | % Funcs | % Lines | Uncovered Line #s
        -------------------|---------|----------|---------|---------|-------------------
        All files          |   61.20 |    50.00 |   55.00 |   61.20 |
         src/hooks         |   90.00 |    80.00 |  100.00 |   90.00 |
          useAthletes.ts   |   90.00 |    80.00 |  100.00 |   90.00 | 7
         src/pages         |   40.00 |    30.00 |   50.00 |   40.00 |
          AthletesPage.tsx |   40.00 |    30.00 |   50.00 |   40.00 | 12-40
          Fine.tsx         |  100.00 |   100.00 |  100.00 |  100.00 |
        ERROR: Coverage for lines (61.2%) does not meet global threshold (80%)
        """;
    // Worst first by lines missed: 60% of AthletesPage's 50 lines before 10% of useAthletes' 10.
    assertThat(CoverageGate.underCovered(output, files)).containsExactly(a, b);
    // The untested file comes first, then the poorly covered ones' existing tests.
    assertThat(CoverageGate.newTests(files, output).keySet())
        .containsExactly(
            "src/api/client.test.ts",
            "src/pages/AthletesPage.test.tsx",
            "src/hooks/useAthletes.test.ts");
    assertThat(CoverageGate.repairLines(files, output)).contains("(40% of its lines run)");
  }

  @Test
  void failing_newTestsNamedOnFailureLines() {
    String out =
        " FAIL  src/__tests__/pages/TeamPage.test.tsx > TeamPage > renders\n"
            + " ✓ src/__tests__/pages/RolesPage.test.tsx (3 tests)\n"
            + "test/java/com/example/shop/controller/RoleControllerTest.java"
            + " RoleControllerTest.get(): java.lang.AssertionError: Status expected:<200>\n"
            + "ServiceTest passed\n";
    assertThat(
            CoverageGate.failing(
                out,
                java.util.List.of(
                    "src/__tests__/pages/TeamPage.test.tsx",
                    "src/__tests__/pages/RolesPage.test.tsx",
                    "src/test/java/com/example/shop/controller/RoleControllerTest.java",
                    "src/test/java/com/example/shop/service/ServiceTest.java")))
        .containsExactly(
            "src/__tests__/pages/TeamPage.test.tsx",
            "src/test/java/com/example/shop/controller/RoleControllerTest.java");
    assertThat(CoverageGate.failing(null, java.util.List.of("src/a.test.ts"))).isEmpty();
  }

  @Test
  void untested_onlyAppCodeWorthTesting() {
    Map<String, String> files = new LinkedHashMap<>();
    files.put("src/a.test.ts", "const x = 1;\n");
    files.put("src/__tests__/Null.test.tsx", null);
    files.put("src/Null.tsx", null);
    files.put("src/main/java/p/README.md", "class Foo is described here\n");
    files.put("lib/Foo.java", "class Foo {}\n");
    files.put("scripts/build.ts", "const a = 1;\n");
    files.put("src/types.d.ts", "declare const x: number;\n");
    files.put("src/main.tsx", "const root = createRoot(x);\n");
    files.put("src/.hidden.ts", "const h = 1;\n");
    files.put("src/test/resources/Makefile", "all:\n");
    assertThat(CoverageGate.untested(files)).containsExactly("src/.hidden.ts");
  }

  @Test
  void testPath_outsideSrcStaysBeside() {
    Map<String, String> mirrored = new LinkedHashMap<>();
    mirrored.put("src/__tests__/A.test.tsx", "");
    assertThat(CoverageGate.testPath("app/Foo.tsx", mirrored)).isEqualTo("app/Foo.test.tsx");
  }

  @Test
  void newTests_findExistingTestsByName() {
    Map<String, String> files = new LinkedHashMap<>();
    files.put("src/pages/P.tsx", "export const P = 1;\n");
    files.put("src/tests/P.test.tsx", "it('renders', () => {});\n");
    files.put("src/pages/Q.tsx", "export const Q = 1;\n");
    files.put("src/test/resources/Makefile", "all:\n");
    assertThat(CoverageGate.newTests(files))
        .containsExactly(
            Map.entry("src/tests/P.test.tsx", "src/pages/P.tsx"),
            Map.entry("src/pages/Q.test.tsx", "src/pages/Q.tsx"));
    assertThat(CoverageGate.repairLines(files, null))
        .isEqualTo(
            "\n1. src/tests/P.test.tsx — add tests for the lines of src/pages/P.tsx that no test"
                + " runs yet (some lines no test runs); keep the tests it has"
                + "\n2. src/pages/Q.test.tsx — write the test for src/pages/Q.tsx, which no test"
                + " covers (the build's coverage minimum is not met)");
  }

  @Test
  void newTests_theUsualTestBeforeANamesake() {
    String svc = "src/main/java/p/service/A.java";
    Map<String, String> files = new LinkedHashMap<>();
    files.put(svc, "class A {}");
    files.put("src/test/java/a/ATest.java", "A");
    files.put("src/test/java/p/service/ATest.java", "A");
    String output = "COVERAGE src/main/java/p/service/A.java missed 3 of 9 lines\n";
    assertThat(CoverageGate.newTests(files, output))
        .containsExactly(Map.entry("src/test/java/p/service/ATest.java", svc));
  }

  @Test
  void underCovered_byLinesMissedOfTestableKnownFiles() {
    String a = "src/pages/A.tsx";
    String b = "src/pages/B.tsx";
    Map<String, String> files = new LinkedHashMap<>();
    files.put(a, "export const A = 1;\n".repeat(50));
    files.put(b, "export const B = 1;\n".repeat(10));
    files.put("src/pages/A.test.tsx", "A");
    files.put("src/pages/B.test.tsx", "B");
    files.put("src/main/java/p/model/Role.java", "class Role {}");
    files.put("src/test/java/p/model/RoleTest.java", "Role");
    String output =
        """
          A.tsx |   60.00 |   60.00 |   60.00 |   60.00 | 1-20
          B.tsx |   70.00 |   70.00 |   70.00 |   70.00 | 1-3
          Gone.tsx |   10.00 |   10.00 |   10.00 |   10.00 | 1-3
        COVERAGE src/main/java/p/model/Role.java missed 5 of 5 lines
        """;
    // 40% of A's 50 lines before 30% of B's 10.
    assertThat(CoverageGate.underCovered(output, files)).containsExactly(a, b);
    assertThat(CoverageGate.repairLines(files, output))
        .isEqualTo(
            "\n1. src/pages/A.test.tsx — add tests for the lines of src/pages/A.tsx that no test"
                + " runs yet (60% of its lines run); keep the tests it has"
                + "\n2. src/pages/B.test.tsx — add tests for the lines of src/pages/B.tsx that no"
                + " test runs yet (70% of its lines run); keep the tests it has");
  }

  @Test
  void failing_javaByClassNameScriptsByFileName() {
    assertThat(
            CoverageGate.failing(
                "FooTest > get() FAILED\n", java.util.List.of("src/test/java/p/FooTest.java")))
        .containsExactly("src/test/java/p/FooTest.java");
    assertThat(
            CoverageGate.failing(
                " FAIL  src/Foo.spec.tsx > x\n", java.util.List.of("src/Foo.test.tsx")))
        .isEmpty();
  }
}

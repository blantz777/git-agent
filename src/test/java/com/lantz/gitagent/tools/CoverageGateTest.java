package com.lantz.gitagent.tools;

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
}

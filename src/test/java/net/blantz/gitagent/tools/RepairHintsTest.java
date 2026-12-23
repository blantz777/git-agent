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

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.blantz.gitagent.tools.AppGenerator.Action;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Tests of {@link RepairHints}, moved with its code out of the AppGenerator tests (git-agent#38).
 */
class RepairHintsTest {

  @Test
  @DisplayName("focus: exactly MAX_REPAIR_FILES actions are kept in plan order")
  void focusAtTheLimit() {
    List<Action> actions = new ArrayList<>();
    Map<String, String> present = new LinkedHashMap<>();
    for (int i = 0; i < RepairHints.MAX_REPAIR_FILES; i++) {
      actions.add(new Action("src/f" + i + ".ts", false));
      present.put("src/f" + i + ".ts", "x");
    }
    String output = "src/f9.ts(1,1): error TS1: x";
    assertThat(RepairHints.focus(actions, output, present)).isEqualTo(actions);
    actions.add(new Action("src/f10.ts", false));
    present.put("src/f10.ts", "x");
    assertThat(RepairHints.focus(actions, output, present).get(0).path()).isEqualTo("src/f9.ts");
  }

  @Test
  @DisplayName("codeUnderTest: a file that fits exactly is included")
  void codeUnderTestBoundary() {
    String path = "src/main/java/p/Foo.java";
    String overhead =
        AppGenerator.FILE_MARKER + path + " ===\n" + "\n" + AppGenerator.END_MARKER + "\n\n";
    String body = "x".repeat(RepairHints.CODE_UNDER_TEST_CHARS - overhead.length());
    Map<String, String> fs = new LinkedHashMap<>();
    fs.put("src/test/java/p/FooTest.java", "class FooTest { Foo foo; }");
    fs.put(path, body);
    assertThat(RepairHints.codeUnderTest("src/test/java/p/FooTest.java", fs))
        .hasSize(RepairHints.CODE_UNDER_TEST_CHARS)
        .startsWith(AppGenerator.FILE_MARKER + path);
    fs.put(path, body + "x");
    assertThat(RepairHints.codeUnderTest("src/test/java/p/FooTest.java", fs))
        .startsWith("(no app file found by name");
    // Test files aren't code under test.
    fs.put(path, "class Foo {}");
    fs.put("src/test/java/p/FooHelperTest.java", "class FooHelperTest {}");
    assertThat(
            RepairHints.codeUnderTest(
                "src/test/java/p/FooTest.java",
                Map.of(
                    "src/test/java/p/FooTest.java",
                    "FooHelperTest",
                    "src/test/java/p/FooHelperTest.java",
                    "x")))
        .startsWith("(no app file found by name");
  }

  @Test
  @DisplayName("testTask: the subject's own code seeds it; tests and empty files don't")
  void testTaskSeed() {
    Map<String, String> fs = new LinkedHashMap<>();
    fs.put("src/main/java/p/FooHelper.java", null);
    fs.put("src/main/java/p/null.java", "class Nothing {}");
    fs.put("src/test/java/p/FooOtherTest.java", "Bar");
    fs.put("src/main/java/p/Bar.java", "class Bar {}");
    String task = RepairHints.testTask("src/test/java/p/FooTest.java", fs);
    assertThat(task)
        .doesNotContain("class Nothing {}")
        .doesNotContain("class Bar {}")
        .contains("src/test/java/p/FooTest.java");
  }

  @Test
  void returnTypeLines() {
    Map<String, String> files = new LinkedHashMap<>();
    files.put(
        "src/pages/P.tsx",
        "import { getByDept, other } from '@/services/dept';\n"
            + "const a = 1;\n"
            + "  const list = await getByDept(id);\n"
            + "  setEmployees(list);\n"
            + "  const x = other();\n"
            + "  setX(x);\n"
            + "  const y = local();\n"
            + "  setY(y);\n");
    files.put(
        "src/services/dept.ts",
        "export async function getByDept(\n  id: number,\n): Promise<Dept[]> {\n  return [];\n}\n"
            + "export const other = (): Other => ({});\n");
    String out =
        "src/pages/P.tsx(4,16): error TS2345: Argument of type 'Dept[]' is not assignable to"
            + " parameter of type 'SetStateAction<Emp[]>'.\n"
            + "src/pages/P.tsx(6,8): error TS2322: Type 'Other' is not assignable to type 'X'.\n"
            + "src/pages/P.tsx(8,8): error TS2322: Type 'Y' is not assignable to type 'Z'.\n"
            + "src/pages/P.tsx(99,1): error TS2322: Type 'Y' is not assignable to type 'Z'.\n"
            + "src/pages/Gone.tsx(1,1): error TS2322: Type 'Y' is not assignable to type 'Z'.\n";
    assertThat(RepairHints.returnTypeLines(out, files))
        .isEqualTo(
            "\n980. src/services/dept.ts — getByDept is declared to return Dept[], but"
                + " src/pages/P.tsx line 4 needs Emp[]: if its name or URL means Emp[], fix its"
                + " return type here");
    assertThat(RepairHints.returnTypeLines(null, files)).isEmpty();
    assertThat(RepairHints.returnTypeLines("nothing", files)).isEmpty();
  }

  @Test
  void returnTypeLinesForVoidHookFunctions() {
    Map<String, String> files = new LinkedHashMap<>();
    files.put(
        "src/pages/Edit.tsx",
        "import { useRecords } from '../hooks/useRecords';\n"
            + "const { records, fetchRecord } = useRecords();\n"
            + "  const record = await fetchRecord(id);\n"
            + "  setRecord(record);\n"
            + "  const other = await notAHook(id);\n"
            + "  setOther(other);\n");
    files.put(
        "src/hooks/useRecords.ts",
        "export function useRecords() {\n  const fetchRecord = async (id: number) => {};\n}\n");
    String out =
        "src/pages/Edit.tsx(4,13): error TS2345: Argument of type 'void' is not assignable to"
            + " parameter of type 'SetStateAction<Rec | null>'.\n"
            + "src/pages/Edit.tsx(6,12): error TS2345: Argument of type 'void' is not assignable to"
            + " parameter of type 'SetStateAction<Other>'.\n";
    assertThat(RepairHints.returnTypeLines(out, files))
        .isEqualTo(
            "\n980. src/hooks/useRecords.ts — fetchRecord returns nothing (void), but"
                + " src/pages/Edit.tsx line 4 uses its result as Rec | null: make fetchRecord"
                + " also return the value it loads (keep setting its state)");
    assertThat(RepairHints.hookFile("src/pages/Edit.tsx", "const x = 1;", "f", files)).isNull();
  }

  @Test
  void declaresReturn() {
    assertThat(RepairHints.declaresReturn(null, "f", "A")).isFalse();
    assertThat(RepairHints.declaresReturn("function f(): A {", "f", "A")).isTrue();
    assertThat(RepairHints.declaresReturn("function f<T>(x: T): Promise<A> {", "f", "A")).isTrue();
    assertThat(RepairHints.declaresReturn("const f = async (): Promise<A[]> =>", "f", "A[]"))
        .isTrue();
    assertThat(RepairHints.declaresReturn("function f(): B {", "f", "A")).isFalse();
    assertThat(RepairHints.declaresReturn("function f() {", "f", "A")).isFalse();
    assertThat(RepairHints.declaresReturn("function g(): A {", "f", "A")).isFalse();
  }

  @Test
  @DisplayName("childrenPropLines: the component's file, through the renderer's import")
  void childrenPropLines() {
    Map<String, String> files = new LinkedHashMap<>();
    files.put(
        "src/App.tsx",
        "import { MainLayout } from '@/components/layout/MainLayout';\n"
            + "import Side from './Side';\n"
            + "import { Ext } from 'ext';\n"
            + "export function App() {\n"
            + "  return (\n"
            + "    <MainLayout>\n"
            + "      <Side><Ext>x</Ext><Nope>y</Nope></Side>\n"
            + "    </MainLayout>\n"
            + "  );\n"
            + "}\n");
    files.put("src/components/layout/MainLayout.tsx", "export function MainLayout() {}\n");
    files.put("src/Side/index.tsx", "export default function Side() {}\n");
    String err =
        "): error TS2559: Type '{ children: Element; }' has no properties in common with type"
            + " 'IntrinsicAttributes'.\n";
    String out =
        "src/App.tsx(6,5"
            + err
            + "src/App.tsx(7,7"
            + err
            + "src/App.tsx(7,13"
            + err
            + "src/App.tsx(7,28"
            + err
            + "src/App.tsx(7,1"
            + err
            + "src/App.tsx(70,1"
            + err
            + "src/App.tsx(1,500"
            + err
            + "src/Gone.tsx(1,1"
            + err;
    assertThat(RepairHints.childrenPropLines(out, files))
        .isEqualTo(
            "\n990. src/components/layout/MainLayout.tsx — MainLayout (rendered with children in"
                + " src/App.tsx): add a children: React.ReactNode prop and render {children} in it"
                + "\n991. src/Side/index.tsx — Side (rendered with children in src/App.tsx): add a"
                + " children: React.ReactNode prop and render {children} in it");
    assertThat(RepairHints.childrenPropLines(null, files)).isEmpty();
  }

  @Test
  @DisplayName("errorFiles: files on error lines only, not warnings or Error-named files")
  void errorFiles() {
    Map<String, String> files = new LinkedHashMap<>();
    files.put("src/components/ErrorAlert.tsx", "x");
    files.put("src/__tests__/a.test.ts", "x");
    files.put("src/test/java/p/FooTest.java", "x");
    files.put("package.json", "x");
    String out =
        "src/components/ErrorAlert.tsx(1,1): warning: unused\n"
            + "src/__tests__/a.test.ts(35,41): error TS2345: bad\n"
            + "/abs/src/test/java/p/FooTest.java:30: warning: [removal]\n"
            + "package.json error\n";
    assertThat(RepairHints.errorFiles(out, files)).containsExactly("src/__tests__/a.test.ts");
    assertThat(RepairHints.errorFiles("/abs/src/test/java/p/FooTest.java:3: error: x", files))
        .containsExactly("src/test/java/p/FooTest.java");
    assertThat(RepairHints.errorFiles(null, files)).isEmpty();
    // Run 37: vitest names failing test files without the word "error", so each round fixed
    // only the one or two whose messages happened to say it, of six failing.
    files.put("src/pages/A.test.tsx", "x");
    files.put("src/pages/B.test.tsx", "x");
    files.put("src/pages/C.test.tsx", "x");
    String vitest =
        " ❯ src/pages/A.test.tsx (6 tests | 2 failed) 1200ms\n"
            + " FAIL  src/pages/B.test.tsx > B > saves\n"
            + " ✓ src/pages/C.test.tsx (4 tests) 300ms\n";
    assertThat(RepairHints.errorFiles(vitest, files))
        .containsExactly("src/pages/A.test.tsx", "src/pages/B.test.tsx");
    // Run 41: Gradle's failed tests say AssertionError, never "error" as a word, so a round
    // with only failing tests asked the planner, which rewrote five templated files.
    files.put("src/test/java/p/BarTest.java", "x");
    String gradle =
        "FAILED src/test/java/p/FooTest.java FooTest.a(): java.lang.AssertionError: JSON path\n"
            + "COVERAGE src/main/java/p/Foo.java missed 3 of 53 lines\n"
            + "FAILED src/test/java/p/BarTest.java BarTest.b(): java.lang.IllegalStateException:"
            + " Failed to load ApplicationContext\n";
    assertThat(RepairHints.errorFiles(gradle, files))
        .containsExactly("src/test/java/p/FooTest.java");
  }

  @Test
  @DisplayName("names: folder paths anywhere; top-level files only as a compiler location")
  void names() {
    assertThat(RepairHints.names("x src/a.ts y", "src/a.ts")).isTrue();
    assertThat(RepairHints.names("tsconfig.json(25,18): error TS6053", "tsconfig.json")).isTrue();
    assertThat(RepairHints.names("/abs/build.gradle.kts:12: error", "build.gradle.kts")).isTrue();
    assertThat(RepairHints.names("npm warn package.json something", "package.json")).isFalse();
    assertThat(RepairHints.names("see mytsconfig.json(1,1)", "tsconfig.json")).isFalse();
    Map<String, String> files = new LinkedHashMap<>(Map.of("tsconfig.json", "{}"));
    assertThat(RepairHints.errorFiles("tsconfig.json(25,18): error TS6053: x", files))
        .containsExactly("tsconfig.json");
    assertThat(RepairHints.namedFileLines("tsconfig.json(25,18): error TS6053: x", files))
        .contains("tsconfig.json — fix the errors");
  }

  @Test
  @DisplayName("isTestFile")
  void isTestFile() {
    assertThat(RepairHints.isTestFile("src/test/java/p/FooTest.java")).isTrue();
    assertThat(RepairHints.isTestFile("app/src/test/A.java")).isTrue();
    assertThat(RepairHints.isTestFile("__tests__/a.ts")).isTrue();
    assertThat(RepairHints.isTestFile("src/__tests__/a.ts")).isTrue();
    assertThat(RepairHints.isTestFile("src/a.test.tsx")).isTrue();
    assertThat(RepairHints.isTestFile("src/a.spec.ts")).isTrue();
    assertThat(RepairHints.isTestFile("src/main/java/p/Foo.java")).isFalse();
    assertThat(RepairHints.isTestFile("src/types/models.ts")).isFalse();
  }

  @Test
  @DisplayName("testTask: a new test sees its subject and what the subject uses")
  void testTask() {
    Map<String, String> files = new LinkedHashMap<>();
    files.put(
        "src/main/java/p/service/DepartmentServiceImpl.java",
        "class DepartmentServiceImpl { DepartmentRepository repo; DepartmentDto find(Long id) {} }");
    files.put("src/main/java/p/service/DepartmentService.java", "interface DepartmentService {}");
    files.put(
        "src/main/java/p/repo/DepartmentRepository.java", "interface DepartmentRepository {}");
    files.put("src/main/java/p/dto/DepartmentDto.java", "record DepartmentDto(Long id) {}");
    files.put("src/main/java/p/dto/RoleDto.java", "record RoleDto(Long id) {}");
    String task = RepairHints.testTask("src/test/java/p/service/DepartmentServiceTest.java", files);
    assertThat(task)
        .contains("=== FILE: src/main/java/p/service/DepartmentServiceImpl.java ===")
        .contains("DepartmentRepository.java")
        .contains("DepartmentDto.java")
        .doesNotContain("RoleDto")
        .contains("exactly as they are declared")
        .contains("at most 6 tests, each running a different branch")
        .endsWith(
            "Now write the complete content of: src/test/java/p/service/DepartmentServiceTest.java");
    assertThat(RepairHints.testSubject("src/pages/__tests__/ListPage.test.tsx"))
        .isEqualTo("ListPage");
    assertThat(RepairHints.testSubject("src/a/FooTests.java")).isEqualTo("Foo");
    assertThat(RepairHints.testSubject("src/a/bar.spec.ts")).isEqualTo("bar");
    assertThat(RepairHints.testTask("src/x.test.ts", files)).contains("(no app file found");
  }

  @Test
  @DisplayName("layerName: the generation layers' names")
  void layerNames() {
    assertThat(RepairHints.layerName("src/types/models.ts")).isEqualTo("types");
    assertThat(RepairHints.layerName("src/main/java/p/service/A.java"))
        .isEqualTo("services and hooks");
    assertThat(RepairHints.layerName("src/test/java/p/ATest.java")).isEqualTo("tests");
    assertThat(RepairHints.layerName("src/pages/A.tsx")).isEqualTo("pages and other code");
  }

  @Test
  @DisplayName("focus: at most MAX_REPAIR_FILES, new and named files first")
  void focus() {
    List<Action> few = List.of(new Action("a", false));
    assertThat(RepairHints.focus(few, "", Map.of())).isSameAs(few);
    Map<String, String> files = new java.util.HashMap<>();
    List<Action> many = new java.util.ArrayList<>();
    for (int i = 0; i < 14; i++) {
      files.put("src/F" + i + ".java", "x");
      many.add(new Action("src/F" + i + ".java", false));
    }
    many.add(new Action("new.java", false));
    List<Action> kept = RepairHints.focus(many, "error in src/F12.java and src/F13.java", files);
    assertThat(kept).hasSize(RepairHints.MAX_REPAIR_FILES);
    assertThat(kept.subList(0, 3))
        .extracting(Action::path)
        .containsExactly("src/F12.java", "src/F13.java", "new.java");
    assertThat(RepairHints.focus(many, null, files)).hasSize(RepairHints.MAX_REPAIR_FILES);
  }

  @Test
  @DisplayName("withoutTemplated: git-agent's own files are left alone unless they fail")
  void withoutTemplated() {
    List<Action> actions =
        List.of(
            new Action("src/main/java/p/service/TaskService.java", false),
            new Action("src/main/java/p/service/TaskRules.java", false),
            new Action("src/main/java/p/Application.java", true),
            new Action("src/main/java/p/config/DataSeeder.java", false),
            new Action("src/main/java/p/service/ProgressService.java", false));
    Set<String> templated =
        Set.of(
            "src/main/java/p/service/TaskService.java",
            "src/main/java/p/Application.java",
            "src/main/java/p/config/DataSeeder.java");
    assertThat(
            RepairHints.withoutTemplated(
                actions, templated, Set.of("src/main/java/p/config/DataSeeder.java")))
        .extracting(Action::path)
        .containsExactly(
            "src/main/java/p/service/TaskRules.java",
            "src/main/java/p/config/DataSeeder.java",
            "src/main/java/p/service/ProgressService.java");
    assertThat(RepairHints.withoutTemplated(actions, Set.of(), Set.of())).isSameAs(actions);
  }

  @Test
  void codeFrameLinesNameTheMainFilesFailedTestsStopIn() {
    String service = "src/main/java/p/service/TailorService.java";
    Map<String, String> files = Map.of(service, "class TailorService {}", "README.md", "");
    String output =
        "FAILED src/test/java/p/service/TailorServiceTest.java TailorServiceTest.ok(): x (at"
            + " p.service.TailorService.tailor(TailorService.java:144))\n"
            + "FAILED … (at p.service.TailorService$Inner.run(TailorService.java:150))\n"
            + "FAILED … (at p.service.TailorServiceTest.ok(TailorServiceTest.java:20))\n"
            + "FAILED … (at p.web.Gone.run(Gone.java:3))\n"
            + "FAILED … (at p.service.TailorService.run(Lambda.java:9))";
    assertThat(RepairHints.codeFrameLines(output, files, 2))
        .isEqualTo(
            "\n3. "
                + service
                + " — the failing tests stop in this code (TailorService.java:144); if what they"
                + " expect is what the app should do, fix this code, else leave it as it is");
    assertThat(RepairHints.codeFrameLines("no frames", files, 0)).isEmpty();
    assertThat(RepairHints.stubbingHint("Strict stubbing argument mismatch. Please check"))
        .contains("any(Object.class)");
    assertThat(RepairHints.stubbingHint("AssertionFailedError")).isEmpty();
    assertThat(
            RepairHints.stubbingHint(
                "Invariant Violation: TurboModuleRegistry.getEnforcing(...): 'DevMenu'"))
        .contains("jest.spyOn(Share, 'share')");
    assertThat(RepairHints.stubbingHint("mockShare.mockResolvedValue is not a function"))
        .contains("Never jest.mock('react-native'");
  }
}

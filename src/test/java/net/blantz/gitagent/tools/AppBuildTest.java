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

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import net.blantz.gitagent.GitFixture;
import net.blantz.gitagent.config.GitAgentProperties;
import net.blantz.gitagent.git.GitRunner;
import net.blantz.gitagent.tools.AppGenerator.BuildOutcome;
import net.blantz.gitagent.tools.AppGenerator.Spec;
import net.blantz.gitagent.tools.CreateAppTool.AppType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests of {@link AppBuild}'s build and repair rounds, moved with the code (git-agent#38). */
@DisplayName("AppBuild")
class AppBuildTest {

  @TempDir Path tmp;
  GitAgentProperties props;
  GitRunner git;
  final List<String> plannerPrompts = new CopyOnWriteArrayList<>();
  final List<String> coderPrompts = new CopyOnWriteArrayList<>();

  @BeforeEach
  void setUp() {
    props = new GitAgentProperties();
    props.setWorkspace(tmp.resolve("ws").toString());
    props.getCreateApp().setExtraPath("");
    git = new GitRunner(props);
  }

  private AppGenerator generator(Function<String, String> planner, Function<String, String> coder) {
    return new AppGenerator(
        git,
        props,
        new BuildVerifier(props),
        GitFixture.model(
            p -> {
              plannerPrompts.add(p);
              return planner.apply(p);
            }),
        GitFixture.model(
            p -> {
              coderPrompts.add(p);
              return coder.apply(p);
            }));
  }

  private static Spec spec(AppType type, String contract) {
    return new Spec("A shop", "shop-api", type, 8180, contract, "com.example.shop");
  }

  File repo;
  Map<String, String> files;

  @BeforeEach
  void repo() throws Exception {
    repo = tmp.resolve("app").toFile();
    assertThat(repo.mkdirs()).isTrue();
    Files.writeString(repo.toPath().resolve("bad.txt"), "bad");
    files = new LinkedHashMap<>(Map.of("bad.txt", "bad"));
  }

  @Test
  @DisplayName("disabled → skipped")
  void disabled() {
    props.getCreateApp().setBuildEnabled(false);
    BuildOutcome out =
        generator(p -> "", p -> "").buildAndRepair(spec(AppType.BACKEND, ""), "", repo, files);
    assertThat(out.result().status()).isEqualTo(BuildVerifier.Status.SKIPPED);
    assertThat(out.report()).startsWith("**Build check:** skipped");
  }

  @Test
  @DisplayName("Java files the build reformatted (Spotless) are read back")
  void readsBackReformattedJava() throws Exception {
    Files.createDirectories(repo.toPath().resolve("src/main/java"));
    Files.writeString(repo.toPath().resolve("src/main/java/A.java"), "class A {}");
    Files.writeString(repo.toPath().resolve("b.txt"), "b");
    files.put("src/main/java/A.java", "class A {}");
    files.put("b.txt", "b");
    files.put("src/main/java/Gone.java", "class Gone {}");
    props
        .getCreateApp()
        .setBackendBuildCommand(
            "printf 'class A {\\n}\\n' > src/main/java/A.java && printf c > b.txt");
    generator(p -> "", p -> "").buildAndRepair(spec(AppType.BACKEND, ""), "", repo, files);
    // The model's next round sees the lines the build's errors count.
    assertThat(files.get("src/main/java/A.java")).isEqualTo("class A {\n}\n");
    assertThat(files.get("b.txt")).isEqualTo("b");
    assertThat(files.get("src/main/java/Gone.java")).isEqualTo("class Gone {}");
  }

  @Test
  @DisplayName("passes first time → no repair")
  void passes() {
    props.getCreateApp().setBackendBuildCommand("true");
    BuildOutcome out =
        generator(p -> "", p -> "").buildAndRepair(spec(AppType.BACKEND, ""), "", repo, files);
    assertThat(out.result().status()).isEqualTo(BuildVerifier.Status.PASSED);
    assertThat(out.rounds()).isZero();
    assertThat(out.report()).isEqualTo("**Build check:** passed  \n");
    assertThat(plannerPrompts).isEmpty();
  }

  private static final String OPTIONAL_BUILD =
      "dependencies {\n"
          + "    implementation(\"org.springframework.boot:spring-boot-starter-webmvc\")\n"
          + "    // git-agent:optional start — just in case\n"
          + "    implementation(\"org.springframework.boot:spring-boot-starter-restclient\")\n"
          + "    implementation(\"org.springframework.boot:spring-boot-starter-cache\")\n"
          + "    implementation(\"org.springframework.boot:spring-boot-starter-mail\")\n"
          + "    // git-agent:optional end\n"
          + "}\n";

  private void optionalBuild(String command) throws Exception {
    Files.writeString(repo.toPath().resolve("build.gradle.kts"), OPTIONAL_BUILD);
    files.put("build.gradle.kts", OPTIONAL_BUILD);
    files.put("src/main/java/p/Llm.java", "class Llm { RestClient client; }");
    props.getCreateApp().setBackendBuildCommand(command);
  }

  @Test
  @DisplayName("git-agent#28: a passing backend loses the optional dependencies it doesn't use")
  void prunesUnusedOptionalDependencies() throws Exception {
    optionalBuild("true");
    BuildOutcome out =
        generator(p -> "", p -> "").buildAndRepair(spec(AppType.BACKEND, ""), "", repo, files);
    String build = Files.readString(repo.toPath().resolve("build.gradle.kts"));
    assertThat(build).isEqualTo(files.get("build.gradle.kts"));
    assertThat(build)
        .contains("starter-restclient")
        .doesNotContain("starter-cache")
        .doesNotContain("starter-mail")
        .contains("git-agent:optional start");
    assertThat(out.report())
        .isEqualTo(
            "**Build check:** passed  \n\n**Optional dependencies:** kept"
                + " spring-boot-starter-restclient (the code uses them); removed"
                + " spring-boot-starter-cache, spring-boot-starter-mail (unused; the build passes"
                + " without them)\n");
  }

  @Test
  @DisplayName("git-agent#28: one the build needs after all is kept, the others go one at a time")
  void keepsWhatTheBuildNeeds() throws Exception {
    optionalBuild("grep -q starter-cache build.gradle.kts");
    BuildOutcome out =
        generator(p -> "", p -> "").buildAndRepair(spec(AppType.BACKEND, ""), "", repo, files);
    assertThat(files.get("build.gradle.kts")).contains("starter-cache").doesNotContain("mail");
    assertThat(Files.readString(repo.toPath().resolve("build.gradle.kts")))
        .isEqualTo(files.get("build.gradle.kts"));
    assertThat(out.dependencies())
        .contains("kept spring-boot-starter-cache (the build fails without them)")
        .contains("removed spring-boot-starter-mail");
  }

  @Test
  @DisplayName("git-agent#28: a lone unused one the build needs stays; a web app isn't pruned")
  void loneNeededAndWebApps() throws Exception {
    optionalBuild("grep -q starter-mail build.gradle.kts");
    files.put("src/main/java/p/Cached.java", "@EnableCaching class Cached {}");
    BuildOutcome out =
        generator(p -> "", p -> "").buildAndRepair(spec(AppType.BACKEND, ""), "", repo, files);
    assertThat(files.get("build.gradle.kts")).isEqualTo(OPTIONAL_BUILD);
    assertThat(out.dependencies())
        .isEqualTo(
            "kept spring-boot-starter-restclient, spring-boot-starter-cache (the code uses"
                + " them); kept spring-boot-starter-mail (the build fails without them)");
    props.getCreateApp().setWebBuildCommand("true");
    BuildOutcome web =
        generator(p -> "", p -> "").buildAndRepair(spec(AppType.REACT, ""), "", repo, files);
    assertThat(web.dependencies()).isEmpty();
  }

  @Test
  @DisplayName("git-agent#28: a build file without the block, or none at all, is left alone")
  void noBlock() throws Exception {
    props.getCreateApp().setBackendBuildCommand("true");
    files.put("build.gradle.kts", "dependencies {\n}\n");
    AppGenerator g = generator(p -> "", p -> "");
    assertThat(g.buildAndRepair(spec(AppType.BACKEND, ""), "", repo, files).dependencies())
        .isEmpty();
    files.remove("build.gradle.kts");
    assertThat(g.buildAndRepair(spec(AppType.BACKEND, ""), "", repo, files).dependencies())
        .isEmpty();
  }

  @Test
  @DisplayName("fails, then the planner's fixes (write and delete) make it pass")
  void repaired() throws Exception {
    props
        .getCreateApp()
        .setWebBuildCommand(
            "test -f good.txt && test ! -f bad.txt || { echo missing good.txt; exit 1; }");
    AppGenerator g =
        generator(
            p ->
                "1. good.txt — create it\n2. DELETE bad.txt — unused\n3. DELETE nothing.txt — gone",
            p -> "good");
    BuildOutcome out = g.buildAndRepair(spec(AppType.REACT, ""), "plan", repo, files);
    assertThat(out.result().status()).isEqualTo(BuildVerifier.Status.PASSED);
    assertThat(out.rounds()).isEqualTo(1);
    assertThat(out.touched()).containsExactly("good.txt", "bad.txt");
    assertThat(files).containsOnlyKeys("good.txt");
    assertThat(Files.readString(repo.toPath().resolve("good.txt"))).isEqualTo("good\n");
    assertThat(plannerPrompts.get(0)).contains("missing good.txt").contains("bad.txt");
    assertThat(coderPrompts.get(0))
        .contains("The build failed")
        .contains("Fix for this file: 1. good.txt — create it")
        .contains("Write the complete corrected content of: good.txt");
    assertThat(out.report())
        .isEqualTo(
            "**Build check:** passed after 1 repair round (`good.txt` `bad.txt`)  \n\n"
                + "Repair rounds:\n"
                + "- first build: compiles; a build step fails\n"
                + "- round 1 (3 files): passes\n");
  }

  @Test
  @DisplayName("only tests fail → no planner; the test is fixed against the code it uses")
  void testsOnly() throws Exception {
    Path test = repo.toPath().resolve("src/test/java/p/FooTest.java");
    Files.createDirectories(test.getParent());
    Files.writeString(test, "bad");
    files.put("src/test/java/p/FooTest.java", "class FooTest { FooService s; }");
    files.put("src/main/java/p/FooService.java", "interface FooService { int listAll(); }");
    props
        .getCreateApp()
        .setBackendBuildCommand(
            "grep -q good src/test/java/p/FooTest.java"
                + " || { echo \"$PWD/src/test/java/p/FooTest.java:3: error: cannot find\"; exit 1; }");
    AppGenerator g = generator(p -> "1. bad.txt — planner must not run", p -> "good");
    BuildOutcome out = g.buildAndRepair(spec(AppType.BACKEND, ""), "plan", repo, files);
    assertThat(out.result().status()).isEqualTo(BuildVerifier.Status.PASSED);
    assertThat(out.touched()).containsExactly("src/test/java/p/FooTest.java");
    assertThat(plannerPrompts).isEmpty();
    assertThat(coderPrompts.get(0))
        .contains("every error is in a test")
        .contains("interface FooService { int listAll(); }")
        .contains("Write the complete corrected content of: src/test/java/p/FooTest.java");
  }

  @Test
  @DisplayName("a tests-only round that didn't help → the next may fix the code the tests stop in")
  void testsOnly_stalledOpensTheCodeUnderTest() throws Exception {
    String test = "src/test/java/p/FooTest.java";
    String service = "src/main/java/p/FooService.java";
    Files.createDirectories(repo.toPath().resolve("src/test/java/p"));
    Files.createDirectories(repo.toPath().resolve("src/main/java/p"));
    Files.writeString(repo.toPath().resolve(test), "bad");
    Files.writeString(repo.toPath().resolve(service), "broken");
    files.put(test, "class FooTest { FooService s; }");
    files.put(service, "class FooService { int run() { return 0; } }");
    props
        .getCreateApp()
        .setBackendBuildCommand(
            "grep -q fixed src/main/java/p/FooService.java || { echo \"$PWD/"
                + test
                + ":3: error: Strict stubbing argument mismatch (at p.FooService.run(FooService.java:7))\";"
                + " exit 1; }");
    AppGenerator g =
        generator(
            p -> "1. bad.txt — planner must not run",
            p ->
                p.contains("Write the complete corrected content of: " + service)
                    ? "class FooService { int run() { return 1; } } // fixed"
                    : "class FooTest { FooService s; }");
    BuildOutcome out = g.buildAndRepair(spec(AppType.BACKEND, ""), "plan", repo, files);
    assertThat(out.result().status()).isEqualTo(BuildVerifier.Status.PASSED);
    assertThat(plannerPrompts).isEmpty();
    assertThat(coderPrompts.get(0))
        .contains("every error is in a test")
        .contains("means a stub's arguments don't match")
        .doesNotContain("the failing tests stop in this code");
    assertThat(coderPrompts)
        .anySatisfy(
            p ->
                assertThat(p)
                    .contains("the failing tests stop in this code (FooService.java:7)")
                    .contains("Write the complete corrected content of: " + service));
    assertThat(files.get(service)).contains("// fixed");
  }

  @Test
  @DisplayName("only the coverage gate fails → no planner; tests are written for untested files")
  void coverageGate() throws Exception {
    Files.createDirectories(repo.toPath().resolve("src/pages"));
    files.remove("bad.txt");
    files.put("src/pages/RolesPage.tsx", "export function RolesPage() { return 1; }");
    files.put("src/pages/HomePage.tsx", "export function HomePage() { return 2; }");
    files.put("src/pages/HomePage.test.tsx", "import { HomePage } from './HomePage';");
    props
        .getCreateApp()
        .setWebBuildCommand(
            "test -f src/pages/RolesPage.test.tsx || { echo ' Test Files  1 passed (1)';"
                + " echo 'ERROR: Coverage for lines (40%) does not meet global threshold (60%)';"
                + " exit 1; }");
    AppGenerator g = generator(p -> "1. bad.txt — planner must not run", p -> "it('renders');");
    BuildOutcome out = g.buildAndRepair(spec(AppType.REACT, ""), "plan", repo, files);
    assertThat(out.result().status()).isEqualTo(BuildVerifier.Status.PASSED);
    assertThat(out.touched()).containsExactly("src/pages/RolesPage.test.tsx");
    assertThat(plannerPrompts).isEmpty();
    assertThat(coderPrompts.get(0))
        .contains("Write the tests for it")
        .contains("export function RolesPage() { return 1; }")
        .contains("Now write the complete content of: src/pages/RolesPage.test.tsx");
    assertThat(out.report())
        .contains("- first build: all tests pass; coverage is 20 points short")
        .contains("- round 1 (coverage, new tests: 1 file): passes");
  }

  @Test
  @DisplayName("a coverage round keeps the new tests that pass and drops those that fail")
  void coverageGate_dropsFailingNewTests() throws Exception {
    Files.createDirectories(repo.toPath().resolve("src/pages"));
    files.remove("bad.txt");
    files.put("src/pages/RolesPage.tsx", "export function RolesPage() { return 1; }");
    files.put("src/pages/TeamPage.tsx", "export function TeamPage() { return 22; }");
    files.put("src/pages/HomePage.test.tsx", "import { HomePage } from './HomePage';");
    props.getCreateApp().setRepairRounds(1);
    props
        .getCreateApp()
        .setWebBuildCommand(
            "if test -f src/pages/TeamPage.test.tsx; then"
                + " echo ' FAIL  src/pages/TeamPage.test.tsx > TeamPage > renders'; exit 1;"
                + " elif test -f src/pages/RolesPage.test.tsx; then exit 0;"
                + " else echo 'ERROR: Coverage for lines (40%) does not meet global threshold"
                + " (60%)'; exit 1; fi");
    BuildOutcome out =
        generator(p -> "planner must not run", p -> "it('renders');")
            .buildAndRepair(spec(AppType.REACT, ""), "plan", repo, files);
    assertThat(out.result().status()).isEqualTo(BuildVerifier.Status.PASSED);
    assertThat(files).containsKey("src/pages/RolesPage.test.tsx");
    assertThat(files).doesNotContainKey("src/pages/TeamPage.test.tsx");
    assertThat(repo.toPath().resolve("src/pages/TeamPage.test.tsx")).doesNotExist();
    assertThat(out.report())
        .contains(
            "- round 1 (coverage, new tests: 2 files): passes — kept 1 of 2 new tests (dropped"
                + " the failing src/pages/TeamPage.test.tsx)");
  }

  @Test
  @DisplayName("a coverage round's one new test file keeps its passing cases (run 87)")
  void coverageGate_dropsFailingCases() throws Exception {
    Files.createDirectories(repo.toPath().resolve("src/pages"));
    files.remove("bad.txt");
    files.put("src/pages/RolesPage.tsx", "export function RolesPage() { return 1; }");
    files.put("src/pages/HomePage.test.tsx", "import { HomePage } from './HomePage';");
    props.getCreateApp().setRepairRounds(1);
    props
        .getCreateApp()
        .setWebBuildCommand(
            "if grep -q breaks src/pages/RolesPage.test.tsx 2>/dev/null; then"
                + " echo '   × breaks 1015ms'; exit 1;"
                + " elif test -f src/pages/RolesPage.test.tsx; then exit 0;"
                + " else echo 'ERROR: Coverage for lines (40%) does not meet global threshold"
                + " (60%)'; exit 1; fi");
    BuildOutcome out =
        generator(
                p -> "planner must not run",
                p -> "it('renders', () => {});\nit('breaks', () => { f(')'); });\n")
            .buildAndRepair(spec(AppType.REACT, ""), "plan", repo, files);
    assertThat(out.result().status()).isEqualTo(BuildVerifier.Status.PASSED);
    assertThat(files.get("src/pages/RolesPage.test.tsx"))
        .contains("it('renders'")
        .doesNotContain("breaks");
    assertThat(out.report())
        .contains(
            "- round 1 (coverage, new tests: 1 file): passes — dropped 1 failing new test"
                + " case(s), kept the rest");
  }

  @Test
  @DisplayName("rounds that can't fix a failing test case → the case is dropped if then passes")
  void dropsUnfixedCases() throws Exception {
    Files.createDirectories(repo.toPath().resolve("src/pages"));
    files.remove("bad.txt");
    String test = "src/pages/RolesPage.test.tsx";
    String content = "it('renders', () => {});\nit('hangs', () => { wait(); });\n";
    files.put(test, content);
    Files.writeString(repo.toPath().resolve(test), content);
    props.getCreateApp().setRepairRounds(1);
    props
        .getCreateApp()
        .setWebBuildCommand(
            "if grep -q hangs "
                + test
                + "; then echo 'FAIL "
                + test
                + "';"
                + " echo '  ● RolesPage › hangs'; exit 1; fi");
    BuildOutcome out =
        generator(p -> "planner must not run", p -> content)
            .buildAndRepair(spec(AppType.REACT, ""), "plan", repo, files);
    assertThat(out.result().status()).isEqualTo(BuildVerifier.Status.PASSED);
    assertThat(files.get(test)).contains("it('renders'").doesNotContain("hangs");
    assertThat(out.report())
        .contains(
            "- after round 1: dropped 1 failing test case(s) the rounds couldn't fix (hangs):"
                + " passes");

    files.put(test, content);
    Files.writeString(repo.toPath().resolve(test), content);
    props.getCreateApp().setDropFailingTests(false);
    out =
        generator(p -> "planner must not run", p -> content)
            .buildAndRepair(spec(AppType.REACT, ""), "plan", repo, files);
    assertThat(out.result().status()).isEqualTo(BuildVerifier.Status.FAILED);
    assertThat(files.get(test)).contains("hangs");
  }

  @Test
  @DisplayName("a test suite that fails to run names no case → its file goes if then passes")
  void dropsSuiteThatFailsToRun() throws Exception {
    Files.createDirectories(repo.toPath().resolve("test"));
    files.remove("bad.txt");
    String test = "test/tailor.test.tsx";
    String content = "jest.mock('react-native', () => ({}));\nit('renders', () => {});\n";
    files.put(test, content);
    Files.writeString(repo.toPath().resolve(test), content);
    props.getCreateApp().setRepairRounds(1);
    props
        .getCreateApp()
        .setWebBuildCommand(
            "if test -f "
                + test
                + "; then echo 'FAIL "
                + test
                + "';"
                + " echo '  ● Test suite failed to run'; exit 1; fi");
    BuildOutcome out =
        generator(p -> "planner must not run", p -> content)
            .buildAndRepair(spec(AppType.REACT, ""), "plan", repo, files);
    assertThat(out.result().status()).isEqualTo(BuildVerifier.Status.PASSED);
    assertThat(files).doesNotContainKey(test);
    assertThat(out.report())
        .contains(
            "- after round 1: dropped the test file(s) that still failed (" + test + "): passes");
  }

  @Test
  @DisplayName("a test file named only in a warning keeps its passing cases (run 91)")
  void dropKeepsFilesNamedOnlyInWarnings() throws Exception {
    Files.createDirectories(repo.toPath().resolve("src/pages"));
    files.remove("bad.txt");
    String a = "src/pages/A.test.tsx";
    String b = "src/pages/B.test.tsx";
    String content = "it('renders', () => {});\nit('breaks', () => { f(); });\n";
    String other = "it('works', () => {});\n";
    files.put(a, content);
    files.put(b, other);
    Files.writeString(repo.toPath().resolve(a), content);
    Files.writeString(repo.toPath().resolve(b), other);
    props.getCreateApp().setRepairRounds(1);
    props
        .getCreateApp()
        .setWebBuildCommand(
            "test -f "
                + b
                + " || exit 1; if grep -q breaks "
                + a
                + "; then"
                + " echo 'stderr | "
                + b
                + " > B > works'; echo ' FAIL  "
                + a
                + " > A > breaks';"
                + " exit 1; fi");
    BuildOutcome out =
        generator(p -> "planner must not run", p -> content)
            .buildAndRepair(spec(AppType.REACT, ""), "plan", repo, files);
    assertThat(out.result().status()).isEqualTo(BuildVerifier.Status.PASSED);
    assertThat(files.get(b)).isEqualTo(other);
    assertThat(files.get(a)).doesNotContain("breaks");
  }

  @Test
  @DisplayName("failing names that match no case in the files → nothing is dropped")
  void dropFindsNoCase() throws Exception {
    Files.createDirectories(repo.toPath().resolve("src/pages"));
    files.remove("bad.txt");
    String a = "src/pages/A.test.tsx";
    String content = "it('renders', () => {});\n";
    files.put(a, content);
    Files.writeString(repo.toPath().resolve(a), content);
    props.getCreateApp().setRepairRounds(1);
    props.getCreateApp().setWebBuildCommand("echo ' FAIL  " + a + " > A > ghost'; exit 1");
    BuildOutcome out =
        generator(p -> "planner must not run", p -> content)
            .buildAndRepair(spec(AppType.REACT, ""), "plan", repo, files);
    assertThat(out.result().status()).isEqualTo(BuildVerifier.Status.FAILED);
    assertThat(files).containsKey(a);
    assertThat(out.report()).doesNotContain("dropped");
  }

  @Test
  @DisplayName("dropping the failing cases doesn't make the build pass → they stay")
  void keepsCasesWhenDropDoesNotPass() throws Exception {
    Files.createDirectories(repo.toPath().resolve("src/pages"));
    files.remove("bad.txt");
    String test = "src/pages/RolesPage.test.tsx";
    String content = "it('renders', () => {});\nit('hangs', () => { wait(); });\n";
    files.put(test, content);
    Files.writeString(repo.toPath().resolve(test), content);
    props.getCreateApp().setRepairRounds(1);
    props
        .getCreateApp()
        .setWebBuildCommand("echo 'FAIL " + test + "'; echo '  ● RolesPage › hangs'; exit 1");
    BuildOutcome out =
        generator(p -> "planner must not run", p -> content)
            .buildAndRepair(spec(AppType.REACT, ""), "plan", repo, files);
    assertThat(out.result().status()).isEqualTo(BuildVerifier.Status.FAILED);
    assertThat(files.get(test)).contains("hangs");
    assertThat(out.report()).doesNotContain("dropped");
  }

  @Test
  @DisplayName("coverage short and every file tested → the round stops")
  void coverageGate_nothingUntested() {
    files.remove("bad.txt");
    files.put("src/a.ts", "export const a = 1;");
    files.put("src/a.test.ts", "import { a } from './a';");
    props
        .getCreateApp()
        .setWebBuildCommand(
            "echo 'ERROR: Coverage for lines (40%) does not meet global threshold (60%)'; exit 1");
    BuildOutcome out =
        generator(p -> "planner must not run", p -> "coder must not run")
            .buildAndRepair(spec(AppType.REACT, ""), "plan", repo, files);
    assertThat(out.result().status()).isEqualTo(BuildVerifier.Status.FAILED);
    assertThat(plannerPrompts).isEmpty();
    assertThat(out.report()).contains("round 1: no file to change; stopped");
  }

  @Test
  @DisplayName("a package off the npm allowlist isn't added, and the report says so")
  void packageOffTheAllowlist() throws Exception {
    files.remove("bad.txt");
    files.put("package.json", "{\"dependencies\": {}}");
    Files.writeString(repo.toPath().resolve("package.json"), "{\"dependencies\": {}}");
    props.getCreateApp().setRepairRounds(1);
    props
        .getCreateApp()
        .setWebBuildCommand(
            "echo \"src/a.ts(1,8): error TS2307: Cannot find module 'left-pad' or its\"; exit 1");
    BuildOutcome out =
        generator(p -> "nothing to list", p -> "x")
            .buildAndRepair(spec(AppType.REACT, ""), "plan", repo, files);
    assertThat(out.result().status()).isEqualTo(BuildVerifier.Status.FAILED);
    assertThat(files.get("package.json")).doesNotContain("left-pad");
    assertThat(out.report())
        .contains(
            "round 1, not fixed without a model: package.json: did not add left-pad (imported,"
                + " not listed): not on git-agent.create-app.npm-allowlist");
  }

  @Test
  @DisplayName("repair rounds rewrite files with the repair coder, first-pass files with the coder")
  void repairsUseRepairCoder() throws Exception {
    Files.createDirectories(repo.toPath().resolve("src"));
    Files.writeString(repo.toPath().resolve("src/a.ts"), "x");
    files.put("src/a.ts", "x");
    props.getCreateApp().setRepairRounds(1);
    props
        .getCreateApp()
        .setWebBuildCommand(
            "grep -q fixed src/a.ts || { echo 'src/a.ts(1,1): error TS1: bad'; exit 1; }");
    List<String> repairPrompts = new ArrayList<>();
    AppGenerator g =
        new AppGenerator(
            git,
            props,
            new BuildVerifier(props),
            GitFixture.model(p -> "1. src/a.ts — fix"),
            GitFixture.model(p -> "first-pass coder must not repair"),
            GitFixture.model(
                p -> {
                  repairPrompts.add(p);
                  return "const fixed = 1;";
                }),
            GitFixture.model(p -> "escalation must not run"));
    BuildOutcome out = g.buildAndRepair(spec(AppType.REACT, ""), "plan", repo, files);
    assertThat(out.result().status()).isEqualTo(BuildVerifier.Status.PASSED);
    assertThat(repairPrompts).hasSize(1);
    assertThat(files.get("src/a.ts")).isEqualTo("const fixed = 1;");
  }

  @Test
  @DisplayName("a repair coder that answers nothing (all thinking) falls back to the plain coder")
  void emptyRepairAnswerFallsBackToCoder() throws Exception {
    // Run 101: the thinking repair coder used its whole num_predict thinking and answered "",
    // for the edits and again for the whole file (about 7 minutes each).
    String path = "src/a.ts";
    String longFile =
        String.join("\n", java.util.Collections.nCopies(45, "const keep = 1;"))
            + "\nconst x = BAD;\n";
    List<String> repairPrompts = new ArrayList<>();
    for (String current : List.of(longFile, "const y = BAD;")) {
      files.put(path, current);
      repairPrompts.clear();
      AppGenerator g =
          new AppGenerator(
              git,
              props,
              new BuildVerifier(props),
              GitFixture.model(p -> ""),
              GitFixture.model(p -> "const fixed = 2;"),
              GitFixture.model(
                  p -> {
                    repairPrompts.add(p);
                    return "";
                  }),
              GitFixture.model(p -> "escalation must not run"));
      assertThat(g.fixFile(spec(AppType.REACT, ""), "plan", files, path, "bad x"))
          .isEqualTo("const fixed = 2;");
      assertThat(repairPrompts).hasSize(1);
    }
  }

  @Test
  @DisplayName("a repair-coder call that fails (a timeout) falls back to the plain coder")
  void failedRepairCallFallsBackToCoder() throws Exception {
    Files.createDirectories(repo.toPath().resolve("src"));
    Files.writeString(repo.toPath().resolve("src/a.ts"), "x");
    files.put("src/a.ts", "x");
    props.getCreateApp().setRepairRounds(1);
    props
        .getCreateApp()
        .setWebBuildCommand(
            "grep -q fixed src/a.ts || { echo 'src/a.ts(1,1): error TS1: bad'; exit 1; }");
    AppGenerator g =
        new AppGenerator(
            git,
            props,
            new BuildVerifier(props),
            GitFixture.model(p -> "1. src/a.ts — fix"),
            GitFixture.model(p -> "const fixed = 2;"),
            GitFixture.model(
                p -> {
                  throw new IllegalStateException("request timed out");
                }),
            GitFixture.model(p -> "escalation must not run"));
    BuildOutcome out = g.buildAndRepair(spec(AppType.REACT, ""), "plan", repo, files);
    assertThat(out.result().status()).isEqualTo(BuildVerifier.Status.PASSED);
    assertThat(files.get("src/a.ts")).isEqualTo("const fixed = 2;");
  }

  @Test
  @DisplayName("fixFile: a long file is fixed by edit blocks; bad edits fall back to a rewrite")
  void fixFileByEdits() throws Exception {
    String path = "src/a.ts";
    String longFile =
        String.join("\n", java.util.Collections.nCopies(45, "const keep = 1;"))
            + "\nconst x = BAD;\n";
    files.put(path, longFile);
    AppGenerator edits =
        generator(
            p -> "", p -> "<<<<<<< SEARCH\nconst x = BAD;\n=======\nconst x = 2;\n>>>>>>> REPLACE");
    String fixed =
        edits.fixFile(
            spec(AppType.REACT, ""),
            "plan",
            files,
            path,
            "bad x\n\nWrite the complete corrected content of: src/a.ts");
    assertThat(fixed).contains("const x = 2;").contains("const keep = 1;").doesNotContain("BAD");
    assertThat(coderPrompts.get(0))
        .contains("<<<<<<< SEARCH")
        .doesNotContain("Write the complete corrected content of");
    coderPrompts.clear();
    AppGenerator rewrite =
        generator(p -> "", p -> p.contains("<<<<<<< SEARCH") ? "no edits here" : "const all = 1;");
    assertThat(rewrite.fixFile(spec(AppType.REACT, ""), "plan", files, path, "bad x"))
        .isEqualTo("const all = 1;");
    assertThat(coderPrompts).hasSize(2);
    coderPrompts.clear();
    props.getCreateApp().setEditRepairs(false);
    assertThat(rewrite.fixFile(spec(AppType.REACT, ""), "plan", files, path, "bad x"))
        .isEqualTo("const all = 1;");
    assertThat(coderPrompts).hasSize(1);
    files.put("src/short.ts", "const y = BAD;");
    props.getCreateApp().setEditRepairs(true);
    coderPrompts.clear();
    assertThat(rewrite.fixFile(spec(AppType.REACT, ""), "plan", files, "src/short.ts", "bad y"))
        .isEqualTo("const all = 1;");
    assertThat(coderPrompts).hasSize(1);
  }

  @Test
  @DisplayName("fixFile: an edit answer that is the whole file is used, not asked for again")
  void fixFileWholeAnswerReused() throws Exception {
    // Run 36: answers with no edit blocks were whole files; each was thrown away and asked for
    // again with thinking on, 4 to 30 minutes apiece (about an hour of the API's repairs).
    String path = "src/a.ts";
    String longFile =
        String.join("\n", java.util.Collections.nCopies(45, "const keep = 1;"))
            + "\nconst x = BAD;\n";
    files.put(path, longFile);
    String whole = longFile.replace("BAD", "2");
    AppGenerator g = generator(p -> "", p -> "Here is the file:\n```ts\n" + whole + "```\n");
    assertThat(g.fixFile(spec(AppType.REACT, ""), "plan", files, path, "bad x"))
        .contains("const x = 2;")
        .contains("const keep = 1;");
    assertThat(coderPrompts).hasSize(1);
    // A fragment is not the file: rewrite it whole.
    coderPrompts.clear();
    AppGenerator fragment =
        generator(
            p -> "",
            p -> p.contains("<<<<<<< SEARCH") ? "```ts\nconst x = 2;\n```" : "const all = 1;");
    assertThat(fragment.fixFile(spec(AppType.REACT, ""), "plan", files, path, "bad x"))
        .isEqualTo("const all = 1;");
    assertThat(coderPrompts).hasSize(2);
    // The file unchanged, or no code at all: rewrite it whole.
    for (String answer : List.of("```ts\n" + longFile + "```", "   ")) {
      coderPrompts.clear();
      AppGenerator same =
          generator(p -> "", p -> p.contains("<<<<<<< SEARCH") ? answer : "const all = 1;");
      assertThat(same.fixFile(spec(AppType.REACT, ""), "plan", files, path, "bad x"))
          .isEqualTo("const all = 1;");
      assertThat(coderPrompts).hasSize(2);
    }
  }

  @Test
  @DisplayName("repairs stop when the app's repair-minutes budget is spent")
  void repairBudgetStops() throws Exception {
    Files.createDirectories(repo.toPath().resolve("src"));
    Files.writeString(repo.toPath().resolve("src/a.ts"), "x");
    files.put("src/a.ts", "x");
    props.getCreateApp().setRepairRounds(5);
    props.getCreateApp().setStallRounds(0);
    props.getCreateApp().setRepairMinutes(60);
    props.getCreateApp().setWebBuildCommand("echo 'src/a.ts(1,1): error TS1: bad'; exit 1");
    AppGenerator g = generator(p -> "1. src/a.ts — fix", p -> "const y = 1;");
    long[] now = {0};
    // Each look at the clock is 25 minutes later. Round 1 always runs; rounds 2 and 3 start at
    // 25 and 50 minutes; round 4 would start at 75.
    g.builds().setClock(() -> now[0] += 25 * 60_000L);
    BuildOutcome out = g.buildAndRepair(spec(AppType.REACT, ""), "plan", repo, files);
    assertThat(out.rounds()).isEqualTo(3);
    assertThat(out.notes())
        .containsExactly(
            "first build: the app's code doesn't compile, 1 error line — `src/a.ts(1,1): error TS1: bad`",
            "round 1 (1 file): the app's code doesn't compile, 1 error line — `src/a.ts(1,1): error TS1: bad`",
            "round 2 (1 file): the app's code doesn't compile, 1 error line — `src/a.ts(1,1): error TS1: bad`",
            "round 3 (1 file): the app's code doesn't compile, 1 error line — `src/a.ts(1,1): error TS1: bad`",
            "stopped after round 3: the 60-minute repair budget ran out");
    // 0 minutes: no budget.
    props.getCreateApp().setRepairMinutes(0);
    BuildOutcome all = g.buildAndRepair(spec(AppType.REACT, ""), "plan", repo, files);
    assertThat(all.rounds()).isEqualTo(5);
  }

  @Test
  @DisplayName("checkLayer: off, empty, or compiling and repairing the layer")
  void checkLayer() throws Exception {
    String path = "src/main/java/p/A.java";
    files.put(path, "class A { BAD }");
    Files.createDirectories(repo.toPath().resolve("src/main/java/p"));
    Files.writeString(repo.toPath().resolve(path), "class A { BAD }");
    props
        .getCreateApp()
        .setBackendLayerCheckCommand(
            "grep -q BAD "
                + path
                + " && { echo \"$PWD/"
                + path
                + ":1: error: bad\"; exit 1; }; exit 0");
    AppGenerator g = generator(p -> "", p -> "class A {}");
    props.getCreateApp().setLayerChecks(false);
    assertThat(
            g.checkLayer(spec(AppType.BACKEND, ""), "plan", repo, files, List.of(path), Set.of())
                .notes())
        .isEmpty();
    props.getCreateApp().setLayerChecks(true);
    assertThat(
            g.checkLayer(spec(AppType.BACKEND, ""), "plan", repo, files, List.of(), Set.of())
                .notes())
        .isEmpty();
    LayerCheck.Outcome o =
        g.checkLayer(spec(AppType.BACKEND, ""), "plan", repo, files, List.of(path), Set.of());
    assertThat(o.notes())
        .containsExactly("pages and other code: 1 error → 0 (rewrote " + path + ")");
    assertThat(Files.readString(repo.toPath().resolve(path))).isEqualTo("class A {}\n");
    assertThat(coderPrompts.get(0)).contains("Compiler errors for it").contains(":1: error: bad");
    assertThat(g.builds().layerCheckCommand(AppType.REACT)).contains("tsc --noEmit");
    assertThat(g.builds().layerCheckCommand(AppType.REACT_NATIVE))
        .isEqualTo(props.getCreateApp().getMobileLayerCheckCommand());
  }

  @Test
  @DisplayName("after an undone round: the escalation model diagnoses, best of two repairs wins")
  void stuckRoundEscalatesAndTriesTwo() throws Exception {
    Files.createDirectories(repo.toPath().resolve("src"));
    Files.writeString(repo.toPath().resolve("src/a.ts"), "x");
    files.put("src/a.ts", "x");
    props.getCreateApp().setRepairRounds(2);
    props
        .getCreateApp()
        .setWebBuildCommand(
            "grep -q fixed src/a.ts && exit 0; if grep -q worse src/a.ts; then echo 'npm error"
                + " code ETARGET'; else echo 'src/a.ts(1,1): error TS1: bad'; fi; exit 1");
    List<String> escalated = new ArrayList<>();
    AppGenerator g =
        new AppGenerator(
            git,
            props,
            new BuildVerifier(props),
            GitFixture.model(p -> "1. src/a.ts — fix"),
            GitFixture.model(p -> "const fixed = 1;"),
            GitFixture.model(p -> "worse"),
            GitFixture.model(
                p -> {
                  escalated.add(p);
                  return "1. src/a.ts — fix it properly";
                }));
    BuildOutcome out = g.buildAndRepair(spec(AppType.REACT, ""), "plan", repo, files);
    assertThat(out.result().status()).isEqualTo(BuildVerifier.Status.PASSED);
    assertThat(escalated).hasSize(1);
    assertThat(files.get("src/a.ts")).isEqualTo("const fixed = 1;");
    assertThat(out.notes().get(1)).contains("worse, so undone");
    assertThat(out.notes().get(2))
        .startsWith("round 2 (1 file; escalated diagnosis; best of 2: plain coder): passes");
    assertThat(out.touched()).containsExactly("src/a.ts");
    assertThat(out.notes())
        .containsExactly(
            "first build: the app's code doesn't compile, 1 error line — `src/a.ts(1,1): error TS1: bad`",
            "round 1 (1 file): dependencies or build setup fail, 1 error line — `npm error code ETARGET`"
                + " — worse, so undone (back to: the app's code doesn't compile, 1 error line)",
            "round 2 (1 file; escalated diagnosis; best of 2: plain coder): passes");
  }

  @Test
  @DisplayName("best of two off: a stuck round runs the repair coder alone")
  void stuckRoundWithoutBestOfTwo() throws Exception {
    Files.createDirectories(repo.toPath().resolve("src"));
    Files.writeString(repo.toPath().resolve("src/a.ts"), "x");
    files.put("src/a.ts", "x");
    props.getCreateApp().setRepairRounds(2);
    props.getCreateApp().setBestOfTwo(false);
    props.getCreateApp().setEscalate(false);
    props
        .getCreateApp()
        .setWebBuildCommand(
            "grep -q worse src/a.ts && { echo 'npm error code ETARGET'; exit 1; };"
                + " echo 'src/a.ts(1,1): error TS1: bad'; exit 1");
    List<String> plainCalls = new ArrayList<>();
    AppGenerator g =
        new AppGenerator(
            git,
            props,
            new BuildVerifier(props),
            GitFixture.model(p -> "1. src/a.ts — fix"),
            GitFixture.model(
                p -> {
                  plainCalls.add(p);
                  return "never";
                }),
            GitFixture.model(p -> "worse"),
            GitFixture.model(p -> "escalation must not run"));
    BuildOutcome out = g.buildAndRepair(spec(AppType.REACT, ""), "plan", repo, files);
    assertThat(plainCalls).isEmpty();
    assertThat(out.notes()).allMatch(n -> !n.contains("best of 2") && !n.contains("escalated"));
    assertThat(files.get("src/a.ts")).isEqualTo("x");
    assertThat(out.notes())
        .containsExactly(
            "first build: the app's code doesn't compile, 1 error line — `src/a.ts(1,1): error TS1: bad`",
            "round 1 (1 file): dependencies or build setup fail, 1 error line — `npm error code ETARGET`"
                + " — worse, so undone (back to: the app's code doesn't compile, 1 error line)",
            "round 2 (1 file): dependencies or build setup fail, 1 error line — `npm error code ETARGET`"
                + " — worse, so undone (back to: the app's code doesn't compile, 1 error line)");
  }

  @Test
  @DisplayName("two rounds in a row without progress stop the repairs")
  void stalledRoundsStop() throws Exception {
    Files.createDirectories(repo.toPath().resolve("src"));
    Files.writeString(repo.toPath().resolve("src/a.ts"), "x");
    files.put("src/a.ts", "x");
    props.getCreateApp().setRepairRounds(5);
    props.getCreateApp().setWebBuildCommand("echo 'src/a.ts(1,1): error TS1: bad'; exit 1");
    List<String> coderCalls = new ArrayList<>();
    AppGenerator g =
        generator(
            p -> "1. src/a.ts — fix",
            p -> {
              coderCalls.add(p);
              return "const y = " + coderCalls.size() + ";";
            });
    BuildOutcome out = g.buildAndRepair(spec(AppType.REACT, ""), "plan", repo, files);
    assertThat(out.rounds()).isEqualTo(2);
    assertThat(coderCalls).hasSize(2);
    assertThat(out.notes())
        .containsExactly(
            "first build: the app's code doesn't compile, 1 error line — `src/a.ts(1,1): error TS1: bad`",
            "round 1 (1 file): the app's code doesn't compile, 1 error line — `src/a.ts(1,1): error TS1: bad`",
            "round 2 (1 file): the app's code doesn't compile, 1 error line — `src/a.ts(1,1): error TS1: bad`",
            "stopped after round 2: 2 rounds in a row didn't improve the build");
  }

  @Test
  @DisplayName("stall-rounds 0 keeps every round")
  void stalledRoundsOff() throws Exception {
    Files.createDirectories(repo.toPath().resolve("src"));
    Files.writeString(repo.toPath().resolve("src/a.ts"), "x");
    files.put("src/a.ts", "x");
    props.getCreateApp().setRepairRounds(3);
    props.getCreateApp().setStallRounds(0);
    props.getCreateApp().setWebBuildCommand("echo 'src/a.ts(1,1): error TS1: bad'; exit 1");
    AppGenerator g = generator(p -> "1. src/a.ts — fix", p -> "const y = 1;");
    BuildOutcome out = g.buildAndRepair(spec(AppType.REACT, ""), "plan", repo, files);
    assertThat(out.rounds()).isEqualTo(3);
    assertThat(out.notes())
        .containsExactly(
            "first build: the app's code doesn't compile, 1 error line — `src/a.ts(1,1): error TS1: bad`",
            "round 1 (1 file): the app's code doesn't compile, 1 error line — `src/a.ts(1,1): error TS1: bad`",
            "round 2 (1 file): the app's code doesn't compile, 1 error line — `src/a.ts(1,1): error TS1: bad`",
            "round 3 (1 file): the app's code doesn't compile, 1 error line — `src/a.ts(1,1): error TS1: bad`");
  }

  @Test
  @DisplayName("a round that makes the build worse is undone")
  void worseRoundUndone() throws Exception {
    Files.createDirectories(repo.toPath().resolve("src"));
    Files.writeString(repo.toPath().resolve("src/a.ts"), "x");
    files.put("src/a.ts", "x");
    props.getCreateApp().setRepairRounds(1);
    props
        .getCreateApp()
        .setWebBuildCommand(
            "if grep -q worse src/a.ts; then echo 'npm error code ETARGET'; else"
                + " echo 'src/a.ts(1,1): error TS1: bad'; fi; exit 1");
    AppGenerator g = generator(p -> "1. src/a.ts — fix\n2. src/new.ts — create", p -> "worse");
    BuildOutcome out = g.buildAndRepair(spec(AppType.REACT, ""), "plan", repo, files);
    assertThat(out.result().output()).contains("error TS1");
    assertThat(files).containsEntry("src/a.ts", "x").doesNotContainKey("src/new.ts");
    assertThat(Files.readString(repo.toPath().resolve("src/a.ts"))).isEqualTo("x\n");
    assertThat(repo.toPath().resolve("src/new.ts")).doesNotExist();
    assertThat(out.touched()).isEmpty();
    assertThat(out.notes())
        .containsExactly(
            "first build: the app's code doesn't compile, 1 error line — `src/a.ts(1,1): error"
                + " TS1: bad`",
            "round 1 (2 files): dependencies or build setup fail, 1 error line — `npm error code"
                + " ETARGET` — worse, so undone (back to: the app's code doesn't compile, 1 error"
                + " line)");
  }

  @Test
  @DisplayName("a wrong import is corrected without a model, then the build passes")
  void importCorrected() throws Exception {
    String test = "src/test/java/com/example/shop/ThingTest.java";
    Path testFile = repo.toPath().resolve(test);
    Files.createDirectories(testFile.getParent());
    Files.writeString(testFile, "import com.example.shop.Thing;\n");
    files.put(test, "import com.example.shop.Thing;\n");
    files.put("src/main/java/com/example/shop/model/Thing.java", "package com.example.shop.model;");
    props
        .getCreateApp()
        .setBackendBuildCommand(
            "grep -q 'import com.example.shop.model.Thing;' "
                + test
                + " || { printf '%s\\n' \"$PWD/"
                + test
                + ":1: error: cannot find symbol\" 'import com.example.shop.Thing;'; exit 1; }");
    AppGenerator g = generator(p -> "1. bad.txt — planner must not run", p -> "");
    BuildOutcome out = g.buildAndRepair(spec(AppType.BACKEND, ""), "plan", repo, files);
    assertThat(out.result().status()).isEqualTo(BuildVerifier.Status.PASSED);
    assertThat(plannerPrompts).isEmpty();
    assertThat(out.touched()).containsExactly(test);
    assertThat(Files.readString(testFile)).contains("import com.example.shop.model.Thing;");
    assertThat(out.notes().get(1))
        .startsWith("round 1, fixed without a model (" + test + ": com.example.shop.Thing →")
        .endsWith("): passes");
  }

  @Test
  @DisplayName("fixes without a model run once more after the last round")
  void fixedAfterLastRound() throws Exception {
    String src = "src/test/java/p/ATest.java";
    Path file = repo.toPath().resolve(src);
    Files.createDirectories(file.getParent());
    Files.writeString(file, "x");
    files.put(src, "x");
    props.getCreateApp().setRepairRounds(1);
    props
        .getCreateApp()
        .setBackendBuildCommand(
            "grep -q 'value(5.5d)' " + src + " || { echo '" + src + ":1: error: x'; exit 1; }");
    AppGenerator g =
        generator(
            p -> "1. " + src + " — fix",
            p ->
                "class ATest {\n  void t() {\n    m.andExpect(jsonPath(\"$.min\", is(5.5d)));\n  }\n}\n");
    BuildOutcome out = g.buildAndRepair(spec(AppType.BACKEND, ""), "plan", repo, files);
    assertThat(out.result().status()).isEqualTo(BuildVerifier.Status.PASSED);
    assertThat(out.rounds()).isEqualTo(1);
    assertThat(Files.readString(file)).contains("jsonPath(\"$.min\").value(5.5d)");
    assertThat(out.notes().get(out.notes().size() - 1))
        .startsWith("after round 1, fixed without a model (" + src + ": compares 1 decimal")
        .endsWith("): passes");
  }

  @Test
  @DisplayName("testClasspath: none without a wrapper; CP lines from the init-script task")
  void testClasspath() throws Exception {
    AppGenerator g = generator(p -> "", p -> "");
    assertThat(g.builds().testClasspath(repo)).isEmpty();
    Path gradlew = repo.toPath().resolve("gradlew");
    Files.writeString(
        gradlew,
        "#!/bin/sh\ntest -f \"$4\" && echo 'CP /x/a.jar' && echo noise && echo 'CP /x/b'\n");
    assertThat(gradlew.toFile().setExecutable(true)).isTrue();
    assertThat(g.builds().testClasspath(repo))
        .containsExactly(new java.io.File("/x/a.jar"), new java.io.File("/x/b"));
  }

  @Test
  @DisplayName("testClasspath in the sandbox: the script in the app's build/, jars copied there")
  void testClasspathSandboxed() throws Exception {
    net.blantz.gitagent.sandbox.FakeTart tart =
        net.blantz.gitagent.sandbox.FakeTart.in(Files.createDirectories(tmp.resolve("fake")));
    props.getSandbox().setEnabled(true);
    props.getSandbox().setTart(tart.command.toString());
    props.getSandbox().setStopTimeout(java.time.Duration.ofSeconds(10));
    AppGenerator g =
        new AppGenerator(
            git,
            props,
            new BuildVerifier(props, null, new net.blantz.gitagent.sandbox.TartSandbox(props)),
            GitFixture.model(p -> ""),
            GitFixture.model(p -> ""));
    Files.writeString(repo.toPath().resolve("gradlew"), "#!/bin/sh\n");

    assertThat(g.builds().testClasspath(repo)).isEmpty();

    // Written for the run, removed after it.
    assertThat(repo.toPath().resolve(AppBuild.SANDBOX_CLASSPATH_DIR + "/classpath.gradle"))
        .doesNotExist();
    assertThat(repo.toPath().resolve(AppBuild.SANDBOX_CLASSPATH_DIR)).isDirectory();
    assertThat(tart.calls())
        .anyMatch(
            c ->
                c.contains(
                    "--init-script '"
                        + AppBuild.SANDBOX_CLASSPATH_DIR
                        + "/classpath.gradle' gitAgentClasspath -PgitAgentCopyTo="
                        + AppBuild.SANDBOX_CLASSPATH_DIR
                        + "/jars"));
  }

  @Test
  @DisplayName("no files named → stops after one round, still failing")
  void nothingToFix() {
    props.getCreateApp().setMobileBuildCommand("exit 1");
    BuildOutcome out =
        generator(p -> "I don't know", p -> "")
            .buildAndRepair(spec(AppType.REACT_NATIVE, ""), "", repo, files);
    assertThat(out.result().status()).isEqualTo(BuildVerifier.Status.FAILED);
    assertThat(out.rounds()).isEqualTo(1);
    assertThat(out.report())
        .isEqualTo(
            "**Build check:** FAILED — see build output below after 1 repair round  \n\n"
                + "Repair rounds:\n"
                + "- first build: compiles; a build step fails\n"
                + "- round 1: no file to change; stopped\n");
  }

  @Test
  @DisplayName("rounds run out; blank coder answers touch nothing")
  void roundsRunOut() {
    props.getCreateApp().setBackendBuildCommand("exit 1");
    props.getCreateApp().setRepairRounds(2);
    BuildOutcome out =
        generator(p -> "1. x.txt — fix", p -> "")
            .buildAndRepair(spec(AppType.BACKEND, ""), "", repo, files);
    assertThat(out.rounds()).isEqualTo(2);
    assertThat(out.touched()).isEmpty();
    assertThat(out.report()).contains("after 2 repair rounds  \n");
  }

  @Test
  @DisplayName("extra-path goes in front of PATH")
  void extraPath() throws Exception {
    Path bin = Files.createDirectories(tmp.resolve("bin"));
    Path tool = Files.writeString(bin.resolve("only-here"), "#!/bin/sh\nexit 0\n");
    assertThat(tool.toFile().setExecutable(true)).isTrue();
    props.getCreateApp().setExtraPath(" " + bin + " ");
    props.getCreateApp().setBackendBuildCommand("only-here");
    assertThat(
            generator(p -> "", p -> "")
                .buildAndRepair(spec(AppType.BACKEND, ""), "", repo, files)
                .result()
                .status())
        .isEqualTo(BuildVerifier.Status.PASSED);
    props.getCreateApp().setExtraPath(null);
    props.getCreateApp().setRepairRounds(0);
    assertThat(
            generator(p -> "", p -> "")
                .buildAndRepair(spec(AppType.BACKEND, ""), "", repo, files)
                .result()
                .status())
        .isEqualTo(BuildVerifier.Status.FAILED);
  }
}

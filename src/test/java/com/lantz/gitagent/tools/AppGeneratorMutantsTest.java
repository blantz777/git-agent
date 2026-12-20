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
package com.lantz.gitagent.tools;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lantz.gitagent.GitFixture;
import com.lantz.gitagent.config.GitAgentProperties;
import com.lantz.gitagent.git.GitRunner;
import com.lantz.gitagent.status.RunRecords;
import com.lantz.gitagent.tools.AppGenerator.BuildOutcome;
import com.lantz.gitagent.tools.AppGenerator.Spec;
import com.lantz.gitagent.tools.BuildVerifier.Result;
import com.lantz.gitagent.tools.BuildVerifier.Status;
import com.lantz.gitagent.tools.CreateAppTool.AppType;
import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Pins what {@link AppGenerator}'s other tests left unasserted (found by mutation testing). */
@DisplayName("AppGenerator mutation-pinned behaviour")
class AppGeneratorMutantsTest {

  @TempDir Path tmp;
  GitAgentProperties props;
  GitRunner git;
  File repo;
  Map<String, String> files;
  Function<File, Result> script = d -> new Result(Status.PASSED, "ok");
  final List<String> commands = new CopyOnWriteArrayList<>();

  private static final String SETUP_ERROR = "npm error code ETARGET";
  private static final String COVERAGE_SHORT =
      "ERROR: Coverage for lines (40%) does not meet global threshold (60%)";
  private static final String COVERAGE_BETTER =
      "ERROR: Coverage for lines (50%) does not meet global threshold (60%)";

  private final class Verifier extends BuildVerifier {
    Verifier() {
      super(props);
    }

    @Override
    public Result run(File treeDir, String command, Duration timeout, Map<String, String> env) {
      commands.add(command);
      return script.apply(treeDir);
    }
  }

  @BeforeEach
  void setUp() throws IOException {
    props = new GitAgentProperties();
    props.setWorkspace(tmp.resolve("ws").toString());
    props.getCreateApp().setExtraPath("");
    git = new GitRunner(props);
    repo = tmp.resolve("app").toFile();
    Files.createDirectories(repo.toPath());
    files = new LinkedHashMap<>();
  }

  private AppGenerator generator(
      Function<String, String> planner,
      Function<String, String> coder,
      Function<String, String> repairCoder) {
    return new AppGenerator(
        git,
        props,
        new Verifier(),
        GitFixture.model(planner),
        GitFixture.model(coder),
        GitFixture.model(repairCoder),
        GitFixture.model(p -> "escalation must not run"));
  }

  private AppGenerator generator() {
    return generator(p -> "", p -> "", p -> "");
  }

  private static Spec web() {
    return new Spec("A shop", "shop-web", AppType.REACT, 8180, "", null);
  }

  private void put(String path, String content) {
    files.put(path, content);
    AppGenerator.writeFiles(Map.of(path, content), repo);
  }

  private static String read(File dir, String path) {
    Path p = dir.toPath().resolve(path);
    try {
      return Files.isRegularFile(p) ? Files.readString(p) : null;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static Result failed(String output) {
    return new Result(Status.FAILED, output);
  }

  // ── Stack notes and CRUD files ────────────────────────────────────────────

  @Test
  @DisplayName("techNotes end with the note on the files git-agent writes itself")
  void techNotesScaffold() {
    AppGenerator g = generator();
    for (AppType type : AppType.values()) {
      assertThat(g.techNotes(type, 9001, "com.example.shop"))
          .contains(" Already written for you (do not list or rewrite them): ");
    }
  }

  @Test
  @DisplayName("a backend's CRUD files hold the scaffold's application.properties and the CRUD's")
  void crudProperties() {
    DomainModel model = DomainModel.parse(DomainModelTest.TASKS);
    Spec api = new Spec("Tasks", "shop-api", AppType.BACKEND, 8180, "", "com.example.shop", model);
    assertThat(generator().crudFiles(api).get("src/main/resources/application.properties"))
        .contains("server.port=8180")
        .endsWith(CrudBackend.PROPERTIES);
  }

  // ── Text helpers ──────────────────────────────────────────────────────────

  @Test
  @DisplayName("a second package line is cut only from a Java file")
  void packageOnlyInJava() {
    String kotlin = "package a\n\nclass A\npackage b\nx";
    assertThat(AppGenerator.singleFile("A.kt", kotlin)).isEqualTo(kotlin);
    assertThat(AppGenerator.singleFile("A.java", kotlin)).isEqualTo("package a\n\nclass A");
  }

  @Test
  @DisplayName("blank, comment and tag lines between imports are not code")
  void importsSeparatedByNonCode() {
    String between =
        "import a from 'a';\n\n// c\n/* c */\n* c\n}\nimport b from 'b';\nexport const x = 1;";
    assertThat(AppGenerator.singleFile("src/a.ts", between)).isEqualTo(between);
    String tag = "import a from 'a';\n</thinking>\nimport b from 'b';\nexport const x = 1;";
    assertThat(AppGenerator.singleFile("src/a.ts", tag)).isEqualTo(tag);
    String directive = "import a from 'a';\n'use strict';\nimport b from 'b';";
    assertThat(AppGenerator.singleFile("src/a.ts", directive)).isEqualTo(directive);
    String code = "import a from 'a';\nconst x = a;\nimport b from 'b';";
    assertThat(AppGenerator.singleFile("src/a.ts", code))
        .isEqualTo("import a from 'a';\nconst x = a;");
  }

  @Test
  @DisplayName("an import after code only starts another copy in a script, not in Java")
  void javaImportAfterCode() {
    String java = "package a;\n\nimport b.B;\nclass A {}\nimport c.C;";
    assertThat(AppGenerator.singleFile("A.java", java)).isEqualTo(java);
  }

  @Test
  @DisplayName("a plan line names a file only with a dot or folder in it, or a known bare name")
  void planPathsLookLikeFiles() {
    assertThat(
            AppGenerator.parsePlanPaths(
                "1. notes — x\n2. Makefile — y\n3. a.txt\n4. d/e — z\n5. dir/ — f"))
        .containsExactly("Makefile", "a.txt", "d/e");
  }

  @Test
  @DisplayName("a blank hint names no file, even a file whose name is blank")
  void blankHintMentionsNothing() {
    Map<String, String> all = new LinkedHashMap<>();
    all.put("   .txt", "spaces");
    all.put("b.txt", "bee");
    String out = AppGenerator.filesContext(all, "none", 10_000, "    ");
    assertThat(out.indexOf(AppGenerator.FILE_MARKER + "b.txt"))
        .isPositive()
        .isLessThan(out.indexOf(AppGenerator.FILE_MARKER + "   .txt"));
  }

  @Test
  @DisplayName("readBackJava reads back only Java files, and leaves one missing on disk as it is")
  void readBackOnlyJava() {
    AppGenerator.writeFiles(Map.of("src/a.ts", "disk", "src/A.java", "disk java"), repo);
    Map<String, String> held = new LinkedHashMap<>();
    held.put("src/a.ts", "held");
    held.put("src/A.java", "held java");
    held.put("src/Gone.java", "gone");
    AppGenerator.readBackJava(repo, held);
    assertThat(held.get("src/a.ts")).isEqualTo("held");
    assertThat(held.get("src/A.java")).startsWith("disk java");
    assertThat(held.get("src/Gone.java")).isEqualTo("gone");
  }

  @Test
  @DisplayName("readFiles leaves out the provided files and lock files in any folder")
  void readFilesSkips() throws IOException {
    Path r = repo.toPath();
    GitFixture.write(repo, "gradlew", "#!/bin/sh");
    GitFixture.write(repo, "gradle/wrapper/gradle-wrapper.properties", "x=1");
    GitFixture.write(repo, "web/yarn.lock", "lock");
    GitFixture.write(repo, "src/a.ts", "const a = 1;");
    git.run(repo, "init", "--quiet", "-b", "main");
    git.run(
        repo,
        "add",
        "gradlew",
        "gradle/wrapper/gradle-wrapper.properties",
        "web/yarn.lock",
        "src/a.ts");
    assertThat(Files.exists(r.resolve("src/a.ts"))).isTrue();
    assertThat(generator().readFiles(repo)).containsOnlyKeys("src/a.ts");
  }

  // ── scriptOutline ─────────────────────────────────────────────────────────

  @Test
  @DisplayName("scriptOutline skips comment lines whole, even a doc line that closes a brace")
  void outlineCommentsSkipped() {
    for (String comment : List.of("  * }", "  /* } */")) {
      assertThat(
              AppGenerator.scriptOutline(
                  "export interface A {\n  x: number;\n" + comment + "\n}\nexport const b = 1;"))
          .containsExactly("export interface A", "  x: number;", "export const b = 1;");
    }
  }

  @Test
  @DisplayName("scriptOutline lists the keys of the returned object, not of a nested return")
  void outlineNestedReturn() {
    String hook =
        "export function useX() {\n  return {\n    a,\n    load: () => {\n      return { x };\n"
            + "    },\n  };\n}";
    assertThat(AppGenerator.scriptOutline(hook))
        .containsExactly("export function useX()", "  returns { a, load }");
  }

  @Test
  @DisplayName("scriptOutline keeps the returned keys through the statements after the return")
  void outlineReturnThenStatement() {
    assertThat(
            AppGenerator.scriptOutline(
                "export function f() {\n  return { a, b };\n  const z = 1;\n}"))
        .containsExactly("export function f()", "  returns { a, b }");
  }

  @Test
  @DisplayName("scriptOutline: a function whose opening line ends in a comment's ';' is still open")
  void outlineCommentSemicolon() {
    String hook = "export function f() { // ok;\n  return {\n    a,\n    b,\n  };\n}";
    assertThat(AppGenerator.scriptOutline(hook))
        .containsExactly("export function f() { // ok;", "  returns { a, b }");
  }

  @Test
  @DisplayName("scriptOutline: a function closed on its line stays the one whose return is read")
  void outlineOneLineFunction() {
    // Pinned as it is: the next block's return is listed under the one-line function.
    assertThat(
            AppGenerator.scriptOutline(
                "export function f() {}\nhelper(() => {\n  return { a, b };\n});"))
        .containsExactly("export function f() {}", "  returns { a, b }");
  }

  // ── Fixing a file ─────────────────────────────────────────────────────────

  // ── Metering and the run record ───────────────────────────────────────────

  @Test
  @DisplayName("buildAndRepair puts the build's outcome in the run's record")
  void buildOutcomeRecorded() throws Exception {
    Path root = tmp.resolve("runs");
    RunRecords records = new RunRecords(root, Duration.ofDays(1), Clock.systemUTC());
    AppGenerator g = generator();
    records.record(1, "create_app", Map.of(), () -> g.buildAndRepair(web(), "plan", repo, files));
    Path dir;
    try (var dirs = Files.list(root)) {
      dir = dirs.findFirst().orElseThrow();
    }
    assertThat(
            new ObjectMapper()
                .readTree(dir.resolve("run.json").toFile())
                .path("build_outcome")
                .asText())
        .isEqualTo("PASSED");
  }

  // ── The repair loop's coverage rounds ─────────────────────────────────────

  private void twoPages() {
    put("src/pages/RolesPage.tsx", "export function RolesPage() { return 1; }");
    put("src/pages/TeamPage.tsx", "export function TeamPage() { return 2; }");
    props.getCreateApp().setRepairRounds(1);
  }

  @Test
  @DisplayName("a coverage round that gains is kept whole even if the output names a test")
  void coverageGainKeepsEverything() {
    twoPages();
    script =
        d ->
            read(d, "src/pages/TeamPage.test.tsx") != null
                ? failed(COVERAGE_BETTER + "\nError: TeamPage.test.tsx did not run")
                : failed(COVERAGE_SHORT);
    BuildOutcome out =
        generator(p -> "planner must not run", p -> "", p -> "it('works', () => {});")
            .buildAndRepair(web(), "plan", repo, files);
    assertThat(commands).hasSize(2);
    assertThat(files).containsKeys("src/pages/RolesPage.test.tsx", "src/pages/TeamPage.test.tsx");
    assertThat(out.notes().get(1)).contains("coverage is 10 points short").doesNotContain("kept");
  }

  @Test
  @DisplayName("a coverage round that gains keeps its failing cases when it isn't worse")
  void coverageGainKeepsCases() {
    put("src/pages/RolesPage.tsx", "export function RolesPage() { return 1; }");
    props.getCreateApp().setRepairRounds(1);
    script =
        d ->
            read(d, "src/pages/RolesPage.test.tsx") != null
                ? failed(COVERAGE_BETTER + "\n  ● RolesPage › breaks")
                : failed(COVERAGE_SHORT);
    BuildOutcome out =
        generator(
                p -> "planner must not run",
                p -> "",
                p -> "it('renders', () => {});\nit('breaks', () => { f(); });\n")
            .buildAndRepair(web(), "plan", repo, files);
    assertThat(commands).hasSize(2);
    assertThat(files.get("src/pages/RolesPage.test.tsx")).contains("breaks");
    assertThat(out.notes().get(1)).doesNotContain("dropped");
  }

  @Test
  @DisplayName("a worse coverage round's note describes its own build, not a retry's")
  void worseCoverageRoundNoteIsItsOwn() {
    twoPages();
    script =
        d -> {
          if (read(d, "src/pages/TeamPage.test.tsx") != null) {
            return failed(" FAIL  src/pages/TeamPage.test.tsx > TeamPage > renders");
          }
          return read(d, "src/pages/RolesPage.test.tsx") != null
              ? failed(SETUP_ERROR)
              : failed(COVERAGE_SHORT);
        };
    BuildOutcome out =
        generator(p -> "planner must not run", p -> "", p -> "it('works', () => {});")
            .buildAndRepair(web(), "plan", repo, files);
    assertThat(out.notes().get(1))
        .contains("a later step fails")
        .doesNotContain("dependencies or build setup");
  }

  @Test
  @DisplayName("a worse coverage round with the failing cases dropped keeps its own note")
  void prunedCoverageRoundNoteIsItsOwn() {
    put("src/pages/RolesPage.tsx", "export function RolesPage() { return 1; }");
    props.getCreateApp().setRepairRounds(1);
    String test = "src/pages/RolesPage.test.tsx";
    script =
        d -> {
          String t = read(d, test);
          return t == null
              ? failed(COVERAGE_SHORT)
              : t.contains("breaks") ? failed("   × breaks 1015ms") : failed(SETUP_ERROR);
        };
    BuildOutcome out =
        generator(
                p -> "planner must not run",
                p -> "",
                p -> "it('renders', () => {});\nit('breaks', () => { f(); });\n")
            .buildAndRepair(web(), "plan", repo, files);
    assertThat(out.notes().get(1))
        .contains("a later step fails")
        .doesNotContain("dependencies or build setup");
  }

  // ── Interruption ──────────────────────────────────────────────────────────

  @Test
  @DisplayName("an interrupt while two candidates are written is passed on")
  void interruptedBestOfTwo() {
    put("src/a.ts", "x");
    props.getCreateApp().setRepairRounds(2);
    props.getCreateApp().setEscalate(false);
    props.getCreateApp().setStallRounds(0);
    props.getCreateApp().setDropFailingTests(false);
    script =
        d ->
            read(d, "src/a.ts").contains("worse")
                ? failed(SETUP_ERROR)
                : failed("src/a.ts(1,1): error TS2304: bad");
    Thread main = Thread.currentThread();
    AtomicInteger repairs = new AtomicInteger();
    AppGenerator g =
        generator(
            p -> "1. src/a.ts — fix",
            p -> "const worse = 1;",
            p -> {
              if (repairs.incrementAndGet() == 1) {
                return "const worse = 0;";
              }
              main.interrupt();
              try {
                Thread.sleep(300);
              } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
              }
              return "const worse = 2;";
            });
    assertThatThrownBy(() -> g.buildAndRepair(web(), "plan", repo, files))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("Interrupted while writing repairs");
    assertThat(Thread.interrupted()).isTrue();
  }
}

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

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lantz.gitagent.GitFixture;
import com.lantz.gitagent.config.GitAgentProperties;
import com.lantz.gitagent.git.GitRunner;
import com.lantz.gitagent.status.RepairCounts;
import com.lantz.gitagent.tools.AppGenerator.Action;
import com.lantz.gitagent.tools.AppGenerator.BuildOutcome;
import com.lantz.gitagent.tools.AppGenerator.Spec;
import com.lantz.gitagent.tools.BuildVerifier.Result;
import com.lantz.gitagent.tools.BuildVerifier.Status;
import com.lantz.gitagent.tools.CreateAppTool.AppType;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The build-and-repair loop of {@link AppGenerator} against a scripted build: each build's result
 * is a function of the repo's files on disk, so every round, trial and retry is counted exactly.
 */
@DisplayName("AppGenerator repair loop")
class AppGeneratorRepairTest {

  @TempDir Path tmp;
  GitAgentProperties props;
  GitRunner git;
  File repo;
  Map<String, String> files;
  FakeVerifier verifier;
  final List<String> plannerPrompts = new CopyOnWriteArrayList<>();
  final List<String> coderPrompts = new CopyOnWriteArrayList<>();
  final List<String> repairPrompts = new CopyOnWriteArrayList<>();
  final List<String> escalationPrompts = new CopyOnWriteArrayList<>();

  private static final String TS_ERROR = "src/a.ts(1,1): error TS2304: bad";
  private static final String SETUP_ERROR = "npm error code ETARGET";
  private static final String COVERAGE_SHORT =
      "ERROR: Coverage for lines (40%) does not meet global threshold (60%)";

  /** A build verifier whose builds are scripted from the repo's files; it records every run. */
  static final class FakeVerifier extends BuildVerifier {
    final List<String> commands = new CopyOnWriteArrayList<>();
    final List<Map<String, String>> envs = new CopyOnWriteArrayList<>();
    Function<File, Result> script = d -> new Result(Status.PASSED, "ok");
    boolean sandbox;

    FakeVerifier(GitAgentProperties props) {
      super(props);
    }

    @Override
    public Result run(File treeDir, String command, Duration timeout, Map<String, String> env) {
      commands.add(command);
      envs.add(Map.copyOf(env));
      return script.apply(treeDir);
    }

    @Override
    public boolean sandboxed() {
      return sandbox;
    }
  }

  @BeforeEach
  void setUp() throws IOException {
    props = new GitAgentProperties();
    props.setWorkspace(tmp.resolve("ws").toString());
    props.getCreateApp().setExtraPath("");
    git = new GitRunner(props);
    verifier = new FakeVerifier(props);
    repo = tmp.resolve("app").toFile();
    Files.createDirectories(repo.toPath());
    files = new LinkedHashMap<>();
  }

  private static Function<String, String> recording(
      List<String> prompts, Function<String, String> answer) {
    return p -> {
      prompts.add(p);
      return answer.apply(p);
    };
  }

  private AppGenerator generator(
      Function<String, String> planner,
      Function<String, String> coder,
      Function<String, String> repairCoder,
      Function<String, String> escalation) {
    return new AppGenerator(
        git,
        props,
        verifier,
        GitFixture.model(recording(plannerPrompts, planner)),
        GitFixture.model(recording(coderPrompts, coder)),
        GitFixture.model(recording(repairPrompts, repairCoder)),
        GitFixture.model(recording(escalationPrompts, escalation)));
  }

  private AppGenerator generator(
      Function<String, String> planner, Function<String, String> repairCoder) {
    return generator(planner, p -> "", repairCoder, p -> "escalation must not run");
  }

  private static Spec web() {
    return new Spec("A shop", "shop-web", AppType.REACT, 8180, "", null);
  }

  private static Spec backend(String javaPackage) {
    return new Spec("A shop", "shop-api", AppType.BACKEND, 8180, "", javaPackage);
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

  private static Result passed() {
    return new Result(Status.PASSED, "BUILD SUCCESSFUL");
  }

  // ── Metering ──────────────────────────────────────────────────────────────

  @Test
  @DisplayName("buildAndRepair records the rounds and the elapsed time of the build")
  void meters() {
    SimpleMeterRegistry registry = new SimpleMeterRegistry();
    Metrics.addRegistry(registry);
    try {
      BuildOutcome out = generator(p -> "", p -> "").buildAndRepair(web(), "plan", repo, files);
      assertThat(out.result().status()).isEqualTo(Status.PASSED);
      DistributionSummary rounds =
          registry
              .find("gitagent.app.build.rounds")
              .tags("type", "react", "outcome", "passed")
              .summary();
      assertThat(rounds).isNotNull();
      assertThat(rounds.count()).isEqualTo(1);
      Timer duration =
          registry
              .find("gitagent.app.build.duration")
              .tags("type", "react", "outcome", "passed")
              .timer();
      assertThat(duration).isNotNull();
      assertThat(duration.count()).isEqualTo(1);
      assertThat(duration.totalTime(TimeUnit.SECONDS)).isLessThan(30.0);
    } finally {
      Metrics.removeRegistry(registry);
    }
  }

  // ── Commands and environment ──────────────────────────────────────────────

  @Test
  @DisplayName("an app in a frontend workspace builds with the workspace's install and core check")
  void workspaceCommand() throws IOException {
    Path ws = tmp.resolve("w");
    Files.createDirectories(ws.resolve(Workspace.CORE_DIR));
    File app = ws.resolve("apps/web").toFile();
    Files.createDirectories(app.toPath());
    String command = "npm install && npm run build";
    props.getCreateApp().setWebBuildCommand(command);
    AppGenerator g = generator(p -> "", p -> "");
    g.buildAndRepair(web(), "plan", app, files);
    assertThat(verifier.commands)
        .containsExactly(Workspace.inWorkspace(command, props.getCreateApp().isCoreCheck()));
    assertThat(verifier.commands.get(0)).isNotEqualTo(command);

    verifier.commands.clear();
    g.buildAndRepair(web(), "plan", repo, files);
    assertThat(verifier.commands).containsExactly(command);
  }

  @Test
  @DisplayName("checkLayer compiles with the workspace's command only inside a workspace")
  void checkLayerCommand() throws IOException {
    String command = "npm install && npx tsc --noEmit";
    props.getCreateApp().setWebLayerCheckCommand(command);
    props.getCreateApp().setLayerChecks(true);
    AppGenerator g = generator(p -> "", p -> "");
    LayerCheck.Outcome plain =
        g.checkLayer(web(), "plan", repo, files, List.of("src/a.ts"), Set.of());
    assertThat(plain.before()).isZero();
    assertThat(verifier.commands).containsExactly(command);

    Path ws = tmp.resolve("w");
    Files.createDirectories(ws.resolve(Workspace.CORE_DIR));
    File app = ws.resolve("apps/web").toFile();
    Files.createDirectories(app.toPath());
    verifier.commands.clear();
    g.checkLayer(web(), "plan", app, files, List.of("src/a.ts"), Set.of());
    assertThat(verifier.commands).containsExactly(Workspace.inWorkspace(command, false));
  }

  @Test
  @DisplayName("checkLayer: a passing compile reports nothing, a failed one without output too")
  void checkLayerCompile() {
    props.getCreateApp().setLayerChecks(true);
    props.getCreateApp().setLayerCheckAttempts(1);
    AppGenerator g = generator(p -> "", p -> "const a = 1;");
    put("src/a.ts", "const a = BAD;");
    // A passing compile's output isn't read for errors, whatever it says.
    verifier.script = d -> new Result(Status.PASSED, "src/a.ts(1,1): error TS2304: bad");
    LayerCheck.Outcome ok = g.checkLayer(web(), "plan", repo, files, List.of("src/a.ts"), Set.of());
    assertThat(ok.before()).isZero();
    assertThat(ok.after()).isZero();
    assertThat(repairPrompts).isEmpty();
    // A failure with no output has no errors to count.
    verifier.script = d -> new Result(Status.FAILED, null);
    LayerCheck.Outcome none =
        g.checkLayer(web(), "plan", repo, files, List.of("src/a.ts"), Set.of());
    assertThat(none.before()).isZero();
    assertThat(repairPrompts).isEmpty();
  }

  @Test
  @DisplayName("checkLayer reads back the Java files its compile reformatted")
  void checkLayerReadsBack() {
    props.getCreateApp().setLayerChecks(true);
    String path = "src/main/java/p/A.java";
    put(path, "class A {}");
    verifier.script =
        d -> {
          AppGenerator.writeFiles(Map.of(path, "class A {\n}"), d);
          return passed();
        };
    generator(p -> "", p -> "")
        .checkLayer(backend(null), "plan", repo, files, List.of(path), Set.of());
    assertThat(files.get(path)).isEqualTo("class A {\n}\n");
  }

  @Test
  @DisplayName("builds get the quiet test output; PATH only when extra-path is set")
  void buildEnvironment() {
    AppGenerator g = generator(p -> "", p -> "");
    g.buildWithoutModel(web(), repo, files);
    assertThat(verifier.envs.get(0)).isEqualTo(AppGenerator.QUIET_TEST_OUTPUT);
    props.getCreateApp().setExtraPath("  /opt/tools/bin ");
    g.buildWithoutModel(web(), repo, files);
    assertThat(verifier.envs.get(1).get("PATH")).startsWith("/opt/tools/bin" + File.pathSeparator);
    assertThat(verifier.envs.get(1)).containsAllEntriesOf(AppGenerator.QUIET_TEST_OUTPUT);
  }

  // ── testClasspath ─────────────────────────────────────────────────────────

  @Test
  @DisplayName("testClasspath: no wrapper → no build; on the host a temp init script, no copies")
  void testClasspathOnHost() throws IOException {
    AppGenerator g = generator(p -> "", p -> "");
    assertThat(g.testClasspath(repo)).isEmpty();
    assertThat(verifier.commands).isEmpty();

    Files.writeString(repo.toPath().resolve("gradlew"), "#!/bin/sh\n");
    verifier.script = d -> new Result(Status.PASSED, "CP /lib/a.jar\nnoise\nCP  /lib/b \n");
    assertThat(g.testClasspath(repo)).containsExactly(new File("/lib/a.jar"), new File("/lib/b"));
    assertThat(verifier.commands).hasSize(1);
    String command = verifier.commands.get(0);
    assertThat(command)
        .startsWith("./gradlew -q --console=plain --init-script '")
        .endsWith(".gradle' gitAgentClasspath")
        .doesNotContain(AppGenerator.SANDBOX_CLASSPATH_DIR)
        .doesNotContain("-PgitAgentCopyTo");
  }

  @Test
  @DisplayName("testClasspath in the sandbox: the script inside the app's build/, jars copied")
  void testClasspathSandboxed() throws IOException {
    verifier.sandbox = true;
    Files.writeString(repo.toPath().resolve("gradlew"), "#!/bin/sh\n");
    AtomicReference<String> script = new AtomicReference<>();
    verifier.script =
        d -> {
          script.set(read(d, AppGenerator.SANDBOX_CLASSPATH_DIR + "/classpath.gradle"));
          return new Result(Status.PASSED, "CP build/git-agent-classpath/jars/0-a.jar");
        };
    List<File> cp = generator(p -> "", p -> "").testClasspath(repo);
    assertThat(cp).containsExactly(new File("build/git-agent-classpath/jars/0-a.jar"));
    assertThat(verifier.commands)
        .containsExactly(
            "./gradlew -q --console=plain --init-script"
                + " 'build/git-agent-classpath/classpath.gradle' gitAgentClasspath"
                + " -PgitAgentCopyTo=build/git-agent-classpath/jars");
    assertThat(script.get()).contains("gitAgentClasspath").contains("gitAgentCopyTo");
    assertThat(repo.toPath().resolve(AppGenerator.SANDBOX_CLASSPATH_DIR + "/classpath.gradle"))
        .doesNotExist();
  }

  // ── The repair loop ───────────────────────────────────────────────────────

  @Test
  @DisplayName("the repair budget is spent only once more than its minutes have passed")
  void budgetBoundary() {
    put("src/a.ts", "x");
    props.getCreateApp().setRepairRounds(2);
    props.getCreateApp().setStallRounds(0);
    props.getCreateApp().setRepairMinutes(1);
    verifier.script = d -> failed(TS_ERROR);
    AtomicInteger n = new AtomicInteger();
    AppGenerator g =
        generator(p -> "1. src/a.ts — fix", p -> "const y = " + n.incrementAndGet() + ";");
    AtomicInteger looks = new AtomicInteger();
    // The start, then exactly one minute later at every look: not over the budget.
    g.setClock(() -> looks.getAndIncrement() == 0 ? 0L : 60_000L);
    BuildOutcome out = g.buildAndRepair(web(), "plan", repo, files);
    assertThat(out.rounds()).isEqualTo(2);
    assertThat(out.notes()).noneMatch(note -> note.contains("budget"));
  }

  @Test
  @DisplayName("a test that uses a missing class of the app's is code to write: the planner runs")
  void missingClassIsNotTestsOnly() {
    String test = "src/test/java/com/example/shop/FooTest.java";
    put(test, "class FooTest {}");
    props.getCreateApp().setRepairRounds(1);
    verifier.script =
        d ->
            failed(
                "/r/"
                    + test
                    + ":3: error: cannot find symbol\n"
                    + "  symbol:   class Thing\n"
                    + "  location: package com.example.shop.model\n");
    BuildOutcome out =
        generator(p -> "nothing to do", p -> "")
            .buildAndRepair(backend("com.example.shop"), "plan", repo, files);
    assertThat(plannerPrompts).hasSize(1);
    assertThat(out.notes().get(1)).isEqualTo("round 1 (2 files): no file changed");
    assertThat(repairPrompts.get(0))
        .contains(
            "Write the complete corrected content of: src/main/java/com/example/shop/model/Thing.java");
  }

  @Test
  @DisplayName("the first round never escalates, and a stuck round doesn't when escalation is off")
  void escalationOnlyWhenStuckAndOn() {
    put("src/a.ts", "x");
    props.getCreateApp().setRepairRounds(2);
    props.getCreateApp().setBestOfTwo(false);
    props.getCreateApp().setEscalate(false);
    verifier.script =
        d -> "worse".equals(read(d, "src/a.ts").strip()) ? failed(SETUP_ERROR) : failed(TS_ERROR);
    BuildOutcome out =
        generator(p -> "1. src/a.ts — fix", p -> "", p -> "worse", p -> "1. src/a.ts — escalated")
            .buildAndRepair(web(), "plan", repo, files);
    assertThat(escalationPrompts).isEmpty();
    assertThat(plannerPrompts).hasSize(2);
    assertThat(out.notes()).noneMatch(note -> note.contains("escalated"));

    // Escalation on: only the round after the undone one asks the escalation model.
    plannerPrompts.clear();
    props.getCreateApp().setEscalate(true);
    files.put("src/a.ts", "x");
    AppGenerator.writeFiles(Map.of("src/a.ts", "x"), repo);
    BuildOutcome on =
        generator(p -> "1. src/a.ts — fix", p -> "", p -> "worse", p -> "1. src/a.ts — escalated")
            .buildAndRepair(web(), "plan", repo, files);
    assertThat(plannerPrompts).hasSize(1);
    assertThat(escalationPrompts).hasSize(1);
    assertThat(on.notes().get(2)).startsWith("round 2 (1 file; escalated diagnosis): ");
  }

  @Test
  @DisplayName("a stuck tests-only round doesn't escalate; its note says tests only")
  void stuckTestsOnlyRound() {
    String test = "src/a.test.ts";
    put(test, "it('a', () => {});");
    props.getCreateApp().setRepairRounds(2);
    props.getCreateApp().setBestOfTwo(false);
    props.getCreateApp().setStallRounds(0);
    props.getCreateApp().setDropFailingTests(false);
    verifier.script =
        d ->
            read(d, test).contains("worse")
                ? failed(SETUP_ERROR)
                : failed("src/a.test.ts(1,1): error TS2304: bad");
    BuildOutcome out =
        generator(p -> "planner must not run", p -> "", p -> "worse();", p -> "1. x — no")
            .buildAndRepair(web(), "plan", repo, files);
    assertThat(plannerPrompts).isEmpty();
    assertThat(escalationPrompts).isEmpty();
    assertThat(out.notes())
        .containsExactly(
            "first build: only tests don't compile, 1 error line — `src/a.test.ts(1,1): error"
                + " TS2304: bad`",
            "round 1 (tests only, 1 file): dependencies or build setup fail, 1 error line —"
                + " `npm error code ETARGET` — worse, so undone (back to: only tests don't compile,"
                + " 1 error line)",
            "round 2 (tests only, 1 file): dependencies or build setup fail, 1 error line —"
                + " `npm error code ETARGET` — worse, so undone (back to: only tests don't compile,"
                + " 1 error line)");
  }

  @Test
  @DisplayName("a first tests-only round fixes only the tests, not the code they stop in")
  void firstTestsOnlyRoundKeepsTheCode() {
    String test = "src/test/java/p/FooTest.java";
    String service = "src/main/java/p/FooService.java";
    put(test, "class FooTest { FooService s; }");
    put(service, "class FooService { int run() { return 0; } }");
    props.getCreateApp().setRepairRounds(1);
    props.getCreateApp().setDropFailingTests(false);
    verifier.script =
        d ->
            failed(
                "/r/"
                    + test
                    + ":3: error: Strict stubbing argument mismatch"
                    + " (at p.FooService.run(FooService.java:7))");
    BuildOutcome out =
        generator(p -> "planner must not run", p -> "class FooTest { FooService t; }")
            .buildAndRepair(backend("p"), "plan", repo, files);
    assertThat(repairPrompts).hasSize(1);
    assertThat(repairPrompts.get(0)).doesNotContain("the failing tests stop in this code");
    assertThat(files.get(service).strip())
        .isEqualTo("class FooService { int run() { return 0; } }");
    assertThat(out.notes().get(1)).startsWith("round 1 (tests only, 1 file): ");
  }

  @Test
  @DisplayName("best of two: the repair coder's better repair wins over the plain coder's")
  void bestOfTwoRepairCoderWins() {
    put("src/a.ts", "x");
    props.getCreateApp().setRepairRounds(2);
    props.getCreateApp().setEscalate(false);
    verifier.script =
        d -> {
          String a = read(d, "src/a.ts");
          return a.contains("fixed")
              ? passed()
              : a.contains("worse") ? failed(SETUP_ERROR) : failed(TS_ERROR);
        };
    AtomicInteger repairs = new AtomicInteger();
    BuildOutcome out =
        generator(
                p -> "1. src/a.ts — fix",
                p -> "const worse = 1;",
                p -> repairs.incrementAndGet() == 1 ? "const worse = 0;" : "const fixed = 1;",
                p -> "")
            .buildAndRepair(web(), "plan", repo, files);
    assertThat(out.result().status()).isEqualTo(Status.PASSED);
    assertThat(files.get("src/a.ts")).isEqualTo("const fixed = 1;");
    assertThat(out.notes().get(2)).isEqualTo("round 2 (1 file; best of 2: repair coder): passes");
  }

  @Test
  @DisplayName("best of two: the plain coder's better repair replaces the repair coder's")
  void bestOfTwoPlainCoderWins() {
    put("src/a.ts", "x");
    props.getCreateApp().setRepairRounds(2);
    props.getCreateApp().setEscalate(false);
    verifier.script =
        d -> {
          String a = read(d, "src/a.ts");
          return a.contains("fixed")
              ? passed()
              : a.contains("worse") ? failed(SETUP_ERROR) : failed(TS_ERROR);
        };
    BuildOutcome out =
        generator(
                p -> "1. src/a.ts — fix", p -> "const fixed = 1;", p -> "const worse = 0;", p -> "")
            .buildAndRepair(web(), "plan", repo, files);
    assertThat(out.result().status()).isEqualTo(Status.PASSED);
    assertThat(out.notes().get(2)).isEqualTo("round 2 (1 file; best of 2: plain coder): passes");
  }

  @Test
  @DisplayName("best of two: a candidate that changes nothing is no trial")
  void bestOfTwoEmptyCandidate() {
    put("src/a.ts", "x");
    props.getCreateApp().setRepairRounds(2);
    props.getCreateApp().setEscalate(false);
    props.getCreateApp().setStallRounds(0);
    props.getCreateApp().setDropFailingTests(false);
    verifier.script =
        d -> read(d, "src/a.ts").contains("worse") ? failed(SETUP_ERROR) : failed(TS_ERROR);
    // The plain coder writes nothing; the repair coder's rewrite falls back to it only when blank.
    BuildOutcome out =
        generator(p -> "1. src/a.ts — fix", p -> "", p -> "const worse = 0;", p -> "")
            .buildAndRepair(web(), "plan", repo, files);
    assertThat(out.notes()).hasSize(3);
    assertThat(out.notes().get(2))
        .startsWith("round 2 (1 file; best of 2: repair coder): dependencies or build setup fail");
  }

  private void untestedPage() {
    put("src/pages/RolesPage.tsx", "export function RolesPage() { return 1; }");
  }

  @Test
  @DisplayName("a coverage round whose coders write nothing changes no file")
  void coverageRoundWritesNothing() {
    untestedPage();
    props.getCreateApp().setRepairRounds(1);
    verifier.script = d -> failed(COVERAGE_SHORT);
    BuildOutcome out =
        generator(p -> "planner must not run", p -> "").buildAndRepair(web(), "plan", repo, files);
    assertThat(out.result().status()).isEqualTo(Status.FAILED);
    assertThat(out.notes())
        .containsExactly(
            "first build: all tests pass; coverage is 20 points short — `ERROR: Coverage for lines"
                + " (40%) does not meet global threshold (60%)`",
            "round 1 (coverage, new tests: 1 file): no file changed");
  }

  @Test
  @DisplayName("a worse coverage round with no failing test named is undone without retries")
  void coverageRoundUndoneWithoutRetry() {
    untestedPage();
    props.getCreateApp().setRepairRounds(1);
    verifier.script =
        d ->
            read(d, "src/pages/RolesPage.test.tsx") == null
                ? failed(COVERAGE_SHORT)
                : failed(SETUP_ERROR);
    BuildOutcome out =
        generator(p -> "planner must not run", p -> "it('works', () => {});")
            .buildAndRepair(web(), "plan", repo, files);
    // The first build and the round's one trial; no retry of the same tests.
    assertThat(verifier.commands).hasSize(2);
    assertThat(out.notes().get(1))
        .isEqualTo(
            "round 1 (coverage, new tests: 1 file): dependencies or build setup fail, 1 error line"
                + " — `npm error code ETARGET` — worse, so undone (back to: all tests pass; coverage"
                + " is 20 points short)");
    assertThat(files).doesNotContainKey("src/pages/RolesPage.test.tsx");
  }

  @Test
  @DisplayName("a coverage round keeps the passing new tests only if that isn't worse either")
  void coverageRetryStillWorse() {
    untestedPage();
    put("src/pages/TeamPage.tsx", "export function TeamPage() { return 2; }");
    props.getCreateApp().setRepairRounds(1);
    verifier.script =
        d -> {
          if (read(d, "src/pages/TeamPage.test.tsx") != null) {
            return failed(" FAIL  src/pages/TeamPage.test.tsx > TeamPage > renders");
          }
          return read(d, "src/pages/RolesPage.test.tsx") != null
              ? failed(SETUP_ERROR)
              : failed(COVERAGE_SHORT);
        };
    BuildOutcome out =
        generator(p -> "planner must not run", p -> "it('works', () => {});")
            .buildAndRepair(web(), "plan", repo, files);
    assertThat(out.notes().get(1))
        .startsWith("round 1 (coverage, new tests: 2 files): ")
        .endsWith(" — worse, so undone (back to: all tests pass; coverage is 20 points short)")
        .doesNotContain("kept");
    assertThat(files)
        .doesNotContainKeys("src/pages/RolesPage.test.tsx", "src/pages/TeamPage.test.tsx");
  }

  @Test
  @DisplayName("a coverage round's new test without its failing cases is kept only if not worse")
  void coveragePrunedStillWorse() {
    untestedPage();
    props.getCreateApp().setRepairRounds(1);
    String test = "src/pages/RolesPage.test.tsx";
    verifier.script =
        d -> {
          String t = read(d, test);
          return t == null
              ? failed(COVERAGE_SHORT)
              : t.contains("breaks") ? failed("   × breaks 1015ms") : failed(SETUP_ERROR);
        };
    BuildOutcome out =
        generator(
                p -> "planner must not run",
                p -> "it('renders', () => {});\nit('breaks', () => { f(); });\n")
            .buildAndRepair(web(), "plan", repo, files);
    assertThat(out.notes().get(1))
        .startsWith("round 1 (coverage, new tests: 1 file): ")
        .endsWith(" — worse, so undone (back to: all tests pass; coverage is 20 points short)")
        .doesNotContain("dropped");
    assertThat(files).doesNotContainKey(test);
  }

  @Test
  @DisplayName("a round that improves the build resets the stall count")
  void improvementResetsStall() {
    put("src/a.ts", "x");
    props.getCreateApp().setRepairRounds(3);
    props.getCreateApp().setStallRounds(1);
    verifier.script =
        d -> {
          String a = read(d, "src/a.ts");
          return a.contains("v2")
              ? passed()
              : a.contains("v1")
                  ? failed(TS_ERROR)
                  : failed(TS_ERROR + "\nsrc/a.ts(2,1): error TS2304: worse");
        };
    AtomicInteger n = new AtomicInteger();
    BuildOutcome out =
        generator(p -> "1. src/a.ts — fix", p -> "const v" + n.incrementAndGet() + " = 1;")
            .buildAndRepair(web(), "plan", repo, files);
    assertThat(out.result().status()).isEqualTo(Status.PASSED);
    assertThat(out.rounds()).isEqualTo(2);
  }

  private static final String JSON_PATH_TEST =
      "class ATest {\n  void t() {\n    m.andExpect(jsonPath(\"$.min\", is(5.5d)));\n  }\n}\n";

  private void jsonPathBuild(String test) {
    verifier.script =
        d -> {
          String t = read(d, test);
          if (t.contains("value(5.5d)")) {
            return passed();
          }
          String one = "/r/" + test + ":1: error: x";
          return t.contains("jsonPath")
              ? failed(one)
              : failed(one + "\n/r/" + test + ":2: error: y");
        };
  }

  @Test
  @DisplayName("a last round that improved still gets the fixes without a model")
  void fixesAfterAnImprovingLastRound() {
    String test = "src/test/java/p/ATest.java";
    put(test, "class ATest {}");
    props.getCreateApp().setRepairRounds(1);
    jsonPathBuild(test);
    BuildOutcome out =
        generator(p -> "planner must not run", p -> JSON_PATH_TEST)
            .buildAndRepair(backend("p"), "plan", repo, files);
    assertThat(out.result().status()).isEqualTo(Status.PASSED);
    assertThat(out.notes().get(out.notes().size() - 1))
        .startsWith("after round 1, fixed without a model (" + test + ": compares 1 decimal");
  }

  @Test
  @DisplayName("rounds stopped early without a stall get no fixes without a model afterwards")
  void noFixesAfterABudgetStop() {
    String test = "src/test/java/p/ATest.java";
    put(test, "class ATest {}");
    props.getCreateApp().setRepairRounds(3);
    props.getCreateApp().setStallRounds(0);
    props.getCreateApp().setRepairMinutes(1);
    props.getCreateApp().setDropFailingTests(false);
    jsonPathBuild(test);
    AppGenerator g = generator(p -> "planner must not run", p -> JSON_PATH_TEST);
    AtomicInteger looks = new AtomicInteger();
    g.setClock(() -> looks.getAndIncrement() == 0 ? 0L : 120_000L);
    BuildOutcome out = g.buildAndRepair(backend("p"), "plan", repo, files);
    assertThat(out.result().status()).isEqualTo(Status.FAILED);
    assertThat(out.rounds()).isEqualTo(1);
    assertThat(out.notes().get(out.notes().size() - 1))
        .isEqualTo("stopped after round 1: the 1-minute repair budget ran out");
  }

  // ── Dropping unfixed cases ────────────────────────────────────────────────

  private static final String HANGS = "it('renders', () => {});\nit('hangs', () => { wait(); });\n";

  @Test
  @DisplayName("with no repair rounds, failing cases are not dropped")
  void noDropWithoutRounds() {
    String test = "src/pages/RolesPage.test.tsx";
    put(test, HANGS);
    props.getCreateApp().setRepairRounds(0);
    verifier.script =
        d ->
            read(d, test).contains("hangs")
                ? failed("FAIL " + test + "\n  ● RolesPage › hangs")
                : passed();
    BuildOutcome out = generator(p -> "", p -> "").buildAndRepair(web(), "plan", repo, files);
    assertThat(out.result().status()).isEqualTo(Status.FAILED);
    assertThat(files.get(test)).isEqualTo(HANGS);
    assertThat(out.notes()).noneMatch(n -> n.contains("dropped"));
  }

  @Test
  @DisplayName("dropped cases count as touched, after rounds that changed nothing")
  void droppedCasesAreTouched() {
    String test = "src/pages/RolesPage.test.tsx";
    put(test, HANGS);
    props.getCreateApp().setRepairRounds(1);
    verifier.script =
        d ->
            read(d, test).contains("hangs")
                ? failed("FAIL " + test + "\n  ● RolesPage › hangs")
                : passed();
    BuildOutcome out =
        generator(p -> "planner must not run", p -> "").buildAndRepair(web(), "plan", repo, files);
    assertThat(out.result().status()).isEqualTo(Status.PASSED);
    assertThat(out.touched()).containsExactly(test);
    assertThat(files.get(test)).doesNotContain("hangs");
  }

  @Test
  @DisplayName("a failing file the output names without a case goes, if the build then passes")
  void dropFileWithoutCaseNames() {
    String test = "src/pages/RolesPage.test.tsx";
    put(test, HANGS);
    props.getCreateApp().setRepairRounds(1);
    verifier.script = d -> read(d, test) != null ? failed("FAIL " + test) : passed();
    BuildOutcome out =
        generator(p -> "planner must not run", p -> "").buildAndRepair(web(), "plan", repo, files);
    assertThat(out.result().status()).isEqualTo(Status.PASSED);
    assertThat(files).doesNotContainKey(test);
    assertThat(out.notes().get(out.notes().size() - 1))
        .isEqualTo(
            "after round 1: dropped the test file(s) that still failed (" + test + "): passes");
  }

  @Test
  @DisplayName("pruned cases and a dropped file are both named in the note")
  void dropCasesAndFile() {
    String a = "src/pages/A.test.tsx";
    String b = "src/pages/B.test.tsx";
    put(a, HANGS);
    put(b, "it('breaks', () => { f(); });\n");
    props.getCreateApp().setRepairRounds(1);
    verifier.script =
        d ->
            read(d, a).contains("hangs") || read(d, b) != null
                ? failed("FAIL " + a + "\n  ● A › hangs\nFAIL " + b + "\n  ● B › breaks")
                : passed();
    BuildOutcome out =
        generator(p -> "planner must not run", p -> "").buildAndRepair(web(), "plan", repo, files);
    assertThat(out.result().status()).isEqualTo(Status.PASSED);
    assertThat(out.notes().get(out.notes().size() - 1))
        .isEqualTo(
            "after round 1: dropped 2 failing test case(s) the rounds couldn't fix (breaks, hangs)"
                + " and the test file(s) that still failed ("
                + b
                + "): passes");
    assertThat(out.touched()).containsExactly(a, b);
  }

  @Test
  @DisplayName("failing names matching no case → no trial build")
  void dropMatchingNothingBuildsNothing() {
    String a = "src/pages/A.test.tsx";
    put(a, "it('renders', () => {});\n");
    props.getCreateApp().setRepairRounds(1);
    verifier.script = d -> failed(" FAIL  " + a + " > A > ghost");
    BuildOutcome out =
        generator(p -> "planner must not run", p -> "").buildAndRepair(web(), "plan", repo, files);
    assertThat(out.result().status()).isEqualTo(Status.FAILED);
    // The first build and nothing else: the round's coders wrote nothing.
    assertThat(verifier.commands).hasSize(1);
  }

  @Test
  @DisplayName("a failing main file next to failing tests: nothing is dropped")
  void noDropWhenCodeFails() {
    String test = "src/pages/RolesPage.test.tsx";
    put(test, HANGS);
    put("src/util.ts", "export const u = 1;");
    props.getCreateApp().setRepairRounds(1);
    verifier.script =
        d ->
            read(d, test).contains("hangs")
                ? failed(
                    "FAIL " + test + "\n  ● RolesPage › hangs\nsrc/util.ts(1,1): error TS2304: x")
                : passed();
    BuildOutcome out =
        generator(p -> "no plan", p -> "").buildAndRepair(web(), "plan", repo, files);
    assertThat(out.result().status()).isEqualTo(Status.FAILED);
    assertThat(files.get(test)).isEqualTo(HANGS);
    assertThat(out.notes().get(out.notes().size() - 1))
        .isEqualTo("round 1 (2 files): no file changed");
  }

  // ── buildWithoutModel and the fixes without a model ──────────────────────

  @Test
  @DisplayName("buildWithoutModel: skipped when builds are off; otherwise one build and its note")
  void buildWithoutModel() {
    props.getCreateApp().setBuildEnabled(false);
    AppGenerator g = generator(p -> "", p -> "");
    BuildOutcome off = g.buildWithoutModel(web(), repo, files);
    assertThat(off.result().status()).isEqualTo(Status.SKIPPED);
    assertThat(off.result().output()).isEqualTo("disabled by git-agent.create-app.build-enabled");
    assertThat(verifier.commands).isEmpty();
    props.getCreateApp().setBuildEnabled(true);
    BuildOutcome on = g.buildWithoutModel(web(), repo, files);
    assertThat(on.result().status()).isEqualTo(Status.PASSED);
    assertThat(on.notes()).containsExactly("first build: passes");
    assertThat(on.rounds()).isZero();
    assertThat(verifier.commands).hasSize(1);
  }

  private void plainCssImport() {
    put("src/A.tsx", "import styles from './A.css';\nexport const A = () => styles;\n");
    put("src/A.css", ".a { color: red; }\n");
  }

  @Test
  @DisplayName("a passing build gets no fixes")
  void passingBuildIsNotFixed() {
    plainCssImport();
    BuildOutcome out = generator(p -> "", p -> "").buildWithoutModel(web(), repo, files);
    assertThat(out.touched()).isEmpty();
    assertThat(files).containsKey("src/A.css").doesNotContainKey("src/A.module.css");
  }

  @Test
  @DisplayName("a file a fix deletes isn't touched; the fixes are counted by name")
  void deletedFileNotTouched() throws Exception {
    plainCssImport();
    verifier.script = d -> read(d, "src/A.css") != null ? failed("vite build failed") : passed();
    Path counts = tmp.resolve("records");
    new RepairCounts(counts.toString());
    try {
      BuildOutcome out = generator(p -> "", p -> "").buildWithoutModel(web(), repo, files);
      assertThat(out.result().status()).isEqualTo(Status.PASSED);
      assertThat(out.touched()).containsExactly("src/A.tsx", "src/A.module.css");
      assertThat(repo.toPath().resolve("src/A.css")).doesNotExist();
      JsonNode root = new ObjectMapper().readTree(counts.resolve("repair-counts.json").toFile());
      assertThat(root.path("cssModuleImports").path("fired").asInt()).isEqualTo(1);
      assertThat(root.path("trailingProse").path("fired").asInt()).isZero();
      assertThat(root.path("importFixer").path("fired").asInt()).isZero();
      assertThat(root.has("unknownPackages")).isTrue();
    } finally {
      forgetRepairCounts();
    }
  }

  private static void forgetRepairCounts() throws ReflectiveOperationException {
    java.lang.reflect.Field instance = RepairCounts.class.getDeclaredField("INSTANCE");
    instance.setAccessible(true);
    ((AtomicReference<?>) instance.get(null)).set(null);
  }

  @Test
  @DisplayName("the fixes without a model stop after their fourth pass")
  void modelFreePassesAreCapped() {
    String path = "src/main/java/p/A.java";
    put(path, "class A {\n}\n");
    verifier.script =
        d -> {
          AppGenerator.writeFiles(Map.of(path, "class A {\n}\nThe class above does things."), d);
          return failed("boom");
        };
    BuildOutcome out = generator(p -> "", p -> "").buildWithoutModel(backend(null), repo, files);
    assertThat(verifier.commands).hasSize(1 + AppGenerator.MAX_MODEL_FREE_PASSES);
    assertThat(out.notes()).hasSize(1 + AppGenerator.MAX_MODEL_FREE_PASSES);
    assertThat(out.notes().get(1)).startsWith("build, fixed without a model (" + path);
  }

  @Test
  @DisplayName("without a Java package the import fixer doesn't run")
  void noImportFixerWithoutPackage() {
    String test = "src/test/java/com/example/shop/ThingTest.java";
    put(test, "import com.example.shop.Thing;\nclass ThingTest {}\n");
    put(
        "src/main/java/com/example/shop/model/Thing.java",
        "package com.example.shop.model;\nclass Thing {}\n");
    verifier.script =
        d ->
            read(d, test).contains("import com.example.shop.model.Thing;")
                ? passed()
                : failed(
                    "/r/" + test + ":1: error: cannot find symbol\nimport com.example.shop.Thing;");
    BuildOutcome out = generator(p -> "", p -> "").buildWithoutModel(backend(null), repo, files);
    assertThat(out.result().status()).isEqualTo(Status.FAILED);
    assertThat(out.touched()).isEmpty();
  }

  // ── fixFile ───────────────────────────────────────────────────────────────

  private static final String EDIT = "<<<<<<< SEARCH\n%s\n=======\n%s\n>>>>>>> REPLACE\n";

  private String threeLines() {
    String content = "const a = 1;\nconst b = BAD;\nconst c = 3;";
    files.put("src/a.ts", content);
    props.getCreateApp().setEditMinLines(3);
    return content;
  }

  @Test
  @DisplayName("fixFile: a new file is written by the repair coder")
  void fixNewFile() {
    String out =
        generator(p -> "", p -> "const c = 2;", p -> "const n = 1;", p -> "")
            .fixFile(web(), "plan", files, "src/new.ts", "create it");
    assertThat(out).isEqualTo("const n = 1;");
    assertThat(coderPrompts).isEmpty();
  }

  @Test
  @DisplayName("fixFile: a file of exactly edit-min-lines is fixed by edits")
  void fixByEditsAtTheMinimum() {
    threeLines();
    String out =
        generator(
                p -> "",
                p -> "coder must not run",
                p ->
                    p.contains("SEARCH")
                        ? String.format(EDIT, "const b = BAD;", "const b = 2;")
                        : "whole",
                p -> "")
            .fixFile(web(), "plan", files, "src/a.ts", "bad b");
    assertThat(out).isEqualTo("const a = 1;\nconst b = 2;\nconst c = 3;");
    assertThat(repairPrompts).hasSize(1);
  }

  @Test
  @DisplayName("fixFile: edits that apply only in part → the file is rewritten whole")
  void partialEditsRewrite() {
    threeLines();
    String answer =
        String.format(EDIT, "const b = BAD;", "const b = 2;")
            + String.format(EDIT, "const zz = 9;", "const zz = 0;");
    String out =
        generator(
                p -> "",
                p -> "coder must not run",
                p -> p.contains("SEARCH") ? answer : "const all = 1;",
                p -> "")
            .fixFile(web(), "plan", files, "src/a.ts", "bad b");
    assertThat(out).isEqualTo("const all = 1;");
    assertThat(repairPrompts).hasSize(2);
  }

  @Test
  @DisplayName("fixFile: edits that change nothing → the file is rewritten whole")
  void noopEditsRewrite() {
    threeLines();
    String answer = String.format(EDIT, "const b = BAD;", "const b = BAD;");
    String out =
        generator(
                p -> "",
                p -> "coder must not run",
                p -> p.contains("SEARCH") ? answer : "const all = 1;",
                p -> "")
            .fixFile(web(), "plan", files, "src/a.ts", "bad b");
    assertThat(out).isEqualTo("const all = 1;");
    assertThat(repairPrompts).hasSize(2);
  }

  @Test
  @DisplayName("fixFile: edits that don't apply are not taken for the whole file")
  void failedEditsAreNotTheWholeFile() {
    threeLines();
    String answer = String.format(EDIT, "const zz = 9;", "const zz = 0;");
    String out =
        generator(
                p -> "",
                p -> "coder must not run",
                p -> p.contains("SEARCH") ? answer : "const all = 1;",
                p -> "")
            .fixFile(web(), "plan", files, "src/a.ts", "bad b");
    assertThat(out).isEqualTo("const all = 1;");
  }

  @Test
  @DisplayName("fixFile: an answer with neither edits nor the file → the repair coder rewrites it")
  void proseAnswerRewrittenByRepairCoder() {
    threeLines();
    String out =
        generator(
                p -> "",
                p -> "const c = 1;",
                p -> p.contains("SEARCH") ? "I cannot see the problem." : "const r = 1;",
                p -> "")
            .fixFile(web(), "plan", files, "src/a.ts", "bad b");
    assertThat(out).isEqualTo("const r = 1;");
    assertThat(coderPrompts).isEmpty();
  }

  // ── Prompts ───────────────────────────────────────────────────────────────

  private static final String BIG =
      "export const big = 1;\n" + "// filler line of forty-nine characters, more or\n".repeat(500);

  @Test
  @DisplayName("the contract's length comes out of the context budget")
  void contractShrinksTheBudget() {
    files.put("src/big.ts", BIG);
    Spec spec = new Spec("A shop", "shop-web", AppType.REACT, 8180, "y".repeat(20_000), null);
    generator(p -> "", p -> "const a = 1;", p -> "", p -> "")
        .writeFile(spec, "plan", files, "src/a.ts", "write a", null);
    assertThat(coderPrompts.get(0)).doesNotContain(AppGenerator.FILE_MARKER + "src/big.ts ===");
  }

  @Test
  @DisplayName("the current file's length comes out of the context budget")
  void currentFileShrinksTheBudget() {
    files.put("src/big.ts", BIG);
    generator(p -> "", p -> "const a = 1;", p -> "", p -> "")
        .writeFile(web(), "plan", files, "src/a.ts", "write a", "z".repeat(20_000));
    assertThat(coderPrompts.get(0)).doesNotContain(AppGenerator.FILE_MARKER + "src/big.ts ===");
    coderPrompts.clear();
    generator(p -> "", p -> "const a = 1;", p -> "", p -> "")
        .writeFile(web(), "plan", files, "src/a.ts", "write a", null);
    assertThat(coderPrompts.get(0)).contains(AppGenerator.FILE_MARKER + "src/big.ts ===");
  }

  @Test
  @DisplayName("domainModel: two tries, the first without a complaint")
  void domainModelTries() {
    AppGenerator g = generator(p -> "not json", p -> "");
    assertThat(g.domainModel("tasks")).isNull();
    assertThat(plannerPrompts).hasSize(2);
    assertThat(plannerPrompts.get(0)).doesNotContain("Your last answer couldn't be used");
    assertThat(plannerPrompts.get(1)).contains("Your last answer couldn't be used: ");
  }

  // ── Pure helpers ──────────────────────────────────────────────────────────

  @Test
  @DisplayName("a pass that got there by dropping failing tests is its own result, not a pass")
  void aPassWithDroppedTestsIsReportedAsSuch() {
    List<String> notes =
        List.of("round 2 (coverage, new tests: 1 file): ok — dropped 2 failing new test case(s)");
    BuildOutcome dropped = new BuildOutcome(new Result(Status.PASSED, ""), 2, List.of(), notes);

    assertThat(dropped.passedWithTestsDropped()).isTrue();
    assertThat(dropped.outcomeLabel()).isEqualTo("PASSED_WITH_TESTS_DROPPED");
    assertThat(dropped.report()).contains("**Passed with tests dropped:**");

    BuildOutcome kept =
        new BuildOutcome(
            new Result(Status.PASSED, ""), 2, List.of(), List.of("round 1: fixed an import"));
    assertThat(kept.passedWithTestsDropped()).isFalse();
    assertThat(kept.outcomeLabel()).isEqualTo("PASSED");
    assertThat(kept.report()).doesNotContain("dropped");

    BuildOutcome failed = new BuildOutcome(new Result(Status.FAILED, "x"), 2, List.of(), notes);
    assertThat(failed.passedWithTestsDropped()).isFalse();
    assertThat(failed.outcomeLabel()).isEqualTo("FAILED");
  }

  @Test
  @DisplayName("report: a round with no notes has no repair section")
  void reportWithoutNotes() {
    BuildOutcome out = new BuildOutcome(new Result(Status.PASSED, ""), 1, List.of(), List.of());
    assertThat(out.report()).isEqualTo("**Build check:** passed after 1 repair round  \n");
  }

  @Test
  @DisplayName("runaway: more than RUNAWAY_LINES lines")
  void runaway() {
    String exact = String.join("\n", Collections.nCopies(AppGenerator.RUNAWAY_LINES, "x"));
    assertThat(AppGenerator.runaway(exact)).isFalse();
    assertThat(AppGenerator.runaway(exact + "\nx")).isTrue();
  }

  @Test
  @DisplayName("focus: exactly MAX_REPAIR_FILES actions are kept in plan order")
  void focusAtTheLimit() {
    List<Action> actions = new ArrayList<>();
    Map<String, String> present = new LinkedHashMap<>();
    for (int i = 0; i < AppGenerator.MAX_REPAIR_FILES; i++) {
      actions.add(new Action("src/f" + i + ".ts", false));
      present.put("src/f" + i + ".ts", "x");
    }
    String output = "src/f9.ts(1,1): error TS1: x";
    assertThat(AppGenerator.focus(actions, output, present)).isEqualTo(actions);
    actions.add(new Action("src/f10.ts", false));
    present.put("src/f10.ts", "x");
    assertThat(AppGenerator.focus(actions, output, present).get(0).path()).isEqualTo("src/f9.ts");
  }

  @Test
  @DisplayName("codeUnderTest: a file that fits exactly is included")
  void codeUnderTestBoundary() {
    String path = "src/main/java/p/Foo.java";
    String overhead =
        AppGenerator.FILE_MARKER + path + " ===\n" + "\n" + AppGenerator.END_MARKER + "\n\n";
    String body = "x".repeat(AppGenerator.CODE_UNDER_TEST_CHARS - overhead.length());
    Map<String, String> fs = new LinkedHashMap<>();
    fs.put("src/test/java/p/FooTest.java", "class FooTest { Foo foo; }");
    fs.put(path, body);
    assertThat(AppGenerator.codeUnderTest("src/test/java/p/FooTest.java", fs))
        .hasSize(AppGenerator.CODE_UNDER_TEST_CHARS)
        .startsWith(AppGenerator.FILE_MARKER + path);
    fs.put(path, body + "x");
    assertThat(AppGenerator.codeUnderTest("src/test/java/p/FooTest.java", fs))
        .startsWith("(no app file found by name");
    // Test files aren't code under test.
    fs.put(path, "class Foo {}");
    fs.put("src/test/java/p/FooHelperTest.java", "class FooHelperTest {}");
    assertThat(
            AppGenerator.codeUnderTest(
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
    String task = AppGenerator.testTask("src/test/java/p/FooTest.java", fs);
    assertThat(task)
        .doesNotContain("class Nothing {}")
        .doesNotContain("class Bar {}")
        .contains("src/test/java/p/FooTest.java");
  }

  @Test
  @DisplayName("crudCovers: a test of a templated page, an Impl of a templated service; not others")
  void crudCovers() {
    assertThat(AppGenerator.crudCovers(Set.of("src/pages/A.tsx"), "src/__tests__/pages/A.test.tsx"))
        .isTrue();
    assertThat(
            AppGenerator.crudCovers(
                Set.of("src/main/java/p/service/TaskService.java"),
                "src/main/java/p/service/impl/TaskServiceImpl.java"))
        .isTrue();
    assertThat(AppGenerator.crudCovers(Set.of("null.tsx"), "src/Foo.java")).isFalse();
    assertThat(
            AppGenerator.crudCovers(
                Set.of("src/Foo.java"), "src/main/java/p/service/FooRules.java"))
        .isFalse();
    // A file the coder may rewrite is never covered, even by a namesake elsewhere.
    assertThat(
            AppGenerator.crudCovers(
                Set.of("src/main/java/q/FooRules.java"), "src/main/java/p/service/FooRules.java"))
        .isFalse();
    assertThat(AppGenerator.crudCovers(Set.of("lib/customRoutes.tsx"), CrudWeb.CUSTOM_ROUTES))
        .isFalse();
    assertThat(AppGenerator.crudCovers(Set.of("lib/customDashboard.tsx"), CrudWeb.CUSTOM_DASHBOARD))
        .isFalse();
    assertThat(AppGenerator.crudCovers(Set.of("lib/customScreens.ts"), CrudMobile.CUSTOM_SCREENS))
        .isFalse();
    // Nor is a test of a rewritable template: the template's own tests don't cover it.
    assertThat(
            AppGenerator.crudCovers(
                Set.of(CrudWeb.CUSTOM_ROUTES), "src/__tests__/customRoutes.test.tsx"))
        .isFalse();
    assertThat(
            AppGenerator.crudCovers(
                Set.of(CrudMobile.CUSTOM_SCREENS), "test/customScreens.test.ts"))
        .isFalse();
  }

  @Test
  @DisplayName("with no bundled wrapper the provided files are written without one, Gradle 9")
  void noBundledWrapper() throws IOException {
    ClassLoader before = Thread.currentThread().getContextClassLoader();
    Thread.currentThread().setContextClassLoader(new ClassLoader(null) {});
    try {
      assertThat(AppGenerator.gradleVersion()).isEqualTo("9");
      generator(p -> "", p -> "").addProvidedFiles(repo, AppType.BACKEND, "");
      assertThat(new File(repo, "gradlew")).doesNotExist();
      assertThat(new File(repo, ".gitignore")).isFile();
    } finally {
      Thread.currentThread().setContextClassLoader(before);
    }
    assertThat(AppGenerator.gradleVersion()).isNotEqualTo("9").startsWith("9");
  }

  @Test
  @DisplayName("the bundled gradlew is made executable")
  void gradlewExecutable() throws IOException {
    generator(p -> "", p -> "").addProvidedFiles(repo, AppType.BACKEND, "");
    assertThat(Files.isExecutable(repo.toPath().resolve("gradlew"))).isTrue();
  }

  @Test
  @DisplayName("readFiles: a file of exactly MAX_FILE_CHARS is read")
  void readFilesAtTheLimit() throws IOException {
    Path r = repo.toPath();
    Files.writeString(r.resolve("exact.txt"), "x".repeat(AppGenerator.MAX_FILE_CHARS));
    git.run(repo, "init", "--quiet", "-b", "main");
    git.run(repo, "add", "exact.txt");
    assertThat(generator(p -> "", p -> "").readFiles(repo)).containsOnlyKeys("exact.txt");
  }

  @Test
  @DisplayName("outline: at most OUTLINE_LINES declarations of a Java file")
  void javaOutlineCap() {
    StringBuilder java = new StringBuilder("public class A {\n");
    for (int i = 0; i < AppGenerator.OUTLINE_LINES + 5; i++) {
      java.append("  public int f").append(i).append(";\n");
    }
    java.append("}\n");
    assertThat(AppGenerator.outline("src/A.java", java.toString()).lines())
        .hasSize(AppGenerator.OUTLINE_LINES);
  }

  // ── More repair-round paths ───────────────────────────────────────────────

  @Test
  @DisplayName("rounds stopped by a stall get the fixes without a model once more")
  void fixesAfterAStallStop() {
    String test = "src/test/java/p/ATest.java";
    put(test, "class ATest {}");
    props.getCreateApp().setRepairRounds(3);
    props.getCreateApp().setStallRounds(1);
    props.getCreateApp().setDropFailingTests(false);
    verifier.script =
        d ->
            read(d, test).contains("value(5.5d)")
                ? passed()
                : failed("/r/" + test + ":1: error: x");
    BuildOutcome out =
        generator(p -> "planner must not run", p -> JSON_PATH_TEST)
            .buildAndRepair(backend("p"), "plan", repo, files);
    assertThat(out.rounds()).isEqualTo(1);
    assertThat(out.result().status()).isEqualTo(Status.PASSED);
    assertThat(out.notes().get(out.notes().size() - 1))
        .startsWith("after round 1, fixed without a model (" + test + ": compares 1 decimal");
  }

  @Test
  @DisplayName("a worse retry of the passing new tests doesn't stop the failing cases' drop")
  void coverageCasesDroppedAfterAWorseRetry() {
    untestedPage();
    put("src/pages/TeamPage.tsx", "export function TeamPage() { return 2; }");
    props.getCreateApp().setRepairRounds(1);
    String team = "src/pages/TeamPage.test.tsx";
    verifier.script =
        d -> {
          String t = read(d, team);
          if (t != null) {
            return t.contains("renders")
                ? failed(" FAIL  " + team + " > TeamPage > renders")
                : passed();
          }
          return read(d, "src/pages/RolesPage.test.tsx") != null
              ? failed(SETUP_ERROR)
              : failed(COVERAGE_SHORT);
        };
    BuildOutcome out =
        generator(
                p -> "planner must not run",
                p -> "it('renders', () => {});\nit('works', () => {});\n")
            .buildAndRepair(web(), "plan", repo, files);
    assertThat(out.result().status()).isEqualTo(Status.PASSED);
    assertThat(out.notes().get(1))
        .isEqualTo(
            "round 1 (coverage, new tests: 2 files): passes — dropped 1 failing new test case(s),"
                + " kept the rest");
    assertThat(files.get(team)).contains("works").doesNotContain("renders");
  }

  @Test
  @DisplayName("outside the coverage gate a worse round's failing cases aren't dropped")
  void noCaseDropOutsideCoverage() {
    String test = "src/a.test.ts";
    put(test, "it('a', () => {});");
    props.getCreateApp().setRepairRounds(1);
    props.getCreateApp().setDropFailingTests(false);
    verifier.script =
        d -> {
          String t = read(d, test);
          if (t.contains("hangs")) {
            return failed(SETUP_ERROR + "\n   × hangs 10ms");
          }
          return t.contains("ok") ? passed() : failed("src/a.test.ts(1,1): error TS2304: bad");
        };
    BuildOutcome out =
        generator(p -> "planner must not run", p -> "it('ok', () => {});\nit('hangs', () => {});\n")
            .buildAndRepair(web(), "plan", repo, files);
    assertThat(out.result().status()).isEqualTo(Status.FAILED);
    assertThat(out.notes().get(1))
        .endsWith(" — worse, so undone (back to: only tests don't compile, 1 error line)");
    assertThat(files.get(test)).isEqualTo("it('a', () => {});");
  }

  @Test
  @DisplayName("outside the coverage gate a worse round's passing files aren't kept alone")
  void noPartialKeepOutsideCoverage() {
    String a = "src/a.test.ts";
    String b = "src/b.test.ts";
    put(a, "it('a', () => {});");
    put(b, "it('b', () => {});");
    props.getCreateApp().setRepairRounds(1);
    props.getCreateApp().setDropFailingTests(false);
    verifier.script =
        d -> {
          if (read(d, b).contains("bad2")) {
            return failed(SETUP_ERROR + "\n FAIL  " + b);
          }
          return read(d, a).contains("good")
              ? passed()
              : failed(a + "(1,1): error TS2304: x\n" + b + "(1,1): error TS2304: y");
        };
    BuildOutcome out =
        generator(
                p -> "planner must not run",
                p -> p.contains("of: " + b) ? "it('bad2', () => {});" : "it('good', () => {});")
            .buildAndRepair(web(), "plan", repo, files);
    assertThat(out.result().status()).isEqualTo(Status.FAILED);
    assertThat(out.notes().get(1)).contains("(tests only, 2 files)").endsWith(" error lines)");
    assertThat(files.get(a)).isEqualTo("it('a', () => {});");
  }

  @Test
  @DisplayName("a passing web app isn't pruned of optional dependencies")
  void webAppNotPruned() {
    put(
        "build.gradle.kts",
        "dependencies {\n    // git-agent:optional start\n"
            + "    implementation(\"org.springframework.boot:spring-boot-starter-mail\")\n"
            + "    // git-agent:optional end\n}\n");
    BuildOutcome out = generator(p -> "", p -> "").buildAndRepair(web(), "plan", repo, files);
    assertThat(out.dependencies()).isEmpty();
    assertThat(verifier.commands).hasSize(1);
  }
}

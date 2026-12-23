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

import dev.langchain4j.model.ollama.OllamaChatModel;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.blantz.gitagent.config.GitAgentProperties;
import net.blantz.gitagent.status.AgentMeters;
import net.blantz.gitagent.tools.CreateAppTool.AppType;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The build stage of {@code create_app} and {@code enhance_app}: builds an app, repairs it in
 * rounds (the fixes without a model, the planner's diagnosis, the coder's rewrites, candidates
 * tried against each other), drops the test cases nothing fixed, prunes the optional dependencies
 * and compiles each layer as it is written. Split from {@link AppGenerator} (git-agent#38), which
 * still writes the files and is what the tools call.
 */
final class AppBuild {

  private static final Logger log = LoggerFactory.getLogger(AppBuild.class);

  private final AppGenerator generator;
  private final GitAgentProperties props;
  private final BuildVerifier verifier;
  private final OllamaChatModel plannerModel;
  private final OllamaChatModel escalationModel;

  /**
   * Creates the build stage of one generator.
   *
   * @param generator writes and rewrites the app's files
   * @param props git-agent configuration ({@code git-agent.create-app.*})
   * @param verifier runs the app builds
   * @param plannerModel diagnoses a failed build
   * @param escalationModel diagnoses a round after one that made the build worse
   */
  AppBuild(
      AppGenerator generator,
      GitAgentProperties props,
      BuildVerifier verifier,
      OllamaChatModel plannerModel,
      OllamaChatModel escalationModel) {
    this.generator = generator;
    this.props = props;
    this.verifier = verifier;
    this.plannerModel = plannerModel;
    this.escalationModel = escalationModel;
    this.importFixer = new ImportFixer(this::testClasspath);
  }

  private static final String REPAIR_PLAN = Prompts.text("app-generator/repair-plan.txt");

  private static final String REPAIR_TASK =
      "The build failed. Build output (end):\n%s\n\n"
          + "Fix for this file: %s\n\n"
          + "Write the complete corrected content of: %s";

  private static final String TEST_REPAIR_TASK = Prompts.text("app-generator/test-repair-task.txt");

  private final ImportFixer importFixer;

  // Milliseconds now, for the repair budget; tests replace it.
  private java.util.function.LongSupplier clock = System::currentTimeMillis;

  /**
   * Replaces the clock the repair budget reads ({@code git-agent.create-app.repair-minutes}).
   *
   * @param clock milliseconds now
   */
  void setClock(java.util.function.LongSupplier clock) {
    this.clock = clock;
  }

  // ── Build and repair ──────────────────────────────────────────────────────

  /**
   * Builds the app; on failure, has the planner name the files to fix and the coder rewrite them,
   * up to {@code git-agent.create-app.repair-rounds} times.
   *
   * @param spec the app
   * @param plan the plan being carried out
   * @param repoDir the repo root
   * @param files the project's files (path → content), updated with the repairs
   * @return the last build's result, the rounds run and the files they touched
   */
  AppGenerator.BuildOutcome buildAndRepair(
      AppGenerator.Spec spec, String plan, File repoDir, Map<String, String> files) {
    long begun = System.nanoTime();
    AppGenerator.BuildOutcome out = buildAndRepairUnmetered(spec, plan, repoDir, files);
    // Ai-router#1 phase E: gitagent.app.build.rounds / .duration{type, outcome}.
    AgentMeters.appBuild(
        spec.type().name(), out.outcomeLabel(), out.rounds(), System.nanoTime() - begun);
    net.blantz.gitagent.status.RunRecords.buildOutcome(out.outcomeLabel());
    return out;
  }

  private AppGenerator.BuildOutcome buildAndRepairUnmetered(
      AppGenerator.Spec spec, String plan, File repoDir, Map<String, String> files) {
    GitAgentProperties.CreateApp cfg = props.getCreateApp();
    if (!cfg.isBuildEnabled()) {
      return new AppGenerator.BuildOutcome(
          new BuildVerifier.Result(
              BuildVerifier.Status.SKIPPED, "disabled by git-agent.create-app.build-enabled"),
          0,
          List.of(),
          List.of());
    }
    String command = generator.buildCommand(spec.type());
    if (inWorkspace(spec, repoDir)) {
      // In a workspace (git-agent#5): install at its root, check the shared core, then the app.
      command = Workspace.inWorkspace(command, props.getCreateApp().isCoreCheck());
    }
    BuildVerifier.Result result = appBuild(spec, repoDir, command, files);
    BuildScore score = BuildScore.of(result, files);
    List<String> notes = new ArrayList<>();
    notes.add("first build: " + score.describe() + firstErrors(score));
    List<String> touched = new ArrayList<>();
    int round = 0;
    // After a round that made the build worse, the next one escalates its diagnosis and tries
    // two repairs (run 24: four rounds in a row were undone, each the same way).
    boolean stuck = false;
    // Rounds in a row that didn't improve the build (run 35: the web app's last four rounds each
    // rewrote ten files over 20–60 minutes and ended where they began).
    int stalled = 0;
    long started = clock.getAsLong();
    while (result.status() == BuildVerifier.Status.FAILED && round < cfg.getRepairRounds()) {
      if (round > 0
          && cfg.getRepairMinutes() > 0
          && clock.getAsLong() - started > cfg.getRepairMinutes() * 60_000L) {
        notes.add(
            "stopped after round "
                + round
                + ": the "
                + cfg.getRepairMinutes()
                + "-minute repair budget ran out");
        break;
      }
      if (cfg.getStallRounds() > 0 && stalled >= cfg.getStallRounds()) {
        notes.add(
            "stopped after round "
                + round
                + ": "
                + stalled
                + " rounds in a row didn't improve the build");
        break;
      }
      round++;
      BuildScore before = score;
      result =
          withoutModel(spec, repoDir, command, files, result, touched, notes, "round " + round);
      score = BuildScore.of(result, files);
      if (result.status() != BuildVerifier.Status.FAILED) {
        break;
      }
      Set<String> failing = RepairHints.errorFiles(result.output(), files);
      String missingClasses =
          RepairHints.missingClassLines(result.output(), spec.javaPackage(), files);
      // Every test passes and only the coverage gate fails: write tests for the untested files.
      boolean coverage = score.stage() == BuildScore.COVERAGE;
      // Run 18: tests used SalaryRecordServiceImpl, which the coder never wrote; five tests-only
      // rounds rewrote the tests. A missing class of the app's is code to write, not a test fix.
      boolean testsOnly =
          coverage
              || !failing.isEmpty()
                  && failing.stream().allMatch(RepairHints::isTestFile)
                  && missingClasses.isEmpty();
      boolean escalated = stuck && !testsOnly && cfg.isEscalate();
      // A coverage round's plan is its new tests (below); no coder task reads a diagnosis for them.
      String diagnosis =
          testsOnly
              ? RepairHints.testRepairLines(failing)
                  // After a round that didn't help, the code the failing tests stop in may be
                  // the fault (run 86: the service parsed the response envelope as the answer).
                  + (stalled > 0
                      ? RepairHints.codeFrameLines(result.output(), files, failing.size())
                      : "")
              : ToolSupport.chatProse(
                      escalated ? escalationModel : plannerModel,
                      String.format(
                          REPAIR_PLAN,
                          spec.description(),
                          generator.techNotes(spec),
                          String.join("\n", files.keySet()),
                          command,
                          result.output()))
                  + missingClasses
                  + RepairHints.missingMethodLines(result.output(), files)
                  + RepairHints.childrenPropLines(result.output(), files)
                  + RepairHints.returnTypeLines(result.output(), files)
                  + MockitoRepairs.unstubbedLookupLines(result.output(), files)
                  + RepairHints.namedFileLines(result.output(), files);
      // A coverage line names the file it tests too: take only the new tests as actions.
      List<AppGenerator.Action> actions =
          coverage
              ? CoverageGate.newTests(files, result.output()).keySet().stream()
                  .map(p -> new AppGenerator.Action(p, false))
                  .toList()
              : RepairHints.focus(
                  RepairHints.withoutTemplated(
                      PlanText.parseActions(diagnosis, spec.repoName()), templated(spec), failing),
                  result.output(),
                  files);
      log.info(
          "AppGenerator: repair round {} of {} — {} file(s){}; before: {}",
          round,
          spec.repoName(),
          actions.size(),
          testsOnly ? ", tests only" : "",
          score.describe());
      if (actions.isEmpty()) {
        notes.add("round " + round + ": no file to change; stopped");
        break;
      }
      boolean bestOfTwo = stuck && cfg.isBestOfTwo();
      List<Map<String, String>> candidates =
          candidates(spec, plan, files, actions, diagnosis, result.output(), testsOnly, bestOfTwo);
      Trial best = null;
      for (int i = 0; i < candidates.size(); i++) {
        Trial trial = trial(i, candidates.get(i), spec, repoDir, command, files);
        if (trial != null && (best == null || trial.score().betterThan(best.score()))) {
          best = trial;
        }
      }
      // A coverage round's new tests are independent: keep those that pass rather than undo all.
      String kept = "";
      if (coverage && best != null && best.score().worseThan(score)) {
        Set<String> failed = CoverageGate.failing(best.result().output(), best.changes().keySet());
        Map<String, String> passing = new LinkedHashMap<>(best.changes());
        passing.keySet().removeAll(failed);
        if (passing.size() < best.changes().size()) {
          Trial retry = trial(best.index(), passing, spec, repoDir, command, files);
          if (retry != null && !retry.score().worseThan(score)) {
            kept =
                " — kept "
                    + passing.size()
                    + " of "
                    + best.changes().size()
                    + " new tests (dropped the failing "
                    + String.join(
                        ", ", best.changes().keySet().stream().filter(failed::contains).toList())
                    + ")";
            best = retry;
          }
        }
      }
      // Run 87: the one new test file had a few failing cases among many passing ones; drop just
      // those cases and keep the rest.
      if (coverage && best != null && best.score().worseThan(score)) {
        Set<String> names = FailingCases.failing(best.result().output());
        Map<String, String> pruned = FailingCases.withoutFailing(best.changes(), names);
        if (!pruned.equals(best.changes())) {
          Trial retry = trial(best.index(), pruned, spec, repoDir, command, files);
          if (retry != null && !retry.score().worseThan(score)) {
            kept = " — dropped " + names.size() + " failing new test case(s), kept the rest";
            best = retry;
          }
        }
      }
      String what =
          "round "
              + round
              + (coverage ? " (coverage, new tests: " : testsOnly ? " (tests only, " : " (")
              + actions.size()
              + (actions.size() == 1 ? " file" : " files")
              + (escalated ? "; escalated diagnosis" : "")
              + (bestOfTwo && best != null
                  ? "; best of 2: " + CANDIDATE_NAMES.get(best.index())
                  : "")
              + "): ";
      if (best == null) {
        notes.add(what + "no file changed");
        stuck = true;
      } else if (best.score().worseThan(score)) {
        stuck = true;
        notes.add(
            what
                + best.score().describe()
                + firstErrors(best.score())
                + " — worse, so undone (back to: "
                + score.describe()
                + ")");
        log.info(
            "AppGenerator: round {} of {} made the build worse; undone", round, spec.repoName());
      } else {
        stuck = false;
        applyCandidate(best.changes(), files, repoDir);
        best.changes().keySet().forEach(p -> touchedAdd(touched, p));
        result = best.result();
        score = best.score();
        notes.add(what + score.describe() + firstErrors(score) + kept);
      }
      stalled = score.progressedFrom(before) ? 0 : stalled + 1;
    }
    // Run 22: the last round's tests lacked @AutoConfigureMockMvc, which the fixes without a model
    // add, but no round followed to run them.
    if (round == cfg.getRepairRounds() || stalled > 0) {
      result =
          withoutModel(
              spec, repoDir, command, files, result, touched, notes, "after round " + round);
    }
    if (round > 0 && cfg.isDropFailingTests()) {
      result = dropUnfixedCases(spec, repoDir, command, files, result, touched, notes, round);
    }
    AppGenerator.BuildOutcome out = new AppGenerator.BuildOutcome(result, round, touched, notes);
    return spec.type() == AppType.BACKEND && result.status() == BuildVerifier.Status.PASSED
        ? pruneOptional(spec, repoDir, command, files, out)
        : out;
  }

  /**
   * The last resort once the repair rounds stop (run 89: one mobile test waited on a promise it
   * never resolved, and two tests-only rounds couldn't fix it): when only test files fail, drops
   * the failing cases and keeps that only if the build then passes, coverage gate included.
   */
  private BuildVerifier.Result dropUnfixedCases(
      AppGenerator.Spec spec,
      File repoDir,
      String command,
      Map<String, String> files,
      BuildVerifier.Result result,
      List<String> touched,
      List<String> notes,
      int round) {
    if (result.status() != BuildVerifier.Status.FAILED) {
      return result;
    }
    Set<String> failing = RepairHints.errorFiles(result.output(), files);
    if (!failing.stream().allMatch(RepairHints::isTestFile)) {
      return result;
    }
    Set<String> names = FailingCases.failing(result.output());
    Map<String, String> tests = new LinkedHashMap<>();
    failing.forEach(p -> tests.put(p, files.get(p)));
    Map<String, String> pruned = FailingCases.withoutFailing(tests, names);
    // Run 90: a suite that failed to run names no case; the file goes (its tests never ran).
    // Run 91: a file the output names only in a warning, its cases all passing, stays as it is.
    Map<String, String> change = new LinkedHashMap<>();
    tests.forEach(
        (p, content) -> {
          String kept = pruned.get(p);
          if (names.isEmpty() || kept == null) {
            change.put(p, null);
          } else if (!kept.equals(content)) {
            change.put(p, kept);
          }
        });
    if (change.isEmpty()) {
      return result;
    }
    List<String> deleted =
        change.entrySet().stream()
            .filter(e -> e.getValue() == null)
            .map(Map.Entry::getKey)
            .toList();
    Trial trial =
        Objects.requireNonNull(trial(0, change, spec, repoDir, command, files), "a change");
    if (trial.result().status() != BuildVerifier.Status.PASSED) {
      return result;
    }
    applyCandidate(change, files, repoDir);
    change.keySet().forEach(p -> touchedAdd(touched, p));
    notes.add(
        "after round "
            + round
            + ": dropped "
            + (deleted.size() < change.size()
                ? names.size()
                    + " failing test case(s) the rounds couldn't fix ("
                    + String.join(", ", names.stream().sorted().toList())
                    + ")"
                : "")
            + (deleted.isEmpty() || deleted.size() == change.size() ? "" : " and ")
            + (deleted.isEmpty()
                ? ""
                : "the test file(s) that still failed (" + String.join(", ", deleted) + ")")
            + ": passes");
    log.info("AppGenerator: {} passes without its unfixed tests", spec.repoName());
    return trial.result();
  }

  /**
   * Takes the scaffold's optional dependencies the app doesn't use out of its build file
   * (git-agent#28): one a source names is kept; the rest are tried out together, and when the build
   * (tests included) fails without them, one at a time. A dependency is left out only when the app
   * still builds and passes without it.
   *
   * @param spec the app
   * @param repoDir the repo root
   * @param command the build command
   * @param files the project's files, updated
   * @param out the passing build's outcome
   * @return the outcome with a line naming what was kept and what was removed
   */
  AppGenerator.BuildOutcome pruneOptional(
      AppGenerator.Spec spec,
      File repoDir,
      String command,
      Map<String, String> files,
      AppGenerator.BuildOutcome out) {
    String build = files.get("build.gradle.kts");
    Map<String, String> listed = build == null ? Map.of() : OptionalDependencies.listed(build);
    if (listed.isEmpty()) {
      return out;
    }
    List<String> used = new ArrayList<>();
    List<String> candidates = new ArrayList<>();
    for (String a : listed.keySet()) {
      if (OptionalDependencies.used(a, files)) {
        used.add(a);
      } else {
        candidates.add(a);
      }
    }
    List<String> removed = new ArrayList<>();
    List<String> needed = new ArrayList<>();
    if (!candidates.isEmpty()) {
      if (passesWithout(spec, repoDir, command, files, candidates, listed)) {
        removed.addAll(candidates);
      } else if (candidates.size() > 1) {
        for (String a : candidates) {
          (passesWithout(spec, repoDir, command, files, List.of(a), listed) ? removed : needed)
              .add(a);
        }
      } else {
        needed.addAll(candidates);
      }
    }
    List<String> parts = new ArrayList<>();
    if (!used.isEmpty()) {
      parts.add("kept " + String.join(", ", used) + " (the code uses them)");
    }
    if (!needed.isEmpty()) {
      parts.add("kept " + String.join(", ", needed) + " (the build fails without them)");
    }
    if (!removed.isEmpty()) {
      parts.add(
          "removed " + String.join(", ", removed) + " (unused; the build passes without them)");
    }
    return new AppGenerator.BuildOutcome(
        out.result(), out.rounds(), out.touched(), out.notes(), String.join("; ", parts));
  }

  // Builds without the given optional dependencies; keeps the change only if the build passes.
  private boolean passesWithout(
      AppGenerator.Spec spec,
      File repoDir,
      String command,
      Map<String, String> files,
      List<String> artifacts,
      Map<String, String> listed) {
    String before = files.get("build.gradle.kts");
    String after =
        OptionalDependencies.without(
            Objects.requireNonNull(before, "a backend has build.gradle.kts"),
            artifacts.stream().map(listed::get).toList());
    files.put("build.gradle.kts", after);
    AppGenerator.writeFiles(Map.of("build.gradle.kts", after), repoDir);
    if (appBuild(spec, repoDir, command, files).status() == BuildVerifier.Status.PASSED) {
      return true;
    }
    files.put("build.gradle.kts", before);
    AppGenerator.writeFiles(Map.of("build.gradle.kts", before), repoDir);
    return false;
  }

  /**
   * Builds an app with only the fixes that need no model: enhance_app's check of its Spring Boot 4
   * migration, which is kept only if this passes.
   *
   * @param spec the app
   * @param repoDir the repo root
   * @param files the project's files, updated with the fixes
   * @return the build's result, the files the fixes touched and the notes
   */
  AppGenerator.BuildOutcome buildWithoutModel(
      AppGenerator.Spec spec, File repoDir, Map<String, String> files) {
    if (!props.getCreateApp().isBuildEnabled()) {
      return new AppGenerator.BuildOutcome(
          new BuildVerifier.Result(
              BuildVerifier.Status.SKIPPED, "disabled by git-agent.create-app.build-enabled"),
          0,
          List.of(),
          List.of());
    }
    String command = generator.buildCommand(spec.type());
    BuildVerifier.Result result = appBuild(spec, repoDir, command, files);
    List<String> notes = new ArrayList<>();
    notes.add("first build: " + BuildScore.of(result, files).describe());
    List<String> touched = new ArrayList<>();
    result = withoutModel(spec, repoDir, command, files, result, touched, notes, "build");
    return new AppGenerator.BuildOutcome(result, 0, touched, notes);
  }

  /**
   * Runs the fixes without a model, rebuilding after each pass, while the build fails and they find
   * something: in run 13 a missing npm package hid a tsconfig reference to a missing file, and each
   * took a round.
   *
   * @return the last build's result
   */
  private BuildVerifier.Result withoutModel(
      AppGenerator.Spec spec,
      File repoDir,
      String command,
      Map<String, String> files,
      BuildVerifier.Result start,
      List<String> touched,
      List<String> notes,
      String when) {
    BuildVerifier.Result result = start;
    for (int pass = 0;
        pass < MAX_MODEL_FREE_PASSES && result.status() == BuildVerifier.Status.FAILED;
        pass++) {
      ImportFixer.Fixes fixes = modelFreeFixes(spec, result.output(), files, repoDir);
      if (fixes.changed().isEmpty()) {
        List<String> refused =
            fixes.notes().stream().filter(n -> n.startsWith(BuildRepairs.NOT_ADDED)).toList();
        if (!refused.isEmpty()) {
          notes.add(when + ", not fixed without a model: " + String.join("; ", refused));
        }
        break;
      }
      AppGenerator.writeFiles(fixes.changed(), repoDir);
      fixes
          .changed()
          .forEach(
              (p, content) -> {
                if (content == null) {
                  touched.remove(p);
                } else {
                  touchedAdd(touched, p);
                }
              });
      result = appBuild(spec, repoDir, command, files);
      BuildScore score = BuildScore.of(result, files);
      notes.add(
          when
              + ", fixed without a model ("
              + String.join("; ", fixes.notes())
              + "): "
              + score.describe()
              + firstErrors(score));
    }
    return result;
  }

  private static final String LAYER_TASK =
      "This file doesn't compile yet; the files written before it do. Compiler errors for it:\n"
          + "%s\n\n"
          + "Fix it to fit the other files as they are: their names, signatures, fields and"
          + " exports.";

  /**
   * Compiles the app written so far and repairs one layer of it before the next is written ({@link
   * LayerCheck}): the fixes without a model, then the repair coder on each file with errors. Off
   * with {@code git-agent.create-app.layer-checks=false} or when builds are off.
   *
   * @param spec the app
   * @param plan the plan
   * @param repoDir the repo, holding every file written so far
   * @param files the app's files, updated with the repairs
   * @param layer the layer's files
   * @param pending files planned but not written yet
   * @return how it went
   */
  LayerCheck.Outcome checkLayer(
      AppGenerator.Spec spec,
      String plan,
      File repoDir,
      Map<String, String> files,
      List<String> layer,
      Set<String> pending) {
    GitAgentProperties.CreateApp cfg = props.getCreateApp();
    if (!cfg.isLayerChecks() || !cfg.isBuildEnabled() || layer.isEmpty()) {
      return new LayerCheck.Outcome(0, 0, List.of());
    }
    String command =
        inWorkspace(spec, repoDir)
            ? Workspace.inWorkspace(layerCheckCommand(spec.type()), false)
            : layerCheckCommand(spec.type());
    LayerCheck.Steps steps =
        new LayerCheck.Steps() {
          @Override
          public String compile() {
            BuildVerifier.Result r = build(repoDir, command);
            readBackJava(repoDir, files);
            return r.status() == BuildVerifier.Status.FAILED && r.output() != null
                ? r.output()
                : "";
          }

          @Override
          public ImportFixer.Fixes fixWithoutModel(String output) {
            ImportFixer.Fixes fixes = modelFreeFixes(spec, output, files, repoDir);
            AppGenerator.writeFiles(fixes.changed(), repoDir);
            return fixes;
          }

          @Override
          public String rewrite(String path, String errors) {
            return generator.fixFile(spec, plan, files, path, String.format(LAYER_TASK, errors));
          }

          @Override
          public void save(String path, String content) {
            files.put(path, content);
            AppGenerator.writeFiles(Map.of(path, content), repoDir);
          }
        };
    String label = RepairHints.layerName(layer.get(0));
    log.info(
        "AppGenerator: checking layer '{}' of {} ({} files)", label, spec.repoName(), layer.size());
    return LayerCheck.check(label, layer, pending, files, steps, cfg.getLayerCheckAttempts());
  }

  /**
   * Returns the command that compiles an app of this type between layers (no bundling, no tests).
   *
   * @param type the app type
   * @return the command
   */
  // Whether the app is one folder of a frontend workspace (git-agent#5).
  static boolean inWorkspace(AppGenerator.Spec spec, File repoDir) {
    return Workspace.isFrontend(spec.type())
        && new File(repoDir, "../../" + Workspace.CORE_DIR).isDirectory();
  }

  String layerCheckCommand(AppType type) {
    GitAgentProperties.CreateApp cfg = props.getCreateApp();
    return switch (type) {
      case REACT -> cfg.getWebLayerCheckCommand();
      case REACT_NATIVE -> cfg.getMobileLayerCheckCommand();
      case BACKEND -> cfg.getBackendLayerCheckCommand();
    };
  }

  /** The app's build, with the failed tests added when its tests ran (Gradle apps). */
  private BuildVerifier.Result appBuild(
      AppGenerator.Spec spec, File repoDir, String command, Map<String, String> files) {
    BuildVerifier.Result result = build(repoDir, command);
    readBackJava(repoDir, files);
    return BuildRepairs.withTestFailures(result, repoDir, files, spec.javaPackage());
  }

  /**
   * Reads back the Java files a build changed: a generated backend's build reformats its code
   * (Spotless) before compiling, so the line numbers in its errors count the formatted files, and
   * the model's next round must see those.
   *
   * @param repoDir the app's directory
   * @param files the app's files, updated in place
   */
  static void readBackJava(File repoDir, Map<String, String> files) {
    for (Map.Entry<String, String> e : files.entrySet()) {
      Path path = repoDir.toPath().resolve(e.getKey());
      if (e.getKey().endsWith(".java") && Files.isRegularFile(path)) {
        try {
          e.setValue(Files.readString(path));
        } catch (IOException ex) {
          log.warn("AppGenerator: could not read back {}: {}", e.getKey(), ex.getMessage());
        }
      }
    }
  }

  /** One model-free repair, by name (its count is kept, git-agent#20). */
  private record Repair(String name, java.util.function.Supplier<ImportFixer.Fixes> fix) {}

  private static final ImportFixer.Fixes NO_FIXES = new ImportFixer.Fixes(Map.of(), List.of());

  /**
   * Fixes made before a round's model calls: wrong Java imports ({@link ImportFixer}, Gradle apps),
   * npm packages that are missing or unknown ({@link BuildRepairs#missingPackages}, {@link
   * BuildRepairs#unknownPackages}) and the model-free repairs that still fire. Each one that
   * changes a file is counted ({@link net.blantz.gitagent.status.RepairCounts}). Runs 71-78 removed
   * the 44 that never fired (git-agent#20).
   *
   * @param spec the app
   * @param buildOutput the failed build's output
   * @param files the project's files, updated
   * @param repoDir the repo root
   * @return the changed files and a note per fix
   */
  private ImportFixer.Fixes modelFreeFixes(
      AppGenerator.Spec spec, String buildOutput, Map<String, String> files, File repoDir) {
    Map<String, String> allowlist = props.getCreateApp().npmAllowlistMap();
    List<Repair> repairs =
        List.of(
            new Repair(
                "importFixer",
                () ->
                    spec.javaPackage() == null
                        ? NO_FIXES
                        : importFixer.fix(buildOutput, files, repoDir, spec.javaPackage())),
            new Repair("trailingProse", () -> BuildRepairs.trailingProse(files)),
            new Repair(
                "missingStarters", () -> OptionalDependencies.missingStarters(buildOutput, files)),
            new Repair("cssModuleImports", () -> BuildRepairs.cssModuleImports(files)),
            new Repair("missingStylesheets", () -> BuildRepairs.missingStylesheets(files)),
            new Repair("jsxInTs", () -> BuildRepairs.jsxInTs(buildOutput, files)),
            new Repair(
                "misplacedNamedImports",
                () -> BuildRepairs.misplacedNamedImports(buildOutput, files)),
            new Repair("jsonPathNumbers", () -> BuildRepairs.jsonPathNumbers(files)),
            new Repair(
                "overloadedBodyStubs", () -> BuildRepairs.overloadedBodyStubs(buildOutput, files)),
            new Repair("routeParamsInTests", () -> BuildRepairs.routeParamsInTests(files)),
            new Repair("routerDomImports", () -> BuildRepairs.routerDomImports(files)),
            new Repair(
                "ambiguousTextQueries",
                () -> BuildRepairs.ambiguousTextQueries(buildOutput, files)),
            new Repair(
                "missingPackages",
                () -> BuildRepairs.missingPackages(buildOutput, files, allowlist)),
            new Repair(
                "unknownPackages",
                () -> BuildRepairs.unknownPackages(buildOutput, files, allowlist)));
    Map<String, String> changed = new LinkedHashMap<>();
    List<String> notes = new ArrayList<>();
    List<String> fired = new ArrayList<>();
    for (Repair r : repairs) {
      ImportFixer.Fixes f = r.fix().get();
      if (!f.changed().isEmpty()) fired.add(r.name());
      changed.putAll(f.changed());
      notes.addAll(f.notes());
    }
    net.blantz.gitagent.status.RepairCounts.record(
        repairs.stream().map(Repair::name).toList(), fired);
    return new ImportFixer.Fixes(changed, notes);
  }

  private static void touchedAdd(List<String> touched, String path) {
    touched.remove(path);
    touched.add(path);
  }

  private static String firstErrors(BuildScore score) {
    if (score.firstErrors().isEmpty()) {
      return "";
    }
    StringBuilder sb = new StringBuilder(" — ");
    score.firstErrors().forEach(e -> sb.append('`').append(e.replace('`', '\'')).append("` "));
    return sb.toString().stripTrailing();
  }

  /**
   * Puts files back as they were before a round: old content rewritten, files the round created
   * deleted.
   *
   * @param before path → content before the round ({@code null}: didn't exist)
   * @param files the project's files, updated
   * @param repoDir the repo root
   */
  static void restore(Map<String, String> before, Map<String, String> files, File repoDir) {
    for (Map.Entry<String, String> e : before.entrySet()) {
      if (e.getValue() == null) {
        files.remove(e.getKey());
        AppGenerator.delete(repoDir, e.getKey());
      } else {
        files.put(e.getKey(), e.getValue());
        AppGenerator.writeFiles(Map.of(e.getKey(), e.getValue()), repoDir);
      }
    }
  }

  // With -PgitAgentCopyTo=dir, each jar is copied into that folder of the build and the copy is
  // printed: in the sandbox the jars are in the VM's own Gradle cache, which the host can't read.
  private static final String CLASSPATH_SCRIPT =
      "allprojects {\n"
          + "  tasks.register('gitAgentClasspath') {\n"
          + "    def cp = configurations.findByName('testCompileClasspath')\n"
          + "    def to = findProperty('gitAgentCopyTo')\n"
          + "    def dir = to == null ? null : rootProject.file(to)\n"
          + "    doLast { if (cp != null) { int n = 0; cp.files.each { f ->\n"
          + "      if (dir != null && f.isFile()) { dir.mkdirs()\n"
          + "        def c = new File(dir, (n++) + '-' + f.name)\n"
          + "        java.nio.file.Files.copy(f.toPath(), c.toPath(),"
          + " java.nio.file.StandardCopyOption.REPLACE_EXISTING)\n"
          + "        println('CP ' + c) } else { println('CP ' + f) } } } }\n"
          + "  }\n"
          + "}\n";

  /** Where a sandboxed build's classpath script and jar copies go, inside the app's build/. */
  static final String SANDBOX_CLASSPATH_DIR = "build/git-agent-classpath";

  /**
   * The Gradle app's test compile classpath, for {@link ImportFixer}: an init script adds a task
   * that prints it. Empty if the repo has no wrapper or Gradle fails. In the sandbox the script is
   * written into the app's {@code build/} (the VM sees only the app's folder) and the jars are
   * copied there.
   *
   * @param repoDir the repo root
   * @return jars and class folders
   */
  List<File> testClasspath(File repoDir) {
    if (!new File(repoDir, "gradlew").isFile()) {
      return List.of();
    }
    boolean sandboxed = verifier.sandboxed();
    try {
      Path script;
      String scriptArg;
      if (sandboxed) {
        Path dir = repoDir.toPath().resolve(SANDBOX_CLASSPATH_DIR);
        Files.createDirectories(dir);
        script = dir.resolve("classpath.gradle");
        scriptArg = SANDBOX_CLASSPATH_DIR + "/classpath.gradle";
      } else {
        script = Files.createTempFile("git-agent-classpath", ".gradle");
        scriptArg = script.toString();
      }
      try {
        Files.writeString(script, CLASSPATH_SCRIPT);
        BuildVerifier.Result r =
            build(
                repoDir,
                "./gradlew -q --console=plain --init-script '"
                    + scriptArg
                    + "' gitAgentClasspath"
                    + (sandboxed ? " -PgitAgentCopyTo=" + SANDBOX_CLASSPATH_DIR + "/jars" : ""));
        return r.output()
            .lines()
            .filter(l -> l.startsWith("CP "))
            .map(l -> new File(l.substring(3).strip()))
            .toList();
      } finally {
        Files.deleteIfExists(script);
      }
    } catch (IOException e) {
      log.warn("AppGenerator: no classpath for {}: {}", repoDir, e.getMessage());
      return List.of();
    }
  }

  /** Builds after fixes without a model, per round, at most. */
  static final int MAX_MODEL_FREE_PASSES = 4;

  /**
   * The files of a templated app a repair round leaves alone: git-agent's CRUD files (but for the
   * rewritable rules and routes) and the scaffold's sources, which the sample builds check. Run
   * 41's first API round rewrote the application class, the seeder and a service for three failing
   * tests of a coder-written endpoint.
   *
   * @param spec the app
   * @return the paths; empty for an app without a domain model
   */
  Set<String> templated(AppGenerator.Spec spec) {
    if (spec.model() == null) {
      return Set.of();
    }
    Set<String> paths = new LinkedHashSet<>();
    generator.starterFiles(spec).keySet().stream()
        .filter(p -> p.matches(".*\\.(java|ts|tsx)$") && !generator.rewritable(spec, p))
        .forEach(paths::add);
    return paths;
  }

  private static final List<String> CANDIDATE_NAMES = List.of("repair coder", "plain coder");

  /**
   * One repair tried in a round: the files it changes (null to delete), the build with them, and
   * its score.
   */
  private record Trial(
      int index, Map<String, String> changes, BuildVerifier.Result result, BuildScore score) {}

  /**
   * The repairs a round tries: the repair coder's (thinking, edits for long files), and with {@code
   * bestOfTwo} also the plain coder's whole files, both written at the same time.
   */
  private List<Map<String, String>> candidates(
      AppGenerator.Spec spec,
      String plan,
      Map<String, String> files,
      List<AppGenerator.Action> actions,
      String diagnosis,
      String buildOutput,
      boolean testsOnly,
      boolean bestOfTwo) {
    if (!bestOfTwo) {
      return List.of(
          candidate(spec, plan, files, actions, diagnosis, buildOutput, testsOnly, false));
    }
    try (var pool = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
      var repair =
          pool.submit(
              () ->
                  candidate(spec, plan, files, actions, diagnosis, buildOutput, testsOnly, false));
      var plain =
          pool.submit(
              () -> candidate(spec, plan, files, actions, diagnosis, buildOutput, testsOnly, true));
      return List.of(repair.get(), plain.get());
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Interrupted while writing repairs", e);
    } catch (java.util.concurrent.ExecutionException e) {
      throw new IllegalStateException("A repair failed: " + e.getCause(), e);
    }
  }

  // The new content of each action's file (null to delete); unchanged files are left out.
  private Map<String, String> candidate(
      AppGenerator.Spec spec,
      String plan,
      Map<String, String> files,
      List<AppGenerator.Action> actions,
      String diagnosis,
      String buildOutput,
      boolean testsOnly,
      boolean plain) {
    Map<String, String> changes = new LinkedHashMap<>();
    for (AppGenerator.Action action : actions) {
      String path = action.path();
      if (action.delete()) {
        if (files.containsKey(path)) {
          changes.put(path, null);
        }
        continue;
      }
      String task =
          !testsOnly
              ? String.format(
                  REPAIR_TASK,
                  buildOutput + FailingCases.missingTextHint(buildOutput, files),
                  PlanText.planLine(diagnosis, path),
                  path)
              // A test that doesn't exist yet (the coverage gate's) is written from its subject.
              : !RepairHints.isTestFile(path)
                  // A main file a stalled tests-only round names (codeFrameLines).
                  ? String.format(
                      REPAIR_TASK, buildOutput, PlanText.planLine(diagnosis, path), path)
                  : files.containsKey(path)
                      ? String.format(
                          TEST_REPAIR_TASK,
                          buildOutput
                              + RepairHints.stubbingHint(buildOutput)
                              + FailingCases.missingTextHint(buildOutput, files),
                          RepairHints.codeUnderTest(path, files),
                          path)
                      : RepairHints.testTask(path, files);
      // Repairs reason first and edit long files (fixFile); the plain coder rewrites them whole.
      String content =
          plain
              ? generator.writeFile(spec, plan, files, path, task, files.get(path))
              : generator.fixFile(spec, plan, files, path, task);
      if (!content.isBlank()) {
        changes.put(packagePath(path, content), content);
      }
    }
    return changes;
  }

  // A Java source's package, and the folders under src/<set>/java/ it belongs in.
  private static final Pattern PACKAGE_LINE = Pattern.compile("(?m)^package\\s+([\\w.]+)\\s*;");

  private static final Pattern JAVA_SOURCE =
      Pattern.compile("^(.*?src/(?:main|test)/java/)(.+)/([^/]+\\.java)$");

  /**
   * The path a Java source belongs at by its {@code package} line. Run 85's repair round wrote six
   * files of {@code com.example.resumecustomizer.service} under {@code com/example/resomizer/}, a
   * misspelled folder: every class was a duplicate and the round was undone. A file whose folder
   * doesn't match its package goes to the package's folder (replacing the file there), so a typo in
   * a path costs nothing.
   *
   * @param path the path the model was asked to write
   * @param content what it wrote
   * @return the package's path for a Java source under {@code src/main/java} or {@code
   *     src/test/java}; otherwise {@code path}
   */
  static String packagePath(String path, String content) {
    Matcher file = JAVA_SOURCE.matcher(path);
    Matcher pkg = PACKAGE_LINE.matcher(content);
    if (!file.matches() || !pkg.find()) {
      return path;
    }
    String folder = pkg.group(1).replace('.', '/');
    if (folder.equals(file.group(2))) {
      return path;
    }
    String target = file.group(1) + folder + "/" + file.group(3);
    log.info("AppGenerator: {} declares package {}; written to {}", path, pkg.group(1), target);
    return target;
  }

  // Builds the app with one repair applied, then puts the files back; null if it changes nothing.
  private @Nullable Trial trial(
      int index,
      Map<String, String> changes,
      AppGenerator.Spec spec,
      File repoDir,
      String command,
      Map<String, String> files) {
    if (changes.isEmpty()) {
      return null;
    }
    Map<String, String> before = applyCandidate(changes, files, repoDir);
    BuildVerifier.Result result = appBuild(spec, repoDir, command, files);
    BuildScore score = BuildScore.of(result, files);
    restore(before, files, repoDir);
    return new Trial(index, changes, result, score);
  }

  /**
   * Writes a repair's files (deleting those mapped to null) and returns what they held before.
   *
   * @param changes path → new content, or null to delete
   * @param files the project's files, updated
   * @param repoDir the repo root
   * @return path → previous content, null where the file didn't exist
   */
  static Map<String, String> applyCandidate(
      Map<String, String> changes, Map<String, String> files, File repoDir) {
    Map<String, String> before = new LinkedHashMap<>();
    changes.forEach(
        (path, content) -> {
          before.put(path, files.get(path));
          if (content == null) {
            files.remove(path);
            AppGenerator.delete(repoDir, path);
          } else {
            files.put(path, content);
            AppGenerator.writeFiles(Map.of(path, content), repoDir);
          }
        });
    return before;
  }

  // Plain test output: no color codes, and Testing Library's DOM dump on a failed query cut from
  // 7000 characters to 1500, so the failures themselves fit in the output the repairs read.
  static final Map<String, String> QUIET_TEST_OUTPUT =
      Map.of("NO_COLOR", "1", "FORCE_COLOR", "0", "COLORS", "false", "DEBUG_PRINT_LIMIT", "1500");

  private BuildVerifier.Result build(File repoDir, String command) {
    GitAgentProperties.CreateApp cfg = props.getCreateApp();
    String extra = cfg.getExtraPath() == null ? "" : cfg.getExtraPath().strip();
    Map<String, String> env = new LinkedHashMap<>(QUIET_TEST_OUTPUT);
    if (!extra.isEmpty()) {
      env.put("PATH", extra + File.pathSeparator + System.getenv().getOrDefault("PATH", ""));
    }
    return verifier.run(repoDir, command, cfg.getBuildTimeout(), env);
  }
}

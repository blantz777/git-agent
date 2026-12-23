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
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import net.blantz.gitagent.GitFixture;
import net.blantz.gitagent.forgejo.ForgejoClient.PullInfo;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PullReviserTest {

  private static final String BRANCH = "git-agent/fix-issue/main/1";

  @TempDir Path tmp;
  private GitFixture fx;
  private File fork;
  private final List<String> plannerPrompts = new CopyOnWriteArrayList<>();
  private final List<String> coderPrompts = new CopyOnWriteArrayList<>();

  @BeforeEach
  void setUp() {
    // The repo is <tmp>/ai/server.git, git-agent's fork <tmp>/git-agent/server.git with the PR's
    // branch, which changed Foo.
    fx = GitFixture.create(tmp.resolve("ai"));
    fx.props.getVerify().setEnabled(false);
    fork = tmp.resolve("git-agent/server.git").toFile();
    fx.git.run(
        tmp.toFile(), "clone", "--bare", "--quiet", fx.server.getAbsolutePath(), fork.getPath());
    File seed = fx.newClone();
    fx.git.run(seed, "checkout", "--quiet", "-b", BRANCH);
    GitFixture.write(seed, GitFixture.FOO_PATH, GitFixture.FOO.replace("one()", "uno()"));
    fx.git.run(seed, "commit", "--quiet", "-am", "rename one");
    fx.git.run(seed, "push", "--quiet", fork.getAbsolutePath(), BRANCH);
  }

  private PullReviser reviser(Function<String, String> planner, Function<String, String> coder) {
    return new PullReviser(
        fx.workspace,
        fx.git,
        GitFixture.model(
            p -> {
              plannerPrompts.add(p);
              return planner.apply(p);
            }),
        GitFixture.model(
            p -> {
              coderPrompts.add(p);
              return coder.apply(p);
            }),
        new BuildVerifier(fx.props),
        fx.props);
  }

  private static PullInfo pr() {
    return new PullInfo(
        "server",
        8,
        "fix_issue: rename one",
        "## Fix applied",
        BRANCH,
        "sha",
        "main",
        List.of("git-agent"),
        "u8");
  }

  private String forkFile(String path) {
    return fx.git.run(fork, "show", BRANCH + ":" + path);
  }

  @Test
  void revisesThePullRequestsBranch() {
    PullReviser.Outcome outcome =
        reviser(
                p -> "1. " + GitFixture.FOO_PATH + " — call it primero\n",
                p -> GitFixture.FOO.replace("one()", "primero()"))
            .revise("demo", pr(), "Call it primero, not uno.", "the review", "comment:1");

    assertThat(outcome.pushed()).isTrue();
    assertThat(outcome.summary())
        .contains("`" + GitFixture.FOO_PATH + "`")
        .contains("**Commit:**")
        .contains("**Build check:**");
    assertThat(forkFile(GitFixture.FOO_PATH)).contains("primero()");
    assertThat(fx.git.run(fork, "log", "-1", "--format=%s", BRANCH))
        .startsWith("Revise: the review [git-agent]");
    assertThat(plannerPrompts.get(0))
        .contains("Call it primero, not uno.")
        .contains("fix_issue: rename one")
        .contains("+  public int uno()");
    assertThat(outcome.summary())
        .startsWith("**Changed:** `" + GitFixture.FOO_PATH + "`   \n")
        .doesNotContain("Merged");
    assertThat(coderPrompts).hasSize(1);
    assertThat(coderPrompts.get(0))
        .contains("Call it primero, not uno.")
        .contains("public int uno()")
        .doesNotContain("(a new file)");
    // The repo itself is untouched, and the clone is gone.
    assertThat(fx.serverBranches()).doesNotContain(BRANCH);
    assertThat(new File(fx.workRoot(), "revise-pr").list()).isEmpty();
  }

  @Test
  void thePlannerSeesTheRepoContext() {
    PullReviser r =
        reviser(
            p -> "1. " + GitFixture.FOO_PATH + " — call it primero\n",
            p -> GitFixture.FOO.replace("one()", "primero()"));
    r.setRepoContext(
        new RepoContext(fx.git, fx.props) {
          @Override
          public String section(
              java.io.File tree, String repo, String query, java.util.Set<String> changing) {
            return "\n\nREPO-CONTEXT for " + repo + " / " + changing;
          }
        });
    r.revise("demo", pr(), "Call it primero, not uno.", "the review", "comment:1");
    assertThat(plannerPrompts.get(0)).contains("REPO-CONTEXT for demo / []");
  }

  @Test
  void aRevisionPushedEarlierIsNotMadeAgain() {
    PullReviser first =
        reviser(
            p -> "1. " + GitFixture.FOO_PATH, p -> GitFixture.FOO.replace("one()", "primero()"));
    assertThat(first.revise("demo", pr(), "Call it primero.", "comment 12", "comment:12").pushed())
        .isTrue();
    assertThat(fx.git.run(fork, "log", "-1", "--format=%B", BRANCH))
        .contains("\n\ngit-agent-answered: comment:12");
    String tip = fx.git.run(fork, "rev-parse", "--short", BRANCH).strip();
    plannerPrompts.clear();

    // The reply was never posted, so the scanner asks again: nothing new is made.
    PullReviser.Outcome again = first.revise("demo", pr(), "Call it primero.", "x", "comment:12");
    assertThat(again.pushed()).isTrue();
    assertThat(again.summary()).contains("`" + tip + "`").contains("pushed earlier");
    assertThat(plannerPrompts).isEmpty();
    assertThat(fx.git.run(fork, "rev-parse", "--short", BRANCH).strip()).isEqualTo(tip);

    // Another key whose number starts the same is a new request.
    reviser(p -> "I would rather not.", p -> "x").revise("demo", pr(), "x", "x", "comment:1");
    assertThat(plannerPrompts).hasSize(1);
  }

  @Test
  void theBaseBranchIsMergedInFirst() {
    fx.pushCommit("main", "NEWS.md", "news\n", "news on main");

    PullReviser.Outcome outcome =
        reviser(p -> "1. " + GitFixture.BAR_PATH, p -> GitFixture.BAR.replace("bar", "barra"))
            .revise("demo", pr(), "Rename bar.", "the review", "comment:1");

    assertThat(outcome.pushed()).isTrue();
    assertThat(forkFile("NEWS.md")).isEqualTo("news\n");
    assertThat(fx.git.run(fork, "log", "--format=%B", BRANCH))
        .contains("Merge main into " + BRANCH + " [git-agent]\n\ngit-agent-answered: comment:1");
    assertThat(forkFile(GitFixture.BAR_PATH)).contains("barra");
    // Bar isn't in the pull request's diff: the coder is shown the file as it is.
    assertThat(coderPrompts.get(0)).contains(GitFixture.BAR.strip());
    assertThat(outcome.summary())
        .startsWith("Merged `main` in first.  \n**Changed:** `" + GitFixture.BAR_PATH + "`   \n");
  }

  @Test
  void aMergeAloneIsPushedWithoutARevisionCommit() {
    fx.pushCommit("main", "NEWS.md", "news\n", "news on main");

    PullReviser.Outcome outcome =
        reviser(p -> "1. " + GitFixture.BAR_PATH, p -> GitFixture.BAR)
            .revise("demo", pr(), "Keep bar.", "the review", "comment:1");

    assertThat(outcome.pushed()).isTrue();
    assertThat(outcome.summary())
        .startsWith("Merged `main` in first.  \n")
        .doesNotContain("**Changed:**")
        .contains("**Commit:** `");
    assertThat(forkFile("NEWS.md")).isEqualTo("news\n");
    assertThat(fx.git.run(fork, "log", "-1", "--format=%s", BRANCH))
        .startsWith("Merge main into " + BRANCH);
  }

  @Test
  void atMostTenFilesAreChanged() {
    StringBuilder plan = new StringBuilder();
    for (int i = 0; i <= PullReviser.MAX_FILES; i++) {
      plan.append(i + 1).append(". src/main/java/com/example/N").append(i).append(".java\n");
    }
    reviser(p -> plan.toString(), p -> "class N {}")
        .revise("demo", pr(), "Add them.", "the review", "comment:1");

    assertThat(coderPrompts).hasSize(PullReviser.MAX_FILES);
    assertThat(coderPrompts.get(PullReviser.MAX_FILES - 1)).contains("N9.java");
  }

  @Test
  void aBlankAnswerWritesNothingAndAFailedBuildOfNothingIsNotRetried() throws Exception {
    Path runs = tmp.resolve("runs.txt");
    fx.props.getVerify().setEnabled(true);
    fx.props.getVerify().setCommand("echo run >> " + runs + "; exit 1");

    PullReviser.Outcome outcome =
        reviser(p -> "1. src/main/java/com/example/New.java", p -> "")
            .revise("demo", pr(), "Add New.", "the review", "comment:1");

    assertThat(outcome.pushed()).isFalse();
    assertThat(outcome.summary())
        .isEqualTo("The revision made no change, so nothing was committed.");
    assertThat(java.nio.file.Files.readAllLines(runs)).containsExactly("run");
    assertThat(coderPrompts).hasSize(1);
  }

  @Test
  void aConflictWithTheBaseIsLeftToYou() {
    fx.pushCommit("main", GitFixture.FOO_PATH, GitFixture.FOO.replace("one()", "eins()"), "eins");

    PullReviser.Outcome outcome =
        reviser(p -> "1. " + GitFixture.FOO_PATH, p -> "x")
            .revise("demo", pr(), "x", "x", "comment:1");

    assertThat(outcome.pushed()).isFalse();
    assertThat(outcome.summary()).contains("conflicts").contains("`main`");
    assertThat(plannerPrompts).isEmpty();
  }

  @Test
  void noFilesNamedOrNoChangeMakesNoCommit() {
    PullReviser.Outcome none =
        reviser(p -> "I would rather not.", p -> "x").revise("demo", pr(), "x", "x", "comment:1");
    assertThat(none.pushed()).isFalse();
    assertThat(none.summary())
        .contains("couldn't tell which files")
        .contains("I would rather not.");

    PullReviser.Outcome same =
        reviser(
                p -> "1. " + GitFixture.FOO_PATH + "\n2. ../escape.txt\n3. " + GitFixture.FOO_PATH,
                p -> GitFixture.FOO.replace("one()", "uno()"))
            .revise("demo", pr(), "x", "x", "comment:1");
    assertThat(same.pushed()).isFalse();
    assertThat(same.summary()).contains("no change");
    assertThat(coderPrompts).hasSize(1);
  }

  @Test
  void aNewFileAndABuildThatFailsOnceAreHandled() {
    fx.props.getVerify().setEnabled(true);
    fx.props.getVerify().setCommand("grep -q checked src/main/java/com/example/New.java");
    String path = "src/main/java/com/example/New.java";

    PullReviser.Outcome outcome =
        reviser(
                p -> "1. " + path + " — new",
                p ->
                    p.contains("failed to compile")
                        ? "class New { /* checked */ }"
                        : "class New {}")
            .revise("demo", pr(), "Add New.", "the comment", "comment:1");

    assertThat(outcome.pushed()).isTrue();
    assertThat(forkFile(path)).contains("checked");
    assertThat(coderPrompts.get(0)).contains("(a new file)");
    assertThat(coderPrompts).hasSize(2);
  }

  @Test
  void aPlannedProtectedPathGoesBackToYou() {
    PullReviser.Outcome outcome =
        reviser(p -> "1. build.gradle — add a plugin\n2. " + GitFixture.FOO_PATH, p -> "x")
            .revise("demo", pr(), "Add a plugin.", "the review", "comment:1");

    assertThat(outcome.pushed()).isFalse();
    assertThat(outcome.needsYou()).isTrue();
    assertThat(outcome.summary())
        .startsWith("This revision would change `build.gradle`")
        .contains("git-agent.protected-paths.allow-changes=true");
    assertThat(coderPrompts).isEmpty();
  }

  @Test
  void aProtectedFileTheBuildChangedIsNeverPushed() {
    fx.props.getVerify().setEnabled(true);
    fx.props
        .getVerify()
        .setCommand("mkdir -p .forgejo/workflows && echo x > .forgejo/workflows/ci.yml");
    String before = fx.git.run(fork, "rev-parse", BRANCH).strip();

    PullReviser.Outcome outcome =
        reviser(p -> "1. " + GitFixture.FOO_PATH, p -> GitFixture.FOO.replace("one()", "uno2()"))
            .revise("demo", pr(), "Rename.", "the review", "comment:1");

    assertThat(outcome.needsYou()).isTrue();
    assertThat(outcome.summary())
        .contains("`.forgejo/workflows/ci.yml`")
        .contains("(or its build check)")
        .endsWith("Nothing was pushed.");
    assertThat(fx.git.run(fork, "rev-parse", BRANCH).strip()).isEqualTo(before);
  }

  @Test
  void protectedPathsMayBeAllowed() {
    fx.props.getProtectedPaths().setAllowChanges(true);
    PullReviser.Outcome outcome =
        reviser(p -> "1. settings.gradle", p -> "rootProject.name = 'server'\n")
            .revise("demo", pr(), "Name it.", "the review", "comment:1");
    assertThat(outcome.pushed()).isTrue();
    assertThat(outcome.needsYou()).isFalse();
    assertThat(forkFile("settings.gradle")).contains("server");
  }
}

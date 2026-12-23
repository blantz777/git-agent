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
package net.blantz.gitagent.pulls;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import net.blantz.gitagent.GitFixture;
import net.blantz.gitagent.forgejo.ForgejoClient;
import net.blantz.gitagent.forgejo.ForgejoClient.Comment;
import net.blantz.gitagent.forgejo.ForgejoClient.Issue;
import net.blantz.gitagent.forgejo.ForgejoClient.Pull;
import net.blantz.gitagent.forgejo.ForgejoClient.PullInfo;
import net.blantz.gitagent.forgejo.ForgejoException;
import net.blantz.gitagent.status.ToolRunTracker;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

class AppIssuesTest {

  @TempDir Path tmp;
  private GitFixture fx;
  private final ForgejoClient forgejo = mock(ForgejoClient.class);
  private final ToolRunTracker tracker = new ToolRunTracker();
  private File remotes;
  private AppIssues apps;

  /** What the enhancer was given: the name, each folder's name, the change. */
  private final List<String> asked = new ArrayList<>();

  /** The repos the enhancer commits in; null makes it fail. */
  private Set<String> changes = Set.of();

  private final SimpleMeterRegistry registry = new SimpleMeterRegistry();

  @AfterEach
  void removeRegistry() {
    Metrics.removeRegistry(registry);
  }

  /** The apps' pull-request answers with {@code outcome}. */
  private double answers(String outcome) {
    return registry
        .find("gitagent.pulls.answers")
        .tags("repos", "apps", "outcome", outcome)
        .counters()
        .stream()
        .mapToDouble(Counter::count)
        .sum();
  }

  @BeforeEach
  void setUp() throws Exception {
    Metrics.addRegistry(registry);
    fx = GitFixture.create(tmp.resolve("fx"));
    fx.props.getPulls().setEnabled(true);
    fx.props.getApps().setEnabled(true);
    remotes = tmp.resolve("remotes").toFile();
    Files.createDirectories(remotes.toPath());
    fx.props.getApps().setRepoUrlTemplate(remotes.getPath() + "/{name}.git");
    when(forgejo.configured()).thenReturn(true);
    when(forgejo.orgRepos())
        .thenReturn(List.of("app-requests", "vet-app", "vet-api", "vet-web", "other"));
    when(forgejo.createPullInRepo(anyString(), anyString(), anyString(), anyString(), anyString()))
        .thenAnswer(inv -> new Pull(4, "https://f/apps/" + inv.getArgument(0) + "/pulls/4"));
    apps =
        new AppIssues(
            fx.props,
            forgejo,
            tracker,
            (name, repos, change) -> {
              asked.add(name + " " + repos.stream().map(File::getName).toList() + " " + change);
              if (changes == null) {
                throw new IllegalStateException("the coder is down");
              }
              for (File repo : repos) {
                if (changes.contains(repo.getName())) {
                  Files.writeString(repo.toPath().resolve("change.txt"), change);
                  fx.git.run(repo, "add", ".");
                  fx.git.run(repo, "commit", "-q", "-m", "feat: " + change + " [git-agent]");
                }
              }
              return "# App enhanced: " + name;
            },
            fx.git,
            fx.workspace);
    apps.setPause(ms -> {});
    remote("vet-app");
    remote("vet-api");
    remote("vet-web");
  }

  // An app's repo on "Forgejo", its app on master.
  private void remote(String name) throws Exception {
    File dir = tmp.resolve("src").resolve(name).toFile();
    Files.createDirectories(dir.toPath());
    Files.writeString(dir.toPath().resolve("README.md"), "# " + name + "\n");
    fx.git.run(dir, "init", "-q", "-b", "master");
    fx.git.run(dir, "add", ".");
    fx.git.run(dir, "commit", "-q", "-m", "chore: initial scaffold — Vets [git-agent]");
    fx.git.run(remotes, "init", "-q", "--bare", name + ".git");
    fx.git.run(dir, "push", "-q", new File(remotes, name + ".git").getPath(), "master");
  }

  private File bare(String name) {
    return new File(remotes, name + ".git");
  }

  private static Issue issue(String repo, int number, String body, String... labels) {
    List<String> all = new ArrayList<>(List.of("git-agent"));
    all.addAll(List.of(labels));
    return new Issue(repo, number, "Search", body, all, "https://f/apps/" + repo + "/2", "brian");
  }

  private static PullInfo pull(String repo, int number, String branch, String... labels) {
    return new PullInfo(
        repo,
        number,
        "enhance_app: Search",
        "",
        branch,
        "abc",
        "master",
        List.of(labels),
        "https://f/apps/" + repo + "/pulls/" + number);
  }

  @Test
  void anIssueChangesTheWholeAppAndOpensAPullRequestPerChangedRepo() throws Exception {
    changes = Set.of("vet-app", "vet-api");
    when(forgejo.openIssues("vet-app", "git-agent"))
        .thenReturn(List.of(issue("vet-app", 2, "### Description\n\nAdd a search page\n")));

    assertThat(apps.workNext()).isTrue();

    assertThat(asked).containsExactly("vet-app [vet-app, vet-api] Add a search page");
    String branch = "git-agent/enhance/vet-app-2";
    for (String repo : List.of("vet-app", "vet-api")) {
      assertThat(fx.git.run(bare(repo), "log", "-1", "--format=%s", branch).strip())
          .isEqualTo("feat: Add a search page [git-agent]");
      verify(forgejo).setLabels(repo, 4, List.of("git-agent"));
      verify(forgejo).requestReview(repo, 4, List.of("brian"));
    }
    ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
    verify(forgejo)
        .createPullInRepo(
            eq("vet-app"), eq(branch), eq("master"), eq("enhance_app: Search"), body.capture());
    assertThat(body.getValue())
        .startsWith("git-agent's change for apps/vet-app#2 (Closes #2).")
        .contains("# App enhanced: vet-app");
    verify(forgejo)
        .createPullInRepo(eq("vet-api"), eq(branch), eq("master"), anyString(), body.capture());
    assertThat(body.getValue()).startsWith("git-agent's change for apps/vet-app#2. Comment");
    verify(forgejo)
        .comment(eq("vet-app"), eq(2), contains("(`vet-app`, `vet-api`). It takes a while"));
    verify(forgejo)
        .comment(
            eq("vet-app"),
            eq(2),
            contains(
                "- `vet-app`: https://f/apps/vet-app/pulls/4\n"
                    + "- `vet-api`: https://f/apps/vet-api/pulls/4"));
    verify(forgejo).setLabels("vet-app", 2, List.of("git-agent", "pr-open"));
    assertThat(tracker.recent()).extracting(r -> r.tool()).containsExactly("enhance_app");
    // The clones are gone.
    assertThat(new File(fx.props.getWorkspace(), "work/apps").list()).isNullOrEmpty();
  }

  @Test
  void onlyTheReposThatChangedGetAPullRequestAndThePullIsRetried() throws Exception {
    changes = Set.of("vet-api");
    when(forgejo.openIssues("vet-api", "git-agent"))
        .thenReturn(List.of(issue("vet-api", 5, "Make names unique")));
    when(forgejo.createPullInRepo(anyString(), anyString(), anyString(), anyString(), anyString()))
        .thenThrow(new ForgejoException("not found", 404, null))
        .thenReturn(new Pull(9, "https://f/apps/vet-api/pulls/9"));
    List<Long> waits = new ArrayList<>();
    apps.setPause(waits::add);

    assertThat(apps.workNext()).isTrue();

    // vet-api goes with vet (none here), vet-app, vet-web: the API first in the folders.
    assertThat(asked)
        .containsExactly("vet [vet-api, vet-app, vet-web] Search\n\nMake names unique");
    assertThat(waits).containsExactly(AppIssues.PULL_WAIT_MS);
    verify(forgejo)
        .comment(eq("vet-api"), eq(5), contains("- `vet-api`: https://f/apps/vet-api/pulls/9"));
  }

  @Test
  void noChangeAFailureOrTooManyTriesGoBackToYou() throws Exception {
    when(forgejo.openIssues("vet-app", "git-agent"))
        .thenReturn(List.of(issue("vet-app", 2, "x")))
        .thenReturn(List.of(issue("vet-app", 3, "x")))
        .thenReturn(List.of(issue("vet-app", 4, "x")));

    assertThat(apps.workNext()).isTrue();
    changes = null;
    assertThat(apps.workNext()).isTrue();
    changes = Set.of("vet-app");
    when(forgejo.createPullInRepo(anyString(), anyString(), anyString(), anyString(), anyString()))
        .thenThrow(new ForgejoException("not found", 404, null));
    assertThat(apps.workNext()).isTrue();

    verify(forgejo).comment(eq("vet-app"), eq(2), contains("enhance_app changed nothing."));
    verify(forgejo).comment(eq("vet-app"), eq(2), contains("<summary>enhance_app's report"));
    verify(forgejo)
        .comment(eq("vet-app"), eq(3), contains("couldn't change the app: the coder is down"));
    verify(forgejo).comment(eq("vet-app"), eq(4), contains("couldn't change the app: not found"));
    verify(forgejo).setLabels("vet-app", 3, List.of("needs-you"));
  }

  @Test
  void aCloneThatFailsGoesBack() throws Exception {
    // "other" has no repo on "Forgejo" to clone.
    when(forgejo.openIssues("other", "git-agent")).thenReturn(List.of(issue("other", 1, "x")));

    assertThat(apps.workNext()).isTrue();

    assertThat(asked).isEmpty();
    verify(forgejo).comment(eq("other"), eq(1), contains("couldn't change the app"));
  }

  @Test
  void theOrderAndWhatIsLeftAlone() {
    when(forgejo.openIssues("vet-app", "git-agent"))
        .thenReturn(
            List.of(
                issue("vet-app", 1, "x"),
                issue("vet-app", 7, "x", "pr-open"),
                issue("vet-app", 8, "x", "on-hold")));
    when(forgejo.openIssues("vet-web", "git-agent"))
        .thenThrow(new ForgejoException("down", 502, null));
    when(forgejo.openIssues("vet-api", "git-agent"))
        .thenReturn(List.of(issue("vet-api", 9, "x", "in-progress")));
    ForgejoClient.Comment claim = new ForgejoClient.Comment(1, "git-agent", AppIssues.CLAIM + ".");
    when(forgejo.comments("vet-api", 9)).thenReturn(List.of(claim, claim, claim));

    assertThat(apps.workNext()).isTrue();

    // The one claimed before goes first; it had its three tries.
    verify(forgejo).comment(eq("vet-api"), eq(9), contains("started this 3 times"));
    verify(forgejo, never()).comment(eq("vet-app"), anyInt(), anyString());
    verify(forgejo, never()).openIssues(eq("app-requests"), anyString());
  }

  @Test
  void anIssueFromSomeoneNotAllowedGoesBackAndAFailedHandBackIsLogged() {
    when(forgejo.openIssues("vet-app", "git-agent"))
        .thenReturn(
            List.of(new Issue("vet-app", 6, "x", "y", List.of("git-agent"), "u", "mallory")))
        .thenReturn(
            List.of(new Issue("vet-app", 7, "x", "y", List.of("git-agent"), "u", "mallory")));

    assertThat(apps.workNext()).isTrue();
    verify(forgejo).comment(eq("vet-app"), eq(6), contains("`mallory` isn't one of them"));

    org.mockito.Mockito.doThrow(new ForgejoException("down", 502, null))
        .when(forgejo)
        .comment(anyString(), anyInt(), anyString());
    assertThat(apps.workNext()).isTrue();
    verify(forgejo, never()).setLabels(eq("vet-app"), eq(7), org.mockito.ArgumentMatchers.any());
  }

  @Test
  void nothingWhenOffEmptyOrUnreadable() {
    assertThat(apps.workNext()).isFalse();
    assertThat(apps.reviseNext()).isFalse();
    when(forgejo.orgRepos()).thenThrow(new ForgejoException("down", 502, null));
    assertThat(apps.workNext()).isFalse();
    assertThat(apps.reviseNext()).isFalse();
    fx.props.getApps().setEnabled(false);
    assertThat(apps.workNext()).isFalse();
    assertThat(apps.reviseNext()).isFalse();
    fx.props.getApps().setEnabled(true);
    fx.props.getPulls().setEnabled(false);
    assertThat(apps.enabled()).isFalse();
    fx.props.getPulls().setEnabled(true);
    when(forgejo.configured()).thenReturn(false);
    assertThat(apps.enabled()).isFalse();
  }

  @Test
  void aCommentOnAnAppsPullRequestIsARevisionOnItsBranch() throws Exception {
    fx.git.run(
        tmp.resolve("src/vet-app").toFile(),
        "push",
        "-q",
        bare("vet-app").getPath(),
        "master:refs/heads/git-agent/enhance/vet-app-2");
    changes = Set.of("vet-app");
    when(forgejo.closedPulls("vet-app"))
        .thenReturn(
            List.of(
                new ForgejoClient.ClosedPull("old", true),
                new ForgejoClient.ClosedPull("gone", false)));
    when(forgejo.deleteBranch("vet-app", "old")).thenReturn(true);
    when(forgejo.openPulls("vet-app"))
        .thenReturn(
            List.of(
                pull("vet-app", 4, "git-agent/enhance/vet-app-2", "git-agent"),
                pull("vet-app", 5, "later", "git-agent")));
    when(forgejo.comments("vet-app", 4))
        .thenReturn(List.of(new Comment(11, "brian", "/git-agent add a sort order")));
    when(forgejo.comments("vet-app", 5))
        .thenReturn(List.of(new Comment(12, "brian", "/git-agent something else")));

    assertThat(apps.reviseNext()).isTrue();

    assertThat(asked).containsExactly("vet-app [vet-app] add a sort order");
    assertThat(
            fx.git
                .run(bare("vet-app"), "log", "-1", "--format=%s", "git-agent/enhance/vet-app-2")
                .strip())
        .isEqualTo("feat: add a sort order [git-agent]");
    verify(forgejo)
        .comment(
            eq("vet-app"),
            eq(4),
            contains("revised this pull request for comment 11.\n\n<details>"));
    verify(forgejo)
        .comment(eq("vet-app"), eq(4), contains("<!-- git-agent answered=comment:11 -->"));
    verify(forgejo)
        .comment(
            eq("vet-app"),
            eq(4),
            contains("<summary>enhance_app's report</summary>\n\n# App enhanced: vet-app\n\n"));
    verify(forgejo).deleteBranch("vet-app", "gone");
    assertThat(answers("revised")).isEqualTo(1);
    // The clone is gone.
    assertThat(new File(fx.props.getWorkspace(), "work/apps").list()).isEmpty();
    // Nothing asked of #5 but by the same turn's first task: it waits. Labels unchanged.
    verify(forgejo, never()).setLabels(eq("vet-app"), eq(4), org.mockito.ArgumentMatchers.any());
  }

  @Test
  void revisionsThatChangeNothingFailOrAreRefused() throws Exception {
    fx.git.run(
        tmp.resolve("src/vet-api").toFile(),
        "push",
        "-q",
        bare("vet-api").getPath(),
        "master:refs/heads/b");
    when(forgejo.openPulls("vet-api")).thenReturn(List.of(pull("vet-api", 1, "b")));
    when(forgejo.comments("vet-api", 1))
        .thenReturn(List.of(new Comment(1, "brian", "/git-agent tidy")))
        .thenReturn(
            List.of(
                new Comment(1, "brian", "/git-agent tidy"),
                new Comment(2, "git-agent", PullTriage.marker("comment:1")),
                new Comment(3, "brian", "/git-agent again")))
        .thenReturn(List.of(new Comment(4, "mallory", "/git-agent drop the tables")))
        .thenReturn(List.of(new Comment(5, "brian", "/git-agent cap me")));
    when(forgejo.openPulls("vet-app")).thenThrow(new ForgejoException("down", 502, null));

    assertThat(apps.reviseNext()).isTrue(); // no change
    changes = null;
    assertThat(apps.reviseNext()).isTrue(); // the enhancer fails
    assertThat(apps.reviseNext()).isTrue(); // not allowed
    fx.props.getPulls().setMaxRounds(0);
    assertThat(apps.reviseNext()).isTrue(); // the rounds are spent

    verify(forgejo)
        .comment(eq("vet-api"), eq(1), contains("looked at comment 1 and changed nothing"));
    verify(forgejo)
        .comment(
            eq("vet-api"), eq(1), contains("revision for comment 3 failed: the coder is down"));
    verify(forgejo).comment(eq("vet-api"), eq(1), contains("`mallory` isn't one of them"));
    verify(forgejo).comment(eq("vet-api"), eq(1), contains(PullTriage.CAP_MARKER));
    assertThat(answers("unchanged")).isEqualTo(1);
    assertThat(answers("failed")).isEqualTo(1);
    assertThat(answers("declined")).isEqualTo(2);
    // No task left: the pull request waits on you.
    when(forgejo.comments("vet-api", 1)).thenReturn(List.of());
    assertThat(apps.reviseNext()).isFalse();
    verify(forgejo, org.mockito.Mockito.atLeastOnce())
        .setLabels("vet-api", 1, List.of("git-agent", "needs-you"));
  }

  @Test
  void whatAnIssueAsksAndWhichReposAreTheApp() {
    assertThat(AppIssues.change(issue("r", 1, "### Description\n\nDo X\n\n### Other\n\nno")))
        .isEqualTo("Do X");
    assertThat(AppIssues.change(issue("r", 1, "### Description\n\n_No response_\n")))
        .isEqualTo("Search\n\n### Description\n\n_No response_");
    assertThat(AppIssues.change(issue("r", 1, ""))).isEqualTo("Search");

    List<String> org = List.of("x", "x-api", "x-app", "y-app", "y-app-api", "y-api", "z");
    assertThat(AppIssues.siblings("x-api", org)).containsExactly("x-api", "x", "x-app");
    assertThat(AppIssues.siblings("y-app", org)).containsExactly("y-app", "y-app-api", "y-api");
    assertThat(AppIssues.siblings("z", org)).containsExactly("z");
    assertThat(AppIssues.appName("x-api")).isEqualTo("x");
    assertThat(AppIssues.appName("x-app")).isEqualTo("x-app");
  }

  @Test
  void aLongTitleIsCut() throws Exception {
    changes = Set.of("vet-app");
    when(forgejo.openIssues("vet-app", "git-agent"))
        .thenReturn(
            List.of(
                new Issue("vet-app", 2, "t".repeat(100), "x", List.of("git-agent"), "u", "brian")));

    apps.workNext();

    ArgumentCaptor<String> title = ArgumentCaptor.forClass(String.class);
    verify(forgejo)
        .createPullInRepo(eq("vet-app"), anyString(), anyString(), title.capture(), anyString());
    assertThat(title.getValue()).hasSize(AppIssues.MAX_TITLE).endsWith("…");
  }

  @Test
  void theDefaultPauseWaitsAndStopsWhenInterrupted() {
    AppIssues plain =
        new AppIssues(fx.props, forgejo, tracker, (n, r, c) -> "", fx.git, fx.workspace);
    java.util.function.LongConsumer pause =
        (java.util.function.LongConsumer)
            org.springframework.test.util.ReflectionTestUtils.getField(plain, "pause");

    pause.accept(1);
    Thread.currentThread().interrupt();
    assertThatThrownBy(() -> pause.accept(1000)).hasMessageContaining("Interrupted");
    assertThat(Thread.interrupted()).isTrue();
  }

  @Test
  void offMeansNoReposAreRead() {
    fx.props.getApps().setEnabled(false);
    assertThat(apps.enabled()).isFalse();
    assertThat(apps.workNext()).isFalse();
    assertThat(apps.reviseNext()).isFalse();
    verify(forgejo, never()).orgRepos();
  }

  @Test
  void issuesWithAPullRequestOrOnHoldAreNotWaiting() {
    when(forgejo.openIssues("vet-app", "git-agent"))
        .thenReturn(
            List.of(issue("vet-app", 7, "x", "pr-open"), issue("vet-app", 8, "x", "on-hold")));

    assertThat(apps.workNext()).isFalse();

    verify(forgejo, never()).comment(anyString(), anyInt(), anyString());
    assertThat(registry.find("gitagent.issues.queued").tag("queue", "app-issues").gauge().value())
        .isZero();
  }

  @Test
  void theIssueInProgressGoesFirstWhateverItsRepo() {
    when(forgejo.openIssues("vet-api", "git-agent"))
        .thenReturn(
            List.of(
                new Issue("vet-api", 1, "x", "y", List.of("git-agent"), "u", "mallory"),
                new Issue("vet-api", 2, "x", "y", List.of("git-agent"), "u", "mallory")));
    when(forgejo.openIssues("vet-app", "git-agent"))
        .thenReturn(
            List.of(
                new Issue(
                    "vet-app", 9, "x", "y", List.of("git-agent", "in-progress"), "u", "mallory")));

    assertThat(apps.workNext()).isTrue();

    verify(forgejo).comment(eq("vet-app"), eq(9), contains("`mallory` isn't one of them"));
    verify(forgejo, never()).comment(eq("vet-api"), anyInt(), anyString());
    assertThat(registry.find("gitagent.issues.queued").tag("queue", "app-issues").gauge().value())
        .isEqualTo(3);
  }

  @Test
  void aClaimedIssueKeepsOneInProgressLabel() {
    when(forgejo.openIssues("other", "git-agent"))
        .thenReturn(List.of(issue("other", 1, "x", "in-progress")));

    assertThat(apps.workNext()).isTrue();

    verify(forgejo).setLabels("other", 1, List.of("git-agent", "in-progress"));
    verify(forgejo).setLabels("other", 1, List.of("needs-you"));
  }

  @Test
  void aWorkspaceThatCantBeMadeGoesBack() throws Exception {
    Path file = Files.writeString(tmp.resolve("a-file"), "x");
    fx.props.setWorkspace(file.toString());
    when(forgejo.openIssues("vet-app", "git-agent")).thenReturn(List.of(issue("vet-app", 2, "x")));

    assertThat(apps.workNext()).isTrue();

    verify(forgejo)
        .comment(
            eq("vet-app"),
            eq(2),
            contains("git-agent couldn't change the app: Can't create " + file + "/work/apps/"));
    assertThat(asked).isEmpty();
  }

  @Test
  void aBranchForgejoNeverKnowsIsTriedSixTimesAndOtherErrorsOnce() {
    changes = Set.of("vet-app");
    when(forgejo.openIssues("vet-app", "git-agent"))
        .thenReturn(List.of(issue("vet-app", 2, "x")))
        .thenReturn(List.of(issue("vet-app", 3, "x")));
    when(forgejo.createPullInRepo(anyString(), anyString(), anyString(), anyString(), anyString()))
        .thenThrow(new ForgejoException("not found", 404, null));
    List<Long> waits = new ArrayList<>();
    apps.setPause(waits::add);

    assertThat(apps.workNext()).isTrue();

    assertThat(waits).containsExactly(2000L, 4000L, 6000L, 8000L, 10000L);
    verify(forgejo, org.mockito.Mockito.times(AppIssues.PULL_ATTEMPTS))
        .createPullInRepo(anyString(), anyString(), anyString(), anyString(), anyString());

    org.mockito.Mockito.doThrow(new ForgejoException("refused", 409, null))
        .when(forgejo)
        .createPullInRepo(anyString(), anyString(), anyString(), anyString(), anyString());
    waits.clear();
    assertThat(apps.workNext()).isTrue();
    assertThat(waits).isEmpty();
    verify(forgejo).comment(eq("vet-app"), eq(3), contains("couldn't change the app: refused"));
  }

  @Test
  void aTitleThatJustFitsIsKept() throws Exception {
    changes = Set.of("vet-app");
    String fits = "t".repeat(AppIssues.MAX_TITLE - "enhance_app: ".length());
    when(forgejo.openIssues("vet-app", "git-agent"))
        .thenReturn(
            List.of(new Issue("vet-app", 2, fits, "x", List.of("git-agent"), "u", "brian")));

    apps.workNext();

    verify(forgejo)
        .createPullInRepo(
            eq("vet-app"), anyString(), anyString(), eq("enhance_app: " + fits), anyString());
  }

  @Test
  void aBlankDescriptionIsNotTheChangeAndALoneRepoIsItsOwnApp() {
    assertThat(AppIssues.change(issue("r", 1, "### Description\n\n   \n### Other\n\nno")))
        .isEqualTo("Search\n\n### Description\n\n   \n### Other\n\nno");
    assertThat(AppIssues.siblings("new", List.of())).containsExactly("new");
    assertThat(AppIssues.siblings("new-web", List.of("new-api", "new-web-api")))
        .containsExactly("new-web", "new-web-api", "new-api");
  }

  @Test
  void aReviewAskingForChangesIsRevisedWithItsLineComments() {
    when(forgejo.openPulls("vet-app")).thenReturn(List.of(pull("vet-app", 4, "master")));
    when(forgejo.reviews("vet-app", 4))
        .thenReturn(
            List.of(new ForgejoClient.Review(3, "REQUEST_CHANGES", "Please fix", "brian", false)));
    when(forgejo.reviewComments("vet-app", 4, 3))
        .thenReturn(List.of(new ForgejoClient.LineComment("README.md", 1, "typo here")));

    assertThat(apps.reviseNext()).isTrue();

    assertThat(asked)
        .singleElement()
        .asString()
        .startsWith("vet-app [vet-app] ")
        .contains("typo here");
    verify(forgejo)
        .comment(eq("vet-app"), eq(4), contains("looked at review 3 and changed nothing"));
  }
}

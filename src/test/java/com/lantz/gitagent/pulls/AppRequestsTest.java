package com.lantz.gitagent.pulls;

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

import com.lantz.gitagent.GitFixture;
import com.lantz.gitagent.forgejo.ForgejoClient;
import com.lantz.gitagent.forgejo.ForgejoClient.Issue;
import com.lantz.gitagent.forgejo.ForgejoClient.Pull;
import com.lantz.gitagent.forgejo.ForgejoException;
import com.lantz.gitagent.status.ToolRunTracker;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

class AppRequestsTest {

  @TempDir Path tmp;
  private GitFixture fx;
  private final ForgejoClient forgejo = mock(ForgejoClient.class);
  private final ToolRunTracker tracker = new ToolRunTracker();
  private final List<AppRequests.Request> asked = new ArrayList<>();
  private String report;
  private AppRequests apps;
  private File remotes;

  private static final String FORM =
      "### Type\n\nreact+backend\n\n### Base name\n\n_No response_\n\n### Port\n\n8190\n\n"
          + "### Description\n\nA vet clinic: owners, pets, visits.\n";

  @BeforeEach
  void setUp() throws Exception {
    fx = GitFixture.create(tmp);
    fx.props.getPulls().setEnabled(true);
    fx.props.getApps().setEnabled(true);
    remotes = tmp.resolve("remotes").toFile();
    fx.props.getApps().setRepoUrlTemplate(remotes.getPath() + "/{name}.git");
    when(forgejo.configured()).thenReturn(true);
    when(forgejo.createPullInRepo(anyString(), anyString(), anyString(), anyString(), anyString()))
        .thenAnswer(inv -> new Pull(1, "https://f/apps/" + inv.getArgument(0) + "/pulls/1"));
    apps =
        new AppRequests(
            fx.props,
            forgejo,
            tracker,
            request -> {
              asked.add(request);
              if (report == null) {
                throw new IllegalStateException("the planner is down");
              }
              return report;
            },
            fx.git);
  }

  private static Issue request(int number, String body, String... labels) {
    List<String> all = new ArrayList<>(List.of("git-agent"));
    all.addAll(List.of(labels));
    return new Issue(
        "app-requests",
        number,
        "Vet clinic",
        body,
        all,
        "https://f/apps/app-requests/" + number,
        "brian");
  }

  // A local repo as create_app leaves it, and its empty stand-in on "Forgejo".
  private File localApp(String name) throws Exception {
    File dir = tmp.resolve("new").resolve(name).toFile();
    Files.createDirectories(dir.toPath());
    Files.writeString(dir.toPath().resolve("README.md"), "# " + name + "\n");
    fx.git.run(dir, "init", "-q", "-b", "main");
    fx.git.run(dir, "add", ".");
    fx.git.run(dir, "commit", "-q", "-m", "chore: initial scaffold — " + name);
    fx.git.run(remotes, "init", "-q", "--bare", name + ".git");
    return dir;
  }

  @Test
  void aRequestBecomesARepoAndAPullRequestPerApp() throws Exception {
    Files.createDirectories(remotes.toPath());
    File api = localApp("vet-api");
    File web = localApp("vet-app");
    report =
        "# App scaffolded: vet\n\n**Local path:** `"
            + api
            + "`\n\nPush to a new remote:\n```bash\ngit push -u origin main\n```\n"
            + "**Local path:** `"
            + web
            + "`\n**Local path:** `"
            + web
            + "`\n";
    when(forgejo.openIssues("app-requests", "git-agent")).thenReturn(List.of(request(3, FORM)));

    assertThat(apps.workNext()).isTrue();

    assertThat(asked)
        .containsExactly(
            new AppRequests.Request(
                "react+backend", "", 8190, "A vet clinic: owners, pets, visits."));
    verify(forgejo).createRepo("vet-api", "Created by git-agent from apps/app-requests#3");
    verify(forgejo).createRepo("vet-app", "Created by git-agent from apps/app-requests#3");
    // main is one empty commit; the branch adds the app on top of it.
    File bare = new File(remotes, "vet-api.git");
    assertThat(fx.git.run(bare, "ls-tree", "-r", "--name-only", "main").strip()).isEmpty();
    assertThat(fx.git.run(bare, "ls-tree", "-r", "--name-only", "create-app").strip())
        .isEqualTo("README.md");
    assertThat(fx.git.run(bare, "log", "--format=%s", "create-app").strip())
        .isEqualTo(
            "chore: initial scaffold — vet-api\n"
                + "Start vet-api (git-agent create_app, apps/app-requests#3)");
    ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
    verify(forgejo)
        .createPullInRepo(
            eq("vet-api"), eq("create-app"), eq("main"), eq("create_app: vet-api"), body.capture());
    assertThat(body.getValue())
        .startsWith("The first version of `vet-api`, created by git-agent for apps/app-requests#3.")
        .doesNotContain("Push to a new remote");
    verify(forgejo).setLabels("vet-api", 1, List.of("git-agent"));
    verify(forgejo).requestReview("vet-api", 1, List.of("brian"));
    verify(forgejo).setLabels("app-requests", 3, List.of("git-agent", "pr-open"));
    verify(forgejo)
        .comment(
            eq("app-requests"), eq(3), contains("- `vet-app`: https://f/apps/vet-app/pulls/1"));
    assertThat(tracker.recent()).extracting(r -> r.tool()).containsExactly("create_app");
  }

  @Test
  void aPullRequestIsRetriedUntilForgejoKnowsTheNewBranches() throws Exception {
    // The first live request: the pull request, asked for a second after the push into a new
    // repo, got a 404.
    Files.createDirectories(remotes.toPath());
    File api = localApp("late-api");
    report = "**Local path:** `" + api + "`\n";
    when(forgejo.openIssues("app-requests", "git-agent")).thenReturn(List.of(request(7, FORM)));
    when(forgejo.createPullInRepo(anyString(), anyString(), anyString(), anyString(), anyString()))
        .thenThrow(new ForgejoException("not found", 404, null))
        .thenThrow(new ForgejoException("not found", 404, null))
        .thenReturn(new Pull(1, "https://f/apps/late-api/pulls/1"));
    List<Long> waits = new ArrayList<>();
    apps.setPause(waits::add);

    assertThat(apps.workNext()).isTrue();

    assertThat(waits).containsExactly(2000L, 4000L);
    verify(forgejo).setLabels("app-requests", 7, List.of("git-agent", "pr-open"));
  }

  @Test
  void otherErrorsAndTooManyTriesGoBackToYou() throws Exception {
    Files.createDirectories(remotes.toPath());
    File one = localApp("one-api");
    File two = localApp("two-api");
    when(forgejo.openIssues("app-requests", "git-agent"))
        .thenReturn(List.of(request(8, FORM)))
        .thenReturn(List.of(request(9, FORM)));
    when(forgejo.createPullInRepo(anyString(), anyString(), anyString(), anyString(), anyString()))
        .thenThrow(new ForgejoException("forbidden", 403, null))
        .thenThrow(new ForgejoException("not found", 404, null));
    List<Long> waits = new ArrayList<>();
    apps.setPause(waits::add);

    report = "**Local path:** `" + one + "`\n";
    assertThat(apps.workNext()).isTrue();
    report = "**Local path:** `" + two + "`\n";
    assertThat(apps.workNext()).isTrue();

    verify(forgejo).comment(eq("app-requests"), eq(8), contains("forbidden"));
    verify(forgejo).comment(eq("app-requests"), eq(9), contains("not found"));
    assertThat(waits).hasSize(AppRequests.PULL_ATTEMPTS - 1);
  }

  @Test
  void theDefaultPauseWaitsAndStopsWhenInterrupted() {
    AppRequests plain = new AppRequests(fx.props, forgejo, tracker, r -> "", fx.git);
    java.util.function.LongConsumer pause =
        (java.util.function.LongConsumer)
            org.springframework.test.util.ReflectionTestUtils.getField(plain, "pause");

    pause.accept(1);
    Thread.currentThread().interrupt();
    assertThatThrownBy(() -> pause.accept(1000)).hasMessageContaining("Interrupted");
    assertThat(Thread.interrupted()).isTrue();
  }

  @Test
  void aClaimedRequestGoesFirstAndOnesWithPullRequestsAreDone() {
    report = "no app";
    when(forgejo.openIssues("app-requests", "git-agent"))
        .thenReturn(
            List.of(
                request(2, FORM),
                request(9, FORM, "in-progress"),
                request(1, FORM, "pr-open"),
                request(4, FORM, "on-hold")));

    assertThat(apps.workNext()).isTrue();

    verify(forgejo).comment(eq("app-requests"), eq(9), contains("creating this app"));
    verify(forgejo)
        .comment(eq("app-requests"), eq(9), contains("create_app finished without an app"));
    verify(forgejo).setLabels("app-requests", 9, List.of("needs-you"));
    verify(forgejo, never()).comment(eq("app-requests"), eq(2), anyString());
    verify(forgejo, never()).comment(eq("app-requests"), eq(4), anyString());
  }

  @Test
  void aRequestStartedThreeTimesWithoutFinishingGoesBack() {
    when(forgejo.openIssues("app-requests", "git-agent"))
        .thenReturn(List.of(request(9, FORM, "in-progress")));
    ForgejoClient.Comment claim =
        new ForgejoClient.Comment(1, "git-agent", AppRequests.CLAIM + " (`react+backend`).");
    when(forgejo.comments("app-requests", 9)).thenReturn(List.of(claim, claim, claim));

    assertThat(apps.workNext()).isTrue();

    assertThat(asked).isEmpty();
    verify(forgejo).comment(eq("app-requests"), eq(9), contains("started this 3 times"));
    verify(forgejo).setLabels("app-requests", 9, List.of("needs-you"));
  }

  @Test
  void aFailedRunOrAMissingTypeGoesBackToYou() {
    when(forgejo.openIssues("app-requests", "git-agent"))
        .thenReturn(List.of(request(4, FORM)))
        .thenReturn(List.of(request(5, "### Description\n\nSomething\n")));

    assertThat(apps.workNext()).isTrue();
    assertThat(apps.workNext()).isTrue();

    verify(forgejo)
        .comment(
            eq("app-requests"), eq(4), contains("couldn't create the app: the planner is down"));
    verify(forgejo).comment(eq("app-requests"), eq(5), contains("`### Type` section"));
    verify(forgejo).setLabels("app-requests", 5, List.of("needs-you"));
  }

  @Test
  void aRequestFromSomeoneNotAllowedGoesBackUnrun() {
    when(forgejo.openIssues("app-requests", "git-agent"))
        .thenReturn(
            List.of(new Issue("app-requests", 6, "x", FORM, List.of("git-agent"), "u6", "")));

    assertThat(apps.workNext()).isTrue();

    verify(forgejo).comment(eq("app-requests"), eq(6), contains("`unknown` isn't one of them"));
    verify(forgejo).setLabels("app-requests", 6, List.of("needs-you"));
  }

  @Test
  void nothingWhenOffEmptyOrUnreadable() {
    fx.props.getApps().setEnabled(false);
    assertThat(apps.workNext()).isFalse();
    fx.props.getApps().setEnabled(true);
    fx.props.getPulls().setEnabled(false);
    assertThat(apps.workNext()).isFalse();
    fx.props.getPulls().setEnabled(true);
    when(forgejo.configured()).thenReturn(false);
    assertThat(apps.workNext()).isFalse();
    when(forgejo.configured()).thenReturn(true);

    when(forgejo.openIssues("app-requests", "git-agent")).thenReturn(List.of());
    assertThat(apps.workNext()).isFalse();
    when(forgejo.openIssues("app-requests", "git-agent"))
        .thenThrow(new ForgejoException("down", 502, null));
    assertThat(apps.workNext()).isFalse();
  }

  @Test
  void aHandBackThatCantBeWrittenIsOnlyLogged() {
    when(forgejo.openIssues("app-requests", "git-agent"))
        .thenReturn(List.of(request(6, "nothing")));
    org.mockito.Mockito.doThrow(new ForgejoException("down", 502, null))
        .when(forgejo)
        .comment(anyString(), anyInt(), anyString());

    assertThat(apps.workNext()).isTrue();

    verify(forgejo, never()).setLabels(anyString(), anyInt(), org.mockito.ArgumentMatchers.any());
  }

  @Test
  void requestsReadFromTheForm() {
    assertThat(
            AppRequests.parse(
                request(
                    1,
                    "### Type\n\nreact + backend\n\n### Base name\n\nvet\n\n### Port\n\n"
                        + "_No response_\n\n### Description\n\nPets.\n")))
        .isEqualTo(new AppRequests.Request("react+backend", "vet", null, "Pets."));
    assertThat(AppRequests.parse(request(1, "### Type\n\nbackend\n\n### Description\n\nX")))
        .isEqualTo(new AppRequests.Request("backend", "", null, "X"));
    assertThatThrownBy(() -> AppRequests.parse(request(1, "### Type\n\nbackend\n")))
        .hasMessageContaining("`### Description`");
    assertThatThrownBy(
            () ->
                AppRequests.parse(
                    request(1, "### Type\n\nbackend\n\n### Port\n\nhigh\n\n### Description\n\nX")))
        .hasMessageContaining("The port isn't a number: high");
    assertThat(AppRequests.localPaths("nothing")).isEmpty();
    assertThat(AppRequests.pullBody("x".repeat(AppRequests.MAX_BODY + 5)))
        .endsWith("_(Cut here: the report is longer.)_");
  }

  @Test
  void eachPullRequestCarriesItsOwnRepoSections() {
    String report =
        "# App scaffolded: vet\n\nSummary.\n\n"
            + "## vet-app (React)\n\nweb\n\n"
            + "## vet-app (React Native)\n\nmobile\n\n"
            + "## vet-api (Spring Boot)\n\napi\n";
    assertThat(AppRequests.ownSections(report, "vet-api"))
        .isEqualTo("# App scaffolded: vet\n\nSummary.\n\n## vet-api (Spring Boot)\n\napi\n");
    assertThat(AppRequests.ownSections(report, "vet-app"))
        .contains("web")
        .contains("mobile")
        .doesNotContain("api\n");
    assertThat(AppRequests.ownSections(report, "other")).isEqualTo(report);
    assertThat(AppRequests.ownSections("no sections", "vet-api")).isEqualTo("no sections");
    assertThat(AppRequests.ownSections("# T\n## vet-api\nonly\n", "vet-api")).contains("only");
  }
}

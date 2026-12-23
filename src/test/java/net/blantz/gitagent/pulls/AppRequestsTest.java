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

import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import net.blantz.gitagent.GitFixture;
import net.blantz.gitagent.forgejo.ForgejoClient;
import net.blantz.gitagent.forgejo.ForgejoClient.Issue;
import net.blantz.gitagent.forgejo.ForgejoException;
import net.blantz.gitagent.status.ToolRunTracker;
import org.junit.jupiter.api.AfterEach;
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

  private final SimpleMeterRegistry registry = new SimpleMeterRegistry();

  @AfterEach
  void removeRegistry() {
    Metrics.removeRegistry(registry);
  }

  private double queued() {
    return registry.find("gitagent.issues.queued").tag("queue", "app-requests").gauge().value();
  }

  @BeforeEach
  void setUp() throws Exception {
    Metrics.addRegistry(registry);
    fx = GitFixture.create(tmp);
    fx.props.getPulls().setEnabled(true);
    fx.props.getApps().setEnabled(true);
    remotes = tmp.resolve("remotes").toFile();
    fx.props.getApps().setRepoUrlTemplate(remotes.getPath() + "/{name}.git");
    when(forgejo.configured()).thenReturn(true);
    when(forgejo.createRepo(anyString(), anyString(), anyString()))
        .thenAnswer(inv -> "https://f/apps/" + inv.getArgument(0));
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
  void aRequestBecomesARepoPerAppOnMaster() throws Exception {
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
    verify(forgejo)
        .createRepo("vet-api", "Created by git-agent from apps/app-requests#3", "master");
    verify(forgejo)
        .createRepo("vet-app", "Created by git-agent from apps/app-requests#3", "master");
    // The app is master, its history as create_app made it; no pull request.
    File bare = new File(remotes, "vet-api.git");
    assertThat(fx.git.run(bare, "ls-tree", "-r", "--name-only", "master").strip())
        .isEqualTo("README.md");
    assertThat(fx.git.run(bare, "log", "--format=%s", "master").strip())
        .isEqualTo("chore: initial scaffold — vet-api");
    verify(forgejo, never())
        .createPullInRepo(anyString(), anyString(), anyString(), anyString(), anyString());
    ArgumentCaptor<String> comment = ArgumentCaptor.forClass(String.class);
    verify(forgejo, org.mockito.Mockito.times(2))
        .comment(eq("app-requests"), eq(3), comment.capture());
    assertThat(comment.getAllValues().get(1))
        .startsWith("The app is ready, on `master` in each repo:")
        .contains("- `vet-api`: https://f/apps/vet-api\n- `vet-app`: https://f/apps/vet-app")
        .contains("<summary>create_app's report</summary>")
        .doesNotContain("Push to a new remote");
    verify(forgejo).setLabels("app-requests", 3, List.of("git-agent"));
    verify(forgejo).closeIssue("app-requests", 3);
    assertThat(tracker.recent()).extracting(r -> r.tool()).containsExactly("create_app");
  }

  @Test
  void aFailedPushGoesBackToYou() throws Exception {
    // No stand-in repo on "Forgejo": the push fails.
    File api = tmp.resolve("new/lost-api").toFile();
    Files.createDirectories(api.toPath());
    fx.git.run(api, "init", "-q", "-b", "main");
    fx.git.run(api, "commit", "-q", "--allow-empty", "-m", "x");
    report = "**Local path:** `" + api + "`\n";
    when(forgejo.openIssues("app-requests", "git-agent")).thenReturn(List.of(request(8, FORM)));

    assertThat(apps.workNext()).isTrue();

    verify(forgejo).comment(eq("app-requests"), eq(8), contains("couldn't create the app"));
    verify(forgejo, never()).closeIssue(anyString(), anyInt());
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
  void offMeansTheRequestsAreNotRead() {
    fx.props.getApps().setEnabled(false);
    assertThat(apps.enabled()).isFalse();
    assertThat(apps.workNext()).isFalse();
    fx.props.getApps().setEnabled(true);
    fx.props.getPulls().setEnabled(false);
    assertThat(apps.enabled()).isFalse();
    fx.props.getPulls().setEnabled(true);
    when(forgejo.configured()).thenReturn(false);
    assertThat(apps.enabled()).isFalse();
    assertThat(apps.workNext()).isFalse();
    verify(forgejo, never()).openIssues(anyString(), anyString());
    when(forgejo.configured()).thenReturn(true);
    assertThat(apps.enabled()).isTrue();
  }

  @Test
  void requestsWithAPullRequestOrOnHoldAreNotWaiting() {
    when(forgejo.openIssues("app-requests", "git-agent"))
        .thenReturn(List.of(request(1, FORM, "pr-open"), request(4, FORM, "on-hold")));

    assertThat(apps.workNext()).isFalse();

    verify(forgejo, never()).comment(anyString(), anyInt(), anyString());
    assertThat(queued()).isZero();
  }

  @Test
  void aClaimedRequestKeepsOneInProgressLabelAndANewOneGetsIt() {
    when(forgejo.openIssues("app-requests", "git-agent"))
        .thenReturn(List.of(request(2, FORM), request(9, FORM, "in-progress"), request(7, FORM)))
        .thenReturn(List.of(request(2, FORM), request(7, FORM)));

    assertThat(apps.workNext()).isTrue();
    assertThat(queued()).isEqualTo(3);
    assertThat(apps.workNext()).isTrue();
    assertThat(queued()).isEqualTo(2);

    verify(forgejo).setLabels("app-requests", 9, List.of("git-agent", "in-progress"));
    verify(forgejo).setLabels("app-requests", 2, List.of("git-agent", "in-progress"));
    verify(forgejo, never()).comment(eq("app-requests"), eq(7), anyString());
  }

  @Test
  void aReportThatJustFitsIsNotCut() {
    String fits = "x".repeat(AppRequests.MAX_BODY);
    assertThat(AppRequests.pullBody(fits)).isEqualTo(fits);
    assertThat(AppRequests.pullBody(fits + "y"))
        .isEqualTo(fits + "\n\n_(Cut here: the report is longer.)_");
  }
}

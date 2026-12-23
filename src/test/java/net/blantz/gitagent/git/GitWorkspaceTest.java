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
package net.blantz.gitagent.git;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.spy;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import net.blantz.gitagent.GitFixture;
import net.blantz.gitagent.config.GitAgentProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GitWorkspaceTest {

  @TempDir Path tmp;

  // ── constructor ───────────────────────────────────────────────────────────

  @Test
  void constructor_nullOrBlankWorkspace_throws() {
    GitAgentProperties p = new GitAgentProperties();
    GitRunner git = new GitRunner(p);
    assertThatThrownBy(() -> new GitWorkspace(p, git))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("not set");
    p.setWorkspace("  ");
    assertThatThrownBy(() -> new GitWorkspace(p, git))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("not set");
  }

  @Test
  void constructor_workspaceUnderRegularFile_throws() throws Exception {
    Path file = Files.writeString(tmp.resolve("plain-file"), "x");
    GitAgentProperties p = new GitAgentProperties();
    p.setWorkspace(file.resolve("ws").toString());
    assertThatThrownBy(() -> new GitWorkspace(p, new GitRunner(p)))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("Cannot create");
  }

  @Test
  void constructor_unwritableDirectory_throws() throws Exception {
    Path ws = tmp.resolve("ws");
    Path repos = Files.createDirectories(ws.resolve("repos"));
    assertThat(repos.toFile().setWritable(false)).isTrue();
    try {
      GitAgentProperties p = new GitAgentProperties();
      p.setWorkspace(ws.toString());
      assertThatThrownBy(() -> new GitWorkspace(p, new GitRunner(p)))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("not writable");
    } finally {
      repos.toFile().setWritable(true);
    }
  }

  @Test
  void constructor_createsReposAndWork() {
    GitFixture fx = GitFixture.create(tmp);
    assertThat(new File(fx.workspaceDir, "repos")).isDirectory();
    assertThat(new File(fx.workspaceDir, "work")).isDirectory();
  }

  // ── newRunId ──────────────────────────────────────────────────────────────

  @Test
  void newRunId_formatAndUniqueness() {
    String a = GitWorkspace.newRunId();
    assertThat(a).matches("\\d{8}-\\d{6}-[0-9a-f]{4}");
    List<String> ids = new ArrayList<>();
    for (int i = 0; i < 50; i++) {
      ids.add(GitWorkspace.newRunId());
    }
    assertThat(ids.stream().distinct().count()).isGreaterThan(40);
  }

  // ── checkout ──────────────────────────────────────────────────────────────

  @Test
  void checkout_unknownRepo_throws() {
    GitFixture fx = GitFixture.create(tmp);
    assertThatThrownBy(() -> fx.workspace.checkout("nope", "main", "t/1"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("Unknown repo: nope")
        .hasMessageContaining("demo");
  }

  @Test
  void checkout_unknownBranch_throws() {
    GitFixture fx = GitFixture.create(tmp);
    assertThatThrownBy(() -> fx.workspace.checkout("demo", "no-such-branch", "t/1"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("Unknown branch 'no-such-branch'");
  }

  @Test
  void checkout_labelEscapingWorkDir_throws() {
    GitFixture fx = GitFixture.create(tmp);
    assertThatThrownBy(() -> fx.workspace.checkout("demo", "main", "../../escape"))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void checkout_clonesBranch_originPointsAtServer() throws Exception {
    GitFixture fx = GitFixture.create(tmp);
    File tree = fx.workspace.checkout("demo", "main", "t/1");
    assertThat(tree).isEqualTo(new File(fx.workRoot(), "t/1").getAbsoluteFile());
    assertThat(Files.readString(new File(tree, GitFixture.FOO_PATH).toPath()))
        .isEqualTo(GitFixture.FOO);
    assertThat(fx.git.run(tree, "remote", "get-url", "origin").strip())
        .isEqualTo(fx.server.getAbsolutePath());
    assertThat(fx.git.run(tree, "rev-parse", "--abbrev-ref", "HEAD").strip()).isEqualTo("main");
    File cache = new File(fx.workspaceDir, "repos/demo.git");
    assertThat(fx.git.run(cache, "config", "--get", "remote.origin.fetch").strip())
        .isEqualTo(GitWorkspace.FETCH_REFSPEC);
  }

  @Test
  void checkout_otherBranch() {
    GitFixture fx = GitFixture.create(tmp);
    fx.pushCommit("feature/x", "feature.txt", "f\n", "feature");
    File tree = fx.workspace.checkout("demo", "feature/x", "t/1");
    assertThat(new File(tree, "feature.txt")).exists();
  }

  /** Regression: the bare cache used to be fetched without a refspec, so branches never moved. */
  @Test
  void staleCacheFix_secondCheckoutSeesCommitPushedInBetween() {
    GitFixture fx = GitFixture.create(tmp);
    File first = fx.workspace.checkout("demo", "main", "t/first");
    fx.workspace.remove(first);

    String newSha = fx.pushCommit("main", "NEW.txt", "new\n", "pushed later");

    File second = fx.workspace.checkout("demo", "main", "t/second");
    assertThat(fx.git.run(second, "rev-parse", "HEAD").strip()).isEqualTo(newSha);
    assertThat(new File(second, "NEW.txt")).exists();
  }

  /** Regression: a cache created before the fix (no remote.origin.fetch) is repaired. */
  @Test
  void staleCacheFix_preExistingCacheWithoutRefspec_isRepaired() {
    GitFixture fx = GitFixture.create(tmp);
    File reposDir = new File(fx.workspaceDir, "repos");
    fx.git.run(reposDir, "clone", "--bare", "--quiet", fx.server.getAbsolutePath(), "demo.git");
    File cache = new File(reposDir, "demo.git");
    assertThat(fx.git.test(cache, "config", "--get", "remote.origin.fetch")).isFalse();

    String newSha = fx.pushCommit("main", "NEW.txt", "new\n", "pushed after cache");
    // Without a refspec, a plain fetch would leave refs/heads/main at the old commit.
    fx.git.run(cache, "fetch", "--quiet", "origin");
    assertThat(fx.git.run(cache, "rev-parse", "refs/heads/main").strip()).isNotEqualTo(newSha);

    File tree = fx.workspace.checkout("demo", "main", "t/1");
    assertThat(fx.git.run(tree, "rev-parse", "HEAD").strip()).isEqualTo(newSha);
    assertThat(fx.git.run(cache, "config", "--get", "remote.origin.fetch").strip())
        .isEqualTo(GitWorkspace.FETCH_REFSPEC);
  }

  @Test
  void checkout_prunesDeletedBranchesFromCache() {
    GitFixture fx = GitFixture.create(tmp);
    fx.pushCommit("gone", "g.txt", "g\n", "g");
    fx.workspace.remove(fx.workspace.checkout("demo", "gone", "t/1"));
    fx.serverGit("branch", "-D", "gone");
    assertThatThrownBy(() -> fx.workspace.checkout("demo", "gone", "t/2"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("Unknown branch");
  }

  /** Regression: the old worktree design failed with "already checked out". */
  @Test
  void concurrentCheckout_sameBranchDifferentLabels_bothSucceedIndependently() throws Exception {
    GitFixture fx = GitFixture.create(tmp);
    ExecutorService pool = Executors.newFixedThreadPool(2);
    CountDownLatch start = new CountDownLatch(1);
    try {
      Callable<File> a =
          () -> {
            start.await();
            return fx.workspace.checkout("demo", "main", "t/a");
          };
      Callable<File> b =
          () -> {
            start.await();
            return fx.workspace.checkout("demo", "main", "t/b");
          };
      Future<File> fa = pool.submit(a);
      Future<File> fb = pool.submit(b);
      start.countDown();
      File ta = fa.get(60, TimeUnit.SECONDS);
      File tb = fb.get(60, TimeUnit.SECONDS);

      assertThat(ta).isNotEqualTo(tb);
      assertThat(new File(ta, GitFixture.FOO_PATH)).exists();
      assertThat(new File(tb, GitFixture.FOO_PATH)).exists();

      // Independent: a branch and a change in one clone do not appear in the other.
      fx.workspace.startProposalBranch(ta, "git-agent/test/a");
      GitFixture.write(ta, "only-a.txt", "a\n");
      assertThat(new File(tb, "only-a.txt")).doesNotExist();
      assertThat(fx.git.test(tb, "rev-parse", "--verify", "--quiet", "git-agent/test/a")).isFalse();
      assertThat(fx.git.run(tb, "rev-parse", "--abbrev-ref", "HEAD").strip()).isEqualTo("main");

      fx.workspace.remove(ta);
      assertThat(ta).doesNotExist();
      assertThat(tb).isDirectory();
      assertThat(fx.git.run(tb, "status", "--porcelain")).isEmpty();
    } finally {
      pool.shutdownNow();
    }
  }

  // ── proposal branches ─────────────────────────────────────────────────────

  @Test
  void startAndPushProposalBranch_reachesServer_mainUnchanged() {
    GitFixture fx = GitFixture.create(tmp);
    String mainBefore = fx.serverMain();
    File tree = fx.workspace.checkout("demo", "main", "t/1");
    fx.workspace.startProposalBranch(tree, "git-agent/test/main/1");
    GitFixture.write(tree, "p.txt", "p\n");
    fx.git.run(tree, "add", "p.txt");
    fx.git.run(tree, "commit", "--quiet", "-m", "proposal");
    fx.workspace.pushProposalBranch(tree, "git-agent/test/main/1");

    assertThat(fx.serverBranches()).contains("git-agent/test/main/1");
    assertThat(fx.serverMain()).isEqualTo(mainBefore);
    assertThat(fx.serverFile("git-agent/test/main/1", "p.txt")).isEqualTo("p\n");
    // Nothing is pushed into the cache.
    File cache = new File(fx.workspaceDir, "repos/demo.git");
    assertThat(fx.git.test(cache, "rev-parse", "--verify", "--quiet", "git-agent/test/main/1"))
        .isFalse();
  }

  @Test
  void withPullRequestsOnTheProposalBranchGoesToGitAgentsFork() {
    // The server is <tmp>/ai/server.git, so git-agent's fork is <tmp>/git-agent/server.git.
    GitFixture fx = GitFixture.create(tmp.resolve("ai"));
    File fork = tmp.resolve("git-agent/server.git").toFile();
    fx.git.run(
        tmp.toFile(), "clone", "--bare", "--quiet", fx.server.getAbsolutePath(), fork.getPath());
    fx.props.getPulls().setEnabled(true);
    File tree = fx.workspace.checkout("demo", "main", "t/2");
    fx.workspace.startProposalBranch(tree, "git-agent/test/main/2");
    GitFixture.write(tree, "p.txt", "p\n");
    fx.git.run(tree, "add", "p.txt");
    fx.git.run(tree, "commit", "--quiet", "-m", "proposal");

    fx.workspace.pushProposalBranch(tree, "git-agent/test/main/2");

    assertThat(fx.git.run(fork, "branch", "--format=%(refname:short)"))
        .contains("git-agent/test/main/2");
    assertThat(fx.serverBranches()).doesNotContain("git-agent/test/main/2");

    // Spock's Apply still pushes to origin.
    fx.workspace.pushToOrigin(tree, "git-agent/test/main/2");
    assertThat(fx.serverBranches()).contains("git-agent/test/main/2");
  }

  @Test
  void checkoutForkClonesGitAgentsBranchWithTheRepoAsUpstream() {
    GitFixture fx = GitFixture.create(tmp.resolve("ai"));
    File fork = tmp.resolve("git-agent/server.git").toFile();
    fx.git.run(
        tmp.toFile(), "clone", "--bare", "--quiet", fx.server.getAbsolutePath(), fork.getPath());
    File seed = fx.newClone();
    fx.git.run(seed, "checkout", "--quiet", "-b", "git-agent/fix/main/1");
    GitFixture.write(seed, "fix.txt", "fixed\n");
    fx.git.run(seed, "add", ".");
    fx.git.run(seed, "commit", "--quiet", "-m", "fix");
    fx.git.run(seed, "push", "--quiet", fork.getAbsolutePath(), "git-agent/fix/main/1");

    File tree = fx.workspace.checkoutFork("demo", "git-agent/fix/main/1", "revise/1");

    assertThat(new File(tree, "fix.txt")).hasContent("fixed");
    assertThat(fx.git.run(tree, "remote", "get-url", "origin").strip())
        .isEqualTo(fork.getAbsolutePath());
    assertThat(fx.git.run(tree, "remote", "get-url", "upstream").strip())
        .isEqualTo(fx.server.getAbsolutePath());
    fx.workspace.remove(tree);
    assertThatThrownBy(() -> fx.workspace.checkoutFork("demo", "git-agent/none", "revise/2"))
        .isInstanceOf(net.blantz.gitagent.git.GitRunner.GitException.class);
  }

  @Test
  void forkUrlSwapsTheOwner() {
    assertThat(
            GitWorkspace.forkUrl(
                "ssh://git@synology.blantz.net:2222/ai/Ai-router.git", "git-agent"))
        .isEqualTo("ssh://git@synology.blantz.net:2222/git-agent/Ai-router.git");
    assertThat(GitWorkspace.forkUrl("/tmp/x/ai/spock", "git-agent"))
        .isEqualTo("/tmp/x/git-agent/spock");
    assertThatThrownBy(() -> GitWorkspace.forkUrl("spock.git", "git-agent"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("spock.git");
  }

  // ── remove / deleteTree ───────────────────────────────────────────────────

  @Test
  void remove_nullAndMissing_areNoOps() {
    GitFixture fx = GitFixture.create(tmp);
    fx.workspace.remove(null);
    fx.workspace.remove(tmp.resolve("missing").toFile());
    assertThat(tmp.resolve("missing")).doesNotExist();
  }

  @Test
  void deleteTree_missingRoot_logsAndDoesNotThrow() {
    GitWorkspace.deleteTree(tmp.resolve("does-not-exist"));
    assertThat(tmp.resolve("does-not-exist")).doesNotExist();
  }

  @Test
  void deleteTree_deletesRecursively() {
    GitFixture.write(tmp.toFile(), "d/a/b.txt", "x");
    GitWorkspace.deleteTree(tmp.resolve("d"));
    assertThat(tmp.resolve("d")).doesNotExist();
  }

  @Test
  void checkout_removesCloneWhenSetUrlFails() {
    GitFixture fx = GitFixture.create(tmp);
    GitRunner failing = spy(fx.git);
    doThrow(new GitRunner.GitException("set-url boom"))
        .when(failing)
        .run(any(File.class), eq("remote"), eq("set-url"), eq("origin"), anyString());
    GitWorkspace ws = new GitWorkspace(fx.props, failing);

    assertThatThrownBy(() -> ws.checkout("demo", "main", "x/1"))
        .isInstanceOf(GitRunner.GitException.class)
        .hasMessageContaining("set-url boom");
    assertThat(new File(fx.workRoot(), "x/1")).doesNotExist();
  }

  // ── reads (git_ls_tree / git_cat_file) ──────────────────────────────────────

  @Test
  void repoNames_sortedIgnoringCase() {
    GitFixture fx = GitFixture.create(tmp);
    fx.props.getRepos().put("Zeta", "x");
    fx.props.getRepos().put("alpha", "y");
    assertThat(fx.workspace.repoNames()).containsExactly("alpha", "demo", "Zeta");
  }

  @Test
  void listFiles_wholeBranchAndDirectory() {
    GitFixture fx = GitFixture.create(tmp);
    GitWorkspace.Listing all = fx.workspace.listFiles(GitRef.parse("demo:main"));
    assertThat(all.paths()).contains(GitFixture.FOO_PATH, GitFixture.BAR_PATH);
    assertThat(all.truncated()).isFalse();
    GitWorkspace.Listing tests = fx.workspace.listFiles(GitRef.parse("demo:main:src/test/"));
    assertThat(tests.paths()).containsExactly(GitFixture.BAR_TEST_PATH);
  }

  @Test
  void readFile_returnsContentAndBlob() {
    GitFixture fx = GitFixture.create(tmp);
    GitWorkspace.FileAt file =
        fx.workspace.readFile(GitRef.parse("demo:main:" + GitFixture.FOO_PATH));
    assertThat(file.content()).isEqualTo(GitFixture.FOO);
    assertThat(file.path()).isEqualTo(GitFixture.FOO_PATH);
    assertThat(file.blob())
        .isEqualTo(fx.serverGit("rev-parse", "main:" + GitFixture.FOO_PATH).strip());
  }

  @Test
  void readFile_rejectsMissingDirectoryUnsafeLargeAndBinary() throws Exception {
    GitFixture fx = GitFixture.create(tmp);
    fx.pushCommit("main", "bin.dat", "a\u0000b", "binary");
    fx.pushCommit("main", "big.txt", "x".repeat((int) GitWorkspace.MAX_READ_BYTES + 1), "big");
    GitWorkspace ws = fx.workspace;
    assertThatThrownBy(() -> ws.readFile(GitRef.parse("demo:main:nope.txt")))
        .hasMessageContaining("No file nope.txt");
    assertThatThrownBy(() -> ws.readFile(GitRef.parse("demo:main:src")))
        .hasMessageContaining("is a directory");
    assertThatThrownBy(() -> ws.readFile(GitRef.parse("demo:main")))
        .hasMessageContaining("A file path is required");
    assertThatThrownBy(() -> ws.readFile(GitRef.parse("demo:main:src/../../etc/passwd")))
        .hasMessageContaining("Invalid path");
    assertThatThrownBy(() -> ws.readFile(GitRef.parse("demo:main:-x")))
        .hasMessageContaining("Invalid path");
    assertThatThrownBy(() -> ws.readFile(GitRef.parse("demo:main:/abs")))
        .hasMessageContaining("Invalid path");
    assertThatThrownBy(() -> ws.readFile(GitRef.parse("demo:main:big.txt")))
        .hasMessageContaining("too large");
    assertThatThrownBy(() -> ws.readFile(GitRef.parse("demo:main:bin.dat")))
        .hasMessageContaining("binary");
    assertThatThrownBy(() -> ws.readFile(GitRef.parse("demo:nobranch:a.txt")))
        .hasMessageContaining("Unknown branch 'nobranch'");
    assertThatThrownBy(() -> ws.listFiles(GitRef.parse("other:main")))
        .hasMessageContaining("Unknown repo");
  }

  @Test
  void reads_reuseARecentFetch_thenFetchAgainWhenStale() {
    GitFixture fx = GitFixture.create(tmp);
    long[] now = {0};
    fx.workspace.useNanoClock(() -> now[0]);
    fx.workspace.listFiles(GitRef.parse("demo:main"));

    fx.pushCommit("main", "LATER.txt", "later\n", "later");
    now[0] = GitWorkspace.READ_FRESH_NANOS - 1;
    assertThat(fx.workspace.listFiles(GitRef.parse("demo:main")).paths())
        .doesNotContain("LATER.txt");

    now[0] = GitWorkspace.READ_FRESH_NANOS * 2 + 1;
    assertThat(fx.workspace.listFiles(GitRef.parse("demo:main")).paths()).contains("LATER.txt");
  }

  @Test
  void listFiles_truncatesLongListings() {
    GitFixture fx = GitFixture.create(tmp);
    long[] now = {0};
    fx.workspace.useNanoClock(() -> now[0]);
    File clone = fx.newClone();
    for (int i = 0; i < GitWorkspace.MAX_LIST; i++) {
      GitFixture.write(clone, "many/f" + i + ".txt", "x");
    }
    fx.git.run(clone, "add", "-A");
    fx.git.run(clone, "commit", "--quiet", "-m", "many");
    fx.git.run(clone, "push", "--quiet", "origin", "main");
    GitWorkspace.Listing full = fx.workspace.listFiles(GitRef.parse("demo:main:many"));
    assertThat(full.paths()).hasSize(GitWorkspace.MAX_LIST);
    assertThat(full.truncated()).isFalse();

    GitFixture.write(clone, "many/one-more.txt", "x");
    fx.git.run(clone, "add", "-A");
    fx.git.run(clone, "commit", "--quiet", "-m", "one more");
    fx.git.run(clone, "push", "--quiet", "origin", "main");
    now[0] = GitWorkspace.READ_FRESH_NANOS + 1;
    GitWorkspace.Listing listing = fx.workspace.listFiles(GitRef.parse("demo:main:many"));
    assertThat(listing.paths()).hasSize(GitWorkspace.MAX_LIST);
    assertThat(listing.truncated()).isTrue();
  }

  @Test
  void reads_areFreshForExactlyTheWindowAfterTheLastFetch() {
    GitFixture fx = GitFixture.create(tmp);
    long start = 10 * GitWorkspace.READ_FRESH_NANOS;
    long[] now = {start};
    fx.workspace.useNanoClock(() -> now[0]);
    fx.workspace.listFiles(GitRef.parse("demo:main"));

    fx.pushCommit("main", "LATER.txt", "later\n", "later");
    now[0] = start + GitWorkspace.READ_FRESH_NANOS;
    assertThat(fx.workspace.listFiles(GitRef.parse("demo:main")).paths())
        .doesNotContain("LATER.txt");
    now[0] = start + GitWorkspace.READ_FRESH_NANOS + 1;
    assertThat(fx.workspace.listFiles(GitRef.parse("demo:main")).paths()).contains("LATER.txt");
  }

  @Test
  void reads_fetchAgainWhenTheCacheIsGoneEvenIfFresh() {
    GitFixture fx = GitFixture.create(tmp);
    long[] now = {0};
    fx.workspace.useNanoClock(() -> now[0]);
    fx.workspace.listFiles(GitRef.parse("demo:main"));
    fx.pushCommit("main", "LATER.txt", "later\n", "later");
    GitWorkspace.deleteTree(new File(fx.props.getWorkspace(), "repos/demo.git").toPath());

    assertThat(fx.workspace.listFiles(GitRef.parse("demo:main")).paths()).contains("LATER.txt");
  }

  @Test
  void listFiles_aMissingPathIsTheWholeBranch() {
    GitFixture fx = GitFixture.create(tmp);
    assertThat(fx.workspace.listFiles(new GitRef("demo", "main", null)).paths())
        .isEqualTo(fx.workspace.listFiles(GitRef.parse("demo:main")).paths())
        .contains(GitFixture.FOO_PATH);
  }

  @Test
  void readFile_aFileAtTheLimitIsReadAndANulAtTheStartIsBinary() {
    GitFixture fx = GitFixture.create(tmp);
    String limit = "y".repeat((int) GitWorkspace.MAX_READ_BYTES);
    fx.pushCommit("main", "limit.txt", limit, "limit");
    fx.pushCommit("main", "nul.dat", "\u0000ab", "nul");
    assertThat(fx.workspace.readFile(GitRef.parse("demo:main:limit.txt")).content())
        .isEqualTo(limit);
    assertThatThrownBy(() -> fx.workspace.readFile(GitRef.parse("demo:main:nul.dat")))
        .hasMessage("nul.dat is a binary file");
  }

  // ── proposal branch cleanup ──────────────────────────────────────────────────

  /** Merges {@code branch} into main on the server (fast-forward). */
  private static void mergeIntoMain(GitFixture fx, String branch) {
    File clone = fx.newClone();
    fx.git.run(clone, "checkout", "--quiet", "main");
    fx.git.run(clone, "merge", "--quiet", "--ff-only", "origin/" + branch);
    fx.git.run(clone, "push", "--quiet", "origin", "main");
  }

  @Test
  void listFiles_skipsBlankLinesOfTheListing() {
    GitFixture fx = GitFixture.create(tmp);
    fx.workspace.listFiles(GitRef.parse("demo:main"));
    GitRunner spied = spy(fx.git);
    doReturn("b.txt\n\n  \na.txt\n")
        .when(spied)
        .run(any(File.class), eq("ls-tree"), eq("-r"), eq("--name-only"), anyString());
    GitWorkspace ws = new GitWorkspace(fx.props, spied);
    GitWorkspace.Listing listing = ws.listFiles(GitRef.parse("demo:main"));
    assertThat(listing.paths()).containsExactly("a.txt", "b.txt");
  }

  @Test
  void remove_aMissingFolderIsLeftAloneWithoutALogLine() {
    ch.qos.logback.classic.Logger logger =
        (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(GitWorkspace.class);
    ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent> appender =
        new ch.qos.logback.core.read.ListAppender<>();
    appender.start();
    logger.addAppender(appender);
    try {
      GitFixture fx = GitFixture.create(tmp);
      fx.workspace.remove(tmp.resolve("missing").toFile());
      assertThat(appender.list).isEmpty();
      File present = tmp.resolve("present").toFile();
      assertThat(present.mkdirs()).isTrue();
      fx.workspace.remove(present);
      assertThat(present).doesNotExist();
      assertThat(appender.list).hasSize(1);
    } finally {
      logger.detachAppender(appender);
    }
  }
}

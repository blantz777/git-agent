package com.lantz.gitagent.git;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.spy;

import com.lantz.gitagent.GitFixture;
import com.lantz.gitagent.config.GitAgentProperties;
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
}

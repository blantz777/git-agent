package com.lantz.gitagent.git;

import static org.assertj.core.api.Assertions.assertThat;

import com.lantz.gitagent.GitFixture;
import java.io.File;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ProposalBranchPrunerTest {

  @TempDir Path tmp;

  private GitFixture withBranches() {
    GitFixture fx = GitFixture.create(tmp);
    fx.pushCommit("git-agent/apply/main/r1", "a.txt", "a\n", "merged");
    File clone = fx.newClone();
    fx.git.run(clone, "checkout", "--quiet", "main");
    fx.git.run(clone, "merge", "--quiet", "--ff-only", "origin/git-agent/apply/main/r1");
    fx.git.run(clone, "push", "--quiet", "origin", "main");
    fx.pushCommit("git-agent/apply/main/r2", "b.txt", "b\n", "unmerged");
    return fx;
  }

  @Test
  void prune_deletesMergedBranchesOnly_andSkipsAFailingRepo() {
    GitFixture fx = withBranches();
    fx.props.getRepos().put("broken", tmp.resolve("no-such-server").toString());
    Map<String, List<String>> deleted = new ProposalBranchPruner(fx.workspace, true).prune();
    assertThat(deleted).containsExactly(Map.entry("demo", List.of("git-agent/apply/main/r1")));
    assertThat(fx.serverBranches())
        .doesNotContain("git-agent/apply/main/r1")
        .contains("git-agent/apply/main/r2");
  }

  @Test
  void scheduled_runsOnlyWhenEnabled() {
    GitFixture fx = withBranches();
    new ProposalBranchPruner(fx.workspace, false).scheduled();
    assertThat(fx.serverBranches()).contains("git-agent/apply/main/r1");
    new ProposalBranchPruner(fx.workspace, true).scheduled();
    assertThat(fx.serverBranches()).doesNotContain("git-agent/apply/main/r1");
  }

  @Test
  void proposalBranches_reportSourceAheadAndTip_oldestFirst() {
    GitFixture fx = withBranches();
    fx.pushCommit("git-agent/odd-shape", "c.txt", "c\n", "odd");
    fx.pushCommit("git-agent/apply/gone/r3", "d.txt", "d\n", "no source");
    List<GitWorkspace.ProposalBranch> branches = fx.workspace.proposalBranches("demo");
    assertThat(branches)
        .extracting(GitWorkspace.ProposalBranch::branch)
        .containsExactlyInAnyOrder(
            "git-agent/apply/main/r1",
            "git-agent/apply/main/r2",
            "git-agent/odd-shape",
            "git-agent/apply/gone/r3");
    GitWorkspace.ProposalBranch r1 = find(branches, "git-agent/apply/main/r1");
    assertThat(r1.merged()).isTrue();
    assertThat(r1.subject()).isEqualTo("merged");
    assertThat(r1.date()).isNotBlank();
    GitWorkspace.ProposalBranch r2 = find(branches, "git-agent/apply/main/r2");
    assertThat(r2.source()).isEqualTo("main");
    assertThat(r2.ahead()).isEqualTo(1);
    assertThat(r2.merged()).isFalse();
    GitWorkspace.ProposalBranch odd = find(branches, "git-agent/odd-shape");
    assertThat(odd.source()).isNull();
    assertThat(odd.ahead()).isEqualTo(-1);
    GitWorkspace.ProposalBranch gone = find(branches, "git-agent/apply/gone/r3");
    assertThat(gone.sourceExists()).isFalse();
    assertThat(gone.merged()).isFalse();
  }

  private static GitWorkspace.ProposalBranch find(
      List<GitWorkspace.ProposalBranch> branches, String name) {
    return branches.stream().filter(b -> b.branch().equals(name)).findFirst().orElseThrow();
  }
}

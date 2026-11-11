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
}

package com.lantz.gitagent.git;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Deletes proposal branches ({@code git-agent/…}) that are already merged into the branch they were
 * made from, once a day ({@code git-agent.prune.cron}, 03:30 by default). Unmerged branches are
 * never deleted: they may be changes still waiting for review. Set {@code
 * git-agent.prune.enabled=false} to turn it off.
 */
@Component
public class ProposalBranchPruner {

  private static final Logger log = LoggerFactory.getLogger(ProposalBranchPruner.class);

  private final GitWorkspace workspace;
  private final boolean enabled;

  /**
   * Creates the pruner.
   *
   * @param workspace finds and deletes the branches
   * @param enabled {@code git-agent.prune.enabled}
   */
  public ProposalBranchPruner(
      GitWorkspace workspace, @Value("${git-agent.prune.enabled:true}") boolean enabled) {
    this.workspace = workspace;
    this.enabled = enabled;
  }

  /** The daily run. */
  @Scheduled(cron = "${git-agent.prune.cron:0 30 3 * * *}")
  public void scheduled() {
    if (enabled) prune();
  }

  /**
   * Deletes every repo's merged proposal branches. A repo that fails (unreachable server) is logged
   * and skipped.
   *
   * @return repo → the branches deleted (repos with none are left out)
   */
  public Map<String, List<String>> prune() {
    Map<String, List<String>> deleted = new LinkedHashMap<>();
    for (String repo : workspace.repoNames()) {
      try {
        List<String> merged = workspace.mergedProposalBranches(repo);
        merged.forEach(branch -> workspace.deleteProposalBranch(repo, branch));
        if (!merged.isEmpty()) {
          deleted.put(repo, merged);
          log.info("ProposalBranchPruner: {} — deleted merged {}", repo, merged);
        }
      } catch (RuntimeException e) {
        log.warn("ProposalBranchPruner: {} skipped — {}", repo, e.getMessage());
      }
    }
    return deleted;
  }
}

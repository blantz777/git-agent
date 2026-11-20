package com.lantz.gitagent.pulls;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * git-agent's one worker for the pull-request flow: every {@code git-agent.pulls.poll-interval} it
 * does one thing, your jobs first: the next waiting issue ({@link IssueQueue}), else the first task
 * one of its pull requests needs ({@link PullScanner}). One at a time, so the models serve one job.
 */
@Component
public class Worker {

  private final IssueQueue issues;
  private final PullScanner pulls;

  /**
   * Creates the worker.
   *
   * @param issues the issue queue
   * @param pulls the pull request scanner
   */
  public Worker(IssueQueue issues, PullScanner pulls) {
    this.issues = issues;
    this.pulls = pulls;
  }

  /** One turn: an issue if one waits, else a pull request's task; nothing while the flow is off. */
  @Scheduled(
      fixedDelayString = "${git-agent.pulls.poll-interval:PT1M}",
      initialDelayString = "${git-agent.pulls.poll-interval:PT1M}")
  public void poll() {
    if (issues.enabled() && !issues.workNext()) {
      pulls.workNext();
    }
  }
}

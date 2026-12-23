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

import jakarta.annotation.PreDestroy;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * git-agent's worker for the pull-request flow, in two lanes (git-agent#17). Every {@code
 * git-agent.pulls.poll-interval} it reads the review issues for picked findings ({@link
 * ReviewIssues}, no model) and does the first task one of its pull requests needs ({@link
 * PullScanner}) on the scheduler's thread. Your jobs, the next waiting issue ({@link IssueQueue}),
 * else the next app request ({@link AppRequests}), else the next issue in an app's repo, else the
 * next task of a pull request in an app's repo ({@link AppIssues}, git-agent#11: enhance_app, which
 * waits in the apps lane), run one at a time on their own {@code long-jobs} thread: a create_app of
 * hours no longer holds up label sync, review issues or the answers to pull requests. A turn starts
 * a job only when none is running.
 */
@Component
public class Worker {

  private static final Logger log = LoggerFactory.getLogger(Worker.class);

  private final IssueQueue issues;
  private final PullScanner pulls;
  private final ReviewIssues reviews;
  private final AppRequests apps;
  private final AppIssues appIssues;
  private final ExecutorService longJobs =
      Executors.newSingleThreadExecutor(
          r -> {
            Thread t = new Thread(r, "long-jobs");
            t.setDaemon(true);
            return t;
          });
  private final AtomicBoolean busy = new AtomicBoolean();

  /**
   * Creates the worker.
   *
   * @param issues the issue queue
   * @param pulls the pull request scanner
   * @param reviews the review issues
   * @param apps the app requests
   * @param appIssues the issues and pull requests in the apps' repos
   */
  public Worker(
      IssueQueue issues,
      PullScanner pulls,
      ReviewIssues reviews,
      AppRequests apps,
      AppIssues appIssues) {
    this.issues = issues;
    this.pulls = pulls;
    this.reviews = reviews;
    this.apps = apps;
    this.appIssues = appIssues;
  }

  /** One turn: review issues, a long job if none runs, a pull request's task; nothing while off. */
  @Scheduled(
      fixedDelayString = "${git-agent.pulls.poll-interval:PT1M}",
      initialDelayString = "${git-agent.pulls.poll-interval:PT1M}")
  public void poll() {
    if (!issues.enabled()) {
      return;
    }
    reviews.sync();
    startLongJob();
    pulls.workNext();
  }

  /**
   * Whether an issue or app request job is running.
   *
   * @return {@code true} while one runs
   */
  boolean busy() {
    return busy.get();
  }

  private void startLongJob() {
    if (!busy.compareAndSet(false, true)) {
      return;
    }
    try {
      longJobs.execute(this::runLongJob);
    } catch (RejectedExecutionException e) {
      busy.set(false);
    }
  }

  private void runLongJob() {
    try {
      if (!issues.workNext() && !apps.workNext() && !appIssues.workNext()) {
        appIssues.reviseNext();
      }
    } catch (RuntimeException e) {
      log.error("Worker: job failed -- {}", e.toString(), e);
    } finally {
      busy.set(false);
    }
  }

  /** Stops the long-job thread. */
  @PreDestroy
  public void stop() {
    longJobs.shutdownNow();
  }
}

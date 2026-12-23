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

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.after;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class WorkerTest {

  private final IssueQueue issues = mock(IssueQueue.class);
  private final PullScanner pulls = mock(PullScanner.class);
  private final ReviewIssues reviews = mock(ReviewIssues.class);
  private final AppRequests apps = mock(AppRequests.class);
  private final AppIssues appIssues = mock(AppIssues.class);
  private final Worker worker = new Worker(issues, pulls, reviews, apps, appIssues);

  @AfterEach
  void stop() {
    worker.stop();
  }

  private static void awaitIdle(final Worker w) throws InterruptedException {
    for (int i = 0; i < 200 && w.busy(); i++) Thread.sleep(10);
    assertFalse(w.busy());
  }

  @Test
  void anIssueRunsOnItsOwnThreadAndThePullRequestsStillGetTheTurn() throws Exception {
    when(issues.enabled()).thenReturn(true);
    when(issues.workNext()).thenReturn(true);

    worker.poll();

    verify(reviews).sync();
    verify(issues, timeout(2000)).workNext();
    verify(pulls).workNext();
    awaitIdle(worker);
    verify(apps, never()).workNext();
  }

  @Test
  void withNoIssueAnAppRequestThenAnAppIssueThenAnAppPullRequestIsTried() throws Exception {
    when(issues.enabled()).thenReturn(true);

    worker.poll();

    verify(apps, timeout(2000)).workNext();
    verify(appIssues, timeout(2000)).workNext();
    verify(appIssues, timeout(2000)).reviseNext();
    verify(pulls).workNext();
  }

  @Test
  void anAppIssueComesBeforeTheAppsPullRequests() throws Exception {
    when(issues.enabled()).thenReturn(true);
    when(appIssues.workNext()).thenReturn(true);

    worker.poll();

    verify(appIssues, timeout(2000)).workNext();
    awaitIdle(worker);
    verify(appIssues, never()).reviseNext();
  }

  @Test
  void aRunningJobIsNotStartedAgainAndHoldsNothingUp() throws Exception {
    when(issues.enabled()).thenReturn(true);
    final CountDownLatch release = new CountDownLatch(1);
    final CountDownLatch started = new CountDownLatch(1);
    when(issues.workNext())
        .thenAnswer(
            inv -> {
              started.countDown();
              release.await(5, TimeUnit.SECONDS);
              return true;
            });

    worker.poll();
    assertTrue(started.await(2, TimeUnit.SECONDS));
    assertTrue(worker.busy());
    worker.poll();
    worker.poll();

    verify(issues, times(1)).workNext();
    verify(reviews, times(3)).sync();
    verify(pulls, times(3)).workNext();
    release.countDown();
    awaitIdle(worker);
    // The polls made while it ran were not queued behind it.
    verify(issues, after(300).times(1)).workNext();
  }

  @Test
  void anAppRequestComesBeforeTheAppIssues() throws Exception {
    when(issues.enabled()).thenReturn(true);
    when(apps.workNext()).thenReturn(true);

    worker.poll();

    verify(apps, timeout(2000)).workNext();
    awaitIdle(worker);
    verify(appIssues, never()).workNext();
    verify(appIssues, never()).reviseNext();
  }

  @Test
  void jobsRunOnADaemonThreadThatCantHoldTheJvmOpen() throws Exception {
    when(issues.enabled()).thenReturn(true);
    final AtomicBoolean daemon = new AtomicBoolean();
    final AtomicBoolean named = new AtomicBoolean();
    when(issues.workNext())
        .thenAnswer(
            inv -> {
              daemon.set(Thread.currentThread().isDaemon());
              named.set("long-jobs".equals(Thread.currentThread().getName()));
              return true;
            });

    worker.poll();

    verify(issues, timeout(2000)).workNext();
    awaitIdle(worker);
    assertTrue(daemon.get());
    assertTrue(named.get());
  }

  @Test
  void aFailingJobFreesTheLane() throws Exception {
    when(issues.enabled()).thenReturn(true);
    when(issues.workNext()).thenThrow(new IllegalStateException("boom"));

    worker.poll();
    verify(issues, timeout(2000)).workNext();
    awaitIdle(worker);
    worker.poll();
    verify(issues, timeout(2000).times(2)).workNext();
  }

  @Test
  void nothingWhileTheFlowIsOffOrAfterStop() throws Exception {
    worker.poll();

    verify(issues, never()).workNext();
    verify(pulls, never()).workNext();
    verify(reviews, never()).sync();

    when(issues.enabled()).thenReturn(true);
    worker.stop();
    worker.poll();
    assertFalse(worker.busy());
    verify(pulls).workNext();
  }
}

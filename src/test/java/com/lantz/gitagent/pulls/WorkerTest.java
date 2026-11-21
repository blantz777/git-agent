package com.lantz.gitagent.pulls;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;

class WorkerTest {

  private final IssueQueue issues = mock(IssueQueue.class);
  private final PullScanner pulls = mock(PullScanner.class);
  private final ReviewIssues reviews = mock(ReviewIssues.class);
  private final AppRequests apps = mock(AppRequests.class);
  private final Worker worker = new Worker(issues, pulls, reviews, apps);

  @Test
  void anIssueComesBeforeThePullRequests() {
    when(issues.enabled()).thenReturn(true);
    when(issues.workNext()).thenReturn(true);

    worker.poll();

    verify(reviews).sync();
    verify(pulls, never()).workNext();
  }

  @Test
  void withNoIssueThePullRequestsGetTheTurn() {
    when(issues.enabled()).thenReturn(true);

    worker.poll();

    verify(pulls).workNext();
  }

  @Test
  void nothingWhileTheFlowIsOff() {
    worker.poll();

    verify(issues, never()).workNext();
    verify(pulls, never()).workNext();
    verify(reviews, never()).sync();
  }

  @Test
  void anAppRequestComesBeforeThePullRequests() {
    when(issues.enabled()).thenReturn(true);
    when(apps.workNext()).thenReturn(true);

    worker.poll();

    verify(apps).workNext();
    verify(pulls, never()).workNext();
  }
}

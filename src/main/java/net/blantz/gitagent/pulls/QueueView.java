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

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import net.blantz.gitagent.forgejo.ForgejoClient.Issue;
import net.blantz.gitagent.status.AgentMeters;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

/**
 * What the worker last read from Forgejo, for the status page (git-agent#6): the issues waiting in
 * the queue, in the order they're worked, and git-agent's open pull requests with their checks,
 * labels and the task one waits for. Kept from the worker's own reads, so the page's poll every few
 * seconds makes no Forgejo call; each list says when it was read.
 */
@Component
public class QueueView {

  /**
   * An issue waiting in the queue.
   *
   * @param repo the repo's name in the organization
   * @param number the issue
   * @param title its title
   * @param tool the tool it asks for, or {@code ""} if it can't be read
   * @param ref what the tool works on, or {@code ""}
   * @param inProgress whether git-agent is working on it
   * @param url its page
   */
  public record WaitingIssue(
      String repo,
      int number,
      String title,
      String tool,
      String ref,
      boolean inProgress,
      String url) {}

  /**
   * One of git-agent's open pull requests.
   *
   * @param repo the repo's name in the organization
   * @param number the pull request
   * @param title its title
   * @param checks its newest commit's check state, such as {@code success} or {@code failure}
   * @param labels its labels
   * @param task what it waits for git-agent to do, or {@code ""}
   * @param url its page
   */
  public record OpenPull(
      String repo,
      int number,
      String title,
      String checks,
      List<String> labels,
      String task,
      String url) {}

  private volatile List<WaitingIssue> issues = List.of();
  private volatile @Nullable Instant issuesRead;
  private volatile List<OpenPull> pulls = List.of();
  private volatile @Nullable Instant pullsRead;

  /**
   * Keeps the waiting issues just read.
   *
   * @param waiting the issues, in the order they're worked
   * @param repoKey git-agent's name for a Forgejo repo
   */
  void issues(List<Issue> waiting, Function<String, String> repoKey) {
    List<WaitingIssue> list = new ArrayList<>();
    for (Issue i : waiting) {
      String tool = "";
      String ref = "";
      try {
        IssueForm.Job job = IssueForm.parse(i, repoKey.apply(i.repo()));
        tool = job.tool();
        ref = job.ref();
      } catch (IllegalArgumentException e) {
        // Shown without a tool: git-agent hands it back when its turn comes.
      }
      list.add(
          new WaitingIssue(
              i.repo(), i.number(), i.title(), tool, ref, i.has(IssueQueue.IN_PROGRESS), i.url()));
    }
    issues = List.copyOf(list);
    issuesRead = Instant.now();
    AgentMeters.queued("ai", issues.size());
  }

  /**
   * Keeps the open pull requests just read.
   *
   * @param open the pull requests
   */
  void pulls(List<OpenPull> open) {
    pulls = List.copyOf(open);
    pullsRead = Instant.now();
  }

  /**
   * The lists for the status page.
   *
   * @return {@code issues}, {@code issuesRead}, {@code pulls}, {@code pullsRead} (a time is null
   *     before the first read)
   */
  public Map<String, Object> view() {
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("issues", issues);
    out.put("issuesRead", issuesRead);
    out.put("pulls", pulls);
    out.put("pullsRead", pullsRead);
    return out;
  }

  /**
   * How the page names a pull request's task.
   *
   * @param task the task, or null
   * @return its words, or {@code ""}
   */
  static String words(PullTriage.@Nullable Task task) {
    if (task == null) {
      return "";
    }
    return switch (task.kind()) {
      case REVISE -> "revision asked (" + task.answers().replace(':', ' ') + ")";
      case CI_REPAIR -> "repair of the failed check";
      case CAP -> "rounds used up: a last comment";
      case IGNORE -> "ignoring a request from " + task.instructions();
    };
  }
}

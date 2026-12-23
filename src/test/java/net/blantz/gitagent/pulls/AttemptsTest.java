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

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import net.blantz.gitagent.forgejo.ForgejoClient;
import net.blantz.gitagent.forgejo.ForgejoClient.Comment;
import net.blantz.gitagent.forgejo.ForgejoClient.Issue;
import net.blantz.gitagent.forgejo.ForgejoException;
import org.junit.jupiter.api.Test;

class AttemptsTest {

  private static final String CLAIM = "git-agent is working on this";

  private final ForgejoClient forgejo = mock(ForgejoClient.class);

  private static Issue issue(String... labels) {
    return new Issue("spock", 7, "t", "", List.of(labels), "u", "brian");
  }

  private static Comment by(String author, String body) {
    return new Comment(1, author, body);
  }

  @Test
  void onlyClaimsAfterGitAgentsLastOtherCommentCount() {
    List<Comment> comments =
        List.of(
            by("git-agent", CLAIM + ": a"),
            by("git-agent", "git-agent's run failed: x"),
            by("git-agent", CLAIM + ": b"),
            by("brian", CLAIM + " (quoted)"),
            by("git-agent", CLAIM + " again"));
    assertThat(Attempts.unfinished(comments, "git-agent", CLAIM)).isEqualTo(2);
    assertThat(Attempts.unfinished(List.of(), "git-agent", CLAIM)).isZero();
  }

  @Test
  void anIssueNotInProgressIsNeverExhausted() {
    assertThat(Attempts.exhausted(forgejo, issue("git-agent"), "git-agent", CLAIM)).isNull();
    verify(forgejo, never()).comments("spock", 7);
  }

  @Test
  void belowTheLimitItIsTriedAgain() {
    when(forgejo.comments("spock", 7))
        .thenReturn(List.of(by("git-agent", CLAIM), by("git-agent", CLAIM)));
    assertThat(Attempts.exhausted(forgejo, issue("in-progress"), "git-agent", CLAIM)).isNull();
  }

  @Test
  void atTheLimitItGoesBack() {
    when(forgejo.comments("spock", 7))
        .thenReturn(
            List.of(by("git-agent", CLAIM), by("git-agent", CLAIM), by("git-agent", CLAIM)));
    assertThat(Attempts.exhausted(forgejo, issue("in-progress"), "git-agent", CLAIM))
        .contains("started this 3 times");
  }

  @Test
  void unreadableCommentsCountAsNoAttempts() {
    when(forgejo.comments("spock", 7)).thenThrow(new ForgejoException("down", 500, null));
    assertThat(Attempts.exhausted(forgejo, issue("in-progress"), "git-agent", CLAIM)).isNull();
  }
}

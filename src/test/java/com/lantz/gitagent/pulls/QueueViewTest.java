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
package com.lantz.gitagent.pulls;

import static org.assertj.core.api.Assertions.assertThat;

import com.lantz.gitagent.forgejo.ForgejoClient.Issue;
import java.util.List;
import org.junit.jupiter.api.Test;

class QueueViewTest {

  @Test
  void beforeAnyReadTheListsAreEmpty() {
    QueueView view = new QueueView();

    assertThat(view.view())
        .containsEntry("issues", List.of())
        .containsEntry("pulls", List.of())
        .containsEntry("issuesRead", null)
        .containsEntry("pullsRead", null);
  }

  @Test
  void anIssueThatCantBeReadIsShownWithoutATool() {
    QueueView view = new QueueView();

    view.issues(
        List.of(new Issue("spock", 4, "Do something", "no form here", List.of("git-agent"), "u4")),
        repo -> "spock");

    assertThat(view.view().get("issues"))
        .isEqualTo(
            List.of(new QueueView.WaitingIssue("spock", 4, "Do something", "", "", false, "u4")));
    assertThat(view.view().get("issuesRead")).isNotNull();
  }

  @Test
  void eachTaskHasWords() {
    assertThat(QueueView.words(null)).isEmpty();
    assertThat(QueueView.words(new PullTriage.Task(PullTriage.Kind.REVISE, "review:7", "x")))
        .isEqualTo("revision asked (review 7)");
    assertThat(QueueView.words(new PullTriage.Task(PullTriage.Kind.CI_REPAIR, "ci:abc", "")))
        .isEqualTo("repair of the failed check");
    assertThat(QueueView.words(new PullTriage.Task(PullTriage.Kind.CAP, "", "")))
        .isEqualTo("rounds used up: a last comment");
  }
}

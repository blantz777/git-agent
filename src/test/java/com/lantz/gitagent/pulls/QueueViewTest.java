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

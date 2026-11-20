package com.lantz.gitagent.forgejo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.lantz.gitagent.config.GitAgentProperties;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

class PullRequestsTest {

  private final GitAgentProperties props = new GitAgentProperties();
  private final ForgejoClient forgejo = mock(ForgejoClient.class);
  private final PullRequests pulls = new PullRequests(props, forgejo);

  @Test
  void openLabelsItAndAsksForAReview() {
    props.setRepos(new java.util.HashMap<>(Map.of("router", "ssh://h/ai/Ai-router.git")));
    when(forgejo.createPull("Ai-router", "git-agent/apply/master/1", "master", "T", "B"))
        .thenReturn(new ForgejoClient.Pull(3, "u3"));

    ForgejoClient.Pull pull = pulls.open("router", "git-agent/apply/master/1", "master", "T", "B");

    assertThat(pull).isEqualTo(new ForgejoClient.Pull(3, "u3"));
    InOrder order = inOrder(forgejo);
    order.verify(forgejo).createPull("Ai-router", "git-agent/apply/master/1", "master", "T", "B");
    order.verify(forgejo).setLabels("Ai-router", 3, List.of("git-agent"));
    order.verify(forgejo).requestReview("Ai-router", 3, List.of("brian"));
    assertThatThrownBy(() -> pulls.open("nope", "b", "m", "t", "b"))
        .hasMessageContaining("Unknown repo: nope");
  }

  @Test
  void onWithTheSwitchAndAToken() {
    when(forgejo.configured()).thenReturn(true);
    assertThat(pulls.enabled()).isFalse();
    props.getPulls().setEnabled(true);
    assertThat(pulls.enabled()).isTrue();
    when(forgejo.configured()).thenReturn(false);
    assertThat(pulls.enabled()).isFalse();
  }
}

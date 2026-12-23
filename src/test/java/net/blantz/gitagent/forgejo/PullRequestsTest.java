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
package net.blantz.gitagent.forgejo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import net.blantz.gitagent.config.GitAgentProperties;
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

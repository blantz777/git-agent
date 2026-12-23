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
package net.blantz.gitagent.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;

class GitAgentPropertiesTest {

  @Test
  void defaults() {
    GitAgentProperties p = new GitAgentProperties();
    assertThat(p.getWorkspace()).isNull();
    assertThat(p.getSshKey()).isNull();
    assertThat(p.getRepos()).isEmpty();
    assertThat(p.getCommitName()).isEqualTo("git-agent");
    assertThat(p.getCommitEmail()).isEqualTo("git-agent@blantz.net");
    assertThat(p.getGitTimeout()).isEqualTo(Duration.ofMinutes(10));
    assertThat(p.getDeepReviewMaxFiles()).isEqualTo(25);
    assertThat(p.getReportMaxDiffLines()).isEqualTo(300);
    assertThat(p.getNewRepoUrlTemplate()).contains("{name}");
    assertThat(p.getVerify().isEnabled()).isTrue();
    assertThat(p.getVerify().getCommand()).startsWith("./gradlew");
    assertThat(p.getVerify().getTimeout()).isEqualTo(Duration.ofMinutes(15));
  }

  @Test
  void setters() {
    GitAgentProperties p = new GitAgentProperties();
    p.setWorkspace("/w");
    p.setSshKey("/k");
    p.setRepos(Map.of("a", "b"));
    p.setCommitName("n");
    p.setCommitEmail("e");
    p.setGitTimeout(Duration.ofSeconds(1));
    p.setDeepReviewMaxFiles(2);
    p.setReportMaxDiffLines(3);
    p.setNewRepoUrlTemplate("t/{name}");
    GitAgentProperties.Verify v = new GitAgentProperties.Verify();
    v.setEnabled(false);
    v.setCommand("true");
    v.setTimeout(Duration.ofSeconds(4));
    p.setVerify(v);

    assertThat(p.getWorkspace()).isEqualTo("/w");
    assertThat(p.getSshKey()).isEqualTo("/k");
    assertThat(p.getRepos()).containsEntry("a", "b");
    assertThat(p.getCommitName()).isEqualTo("n");
    assertThat(p.getCommitEmail()).isEqualTo("e");
    assertThat(p.getGitTimeout()).isEqualTo(Duration.ofSeconds(1));
    assertThat(p.getDeepReviewMaxFiles()).isEqualTo(2);
    assertThat(p.getReportMaxDiffLines()).isEqualTo(3);
    assertThat(p.getNewRepoUrlTemplate()).isEqualTo("t/{name}");
    assertThat(p.getVerify()).isSameAs(v);
    assertThat(v.isEnabled()).isFalse();
    assertThat(v.getCommand()).isEqualTo("true");
    assertThat(v.getTimeout()).isEqualTo(Duration.ofSeconds(4));
  }
}

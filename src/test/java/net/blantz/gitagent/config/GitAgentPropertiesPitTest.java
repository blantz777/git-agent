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
import org.junit.jupiter.api.Test;

/** Defaults and setters of the {@link GitAgentProperties} getters nothing else pins. */
class GitAgentPropertiesPitTest {

  @Test
  void topLevelEditMinLines() {
    GitAgentProperties p = new GitAgentProperties();
    assertThat(p.getEditMinLines()).isEqualTo(300);
    p.setEditMinLines(7);
    assertThat(p.getEditMinLines()).isEqualTo(7);
  }

  @Test
  void forgejoSettings() {
    GitAgentProperties.Forgejo f = new GitAgentProperties().getForgejo();
    assertThat(f.getUrl()).startsWith("http");
    assertThat(f.getTokenFile()).isEmpty();
    assertThat(f.getOrg()).isEqualTo("ai");
    f.setUrl("http://forge.test:3000");
    f.setTokenFile("/t/token");
    f.setOrg("apps");
    assertThat(f.getUrl()).isEqualTo("http://forge.test:3000");
    assertThat(f.getTokenFile()).isEqualTo("/t/token");
    assertThat(f.getOrg()).isEqualTo("apps");
  }

  @Test
  void pullsPollInterval() {
    GitAgentProperties.Pulls pulls = new GitAgentProperties().getPulls();
    assertThat(pulls.getPollInterval()).isEqualTo(Duration.ofMinutes(1));
    pulls.setPollInterval(Duration.ofSeconds(9));
    assertThat(pulls.getPollInterval()).isEqualTo(Duration.ofSeconds(9));
  }

  @Test
  void createAppSettings() {
    GitAgentProperties.CreateApp c = new GitAgentProperties().getCreateApp();
    assertThat(c.isCoreCheck()).isTrue();
    assertThat(c.getMobileLayerCheckCommand())
        .startsWith("npm install --no-audit")
        .endsWith(" && npx --no-install tsc --noEmit -p .");
    assertThat(c.getWebCoverageMinimum()).isZero();
    c.setWebCoverageMinimum(0.85);
    assertThat(c.getWebCoverageMinimum()).isEqualTo(0.85);
    c.setCoreCheck(false);
    assertThat(c.isCoreCheck()).isFalse();
    c.setMobileLayerCheckCommand("true");
    assertThat(c.getMobileLayerCheckCommand()).isEqualTo("true");
  }

  @Test
  void parseNpmAllowlist() {
    assertThat(GitAgentProperties.CreateApp.parseNpmAllowlist(null)).isEmpty();
    assertThat(
            GitAgentProperties.CreateApp.parseNpmAllowlist(
                " zod@3.23.8, @scope/pkg@1.0.0 ,noversion, trailing@, @x"))
        .containsExactly(
            java.util.Map.entry("zod", "3.23.8"), java.util.Map.entry("@scope/pkg", "1.0.0"));
  }
}

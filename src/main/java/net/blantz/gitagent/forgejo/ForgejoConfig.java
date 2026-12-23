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

import net.blantz.gitagent.config.GitAgentProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** The Forgejo client, as git-agent's user, from {@code git-agent.forgejo.*}. */
@Configuration
public class ForgejoConfig {

  /**
   * The client; it reads the token file on each call, so a token added later needs no restart.
   *
   * @param props git-agent's settings
   * @return the client
   */
  @Bean
  @org.springframework.context.annotation.Primary
  public ForgejoClient forgejoClient(GitAgentProperties props) {
    GitAgentProperties.Forgejo f = props.getForgejo();
    return new ForgejoClient(
        f.getUrl(), ForgejoClient.tokenFile(f.getTokenFile()), f.getOrg(), f.getForkOwner());
  }

  /**
   * The client for the apps organization (git-agent#8): the request repo and the apps' repos.
   *
   * @param props git-agent's settings
   * @return the client
   */
  @Bean
  public ForgejoClient appsForgejoClient(GitAgentProperties props) {
    GitAgentProperties.Forgejo f = props.getForgejo();
    return new ForgejoClient(
        f.getUrl(),
        ForgejoClient.tokenFile(f.getTokenFile()),
        props.getApps().getOrg(),
        f.getForkOwner());
  }
}

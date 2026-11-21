package com.lantz.gitagent.forgejo;

import com.lantz.gitagent.config.GitAgentProperties;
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

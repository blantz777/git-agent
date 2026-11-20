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
  public ForgejoClient forgejoClient(GitAgentProperties props) {
    GitAgentProperties.Forgejo f = props.getForgejo();
    return new ForgejoClient(
        f.getUrl(), ForgejoClient.tokenFile(f.getTokenFile()), f.getOrg(), f.getForkOwner());
  }
}

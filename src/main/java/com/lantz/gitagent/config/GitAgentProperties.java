package com.lantz.gitagent.config;

import java.util.HashMap;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/** Binds {@code git-agent.*} properties, including the {@code repos} name→URL map. */
@Component
@ConfigurationProperties(prefix = "git-agent")
public class GitAgentProperties {

  private String workspace;
  private String sshKey;
  private Map<String, String> repos = new HashMap<>();
  private String commitName = "git-agent";
  private String commitEmail = "git-agent@local";

  public String getWorkspace() {
    return workspace;
  }

  public void setWorkspace(String workspace) {
    this.workspace = workspace;
  }

  public String getSshKey() {
    return sshKey;
  }

  public void setSshKey(String sshKey) {
    this.sshKey = sshKey;
  }

  public Map<String, String> getRepos() {
    return repos;
  }

  public void setRepos(Map<String, String> repos) {
    this.repos = repos;
  }

  public String getCommitName() {
    return commitName;
  }

  public void setCommitName(String commitName) {
    this.commitName = commitName;
  }

  public String getCommitEmail() {
    return commitEmail;
  }

  public void setCommitEmail(String commitEmail) {
    this.commitEmail = commitEmail;
  }
}

package com.lantz.gitagent.pulls;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The repos git-agent works on, by both names: Forgejo's (the URL's last part, such as {@code
 * Ai-router}) and git-agent's ({@code git-agent.repos} key, which a ref uses).
 *
 * @param byForgejoName Forgejo name → git-agent's name
 */
record RepoNames(Map<String, String> byForgejoName) {

  /**
   * The names of the configured repos.
   *
   * @param repos {@code git-agent.repos}: git-agent's name → URL
   * @return the names
   */
  static RepoNames of(Map<String, String> repos) {
    Map<String, String> names = new LinkedHashMap<>();
    repos.forEach(
        (key, url) ->
            names.put(
                url.replaceAll("/+$", "").replaceAll(".*/", "").replaceAll("\\.git$", ""), key));
    return new RepoNames(names);
  }

  /**
   * Forgejo's name for a repo.
   *
   * @param key git-agent's name
   * @return Forgejo's name
   * @throws IllegalArgumentException if no repo has that name
   */
  String forgejoName(String key) {
    return byForgejoName.entrySet().stream()
        .filter(e -> e.getValue().equals(key))
        .map(Map.Entry::getKey)
        .findFirst()
        .orElseThrow(() -> new IllegalArgumentException("Unknown repo: " + key));
  }

  /**
   * git-agent's name for a repo.
   *
   * @param forgejoName Forgejo's name
   * @return git-agent's name, or null
   */
  String key(String forgejoName) {
    return byForgejoName.get(forgejoName);
  }
}

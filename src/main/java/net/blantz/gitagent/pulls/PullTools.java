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
package net.blantz.gitagent.pulls;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.Map;
import net.blantz.gitagent.config.GitAgentProperties;
import net.blantz.gitagent.forgejo.ForgejoClient;
import net.blantz.gitagent.forgejo.ForgejoClient.PullInfo;
import net.blantz.gitagent.forgejo.ForgejoException;
import net.blantz.gitagent.forgejo.RepoNames;
import org.springframework.stereotype.Component;

/**
 * Spock's view of git-agent's pull requests, as JSON: {@code git_list_pulls} lists the open ones
 * with their checks and labels, {@code git_close_pull} closes one and deletes its fork branch.
 */
@Component
public class PullTools {

  private static final ObjectMapper JSON = new ObjectMapper();

  private final GitAgentProperties props;
  private final ForgejoClient forgejo;

  /**
   * Creates the tools.
   *
   * @param props the repos
   * @param forgejo the Forgejo API, as git-agent
   */
  public PullTools(GitAgentProperties props, ForgejoClient forgejo) {
    this.props = props;
    this.forgejo = forgejo;
  }

  /**
   * git-agent's open pull requests: in every repo, or one.
   *
   * @param repo git-agent's name for one repo, or blank for all
   * @return {@code {pulls:[{repo, number, title, base, branch, checks, labels[], url}],
   *     errors?:[{repo, error}]}} or {@code {error}}
   */
  public String listPulls(String repo) {
    RepoNames names = RepoNames.of(props.getRepos());
    ObjectNode out = JSON.createObjectNode();
    ArrayNode pulls = out.putArray("pulls");
    ArrayNode errors = JSON.createArrayNode();
    try {
      for (Map.Entry<String, String> e : names.byForgejoName().entrySet()) {
        if (repo != null && !repo.isBlank() && !e.getValue().equals(repo)) {
          continue;
        }
        try {
          for (PullInfo pr : forgejo.openPulls(e.getKey())) {
            ObjectNode p =
                pulls
                    .addObject()
                    .put("repo", e.getValue())
                    .put("number", pr.number())
                    .put("title", pr.title())
                    .put("base", pr.base())
                    .put("branch", pr.branch())
                    .put("checks", forgejo.checks(e.getKey(), pr.sha()))
                    .put("url", pr.url());
            pr.labels().forEach(p.putArray("labels")::add);
          }
        } catch (ForgejoException ex) {
          errors.addObject().put("repo", e.getValue()).put("error", ex.getMessage());
        }
      }
      if (repo != null && !repo.isBlank()) {
        names.forgejoName(repo);
      }
    } catch (IllegalArgumentException ex) {
      return JSON.createObjectNode().put("error", ex.getMessage()).toString();
    }
    if (!errors.isEmpty()) {
      out.set("errors", errors);
    }
    return out.toString();
  }

  /**
   * Closes one of git-agent's open pull requests without merging, and deletes its fork branch.
   *
   * @param repo git-agent's name for the repo
   * @param number the pull request
   * @return {@code {repo, number, closed, branchDeleted}} or {@code {error}}
   */
  public String closePull(String repo, int number) {
    try {
      String name = RepoNames.of(props.getRepos()).forgejoName(repo);
      PullInfo pr =
          forgejo.openPulls(name).stream()
              .filter(p -> p.number() == number)
              .findFirst()
              .orElseThrow(
                  () ->
                      new IllegalArgumentException(
                          repo + " has no open git-agent pull request #" + number));
      forgejo.closePull(name, number);
      boolean deleted = forgejo.deleteForkBranch(name, pr.branch());
      return JSON.createObjectNode()
          .put("repo", repo)
          .put("number", number)
          .put("closed", true)
          .put("branchDeleted", deleted)
          .toString();
    } catch (IllegalArgumentException | ForgejoException e) {
      return JSON.createObjectNode().put("error", e.getMessage()).toString();
    }
  }
}

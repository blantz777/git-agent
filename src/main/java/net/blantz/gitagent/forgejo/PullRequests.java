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
import org.springframework.stereotype.Component;

/**
 * Opens git-agent's pull requests the same way wherever they come from (an issue's job, Spock's
 * Apply): from its fork's branch into the organization's repo, labelled {@code
 * git-agent.pulls.label} and with a review requested from {@code git-agent.pulls.reviewers}.
 */
@Component
public class PullRequests {

  private final GitAgentProperties props;
  private final ForgejoClient forgejo;

  /**
   * Creates the helper.
   *
   * @param props the repos and {@code git-agent.pulls.*}
   * @param forgejo the Forgejo API, as git-agent
   */
  public PullRequests(GitAgentProperties props, ForgejoClient forgejo) {
    this.props = props;
    this.forgejo = forgejo;
  }

  /**
   * Whether git-agent works through pull requests: {@code git-agent.pulls.enabled} and a token.
   *
   * @return whether it does
   */
  public boolean enabled() {
    return props.getPulls().isEnabled() && forgejo.configured();
  }

  /**
   * Opens a pull request, labels it and asks for a review.
   *
   * @param repo git-agent's name for the repo
   * @param branch the branch in git-agent's fork
   * @param base the branch to merge into
   * @param title the title
   * @param body the description
   * @return the pull request
   */
  public ForgejoClient.Pull open(
      String repo, String branch, String base, String title, String body) {
    String name = RepoNames.of(props.getRepos()).forgejoName(repo);
    ForgejoClient.Pull pull = forgejo.createPull(name, branch, base, title, body);
    forgejo.setLabels(name, pull.number(), java.util.List.of(props.getPulls().getLabel()));
    forgejo.requestReview(name, pull.number(), props.getPulls().getReviewers());
    return pull;
  }
}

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

import java.util.Locale;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import net.blantz.gitagent.config.GitAgentProperties;

/**
 * Whose requests git-agent acts on (git-agent#13): itself and {@code
 * git-agent.pulls.allowed-users}. A comment, review, issue or app request from anyone else is
 * answered with {@link #refusal} and otherwise left alone, so text a stranger writes never becomes
 * a job.
 */
final class Allowed {

  private Allowed() {}

  /**
   * The users git-agent takes requests from, compared without case.
   *
   * @param props {@code git-agent.forgejo.fork-owner} and {@code git-agent.pulls.allowed-users}
   * @return whether a user name is one of them
   */
  static Predicate<String> users(GitAgentProperties props) {
    Set<String> names =
        props.getPulls().getAllowedUsers().stream()
            .map(n -> n.strip().toLowerCase(Locale.ROOT))
            .filter(n -> !n.isEmpty())
            .collect(Collectors.toSet());
    names.add(props.getForgejo().getForkOwner().toLowerCase(Locale.ROOT));
    return user -> user != null && names.contains(user.toLowerCase(Locale.ROOT));
  }

  /**
   * The reply to a request git-agent won't act on.
   *
   * @param user who asked
   * @return the reply
   */
  static String refusal(String user) {
    return "git-agent ignored this: it takes requests only from the users in"
        + " `git-agent.pulls.allowed-users`, and `"
        + (user == null || user.isBlank() ? "unknown" : user)
        + "` isn't one of them.";
  }
}

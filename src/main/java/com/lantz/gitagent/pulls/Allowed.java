package com.lantz.gitagent.pulls;

import com.lantz.gitagent.config.GitAgentProperties;
import java.util.Locale;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;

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

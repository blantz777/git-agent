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
package net.blantz.gitagent.tools;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.regex.Pattern;
import net.blantz.gitagent.config.ProtectedPathSettings;

/**
 * The paths git-agent's planners may not change in an existing repo (git-agent#12): build scripts,
 * the Gradle wrapper and CI workflows run code on the build host and in CI, so a model-written
 * change to one waits for you instead ({@code git-agent.protected-paths.*}).
 */
final class ProtectedPaths {

  private ProtectedPaths() {}

  /** A change git-agent won't make: the job goes back to you with this message. */
  static final class RefusedException extends IllegalArgumentException {
    private static final long serialVersionUID = 1L;

    RefusedException(String message) {
      super(message);
    }
  }

  /**
   * The paths among {@code paths} that are protected; none when the guard is off.
   *
   * @param paths repo-relative paths
   * @param settings the protected-path settings
   * @return the protected ones, in order
   */
  static List<String> refused(Collection<String> paths, ProtectedPathSettings settings) {
    List<String> refused = new ArrayList<>();
    if (settings == null || settings.isAllowChanges()) {
      return refused;
    }
    List<Pattern> patterns = settings.getPatterns().stream().map(ProtectedPaths::glob).toList();
    for (String path : paths) {
      String p = normalized(path);
      if (patterns.stream().anyMatch(g -> g.matcher(p).matches()) && !refused.contains(path)) {
        refused.add(path);
      }
    }
    return refused;
  }

  /**
   * Throws when any of {@code paths} is protected.
   *
   * @param paths repo-relative paths the tool would change
   * @param settings the protected-path settings
   * @param tool what would change them, for the message
   * @throws RefusedException naming the paths and how to allow them
   */
  static void check(Collection<String> paths, ProtectedPathSettings settings, String tool) {
    List<String> refused = refused(paths, settings);
    if (!refused.isEmpty()) {
      throw new RefusedException(message(refused, tool));
    }
  }

  /**
   * Why a change was refused, for an issue comment or a pull-request reply.
   *
   * @param refused the protected paths
   * @param tool what would have changed them
   * @return the message
   */
  static String message(List<String> refused, String tool) {
    return tool
        + " would change "
        + String.join(", ", refused.stream().map(p -> "`" + p + "`").toList())
        + ", which git-agent doesn't change on its own: build scripts, the Gradle wrapper and CI"
        + " workflows run code on the build host and in CI (git-agent.protected-paths). Make that"
        + " change yourself, or set git-agent.protected-paths.allow-changes=true.";
  }

  static String normalized(String path) {
    String p = path.replace('\\', '/').strip();
    while (p.startsWith("./")) {
      p = p.substring(2);
    }
    while (p.startsWith("/")) {
      p = p.substring(1);
    }
    return p;
  }

  /**
   * A repo-relative glob as a pattern: {@code **}{@code /} any folders (or none), {@code /**}
   * anything below, {@code **} anything, {@code *} within one name, {@code ?} one character.
   */
  static Pattern glob(String glob) {
    String g = normalized(glob);
    StringBuilder re = new StringBuilder();
    int i = 0;
    while (i < g.length()) {
      if (g.startsWith("**/", i)) {
        re.append("(?:.*/)?");
        i += 3;
      } else if (g.startsWith("/**", i)) {
        re.append("/.*");
        i += 3;
      } else if (g.startsWith("**", i)) {
        re.append(".*");
        i += 2;
      } else {
        char c = g.charAt(i++);
        if (c == '*') {
          re.append("[^/]*");
        } else if (c == '?') {
          re.append("[^/]");
        } else {
          re.append(Pattern.quote(String.valueOf(c)));
        }
      }
    }
    return Pattern.compile(re.toString());
  }
}

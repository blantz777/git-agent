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
package net.blantz.gitagent.alerts;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.blantz.gitagent.forgejo.ForgejoClient.Issue;
import org.jspecify.annotations.Nullable;

/**
 * Alerts on one host that share one issue ({@code git-agent.alerts.group-window}): the first
 * alert's. A host restart takes several services down at once, and one issue per service flooded
 * the mail (2026-12-01: five issues and ten mails for one macOS update). Used only on the alerts
 * thread, so it isn't synchronized.
 */
final class HostGroup {

  private final @Nullable String host;
  private final Issue issue;
  private final Instant start;
  private final String leader;

  /** Each member's latest alert, the leader first. */
  private final Map<String, Alert> members = new LinkedHashMap<>();

  private final Set<String> resolved = new HashSet<>();

  /**
   * A group started by the alert whose issue it shares.
   *
   * @param leader the first alert
   * @param issue its issue
   * @param start when it started (its start, else now)
   */
  HostGroup(final Alert leader, final Issue issue, final Instant start) {
    this.host = leader.host();
    this.issue = issue;
    this.start = start;
    this.leader = leader.key();
    members.put(leader.key(), leader);
  }

  /** The shared issue. */
  Issue issue() {
    return issue;
  }

  /** Whether the alert is one of the group's. */
  boolean has(final Alert alert) {
    return members.containsKey(alert.key());
  }

  /** Whether an alert that started at {@code when} belongs with this group. */
  boolean near(final Instant when, final Duration window) {
    return Duration.between(start, when).abs().compareTo(window) <= 0;
  }

  /**
   * Adds a firing alert, or marks a member firing again.
   *
   * @param alert the alert
   * @return whether it is new to the group
   */
  boolean add(final Alert alert) {
    resolved.remove(alert.key());
    return members.put(alert.key(), alert) == null;
  }

  /**
   * Marks a member resolved.
   *
   * @param alert its resolved alert
   * @return whether every member has now resolved
   */
  boolean resolve(final Alert alert) {
    members.put(alert.key(), alert);
    resolved.add(alert.key());
    return resolved.containsAll(members.keySet());
  }

  /** How many members, and how many have resolved, as "k of n". */
  String progress() {
    return resolved.size() + " of " + members.size();
  }

  /**
   * The issue's body: its own text, then the other members with their markers, so each can be found
   * by its key too.
   *
   * @param window the group window, for the explanation
   * @param when formats a time
   * @return the body
   */
  String body(final Duration window, final java.util.function.Function<Instant, String> when) {
    final StringBuilder b = new StringBuilder(issue.body() == null ? "" : issue.body().strip());
    final List<String> lines = new ArrayList<>();
    members.forEach(
        (key, a) -> {
          if (!key.equals(leader)) {
            lines.add(
                "- "
                    + AlertDiagnosis.title(a)
                    + ", since "
                    + when.apply(a.startsAt())
                    + " <!-- alert="
                    + key
                    + " -->");
          }
        });
    if (lines.isEmpty()) return b.toString();
    if (b.length() > 0) b.append("\n\n");
    b.append("### Also firing on ")
        .append(host)
        .append("\n\nThese started within ")
        .append(window.toMinutes())
        .append(
            " minutes of this alert, so they share this issue (no issue or diagnosis of"
                + " their own):\n\n")
        .append(String.join("\n", lines));
    return b.toString();
  }

  /**
   * The one comment once every member has resolved.
   *
   * @param when formats a time
   * @param minutes formats a duration
   * @return the comment
   */
  String resolvedComment(
      final java.util.function.Function<Instant, String> when,
      final java.util.function.Function<Duration, String> minutes) {
    final StringBuilder b = new StringBuilder();
    if (members.size() == 1) {
      final Alert a = members.values().iterator().next();
      b.append("**Resolved** at ").append(when.apply(a.endsAt()));
      if (a.firedFor() != null) b.append(", after ").append(minutes.apply(a.firedFor()));
      return b.append(". Close this issue when nothing more is needed.").toString();
    }
    b.append("**Resolved:** all ")
        .append(members.size())
        .append(" alerts on ")
        .append(host)
        .append(".\n\n");
    members
        .values()
        .forEach(
            a -> {
              b.append("- ")
                  .append(AlertDiagnosis.title(a))
                  .append(": at ")
                  .append(when.apply(a.endsAt()));
              if (a.firedFor() != null) b.append(", after ").append(minutes.apply(a.firedFor()));
              b.append('\n');
            });
    return b.append("\nClose this issue when nothing more is needed.").toString();
  }
}

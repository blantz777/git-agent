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

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import net.blantz.gitagent.forgejo.ForgejoClient.Issue;
import org.junit.jupiter.api.Test;

/** The edges of {@link HostGroup}: its window and the body it writes. */
class HostGroupTest {

  private static final Instant START = Instant.parse("2026-11-25T17:00:00Z");
  private static final Duration WINDOW = Duration.ofMinutes(10);

  private static Alert alert(final String service) {
    return new Alert(
        true,
        "Service down",
        Map.of("alertname", "Service down", "service", service, "host", "defiant"),
        "",
        START,
        null,
        service,
        Map.of(),
        "");
  }

  private static Issue issue(final String body) {
    return new Issue("Ai-router", 7, "t", body, List.of(), "u7");
  }

  @Test
  void anAlertExactlyAtTheEdgeOfTheWindowBelongsWithEitherSide() {
    final HostGroup group = new HostGroup(alert("router"), issue("b"), START);
    assertThat(group.near(START, WINDOW)).isTrue();
    assertThat(group.near(START.plus(WINDOW), WINDOW)).isTrue();
    assertThat(group.near(START.minus(WINDOW), WINDOW)).isTrue();
    assertThat(group.near(START.plus(WINDOW).plusMillis(1), WINDOW)).isFalse();
    assertThat(group.near(START.minus(WINDOW).minusMillis(1), WINDOW)).isFalse();
  }

  @Test
  void aGroupOfOneKeepsItsIssuesOwnText() {
    final HostGroup group = new HostGroup(alert("router"), issue("  the diagnosis \n"), START);
    assertThat(group.body(WINDOW, t -> "then")).isEqualTo("the diagnosis");
  }

  @Test
  void anIssueWithoutTextStartsDirectlyWithTheOtherAlerts() {
    final HostGroup group = new HostGroup(alert("router"), issue(null), START);
    group.add(alert("spock"));
    assertThat(group.body(WINDOW, t -> "then"))
        .startsWith("### Also firing on defiant\n\nThese started within 10 minutes")
        .endsWith("- Service down: spock on defiant, since then <!-- alert=service-down/spock -->");
  }

  @Test
  void otherAlertsFollowTheIssuesTextAfterABlankLine() {
    final HostGroup group = new HostGroup(alert("router"), issue("text"), START);
    group.add(alert("spock"));
    assertThat(group.body(WINDOW, t -> "then")).startsWith("text\n\n### Also firing on defiant");
  }
}

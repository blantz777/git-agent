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
package net.blantz.gitagent.status;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class AgentMetersTest {

  private final SimpleMeterRegistry registry = new SimpleMeterRegistry();

  @BeforeEach
  void add() throws ReflectiveOperationException {
    forgetGauges();
    Metrics.addRegistry(registry);
  }

  /**
   * The gauges are made once per JVM and then reused, so a value an earlier test left (or the same
   * test, run again) could stand in for one never set: start each test with none.
   */
  private static void forgetGauges() throws ReflectiveOperationException {
    final Field gauges = AgentMeters.class.getDeclaredField("GAUGES");
    gauges.setAccessible(true);
    ((Map<?, ?>) gauges.get(null)).clear();
    for (final Meter m : List.copyOf(Metrics.globalRegistry.getMeters())) {
      final String name = m.getId().getName();
      if (name.equals("gitagent.issues.queued") || name.equals("gitagent.pulls.open")) {
        Metrics.globalRegistry.remove(m);
      }
    }
  }

  @AfterEach
  void remove() {
    Metrics.removeRegistry(registry);
  }

  private double gauge(final String name, final String tag, final String value) {
    return registry.find(name).tag(tag, value).gauge().value();
  }

  @Test
  void lanesQueuesAndPulls() {
    AgentMeters.laneWait("apps", "create_app", 1500);
    assertThat(
            registry
                .find("gitagent.lane.wait")
                .tags("lane", "apps", "tool", "create_app")
                .timer()
                .totalTime(TimeUnit.MILLISECONDS))
        .isEqualTo(1500);

    AgentMeters.queued("ai", 3);
    assertThat(gauge("gitagent.issues.queued", "queue", "ai")).isEqualTo(3);
    AgentMeters.queued("ai", 2);
    assertThat(gauge("gitagent.issues.queued", "queue", "ai")).isEqualTo(2);

    AgentMeters.openPulls(List.of("open", "open", "open", "ci-failing"));
    assertThat(gauge("gitagent.pulls.open", "state", "open")).isEqualTo(3);
    assertThat(gauge("gitagent.pulls.open", "state", "ci-failing")).isEqualTo(1);
    AgentMeters.openPulls(List.of("needs-you", "open", "needs-you"));
    assertThat(gauge("gitagent.pulls.open", "state", "needs-you")).isEqualTo(2);
    assertThat(gauge("gitagent.pulls.open", "state", "open")).isEqualTo(1);
    assertThat(gauge("gitagent.pulls.open", "state", "ci-failing")).isZero();
  }

  @Test
  void pullStates() {
    assertThat(AgentMeters.pullState(List.of("needs-you", "on-hold"), "failure"))
        .isEqualTo("on-hold");
    assertThat(AgentMeters.pullState(List.of("ci-failing", "needs-you"), "failure"))
        .isEqualTo("needs-you");
    assertThat(AgentMeters.pullState(List.of("ci-failing"), "failure")).isEqualTo("ci-failing");
    assertThat(AgentMeters.pullState(List.of(), "pending")).isEqualTo("checks-pending");
    assertThat(AgentMeters.pullState(List.of("git-agent"), "success")).isEqualTo("open");
  }

  @Test
  void answersBuildsAndModels() {
    AgentMeters.answer("ai", "CI_REPAIR", "revised");
    assertThat(
            registry
                .find("gitagent.pulls.answers")
                .tags("repos", "ai", "kind", "ci_repair", "outcome", "revised")
                .counter()
                .count())
        .isEqualTo(1);

    AgentMeters.appBuild("REACT_NATIVE", "PASSED", 3, TimeUnit.MINUTES.toNanos(2));
    assertThat(
            registry
                .find("gitagent.app.build.rounds")
                .tags("type", "react_native", "outcome", "passed")
                .summary()
                .totalAmount())
        .isEqualTo(3);
    assertThat(registry.find("gitagent.app.build.duration").timer().totalTime(TimeUnit.MINUTES))
        .isEqualTo(2);

    AgentMeters.modelCall("coder", true, 900);
    AgentMeters.modelCall("coder", false, 100);
    assertThat(
            registry
                .find("gitagent.model.calls")
                .tags("role", "coder", "outcome", "error")
                .counter()
                .count())
        .isEqualTo(1);
    assertThat(registry.find("gitagent.model.duration").tag("role", "coder").timer().count())
        .isEqualTo(2);
  }
}

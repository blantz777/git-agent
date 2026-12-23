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

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

/** When {@link Alert} has an end time and how long it fired. */
class AlertPitTest {

  private static Alert one(String json) throws Exception {
    List<Alert> alerts = Alert.of(new ObjectMapper().readTree("{\"alerts\":[" + json + "]}"));
    assertThat(alerts).hasSize(1);
    return alerts.get(0);
  }

  @Test
  void aResolvedAlertEndsAndFiredForItsDuration() throws Exception {
    Alert a =
        one(
            "{\"status\":\"resolved\",\"startsAt\":\"2026-11-25T17:00:00Z\","
                + "\"endsAt\":\"2026-11-25T17:30:00Z\"}");
    assertThat(a.firing()).isFalse();
    assertThat(a.endsAt()).isEqualTo(Instant.parse("2026-11-25T17:30:00Z"));
    assertThat(a.firedFor()).isEqualTo(Duration.ofMinutes(30));
  }

  @Test
  void aFiringAlertHasNoEnd() throws Exception {
    Alert a =
        one(
            "{\"status\":\"firing\",\"startsAt\":\"2026-11-25T17:00:00Z\","
                + "\"endsAt\":\"2026-11-25T17:30:00Z\"}");
    assertThat(a.endsAt()).isNull();
    assertThat(a.firedFor()).isNull();
  }

  @Test
  void anEndAtOrBeforeTheEpochIsNoEnd() throws Exception {
    assertThat(one("{\"status\":\"resolved\",\"endsAt\":\"1970-01-01T00:00:00Z\"}").endsAt())
        .isNull();
    assertThat(one("{\"status\":\"resolved\",\"endsAt\":\"1970-01-01T00:00:01Z\"}").endsAt())
        .isEqualTo(Instant.ofEpochSecond(1));
    assertThat(one("{\"status\":\"resolved\",\"endsAt\":\"0001-01-01T00:00:00Z\"}").endsAt())
        .isNull();
    assertThat(one("{\"status\":\"resolved\"}").endsAt()).isNull();
  }

  @Test
  void firedForNeedsBothTimes() throws Exception {
    Alert noStart = one("{\"status\":\"resolved\",\"endsAt\":\"2026-11-25T17:30:00Z\"}");
    assertThat(noStart.endsAt()).isNotNull();
    assertThat(noStart.firedFor()).isNull();
    Alert noEnd = one("{\"status\":\"resolved\",\"startsAt\":\"2026-11-25T17:30:00Z\"}");
    assertThat(noEnd.firedFor()).isNull();
  }
}

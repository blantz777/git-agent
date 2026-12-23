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
import java.util.Map;
import org.junit.jupiter.api.Test;

class AlertTest {

  static final String PAYLOAD =
      """
      {"receiver":"diagnose","status":"firing","alerts":[
        {"status":"firing",
         "labels":{"alertname":"Service down","grafana_folder":"Private AI","service":"router",
                   "host":"defiant","cluster":"private-ai"},
         "annotations":{"summary":"router on defiant fails its health check"},
         "startsAt":"2026-11-25T17:00:00Z","endsAt":"0001-01-01T00:00:00Z",
         "fingerprint":"abc","values":{"A":1,"B":1},
         "generatorURL":"http://grafana/alerting/grafana/service-down/view"},
        {"status":"resolved","labels":{"alertname":"Disk almost full","host":"mini3"},
         "startsAt":"2026-11-25T17:00:00-05:00","endsAt":"2026-11-25T17:30:00-05:00"},
        {"labels":{},"startsAt":"not a time"}
      ]}
      """;

  static List<Alert> parsed() throws Exception {
    return Alert.of(new ObjectMapper().readTree(PAYLOAD));
  }

  @Test
  void readsGrafanasWebhook() throws Exception {
    final List<Alert> alerts = parsed();
    assertThat(alerts).hasSize(3);

    final Alert down = alerts.get(0);
    assertThat(down.firing()).isTrue();
    assertThat(down.name()).isEqualTo("Service down");
    assertThat(down.summary()).isEqualTo("router on defiant fails its health check");
    assertThat(down.startsAt()).isEqualTo(Instant.parse("2026-11-25T17:00:00Z"));
    assertThat(down.endsAt()).isNull();
    assertThat(down.firedFor()).isNull();
    assertThat(down.fingerprint()).isEqualTo("abc");
    assertThat(down.values()).containsEntry("A", "1");
    assertThat(down.service()).isEqualTo("router");
    assertThat(down.host()).isEqualTo("defiant");
    assertThat(down.scope()).isEqualTo("router");
    assertThat(down.key()).isEqualTo("service-down/router");
    assertThat(down.labelText()).isEqualTo("service=router, host=defiant, cluster=private-ai");

    final Alert disk = alerts.get(1);
    assertThat(disk.firing()).isFalse();
    assertThat(disk.service()).isNull();
    assertThat(disk.scope()).isEqualTo("mini3");
    assertThat(disk.firedFor()).isEqualTo(Duration.ofMinutes(30));

    final Alert bare = alerts.get(2);
    assertThat(bare.firing()).isTrue();
    assertThat(bare.name()).isEqualTo("alert");
    assertThat(bare.startsAt()).isNull();
    assertThat(bare.host()).isNull();
    assertThat(bare.scope()).isEqualTo("all");
  }

  @Test
  void aBlankLabelIsNoServiceOrHost() {
    final Alert a =
        new Alert(
            true,
            "x",
            Map.of("service", " ", "application", "spock", "host", ""),
            "",
            null,
            null,
            "",
            Map.of(),
            "");
    assertThat(a.service()).isEqualTo("spock");
    assertThat(a.host()).isNull();
    assertThat(Alert.time("")).isNull();
  }
}

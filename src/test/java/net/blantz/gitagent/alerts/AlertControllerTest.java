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
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.ResponseEntity;

class AlertControllerTest {

  @TempDir Path dir;

  private final AlertSettings settings = new AlertSettings();
  private final AlertDiagnosis diagnosis = mock(AlertDiagnosis.class);
  private AlertController controller;

  @BeforeEach
  void setUp() throws Exception {
    final Path token = dir.resolve("alerts-token");
    Files.writeString(token, "s3cret\n");
    settings.setTokenFile(token.toString());
    settings.setEnabled(true);
    controller = new AlertController(settings, diagnosis);
  }

  private static Object field(final ResponseEntity<Map<String, Object>> r, final String key) {
    return r.getBody().get(key);
  }

  @Test
  void queuesTheAlertsOfAnAuthorizedNotification() {
    when(diagnosis.submit(anyList())).thenReturn(2);
    final ResponseEntity<Map<String, Object>> r =
        controller.receive("Bearer s3cret", AlertTest.PAYLOAD);
    assertThat(r.getStatusCode().value()).isEqualTo(202);
    assertThat(field(r, "alerts")).isEqualTo(3);
    assertThat(field(r, "queued")).isEqualTo(2);
  }

  @Test
  void refusesWhatItShouldnt() throws Exception {
    assertThat(controller.receive(null, "{}").getStatusCode().value()).isEqualTo(401);
    assertThat(controller.receive("Basic s3cret", "{}").getStatusCode().value()).isEqualTo(401);
    // Same length as "Bearer " in front of the right token: only the scheme is wrong.
    assertThat(controller.receive("Basic  s3cret", "{}").getStatusCode().value()).isEqualTo(401);
    assertThat(controller.receive("Bearer nope", "{}").getStatusCode().value()).isEqualTo(401);
    assertThat(controller.receive("Bearer s3cret", "not json{").getStatusCode().value())
        .isEqualTo(400);

    Files.delete(Path.of(settings.getTokenFile()));
    assertThat(controller.receive("Bearer s3cret", "{}").getStatusCode().value()).isEqualTo(503);
    settings.setTokenFile("");
    assertThat(controller.receive("Bearer s3cret", "{}").getStatusCode().value()).isEqualTo(503);

    settings.setEnabled(false);
    final ResponseEntity<Map<String, Object>> off = controller.receive("Bearer s3cret", "{}");
    assertThat(off.getStatusCode().value()).isEqualTo(404);
    assertThat(field(off, "error")).isEqualTo("alerts are off");
    verify(diagnosis, never()).submit(anyList());
  }

  @Test
  void settingsHaveTheirDefaults() {
    final AlertSettings s = new AlertSettings();
    assertThat(s.isEnabled()).isFalse();
    assertThat(s.getTokenFile()).isEmpty();
    assertThat(s.getLokiUrl()).startsWith("http://");
    assertThat(s.getPrometheusUrl()).startsWith("http://");
    assertThat(s.getGrafanaUrl()).startsWith("http://");
    assertThat(s.getLogWindow()).hasMinutes(30);
    assertThat(s.getMaxLogLines()).isEqualTo(200);
    assertThat(s.getMaxPerHour()).isEqualTo(6);
    assertThat(s.getQuietPeriod()).hasHours(12);
    assertThat(s.getLabel()).isEqualTo("bug");
    assertThat(s.getDefaultRepo()).isEqualTo("cluster-build");
    s.setLokiUrl("l");
    s.setPrometheusUrl("p");
    s.setGrafanaUrl("g");
    s.setLogWindow(java.time.Duration.ZERO);
    s.setMaxLogLines(1);
    s.setQuietPeriod(java.time.Duration.ZERO);
    s.setLabel("x");
    s.setDefaultRepo("r");
    s.setRepos(Map.of("a", "b"));
    assertThat(s.getRepos()).containsEntry("a", "b");
    assertThat(s.getLokiUrl() + s.getPrometheusUrl() + s.getGrafanaUrl()).isEqualTo("lpg");
  }
}

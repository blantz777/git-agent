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
package com.lantz.gitagent.alerts;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code POST /api/alerts}: Grafana's webhook contact point {@code diagnose} (cluster-build
 * ops/monitoring/grafana/alerts.py) sends each notification here with {@code Authorization: Bearer
 * <token>}, the token in {@code git-agent.alerts.token-file}. The alerts are queued for {@link
 * AlertDiagnosis} and the answer is 202 at once. 404 while alerts are off, 503 without a token
 * file, 401 for a wrong token, 400 for a body that isn't JSON.
 */
@RestController
public class AlertController {

  private static final ObjectMapper JSON = new ObjectMapper();

  private final AlertSettings settings;
  private final AlertDiagnosis diagnosis;

  /**
   * Creates the controller (Spring does).
   *
   * @param settings {@code git-agent.alerts.*}
   * @param diagnosis the job the alerts go to
   */
  public AlertController(final AlertSettings settings, final AlertDiagnosis diagnosis) {
    this.settings = settings;
    this.diagnosis = diagnosis;
  }

  /**
   * Takes a Grafana webhook notification.
   *
   * @param authorization the request's {@code Authorization} header
   * @param body the notification (Grafana's webhook JSON)
   * @return 202 with how many alerts were queued, or an error
   */
  @PostMapping("/api/alerts")
  public ResponseEntity<Map<String, Object>> receive(
      @RequestHeader(value = "Authorization", required = false) final String authorization,
      @RequestBody final String body) {
    if (!settings.isEnabled()) return error(HttpStatus.NOT_FOUND, "alerts are off");
    final String token = token();
    if (token.isEmpty()) return error(HttpStatus.SERVICE_UNAVAILABLE, "no token configured");
    if (!matches(token, authorization)) return error(HttpStatus.UNAUTHORIZED, "wrong token");
    final List<Alert> alerts;
    try {
      alerts = Alert.of(JSON.readTree(body));
    } catch (JsonProcessingException e) {
      return error(HttpStatus.BAD_REQUEST, "not JSON");
    }
    final int queued = diagnosis.submit(alerts);
    return ResponseEntity.accepted().body(Map.of("alerts", alerts.size(), "queued", queued));
  }

  private String token() {
    if (settings.getTokenFile().isBlank()) return "";
    try {
      return Files.readString(Path.of(settings.getTokenFile())).strip();
    } catch (IOException e) {
      return "";
    }
  }

  private static boolean matches(final String token, final String authorization) {
    if (authorization == null || !authorization.startsWith("Bearer ")) return false;
    return MessageDigest.isEqual(
        token.getBytes(StandardCharsets.UTF_8),
        authorization.substring("Bearer ".length()).strip().getBytes(StandardCharsets.UTF_8));
  }

  private static ResponseEntity<Map<String, Object>> error(
      final HttpStatus status, final String message) {
    return ResponseEntity.status(status).body(Map.of("error", message));
  }
}

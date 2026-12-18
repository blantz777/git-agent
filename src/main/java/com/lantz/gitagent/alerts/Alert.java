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

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * One alert of a Grafana webhook notification.
 *
 * @param firing whether it fires ({@code false}: resolved)
 * @param name the rule's title ({@code alertname})
 * @param labels its labels (the rule's and the series')
 * @param summary its {@code summary} annotation
 * @param startsAt when it started firing
 * @param endsAt when it resolved, or {@code null} while it fires
 * @param fingerprint Grafana's id for the alert's series
 * @param values the rule's query values, as Grafana formats them
 * @param url Grafana's link to the rule
 */
public record Alert(
    boolean firing,
    String name,
    Map<String, String> labels,
    String summary,
    @Nullable Instant startsAt,
    @Nullable Instant endsAt,
    String fingerprint,
    Map<String, String> values,
    String url) {

  /**
   * The labels that name what an alert is about, in the order they are tried. {@code node} before
   * {@code application} and {@code job}: an Ollama node's alert comes from the router's metrics,
   * which carry the router's own.
   */
  static final List<String> SERVICE_LABELS = List.of("service", "node", "application", "job");

  /** Grafana's own labels, left out of an issue's label list. */
  private static final Set<String> GRAFANA_LABELS = Set.of("alertname", "grafana_folder");

  /**
   * The alerts of a Grafana webhook notification.
   *
   * @param payload the notification's JSON
   * @return its alerts
   */
  public static List<Alert> of(final JsonNode payload) {
    final List<Alert> out = new ArrayList<>();
    payload.path("alerts").forEach(a -> out.add(one(a)));
    return out;
  }

  private static Alert one(final JsonNode a) {
    final Map<String, String> labels = strings(a.path("labels"));
    final Map<String, String> values = strings(a.path("values"));
    final Instant ends = time(a.path("endsAt").asText(""));
    final boolean firing = !"resolved".equalsIgnoreCase(a.path("status").asText("firing"));
    return new Alert(
        firing,
        labels.getOrDefault("alertname", "alert"),
        labels,
        a.path("annotations").path("summary").asText(""),
        time(a.path("startsAt").asText("")),
        firing || ends == null || ends.getEpochSecond() <= 0 ? null : ends,
        a.path("fingerprint").asText(""),
        values,
        a.path("generatorURL").asText(""));
  }

  private static Map<String, String> strings(final JsonNode node) {
    final Map<String, String> out = new LinkedHashMap<>();
    node.properties().forEach(e -> out.put(e.getKey(), e.getValue().asText()));
    return out;
  }

  /** An RFC 3339 time, or {@code null}. */
  static @Nullable Instant time(final String text) {
    if (text.isBlank()) return null;
    try {
      return OffsetDateTime.parse(text).toInstant();
    } catch (DateTimeParseException e) {
      return null;
    }
  }

  /**
   * The service the alert is about: its first label of {@link #SERVICE_LABELS}, or {@code null}.
   *
   * @return the service
   */
  public @Nullable String service() {
    for (final String l : SERVICE_LABELS) {
      final String v = labels.get(l);
      if (v != null && !v.isBlank()) return v;
    }
    return null;
  }

  /**
   * The host the alert is about, or {@code null}.
   *
   * @return its {@code host} label
   */
  public @Nullable String host() {
    final String h = labels.get("host");
    return h == null || h.isBlank() ? null : h;
  }

  /**
   * What the alert is about, for its issue: the service, else the host, else {@code all}.
   *
   * @return the scope
   */
  public String scope() {
    final String s = service();
    if (s != null) return s;
    final String h = host();
    return h == null ? "all" : h;
  }

  /**
   * The key an alert's issue is found by: rule and scope, lower case.
   *
   * @return the key
   */
  public String key() {
    return (name + "/" + scope()).toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9/._-]", "-");
  }

  /**
   * The labels worth showing (Grafana's own left out), as {@code k=v, …}.
   *
   * @return the text
   */
  public String labelText() {
    final List<String> parts = new ArrayList<>();
    labels.forEach(
        (k, v) -> {
          if (!GRAFANA_LABELS.contains(k)) parts.add(k + "=" + v);
        });
    return String.join(", ", parts);
  }

  /**
   * How long it fired, when it has resolved.
   *
   * @return the duration, or {@code null}
   */
  public @Nullable Duration firedFor() {
    return startsAt == null || endsAt == null ? null : Duration.between(startsAt, endsAt);
  }
}

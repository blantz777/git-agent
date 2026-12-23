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

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;

/**
 * Reads what an alert's diagnosis needs from Loki (log lines) and Prometheus (series), over their
 * HTTP APIs. Read-only, no credentials: both answer on the LAN without them.
 */
public class Telemetry {

  private static final ObjectMapper JSON = new ObjectMapper();
  private static final Duration TIMEOUT = Duration.ofSeconds(20);
  private static final DateTimeFormatter CLOCK =
      DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT).withZone(ZoneId.systemDefault());

  /** A log line's longest kept length. */
  static final int MAX_LINE = 500;

  /** What is masked in a log line before a model or an issue sees it. */
  private static final Pattern SECRETS =
      Pattern.compile(
          "(?i)(bearer\\s+|token[\"'=:\\s]+|password[\"'=:\\s]+|api[_-]?key[\"'=:\\s]+|secret[\"'=:\\s]+)"
              + "[A-Za-z0-9._~+/=-]{6,}");

  private final HttpClient http;
  private final String loki;
  private final String prometheus;

  /**
   * Creates the reader.
   *
   * @param lokiUrl Loki's base URL
   * @param prometheusUrl Prometheus's base URL
   */
  public Telemetry(final String lokiUrl, final String prometheusUrl) {
    this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    this.loki = strip(lokiUrl);
    this.prometheus = strip(prometheusUrl);
  }

  private static String strip(final String url) {
    return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
  }

  /**
   * Log lines of a stream selector between two times, oldest first, each masked, cut to {@value
   * #MAX_LINE} characters and timed; a line repeated right after itself is folded ("×N").
   *
   * @param selector a LogQL stream selector, such as <code>{service="ai-router"}</code>
   * @param start from
   * @param end to
   * @param limit the most lines (the newest are kept)
   * @return the lines
   * @throws IOException when Loki can't be read
   */
  public List<String> logs(
      final String selector, final Instant start, final Instant end, final int limit)
      throws IOException {
    final String query =
        "/loki/api/v1/query_range?direction=backward&limit="
            + limit
            + "&start="
            + nanos(start)
            + "&end="
            + nanos(end)
            + "&query="
            + encode(selector);
    final TreeMap<Long, List<String>> byTime = new TreeMap<>();
    get(loki + query)
        .path("data")
        .path("result")
        .forEach(
            stream ->
                stream
                    .path("values")
                    .forEach(
                        v ->
                            byTime
                                .computeIfAbsent(v.path(0).asLong(), k -> new ArrayList<>())
                                .add(v.path(1).asText())));
    final List<String> out = new ArrayList<>();
    String last = null;
    int repeats = 0;
    for (final Map.Entry<Long, List<String>> e : byTime.entrySet()) {
      for (final String raw : e.getValue()) {
        final String line = clean(raw);
        if (line.equals(last)) {
          repeats++;
          continue;
        }
        if (repeats > 0) out.set(out.size() - 1, out.getLast() + "  (×" + (repeats + 1) + ")");
        repeats = 0;
        last = line;
        out.add(CLOCK.format(Instant.ofEpochSecond(0, e.getKey())) + "  " + line);
      }
    }
    if (repeats > 0) out.set(out.size() - 1, out.getLast() + "  (×" + (repeats + 1) + ")");
    return out;
  }

  /** A log line with secrets masked, cut to {@value #MAX_LINE} characters. */
  static String clean(final String raw) {
    String line = SECRETS.matcher(raw.strip()).replaceAll("$1***");
    if (line.length() > MAX_LINE) line = line.substring(0, MAX_LINE) + " …";
    return line;
  }

  /**
   * One PromQL expression over a time range, as text: each series' labels and its values from
   * oldest to newest.
   *
   * @param expr the expression
   * @param start from
   * @param end to
   * @param step the step between values
   * @return one line per series, or {@code "(no data)"}
   * @throws IOException when Prometheus can't be read
   */
  public String series(
      final String expr, final Instant start, final Instant end, final Duration step)
      throws IOException {
    final JsonNode result =
        get(prometheus
                + "/api/v1/query_range?query="
                + encode(expr)
                + "&start="
                + start.getEpochSecond()
                + "&end="
                + end.getEpochSecond()
                + "&step="
                + step.toSeconds())
            .path("data")
            .path("result");
    if (result.isEmpty()) return "(no data)";
    final List<String> lines = new ArrayList<>();
    result.forEach(
        s -> {
          final List<String> labels = new ArrayList<>();
          s.path("metric")
              .properties()
              .forEach(e -> labels.add(e.getKey() + "=" + e.getValue().asText()));
          final List<String> values = new ArrayList<>();
          s.path("values").forEach(v -> values.add(number(v.path(1).asText())));
          lines.add("{" + String.join(", ", labels) + "}: " + String.join(" ", values));
        });
    return String.join("\n", lines);
  }

  /** A Prometheus value, shortened ("0.9871234" → "0.987"). */
  static String number(final String text) {
    try {
      final double d = Double.parseDouble(text);
      if (d == Math.rint(d) && Math.abs(d) < 1e15) return Long.toString((long) d);
      return String.format(Locale.ROOT, "%.3g", d);
    } catch (NumberFormatException e) {
      return text;
    }
  }

  private JsonNode get(final String url) throws IOException {
    final HttpRequest req = HttpRequest.newBuilder(URI.create(url)).timeout(TIMEOUT).GET().build();
    final HttpResponse<String> res;
    try {
      res = http.send(req, HttpResponse.BodyHandlers.ofString());
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IOException("interrupted reading " + url, e);
    }
    if (res.statusCode() != 200) {
      throw new IOException("HTTP " + res.statusCode() + " from " + URI.create(url).getPath());
    }
    return JSON.readTree(res.body());
  }

  private static String encode(final String text) {
    return URLEncoder.encode(text, StandardCharsets.UTF_8);
  }

  private static String nanos(final Instant t) {
    return t.getEpochSecond() + String.format(Locale.ROOT, "%09d", t.getNano());
  }
}

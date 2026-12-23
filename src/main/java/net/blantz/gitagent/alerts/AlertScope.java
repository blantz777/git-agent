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

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * Where an alert's evidence is and which repo it belongs to: the Loki selector for its service's
 * logs, the Prometheus series worth showing, and the repo its issue goes in.
 */
final class AlertScope {

  /** The {@code service} values in Loki (cluster-build ops/monitoring/alloy). */
  static final Set<String> LOG_SERVICES =
      Set.of(
          "ai-router",
          "git-agent",
          "spock",
          "mealie-helper",
          "ingest-watcher",
          "reranker",
          "ollama",
          "ollama-image");

  /** The hosts whose logs Alloy ships. */
  static final Set<String> LOG_HOSTS = Set.of("defiant", "mini3");

  /** The Ollama nodes (router gate ids) whose logs Alloy ships, and their selectors. */
  static final Map<String, String> NODE_LOGS =
      Map.of(
          "ultra128", "{service=\"ollama\", host=\"defiant\"}",
          "image", "{service=\"ollama-image\"}");

  /** The probe and job names that differ from the service's name in Loki and in the repos. */
  private static final Map<String, String> ALIASES = Map.of("router", "ai-router");

  private static final String DATA_VOLUME = "mountpoint=\"/System/Volumes/Data\"";

  private AlertScope() {}

  /**
   * The service's name in Loki and the repos: the alert's service, with aliases resolved.
   *
   * @param alert the alert
   * @return the name, lower case, or {@code null} when the alert names none
   */
  static @Nullable String service(final Alert alert) {
    final String s = alert.service();
    if (s == null) return null;
    final String lower = s.toLowerCase(Locale.ROOT);
    return ALIASES.getOrDefault(lower, lower);
  }

  /**
   * The LogQL stream selector for the alert's logs, or {@code null} when none are shipped.
   *
   * @param alert the alert
   * @return the selector, such as <code>{service="ai-router"}</code>
   */
  static @Nullable String logSelector(final Alert alert) {
    final String node = alert.labels().get("node");
    if (node != null && !node.isBlank()) return NODE_LOGS.get(node);
    final String service = service(alert);
    final String host = alert.host();
    if (service != null && LOG_SERVICES.contains(service))
      return "{service=" + quote(service) + "}";
    // ollama-ultra128 (probe) or a node id: the node's Ollama, on the hosts that ship it.
    if (service != null
        && service.startsWith("ollama")
        && host != null
        && LOG_HOSTS.contains(host)) {
      return "{service=\"ollama\", host=" + quote(host) + "}";
    }
    if (host != null && LOG_HOSTS.contains(host)) return "{host=" + quote(host) + "}";
    return null;
  }

  /**
   * The selector narrowed to warnings and errors.
   *
   * @param selector a selector from {@link #logSelector}
   * @return the narrowed one
   */
  static String problems(final String selector) {
    return selector.substring(0, selector.length() - 1) + ", level=~\"warn|warning|error\"}";
  }

  /**
   * The Prometheus expressions shown with the alert: its service's health, restarts and memory, and
   * its host's memory pressure and disk.
   *
   * @param alert the alert
   * @return the expressions, at most a handful
   */
  static List<String> series(final Alert alert) {
    final List<String> out = new ArrayList<>();
    final Map<String, String> labels = alert.labels();
    final String probe = labels.get("service");
    if (probe != null) out.add("probe_success{service=" + quote(probe) + "}");
    final String job = labels.getOrDefault("job", labels.get("application"));
    if (job != null && labels.get("node") == null) {
      out.add("up{job=" + quote(job) + "}");
      out.add("changes(process_start_time_seconds{job=" + quote(job) + "}[15m])");
      out.add("jvm_memory_used_bytes{job=" + quote(job) + ", area=\"heap\"}");
    }
    final String node = labels.get("node");
    if (node != null) out.add("ollama_up{node=" + quote(node) + "}");
    final String host = alert.host();
    // A node's alert carries the router's host, not the node's: its host series would mislead.
    if (host != null && node == null) {
      out.add("macos_memory_pressure_level{host=" + quote(host) + "}");
      out.add(
          "1 - node_filesystem_avail_bytes{host="
              + quote(host)
              + ", "
              + DATA_VOLUME
              + "} / node_filesystem_size_bytes{host="
              + quote(host)
              + ", "
              + DATA_VOLUME
              + "}");
    }
    return out;
  }

  /**
   * The repo an alert's issue goes in: the rule's own {@code repo} label (cluster-build alerts.py
   * gives one to a rule about a single repo), else the settings' entry for its service, else the
   * default.
   *
   * @param alert the alert
   * @param settings the settings
   * @return the repo's name in the organization
   */
  static String repo(final Alert alert, final AlertSettings settings) {
    final String own = alert.labels().get("repo");
    if (own != null && !own.isBlank()) return own;
    final String service = service(alert);
    final Map<String, String> repos = settings.getRepos();
    if (service != null && repos.containsKey(service)) return repos.get(service);
    return settings.getDefaultRepo();
  }

  /** A LogQL or PromQL string literal. */
  static String quote(final String value) {
    return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
  }
}

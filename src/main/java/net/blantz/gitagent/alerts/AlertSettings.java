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
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * {@code git-agent.alerts.*}: Grafana's alerts diagnosed into issues (cluster-build#13; plan:
 * cluster-build docs/Alert_Diagnosis_Plan.md).
 */
@Component
@ConfigurationProperties(prefix = "git-agent.alerts")
// One field per setting, each with a getter and a setter.
@SuppressWarnings("PMD.TooManyFields")
public class AlertSettings {

  private boolean enabled;
  private String tokenFile = "";
  private String lokiUrl = "http://10.0.0.254:3100";
  private String prometheusUrl = "http://10.0.1.248:9090";
  private String grafanaUrl = "http://synology.blantz.net:3340";
  private Duration logWindow = Duration.ofMinutes(30);
  private int maxLogLines = 200;
  private int maxPerHour = 6;
  private Duration quietPeriod = Duration.ofHours(12);
  private Duration groupWindow = Duration.ofMinutes(10);
  private String label = "bug";
  private String defaultRepo = "cluster-build";
  private Map<String, String> repos = new LinkedHashMap<>();

  /** Creates the settings with defaults; Spring binds overrides after construction. */
  public AlertSettings() {
    // defaults above
  }

  /**
   * Returns whether alerts are taken and diagnosed.
   *
   * @return whether they are
   */
  public boolean isEnabled() {
    return enabled;
  }

  /**
   * Sets whether alerts are taken and diagnosed.
   *
   * @param enabled whether they are
   */
  public void setEnabled(boolean enabled) {
    this.enabled = enabled;
  }

  /**
   * Returns the file holding the token Grafana sends ({@code Authorization: Bearer …}).
   *
   * @return the path
   */
  public String getTokenFile() {
    return tokenFile;
  }

  /**
   * Sets the token file.
   *
   * @param tokenFile the path
   */
  public void setTokenFile(String tokenFile) {
    this.tokenFile = tokenFile;
  }

  /**
   * Returns Loki's base URL.
   *
   * @return the URL
   */
  public String getLokiUrl() {
    return lokiUrl;
  }

  /**
   * Sets Loki's base URL.
   *
   * @param lokiUrl the URL
   */
  public void setLokiUrl(String lokiUrl) {
    this.lokiUrl = lokiUrl;
  }

  /**
   * Returns Prometheus's base URL.
   *
   * @return the URL
   */
  public String getPrometheusUrl() {
    return prometheusUrl;
  }

  /**
   * Sets Prometheus's base URL.
   *
   * @param prometheusUrl the URL
   */
  public void setPrometheusUrl(String prometheusUrl) {
    this.prometheusUrl = prometheusUrl;
  }

  /**
   * Returns Grafana's URL, for the links in an issue.
   *
   * @return the URL
   */
  public String getGrafanaUrl() {
    return grafanaUrl;
  }

  /**
   * Sets Grafana's URL.
   *
   * @param grafanaUrl the URL
   */
  public void setGrafanaUrl(String grafanaUrl) {
    this.grafanaUrl = grafanaUrl;
  }

  /**
   * Returns how far before an alert's start the logs are read.
   *
   * @return the window
   */
  public Duration getLogWindow() {
    return logWindow;
  }

  /**
   * Sets how far before an alert's start the logs are read.
   *
   * @param logWindow the window
   */
  public void setLogWindow(Duration logWindow) {
    this.logWindow = logWindow;
  }

  /**
   * Returns the most log lines read for one alert.
   *
   * @return the count
   */
  public int getMaxLogLines() {
    return maxLogLines;
  }

  /**
   * Sets the most log lines read for one alert.
   *
   * @param maxLogLines the count
   */
  public void setMaxLogLines(int maxLogLines) {
    this.maxLogLines = maxLogLines;
  }

  /**
   * Returns the most diagnoses (model calls) an hour.
   *
   * @return the count
   */
  public int getMaxPerHour() {
    return maxPerHour;
  }

  /**
   * Sets the most diagnoses an hour.
   *
   * @param maxPerHour the count
   */
  public void setMaxPerHour(int maxPerHour) {
    this.maxPerHour = maxPerHour;
  }

  /**
   * Returns how long after a diagnosis the same alert gets only a comment, not another one.
   *
   * @return the period
   */
  public Duration getQuietPeriod() {
    return quietPeriod;
  }

  /**
   * Sets the quiet period.
   *
   * @param quietPeriod the period
   */
  public void setQuietPeriod(Duration quietPeriod) {
    this.quietPeriod = quietPeriod;
  }

  /**
   * Returns how close together two alerts on one host must start to share an issue; zero turns
   * grouping off.
   *
   * @return the window
   */
  public Duration getGroupWindow() {
    return groupWindow;
  }

  /**
   * Sets the group window.
   *
   * @param groupWindow the window
   */
  public void setGroupWindow(Duration groupWindow) {
    this.groupWindow = groupWindow;
  }

  /**
   * Returns the label an alert's issue gets.
   *
   * @return the label
   */
  public String getLabel() {
    return label;
  }

  /**
   * Sets the label an alert's issue gets.
   *
   * @param label the label
   */
  public void setLabel(String label) {
    this.label = label;
  }

  /**
   * Returns the repo for an alert no entry of {@link #getRepos()} names.
   *
   * @return the repo's name in the organization
   */
  public String getDefaultRepo() {
    return defaultRepo;
  }

  /**
   * Sets the default repo.
   *
   * @param defaultRepo the repo's name in the organization
   */
  public void setDefaultRepo(String defaultRepo) {
    this.defaultRepo = defaultRepo;
  }

  /**
   * Returns the repo for each service name an alert can carry.
   *
   * @return service → repo
   */
  public Map<String, String> getRepos() {
    return repos;
  }

  /**
   * Sets the repo for each service name.
   *
   * @param repos service → repo
   */
  public void setRepos(Map<String, String> repos) {
    this.repos = repos;
  }
}

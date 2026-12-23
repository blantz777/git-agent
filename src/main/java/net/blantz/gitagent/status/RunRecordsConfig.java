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

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** The run records (git-agent#18): {@code git-agent.records.dir} and {@code .keep-days}. */
@Configuration
public class RunRecordsConfig {

  /** Creates the configuration. */
  public RunRecordsConfig() {}

  /**
   * The run records.
   *
   * @param dir where each run's folder goes
   * @param keepDays how many days a run's folder is kept
   * @return the records
   */
  @Bean
  public RunRecords runRecords(
      @Value("${git-agent.records.dir:${user.home}/ai-env/git-agent/records}") String dir,
      @Value("${git-agent.records.keep-days:14}") int keepDays) {
    return new RunRecords(Path.of(dir), Duration.ofDays(keepDays), Clock.systemUTC());
  }
}

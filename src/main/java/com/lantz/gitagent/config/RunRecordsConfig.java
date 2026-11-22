package com.lantz.gitagent.config;

import com.lantz.gitagent.status.RunRecords;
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

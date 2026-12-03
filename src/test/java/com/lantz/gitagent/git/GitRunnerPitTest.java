package com.lantz.gitagent.git;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.lantz.gitagent.config.GitAgentProperties;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;

/** {@link GitRunner}'s warning about a configured SSH key that isn't there. */
class GitRunnerPitTest {

  @TempDir Path tmp;

  private final Logger logger = (Logger) LoggerFactory.getLogger(GitRunner.class);
  private final ListAppender<ILoggingEvent> appender = new ListAppender<>();

  @BeforeEach
  void attach() {
    appender.start();
    logger.addAppender(appender);
  }

  @AfterEach
  void detach() {
    logger.detachAppender(appender);
  }

  private List<String> warningsFor(String key) {
    appender.list.clear();
    GitAgentProperties p = new GitAgentProperties();
    p.setSshKey(key);
    new GitRunner(p);
    return appender.list.stream()
        .filter(e -> e.getLevel() == Level.WARN)
        .map(ILoggingEvent::getFormattedMessage)
        .toList();
  }

  @Test
  void onlyAMissingKeyFileIsWarnedAbout() throws Exception {
    Path key = Files.writeString(tmp.resolve("id_ed25519"), "k");
    String missing = tmp.resolve("missing").toString();

    assertThat(warningsFor(null)).isEmpty();
    assertThat(warningsFor("  ")).isEmpty();
    assertThat(warningsFor(key.toString())).isEmpty();
    assertThat(warningsFor(missing))
        .containsExactly(
            "GitRunner: git-agent.ssh-key "
                + missing
                + " does not exist — using the default SSH identity");
  }
}

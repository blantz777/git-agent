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
package net.blantz.gitagent.git;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import net.blantz.gitagent.config.GitAgentProperties;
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

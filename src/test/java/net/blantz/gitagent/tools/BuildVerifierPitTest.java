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
package net.blantz.gitagent.tools;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import net.blantz.gitagent.config.GitAgentProperties;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;

/** {@link BuildVerifier}'s summary of a failed compile and its included builds without repos. */
class BuildVerifierPitTest {

  @TempDir Path tmp;

  private final Logger logger = (Logger) LoggerFactory.getLogger(BuildVerifier.class);
  private final ListAppender<ILoggingEvent> appender = new ListAppender<>();

  @BeforeEach
  void attachAppender() {
    appender.start();
    logger.addAppender(appender);
  }

  @AfterEach
  void detachAppender() {
    logger.detachAppender(appender);
  }

  @Test
  void aBuildOnTheHostIsLoggedWithoutSandboxAndWarnedAboutOnce() throws Exception {
    BuildVerifier verifier = new BuildVerifier(new GitAgentProperties());
    File tree = Files.createDirectories(tmp.resolve("host")).toFile();
    verifier.run(tree, "true", Duration.ofSeconds(30), Map.of());
    verifier.run(tree, "true", Duration.ofSeconds(30), Map.of());
    assertThat(
            appender.list.stream()
                .filter(e -> e.getLevel() == Level.INFO)
                .map(ILoggingEvent::getFormattedMessage)
                .filter(m -> m.startsWith("BuildVerifier: running"))
                .toList())
        .containsExactly(
            "BuildVerifier: running 'true' in " + tree, "BuildVerifier: running 'true' in " + tree);
    assertThat(
            appender.list.stream()
                .filter(e -> e.getLevel() == Level.WARN)
                .map(ILoggingEvent::getFormattedMessage)
                .toList())
        .hasSize(1)
        .allMatch(m -> m.startsWith("BuildVerifier: builds run on the host"));
  }

  @Test
  void aFailedCompileSaysSo() {
    assertThat(new BuildVerifier.Result(BuildVerifier.Status.FAILED, "x", false).summary())
        .isEqualTo("**Build check:** FAILED — see build output below");
  }

  @Test
  void withoutAWorkspaceNoSiblingIsLinked() throws Exception {
    File tree = Files.createDirectories(tmp.resolve("work/tree")).toFile();
    Files.writeString(tree.toPath().resolve("settings.gradle"), "includeBuild '../build-logic'\n");
    new BuildVerifier(new GitAgentProperties()).linkIncludedBuilds(tree);
    assertThat(tmp.resolve("work/build-logic")).doesNotExist();
  }
}

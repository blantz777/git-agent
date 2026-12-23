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
import net.blantz.gitagent.sandbox.FakeTart;
import net.blantz.gitagent.sandbox.TartSandbox;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;

/** The build check through the sandbox (git-agent#12), with a fake {@code tart}. */
class BuildVerifierSandboxTest {

  @TempDir Path tmp;

  private FakeTart tart;
  private GitAgentProperties props;
  private BuildVerifier verifier;
  private File tree;

  private final Logger logger = (Logger) LoggerFactory.getLogger(BuildVerifier.class);
  private final ListAppender<ILoggingEvent> appender = new ListAppender<>();

  @AfterEach
  void detachAppender() {
    logger.detachAppender(appender);
  }

  @BeforeEach
  void setUp() throws Exception {
    tart = FakeTart.in(Files.createDirectories(tmp.resolve("fake")));
    props = new GitAgentProperties();
    props.getSandbox().setTart(tart.command.toString());
    props.getSandbox().setStopTimeout(Duration.ofSeconds(10));
    props.getVerify().setCommand("touch ran-on-host");
    verifier = new BuildVerifier(props, null, new TartSandbox(props));
    appender.start();
    logger.addAppender(appender);
    tree = Files.createDirectories(tmp.resolve("work/repo/run")).toFile();
  }

  @Test
  void enabled_runsInTheVm() throws Exception {
    props.getSandbox().setEnabled(true);
    assertThat(verifier.sandboxed()).isTrue();

    BuildVerifier.Result r = verifier.verify(tree);

    assertThat(r.status()).isEqualTo(BuildVerifier.Status.PASSED);
    assertThat(r.output()).contains(tree.getPath() + "/src/A.java:3: error");
    assertThat(new File(tree, "ran-on-host")).doesNotExist();
    assertThat(tart.calls()).anyMatch(c -> c.endsWith("touch ran-on-host"));
    assertThat(
            appender.list.stream()
                .map(ILoggingEvent::getFormattedMessage)
                .filter(m -> m.startsWith("BuildVerifier: running"))
                .toList())
        .first()
        .isEqualTo("BuildVerifier: running 'touch ran-on-host' in " + tree + " (sandbox)");
    // Nothing runs on the host here, so the host warning isn't given.
    assertThat(appender.list).noneMatch(e -> e.getLevel() == Level.WARN);
  }

  @Test
  void enabledWithoutTart_failsInsteadOfRunningOnTheHost() throws Exception {
    props.getSandbox().setEnabled(true);
    tart.mark("noversion", "");

    BuildVerifier.Result r =
        verifier.run(tree, "touch ran-on-host", Duration.ofMinutes(1), Map.of());

    assertThat(r.status()).isEqualTo(BuildVerifier.Status.FAILED);
    assertThat(r.output()).contains("can't be run, so the build didn't run");
    assertThat(new File(tree, "ran-on-host")).doesNotExist();
  }

  @Test
  void disabled_runsOnTheHostAsBefore() throws Exception {
    assertThat(verifier.sandboxed()).isFalse();
    assertThat(new BuildVerifier(props).sandboxed()).isFalse();

    assertThat(verifier.run(tree, "touch ran-on-host", Duration.ofMinutes(1), Map.of()).status())
        .isEqualTo(BuildVerifier.Status.PASSED);
    assertThat(verifier.run(tree, "true", Duration.ofMinutes(1), Map.of()).status())
        .isEqualTo(BuildVerifier.Status.PASSED);
    assertThat(new File(tree, "ran-on-host")).exists();
    assertThat(tart.calls()).isEmpty();
  }
}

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
package net.blantz.gitagent.sandbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.after;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import net.blantz.gitagent.config.GitAgentProperties;
import net.blantz.gitagent.util.ProcessRunner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** {@link SandboxSelfCheck} against a mocked sandbox. */
class SandboxSelfCheckPitTest {

  @TempDir Path tmp;
  GitAgentProperties props;
  TartSandbox sandbox;

  @BeforeEach
  void setUp() {
    props = new GitAgentProperties();
    props.setWorkspace(tmp.resolve("ws").toString());
    sandbox = mock(TartSandbox.class);
  }

  @Test
  void longOutputIsCutTo500Characters() throws Exception {
    when(sandbox.enabled()).thenReturn(true);
    String out = "a".repeat(400);
    when(sandbox.run(any(File.class), anyString(), anyMap(), any(Duration.class)))
        .thenReturn(
            new ProcessRunner.Result(
                0, out.getBytes(StandardCharsets.UTF_8), "b".repeat(200), false));
    SandboxSelfCheck check = new SandboxSelfCheck(props, sandbox);
    check.check();
    assertThat(check.status())
        .containsEntry("check", "ok")
        .containsEntry("output", out + "b".repeat(100));
    assertThat((Double) check.status().get("seconds")).isBetween(0.0, 60.0);
  }

  @Test
  void interruptedCheckFailsAndKeepsTheInterrupt() throws Exception {
    when(sandbox.enabled()).thenReturn(true);
    when(sandbox.run(any(File.class), anyString(), anyMap(), any(Duration.class)))
        .thenThrow(new InterruptedException());
    SandboxSelfCheck check = new SandboxSelfCheck(props, sandbox);
    check.check();
    assertThat(Thread.interrupted()).isTrue();
    assertThat(check.status())
        .containsEntry("check", "failed")
        .containsEntry("output", "interrupted")
        .containsEntry("enabled", true);
    assertThat((Double) check.status().get("seconds")).isBetween(0.0, 60.0);
  }

  @Test
  void offNeverRunsACheck() throws Exception {
    when(sandbox.enabled()).thenReturn(false);
    SandboxSelfCheck check = new SandboxSelfCheck(props, sandbox);
    check.onReady();
    verify(sandbox, after(300).never())
        .run(any(File.class), anyString(), anyMap(), any(Duration.class));
    assertThat(check.status()).containsEntry("check", "off");
  }

  @Test
  void aPassingCheckLogsInfoAndAFailingOneLogsAnError() throws Exception {
    ch.qos.logback.classic.Logger logger =
        (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(SandboxSelfCheck.class);
    ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent> appender =
        new ch.qos.logback.core.read.ListAppender<>();
    appender.start();
    logger.addAppender(appender);
    try {
      when(sandbox.enabled()).thenReturn(true);
      when(sandbox.run(any(File.class), anyString(), anyMap(), any(Duration.class)))
          .thenReturn(
              new ProcessRunner.Result(0, "fine".getBytes(StandardCharsets.UTF_8), "", false))
          .thenReturn(
              new ProcessRunner.Result(1, "bad".getBytes(StandardCharsets.UTF_8), "", false));
      SandboxSelfCheck check = new SandboxSelfCheck(props, sandbox);
      check.check();
      assertThat(appender.list).hasSize(1);
      assertThat(appender.list.get(0).getLevel()).isEqualTo(ch.qos.logback.classic.Level.INFO);
      assertThat(appender.list.get(0).getFormattedMessage()).contains("passed").contains("fine");
      check.check();
      assertThat(appender.list).hasSize(2);
      assertThat(appender.list.get(1).getLevel()).isEqualTo(ch.qos.logback.classic.Level.ERROR);
      assertThat(appender.list.get(1).getFormattedMessage()).contains("FAILED").contains("bad");
    } finally {
      logger.detachAppender(appender);
    }
  }
}

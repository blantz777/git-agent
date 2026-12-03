package com.lantz.gitagent.sandbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.after;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.lantz.gitagent.config.GitAgentProperties;
import com.lantz.gitagent.util.ProcessRunner;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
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
}

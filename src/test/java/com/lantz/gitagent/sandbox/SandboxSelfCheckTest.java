package com.lantz.gitagent.sandbox;

import static org.assertj.core.api.Assertions.assertThat;

import com.lantz.gitagent.config.GitAgentProperties;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SandboxSelfCheckTest {

  @TempDir Path tmp;
  FakeTart tart;
  GitAgentProperties props;

  @BeforeEach
  void setUp() throws Exception {
    tart = FakeTart.in(Files.createDirectories(tmp.resolve("fake")));
    props = new GitAgentProperties();
    props.setWorkspace(tmp.resolve("ws").toString());
    props.getSandbox().setTart(tart.command.toString());
    props.getSandbox().setBootTimeout(Duration.ofSeconds(20));
    props.getSandbox().setStopTimeout(Duration.ofSeconds(10));
  }

  @Test
  void offDoesNothing() {
    SandboxSelfCheck check = new SandboxSelfCheck(props, new TartSandbox(props));
    check.onReady();
    assertThat(check.status()).containsEntry("enabled", false).containsEntry("check", "off");
  }

  @Test
  void passingCheck() throws Exception {
    props.getSandbox().setEnabled(true);
    SandboxSelfCheck check = new SandboxSelfCheck(props, new TartSandbox(props));
    assertThat(check.status()).containsEntry("check", "pending");
    check.check();
    assertThat(check.status())
        .containsEntry("check", "ok")
        .containsKeys("checkedAt", "seconds")
        .extractingByKey("output")
        .asString()
        .contains("boom");
    assertThat(tart.calls())
        .anyMatch(c -> c.startsWith("run ") && c.contains("/ws/sandbox-check"))
        .anyMatch(c -> c.contains(SandboxSelfCheck.COMMAND));
  }

  @Test
  void failingCheck() throws Exception {
    props.getSandbox().setEnabled(true);
    tart.mark("failclone", "");
    SandboxSelfCheck check = new SandboxSelfCheck(props, new TartSandbox(props));
    check.check();
    assertThat(check.status())
        .containsEntry("check", "failed")
        .extractingByKey("output")
        .asString()
        .contains("could not clone");
  }

  @Test
  void unwritableWorkspaceFails() throws Exception {
    props.getSandbox().setEnabled(true);
    Path file = Files.writeString(tmp.resolve("not-a-dir"), "x");
    props.setWorkspace(file.toString());
    SandboxSelfCheck check = new SandboxSelfCheck(props, new TartSandbox(props));
    check.check();
    assertThat(check.status()).containsEntry("check", "failed");
  }

  @Test
  void onReadyStartsTheCheck() throws Exception {
    props.getSandbox().setEnabled(true);
    SandboxSelfCheck check = new SandboxSelfCheck(props, new TartSandbox(props));
    check.onReady();
    for (int i = 0; i < 200 && "pending".equals(check.status().get("check")); i++) {
      Thread.sleep(50);
    }
    assertThat(check.status()).containsEntry("check", "ok");
  }
}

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

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import net.blantz.gitagent.config.GitAgentProperties;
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

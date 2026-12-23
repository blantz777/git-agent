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

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import net.blantz.gitagent.config.GitAgentProperties;
import net.blantz.gitagent.util.ProcessRunner;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Proves the build sandbox from inside the running service, once at startup: with {@code
 * git-agent.sandbox.enabled} on, it boots one throwaway VM and runs the toolchains' version
 * commands there. The sandbox fails closed, so a service that can't start VMs (git-agent runs as a
 * launchd daemon) would otherwise fail every build with no sign of why until the first tool run.
 * The result is logged and shown as {@code sandbox} in {@code /api/status}.
 */
@Component
public class SandboxSelfCheck {

  private static final Logger log = LoggerFactory.getLogger(SandboxSelfCheck.class);

  /** What the check runs in the VM. */
  static final String COMMAND = "java -version 2>&1 | head -1 && node --version";

  private final GitAgentProperties props;
  private final TartSandbox sandbox;
  private volatile Map<String, Object> status;

  /**
   * Creates the check.
   *
   * @param props git-agent configuration ({@code git-agent.sandbox.*}, the workspace)
   * @param sandbox the sandbox to check
   */
  public SandboxSelfCheck(GitAgentProperties props, TartSandbox sandbox) {
    this.props = props;
    this.sandbox = sandbox;
    Map<String, Object> s = new LinkedHashMap<>();
    s.put("enabled", sandbox.enabled());
    s.put("check", sandbox.enabled() ? "pending" : "off");
    this.status = s;
  }

  /** Starts the check in the background once the service is up (a VM boot takes seconds). */
  @EventListener(ApplicationReadyEvent.class)
  public void onReady() {
    if (sandbox.enabled()) {
      Thread.ofVirtual().name("sandbox-self-check").start(this::check);
    }
  }

  /** Runs the check now and records its result. */
  void check() {
    Map<String, Object> s = new LinkedHashMap<>();
    s.put("enabled", true);
    s.put("checkedAt", Instant.now());
    long start = System.nanoTime();
    try {
      File dir = new File(props.getWorkspace(), "sandbox-check");
      Files.createDirectories(dir.toPath());
      ProcessRunner.Result r = sandbox.run(dir, COMMAND, Map.of(), Duration.ofMinutes(2));
      String out = (r.stdoutText() + r.stderr()).strip();
      s.put("check", r.succeeded() ? "ok" : "failed");
      s.put("output", out.length() > 500 ? out.substring(0, 500) : out);
    } catch (IOException e) {
      s.put("check", "failed");
      s.put("output", e.getMessage());
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      s.put("check", "failed");
      s.put("output", "interrupted");
    }
    s.put("seconds", (System.nanoTime() - start) / 1_000_000_000.0);
    if ("ok".equals(s.get("check"))) {
      log.info("Sandbox self-check passed in {} s: {}", s.get("seconds"), s.get("output"));
    } else {
      log.error(
          "Sandbox self-check FAILED: every build will fail until the sandbox works or"
              + " git-agent.sandbox.enabled=false. {}",
          s.get("output"));
    }
    status = s;
  }

  /**
   * The last check's result: {@code enabled}, {@code check} (off, pending, ok or failed), and after
   * a check its time, output and duration.
   *
   * @return the result
   */
  public Map<String, Object> status() {
    return status;
  }
}

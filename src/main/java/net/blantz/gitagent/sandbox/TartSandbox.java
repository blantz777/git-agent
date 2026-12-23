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
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.blantz.gitagent.config.GitAgentProperties;
import net.blantz.gitagent.config.SandboxSettings;
import net.blantz.gitagent.util.ProcessRunner;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Runs a model-written build in a throwaway Linux VM (git-agent#12): {@code tart clone} of the base
 * image, {@code tart run} with only the build's folder shared (and the sibling builds it includes,
 * read-only) and Softnet networking (no private networks: not the LAN, not the host), {@code tart
 * exec} of the command as the guest's build user, then {@code tart stop} and {@code tart delete}.
 * The VM has no home directory of the service's user, no SSH keys, no Forgejo token and no {@code
 * ~/.gradle/gradle.properties}.
 *
 * <p>Inside the VM the shared folders are under {@value #MOUNT}: the build's root as {@code work},
 * each included sibling under its own name (so {@code ../build-logic} still resolves). Paths in the
 * output are mapped back to the host's, so the repairs read the same paths as before.
 */
@Component
public class TartSandbox {

  private static final Logger log = LoggerFactory.getLogger(TartSandbox.class);

  /** Where Tart's Linux guests mount the shared folders (virtiofs automount tag). */
  static final String MOUNT = "/mnt/shared";

  /** The build root's name under {@value #MOUNT}. */
  static final String WORK = "work";

  /** The name of the shared folder holding a {@code gradle.properties} for the build. */
  static final String GRADLE_PROPS = "gradle-props";

  /** Sourced first in the VM: JAVA_HOME, PATH (Node, JDKs), the Gradle and npm caches. */
  static final String PROFILE = "/etc/profile.d/git-agent-sandbox.sh";

  private static final Pattern ALLOW_ENTRY =
      Pattern.compile("(\\d{1,3}(?:\\.\\d{1,3}){3}/\\d{1,2})(?::(\\d{1,5}))?");

  private static final Pattern ENV_NAME = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");

  private final GitAgentProperties props;

  /**
   * Creates the sandbox.
   *
   * @param props git-agent configuration ({@code git-agent.sandbox.*})
   */
  public TartSandbox(GitAgentProperties props) {
    this.props = props;
  }

  /**
   * Returns whether the sandbox is switched on ({@code git-agent.sandbox.enabled}).
   *
   * @return whether it is
   */
  public boolean enabled() {
    return props.getSandbox().isEnabled();
  }

  /**
   * Returns whether Tart can be run ({@code tart --version} succeeds).
   *
   * @return whether it can
   */
  public boolean tartAvailable() {
    try {
      return tart(List.of("--version"), Duration.ofSeconds(30)).succeeded();
    } catch (IOException e) {
      return false;
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return false;
    }
  }

  /**
   * Runs {@code command} through {@code sh -c} in a fresh VM, in {@code dir}'s place in the shared
   * folder. Fails closed: a VM that can't be cloned or booted is a failed run, never a run on the
   * host.
   *
   * @param dir the build folder on the host
   * @param command the shell command
   * @param env environment variables for the build ({@code PATH} is the VM's own and is dropped)
   * @param timeout maximum run time of the command
   * @return the result, with the VM's paths in its output mapped to the host's
   * @throws InterruptedException if the calling thread is interrupted
   */
  public ProcessRunner.Result run(
      File dir, String command, Map<String, String> env, Duration timeout)
      throws InterruptedException {
    SandboxSettings cfg = props.getSandbox();
    File abs = dir.getAbsoluteFile();
    File root = mountRoot(abs);
    String refusal = refusal(root);
    if (refusal != null) {
      return failed(refusal);
    }
    Map<String, File> mounts = mounts(root);
    String vm =
        cfg.getVmPrefix() + HexFormat.of().toHexDigits(ThreadLocalRandom.current().nextInt());
    long start = System.nanoTime();
    Process running = null;
    Path runLog = null;
    try {
      ProcessRunner.Result clone =
          tart(List.of("clone", cfg.getBaseImage(), vm), cfg.getCloneTimeout());
      if (!clone.succeeded()) {
        return failed(
            "Sandbox: could not clone " + cfg.getBaseImage() + ": " + text(clone).strip());
      }
      long cloned = System.nanoTime();
      if (cfg.getCpus() > 0 || cfg.getMemoryMb() > 0) {
        List<String> set = new ArrayList<>(List.of("set", vm));
        if (cfg.getCpus() > 0) {
          set.addAll(List.of("--cpu", String.valueOf(cfg.getCpus())));
        }
        if (cfg.getMemoryMb() > 0) {
          set.addAll(List.of("--memory", String.valueOf(cfg.getMemoryMb())));
        }
        tart(set, cfg.getCloneTimeout());
      }
      runLog = Files.createTempFile("git-agent-tart-run", ".log");
      ProcessBuilder runner =
          new ProcessBuilder(runCommand(vm, mounts))
              .redirectErrorStream(true)
              .redirectOutput(runLog.toFile())
              .redirectInput(ProcessBuilder.Redirect.from(new File("/dev/null")));
      runner.environment().putAll(tartEnv());
      running = runner.start();
      String bootError = awaitBoot(vm, running, runLog, cfg.getBootTimeout());
      if (bootError != null) {
        return failed(bootError);
      }
      List<String> open = firewallAllowCommand(vm);
      if (!open.isEmpty()) {
        ProcessRunner.Result fw = tart(open, Duration.ofSeconds(30));
        if (!fw.succeeded()) {
          return failed("Sandbox: could not open allow-cidrs in the guest firewall: " + text(fw));
        }
      }
      List<String> copies = readOnlyCopiesCommand(vm, mounts);
      if (!copies.isEmpty()) {
        ProcessRunner.Result cp = tart(copies, cfg.getBootTimeout());
        if (!cp.succeeded()) {
          return failed("Sandbox: could not copy the read-only builds in the guest: " + text(cp));
        }
      }
      long booted = System.nanoTime();
      String cwd = guestPath(root, abs);
      ProcessRunner.Result r = tart(execCommand(vm, script(cwd, command, env)), timeout);
      long built = System.nanoTime();
      log.info(
          "TartSandbox: {} clone {} ms, boot {} ms, build {} ms, exit {}",
          vm,
          (cloned - start) / 1_000_000,
          (booted - cloned) / 1_000_000,
          (built - booted) / 1_000_000,
          r.exitCode());
      return new ProcessRunner.Result(
          r.exitCode(),
          toHost(r.stdoutText(), mounts).getBytes(StandardCharsets.UTF_8),
          toHost(r.stderr(), mounts),
          r.timedOut());
    } catch (IOException e) {
      return failed("Sandbox: " + e.getMessage());
    } finally {
      cleanUp(vm, running, runLog);
    }
  }

  /** The {@code tart run} command: no window, Softnet, the shared folders. */
  List<String> runCommand(String vm, Map<String, File> mounts) {
    SandboxSettings cfg = props.getSandbox();
    List<String> cmd = new ArrayList<>(List.of(cfg.getTart(), "run", vm, "--no-graphics"));
    cmd.add("--net-softnet");
    List<String> cidrs = allowEntries().stream().map(e -> e[0]).distinct().toList();
    if (!cidrs.isEmpty()) {
      cmd.add("--net-softnet-allow=" + String.join(",", cidrs));
    }
    mounts.forEach(
        (name, path) ->
            cmd.add("--dir=" + name + ":" + path.getPath() + (WORK.equals(name) ? "" : ":ro")));
    return cmd;
  }

  /**
   * The {@code tart exec} command (as root) that opens {@code allow-cidrs} in the guest's firewall,
   * or none. The image's firewall (deploy/sandbox/provision.sh) rejects every private range for the
   * build user, Softnet's gateway (the host) included, so a range Softnet is told to allow must be
   * opened there too. An entry {@code cidr:port} opens only that TCP port in the guest (Softnet
   * filters by address only): {@code 10.0.0.254/32:3000} lets a build reach Forgejo's Maven
   * registry on the NAS but not its other services.
   */
  List<String> firewallAllowCommand(String vm) {
    StringBuilder script = new StringBuilder();
    for (String[] e : allowEntries()) {
      script.append("iptables -I GIT_AGENT_SANDBOX -d ").append(e[0]);
      if (e[1] != null) {
        script.append(" -p tcp --dport ").append(e[1]);
      }
      script.append(" -j ACCEPT; ");
    }
    if (script.isEmpty()) {
      return List.of();
    }
    script.append("true");
    return List.of("exec", vm, "sudo", "-n", "sh", "-c", script.toString());
  }

  /**
   * The {@code tart exec} command (as root) that gives the build a writable copy of each sibling
   * build shared read-only ({@code ../build-logic}), or none. Gradle writes into an included
   * build's folder ({@code .gradle/}, {@code build/}) and stops without a word when it can't
   * (2026-11-22: every ai repo's build check in the sandbox ended after 3 s). The copy, owned by
   * the build user, is bind-mounted over the shared path, so the host's folder stays read-only and
   * untouched.
   */
  List<String> readOnlyCopiesCommand(String vm, Map<String, File> mounts) {
    StringBuilder script = new StringBuilder("set -e; ");
    boolean any = false;
    for (String name : mounts.keySet()) {
      if (WORK.equals(name) || GRADLE_PROPS.equals(name)) {
        continue;
      }
      String shared = MOUNT + "/" + name;
      String copy = "/var/lib/git-agent-builds/" + name;
      script
          .append("mkdir -p /var/lib/git-agent-builds; rm -rf ")
          .append(quote(copy))
          .append("; cp -a ")
          .append(quote(shared))
          .append(' ')
          .append(quote(copy))
          .append("; chown -R ")
          .append(
              props.getSandbox().getUser() == null || props.getSandbox().getUser().isBlank()
                  ? "root"
                  : props.getSandbox().getUser().strip())
          .append(' ')
          .append(quote(copy))
          .append("; mount --bind ")
          .append(quote(copy))
          .append(' ')
          .append(quote(shared))
          .append("; ");
      any = true;
    }
    if (!any) {
      return List.of();
    }
    return List.of("exec", vm, "sudo", "-n", "sh", "-c", script.append("true").toString());
  }

  /**
   * The valid {@code allow-cidrs} entries as {cidr, port or null}: IPv4 CIDRs, each optionally
   * followed by {@code :port}; anything else is left out.
   */
  List<String[]> allowEntries() {
    String allow = props.getSandbox().getAllowCidrs();
    List<String[]> entries = new ArrayList<>();
    for (String entry : (allow == null ? "" : allow).split(",")) {
      Matcher m = ALLOW_ENTRY.matcher(entry.strip());
      if (m.matches()) {
        entries.add(new String[] {m.group(1), m.group(2)});
      }
    }
    return entries;
  }

  /** The {@code tart exec} command running {@code script} as the build user. */
  List<String> execCommand(String vm, String script) {
    String user = props.getSandbox().getUser();
    List<String> cmd = new ArrayList<>(List.of("exec", vm));
    if (user != null && !user.isBlank()) {
      cmd.addAll(List.of("sudo", "-n", "-H", "-u", user.strip()));
    }
    cmd.addAll(List.of("sh", "-c", script));
    return cmd;
  }

  /**
   * The script the VM runs: its profile, a {@code gradle.properties} shared for the build, the
   * folder, the environment, the command.
   */
  static String script(String cwd, String command, Map<String, String> env) {
    StringBuilder s = new StringBuilder();
    s.append(". ").append(PROFILE).append(" 2>/dev/null; ");
    s.append("if [ -f ")
        .append(MOUNT)
        .append('/')
        .append(GRADLE_PROPS)
        .append(
            "/gradle.properties ]; then mkdir -p \"${GRADLE_USER_HOME:-$HOME/.gradle}\" && cat ")
        .append(MOUNT)
        .append('/')
        .append(GRADLE_PROPS)
        .append("/gradle.properties >> \"${GRADLE_USER_HOME:-$HOME/.gradle}/gradle.properties\";")
        .append(" fi; ");
    s.append("cd ").append(quote(cwd)).append(" || exit 97; ");
    env.forEach(
        (k, v) -> {
          if (!"PATH".equals(k) && ENV_NAME.matcher(k).matches()) {
            s.append("export ").append(k).append('=').append(quote(v)).append("; ");
          }
        });
    s.append(command);
    return s.toString();
  }

  /** {@code value} in single quotes for {@code sh}. */
  static String quote(String value) {
    return "'" + value.replace("'", "'\\''") + "'";
  }

  /**
   * The folder shared as {@code work}: the nearest of {@code dir} and its two parents that is a git
   * repo, else the highest that is an npm workspace root (create_app's workspace apps install at
   * {@code ../..}), else {@code dir}.
   */
  static File mountRoot(File dir) {
    if (new File(dir, ".git").exists()) {
      return dir;
    }
    File best = dir;
    File cur = dir.getParentFile();
    for (int i = 0; i < 2 && cur != null; i++, cur = cur.getParentFile()) {
      if (new File(cur, ".git").exists()) {
        return cur;
      }
      if (npmWorkspaceRoot(cur)) {
        best = cur;
      }
    }
    return best;
  }

  private static boolean npmWorkspaceRoot(File dir) {
    File pkg = new File(dir, "package.json");
    try {
      // No file, or a folder of that name: unreadable, so not a workspace root.
      return Files.readString(pkg.toPath()).contains("\"workspaces\"");
    } catch (IOException e) {
      return false;
    }
  }

  /** Why {@code root} must not be shared, or {@code null}: never a home folder or above one. */
  static @Nullable String refusal(File root) {
    Path r = root.toPath().normalize();
    Path home = Path.of(System.getProperty("user.home")).normalize();
    if (r.getNameCount() < 2 || home.startsWith(r)) {
      return "Sandbox: refusing to share " + root + " with the VM (a home folder or above)";
    }
    return null;
  }

  /** The folders shared: the root as {@code work}, included siblings, the Gradle settings. */
  Map<String, File> mounts(File root) {
    Map<String, File> mounts = new LinkedHashMap<>();
    mounts.put(WORK, root);
    File parent = root.getParentFile();
    for (String name : includedSiblings(root)) {
      File sibling = new File(parent, name);
      if (sibling.exists() && !WORK.equals(name) && !GRADLE_PROPS.equals(name)) {
        try {
          mounts.put(name, sibling.getCanonicalFile());
        } catch (IOException e) {
          log.warn("TartSandbox: can't resolve {}: {}", sibling, e.getMessage());
        }
      }
    }
    String gradleProps = props.getSandbox().getGradlePropertiesDir();
    if (gradleProps != null && !gradleProps.isBlank()) {
      File dir = new File(gradleProps.strip());
      if (new File(dir, "gradle.properties").isFile()) {
        mounts.put(GRADLE_PROPS, dir);
      } else {
        // A missing folder would stop every VM from booting; without it only the builds that
        // need the registry fail.
        log.warn("TartSandbox: no gradle.properties in {}; the VM gets none", dir);
      }
    }
    return mounts;
  }

  private static final Pattern INCLUDE_SIBLING =
      Pattern.compile("includeBuild\\s*\\(?\\s*['\"]\\.\\./([A-Za-z0-9._-]+)['\"]");

  /** The {@code ../name} builds a root's settings file includes. */
  static List<String> includedSiblings(File root) {
    List<String> names = new ArrayList<>();
    for (String file : List.of("settings.gradle", "settings.gradle.kts")) {
      File settings = new File(root, file);
      if (!settings.isFile()) {
        continue;
      }
      try {
        var m = INCLUDE_SIBLING.matcher(Files.readString(settings.toPath()));
        while (m.find()) {
          if (!names.contains(m.group(1))) {
            names.add(m.group(1));
          }
        }
      } catch (IOException e) {
        log.warn("TartSandbox: can't read {}: {}", settings, e.getMessage());
      }
    }
    return names;
  }

  /** {@code dir}'s path in the VM. */
  static String guestPath(File root, File dir) {
    String rel = root.toPath().relativize(dir.toPath()).toString().replace('\\', '/');
    return MOUNT + "/" + WORK + (rel.isEmpty() ? "" : "/" + rel);
  }

  /** The VM's shared-folder paths in {@code text} as the host's, longest name first. */
  static String toHost(String text, Map<String, File> mounts) {
    String out = text;
    List<Map.Entry<String, File>> byName = new ArrayList<>(mounts.entrySet());
    byName.sort(
        Comparator.comparingInt((Map.Entry<String, File> m) -> m.getKey().length()).reversed());
    for (Map.Entry<String, File> mount : byName) {
      out = out.replace(MOUNT + "/" + mount.getKey(), mount.getValue().getPath());
    }
    return out;
  }

  // Polls tart exec until the guest agent answers, the VM's process ends, or time runs out.
  private @Nullable String awaitBoot(String vm, Process running, Path runLog, Duration timeout)
      throws IOException, InterruptedException {
    long deadline = System.nanoTime() + timeout.toNanos();
    while (System.nanoTime() < deadline) {
      if (!running.isAlive()) {
        return "Sandbox: the VM stopped while booting: " + tail(runLog);
      }
      if (tart(List.of("exec", vm, "true"), Duration.ofSeconds(20)).succeeded()) {
        return null;
      }
      TimeUnit.MILLISECONDS.sleep(500);
    }
    return "Sandbox: the VM didn't answer within " + timeout + ": " + tail(runLog);
  }

  private void cleanUp(String vm, @Nullable Process running, @Nullable Path runLog) {
    Duration t = props.getSandbox().getStopTimeout();
    try {
      if (running != null && running.isAlive()) {
        tart(List.of("stop", vm, "--timeout", "5"), t);
        if (!running.waitFor(t.toMillis(), TimeUnit.MILLISECONDS)) {
          running.destroyForcibly();
          running.waitFor(10, TimeUnit.SECONDS);
        }
      }
      ProcessRunner.Result deleted = tart(List.of("delete", vm), t);
      if (!deleted.succeeded()) {
        log.warn("TartSandbox: could not delete {}: {}", vm, text(deleted).strip());
      }
    } catch (IOException e) {
      log.warn("TartSandbox: could not clean up {}: {}", vm, e.getMessage());
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      log.warn("TartSandbox: interrupted cleaning up {}", vm);
    } finally {
      deleteQuietly(runLog);
    }
  }

  private ProcessRunner.Result tart(List<String> args, Duration timeout)
      throws IOException, InterruptedException {
    List<String> cmd = new ArrayList<>();
    cmd.add(props.getSandbox().getTart());
    cmd.addAll(args);
    return ProcessRunner.run(
        cmd, new File(System.getProperty("java.io.tmpdir")), tartEnv(), timeout);
  }

  /**
   * The environment Tart runs with: {@code PATH} led by the Tart binary's own folder. {@code tart
   * run --net-softnet} looks up {@code softnet} on the PATH, and the launchd daemon's PATH has no
   * Homebrew folder (2026-11-22: "softnet not found in PATH" on the first start with the sandbox
   * on); Homebrew installs both into the same {@code bin}.
   *
   * @return the variables to set
   */
  Map<String, String> tartEnv() {
    File bin = new File(props.getSandbox().getTart()).getAbsoluteFile().getParentFile();
    String path = System.getenv().getOrDefault("PATH", "/usr/bin:/bin:/usr/sbin:/sbin");
    return Map.of("PATH", bin == null ? path : bin.getPath() + File.pathSeparator + path);
  }

  private static String text(ProcessRunner.Result r) {
    return r.stdoutText() + r.stderr();
  }

  private static String tail(Path runLog) throws IOException {
    List<String> lines = Files.readAllLines(runLog);
    return String.join("\n", lines.subList(Math.max(0, lines.size() - 20), lines.size()));
  }

  private static void deleteQuietly(@Nullable Path file) {
    if (file == null) {
      return;
    }
    try {
      Files.deleteIfExists(file);
    } catch (IOException e) {
      log.debug("TartSandbox: can't delete {}: {}", file, e.getMessage());
    }
  }

  private static ProcessRunner.Result failed(String message) {
    log.warn(message);
    return new ProcessRunner.Result(-1, new byte[0], message, false);
  }
}

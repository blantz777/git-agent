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

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.blantz.gitagent.config.GitAgentProperties;
import net.blantz.gitagent.config.SandboxSettings;
import net.blantz.gitagent.util.ProcessRunner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TartSandboxTest {

  @TempDir Path tmp;

  private FakeTart tart;
  private GitAgentProperties props;
  private TartSandbox sandbox;
  private File repo;

  @BeforeEach
  void setUp() throws Exception {
    tart = FakeTart.in(Files.createDirectories(tmp.resolve("fake")));
    props = new GitAgentProperties();
    SandboxSettings s = props.getSandbox();
    s.setEnabled(true);
    s.setTart(tart.command.toString());
    s.setBootTimeout(Duration.ofSeconds(20));
    s.setStopTimeout(Duration.ofSeconds(10));
    sandbox = new TartSandbox(props);
    repo = Files.createDirectories(tmp.resolve("work/repo/tool/run1")).toFile();
    Files.createDirectories(repo.toPath().resolve(".git"));
  }

  private String vm() throws Exception {
    return tart.calls().get(0).split(" ")[2];
  }

  @Test
  void defaults() {
    SandboxSettings s = new SandboxSettings();
    assertThat(s.isEnabled()).isFalse();
    assertThat(s.getTart()).isEqualTo("tart");
    assertThat(s.getBaseImage()).isEqualTo("git-agent-sandbox");
    assertThat(s.getVmPrefix()).isEqualTo("git-agent-");
    assertThat(s.getUser()).isEqualTo("build");
    assertThat(s.getCpus()).isEqualTo(4);
    assertThat(s.getMemoryMb()).isEqualTo(8192);
    assertThat(s.getAllowCidrs()).isEmpty();
    assertThat(s.getGradlePropertiesDir()).isEmpty();
    assertThat(s.getCloneTimeout()).isEqualTo(Duration.ofMinutes(2));
    assertThat(s.getBootTimeout()).isEqualTo(Duration.ofMinutes(3));
    assertThat(s.getStopTimeout()).isEqualTo(Duration.ofSeconds(30));
    s.setBaseImage("b");
    s.setVmPrefix("p-");
    s.setCloneTimeout(Duration.ofSeconds(1));
    assertThat(s.getBaseImage()).isEqualTo("b");
    assertThat(s.getVmPrefix()).isEqualTo("p-");
    assertThat(s.getCloneTimeout()).isEqualTo(Duration.ofSeconds(1));
  }

  @Test
  void enabledAndTartAvailable() throws Exception {
    assertThat(sandbox.enabled()).isTrue();
    assertThat(sandbox.tartAvailable()).isTrue();
    tart.mark("noversion", "");
    assertThat(sandbox.tartAvailable()).isFalse();
    props.getSandbox().setTart(tmp.resolve("missing-tart").toString());
    assertThat(sandbox.tartAvailable()).isFalse();
    props.getSandbox().setEnabled(false);
    assertThat(sandbox.enabled()).isFalse();
  }

  @Test
  void runsTheBuildInAFreshVmAndDeletesIt() throws Exception {
    Map<String, String> env = new LinkedHashMap<>();
    env.put("NO_COLOR", "1");
    env.put("PATH", "/host/bin");
    ProcessRunner.Result r = sandbox.run(repo, "./gradlew build", env, Duration.ofMinutes(1));

    assertThat(r.exitCode()).isZero();
    assertThat(r.timedOut()).isFalse();
    assertThat(r.stdoutText()).contains(repo.getPath() + "/src/A.java:3: error");
    List<String> calls = tart.calls();
    assertThat(calls.get(0)).matches("clone git-agent-sandbox git-agent-[0-9a-f]{8}");
    String vm = vm();
    assertThat(calls.get(1)).isEqualTo("set " + vm + " --cpu 4 --memory 8192");
    assertThat(calls)
        .contains(
            "run " + vm + " --no-graphics --net-softnet --dir=work:" + repo.getPath(),
            "exec " + vm + " true",
            "stop " + vm + " --timeout 5");
    assertThat(calls.get(calls.size() - 1)).isEqualTo("delete " + vm);
    String exec =
        calls.stream().filter(c -> c.startsWith("exec " + vm + " sudo")).findFirst().orElseThrow();
    assertThat(exec)
        .startsWith("exec " + vm + " sudo -n -H -u build sh -c . " + TartSandbox.PROFILE)
        .contains("cd '/mnt/shared/work' || exit 97; export NO_COLOR='1'; ./gradlew build")
        .doesNotContain("/host/bin");
  }

  @Test
  void exitCodeAndSiblingsAndOptions() throws Exception {
    tart.mark("exitcode", "3");
    Files.writeString(
        repo.toPath().resolve("settings.gradle"),
        "pluginManagement { includeBuild '../build-logic' }\nincludeBuild('../absent')\n"
            + "includeBuild '../build-logic'\n");
    Path logic = Files.createDirectories(tmp.resolve("logic-clone"));
    Files.createSymbolicLink(repo.toPath().resolveSibling("build-logic"), logic);
    Path gradleProps = Files.createDirectories(tmp.resolve("gp"));
    Files.writeString(gradleProps.resolve("gradle.properties"), "forgejoMavenUser=x\n");
    SandboxSettings s = props.getSandbox();
    s.setAllowCidrs(" 10.0.0.254/32 ");
    s.setGradlePropertiesDir(gradleProps.toString());
    s.setUser(" ");
    s.setCpus(0);
    s.setMemoryMb(0);
    File sub = Files.createDirectories(repo.toPath().resolve("apps/web")).toFile();

    ProcessRunner.Result r = sandbox.run(sub, "npm test", Map.of(), Duration.ofMinutes(1));

    assertThat(r.exitCode()).isEqualTo(3);
    assertThat(r.stderr()).contains(logic.toFile().getCanonicalPath() + "/x.gradle: warning");
    String vm = vm();
    List<String> calls = tart.calls();
    assertThat(calls).noneMatch(c -> c.startsWith("set "));
    assertThat(calls)
        .contains(
            "run "
                + vm
                + " --no-graphics --net-softnet --net-softnet-allow=10.0.0.254/32 --dir=work:"
                + repo.getPath()
                + " --dir=build-logic:"
                + logic.toFile().getCanonicalPath()
                + ":ro --dir=gradle-props:"
                + gradleProps
                + ":ro");
    assertThat(calls)
        .anyMatch(
            c ->
                c.startsWith("exec " + vm + " sh -c ")
                    && c.contains("cd '/mnt/shared/work/apps/web'"));
    assertThat(calls)
        .contains(
            "exec "
                + vm
                + " sudo -n sh -c iptables -I GIT_AGENT_SANDBOX -d 10.0.0.254/32 -j ACCEPT; true");
    assertThat(calls)
        .anyMatch(
            c ->
                c.startsWith("exec " + vm + " sudo -n sh -c set -e; ")
                    && c.contains(
                        "cp -a '/mnt/shared/build-logic' '/var/lib/git-agent-builds/build-logic'")
                    && c.contains("chown -R root ")
                    && c.contains(
                        "mount --bind '/var/lib/git-agent-builds/build-logic'"
                            + " '/mnt/shared/build-logic'")
                    && !c.contains("gradle-props'"));
  }

  @Test
  void readOnlyCopiesForTheBuildUserAndNoneWithoutSiblings() throws Exception {
    Map<String, File> mounts = new java.util.LinkedHashMap<>();
    mounts.put("work", repo);
    assertThat(sandbox.readOnlyCopiesCommand("vm", mounts)).isEmpty();
    mounts.put("gradle-props", repo);
    assertThat(sandbox.readOnlyCopiesCommand("vm", mounts)).isEmpty();
    mounts.put("build-logic", repo);
    props.getSandbox().setUser("build");
    assertThat(sandbox.readOnlyCopiesCommand("vm", mounts).get(6))
        .contains("chown -R build '/var/lib/git-agent-builds/build-logic'");
    props.getSandbox().setUser(null);
    assertThat(sandbox.readOnlyCopiesCommand("vm", mounts).get(6)).contains("chown -R root ");
  }

  @Test
  void aFailedCopyFailsTheBuild() throws Exception {
    tart.mark("failcopy", "");
    Files.writeString(repo.toPath().resolve("settings.gradle"), "includeBuild '../build-logic'\n");
    Files.createDirectories(repo.toPath().resolveSibling("build-logic"));
    ProcessRunner.Result r = sandbox.run(repo, "x", Map.of(), Duration.ofMinutes(1));
    assertThat(r.exitCode()).isEqualTo(-1);
    assertThat(r.stderr()).contains("could not copy the read-only builds in the guest");
    assertThat(tart.calls()).noneMatch(c -> c.contains(" -u build "));
  }

  @Test
  void allowCidrsTheGuestFirewallRefusesFailTheBuild() throws Exception {
    tart.mark("failfirewall", "");
    props.getSandbox().setAllowCidrs("10.0.0.254/32");
    ProcessRunner.Result r = sandbox.run(repo, "x", Map.of(), Duration.ofMinutes(1));
    assertThat(r.exitCode()).isEqualTo(-1);
    assertThat(r.stderr()).contains("could not open allow-cidrs in the guest firewall");
    assertThat(tart.calls()).noneMatch(c -> c.contains(" -u build "));
  }

  @Test
  void tartRunsWithItsOwnFolderFirstOnThePath() {
    props.getSandbox().setTart("/opt/brew/bin/tart");
    assertThat(sandbox.tartEnv().get("PATH")).startsWith("/opt/brew/bin" + File.pathSeparator);
    props.getSandbox().setTart("/");
    assertThat(sandbox.tartEnv().get("PATH")).doesNotStartWith(File.pathSeparator);
  }

  @Test
  void firewallAllowCommand() {
    SandboxSettings s = props.getSandbox();
    s.setAllowCidrs(null);
    assertThat(sandbox.firewallAllowCommand("vm")).isEmpty();
    s.setAllowCidrs("fd00::/8, nonsense; rm -rf /");
    assertThat(sandbox.firewallAllowCommand("vm")).isEmpty();
    s.setAllowCidrs("10.0.0.254/32, 192.168.1.0/24");
    assertThat(sandbox.firewallAllowCommand("vm"))
        .containsExactly(
            "exec",
            "vm",
            "sudo",
            "-n",
            "sh",
            "-c",
            "iptables -I GIT_AGENT_SANDBOX -d 10.0.0.254/32 -j ACCEPT; "
                + "iptables -I GIT_AGENT_SANDBOX -d 192.168.1.0/24 -j ACCEPT; true");
  }

  @Test
  void allowEntryWithAPortOpensOnlyThatPortInTheGuest() {
    props.getSandbox().setAllowCidrs("10.0.0.254/32:3000, 10.0.0.254/32:22, bad:1");
    assertThat(sandbox.firewallAllowCommand("vm").get(6))
        .isEqualTo(
            "iptables -I GIT_AGENT_SANDBOX -d 10.0.0.254/32 -p tcp --dport 3000 -j ACCEPT; "
                + "iptables -I GIT_AGENT_SANDBOX -d 10.0.0.254/32 -p tcp --dport 22 -j ACCEPT;"
                + " true");
    assertThat(sandbox.runCommand("vm", Map.of())).contains("--net-softnet-allow=10.0.0.254/32");
  }

  @Test
  void aGradlePropertiesFolderWithoutTheFileIsNotShared() throws Exception {
    Path empty = Files.createDirectories(tmp.resolve("empty-gp"));
    props.getSandbox().setGradlePropertiesDir(empty.toString());
    assertThat(sandbox.mounts(repo)).doesNotContainKey(TartSandbox.GRADLE_PROPS);
  }

  @Test
  void cloneFailureFailsWithoutRunning() throws Exception {
    tart.mark("failclone", "");
    ProcessRunner.Result r = sandbox.run(repo, "x", Map.of(), Duration.ofMinutes(1));
    assertThat(r.exitCode()).isEqualTo(-1);
    assertThat(r.stderr()).contains("could not clone git-agent-sandbox: no such VM");
    assertThat(tart.calls()).noneMatch(c -> c.startsWith("run ") || c.startsWith("exec "));
    assertThat(tart.calls().get(tart.calls().size() - 1)).startsWith("delete ");
  }

  @Test
  void vmThatStopsWhileBootingFails() throws Exception {
    tart.mark("failrun", "");
    tart.mark("noboot", "");
    tart.mark("faildelete", "");
    ProcessRunner.Result r = sandbox.run(repo, "x", Map.of(), Duration.ofMinutes(1));
    assertThat(r.exitCode()).isEqualTo(-1);
    assertThat(r.stderr()).contains("the VM stopped while booting: boom");
  }

  @Test
  void vmThatNeverAnswersFails() throws Exception {
    tart.mark("noboot", "");
    props.getSandbox().setBootTimeout(Duration.ofSeconds(1));
    ProcessRunner.Result r = sandbox.run(repo, "x", Map.of(), Duration.ofMinutes(1));
    assertThat(r.stderr()).contains("didn't answer within PT1S");
    assertThat(tart.calls()).anyMatch(c -> c.startsWith("stop "));
  }

  @Test
  void buildTimeout() throws Exception {
    tart.mark("slow", "");
    ProcessRunner.Result r = sandbox.run(repo, "x", Map.of(), Duration.ofMillis(300));
    assertThat(r.timedOut()).isTrue();
    assertThat(tart.calls().get(tart.calls().size() - 1)).startsWith("delete ");
  }

  @Test
  void refusesAHomeFolder() throws Exception {
    File home = new File(System.getProperty("user.home"));
    assertThat(TartSandbox.refusal(home)).contains("refusing to share");
    assertThat(TartSandbox.refusal(new File("/"))).contains("refusing");
    assertThat(TartSandbox.refusal(repo)).isNull();
    ProcessRunner.Result r = sandbox.run(home, "x", Map.of(), Duration.ofMinutes(1));
    assertThat(r.exitCode()).isEqualTo(-1);
    assertThat(tart.calls()).isEmpty();
  }

  @Test
  void mountRoot() throws Exception {
    assertThat(TartSandbox.mountRoot(repo)).isEqualTo(repo);
    File inRepo = Files.createDirectories(repo.toPath().resolve("a")).toFile();
    assertThat(TartSandbox.mountRoot(inRepo)).isEqualTo(repo);
    Path ws = Files.createDirectories(tmp.resolve("new/shop-app"));
    Files.writeString(ws.resolve("package.json"), "{\"workspaces\": [\"apps/*\"]}");
    File web = Files.createDirectories(ws.resolve("apps/web")).toFile();
    assertThat(TartSandbox.mountRoot(web)).isEqualTo(ws.toFile());
    Path plain = Files.createDirectories(tmp.resolve("new/plain/x"));
    Files.writeString(plain.getParent().resolve("package.json"), "{}");
    assertThat(TartSandbox.mountRoot(plain.toFile())).isEqualTo(plain.toFile());
    Path unreadable = Files.createDirectories(tmp.resolve("new/odd/y"));
    Path pkg = unreadable.getParent().resolve("package.json");
    Files.writeString(pkg, "{\"workspaces\": []}");
    assertThat(pkg.toFile().setReadable(false)).isTrue();
    assertThat(TartSandbox.mountRoot(unreadable.toFile())).isEqualTo(unreadable.toFile());
    assertThat(pkg.toFile().setReadable(true)).isTrue();
    assertThat(TartSandbox.mountRoot(new File("/"))).isEqualTo(new File("/"));
  }

  @Test
  void setOnlyWhatIsConfigured() throws Exception {
    props.getSandbox().setMemoryMb(0);
    props.getSandbox().setCpus(2);
    sandbox.run(repo, "true", Map.of(), Duration.ofMinutes(1));
    assertThat(tart.calls().get(1)).isEqualTo("set " + vm() + " --cpu 2");
    Files.delete(tart.dir.resolve("calls.log"));
    props.getSandbox().setCpus(0);
    props.getSandbox().setMemoryMb(1024);
    sandbox.run(repo, "true", Map.of(), Duration.ofMinutes(1));
    assertThat(tart.calls().get(1)).isEqualTo("set " + vm() + " --memory 1024");
  }

  @Test
  void mountRootLooksTwoParentsUp() throws Exception {
    // A repo three levels up is out of reach; two levels up is found.
    Path top = Files.createDirectories(tmp.resolve("deep/top"));
    Files.createDirectories(top.resolve(".git"));
    File three = Files.createDirectories(top.resolve("a/b/c")).toFile();
    assertThat(TartSandbox.mountRoot(three)).isEqualTo(three);
    File two = three.getParentFile();
    assertThat(TartSandbox.mountRoot(two)).isEqualTo(top.toFile());
    // The highest workspace root of the two parents wins.
    Path outer = Files.createDirectories(tmp.resolve("ws2/outer"));
    Files.writeString(outer.resolve("package.json"), "{\"workspaces\": [\"*\"]}");
    Files.createDirectories(outer.resolve("inner"));
    Files.writeString(outer.resolve("inner/package.json"), "{\"workspaces\": [\"*\"]}");
    File app = Files.createDirectories(outer.resolve("inner/app")).toFile();
    assertThat(TartSandbox.mountRoot(app)).isEqualTo(outer.toFile());
    // A workspace root three levels up is out of reach too.
    File far = Files.createDirectories(outer.resolve("inner/app/x/y")).toFile();
    assertThat(TartSandbox.mountRoot(far)).isEqualTo(far);
  }

  @Test
  void refusalNeedsTwoNamesBelowTheRoot() {
    assertThat(TartSandbox.refusal(new File("/tmp"))).contains("refusing");
    assertThat(TartSandbox.refusal(new File("/tmp/x"))).isNull();
  }

  @Test
  void execCommandStripsTheUser() {
    props.getSandbox().setUser(" build ");
    assertThat(sandbox.execCommand("vm", "s"))
        .containsExactly("exec", "vm", "sudo", "-n", "-H", "-u", "build", "sh", "-c", "s");
    props.getSandbox().setUser("");
    assertThat(sandbox.execCommand("vm", "s")).containsExactly("exec", "vm", "sh", "-c", "s");
  }

  @Test
  void scriptQuotesAndDropsUnsafeNames() {
    Map<String, String> env = new LinkedHashMap<>();
    env.put("A", "it's");
    env.put("PATH", "/x");
    env.put("bad-name", "1");
    String s = TartSandbox.script("/mnt/shared/work", "make", env);
    assertThat(s)
        .contains("export A='it'\\''s'; make")
        .doesNotContain("PATH=")
        .doesNotContain("bad-name")
        .contains("/mnt/shared/gradle-props/gradle.properties");
    assertThat(TartSandbox.guestPath(repo, repo)).isEqualTo("/mnt/shared/work");
  }

  @Test
  void toHostLongestNameFirst() {
    Map<String, File> mounts = new LinkedHashMap<>();
    mounts.put("work", new File("/h/repo"));
    mounts.put("workx", new File("/h/other"));
    assertThat(TartSandbox.toHost("/mnt/shared/workx/a /mnt/shared/work/b", mounts))
        .isEqualTo("/h/other/a /h/repo/b");
  }

  @Test
  void unreadableSettingsAndReservedSiblingNames() throws Exception {
    Files.createDirectories(repo.toPath().resolve("settings.gradle"));
    assertThat(TartSandbox.includedSiblings(repo)).isEmpty();
    Files.delete(repo.toPath().resolve("settings.gradle"));
    Files.writeString(
        repo.toPath().resolve("settings.gradle.kts"),
        "includeBuild(\"../work\")\nincludeBuild(\"../gradle-props\")\n");
    Files.createDirectories(repo.toPath().resolveSibling("work"));
    Files.createDirectories(repo.toPath().resolveSibling("gradle-props"));
    assertThat(sandbox.mounts(repo)).containsOnlyKeys("work");
  }
}

package com.lantz.gitagent.tools;

import static org.assertj.core.api.Assertions.assertThat;

import com.lantz.gitagent.config.GitAgentProperties;
import com.lantz.gitagent.sandbox.FakeTart;
import com.lantz.gitagent.sandbox.TartSandbox;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The build check through the sandbox (git-agent#12), with a fake {@code tart}. */
class BuildVerifierSandboxTest {

  @TempDir Path tmp;

  private FakeTart tart;
  private GitAgentProperties props;
  private BuildVerifier verifier;
  private File tree;

  @BeforeEach
  void setUp() throws Exception {
    tart = FakeTart.in(Files.createDirectories(tmp.resolve("fake")));
    props = new GitAgentProperties();
    props.getSandbox().setTart(tart.command.toString());
    props.getSandbox().setStopTimeout(Duration.ofSeconds(10));
    props.getVerify().setCommand("touch ran-on-host");
    verifier = new BuildVerifier(props, null, new TartSandbox(props));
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

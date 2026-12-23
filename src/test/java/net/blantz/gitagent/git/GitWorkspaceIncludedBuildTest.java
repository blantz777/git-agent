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
package net.blantz.gitagent.git;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import net.blantz.gitagent.GitFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** {@link GitWorkspace#includedBuild}: the shared clone of an included build. */
class GitWorkspaceIncludedBuildTest {

  @TempDir Path tmp;
  GitFixture fx;
  File logicServer;

  @BeforeEach
  void setUp() {
    fx = GitFixture.create(tmp.resolve("fx"));
    logicServer = tmp.resolve("build-logic.git").toFile();
    fx.git.run(tmp.toFile(), "init", "--bare", "--quiet", logicServer.getAbsolutePath());
    fx.git.run(logicServer, "symbolic-ref", "HEAD", "refs/heads/main");
    pushLogic("plugin v1\n");
    fx.props.getRepos().put("build-logic", logicServer.getAbsolutePath());
    fx.props.getVerify().setIncludedBranch("main");
  }

  private int pushes;

  private void pushLogic(String content) {
    File clone = tmp.resolve("logic-clone-" + pushes++).toFile();
    fx.git.run(
        tmp.toFile(), "clone", "--quiet", logicServer.getAbsolutePath(), clone.getAbsolutePath());
    if (!fx.git.test(clone, "rev-parse", "--verify", "--quiet", "HEAD")) {
      fx.git.run(clone, "checkout", "--quiet", "-b", "main");
    }
    GitFixture.write(clone, "PLUGIN.txt", content);
    fx.git.run(clone, "add", ".");
    fx.git.run(clone, "commit", "--quiet", "-m", content.strip());
    fx.git.run(clone, "push", "--quiet", "origin", "main");
  }

  @Test
  void includedBuild_reusedWhileFresh_resetToTheServerWhenStale() throws Exception {
    long[] now = {0};
    fx.workspace.useNanoClock(() -> now[0]);
    File dir = fx.workspace.includedBuild("build-logic", "main");
    assertThat(Files.readString(dir.toPath().resolve("PLUGIN.txt"))).isEqualTo("plugin v1\n");

    pushLogic("plugin v2\n");
    Files.writeString(dir.toPath().resolve("PLUGIN.txt"), "local edit\n");
    now[0] = 1;
    assertThat(fx.workspace.includedBuild("build-logic", "main")).isEqualTo(dir);
    assertThat(Files.readString(dir.toPath().resolve("PLUGIN.txt"))).isEqualTo("local edit\n");

    now[0] = Duration.ofMinutes(2).toNanos();
    fx.workspace.includedBuild("build-logic", "main");
    assertThat(Files.readString(dir.toPath().resolve("PLUGIN.txt"))).isEqualTo("plugin v2\n");

    assertThatThrownBy(() -> fx.workspace.includedBuild("build-logic", "nope"))
        .hasMessageContaining("Unknown branch 'nope'");
    assertThatThrownBy(() -> fx.workspace.includedBuild("unknown", "main"))
        .hasMessageContaining("Unknown repo");
  }

  @Test
  void includedBuild_freshForExactlyTheWindowAndRemadeWhenItsCloneIsGone() throws Exception {
    long start = Duration.ofMinutes(10).toNanos();
    long[] now = {start};
    fx.workspace.useNanoClock(() -> now[0]);
    File dir = fx.workspace.includedBuild("build-logic", "main");
    pushLogic("plugin v2\n");

    now[0] = start + GitWorkspace.INCLUDED_FRESH_NANOS;
    fx.workspace.includedBuild("build-logic", "main");
    assertThat(Files.readString(dir.toPath().resolve("PLUGIN.txt"))).isEqualTo("plugin v1\n");

    GitWorkspace.deleteTree(dir.toPath());
    assertThat(fx.workspace.includedBuild("build-logic", "main")).isEqualTo(dir);
    assertThat(Files.readString(dir.toPath().resolve("PLUGIN.txt"))).isEqualTo("plugin v2\n");

    pushLogic("plugin v3\n");
    now[0] = now[0] + GitWorkspace.INCLUDED_FRESH_NANOS + 1;
    fx.workspace.includedBuild("build-logic", "main");
    assertThat(Files.readString(dir.toPath().resolve("PLUGIN.txt"))).isEqualTo("plugin v3\n");
  }
}

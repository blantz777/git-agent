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
import net.blantz.gitagent.GitFixture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;

/** Included builds ({@code includeBuild '../build-logic'}) provided next to a working clone. */
class BuildVerifierIncludedBuildTest {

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

  private final Logger logger = (Logger) LoggerFactory.getLogger(BuildVerifier.class);
  private final ListAppender<ILoggingEvent> appender = new ListAppender<>();

  @BeforeEach
  void attachAppender() {
    appender.start();
    logger.addAppender(appender);
  }

  @AfterEach
  void detachAppender() {
    logger.detachAppender(appender);
  }

  private java.util.List<String> warnings() {
    return appender.list.stream()
        .filter(e -> e.getLevel() == Level.WARN)
        .map(ILoggingEvent::getFormattedMessage)
        .toList();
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

  private File treeWithSettings(String label, String file, String settings) throws Exception {
    File tree = fx.workspace.checkout("demo", "main", label);
    Files.writeString(tree.toPath().resolve(file), settings);
    return tree;
  }

  @Test
  void includedSiblings_parsesGroovyAndKotlinForms() throws Exception {
    Path dir = Files.createDirectories(tmp.resolve("s"));
    Files.writeString(
        dir.resolve("settings.gradle"),
        "includeBuild '../build-logic'\nincludeBuild \"../other\"\nincludeBuild 'nested/x'\n");
    Files.writeString(
        dir.resolve("settings.gradle.kts"),
        "includeBuild(\"../build-logic\")\nincludeBuild( '../kts' )\n");
    assertThat(BuildVerifier.includedSiblings(dir.toFile()))
        .containsExactly("build-logic", "other", "kts");
    assertThat(BuildVerifier.includedSiblings(tmp.resolve("none").toFile())).isEmpty();
    // A missing settings file is skipped, not read and complained about.
    assertThat(warnings()).isEmpty();
  }

  @Test
  void includedSiblings_namedTwiceCountOnce_noWorkspaceLinksNothing() throws Exception {
    Path dir = Files.createDirectories(tmp.resolve("twice"));
    Files.writeString(dir.resolve("settings.gradle"), "includeBuild '../build-logic'\n");
    Files.writeString(
        dir.resolve("settings.gradle.kts"),
        "includeBuild(\"../build-logic\")\nincludeBuild(\"../build-logic\")\n");
    assertThat(BuildVerifier.includedSiblings(dir.toFile())).containsExactly("build-logic");
    new BuildVerifier(new net.blantz.gitagent.config.GitAgentProperties())
        .linkIncludedBuilds(dir.toFile());
    assertThat(tmp.resolve("build-logic")).doesNotExist();
  }

  @Test
  void verify_linksTheSharedCloneNextToTheTree_soTheBuildSeesIt() throws Exception {
    File tree = treeWithSettings("t/1", "settings.gradle", "includeBuild '../build-logic'\n");
    Files.writeString(tree.toPath().resolve("check.sh"), "cat ../build-logic/PLUGIN.txt\n");
    BuildVerifier verifier = new BuildVerifier(fx.props, fx.workspace);
    fx.props.getVerify().setCommand("sh check.sh");
    fx.props.getVerify().setCheckCommand("");
    fx.props.getVerify().setTimeout(Duration.ofSeconds(30));

    BuildVerifier.Result result = verifier.verify(tree);

    assertThat(result.status()).isEqualTo(BuildVerifier.Status.PASSED);
    assertThat(result.output()).contains("plugin v1");
    Path link = tree.toPath().getParent().resolve("build-logic");
    assertThat(Files.isSymbolicLink(link)).isTrue();
    // A second tree beside it reuses the existing link.
    File second = treeWithSettings("t/2", "settings.gradle", "includeBuild '../build-logic'\n");
    verifier.linkIncludedBuilds(second);
    assertThat(Files.readString(link.resolve("PLUGIN.txt"))).isEqualTo("plugin v1\n");
  }

  @Test
  void unregisteredOrUnavailableSiblingsAreLeftForTheBuildToReport() throws Exception {
    File tree = treeWithSettings("t/3", "settings.gradle.kts", "includeBuild(\"../not-a-repo\")\n");
    new BuildVerifier(fx.props, fx.workspace).linkIncludedBuilds(tree);
    assertThat(tree.toPath().getParent().resolve("not-a-repo")).doesNotExist();
    // A name that isn't a registered repo isn't even tried.
    assertThat(warnings()).isEmpty();

    fx.props.getVerify().setIncludedBranch("no-such-branch");
    File other = treeWithSettings("t/4", "settings.gradle", "includeBuild '../build-logic'\n");
    new BuildVerifier(fx.props, fx.workspace).linkIncludedBuilds(other);
    assertThat(other.toPath().getParent().resolve("build-logic")).doesNotExist();
    assertThat(warnings()).hasSize(1);
    assertThat(warnings().get(0))
        .startsWith("BuildVerifier: could not provide included build build-logic");

    // Without a workspace nothing is linked.
    new BuildVerifier(fx.props).linkIncludedBuilds(other);
    assertThat(other.toPath().getParent().resolve("build-logic")).doesNotExist();
  }
}

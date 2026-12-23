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
package net.blantz.gitagent;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.ollama.OllamaChatModel;
import dev.langchain4j.model.output.FinishReason;
import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.blantz.gitagent.config.GitAgentProperties;
import net.blantz.gitagent.git.GitRunner;
import net.blantz.gitagent.git.GitWorkspace;

/**
 * Shared test fixture: a bare "server" repo on disk (configured as repo {@code demo}), a workspace
 * directory, and the real {@link GitRunner} / {@link GitWorkspace} wired against them.
 */
public final class GitFixture {

  public static final String FOO_PATH = "src/main/java/com/example/Foo.java";
  public static final String BAR_PATH = "src/main/java/com/example/Bar.java";
  public static final String BAZ_PATH = "src/main/java/com/example/Baz.java";
  public static final String BAR_TEST_PATH = "src/test/java/com/example/BarTest.java";

  public static final String FOO =
      "package com.example;\n\npublic class Foo {\n  public int one() {\n    return 1;\n  }\n}\n";
  public static final String BAR =
      "package com.example;\n\npublic class Bar {\n  public String name() {\n"
          + "    return \"bar\";\n  }\n}\n";
  public static final String BAZ =
      "package com.example;\n\npublic class Baz {\n  public int two() {\n    return 2;\n  }\n}\n";
  public static final String BAR_TEST = "package com.example;\n\nclass BarTest {}\n";

  private static final Pattern PROPOSAL = Pattern.compile("\\*\\*Proposal branch:\\*\\* `([^`]+)`");

  public final Path root;
  public final File server;
  public final File workspaceDir;
  public final GitAgentProperties props;
  public final GitRunner git;
  public final GitWorkspace workspace;
  private int cloneCounter;

  private GitFixture(Path root, boolean withBaz) {
    this.root = root;
    this.server = root.resolve("server.git").toFile();
    this.workspaceDir = root.resolve("workspace").toFile();
    this.props = new GitAgentProperties();
    props.setWorkspace(workspaceDir.getAbsolutePath());
    props.setSshKey(root.resolve("no-such-key").toString());
    Map<String, String> repos = new HashMap<>();
    repos.put("demo", server.getAbsolutePath());
    props.setRepos(repos);
    props.setGitTimeout(Duration.ofSeconds(60));
    this.git = new GitRunner(props);
    seed(withBaz);
    this.workspace = new GitWorkspace(props, git);
  }

  /** Creates the fixture with Foo, Bar and BarTest on {@code main}. */
  public static GitFixture create(Path root) {
    return new GitFixture(root, false);
  }

  /** Creates the fixture with Foo, Bar, Baz and BarTest on {@code main}. */
  public static GitFixture createWithBaz(Path root) {
    return new GitFixture(root, true);
  }

  private void seed(boolean withBaz) {
    root.toFile().mkdirs();
    git.run(root.toFile(), "init", "--bare", "--quiet", server.getAbsolutePath());
    git.run(server, "symbolic-ref", "HEAD", "refs/heads/main");
    File seed = newClone();
    git.run(seed, "checkout", "--quiet", "-b", "main");
    write(seed, FOO_PATH, FOO);
    write(seed, BAR_PATH, BAR);
    write(seed, BAR_TEST_PATH, BAR_TEST);
    write(seed, "README.md", "demo\n");
    if (withBaz) {
      write(seed, BAZ_PATH, BAZ);
    }
    git.run(seed, "add", ".");
    git.run(seed, "commit", "--quiet", "-m", "seed");
    git.run(seed, "push", "--quiet", "origin", "main");
  }

  /** Clones the server into a fresh directory under the fixture root. */
  public File newClone() {
    File dir = root.resolve("clone-" + (cloneCounter++)).toFile();
    git.run(root.toFile(), "clone", "--quiet", server.getAbsolutePath(), dir.getAbsolutePath());
    return dir;
  }

  /** Pushes a new commit to {@code branch} on the server from a separate clone. */
  public String pushCommit(String branch, String path, String content, String message) {
    File clone = newClone();
    if (!git.test(clone, "rev-parse", "--verify", "--quiet", "origin/" + branch)) {
      git.run(clone, "checkout", "--quiet", "-b", branch);
    } else {
      git.run(clone, "checkout", "--quiet", branch);
    }
    write(clone, path, content);
    git.run(clone, "add", ".");
    git.run(clone, "commit", "--quiet", "-m", message);
    git.run(clone, "push", "--quiet", "origin", branch);
    return git.run(clone, "rev-parse", "HEAD").strip();
  }

  /** Runs git in the bare server repo. */
  public String serverGit(String... args) {
    return git.run(server, args);
  }

  /** The server's current {@code main} SHA. */
  public String serverMain() {
    return serverGit("rev-parse", "refs/heads/main").strip();
  }

  /** Server branch names (short form). */
  public String serverBranches() {
    return serverGit("branch", "--format=%(refname:short)");
  }

  /** Reads a file from a branch in the server repo. */
  public String serverFile(String branch, String path) {
    return serverGit("show", branch + ":" + path);
  }

  /** The subject of the tip commit of a server branch. */
  public String serverSubject(String branch) {
    return serverGit("log", "-1", "--format=%s", "refs/heads/" + branch).strip();
  }

  /** The per-run clone directory root for the demo repo. */
  public File workRoot() {
    return new File(workspaceDir, "work/demo");
  }

  /** Number of files/directories left under {@code work/demo/<tool>/}. */
  public int leftoverClones(String toolLabel) {
    File[] left = new File(workRoot(), toolLabel).listFiles();
    return left == null ? 0 : left.length;
  }

  /** Extracts the proposal branch name from a tool report. */
  public static String proposalBranch(String report) {
    Matcher m = PROPOSAL.matcher(report);
    if (!m.find()) {
      throw new AssertionError("No proposal branch in report:\n" + report);
    }
    return m.group(1);
  }

  public static void write(File dir, String rel, String content) {
    try {
      Path p = dir.toPath().resolve(rel);
      Files.createDirectories(p.getParent());
      Files.writeString(p, content);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** A mocked model whose response text is computed from the prompt. */
  public static OllamaChatModel model(Function<String, String> responder) {
    OllamaChatModel model = mock(OllamaChatModel.class);
    when(model.chat(any(UserMessage.class)))
        .thenAnswer(
            inv -> {
              UserMessage msg = inv.getArgument(0);
              return response(responder.apply(msg.singleText()));
            });
    return model;
  }

  /** A mocked model that always answers {@code text}. */
  public static OllamaChatModel model(String text) {
    return model(p -> text);
  }

  /** A mocked model whose every answer stopped at its output limit (done_reason "length"). */
  public static OllamaChatModel truncatedModel(String text) {
    OllamaChatModel model = mock(OllamaChatModel.class);
    when(model.chat(any(UserMessage.class)))
        .thenReturn(
            ChatResponse.builder()
                .aiMessage(AiMessage.from(text))
                .finishReason(FinishReason.LENGTH)
                .build());
    return model;
  }

  public static ChatResponse response(String text) {
    return ChatResponse.builder().aiMessage(AiMessage.from(text)).build();
  }
}

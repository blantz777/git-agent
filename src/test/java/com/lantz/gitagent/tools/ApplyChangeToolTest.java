package com.lantz.gitagent.tools;

import static com.lantz.gitagent.GitFixture.BAR_PATH;
import static com.lantz.gitagent.GitFixture.FOO;
import static com.lantz.gitagent.GitFixture.FOO_PATH;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.lantz.gitagent.GitFixture;
import com.lantz.gitagent.tools.BuildVerifier.Result;
import com.lantz.gitagent.tools.BuildVerifier.Status;
import java.io.File;
import java.nio.file.Path;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ApplyChangeToolTest {

  private static final ObjectMapper JSON = new ObjectMapper();

  @TempDir Path tmp;
  GitFixture fx;
  BuildVerifier verifier;
  ApplyChangeTool tool;

  @BeforeEach
  void setUp() {
    fx = GitFixture.create(tmp);
    verifier = mock(BuildVerifier.class);
    when(verifier.verify(any(File.class))).thenReturn(new Result(Status.PASSED, "ok"));
    tool = new ApplyChangeTool(fx.workspace, fx.git, verifier);
  }

  private String blob(String path) {
    return fx.serverGit("rev-parse", "main:" + path).strip();
  }

  private static String files(Object... pathContentBase) {
    ArrayNode out = JSON.createArrayNode();
    for (int i = 0; i < pathContentBase.length; i += 3) {
      var f =
          out.addObject()
              .put("path", (String) pathContentBase[i])
              .put("content", (String) pathContentBase[i + 1]);
      if (pathContentBase[i + 2] != null) f.put("base", (String) pathContentBase[i + 2]);
    }
    return out.toString();
  }

  private JsonNode apply(String ref, String files, String message) throws Exception {
    return JSON.readTree(tool.apply(ref, files, message));
  }

  @Test
  void withThePullRequestFlowOnApplyOpensAPullRequestFromTheFork() throws Exception {
    // The repo is <tmp>/ai/server.git, git-agent's fork <tmp>/git-agent/server.git.
    GitFixture ai = GitFixture.create(tmp.resolve("ai"));
    File fork = tmp.resolve("git-agent/server.git").toFile();
    ai.git.run(
        tmp.toFile(), "clone", "--bare", "--quiet", ai.server.getAbsolutePath(), fork.getPath());
    ai.props.getPulls().setEnabled(true);
    com.lantz.gitagent.forgejo.PullRequests pulls =
        mock(com.lantz.gitagent.forgejo.PullRequests.class);
    when(pulls.enabled()).thenReturn(true);
    when(pulls.open(
            org.mockito.ArgumentMatchers.eq("demo"),
            org.mockito.ArgumentMatchers.startsWith("git-agent/apply/main/"),
            org.mockito.ArgumentMatchers.eq("main"),
            org.mockito.ArgumentMatchers.eq("Return zero"),
            org.mockito.ArgumentMatchers.contains(FOO_PATH)))
        .thenReturn(new com.lantz.gitagent.forgejo.ForgejoClient.Pull(12, "https://f/pulls/12"));
    ApplyChangeTool withPulls = new ApplyChangeTool(ai.workspace, ai.git, verifier, pulls);
    String blob = ai.serverGit("rev-parse", "main:" + FOO_PATH).strip();

    JsonNode out =
        JSON.readTree(
            withPulls.apply(
                "demo:main", files(FOO_PATH, FOO.replace("1;", "0;"), blob), "Return zero"));

    String branch = out.path("branch").asText();
    assertThat(out.path("pr").asInt()).isEqualTo(12);
    assertThat(out.path("url").asText()).isEqualTo("https://f/pulls/12");
    assertThat(ai.git.run(fork, "branch", "--format=%(refname:short)")).contains(branch);
    assertThat(ai.serverBranches()).doesNotContain(branch);

    // A pull request Forgejo refuses still leaves the branch, and says why.
    when(pulls.open(any(), any(), any(), any(), any()))
        .thenThrow(new com.lantz.gitagent.forgejo.ForgejoException("409 exists", 409, null));
    String blob2 = ai.serverGit("rev-parse", "main:" + BAR_PATH).strip();
    JsonNode refused =
        JSON.readTree(withPulls.apply("demo:main", files(BAR_PATH, "class Bar {}", blob2), "x"));
    assertThat(refused.path("branch").asText()).startsWith("git-agent/apply/main/");
    assertThat(refused.path("prError").asText()).contains("409 exists");
  }

  @Test
  void commitsReviewedFilesToAProposalBranch_mainUnchanged() throws Exception {
    String mainBefore = fx.serverMain();
    String fixed = FOO.replace("return 1;", "return 0;");
    JsonNode out =
        apply(
            "demo:main",
            files(FOO_PATH, fixed, blob(FOO_PATH), "docs/NEW.md", "# New\n", null),
            "Return zero");

    String branch = out.path("branch").asText();
    assertThat(branch).startsWith("git-agent/apply/main/");
    assertThat(out.path("build").asText()).isEqualTo("passed");
    assertThat(out.has("buildOutput")).isFalse();
    assertThat(out.path("files"))
        .extracting(JsonNode::asText)
        .containsExactly(FOO_PATH, "docs/NEW.md");
    assertThat(fx.serverFile(branch, FOO_PATH)).isEqualTo(fixed);
    assertThat(fx.serverFile(branch, "docs/NEW.md")).isEqualTo("# New\n");
    assertThat(fx.serverSubject(branch)).isEqualTo("Return zero [git-agent apply]");
    assertThat(out.path("commit").asText()).isEqualTo(fx.serverGit("rev-parse", branch).strip());
    assertThat(fx.serverMain()).isEqualTo(mainBefore);
    assertThat(new File(fx.workRoot(), "apply").listFiles()).isEmpty();
  }

  @Test
  void aFailedBuildIsCommittedAndReported() throws Exception {
    when(verifier.verify(any(File.class)))
        .thenReturn(new Result(Status.FAILED, "x".repeat(ApplyChangeTool.MAX_BUILD_OUTPUT + 10)));
    JsonNode out = apply("demo:main", files(FOO_PATH, "broken", blob(FOO_PATH)), "");
    assertThat(out.path("build").asText()).isEqualTo("failed");
    assertThat(out.path("buildOutput").asText())
        .startsWith("…")
        .hasSize(ApplyChangeTool.MAX_BUILD_OUTPUT + 1);
    assertThat(fx.serverSubject(out.path("branch").asText()))
        .isEqualTo("Apply reviewed change [git-agent apply] [does-not-compile]");
  }

  @Test
  void aFileChangedSinceItWasReadIsAConflict_nothingPushed() throws Exception {
    String stale = blob(FOO_PATH);
    fx.pushCommit("main", FOO_PATH, FOO + "// changed\n", "someone else");
    String branchesBefore = fx.serverBranches();
    JsonNode out = apply("demo:main", files(FOO_PATH, "x", stale, BAR_PATH, "y", null), null);
    assertThat(out.path("error").asText()).contains("Changed on main since you read them");
    assertThat(out.path("conflicts"))
        .extracting(JsonNode::asText)
        .containsExactly(FOO_PATH, BAR_PATH);
    assertThat(fx.serverBranches()).isEqualTo(branchesBefore);

    JsonNode one = apply("demo:main", files(FOO_PATH, "x", stale), null);
    assertThat(one.path("error").asText()).contains("since you read it:");
  }

  @Test
  void identicalContentIsNoChange() throws Exception {
    JsonNode out = apply("demo:main", files(FOO_PATH, FOO, blob(FOO_PATH)), null);
    assertThat(out.path("error").asText()).startsWith("No changes");
  }

  @Test
  void badArgumentsAreErrors() throws Exception {
    assertThat(apply("demo", files(FOO_PATH, "x", null), null).path("error").asText())
        .contains("repo:branch");
    String[][] bad = {
      {"not json", "JSON array"},
      {"[]", "non-empty"},
      {"{}", "non-empty"},
      {"[{\"path\":\"a\"}]", "path and text content"},
      {"[{\"path\":\" \",\"content\":\"x\"}]", "path and text content"},
      {"[{\"path\":\"../x\",\"content\":\"x\"}]", "escapes"},
      {"[{\"path\":\".git/config\",\"content\":\"x\"}]", ".git"},
      {"[{\"path\":\"-x\",\"content\":\"x\"}]", "Invalid path"},
      {"[{\"path\":\"a\",\"content\":\"x\"},{\"path\":\"a\",\"content\":\"y\"}]", "twice"},
    };
    for (String[] b : bad) {
      assertThat(apply("demo:main", b[0], null).path("error").asText()).as(b[0]).contains(b[1]);
    }
    assertThat(apply("demo:main", null, null).path("error").asText()).contains("JSON array");
    StringBuilder many = new StringBuilder("[");
    for (int i = 0; i <= ApplyChangeTool.MAX_FILES; i++) {
      many.append(i == 0 ? "" : ",")
          .append("{\"path\":\"f")
          .append(i)
          .append("\",\"content\":\"x\"}");
    }
    assertThat(apply("demo:main", many.append("]").toString(), null).path("error").asText())
        .contains("At most");
    // An empty base counts as none: an existing file then conflicts.
    assertThat(
            apply(
                    "demo:main",
                    "[{\"path\":\"" + FOO_PATH + "\",\"content\":\"x\",\"base\":\" \"}]",
                    null)
                .path("conflicts"))
        .hasSize(1);
    assertThat(apply("demo:nobranch", files("a", "x", null), null).path("error").asText())
        .contains("Unknown branch");
  }

  @Test
  void discard_deletesAProposalBranch_refusesOthers() throws Exception {
    fx.pushCommit("git-agent/apply/main/r9", "x.txt", "x\n", "proposal");
    JsonNode out = JSON.readTree(tool.discard("demo:git-agent/apply/main/r9"));
    assertThat(out.path("deleted").asBoolean()).isTrue();
    assertThat(out.path("branch").asText()).isEqualTo("git-agent/apply/main/r9");
    assertThat(
            JSON.readTree(tool.discard("demo:git-agent/apply/main/r9")).path("deleted").asBoolean())
        .isFalse();
    assertThat(JSON.readTree(tool.discard("demo:main")).path("error").asText())
        .contains("Only git-agent's own branches");
    assertThat(JSON.readTree(tool.discard("")).path("error").asText()).contains("ref is required");
  }
}

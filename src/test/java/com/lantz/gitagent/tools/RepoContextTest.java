package com.lantz.gitagent.tools;

import static org.assertj.core.api.Assertions.assertThat;

import com.lantz.gitagent.GitFixture;
import com.sun.net.httpserver.HttpServer;
import java.io.File;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RepoContextTest {

  @TempDir Path tmp;
  private HttpServer server;
  private final List<String> queries = new ArrayList<>();

  @AfterEach
  void stop() {
    if (server != null) server.stop(0);
  }

  /** A code search that answers {@code status} with {@code body}. */
  private String router(int status, String body) throws IOException {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/api/code/search",
        ex -> {
          queries.add(ex.getRequestURI().getRawQuery());
          byte[] b = body.getBytes(StandardCharsets.UTF_8);
          ex.sendResponseHeaders(status, b.length);
          ex.getResponseBody().write(b);
          ex.close();
        });
    server.start();
    return "http://127.0.0.1:" + server.getAddress().getPort() + "/";
  }

  private static final String HITS =
      "[{\"path\":\"src/main/java/com/example/Foo.java\",\"symbol\":\"Foo.one()\",\"startLine\":3,"
          + "\"endLine\":5,\"summary\":\"\",\"code\":\"int one() {}\"},"
          + "{\"path\":\"src/main/java/com/example/Bar.java\",\"symbol\":\"Bar.two()\",\"startLine\":1,"
          + "\"endLine\":9,\"summary\":\" Calls Foo. \",\"code\":\"int two() { return foo.one(); }\"},"
          + "{\"path\":\"src/test/BigTest.java\",\"symbol\":\"BigTest\",\"startLine\":1,"
          + "\"endLine\":900,\"code\":\""
          + "x".repeat(9000)
          + "\"}]";

  @Test
  void sectionHasTheMapAndTheRelatedCodeWithoutTheChangedFile() throws Exception {
    GitFixture fx = GitFixture.createWithBaz(tmp.resolve("fx"));
    fx.props.getContext().setRouterUrl(router(200, HITS));
    File tree = fx.workspace.checkout("demo", "main", "t/1");
    RepoContext ctx = new RepoContext(fx.git, fx.props);
    String section =
        ctx.section(
            tree, "demo", "fix one() Foo.java", Set.of("src/main/java/com/example/Foo.java"));
    assertThat(section)
        .startsWith("\n\nThe repository's files and their declarations")
        .contains("README.md\n")
        .contains("Related code elsewhere in the repository")
        .contains("### src/main/java/com/example/Bar.java — Bar.two() (lines 1-9)\nCalls Foo.\n")
        .doesNotContain("Foo.one()")
        .doesNotContain("BigTest");
    assertThat(queries.get(0)).contains("repo=demo").contains("tests=true").contains("limit=6");
    // Main sources before tests in the map.
    String map = ctx.map(tree);
    assertThat(map.indexOf("src/main/")).isLessThan(map.indexOf("/test/"));
  }

  @Test
  void theMapIsCutAtItsLimit() throws Exception {
    GitFixture fx = GitFixture.createWithBaz(tmp.resolve("fx"));
    fx.props.getContext().setMapChars(60);
    File tree = fx.workspace.checkout("demo", "main", "t/2");
    String map = new RepoContext(fx.git, fx.props).map(tree);
    assertThat(map).contains("more files not shown");
    assertThat(new RepoContext(fx.git, fx.props).map(tmp.resolve("not-a-repo").toFile())).isEmpty();
  }

  @Test
  void declarationsPerLanguage() throws Exception {
    Path d = Files.createDirectories(tmp.resolve("src"));
    Files.writeString(
        d.resolve("A.java"),
        "public final class A {\n  public A() {}\n  protected int b(String s) {\n"
            + "  private void hidden() {}\n  public static final int X = 1;\n"
            + "  public record R(int x) {}\n}\n");
    Files.writeString(
        d.resolve("a.ts"),
        "export default function main() {}\nexport const x = 1;\nconst y = 2;\n");
    Files.writeString(d.resolve("a.py"), "def f():\n  pass\nclass C:\n  def m(self): pass\n");
    Files.writeString(d.resolve("A.kt"), "data class P(val x: Int)\nfun top() {}\n");
    Files.writeString(d.resolve("Many.java"), "public void m() {}\n".repeat(20));
    assertThat(RepoContext.declarations(d.resolve("A.java").toFile(), "src/A.java"))
        .containsExactly(
            "public final class A", "public A()", "protected int b(String s)", "public record R");
    assertThat(RepoContext.declarations(d.resolve("a.ts").toFile(), "src/a.ts"))
        .containsExactly("export default function main", "export const x");
    assertThat(RepoContext.declarations(d.resolve("a.py").toFile(), "src/a.py"))
        .containsExactly("def f", "class C");
    assertThat(RepoContext.declarations(d.resolve("A.kt").toFile(), "src/A.kt"))
        .containsExactly("data class P", "fun top");
    assertThat(RepoContext.declarations(d.resolve("Many.java").toFile(), "src/Many.java"))
        .hasSize(RepoContext.MAX_DECLS + 1)
        .endsWith("…");
    assertThat(RepoContext.declarations(d.resolve("x.md").toFile(), "x.md")).isEmpty();
    assertThat(RepoContext.declarations(d.resolve("gone.java").toFile(), "gone.java")).isEmpty();
    assertThat(RepoContext.rank("src/test/java/A.java")).isEqualTo(2);
    assertThat(RepoContext.rank("web/a.spec.ts")).isEqualTo(2);
    assertThat(RepoContext.rank("apps/x/src/main/A.java")).isZero();
    assertThat(RepoContext.rank("build.gradle")).isEqualTo(1);
  }

  @Test
  void relatedIsEmptyWhenOffBlankFailingOrUnreachable() throws Exception {
    GitFixture fx = GitFixture.create(tmp.resolve("fx"));
    RepoContext ctx = new RepoContext(fx.git, fx.props);
    fx.props.getContext().setRouterUrl(router(500, ""));
    assertThat(ctx.related("demo", "q", Set.of())).isEmpty();
    assertThat(ctx.related("demo", " ", Set.of())).isEmpty();
    assertThat(ctx.related("demo", null, Set.of())).isEmpty();
    stop();
    fx.props.getContext().setRouterUrl(router(200, "not json"));
    assertThat(ctx.related("demo", "x".repeat(2000), Set.of())).isEmpty();
    stop();
    server = null;
    fx.props.getContext().setRouterUrl("http://127.0.0.1:1");
    assertThat(ctx.related("demo", "q", Set.of())).isEmpty();
    fx.props.getContext().setRouterUrl("not a url ::");
    assertThat(ctx.related("demo", "q", Set.of())).isEmpty();
    fx.props.getContext().setEnabled(false);
    assertThat(ctx.related("demo", "q", Set.of())).isEmpty();
    assertThat(ctx.section(fx.root.toFile(), "demo", "q", Set.of())).isEmpty();

    fx.props.getContext().setEnabled(true);
    fx.props.getContext().setRouterUrl(router(200, "[]"));
    fx.props.getContext().setMapChars(0);
    assertThat(ctx.section(tmp.resolve("not-a-repo").toFile(), "demo", "q", Set.of())).isEmpty();
    Thread.currentThread().interrupt();
    try {
      assertThat(ctx.related("demo", "q", Set.of())).isEmpty();
    } finally {
      Thread.interrupted();
    }
  }

  @Test
  void requestsAreTheReadAndSearchLinesAtMostFour() {
    assertThat(RepoContext.requests(null)).isEmpty();
    assertThat(RepoContext.requests("NONE")).isEmpty();
    assertThat(RepoContext.requests("READY to plan.\nI will READ nothing")).isEmpty();
    List<String[]> r =
        RepoContext.requests(
            "Sure:\n- READ `src/A.java`\nSEARCH: where totals are computed\n"
                + "READ b\nREAD c\nREAD d");
    assertThat(r).hasSize(4);
    assertThat(r.get(0)).containsExactly("READ", "src/A.java");
    assertThat(r.get(1)).containsExactly("SEARCH", "where totals are computed");
  }

  @Test
  void readEntryShowsAFileOnceAndRefusesWhatIsNotInTheRepo() throws Exception {
    Path tree = Files.createDirectories(tmp.resolve("tree"));
    Files.writeString(tree.resolve("A.java"), "class A {}\n");
    Files.createDirectories(tree.resolve("dir"));
    Files.writeString(tmp.resolve("secret.txt"), "no");
    Set<String> seen = new java.util.HashSet<>(Set.of("Shown.java"));
    File t = tree.toFile();
    assertThat(RepoContext.readEntry(t, "./A.java", seen))
        .isEqualTo("### A.java\n```\nclass A {}\n```\n");
    assertThat(RepoContext.readEntry(t, "A.java", seen)).isEmpty();
    assertThat(RepoContext.readEntry(t, "Shown.java", seen)).isEmpty();
    assertThat(RepoContext.readEntry(t, "../secret.txt", seen))
        .contains("(outside the repository)");
    assertThat(RepoContext.readEntry(t, "Missing.java", seen)).contains("(no such file)");
    assertThat(RepoContext.readEntry(t, "dir", seen)).contains("(no such file)");
    assertThat(RepoContext.readEntry(t, "bad\u0000name", seen)).contains("(can't be read)");
    Path locked = Files.writeString(tree.resolve("Locked.java"), "x");
    assertThat(locked.toFile().setReadable(false)).isTrue();
    try {
      assertThat(RepoContext.readEntry(t, "Locked.java", seen)).contains("(can't be read)");
    } finally {
      locked.toFile().setReadable(true);
    }
  }

  @Test
  void lookupsAnswerReadsAndSearchesThenAskAgain() throws Exception {
    GitFixture fx = GitFixture.createWithBaz(tmp.resolve("fx"));
    fx.props.getContext().setRouterUrl(router(200, HITS));
    File tree = fx.workspace.checkout("demo", "main", "t/2");
    RepoContext ctx = new RepoContext(fx.git, fx.props);
    List<String> prompts = new ArrayList<>();
    List<String> answers =
        new ArrayList<>(
            List.of("READ README.md\nSEARCH callers of one", "READ README.md", "never asked"));
    String found =
        ctx.lookups(
            tree,
            "demo",
            "the task",
            "SHOWN",
            Set.of("src/main/java/com/example/Foo.java"),
            p -> {
              prompts.add(p);
              return answers.remove(0);
            });
    // Round 2 repeated a request, which ends the loop.
    assertThat(prompts).hasSize(2);
    assertThat(prompts.get(0)).contains("the task").contains("SHOWN").contains("up to 4 lines");
    assertThat(prompts.get(1)).contains("### README.md");
    assertThat(found)
        .startsWith("\n\nFiles and code search results the planner asked for:\n")
        .contains("### README.md\n")
        .contains("## SEARCH callers of one\n")
        .contains("Bar.two()")
        .doesNotContain("Foo.one()");
    assertThat(queries.get(0)).contains("q=callers+of+one");
  }

  @Test
  void lookupsStopAtTheBudgetOffOrOnAFailure() throws Exception {
    GitFixture fx = GitFixture.create(tmp.resolve("fx"));
    fx.props.getContext().setRouterUrl(router(200, "[]"));
    File tree = fx.workspace.checkout("demo", "main", "t/3");
    Files.writeString(new File(tree, "big.txt").toPath(), "y".repeat(5000));
    Files.writeString(new File(tree, "more.txt").toPath(), "z".repeat(5000));
    RepoContext ctx = new RepoContext(fx.git, fx.props);
    fx.props.getContext().setLookupChars(1000);
    String cut = ctx.lookups(tree, "demo", "t", "", Set.of(), p -> "READ big.txt\nREAD more.txt");
    assertThat(cut).contains("… (cut here)").doesNotContain("more.txt");
    // A search with no hits says so; too little room left adds nothing more.
    fx.props.getContext().setLookupChars(220);
    List<String> answers = new ArrayList<>(List.of("SEARCH nothing", "READ big.txt", "READ x"));
    String small = ctx.lookups(tree, "demo", "t", "", Set.of(), p -> answers.remove(0));
    assertThat(small)
        .contains("## SEARCH nothing\n(nothing found)\n")
        .doesNotContain("cut here")
        .doesNotContain("yyy");
    fx.props.getContext().setLookupChars(12000);
    assertThat(
            ctx.lookups(
                tree,
                "demo",
                "t",
                "",
                Set.of(),
                p -> {
                  throw new IllegalStateException("model down");
                }))
        .isEmpty();
    assertThat(ctx.lookups(tree, "demo", "t", "", Set.of(), p -> "NONE")).isEmpty();
    fx.props.getContext().setLookupRounds(0);
    assertThat(ctx.lookups(tree, "demo", "t", "", Set.of(), p -> "READ big.txt")).isEmpty();
    fx.props.getContext().setLookupRounds(2);
    fx.props.getContext().setEnabled(false);
    assertThat(ctx.lookups(tree, "demo", "t", "", Set.of(), p -> "READ big.txt")).isEmpty();
  }
}

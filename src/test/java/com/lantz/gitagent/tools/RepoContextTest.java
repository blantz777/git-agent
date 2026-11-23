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
}

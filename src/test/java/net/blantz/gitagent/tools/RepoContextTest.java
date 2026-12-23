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
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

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
import net.blantz.gitagent.GitFixture;
import net.blantz.gitagent.config.GitAgentProperties;
import net.blantz.gitagent.git.GitRunner;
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

  private final GitAgentProperties props = new GitAgentProperties();
  private final GitRunner git = mock(GitRunner.class);

  /** A tree whose {@code git ls-files} lists four files (and a stray blank line). */
  private File listed() throws IOException {
    Path tree = Files.createDirectories(tmp.resolve("listed"));
    Files.createDirectories(tree.resolve("src/main"));
    Files.createDirectories(tree.resolve("src/test"));
    Files.writeString(
        tree.resolve("src/main/A.java"), "public class A {\n  public void go() {}\n}\n");
    Files.writeString(tree.resolve("src/test/ATest.java"), "class ATest {}\n");
    Files.writeString(tree.resolve("README.md"), "class NotCode\n");
    when(git.run(tree.toFile(), "ls-files"))
        .thenReturn("src/test/ATest.java\nbuild.gradle\n\nsrc/main/A.java\nREADME.md\n");
    return tree.toFile();
  }

  private static final String MAIN_ENTRY =
      "src/main/A.java\n  public class A\n  public void go()\n";

  @Test
  void theMapOrdersMainSourcesFirstThenOthersThenTests() throws Exception {
    File tree = listed();
    assertThat(new RepoContext(git, props).map(tree))
        .isEqualTo(MAIN_ENTRY + "README.md\nbuild.gradle\nsrc/test/ATest.java\n  class ATest\n");
  }

  @Test
  void theMapKeepsWhatExactlyFitsAndCountsTheRest() throws Exception {
    File tree = listed();
    props.getContext().setMapChars((MAIN_ENTRY + "README.md\n").length());
    assertThat(new RepoContext(git, props).map(tree))
        .isEqualTo(MAIN_ENTRY + "README.md\n… 2 more files not shown\n");
    props.getContext().setMapChars(MAIN_ENTRY.length() - 1);
    assertThat(new RepoContext(git, props).map(tree)).isEqualTo("… 4 more files not shown\n");
  }

  @Test
  void aSectionIsEmptyWhenTurnedOffEvenWithAMap() throws Exception {
    File tree = listed();
    props.getContext().setRouterUrl(router(200, HITS));
    RepoContext ctx = new RepoContext(git, props);
    props.getContext().setEnabled(false);
    assertThat(ctx.map(tree)).startsWith(MAIN_ENTRY);
    assertThat(ctx.section(tree, "demo", "q", Set.of())).isEmpty();
    assertThat(ctx.related("demo", "q", Set.of())).isEmpty();
    assertThat(queries).isEmpty();
  }

  @Test
  void ranksForEachKindOfPath() {
    assertThat(RepoContext.rank("app/src/test/A.java")).isEqualTo(2);
    assertThat(RepoContext.rank("tests/test_a.py")).isEqualTo(1);
    assertThat(RepoContext.rank("py/tests/test_a.py")).isEqualTo(2);
    assertThat(RepoContext.rank("web/a.test.tsx")).isEqualTo(2);
    assertThat(RepoContext.rank("web/a.tests.tsx")).isEqualTo(1);
    assertThat(RepoContext.rank("src/main/java/A.java")).isZero();
    assertThat(RepoContext.rank("src/app.ts")).isZero();
    assertThat(RepoContext.rank("lib/src/main/B.java")).isZero();
    assertThat(RepoContext.rank("lib/src/B.java")).isEqualTo(1);
    assertThat(RepoContext.rank("docs/guide.md")).isEqualTo(1);
  }

  @Test
  void kotlinScriptsHaveDeclarationsAndOtherFilesNone() throws Exception {
    Path d = Files.createDirectories(tmp.resolve("k"));
    Files.writeString(d.resolve("build.gradle.kts"), "fun helper() {}\nobject Deps\n");
    Files.writeString(d.resolve("notes.md"), "fun helper() {}\nclass Deps\n");
    assertThat(RepoContext.declarations(d.resolve("build.gradle.kts").toFile(), "build.gradle.kts"))
        .containsExactly("fun helper", "object Deps");
    assertThat(RepoContext.declarations(d.resolve("notes.md").toFile(), "notes.md")).isEmpty();
  }

  @Test
  void relatedQueriesAtMost1500CharactersAndShowsEachHitThatFits() throws Exception {
    String hit =
        "[{\"path\":\"a/B.java\",\"symbol\":\"B.c()\",\"startLine\":2,\"endLine\":4,"
            + "\"summary\":\"  \",\"code\":\" int c() {} \"}]";
    String entry = "### a/B.java — B.c() (lines 2-4)\n```\nint c() {}\n```\n";
    props.getContext().setRouterUrl(router(200, hit));
    props.getContext().setRelatedChars(entry.length());
    RepoContext ctx = new RepoContext(git, props);
    assertThat(ctx.related("demo", "y".repeat(1500), Set.of())).isEqualTo(entry);
    assertThat(ctx.related("demo", "y".repeat(1501), Set.of())).isEqualTo(entry);
    assertThat(queries)
        .containsExactly(
            "q=" + "y".repeat(1500) + "&repo=demo&tests=true&limit=6",
            "q=" + "y".repeat(1500) + "&repo=demo&tests=true&limit=6");
    props.getContext().setRelatedChars(entry.length() - 1);
    assertThat(ctx.related("demo", "q", Set.of())).isEmpty();
  }

  @Test
  void aBlankQueryIsNotSearched() throws Exception {
    props.getContext().setRouterUrl(router(200, HITS));
    assertThat(new RepoContext(git, props).related("demo", " \n", Set.of())).isEmpty();
    assertThat(queries).isEmpty();
  }

  @Test
  void relatedIgnoresTheHitsOfAFailedSearch() throws Exception {
    props.getContext().setRouterUrl(router(503, HITS));
    assertThat(new RepoContext(git, props).related("demo", "q", Set.of())).isEmpty();
    assertThat(queries).hasSize(1);
  }

  @Test
  void anInterruptedSearchKeepsTheInterrupt() throws Exception {
    props.getContext().setRouterUrl(router(200, HITS));
    RepoContext ctx = new RepoContext(git, props);
    Thread.currentThread().interrupt();
    String related;
    try {
      related = ctx.related("demo", "q", Set.of());
    } finally {
      assertThat(Thread.interrupted()).isTrue();
    }
    assertThat(related).isEmpty();
  }

  private static String entry(String content) {
    return "### big.txt\n```\n" + content + "\n```\n";
  }

  private File bigTree(String content) throws IOException {
    Path tree = Files.createDirectories(tmp.resolve("big"));
    Files.writeString(tree.resolve("big.txt"), content);
    Files.writeString(tree.resolve("other.txt"), "o");
    return tree.toFile();
  }

  private static final String HEADER = "\n\nFiles and code search results the planner asked for:\n";

  @Test
  void lookupsShowWhatWasFoundInTheNextPrompt() throws Exception {
    File tree = bigTree("b");
    List<String> prompts = new ArrayList<>();
    List<String> answers = new ArrayList<>(List.of("READ big.txt", "NONE"));
    String found =
        new RepoContext(git, props)
            .lookups(
                tree,
                "demo",
                "task",
                "SHOWN",
                Set.of(),
                p -> {
                  prompts.add(p);
                  return answers.remove(0);
                });
    assertThat(found).isEqualTo(HEADER + entry("b"));
    assertThat(prompts).hasSize(2);
    assertThat(prompts.get(0)).contains("so far:\nSHOWN\n\nIf you need");
    assertThat(prompts.get(1)).contains("so far:\nSHOWN\n\n" + entry("b") + "\n\nIf you need");
  }

  @Test
  void lookupsAskAtMostTheRoundsAndStopOnARepeatOrNothing() throws Exception {
    File tree = bigTree("b");
    RepoContext ctx = new RepoContext(git, props);
    props.getContext().setLookupRounds(1);
    List<String> prompts = new ArrayList<>();
    List<String> answers = new ArrayList<>(List.of("READ big.txt", "READ other.txt"));
    ctx.lookups(
        tree,
        "demo",
        "t",
        "",
        Set.of(),
        p -> {
          prompts.add(p);
          return answers.remove(0);
        });
    assertThat(prompts).hasSize(1);

    props.getContext().setLookupRounds(3);
    prompts.clear();
    assertThat(
            ctx.lookups(
                tree,
                "demo",
                "t",
                "",
                Set.of(),
                p -> {
                  prompts.add(p);
                  return "READ big.txt";
                }))
        .isEqualTo(HEADER + entry("b"));
    assertThat(prompts).hasSize(2);

    prompts.clear();
    assertThat(
            ctx.lookups(
                tree,
                "demo",
                "t",
                "",
                Set.of(),
                p -> {
                  prompts.add(p);
                  return "NONE";
                }))
        .isEmpty();
    assertThat(prompts).hasSize(1);
  }

  @Test
  void lookupsKeepWhatExactlyFitsAndCutTheRest() throws Exception {
    String content = "y".repeat(300);
    File tree = bigTree(content);
    RepoContext ctx = new RepoContext(git, props);
    props.getContext().setLookupChars(entry(content).length());
    props.getContext().setLookupRounds(3);
    List<String> prompts = new ArrayList<>();
    List<String> answers = new ArrayList<>(List.of("READ big.txt", "READ other.txt"));
    assertThat(
            ctx.lookups(
                tree,
                "demo",
                "t",
                "",
                Set.of(),
                p -> {
                  prompts.add(p);
                  return answers.remove(0);
                }))
        .isEqualTo(HEADER + entry(content));
    // Full: the second round's file doesn't fit, so there is no third round.
    assertThat(prompts).hasSize(2);

    props.getContext().setLookupChars(201);
    prompts.clear();
    assertThat(
            ctx.lookups(
                tree,
                "demo",
                "t",
                "",
                Set.of(),
                p -> {
                  prompts.add(p);
                  return "READ big.txt";
                }))
        .isEqualTo(HEADER + entry(content).substring(0, 181) + "\n… (cut here)\n");
    assertThat(prompts).hasSize(1);

    props.getContext().setLookupChars(200);
    assertThat(ctx.lookups(tree, "demo", "t", "", Set.of(), p -> "READ big.txt")).isEmpty();
  }
}

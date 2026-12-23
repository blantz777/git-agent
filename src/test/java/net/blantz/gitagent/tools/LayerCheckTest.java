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

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

class LayerCheckTest {

  /** Fake steps: "compiles" when no file content contains "bad"; rewrites via a function. */
  private static final class Fake implements LayerCheck.Steps {
    final Map<String, String> files;
    final Function<String, String> rewriter;
    final List<String> rewritten = new ArrayList<>();
    int compiles;
    int fixCalls;
    String fixWithoutModel = null;

    Fake(Map<String, String> files, Function<String, String> rewriter) {
      this.files = files;
      this.rewriter = rewriter;
    }

    @Override
    public String compile() {
      compiles++;
      StringBuilder out = new StringBuilder();
      files.forEach(
          (path, content) -> {
            int n = content.split("bad", -1).length - 1;
            for (int i = 0; i < n; i++) {
              out.append(path).append("(").append(i + 1).append(",1): error TS2304: bad\n");
            }
          });
      return out.toString();
    }

    @Override
    public ImportFixer.Fixes fixWithoutModel(String output) {
      fixCalls++;
      Map<String, String> changed = new LinkedHashMap<>();
      if (fixWithoutModel != null && files.get(fixWithoutModel).contains("bad")) {
        files.put(fixWithoutModel, files.get(fixWithoutModel).replaceFirst("bad", "ok"));
        changed.put(fixWithoutModel, files.get(fixWithoutModel));
      }
      return new ImportFixer.Fixes(changed, changed.isEmpty() ? List.of() : List.of("fixed"));
    }

    @Override
    public String rewrite(String path, String errors) {
      rewritten.add(path + " <- " + errors.lines().count());
      return rewriter.apply(files.get(path));
    }

    @Override
    public void save(String path, String content) {
      files.put(path, content);
    }
  }

  private static Map<String, String> files(String... pathContent) {
    Map<String, String> m = new LinkedHashMap<>();
    for (int i = 0; i < pathContent.length; i += 2) {
      m.put(pathContent[i], pathContent[i + 1]);
    }
    return m;
  }

  @Test
  void compilingLayer_noModelCalls() {
    Fake f = new Fake(files("src/a.ts", "ok", "src/b.ts", "ok"), c -> "never");
    LayerCheck.Outcome o =
        LayerCheck.check("api", List.of("src/a.ts", "src/b.ts"), Set.of(), f.files, f, 2);
    assertThat(o.before()).isZero();
    assertThat(o.after()).isZero();
    assertThat(o.notes()).isEmpty();
    assertThat(f.rewritten).isEmpty();
    assertThat(f.compiles).isEqualTo(1);
  }

  @Test
  void errorsInTheLayerAreRewrittenUntilItCompiles() {
    Fake f = new Fake(files("src/a.ts", "bad bad", "src/b.ts", "ok"), c -> c.replace("bad", "ok"));
    LayerCheck.Outcome o =
        LayerCheck.check("api", List.of("src/a.ts", "src/b.ts"), Set.of(), f.files, f, 2);
    assertThat(o.before()).isEqualTo(2);
    assertThat(o.after()).isZero();
    assertThat(f.rewritten).containsExactly("src/a.ts <- 2");
    assertThat(f.files.get("src/a.ts")).isEqualTo("ok ok");
    assertThat(o.notes()).containsExactly("api: 2 errors → 0 (rewrote src/a.ts)");
  }

  @Test
  void fixesWithoutAModelComeFirst() {
    Fake f = new Fake(files("src/a.ts", "bad"), c -> "never");
    f.fixWithoutModel = "src/a.ts";
    LayerCheck.Outcome o = LayerCheck.check("api", List.of("src/a.ts"), Set.of(), f.files, f, 2);
    assertThat(o.after()).isZero();
    assertThat(f.rewritten).isEmpty();
    assertThat(o.notes()).containsExactly("api: 1 error → 0 (fixed)");
  }

  @Test
  void aWorseRewriteIsUndone() {
    Fake f = new Fake(files("src/a.ts", "bad"), c -> "bad bad bad");
    LayerCheck.Outcome o = LayerCheck.check("api", List.of("src/a.ts"), Set.of(), f.files, f, 2);
    assertThat(o.after()).isEqualTo(1);
    assertThat(f.files.get("src/a.ts")).isEqualTo("bad");
    assertThat(f.rewritten).hasSize(2);
    assertThat(o.notes()).containsExactly("api: 1 error → 1 (rewrites made it worse; undone)");
  }

  @Test
  void blankRewritesChangeNothing_andAttemptsAreCapped() {
    Fake f = new Fake(files("src/a.ts", "bad"), c -> " ");
    LayerCheck.Outcome o = LayerCheck.check("api", List.of("src/a.ts"), Set.of(), f.files, f, 3);
    assertThat(o.after()).isEqualTo(1);
    assertThat(f.files.get("src/a.ts")).isEqualTo("bad");
    assertThat(f.rewritten).hasSize(3);
    assertThat(o.notes()).containsExactly("api: 1 error → 1");
  }

  @Test
  void onlyTheLayersOwnErrorsCount() {
    Fake f = new Fake(files("src/old.ts", "bad", "src/a.ts", "ok"), c -> "never");
    LayerCheck.Outcome o = LayerCheck.check("hooks", List.of("src/a.ts"), Set.of(), f.files, f, 2);
    assertThat(o.before()).isZero();
    assertThat(f.rewritten).isEmpty();
  }

  @Test
  void errorsIn_tscJavacAndPendingFiles() {
    String out =
        "src/a.ts(3,1): error TS2307: Cannot find module './Later' or its type declarations.\n"
            + "src/a.ts(4,1): error TS2304: Cannot find name 'x'.\n"
            + "src/b.ts(1,1): error TS2304: Cannot find name 'y'.\n"
            + "/abs/src/main/java/p/A.java:5: error: cannot find symbol\n"
            + "    Later l;\n"
            + "    ^\n"
            + "  symbol:   class Later\n"
            + "  location: class A\n"
            + "/abs/src/main/java/p/A.java:9: error: ';' expected\n"
            + "    int x\n"
            + "         ^\n"
            + "2 errors\n";
    Set<String> pending = Set.of("src/Later.tsx", "src/main/java/p/Later.java");
    assertThat(LayerCheck.errorsIn(out, "src/a.ts", pending))
        .containsExactly("src/a.ts(4,1): error TS2304: Cannot find name 'x'.");
    assertThat(LayerCheck.errorsIn(out, "src/main/java/p/A.java", pending))
        .containsExactly(
            "/abs/src/main/java/p/A.java:9: error: ';' expected\n    int x\n         ^");
    assertThat(LayerCheck.errorsIn(out, "src/main/java/p/A.java", Set.of())).hasSize(2);
    assertThat(LayerCheck.errorsIn(null, "src/a.ts", pending)).isEmpty();
    // A pending file whose stem is in the error's own path, and a pending test, don't hide it.
    assertThat(
            LayerCheck.errorsIn(
                "src/api/client.ts(1,1): error TS2304: bad\n",
                "src/api/client.ts",
                Set.of("src/__tests__/client.test.ts", "src/api/api.ts")))
        .hasSize(1);
  }

  @Test
  void atMostFiveFilesARound() {
    Map<String, String> many = new LinkedHashMap<>();
    List<String> layer = new ArrayList<>();
    for (int i = 0; i < 7; i++) {
      many.put("src/f" + i + ".ts", "bad");
      layer.add("src/f" + i + ".ts");
    }
    Fake f = new Fake(many, c -> "ok");
    LayerCheck.Outcome o = LayerCheck.check("ui", layer, Set.of(), f.files, f, 1);
    assertThat(f.rewritten).hasSize(LayerCheck.MAX_FILES);
    assertThat(o.after()).isEqualTo(2);
  }

  @Test
  void aCompilingLayerOrOneFixedByARewriteStopsThere() {
    Fake ok = new Fake(files("src/a.ts", "ok"), c -> "never");
    LayerCheck.check("api", List.of("src/a.ts"), Set.of(), ok.files, ok, 3);
    assertThat(ok.fixCalls).isZero();
    Fake f = new Fake(files("src/a.ts", "bad"), c -> c.replace("bad", "ok"));
    LayerCheck.check("api", List.of("src/a.ts"), Set.of(), f.files, f, 3);
    assertThat(f.fixCalls).isEqualTo(1);
    assertThat(f.compiles).isEqualTo(2);
  }

  @Test
  void aFixWithoutAModelThatLeavesErrorsIsFollowedByRewrites() {
    Fake f = new Fake(files("src/a.ts", "bad bad"), c -> c.replace("bad", "ok"));
    f.fixWithoutModel = "src/a.ts";
    LayerCheck.Outcome o = LayerCheck.check("api", List.of("src/a.ts"), Set.of(), f.files, f, 1);
    assertThat(o.after()).isZero();
    assertThat(o.notes()).containsExactly("api: 2 errors → 0 (fixed; rewrote src/a.ts)");
  }

  @Test
  void aRewriteAsGoodAsBeforeIsKept_andNoneIsNothing() {
    Fake f = new Fake(files("src/a.ts", "bad"), c -> "bad again");
    LayerCheck.Outcome o = LayerCheck.check("api", List.of("src/a.ts"), Set.of(), f.files, f, 1);
    assertThat(f.files.get("src/a.ts")).isEqualTo("bad again");
    assertThat(o.notes()).containsExactly("api: 1 error → 1 (rewrote src/a.ts)");
    Fake none = new Fake(files("src/a.ts", "bad"), c -> null);
    LayerCheck.Outcome n =
        LayerCheck.check("api", List.of("src/a.ts"), Set.of(), none.files, none, 1);
    assertThat(none.files.get("src/a.ts")).isEqualTo("bad");
    assertThat(n.notes()).containsExactly("api: 1 error → 1");
  }

  @Test
  void errorsIn_whereEachCompilerNamesAFile() {
    String out =
        "src/main/java/p/A.java:5: error: cannot find symbol\n"
            + "/abs/src/main/java/p/A.java:7: warning: [deprecation] old\n"
            + "/abs/src/a.ts(1,1): error TS2304: Cannot find name 'x'.\n"
            + "src/xa.ts(2,1): error TS2304: Cannot find name 'y'.\n";
    assertThat(LayerCheck.errorsIn(out, "src/main/java/p/A.java", Set.of()))
        .containsExactly(
            "src/main/java/p/A.java:5: error: cannot find symbol\n"
                + "/abs/src/main/java/p/A.java:7: warning: [deprecation] old");
    assertThat(LayerCheck.errorsIn(out, "src/a.ts", Set.of()))
        .containsExactly("/abs/src/a.ts(1,1): error TS2304: Cannot find name 'x'.");
    assertThat(LayerCheck.errorsIn(out, "rc/a.ts", Set.of())).isEmpty();
    assertThat(
            LayerCheck.errorsIn(
                "/abs/src/main/java/p/A.java:7: warning: [deprecation] old\n",
                "src/main/java/p/A.java",
                Set.of()))
        .isEmpty();
  }

  @Test
  void errorsIn_pendingTestsAndFilesWithoutExtension() {
    String out = "src/a.ts(1,1): error TS2304: Cannot find name 'client'.\n";
    assertThat(LayerCheck.errorsIn(out, "src/a.ts", Set.of("src/__tests__/client.test.ts")))
        .hasSize(1);
    assertThat(LayerCheck.errorsIn(out, "src/a.ts", Set.of("Makefile"))).hasSize(1);
    assertThat(LayerCheck.errorsIn(out, "src/a.ts", Set.of("src/api/client.ts"))).isEmpty();
  }
}

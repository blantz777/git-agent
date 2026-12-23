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

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import net.blantz.gitagent.GitFixture;
import net.blantz.gitagent.config.GitAgentProperties;
import net.blantz.gitagent.git.GitRunner;
import net.blantz.gitagent.tools.AppGenerator.BuildOutcome;
import net.blantz.gitagent.tools.AppGenerator.Spec;
import net.blantz.gitagent.tools.CreateAppTool.AppType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

@DisplayName("AppGenerator text helpers")
class AppGeneratorTextTest {

  @TempDir Path tmp;
  GitAgentProperties props;

  @BeforeEach
  void setUp() {
    props = new GitAgentProperties();
    props.setWorkspace(tmp.resolve("ws").toString());
    props.getCreateApp().setExtraPath("");
  }

  private static Map<String, String> map(String... kv) {
    Map<String, String> m = new LinkedHashMap<>();
    for (int i = 0; i < kv.length; i += 2) {
      m.put(kv[i], kv[i + 1]);
    }
    return m;
  }

  @Nested
  @DisplayName("outlines and file context")
  class Outlines {

    @Test
    @DisplayName("filesContext puts files the hint names first, stems of three or more letters")
    void hintOrder() {
      Map<String, String> files = map("src/ab.ts", "export const ab = 1;", "src/zzz.ts", "x");
      String ctx = FileOutlines.filesContext(files, "none", 10_000, "fix ab here");
      assertThat(ctx.indexOf("=== FILE: src/zzz.ts"))
          .isLessThan(ctx.indexOf("=== FILE: src/ab.ts"));
      String nul = FileOutlines.filesContext(files, "none", 10_000, null);
      assertThat(nul.indexOf("=== FILE: src/zzz.ts"))
          .isLessThan(nul.indexOf("=== FILE: src/ab.ts"));
      Map<String, String> three = map("src/abc.ts", "1", "src/zzz.ts", "2");
      String named = FileOutlines.filesContext(three, "none", 10_000, "abc");
      assertThat(named.indexOf("=== FILE: src/abc.ts"))
          .isLessThan(named.indexOf("=== FILE: src/zzz.ts"));
    }

    @Test
    @DisplayName("codeUnderTest finds files by a whole-word stem of three or more characters")
    void refersTo() {
      Map<String, String> files =
          map(
              "src/test/java/p/T.java",
              "load a.env now; uses Makefile and Ab",
              ".env",
              "K=V",
              "Makefile",
              "all:",
              "src/Ab.ts",
              "ab");
      String ctx = RepairHints.codeUnderTest("src/test/java/p/T.java", files);
      assertThat(ctx)
          .contains("=== FILE: .env ===")
          .contains("=== FILE: Makefile ===")
          .doesNotContain("src/Ab.ts");
    }
  }

  @Nested
  @DisplayName("repair plan lines")
  class RepairLines {

    @Test
    @DisplayName("missingClassLines: classes in the app's packages, numbered")
    void missingClasses() {
      Map<String, String> files =
          map(
              "src/main/java/com/example/shop/web/BarController.java",
              "package com.example.shop.web;\nclass BarController {}",
              "src/main/java/org/other/Ext.java",
              "package org.other;\nclass Ext {}");
      String out =
          "symbol:   class FooService\n  location: class com.example.shop.web.BarController\n"
              + "symbol:   class OtherService\n  location: class org.other.Ext\n"
              + "symbol:   class GoneException\n  location: package com.example.shop.error\n"
              + "symbol:   class Outside\n  location: package org.other\n";
      assertThat(RepairHints.missingClassLines(out, "com.example.shop", files))
          .isEqualTo(
              "\n900. src/main/java/com/example/shop/web/FooService.java — create class FooService"
                  + " in package com.example.shop.web: the build uses it but no file defines it"
                  + "\n901. src/main/java/com/example/shop/error/GoneException.java — create class"
                  + " GoneException in package com.example.shop.error: the build uses it but no"
                  + " file defines it");
      assertThat(RepairHints.missingClassLines(null, "com.example.shop", files)).isEmpty();
      assertThat(RepairHints.missingClassLines(out, null, files)).isEmpty();
      String nullPkg = "symbol:   class Foo\n  location: package null.x\n";
      assertThat(RepairHints.missingClassLines(nullPkg, null, files)).isEmpty();
      Map<String, String> base =
          map("src/main/java/com/example/shop/Bar.java", "package com.example.shop;\nclass Bar {}");
      String exact =
          "symbol:   class FooService\n  location: class com.example.shop.Bar\n"
              + "symbol:   class GoneException\n  location: package com.example.shop\n";
      assertThat(RepairHints.missingClassLines(exact, "com.example.shop", base))
          .isEqualTo(
              "\n900. src/main/java/com/example/shop/FooService.java — create class FooService"
                  + " in package com.example.shop: the build uses it but no file defines it"
                  + "\n901. src/main/java/com/example/shop/GoneException.java — create class"
                  + " GoneException in package com.example.shop: the build uses it but no file"
                  + " defines it");
      assertThat(RepairHints.packageOf("x.Nope", files)).isNull();
      assertThat(RepairHints.packageOf("x.Nope", Map.of())).isNull();
    }

    @Test
    @DisplayName("missingMethodLines: the main class's file only, numbered")
    void missingMethods() {
      Map<String, String> files =
          map(
              "src/main/java/p/Foo.java", "",
              "src/test/java/p/Foo.java", "",
              "src/main/java/p/Bar.java", "",
              "src/main/java/p/Baz.java", "");
      String out =
          "symbol:   method getErrors()\n  location: variable ex of type p.Foo\n"
              + "symbol:   method run(int)\n  location: class p.Baz\n";
      assertThat(RepairHints.missingMethodLines(out, files))
          .isEqualTo(
              "\n980. src/main/java/p/Foo.java — add the method(s) the build calls on this class"
                  + " but it lacks: getErrors() (or, if one doesn't belong here, the caller must"
                  + " change)\n981. src/main/java/p/Baz.java — add the method(s) the build calls"
                  + " on this class but it lacks: run(int) (or, if one doesn't belong here, the"
                  + " caller must change)");
    }

    @Test
    @DisplayName("childrenPropLines skips a location past the file's end")
    void childrenPastEnd() {
      String out =
          "src/App.tsx(2,1): error TS2559: Type '{ children: Element; }' has no properties in"
              + " common with type 'IntrinsicAttributes'.";
      assertThat(RepairHints.childrenPropLines(out, map("src/App.tsx", "<Main>x</Main>")))
          .isEmpty();
    }

    @Test
    @DisplayName("importedFile resolves relative and alias imports only")
    void imported() {
      assertThat(
              RepairHints.importedFile(
                  "src/App.tsx", "import X from 'react';", "X", map("src/react.tsx", "")))
          .isNull();
      assertThat(RepairHints.importedFile("App.tsx", "import X from './X';", "X", map("X.tsx", "")))
          .isEqualTo("X.tsx");
      assertThat(RepairHints.importedFile("src/App.tsx", "const X = 1;", "X", map())).isNull();
      assertThat(
              RepairHints.importedFile(
                  "src/App.tsx", "import X from './X';", "X", map("src/Y.tsx", "")))
          .isNull();
    }

    @Test
    @DisplayName("returnTypeLines: a hook's function only when the value is void")
    void returnTypes() {
      String page =
          "import { useThing } from './useThing';\nconst { load } = useThing();\n"
              + "const x = await load();\n";
      Map<String, String> files = map("src/P.tsx", page, "src/useThing.ts", "");
      String out =
          "src/P.tsx(3,7): error TS2322: Type 'string' is not assignable to type 'number'.";
      assertThat(RepairHints.returnTypeLines(out, files)).isEmpty();
      String unimported = "const x = await load();\n";
      assertThat(
              RepairHints.returnTypeLines(
                  "src/Q.tsx(1,7): error TS2322: Type 'A' is not assignable to type 'B'.",
                  Map.of("src/Q.tsx", unimported)))
          .isEmpty();
    }

    @Test
    @DisplayName("returnTypeLines: a callee whose declared type differs is not named; two are")
    void returnTypeNumbering() {
      String page =
          "import { getA } from './a';\nimport { getB } from './b';\n"
              + "const a = await getA();\nconst b = await getB();\n";
      Map<String, String> files =
          map(
              "src/P.tsx",
              page,
              "src/a.ts",
              "export async function getA(): Promise<A> {",
              "src/b.ts",
              "export async function getB(): Promise<B> {");
      String out =
          "src/P.tsx(3,7): error TS2322: Type 'A' is not assignable to type 'X'.\n"
              + "src/P.tsx(4,7): error TS2322: Type 'B' is not assignable to type 'Y'.";
      assertThat(RepairHints.returnTypeLines(out, files))
          .startsWith("\n980. src/a.ts — getA is declared to return A")
          .contains("\n981. src/b.ts — getB is declared to return B");
      String other = "src/P.tsx(3,7): error TS2322: Type 'C' is not assignable to type 'X'.";
      assertThat(RepairHints.returnTypeLines(other, files)).isEmpty();
    }

    @Test
    @DisplayName("numbered lines count up")
    void numbering() {
      assertThat(
              RepairHints.namedFileLines(
                  "src/a.ts(1,1): error\nsrc/b.ts(2,2): error",
                  map("src/a.ts", "", "src/b.ts", "")))
          .isEqualTo(
              "\n950. src/a.ts — fix the errors the build output reports in this file"
                  + "\n951. src/b.ts — fix the errors the build output reports in this file");
      assertThat(RepairHints.testRepairLines(new LinkedHashSet<>(List.of("A", "B"))))
          .isEqualTo(
              "\n1. A — fix this test to call the code as it is declared"
                  + "\n2. B — fix this test to call the code as it is declared");
      Map<String, String> files =
          map("src/main/java/p/Foo.java", "", "src/main/java/p/Bar.java", "");
      String frames =
          "(at p.Foo.a(Foo.java:3))\n(at p.Gone.b(Gone.java:4))\n(at p.Bar.c(Other.java:5))\n"
              + "(at p.Bar.d(Bar.java:6))";
      assertThat(RepairHints.codeFrameLines(frames, files, 2))
          .isEqualTo(
              "\n3. src/main/java/p/Foo.java — the failing tests stop in this code (Foo.java:3);"
                  + " if what they expect is what the app should do, fix this code, else leave it"
                  + " as it is\n4. src/main/java/p/Bar.java — the failing tests stop in this code"
                  + " (Bar.java:6); if what they expect is what the app should do, fix this code,"
                  + " else leave it as it is");
      assertThat(RepairHints.names("see /x.ts here", "/x.ts")).isFalse();
    }
  }

  @Nested
  @DisplayName("placed")
  class Placed {

    @Test
    @DisplayName("a non-test name under src/test stays a main rules file")
    void testFolderMainName() {
      Set<String> templated = Set.of("src/main/java/p/service/TaskRules.java");
      assertThat(AppGenerator.placed(templated, "src/test/java/p/x/TaskRules.java"))
          .isEqualTo("src/main/java/p/service/TaskRules.java");
    }
  }

  // ── Through an instance ─────────────────────────────────────────────────

  private final AtomicInteger coderCalls = new AtomicInteger();

  private AppGenerator generator(List<String> answers, BuildVerifier verifier) {
    return new AppGenerator(
        new GitRunner(props),
        props,
        verifier,
        GitFixture.model(p -> ""),
        GitFixture.model(
            p -> {
              int i = coderCalls.getAndIncrement();
              return answers.get(Math.min(i, answers.size() - 1));
            }));
  }

  @Nested
  @DisplayName("fixFile and writeFile")
  class Fixing {

    private final Spec backend =
        new Spec("A shop", "shop-api", AppType.BACKEND, 8180, "", "com.example.shop");

    private String fix(String answer) {
      props.getCreateApp().setEditRepairs(true);
      props.getCreateApp().setEditMinLines(1);
      String current = "one\ntwo\nthree\nfour\nfive";
      AppGenerator g = generator(List.of(answer, "SECOND"), new BuildVerifier(props));
      return g.fixFile(backend, "plan", map("notes.txt", current), "notes.txt", "fix it");
    }

    @Test
    @DisplayName("a whole-file answer of at least the share of lines is used")
    void wholeAnswer() {
      assertThat(fix("uno\ndos\ntres")).isEqualTo("uno\ndos\ntres");
      assertThat(coderCalls.get()).isEqualTo(1);
    }

    @Test
    @DisplayName("a shorter answer is rewritten whole by the repair coder")
    void shortAnswerRepairCoder() {
      props.getCreateApp().setEditRepairs(true);
      props.getCreateApp().setEditMinLines(1);
      AtomicInteger repairCalls = new AtomicInteger();
      AppGenerator g =
          new AppGenerator(
              new GitRunner(props),
              props,
              new BuildVerifier(props),
              GitFixture.model(p -> ""),
              GitFixture.model(p -> "CODER"),
              GitFixture.model(p -> repairCalls.getAndIncrement() == 0 ? "uno\ndos" : "REPAIR"),
              GitFixture.model(p -> ""));
      String current = "one\ntwo\nthree\nfour\nfive";
      assertThat(g.fixFile(backend, "plan", map("notes.txt", current), "notes.txt", "fix it"))
          .isEqualTo("REPAIR");
    }

    @Test
    @DisplayName("a shorter answer is rewritten whole")
    void shortAnswer() {
      assertThat(fix("uno\ndos")).isEqualTo("SECOND");
      assertThat(coderCalls.get()).isEqualTo(2);
    }

    @Test
    @DisplayName("without a core, a frontend file's /api paths stay")
    void noCore() {
      String code =
          "import { request } from '@app/core/api/client';\n"
              + "export const x = () => request('/api/items');";
      AppGenerator g = generator(List.of(code), new BuildVerifier(props));
      Spec web = new Spec("A shop", "shop-web", AppType.REACT, 8180, "", "com.example.shop");
      assertThat(g.writeFile(web, "plan", map(), "src/api/x.ts", "write it", null))
          .contains("request('/api/items')");
    }
  }

  // ── pruneOptional ───────────────────────────────────────────────────────

  /** A verifier whose build passes when the build file on disk satisfies a predicate. */
  static final class FakeVerifier extends BuildVerifier {
    final Predicate<String> passes;
    final List<String> builds = new ArrayList<>();

    FakeVerifier(GitAgentProperties props, Predicate<String> passes) {
      super(props);
      this.passes = passes;
    }

    @Override
    public Result run(File treeDir, String command, Duration timeout, Map<String, String> env) {
      String build;
      try {
        build = Files.readString(treeDir.toPath().resolve("build.gradle.kts"));
      } catch (IOException e) {
        throw new UncheckedIOException(e);
      }
      builds.add(build);
      return new Result(passes.test(build) ? Status.PASSED : Status.FAILED, "out");
    }
  }

  private static final String MAIL = "spring-boot-starter-mail";
  private static final String ASPECT = "spring-boot-starter-aspectj";
  private static final String CACHE = "spring-boot-starter-cache";

  private static String buildFile(String... artifacts) {
    StringBuilder sb =
        new StringBuilder("dependencies {\n    " + OptionalDependencies.START + "\n");
    for (String a : artifacts) {
      sb.append("    implementation(\"org.springframework.boot:").append(a).append("\")\n");
    }
    return sb.append("    ").append(OptionalDependencies.END).append("\n}\n").toString();
  }

  @Nested
  @DisplayName("pruneOptional")
  class Prune {

    private final Spec spec =
        new Spec("A shop", "shop-api", AppType.BACKEND, 8180, "", "com.example.shop");
    private final BuildOutcome out =
        new BuildOutcome(
            new BuildVerifier.Result(BuildVerifier.Status.PASSED, "ok"), 1, List.of(), List.of());

    private String prune(FakeVerifier v, Map<String, String> files) {
      File repo = tmp.resolve("repo").toFile();
      repo.mkdirs();
      return generator(List.of(""), v)
          .builds()
          .pruneOptional(spec, repo, "build", files, out)
          .dependencies();
    }

    @Test
    @DisplayName("nothing listed: the outcome as it was, no build")
    void nothingListed() {
      FakeVerifier v = new FakeVerifier(props, b -> true);
      File repo = tmp.toFile();
      AppGenerator g = generator(List.of(""), v);
      assertThat(g.builds().pruneOptional(spec, repo, "build", map(), out)).isSameAs(out);
      assertThat(g.builds().pruneOptional(spec, repo, "build", map("build.gradle.kts", "x"), out))
          .isSameAs(out);
      assertThat(v.builds).isEmpty();
    }

    @Test
    @DisplayName("used dependencies are kept without a build")
    void usedOnly() {
      FakeVerifier v = new FakeVerifier(props, b -> true);
      Map<String, String> files =
          map(
              "build.gradle.kts",
              buildFile(CACHE),
              "src/main/java/p/App.java",
              "@EnableCaching class App {}");
      assertThat(prune(v, files)).isEqualTo("kept " + CACHE + " (the code uses them)");
      assertThat(v.builds).isEmpty();
    }

    @Test
    @DisplayName("unused ones that build without them all go in one build")
    void allRemoved() {
      FakeVerifier v = new FakeVerifier(props, b -> true);
      Map<String, String> files = map("build.gradle.kts", buildFile(MAIL, ASPECT));
      assertThat(prune(v, files))
          .isEqualTo(
              "removed " + MAIL + ", " + ASPECT + " (unused; the build passes without them)");
      assertThat(v.builds).hasSize(1);
      assertThat(files.get("build.gradle.kts")).doesNotContain(MAIL).doesNotContain(ASPECT);
    }

    @Test
    @DisplayName("when the build fails without all, each is tried alone")
    void oneAtATime() {
      FakeVerifier v = new FakeVerifier(props, b -> b.contains(MAIL));
      Map<String, String> files = map("build.gradle.kts", buildFile(MAIL, ASPECT));
      assertThat(prune(v, files))
          .isEqualTo(
              "kept "
                  + MAIL
                  + " (the build fails without them); removed "
                  + ASPECT
                  + " (unused; the build passes without them)");
      assertThat(v.builds).hasSize(3);
    }

    @Test
    @DisplayName("a single candidate that fails is kept after one build")
    void singleNeeded() {
      FakeVerifier v = new FakeVerifier(props, b -> b.contains(MAIL));
      Map<String, String> files = map("build.gradle.kts", buildFile(MAIL));
      assertThat(prune(v, files)).isEqualTo("kept " + MAIL + " (the build fails without them)");
      assertThat(v.builds).hasSize(1);
      assertThat(files.get("build.gradle.kts")).contains(MAIL);
    }
  }
}

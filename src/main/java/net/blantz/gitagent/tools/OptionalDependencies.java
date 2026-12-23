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

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The common libraries a generated backend starts with, just in case, and which of them it uses
 * (git-agent#28).
 *
 * <p>A Spring Boot starter that's missing isn't a compile error: run 83's API compiled, and every
 * context test failed on "No qualifying bean of type RestClient$Builder" (Boot 4 moved it to {@code
 * spring-boot-starter-restclient}); two repair rounds rewrote tests instead. So the backend
 * scaffold lists a few starters that stay inert until code uses them, between the markers below,
 * and once the app builds git-agent takes out those its sources don't use: kept without a build
 * when a source names what the dependency provides, otherwise tried without it and kept out only if
 * the build, tests included, still passes (a starter is used through auto-configuration, not
 * imports, so the context-loading test is what tells).
 */
final class OptionalDependencies {

  /** The line that opens the block in {@code build.gradle.kts}. */
  static final String START = "// git-agent:optional start";

  /** The line that closes it. */
  static final String END = "// git-agent:optional end";

  // A dependency line in the block: implementation("group:artifact[:version]").
  private static final Pattern DEPENDENCY =
      Pattern.compile("^\\s*\\w+\\(\"([\\w.-]+):([\\w.-]+)(?::[^\"]*)?\"\\)");

  // What in the app's Java sources shows each one is used (artifact → pattern).
  private static final Map<String, Pattern> USES =
      Map.of(
          "spring-boot-starter-restclient",
          Pattern.compile("\\bRestClient\\b|\\bRestTemplate(Builder)?\\b"),
          "spring-boot-starter-cache",
          Pattern.compile(
              "@(EnableCaching|Cacheable|CacheEvict|CachePut|Caching)\\b|\\bCacheManager\\b"),
          "spring-boot-starter-aspectj",
          Pattern.compile("@Aspect\\b|\\borg\\.aspectj\\."),
          "spring-boot-starter-mail",
          Pattern.compile("\\b(Java)?MailSender\\b|\\bSimpleMailMessage\\b|\\bjakarta\\.mail\\."),
          "commons-lang3",
          Pattern.compile("\\borg\\.apache\\.commons\\.lang3\\."));

  // A bean Spring couldn't find, and the starter (in the block or not) that provides it.
  private static final Pattern MISSING_BEAN =
      Pattern.compile("No qualifying bean of type '([\\w.$]+)'");

  // The line that opens the build's top-level dependencies block.
  private static final Pattern DEPENDENCIES_BLOCK = Pattern.compile("(?m)^dependencies \\{\\n");

  private static final Map<String, String> PROVIDERS =
      Map.of(
          "org.springframework.web.client.RestClient$Builder",
          "spring-boot-starter-restclient",
          "org.springframework.boot.restclient.RestTemplateBuilder",
          "spring-boot-starter-restclient",
          "org.springframework.web.reactive.function.client.WebClient$Builder",
          "spring-boot-starter-webclient",
          "org.springframework.mail.javamail.JavaMailSender",
          "spring-boot-starter-mail",
          "org.springframework.mail.MailSender",
          "spring-boot-starter-mail",
          "org.springframework.cache.CacheManager",
          "spring-boot-starter-cache");

  private OptionalDependencies() {}

  /**
   * Returns the block's dependencies, each artifact with its whole line.
   *
   * @param build the content of {@code build.gradle.kts}
   * @return artifact → line, in order; empty without a block
   */
  static Map<String, String> listed(String build) {
    Map<String, String> out = new LinkedHashMap<>();
    boolean inside = false;
    for (String line : build.split("\n", -1)) {
      String t = line.strip();
      if (t.startsWith(START)) {
        inside = true;
      } else if (t.startsWith(END)) {
        inside = false;
      } else if (inside) {
        Matcher m = DEPENDENCY.matcher(line);
        if (m.find()) {
          out.put(m.group(2), line);
        }
      }
    }
    return out;
  }

  /**
   * Returns whether the app's Java sources (tests left out) name what a dependency provides.
   *
   * @param artifact the dependency's artifact id
   * @param files the app's files, path → content
   * @return {@code true} when used; {@code false} when no source shows it, or it has no pattern
   */
  static boolean used(String artifact, Map<String, String> files) {
    Pattern p = USES.get(artifact);
    return p != null
        && files.entrySet().stream()
            .filter(e -> e.getKey().startsWith("src/main/") && e.getKey().endsWith(".java"))
            .anyMatch(e -> p.matcher(e.getValue()).find());
  }

  /**
   * Returns the build file without the given dependency lines.
   *
   * @param build the content of {@code build.gradle.kts}
   * @param lines the lines to remove (as {@link #listed} returned them)
   * @return the content without them
   */
  static String without(String build, List<String> lines) {
    List<String> out = new ArrayList<>();
    for (String line : build.split("\n", -1)) {
      if (!lines.contains(line)) {
        out.add(line);
      }
    }
    return String.join("\n", out);
  }

  /**
   * Adds the starter a failed context needs: "No qualifying bean of type X" for a bean a known
   * starter provides, when the build file lacks it (a pruned app that later uses it, or one outside
   * the block). A model-free repair: the repair rounds took this error for a test problem.
   *
   * @param buildOutput the failed build's output
   * @param files the app's files, with {@code build.gradle.kts}; updated
   * @return the changed files and a note per starter added
   */
  static ImportFixer.Fixes missingStarters(String buildOutput, Map<String, String> files) {
    String build = files.get("build.gradle.kts");
    if (build == null) {
      return new ImportFixer.Fixes(Map.of(), List.of());
    }
    List<String> notes = new ArrayList<>();
    Matcher m = MISSING_BEAN.matcher(buildOutput);
    while (m.find()) {
      String artifact = PROVIDERS.get(m.group(1));
      if (artifact == null || build.contains(":" + artifact + "\"")) {
        continue;
      }
      String line = "    implementation(\"org.springframework.boot:" + artifact + "\")";
      Matcher block = DEPENDENCIES_BLOCK.matcher(build);
      if (!block.find()) {
        continue;
      }
      int insert = block.end();
      build = build.substring(0, insert) + line + "\n" + build.substring(insert);
      notes.add(
          "added " + artifact + " to build.gradle.kts: the context had no " + m.group(1) + " bean");
    }
    if (notes.isEmpty()) {
      return new ImportFixer.Fixes(Map.of(), List.of());
    }
    files.put("build.gradle.kts", build);
    return new ImportFixer.Fixes(Map.of("build.gradle.kts", build), notes);
  }
}

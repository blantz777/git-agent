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

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Moves a backend create_app generated on Spring Boot 3 to Boot 4, without a model: enhance_app
 * runs it before an enhancement, builds the result, and keeps it only if that build passes (else
 * the app is enhanced on Boot 3 as before). It covers what the generated apps use: the build file's
 * plugin version and starters, springdoc's Boot 4 line, the test slices' new packages,
 * {@code @MockBean}, and Jackson 3's packages ({@code tools.jackson}; the annotations stay in
 * {@code com.fasterxml.jackson.annotation}).
 */
final class BootMigration {

  /** springdoc's line for Boot 4 (3.x; 2.x is built on Boot 3). */
  static final String SPRINGDOC_VERSION = "3.2.1";

  private static final Pattern BOOT_PLUGIN =
      Pattern.compile("(id\\(\"org\\.springframework\\.boot\"\\)\\s*version\\s*\")[^\"]+(\")");

  private static final Pattern SPRINGDOC =
      Pattern.compile("(org\\.springdoc:springdoc-openapi-starter-[\\w-]+:)[^\"]+");

  private static final Pattern TEST_STARTER =
      Pattern.compile(
          "(?m)^([ \\t]*)testImplementation\\(\"org\\.springframework\\.boot:"
              + "spring-boot-starter-test\"\\)[ \\t]*$");

  private static final Pattern JAVA_TIME_SETUP =
      Pattern.compile(
          "\\s*\\.(?:registerModule|addModule)\\(new JavaTimeModule\\(\\)\\)"
              + "|\\s*\\.disable\\(SerializationFeature\\.WRITE_DATES_AS_TIMESTAMPS\\)");

  // Old package → new package of the test annotations the generated apps use.
  private static final Map<String, String> MOVED =
      Map.of(
          "org.springframework.boot.test.autoconfigure.web.servlet.",
          "org.springframework.boot.webmvc.test.autoconfigure.",
          "org.springframework.boot.test.autoconfigure.orm.jpa.",
          "org.springframework.boot.data.jpa.test.autoconfigure.");

  private BootMigration() {}

  /**
   * The migrated files of a Boot 3 backend, or none when it isn't one (no Kotlin DSL build file, or
   * already on Boot 4).
   *
   * @param files the app's files, by path
   * @param bootVersion the Boot 4 version to move to
   * @return path → new content, only the files that change
   */
  static Map<String, String> migrate(Map<String, String> files, String bootVersion) {
    Map<String, String> changed = new LinkedHashMap<>();
    String build = files.get("build.gradle.kts");
    String current = AppGenerator.bootVersion(files, null);
    if (build == null
        || current == null
        || AppGenerator.isBoot4(current)
        || !AppGenerator.isBoot4(bootVersion)) {
      return changed;
    }
    changed.put("build.gradle.kts", buildFile(build, bootVersion));
    files.forEach(
        (path, content) -> {
          if (path.endsWith(".java") && content != null) {
            String fixed = java(content);
            if (!fixed.equals(content)) {
              changed.put(path, fixed);
            }
          }
        });
    return changed;
  }

  /**
   * The build file on Boot 4: the plugin version, {@code spring-boot-starter-webmvc}, springdoc
   * 3.x, and the test starters for the slices the app has (Boot 4 split them into modules).
   *
   * @param build the Boot 3 {@code build.gradle.kts}
   * @param bootVersion the Boot 4 version
   * @return the new content
   */
  static String buildFile(String build, String bootVersion) {
    String b = BOOT_PLUGIN.matcher(build).replaceFirst("$1" + bootVersion + "$2");
    b =
        b.replace(
            "\"org.springframework.boot:spring-boot-starter-web\"",
            "\"org.springframework.boot:spring-boot-starter-webmvc\"");
    b = SPRINGDOC.matcher(b).replaceAll("$1" + SPRINGDOC_VERSION);
    Matcher m = TEST_STARTER.matcher(b);
    if (m.find()) {
      String indent = m.group(1);
      StringBuilder tests = new StringBuilder();
      tests
          .append(indent)
          .append(
              "testImplementation(\"org.springframework.boot:spring-boot-starter-webmvc-test\")");
      if (b.contains("spring-boot-starter-data-jpa\"")) {
        tests
            .append('\n')
            .append(indent)
            .append(
                "testImplementation(\"org.springframework.boot:spring-boot-starter-data-jpa-test\")");
      }
      b = b.substring(0, m.start()) + tests + b.substring(m.end());
    }
    return b;
  }

  /**
   * A Java file on Boot 4: the test slices' packages, {@code @MockitoBean}, Jackson 3.
   *
   * @param content the file
   * @return the new content
   */
  static String java(String content) {
    String c = content;
    for (Map.Entry<String, String> e : MOVED.entrySet()) {
      c = c.replace(e.getKey(), e.getValue());
    }
    for (List<String> r :
        List.of(
            List.of(
                "org.springframework.boot.test.mock.mockito.MockBean",
                "org.springframework.test.context.bean.override.mockito.MockitoBean"),
            List.of(
                "org.springframework.boot.test.mock.mockito.SpyBean",
                "org.springframework.test.context.bean.override.mockito.MockitoSpyBean"),
            List.of(
                "com.fasterxml.jackson.core.JsonProcessingException",
                "tools.jackson.core.JacksonException"))) {
      c = c.replace(r.get(0), r.get(1));
    }
    c =
        c.replaceAll("@MockBean\\b", "@MockitoBean")
            .replaceAll("@SpyBean\\b", "@MockitoSpyBean")
            .replaceAll("\\bJsonProcessingException\\b", "JacksonException")
            .replaceAll(
                "(?m)^import (static )?com\\.fasterxml\\.jackson\\.(databind|core)\\.",
                "import $1tools.jackson.$2.");
    // Jackson 3 reads and writes java.time as ISO strings by itself, and its ObjectMapper is
    // immutable (no registerModule/disable): drop the Jackson 2 date setup the models wrote.
    c = JAVA_TIME_SETUP.matcher(c).replaceAll("");
    for (String type :
        List.of(
            "com.fasterxml.jackson.datatype.jsr310.JavaTimeModule",
            "tools.jackson.databind.SerializationFeature")) {
      String simple = type.substring(type.lastIndexOf('.') + 1);
      String imp = "import " + type + ";\n";
      String without = c.replace(imp, "");
      if (!without.contains(simple)) {
        c = without;
      }
    }
    return c;
  }
}

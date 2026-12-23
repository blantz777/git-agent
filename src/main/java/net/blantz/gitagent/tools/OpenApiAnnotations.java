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

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Adds the OpenAPI annotations springdoc documents a generated API with (git-agent#3), without a
 * model: {@code @Tag} on a {@code @RestController} class, and on each mapping method that has none,
 * an {@code @Operation} with a summary from the method's name (the CRUD verbs name their resource:
 * "List owners", "Get an owner") and, for a path with {@code {id}}, an {@code @ApiResponse} for
 * 404. The templated controllers and the coder's get the same treatment; what is already there
 * stays, and annotating twice changes nothing.
 */
final class OpenApiAnnotations {

  private static final String OPERATION = "io.swagger.v3.oas.annotations.Operation";
  private static final String API_RESPONSE = "io.swagger.v3.oas.annotations.responses.ApiResponse";
  private static final String TAG = "io.swagger.v3.oas.annotations.tags.Tag";

  private static final Pattern CLASS_NAME = Pattern.compile("\\bclass\\s+(\\w+)");
  private static final Pattern MAPPING =
      Pattern.compile("^(\\s+)@(Get|Post|Put|Patch|Delete)Mapping\\b(.*)$");
  private static final Pattern METHOD_NAME = Pattern.compile("(\\w+)\\s*\\(");

  /** The build files that say whether a repo uses springdoc. */
  private static final List<String> BUILD_FILES =
      List.of("build.gradle.kts", "build.gradle", "pom.xml");

  private OpenApiAnnotations() {}

  /**
   * A Java file a write-back tool or PR revision wrote, annotated when its repo uses springdoc
   * (git-agent#3: "the other routines keep the annotations in place"). A repo without springdoc is
   * left alone: the annotations wouldn't compile there.
   *
   * @param tree the repo's working tree
   * @param path the file's path in the repo
   * @param content the file's new content
   * @return the content, annotated if it is a controller of a springdoc API
   */
  static String documented(File tree, String path, String content) {
    return path.endsWith(".java") && usesSpringdoc(tree) ? annotate(content) : content;
  }

  // Whether a build file at the repo's root names springdoc.
  static boolean usesSpringdoc(File tree) {
    for (String name : BUILD_FILES) {
      File build = new File(tree, name);
      try {
        if (build.isFile() && Files.readString(build.toPath()).contains("springdoc")) {
          return true;
        }
      } catch (IOException e) {
        return false;
      }
    }
    return false;
  }

  /**
   * A Java source with its controller's OpenAPI annotations added.
   *
   * @param source the file
   * @return the file, annotated; unchanged when it isn't a {@code @RestController}
   */
  static String annotate(String source) {
    if (!source.contains("@RestController")) {
      return source;
    }
    Matcher cls = CLASS_NAME.matcher(source);
    String resource = cls.find() ? cls.group(1).replaceFirst("Controller$", "") : "Api";
    List<String> lines = new ArrayList<>(source.lines().toList());
    boolean changed = false;
    if (!source.contains("@Tag(")) {
      for (int i = 0; i < lines.size(); i++) {
        if (lines.get(i).strip().startsWith("@RestController")) {
          lines.add(i + 1, "@Tag(name = \"" + DomainModel.words(resource) + "\")");
          changed = true;
          break;
        }
      }
    }
    int i = 0;
    while (i < lines.size()) {
      Matcher m = MAPPING.matcher(lines.get(i));
      if (!m.matches() || annotatedAbove(lines, i)) {
        i++;
        continue;
      }
      String indent = m.group(1);
      String method = methodName(lines, i);
      List<String> added = new ArrayList<>();
      added.add(indent + "@Operation(summary = \"" + summary(method, resource) + "\")");
      if (m.group(3).contains("{id}")) {
        added.add(
            indent
                + "@ApiResponse(responseCode = \"404\", description = \"No such "
                + DomainModel.words(resource).toLowerCase(Locale.ROOT)
                + "\")");
      }
      lines.addAll(i, added);
      i += added.size() + 1;
      changed = true;
    }
    if (!changed) {
      return source;
    }
    String text = String.join("\n", lines) + (source.endsWith("\n") ? "\n" : "");
    return withImports(text);
  }

  // Whether the method's annotations, above this mapping, already have an @Operation. An
  // annotation can span lines (run 84's "@Operation(summary = ..., responses = {...})" ended in
  // "})"), so the walk goes up to the previous member's end, a comment's end or a blank line,
  // not just through lines that start with "@".
  private static boolean annotatedAbove(List<String> lines, int mapping) {
    for (int j = mapping - 1; j >= 0 && !endsMember(lines.get(j).strip()); j--) {
      if (lines.get(j).strip().startsWith("@Operation")) {
        return true;
      }
    }
    for (int j = mapping + 1; j < lines.size() && lines.get(j).strip().startsWith("@"); j++) {
      if (lines.get(j).strip().startsWith("@Operation")) {
        return true;
      }
    }
    return false;
  }

  // A line above a method's annotations that ends what comes before them: a blank line, a
  // statement or field, a member's closing brace (alone, or a one-line method's), or a comment.
  private static boolean endsMember(String line) {
    return line.isEmpty()
        || line.endsWith(";")
        || "}".equals(line)
        || line.endsWith("}") && !line.startsWith("@") && line.contains(")")
        || line.endsWith("*/")
        || line.startsWith("//");
  }

  // The method a mapping annotates: the first line after its annotations.
  private static String methodName(List<String> lines, int mapping) {
    for (int j = mapping + 1; j < lines.size(); j++) {
      String line = lines.get(j).strip();
      if (!line.startsWith("@") && !line.isEmpty()) {
        Matcher m = METHOD_NAME.matcher(line);
        return m.find() ? m.group(1) : "call";
      }
    }
    return "call";
  }

  // "list" + Owner → "List owners"; "get" → "Get an owner"; otherwise the name in words.
  private static String summary(String method, String resource) {
    String one = DomainModel.words(resource).toLowerCase(Locale.ROOT);
    String article = one.matches("[aeiou].*") ? "an " : "a ";
    return switch (method) {
      case "list", "listAll", "all" ->
          "all".equals(method)
              ? "All"
              : "List " + DomainModel.words(DomainModel.plural(resource)).toLowerCase(Locale.ROOT);
      case "get", "create", "update", "delete" ->
          Character.toUpperCase(method.charAt(0)) + method.substring(1) + " " + article + one;
      default -> DomainModel.words(method);
    };
  }

  // The three imports, each once, after the package line (or at the top).
  private static String withImports(String text) {
    StringBuilder imports = new StringBuilder();
    for (String type : List.of(OPERATION, API_RESPONSE, TAG)) {
      String line = "import " + type + ";";
      if (!text.contains(line)) {
        imports.append(line).append('\n');
      }
    }
    if (imports.isEmpty()) {
      return text;
    }
    Matcher pkg = Pattern.compile("(?m)^package [\\w.]+;\\n").matcher(text);
    if (pkg.find()) {
      return text.substring(0, pkg.end()) + "\n" + imports + text.substring(pkg.end());
    }
    return imports + "\n" + text;
  }
}

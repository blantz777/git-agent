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
package com.lantz.gitagent.tools;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Compiles an app after each layer of its files is written (types, then API clients and hooks, then
 * components, then pages; entities, then repositories, services, controllers, then tests) and
 * repairs that layer before the next is written. Until run 24 every file was written before the
 * first build, so one wrong signature early on was copied into every file that used it, and the
 * repair rounds faced dozens of errors at once. Checked layer by layer, later files are written
 * against code that compiles, and each repair is small.
 *
 * <p>The work itself (compiling, the fixes without a model, the coder) comes in through {@link
 * Steps}, so this class holds only the order of things.
 */
final class LayerCheck {

  /** At most this many files are rewritten in one attempt. */
  static final int MAX_FILES = 5;

  /** What a layer check does to the app. */
  interface Steps {

    /**
     * Compiles the app as written so far.
     *
     * @return the compiler's output; no error lines when it compiles
     */
    String compile();

    /**
     * Applies the fixes that need no model, saving what they change.
     *
     * @param output the compiler's output
     * @return what changed
     */
    ImportFixer.Fixes fixWithoutModel(String output);

    /**
     * Asks the coder for a corrected file. Saves nothing.
     *
     * @param path the file
     * @param errors its compiler errors
     * @return the new content, or blank for none
     */
    String rewrite(String path, String errors);

    /**
     * Saves a file (in memory and on disk).
     *
     * @param path the file
     * @param content its content
     */
    void save(String path, String content);
  }

  /**
   * How a layer check went.
   *
   * @param before the layer's errors at first
   * @param after its errors at the end
   * @param notes one line for the report when there were errors
   */
  record Outcome(int before, int after, List<String> notes) {}

  private LayerCheck() {}

  /**
   * Compiles, then repairs the layer's errors, at most {@code attempts} times: the fixes without a
   * model first, then a rewrite of each file with errors, kept only if the layer doesn't get worse.
   *
   * @param label the layer's name, for the report
   * @param layer the layer's files
   * @param pending files planned but not written yet (errors about them don't count)
   * @param files the app's files
   * @param steps compiling, fixing and rewriting
   * @param attempts the most repair attempts
   * @return how it went
   */
  static Outcome check(
      String label,
      List<String> layer,
      Set<String> pending,
      Map<String, String> files,
      Steps steps,
      int attempts) {
    String output = steps.compile();
    int before = count(output, layer, pending);
    int errors = before;
    List<String> details = new ArrayList<>();
    for (int attempt = 0; attempt < attempts && errors > 0; attempt++) {
      ImportFixer.Fixes fixes = steps.fixWithoutModel(output);
      if (!fixes.changed().isEmpty()) {
        details.addAll(fixes.notes());
        output = steps.compile();
        errors = count(output, layer, pending);
        if (errors == 0) {
          break;
        }
      }
      Map<String, String> saved = new LinkedHashMap<>();
      for (String path : withErrors(output, layer, pending)) {
        String content = steps.rewrite(path, String.join("\n", errorsIn(output, path, pending)));
        if (content != null && !content.isBlank()) {
          saved.put(path, files.get(path));
          steps.save(path, content);
        }
      }
      if (saved.isEmpty()) {
        continue;
      }
      String next = steps.compile();
      int nextErrors = count(next, layer, pending);
      if (nextErrors > errors) {
        saved.forEach(steps::save);
        if (!details.contains(WORSE)) {
          details.add(WORSE);
        }
      } else {
        output = next;
        errors = nextErrors;
        details.add("rewrote " + String.join(", ", saved.keySet()));
      }
    }
    List<String> notes = new ArrayList<>();
    if (before > 0) {
      notes.add(
          label
              + ": "
              + before
              + (before == 1 ? " error" : " errors")
              + " → "
              + errors
              + (details.isEmpty() ? "" : " (" + String.join("; ", details) + ")"));
    }
    return new Outcome(before, errors, notes);
  }

  private static final String WORSE = "rewrites made it worse; undone";

  // A javac error line "/abs/src/main/java/p/A.java:5: error: …"; tsc's "src/a.ts(3,1): error …".
  private static final Pattern ERROR_START =
      Pattern.compile("^\\S+(?:\\.java:\\d+|\\(\\d+,\\d+\\)): error\\b.*");

  /**
   * The compiler's errors for one file: each tsc line, or each javac error with the lines that
   * follow it (the source line, the caret, symbol and location), minus those naming a planned file
   * not written yet.
   *
   * @param output the compiler's output
   * @param path the file
   * @param pending files planned but not written yet
   * @return the file's errors, each one string
   */
  static List<String> errorsIn(String output, String path, Set<String> pending) {
    List<String> errors = new ArrayList<>();
    if (output == null) {
      return errors;
    }
    List<String> lines = output.lines().toList();
    int i = 0;
    while (i < lines.size()) {
      String line = lines.get(i++);
      if (!ERROR_START.matcher(line).matches() || !reportsOn(line, path)) {
        continue;
      }
      StringBuilder error = new StringBuilder(line);
      while (i < lines.size()
          && !ERROR_START.matcher(lines.get(i)).matches()
          && !lines.get(i).matches("\\d+ errors?|\\d+ warnings?")) {
        error.append('\n').append(lines.get(i++));
      }
      String text = error.toString();
      if (pending.stream().noneMatch(p -> names(text, p))) {
        errors.add(text);
      }
    }
    return errors;
  }

  private static boolean reportsOn(String line, String path) {
    return line.startsWith(path + "(")
        || line.startsWith(path + ":")
        || line.contains("/" + path + "(")
        || line.contains("/" + path + ":");
  }

  // Whether an error is about a pending file: its message (not its location) names the file's
  // stem as a word. App code never refers to a test, so a pending test never counts.
  private static boolean names(String error, String pendingPath) {
    if (AppGenerator.isTestFile(pendingPath)) {
      return false;
    }
    // Every error starts with its location then ": error" (ERROR_START).
    String message = error.substring(error.indexOf(": error"));
    String name = pendingPath.substring(pendingPath.lastIndexOf('/') + 1);
    String stem = name.contains(".") ? name.substring(0, name.indexOf('.')) : name;
    return Pattern.compile("\\b" + Pattern.quote(stem) + "\\b").matcher(message).find();
  }

  private static int count(String output, List<String> layer, Set<String> pending) {
    return layer.stream().mapToInt(p -> errorsIn(output, p, pending).size()).sum();
  }

  private static List<String> withErrors(String output, List<String> layer, Set<String> pending) {
    return layer.stream()
        .filter(p -> !errorsIn(output, p, pending).isEmpty())
        .limit(MAX_FILES)
        .toList();
  }
}

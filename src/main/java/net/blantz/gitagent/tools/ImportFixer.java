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
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Corrects Java imports of a class from the wrong package, without a model call. When javac reports
 * an {@code import a.b.C;} it can't find, the class {@code C} is looked up in the app's own sources
 * and its test compile classpath; if exactly one package has it, the import line is rewritten. In
 * run 7 the API's last error was {@code import
 * org.springframework.test.context.junit.jupiter.MockitoExtension;} (the class is in {@code
 * org.mockito.junit.jupiter}), which a repair round with the code under test couldn't fix.
 */
class ImportFixer {

  private static final Logger log = LoggerFactory.getLogger(ImportFixer.class);

  // javac: "Foo.java:14: error: cannot find symbol" or "error: package a.b does not exist",
  // then the source line "import a.b.C;".
  private static final Pattern BAD_IMPORT =
      Pattern.compile(
          "(\\S+\\.java):\\d+: error: (?:cannot find symbol|package [\\w.]+ does not exist)\\s*\\R"
              + "\\s*import\\s+([\\w.]+)\\.([A-Z]\\w*)\\s*;");

  private final Function<File, List<File>> classpath;

  /**
   * Creates the fixer.
   *
   * @param classpath the repo's test compile classpath (jars and class folders), or an empty list
   */
  ImportFixer(Function<File, List<File>> classpath) {
    this.classpath = classpath;
  }

  /**
   * A wrong import javac reported.
   *
   * @param path the repo-relative file
   * @param pkg the package imported from
   * @param name the class's simple name
   */
  record BadImport(String path, String pkg, String name) {}

  /**
   * Reads the wrong imports from a build's output.
   *
   * @param buildOutput the failed build's output
   * @param files the project's files (repo-relative paths), to map javac's absolute paths
   * @return the wrong imports, each once
   */
  static List<BadImport> badImports(String buildOutput, Map<String, String> files) {
    Set<BadImport> found = new LinkedHashSet<>();
    if (buildOutput == null) {
      return List.of();
    }
    Matcher m = BAD_IMPORT.matcher(buildOutput);
    while (m.find()) {
      String abs = m.group(1);
      for (String path : files.keySet()) {
        if (abs.equals(path) || abs.endsWith("/" + path)) {
          found.add(new BadImport(path, m.group(2), m.group(3)));
        }
      }
    }
    return new ArrayList<>(found);
  }

  /**
   * Rewrites each wrong import whose class is in exactly one other package.
   *
   * @param buildOutput the failed build's output
   * @param files the project's files; changed files are updated here
   * @param repoDir the repo root, for the classpath
   * @param javaPackage the app's package (its imports only move within it), or {@code null}
   * @return the changed files (path → new content) and, per fix, a note {@code "a.b.C → x.y.C"}
   */
  Fixes fix(String buildOutput, Map<String, String> files, File repoDir, String javaPackage) {
    Fixes wrong = wrongImports(buildOutput, files, repoDir, javaPackage);
    Fixes missing = missingImports(buildOutput, files, repoDir);
    Map<String, String> changed = new LinkedHashMap<>(wrong.changed());
    changed.putAll(missing.changed());
    List<String> notes = new ArrayList<>(wrong.notes());
    notes.addAll(missing.notes());
    return new Fixes(changed, notes);
  }

  // javac: "Foo.java:32: error: cannot find symbol", the source line, the caret, then
  // "symbol:   class Bar" (or "variable Optional" for Optional.of) and "location: class Foo". A
  // class used in an annotation on the class itself has no location line (run 103:
  // "@ExtendWith(MockitoExtension.class)", the API's one error, which two repair rounds missed).
  private static final Pattern MISSING =
      Pattern.compile(
          "(\\S+\\.java):\\d+: error: cannot find symbol\\R[^\\n]*\\R[^\\n]*\\R\\s*symbol:\\s+"
              + "(?:class|variable) ([A-Z]\\w*[a-z]\\w*)[ \\t]*"
              + "(?:\\R\\s*location: (?:class|interface|enum|record) |\\R(?![ \\t]*location:)|\\z)");

  /** JDK packages a class used without an import is looked for in. */
  static final List<String> JDK_PACKAGES =
      List.of(
          "java.util",
          "java.time",
          "java.math",
          "java.util.stream",
          "java.util.function",
          "java.util.concurrent",
          "java.io",
          "java.nio.file",
          "java.net");

  /**
   * Adds the import a class used without one needs: one of the app's own classes if exactly one has
   * that name, else a class of {@link #JDK_PACKAGES}, else the one library class of that name (run
   * 21: a service test lacked the imports of {@code Optional}, two repositories and {@code
   * ResponseStatusException}, and rounds created a {@code ResponseStatusException} class instead).
   *
   * @param buildOutput the failed build's output
   * @param files the project's files; changed files are updated here
   * @param repoDir the repo, for its classpath
   * @return the changed files and a note per import
   */
  Fixes missingImports(String buildOutput, Map<String, String> files, File repoDir) {
    Map<String, String> changed = new LinkedHashMap<>();
    List<String> notes = new ArrayList<>();
    Map<String, Set<String>> wanted = new LinkedHashMap<>();
    Matcher m = MISSING.matcher(buildOutput == null ? "" : buildOutput);
    while (m.find()) {
      for (String path : files.keySet()) {
        if (m.group(1).equals(path) || m.group(1).endsWith("/" + path)) {
          wanted.computeIfAbsent(path, k -> new LinkedHashSet<>()).add(m.group(2));
        }
      }
    }
    if (wanted.isEmpty()) {
      return new Fixes(changed, notes);
    }
    List<BadImport> names = new ArrayList<>();
    wanted.forEach((path, set) -> set.forEach(n -> names.add(new BadImport(path, "", n))));
    Map<String, Set<String>> app = index(names, files, List.of());
    Map<String, Set<String>> libraries = null;
    for (Map.Entry<String, Set<String>> w : wanted.entrySet()) {
      String content = files.get(w.getKey());
      if (content == null) {
        continue;
      }
      String own = packageOf(content);
      List<String> imports = new ArrayList<>();
      for (String name : w.getValue()) {
        if (Pattern.compile("(?m)^import\\s+[\\w.]+\\." + name + "\\s*;").matcher(content).find()) {
          continue;
        }
        Set<String> pkgs = new LinkedHashSet<>(app.getOrDefault(name, Set.of()));
        pkgs.remove(own);
        String pkg = pkgs.size() == 1 ? pkgs.iterator().next() : null;
        if (pkgs.isEmpty()) {
          pkg = jdkPackage(name);
          if (pkg == null) {
            if (libraries == null) {
              libraries = index(names, Map.of(), classpath.apply(repoDir));
            }
            pkg = pick(libraries.getOrDefault(name, Set.of()));
          }
        }
        if (pkg != null) {
          imports.add("import " + pkg + "." + name + ";");
        }
      }
      if (imports.isEmpty()) {
        continue;
      }
      String fixed = withImports(content, imports);
      files.put(w.getKey(), fixed);
      changed.put(w.getKey(), fixed);
      notes.add(w.getKey() + ": added " + String.join(" ", imports));
    }
    return new Fixes(changed, notes);
  }

  // The one JDK_PACKAGES package with a public class of that name, or null.
  static @Nullable String jdkPackage(String name) {
    String found = null;
    for (String pkg : JDK_PACKAGES) {
      try {
        Class.forName(pkg + "." + name, false, ClassLoader.getPlatformClassLoader());
        if (found != null) {
          return null;
        }
        found = pkg;
      } catch (ClassNotFoundException | LinkageError e) {
        // not in this package
      }
    }
    return found;
  }

  private static final Pattern PACKAGE = Pattern.compile("(?m)^package\\s+([\\w.]+)\\s*;");

  private static String packageOf(String content) {
    Matcher p = PACKAGE.matcher(content);
    return p.find() ? p.group(1) : "";
  }

  // The imports after the last import line, else after the package line.
  static String withImports(String content, List<String> imports) {
    Matcher last = Pattern.compile("(?m)^import\\s[^\\n]*;[ \\t]*$").matcher(content);
    int at = -1;
    while (last.find()) {
      at = last.end();
    }
    String block = String.join("\n", imports);
    if (at >= 0) {
      return content.substring(0, at) + "\n" + block + content.substring(at);
    }
    Matcher p = PACKAGE.matcher(content);
    if (p.find()) {
      return content.substring(0, p.end()) + "\n\n" + block + content.substring(p.end());
    }
    return block + "\n\n" + content;
  }

  private Fixes wrongImports(
      String buildOutput, Map<String, String> files, File repoDir, String javaPackage) {
    List<BadImport> bad = badImports(buildOutput, files);
    Map<String, String> changed = new LinkedHashMap<>();
    List<String> notes = new ArrayList<>();
    if (bad.isEmpty()) {
      return new Fixes(changed, notes);
    }
    Map<String, Set<String>> index = index(bad, files, classpath.apply(repoDir));
    for (BadImport b : bad) {
      Set<String> pkgs = new LinkedHashSet<>(index.getOrDefault(b.name(), Set.of()));
      pkgs.remove(b.pkg());
      if (javaPackage != null && inPackage(b.pkg(), javaPackage)) {
        // An import from the app's own package means a class of the app: only another of the
        // app's packages may replace it, never a library class of the same name (run 10 turned
        // exception.EntityNotFoundException into jakarta.persistence.EntityNotFoundException).
        // With none, the class gets created (missing-class lines).
        pkgs.removeIf(p -> !inPackage(p, javaPackage));
      }
      String pkg = pick(pkgs);
      if (pkg == null) {
        log.info("ImportFixer: {}.{} in {}: candidates {}", b.pkg(), b.name(), b.path(), pkgs);
        continue;
      }
      String content = changed.getOrDefault(b.path(), files.get(b.path()));
      String wrong = "import " + b.pkg() + "." + b.name() + ";";
      if (content == null || !content.contains(wrong)) {
        continue;
      }
      changed.put(b.path(), content.replace(wrong, "import " + pkg + "." + b.name() + ";"));
      notes.add(b.path() + ": " + b.pkg() + "." + b.name() + " → " + pkg + "." + b.name());
    }
    files.putAll(changed);
    return new Fixes(changed, notes);
  }

  /**
   * The result of {@link #fix}.
   *
   * @param changed path → new content
   * @param notes one line per corrected import
   */
  record Fixes(Map<String, String> changed, List<String> notes) {}

  private static boolean inPackage(String pkg, String javaPackage) {
    return pkg.equals(javaPackage) || pkg.startsWith(javaPackage + ".");
  }

  /** One package; or, if several, the only one that isn't internal or shaded. */
  static @Nullable String pick(Set<String> pkgs) {
    if (pkgs.size() == 1) {
      return pkgs.iterator().next();
    }
    List<String> plain =
        pkgs.stream()
            .filter(p -> !p.contains(".internal") && !p.contains(".shaded") && !p.contains(".impl"))
            .toList();
    return plain.size() == 1 ? plain.get(0) : null;
  }

  /**
   * The packages holding each wanted simple name: the app's own Java files, then the classpath.
   *
   * @param bad the wrong imports
   * @param files the project's files
   * @param cp jars and class folders
   * @return simple name → packages
   */
  static Map<String, Set<String>> index(
      List<BadImport> bad, Map<String, String> files, List<File> cp) {
    Set<String> wanted = new LinkedHashSet<>();
    bad.forEach(b -> wanted.add(b.name()));
    Map<String, Set<String>> index = new LinkedHashMap<>();
    for (String path : files.keySet()) {
      int java = path.indexOf("/java/");
      if (java >= 0 && path.endsWith(".java")) {
        add(index, wanted, path.substring(java + "/java/".length(), path.length() - 5));
      }
    }
    for (File f : cp) {
      if (f.isFile() && f.getName().endsWith(".jar")) {
        try (ZipFile zip = new ZipFile(f)) {
          Enumeration<? extends ZipEntry> entries = zip.entries();
          while (entries.hasMoreElements()) {
            String name = entries.nextElement().getName();
            if (name.endsWith(".class") && !name.startsWith("META-INF/")) {
              add(index, wanted, name.substring(0, name.length() - 6));
            }
          }
        } catch (IOException e) {
          log.debug("ImportFixer: can't read {}: {}", f, e.getMessage());
        }
      }
    }
    return index;
  }

  // "a/b/C" → index[C] += "a.b", for wanted top-level classes only.
  private static void add(Map<String, Set<String>> index, Set<String> wanted, String slashed) {
    int slash = slashed.lastIndexOf('/');
    String simple = slashed.substring(slash + 1);
    if (slash > 0 && wanted.contains(simple)) {
      index
          .computeIfAbsent(simple, k -> new LinkedHashSet<>())
          .add(slashed.substring(0, slash).replace('/', '.'));
    }
  }
}

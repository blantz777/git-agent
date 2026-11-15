package com.lantz.gitagent.tools;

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
  static String pick(Set<String> pkgs) {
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

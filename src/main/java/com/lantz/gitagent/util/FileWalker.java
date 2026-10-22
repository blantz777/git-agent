package com.lantz.gitagent.util;

import com.lantz.gitagent.git.GitRef;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

/**
 * Resolves a path within a working tree to an ordered list of {@code .java} source files.
 *
 * <p>Rules:
 *
 * <ul>
 *   <li>If the path points to a {@code .java} file, return that file alone.
 *   <li>If the path points to a directory, walk it recursively and return all {@code .java} files,
 *       excluding anything under {@code src/test/} (test sources must be added by the user).
 * </ul>
 */
public final class FileWalker {

  private FileWalker() {}

  /**
   * Resolves {@code relativePath} within {@code treeDir} to a list of {@code .java} files to
   * process.
   *
   * @param treeDir root of the checked-out working tree
   * @param relativePath path relative to the repo root — either a {@code .java} file or a
   *     directory; empty string or {@code "."} means the whole repo
   * @return ordered list of absolute {@link File} references, never null, may be empty
   * @throws IllegalArgumentException if the path does not exist in the working tree or escapes it
   */
  public static List<File> resolveJavaFiles(File treeDir, String relativePath) {
    File target =
        (relativePath == null || relativePath.isBlank() || ".".equals(relativePath))
            ? treeDir
            : GitRef.resolveInside(treeDir, relativePath);

    if (!target.exists()) {
      throw new IllegalArgumentException("Path not found in working tree: " + relativePath);
    }

    if (target.isFile()) {
      if (!target.getName().endsWith(".java")) {
        throw new IllegalArgumentException("Not a .java file: " + relativePath);
      }
      return List.of(target);
    }

    // Directory walk — exclude src/test/
    try (Stream<Path> stream = Files.walk(target.toPath())) {
      return stream
          .filter(Files::isRegularFile)
          .filter(p -> p.toString().endsWith(".java"))
          .filter(p -> !isTestPath(treeDir.toPath(), p))
          .map(Path::toFile)
          .sorted()
          .toList();
    } catch (IOException e) {
      throw new RuntimeException("Failed to walk directory: " + target, e);
    }
  }

  /**
   * Returns the path of {@code file} relative to {@code treeDir}, using forward slashes regardless
   * of OS. Suitable for use in git commands and log messages.
   *
   * @param treeDir root of the checked-out working tree
   * @param file a file located within {@code treeDir}
   * @return the forward-slash-separated relative path of {@code file} within {@code treeDir}
   */
  public static String repoRelativePath(File treeDir, File file) {
    return treeDir.toPath().relativize(file.toPath()).toString().replace('\\', '/');
  }

  private static boolean isTestPath(Path treeRoot, Path file) {
    Path relative = treeRoot.relativize(file);
    // Match src/test/ at any depth (handles src/test/java, src/test/resources, etc.)
    for (int i = 0; i < relative.getNameCount() - 1; i++) {
      if ("src".equals(relative.getName(i).toString())
          && "test".equals(relative.getName(i + 1).toString())) {
        return true;
      }
    }
    return false;
  }
}

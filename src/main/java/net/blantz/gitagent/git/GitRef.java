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
package net.blantz.gitagent.git;

import java.io.File;
import java.nio.file.Path;
import java.util.regex.Pattern;

/**
 * A parsed and validated {@code repo:branch[:path]} tool reference.
 *
 * <p>Validation happens once here so no tool passes caller-controlled text to git as an option, or
 * resolves a path that escapes the working tree. The repo name must still be a key in {@code
 * git-agent.repos.*}; that is checked by {@link GitWorkspace}.
 *
 * @param repo short repo name
 * @param branch source branch
 * @param path repo-relative path, or {@code ""} when omitted
 */
public record GitRef(String repo, String branch, String path) {

  private static final Pattern REPO_NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]*");

  /** Characters git forbids in ref names, plus whitespace and control characters. */
  private static final Pattern BAD_BRANCH_CHARS = Pattern.compile("[\\s~^:?*\\[\\\\\\p{Cntrl}]");

  /**
   * Parses {@code ref}, requiring a path component.
   *
   * @param ref {@code repo:branch:path}
   * @return the validated ref
   * @throws IllegalArgumentException if the ref is malformed or the path is missing
   */
  public static GitRef parseWithPath(String ref) {
    GitRef parsed = parse(ref);
    if (parsed.path().isEmpty()) {
      throw new IllegalArgumentException("ref must be repo:branch:filepath, got: " + ref);
    }
    return parsed;
  }

  /**
   * Parses {@code ref}; the path component is optional.
   *
   * @param ref {@code repo:branch} or {@code repo:branch:path}
   * @return the validated ref, with {@code path} empty when omitted
   * @throws IllegalArgumentException if the ref is malformed
   */
  public static GitRef parse(String ref) {
    if (ref == null || ref.isBlank()) {
      throw new IllegalArgumentException("ref is required (repo:branch[:path])");
    }
    String[] parts = ref.strip().split(":", 3);
    if (parts.length < 2) {
      throw new IllegalArgumentException(
          "ref must be repo:branch or repo:branch:path, got: " + ref);
    }
    String repo = parts[0].strip();
    String branch = parts[1].strip();
    String path = parts.length == 3 ? normalizePath(parts[2].strip()) : "";
    if (!REPO_NAME.matcher(repo).matches()) {
      throw new IllegalArgumentException("Invalid repo name: '" + repo + "'");
    }
    validateBranch(branch);
    return new GitRef(repo, branch, path);
  }

  /**
   * Resolves {@link #path()} inside {@code treeDir}.
   *
   * @param treeDir root of the checked-out working tree
   * @return the file the path refers to (which may not exist yet)
   * @throws IllegalArgumentException if the path escapes {@code treeDir}
   */
  public File resolve(File treeDir) {
    return resolveInside(treeDir, path);
  }

  /**
   * Resolves {@code relativePath} inside {@code root}, rejecting any path that would land outside
   * it (via {@code ..} or an absolute path) or inside its {@code .git} directory.
   *
   * @param root directory the path must stay within
   * @param relativePath path relative to {@code root}; empty means {@code root} itself
   * @return the resolved file
   * @throws IllegalArgumentException if the path escapes {@code root}
   */
  public static File resolveInside(File root, String relativePath) {
    Path base = root.toPath().toAbsolutePath().normalize();
    Path target = base.resolve(relativePath == null ? "" : relativePath).normalize();
    if (!target.startsWith(base)) {
      throw new IllegalArgumentException("Path escapes the repository: " + relativePath);
    }
    Path rel = base.relativize(target);
    if (".git".equals(rel.getName(0).toString())) {
      throw new IllegalArgumentException("Path points into .git: " + relativePath);
    }
    return target.toFile();
  }

  /**
   * Throws if {@code branch} is not a name git-agent will pass to git: empty, starting with {@code
   * -} (would be read as an option), or containing sequences git forbids in ref names.
   *
   * @param branch branch name to check
   * @throws IllegalArgumentException if the name is invalid
   */
  static void validateBranch(String branch) {
    if (branch.isEmpty()
        || branch.startsWith("-")
        || branch.startsWith("/")
        || branch.endsWith("/")
        || branch.endsWith(".")
        || branch.endsWith(".lock")
        || branch.contains("..")
        || branch.contains("//")
        || branch.contains("@{")
        || BAD_BRANCH_CHARS.matcher(branch).find()) {
      throw new IllegalArgumentException("Invalid branch name: '" + branch + "'");
    }
  }

  private static String normalizePath(String path) {
    String p = path.replace('\\', '/');
    while (p.startsWith("./")) {
      p = p.substring(2);
    }
    return ".".equals(p) ? "" : p;
  }
}

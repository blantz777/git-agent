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

import java.nio.file.Path;

/** Compares two builds of a library's classes and reports what the later one breaks. */
@FunctionalInterface
public interface ApiCompatChecker {

  /**
   * Compares a library's public API.
   *
   * @param library the library's repo name
   * @param base the folder of classes built from the base branch
   * @param current the folder of classes built from the proposal
   * @return api-compat-mcp's report, its last line the verdict
   * @throws IllegalStateException if the comparison could not be made, with the reason
   */
  String compare(String library, Path base, Path current);
}

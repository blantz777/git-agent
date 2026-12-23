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
package net.blantz.gitagent.util;

/**
 * Lexical helpers for Java source, used to check that a documentation pass changed only comments.
 */
public final class JavaSource {

  private JavaSource() {}

  /**
   * Returns {@code true} if {@code a} and {@code b} contain the same code once comments are removed
   * and whitespace is normalised — i.e. any difference between them is confined to comments and
   * formatting.
   *
   * @param a first source
   * @param b second source
   * @return whether the two sources are the same code
   */
  public static boolean sameCode(String a, String b) {
    return normalize(stripComments(a)).equals(normalize(stripComments(b)));
  }

  /**
   * Removes {@code //} and {@code /* … *}{@code /} comments, leaving string, character and
   * text-block literals untouched. Each comment is replaced by a single space so adjacent tokens
   * stay apart.
   *
   * @param src Java source
   * @return the source without comments
   */
  public static String stripComments(String src) {
    StringBuilder out = new StringBuilder(src.length());
    int i = 0;
    int n = src.length();
    while (i < n) {
      char c = src.charAt(i);
      char next = i + 1 < n ? src.charAt(i + 1) : '\0';
      if (c == '/' && next == '/') {
        i = skipTo(src, i + 2, "\n");
        out.append(' ');
      } else if (c == '/' && next == '*') {
        int end = src.indexOf("*/", i + 2);
        i = end < 0 ? n : end + 2;
        out.append(' ');
      } else if (src.startsWith("\"\"\"", i)) {
        int end = src.indexOf("\"\"\"", i + 3);
        int stop = end < 0 ? n : end + 3;
        out.append(src, i, stop);
        i = stop;
      } else if (c == '"' || c == '\'') {
        int stop = endOfLiteral(src, i, c);
        out.append(src, i, stop);
        i = stop;
      } else {
        out.append(c);
        i++;
      }
    }
    return out.toString();
  }

  private static int skipTo(String src, int from, String marker) {
    int idx = src.indexOf(marker, from);
    return idx < 0 ? src.length() : idx;
  }

  /** Returns the index just past the closing quote of the literal starting at {@code start}. */
  private static int endOfLiteral(String src, int start, char quote) {
    int i = start + 1;
    while (i < src.length()) {
      char c = src.charAt(i);
      if (c == '\\') {
        i += 2;
      } else if (c == quote || c == '\n') {
        return i + 1;
      } else {
        i++;
      }
    }
    return src.length();
  }

  private static String normalize(String s) {
    return s.replaceAll("\\s+", " ").strip();
  }
}

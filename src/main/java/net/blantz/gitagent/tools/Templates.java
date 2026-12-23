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

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;

/**
 * The fixed files create_app writes, kept as resources under {@code templates/} (git-agent#20)
 * rather than as Java text blocks, so they read and diff as the TypeScript and CSS they are: {@code
 * templates/web/} for {@link CrudWeb}, {@code templates/mobile/} for {@link CrudMobile}.
 */
final class Templates {

  private Templates() {}

  /**
   * A template's text.
   *
   * @param path its path under {@code templates/}, e.g. {@code web/client.ts}
   * @return the text
   * @throws IllegalStateException when there is no such template
   */
  static String text(final String path) {
    return resource("/templates/" + path);
  }

  /**
   * A classpath resource's text (templates here, prompts in {@link Prompts}).
   *
   * @param path its absolute classpath path
   * @return the text
   * @throws IllegalStateException when there is no such resource
   */
  static String resource(final String path) {
    try (InputStream in = Templates.class.getResourceAsStream(path)) {
      if (in == null) throw new IllegalStateException("no resource " + path);
      return new String(in.readAllBytes(), StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}

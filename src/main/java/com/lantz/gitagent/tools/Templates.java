package com.lantz.gitagent.tools;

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
    try (InputStream in = Templates.class.getResourceAsStream("/templates/" + path)) {
      if (in == null) throw new IllegalStateException("no template " + path);
      return new String(in.readAllBytes(), StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}

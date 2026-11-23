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

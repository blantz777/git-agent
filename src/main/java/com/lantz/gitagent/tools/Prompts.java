package com.lantz.gitagent.tools;

import java.util.Map;

/**
 * The model prompts, kept as resources under {@code prompts/} (git-agent#20) rather than as Java
 * string constants, so each reads, diffs and can be versioned as the text the model sees. A prompt
 * that includes a value shared with code (the critics' answer format, a test cap, the icon list)
 * names it as {@code {{NAME}}}, filled in here; {@code %s} placeholders stay for {@code formatted}.
 */
public final class Prompts {

  private Prompts() {}

  /**
   * A prompt's text.
   *
   * @param path its path under {@code prompts/}, e.g. {@code review-pipeline/coder-system.txt}
   * @return the text
   * @throws IllegalStateException when there is no such prompt
   */
  public static String text(final String path) {
    return text(path, Map.of());
  }

  /**
   * A prompt's text with its {@code {{NAME}}} values filled in.
   *
   * @param path its path under {@code prompts/}
   * @param values each name and its value
   * @return the text
   * @throws IllegalStateException when there is no such prompt, or a name isn't in it
   */
  public static String text(final String path, final Map<String, String> values) {
    String text = Templates.resource("/prompts/" + path);
    for (final Map.Entry<String, String> e : values.entrySet()) {
      final String token = "{{" + e.getKey() + "}}";
      if (!text.contains(token)) throw new IllegalStateException(path + " has no " + token);
      text = text.replace(token, e.getValue());
    }
    return text;
  }
}

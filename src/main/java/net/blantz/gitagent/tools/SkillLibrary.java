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
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import net.blantz.gitagent.config.GitAgentProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Agent Skills for git-agent's own model calls: {@code skills/<name>/SKILL.md} on the classpath,
 * attached to a tool's coder prompt by name ({@code git-agent.tool-skills[<tool>]=<skill>,…}).
 *
 * <p>git-agent calls Ollama directly, so the router's skill matching never sees its prompts. Each
 * skill here is a <b>copy</b> of the router's ({@code
 * Ai-router/src/main/resources/skills/<name>/SKILL.md}): a change to one must be made to the other.
 * A tool's skills are fixed by configuration rather than matched by similarity, because a tool's
 * job is known in advance.
 */
@Component
public class SkillLibrary {

  private static final Logger log = LoggerFactory.getLogger(SkillLibrary.class);

  /** Classpath folder holding one sub-folder per skill. */
  static final String BASE = "skills/";

  private final GitAgentProperties props;
  private final Map<String, Optional<String>> bodies = new ConcurrentHashMap<>();

  /**
   * Creates the library.
   *
   * @param props supplies {@code git-agent.tool-skills}
   */
  public SkillLibrary(GitAgentProperties props) {
    this.props = props;
  }

  /**
   * Returns the prompt block for a tool's configured skills: a short lead-in and one {@code <skill
   * name="…">} block per skill found. A skill that isn't on the classpath is logged and left out.
   *
   * @param tool the MCP tool name, e.g. {@code add_unit_tests}
   * @return the block, or {@code ""} when the tool has no skills
   */
  public String forTool(String tool) {
    List<String> names = props.getToolSkills().getOrDefault(tool, List.of());
    StringBuilder block = new StringBuilder();
    for (String raw : names) {
      String name = raw.strip();
      if (name.isEmpty()) {
        continue;
      }
      Optional<String> body = bodies.computeIfAbsent(name, SkillLibrary::load);
      if (body.isPresent()) {
        block
            .append("<skill name=\"")
            .append(name)
            .append("\">\n")
            .append(body.get())
            .append("\n</skill>\n");
      }
    }
    if (block.isEmpty()) {
      return "";
    }
    return "\n\nFollow these guidelines where they apply to the one file you are writing. You "
        + "cannot run tools, builds or coverage reports; ignore steps that need them.\n"
        + block;
  }

  private static Optional<String> load(String name) {
    String path = BASE + name + "/SKILL.md";
    try (InputStream in =
        Thread.currentThread().getContextClassLoader().getResourceAsStream(path)) {
      if (in == null) {
        log.warn("SkillLibrary: no skill '{}' on the classpath ({})", name, path);
        return Optional.empty();
      }
      return Optional.of(body(new String(in.readAllBytes(), StandardCharsets.UTF_8)));
    } catch (IOException e) {
      log.warn("SkillLibrary: could not read {} — {}", path, e.getMessage());
      return Optional.empty();
    }
  }

  /**
   * Returns a {@code SKILL.md}'s instructions: the text after a leading {@code ---} front-matter
   * block, or the whole text when there is none.
   *
   * @param text the file content
   * @return the instructions, stripped
   */
  static String body(String text) {
    String t = text.replace("\r\n", "\n");
    if (t.startsWith("---\n")) {
      int end = t.indexOf("\n---", 4);
      if (end >= 0) {
        int next = t.indexOf('\n', end + 4);
        return next < 0 ? "" : t.substring(next + 1).strip();
      }
    }
    return t.strip();
  }
}

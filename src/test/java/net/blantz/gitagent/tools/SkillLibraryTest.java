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

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import net.blantz.gitagent.config.GitAgentProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

@DisplayName("SkillLibrary")
class SkillLibraryTest {

  private static SkillLibrary library(Map<String, List<String>> toolSkills) {
    GitAgentProperties props = new GitAgentProperties();
    props.setToolSkills(toolSkills);
    return new SkillLibrary(props);
  }

  @Nested
  @DisplayName("forTool")
  class ForTool {

    @Test
    @DisplayName("a configured skill is wrapped in a skill block after a lead-in")
    void configured() {
      String block =
          library(Map.of("add_unit_tests", List.of(" increase-code-coverage ", "")))
              .forTool("add_unit_tests");
      assertThat(block)
          .startsWith("\n\nFollow these guidelines")
          .contains("<skill name=\"increase-code-coverage\">\n# Increase overall code coverage")
          .endsWith("</skill>\n")
          .doesNotContain("description:");
    }

    @Test
    @DisplayName("a tool without skills, or with only missing ones, gets nothing")
    void nothing() {
      SkillLibrary lib = library(Map.of("fix_issue", List.of("no-such-skill")));
      assertThat(lib.forTool("add_unit_tests")).isEmpty();
      assertThat(lib.forTool("fix_issue")).isEmpty();
      assertThat(lib.forTool("fix_issue")).isEmpty();
    }
  }

  @Nested
  @DisplayName("body")
  class Body {

    @Test
    @DisplayName("front matter is dropped; text without it is kept whole")
    void frontMatter() {
      assertThat(SkillLibrary.body("---\r\nname: x\r\n---\r\n\r\nDo it.\r\n")).isEqualTo("Do it.");
      assertThat(SkillLibrary.body("  Just text \n")).isEqualTo("Just text");
      assertThat(SkillLibrary.body("---\nname: x\n---")).isEmpty();
      assertThat(SkillLibrary.body("---\nunclosed")).isEqualTo("---\nunclosed");
    }
  }

  @Test
  @DisplayName("a rule later in a text without front matter is not mistaken for its end")
  void aRuleIsNotFrontMatter() {
    String text = "Intro\n\n---\nafter the rule\n";
    assertThat(SkillLibrary.body(text)).isEqualTo("Intro\n\n---\nafter the rule");
  }
}

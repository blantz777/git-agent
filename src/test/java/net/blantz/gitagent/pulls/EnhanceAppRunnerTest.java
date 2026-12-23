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
package net.blantz.gitagent.pulls;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.File;
import java.util.List;
import net.blantz.gitagent.tools.EnhanceAppTool;
import org.junit.jupiter.api.Test;

class EnhanceAppRunnerTest {

  @Test
  void itAnswersTheReportOfEnhanceApp() {
    EnhanceAppTool tool = mock(EnhanceAppTool.class);
    List<File> repos = List.of(new File("/tmp/x-backend"));
    when(tool.enhanceRepos("pad", repos, "add a thing")).thenReturn("the report");

    String report = new EnhanceAppRunner(tool).enhance("pad", repos, "add a thing");

    assertThat(report).isEqualTo("the report");
  }
}

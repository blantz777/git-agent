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

import net.blantz.gitagent.tools.CreateAppTool;
import org.junit.jupiter.api.Test;

class CreateAppRunnerTest {

  @Test
  void itAnswersTheReportOfCreateApp() {
    CreateAppTool tool = mock(CreateAppTool.class);
    when(tool.createApp("does a thing", "pad", "react+backend", 8123)).thenReturn("the report");

    String report =
        new CreateAppRunner(tool)
            .create(new AppRequests.Request("react+backend", "pad", 8123, "does a thing"));

    assertThat(report).isEqualTo("the report");
  }
}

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
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import net.blantz.gitagent.tools.AddUnitTestsTool;
import net.blantz.gitagent.tools.DocumentFileTool;
import net.blantz.gitagent.tools.FixIssueTool;
import net.blantz.gitagent.tools.GenerateWithPlanTool;
import org.junit.jupiter.api.Test;

class WriteBackRunnerTest {

  @Test
  void eachToolRunsWithItsArguments() {
    FixIssueTool fix = mock(FixIssueTool.class);
    DocumentFileTool doc = mock(DocumentFileTool.class);
    AddUnitTestsTool tests = mock(AddUnitTestsTool.class);
    GenerateWithPlanTool plan = mock(GenerateWithPlanTool.class);
    when(fix.fixIssue("r:m:A", "d")).thenReturn("fixed");
    when(doc.documentFile("r:m:A")).thenReturn("documented");
    when(tests.addUnitTests("r:m")).thenReturn("tested");
    when(plan.generateWithPlan("r:m:B", "d")).thenReturn("planned");
    WriteBackRunner runner = new WriteBackRunner(fix, doc, tests, plan);

    assertThat(runner.run(new IssueForm.Job("fix_issue", "r:m:A", "d"))).isEqualTo("fixed");
    assertThat(runner.run(new IssueForm.Job("document_file", "r:m:A", ""))).isEqualTo("documented");
    assertThat(runner.run(new IssueForm.Job("add_unit_tests", "r:m", ""))).isEqualTo("tested");
    assertThat(runner.run(new IssueForm.Job("generate_with_plan", "r:m:B", "d")))
        .isEqualTo("planned");
    assertThatThrownBy(() -> runner.run(new IssueForm.Job("review_file", "r:m:A", "")))
        .isInstanceOf(IllegalArgumentException.class);
  }
}

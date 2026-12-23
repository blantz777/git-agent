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

import net.blantz.gitagent.tools.AddUnitTestsTool;
import net.blantz.gitagent.tools.DocumentFileTool;
import net.blantz.gitagent.tools.FixIssueTool;
import net.blantz.gitagent.tools.GenerateWithPlanTool;
import org.springframework.stereotype.Component;

/** Runs an issue's job with the write-back tool it names. */
@Component
class WriteBackRunner implements JobRunner {

  private final FixIssueTool fixIssue;
  private final DocumentFileTool documentFile;
  private final AddUnitTestsTool addUnitTests;
  private final GenerateWithPlanTool generateWithPlan;

  WriteBackRunner(
      FixIssueTool fixIssue,
      DocumentFileTool documentFile,
      AddUnitTestsTool addUnitTests,
      GenerateWithPlanTool generateWithPlan) {
    this.fixIssue = fixIssue;
    this.documentFile = documentFile;
    this.addUnitTests = addUnitTests;
    this.generateWithPlan = generateWithPlan;
  }

  @Override
  public String run(IssueForm.Job job) {
    return switch (job.tool()) {
      case "fix_issue" -> fixIssue.fixIssue(job.ref(), job.description());
      case "document_file" -> documentFile.documentFile(job.ref());
      case "add_unit_tests" -> addUnitTests.addUnitTests(job.ref());
      case "generate_with_plan" -> generateWithPlan.generateWithPlan(job.ref(), job.description());
      default -> throw new IllegalArgumentException("Not a write-back tool: " + job.tool());
    };
  }
}

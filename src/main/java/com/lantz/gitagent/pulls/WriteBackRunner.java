package com.lantz.gitagent.pulls;

import com.lantz.gitagent.tools.AddUnitTestsTool;
import com.lantz.gitagent.tools.DocumentFileTool;
import com.lantz.gitagent.tools.FixIssueTool;
import com.lantz.gitagent.tools.GenerateWithPlanTool;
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

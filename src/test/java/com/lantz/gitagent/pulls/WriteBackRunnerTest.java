package com.lantz.gitagent.pulls;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.lantz.gitagent.tools.AddUnitTestsTool;
import com.lantz.gitagent.tools.DocumentFileTool;
import com.lantz.gitagent.tools.FixIssueTool;
import com.lantz.gitagent.tools.GenerateWithPlanTool;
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

package com.lantz.gitagent.tools;

import static org.assertj.core.api.Assertions.assertThat;

import com.lantz.gitagent.tools.GenerateWithPlanTool.AcceptanceResult;
import org.junit.jupiter.api.Test;

class GenerateWithPlanToolTest {

  // ── isApproved ──────────────────────────────────────────────────────────────

  @Test
  void isApproved_exactApproved_returnsTrue() {
    assertThat(GenerateWithPlanTool.isApproved("APPROVED")).isTrue();
  }

  @Test
  void isApproved_approvedLowercase_returnsTrue() {
    assertThat(GenerateWithPlanTool.isApproved("approved")).isTrue();
  }

  @Test
  void isApproved_approvedWithTrailingText_returnsTrue() {
    // Model might add a period or a space
    assertThat(GenerateWithPlanTool.isApproved("Approved.")).isTrue();
  }

  @Test
  void isApproved_approvedWithLeadingWhitespace_returnsTrue() {
    assertThat(GenerateWithPlanTool.isApproved("  APPROVED  ")).isTrue();
  }

  @Test
  void isApproved_gapsFound_returnsFalse() {
    assertThat(GenerateWithPlanTool.isApproved("- Missing error handling in step 3")).isFalse();
  }

  @Test
  void isApproved_emptyResponse_returnsFalse() {
    assertThat(GenerateWithPlanTool.isApproved("")).isFalse();
  }

  @Test
  void isApproved_blankResponse_returnsFalse() {
    assertThat(GenerateWithPlanTool.isApproved("   ")).isFalse();
  }

  @Test
  void isApproved_nullResponse_returnsFalse() {
    assertThat(GenerateWithPlanTool.isApproved(null)).isFalse();
  }

  // ── parseAcceptanceResponse ──────────────────────────────────────────────────

  @Test
  void parseAcceptanceResponse_acceptVerdict_returnsAccepted() {
    String response =
        """
        1. PLAN COVERAGE: The diff implements all plan steps.
        2. CRITIC FINDINGS: None
        3. VERDICT: ACCEPT
        """;
    AcceptanceResult result = GenerateWithPlanTool.parseAcceptanceResponse(response);
    assertThat(result.accepted()).isTrue();
    assertThat(result.blockers()).isEmpty();
    assertThat(result.suggestions()).isEmpty();
    assertThat(result.feedback()).isEmpty();
  }

  @Test
  void parseAcceptanceResponse_reworkVerdict_returnsNotAccepted() {
    String response =
        """
        1. PLAN COVERAGE: Step 2 (input validation) is missing from the diff.
        2. CRITIC FINDINGS:
           - Null check missing on parameter: BLOCKER
        3. VERDICT: REWORK
        4. REQUIRED CHANGES:
           1. Add null check for the `input` parameter in the constructor.
        """;
    AcceptanceResult result = GenerateWithPlanTool.parseAcceptanceResponse(response);
    assertThat(result.accepted()).isFalse();
    assertThat(result.blockers()).hasSize(1);
    assertThat(result.feedback()).contains("null check");
  }

  @Test
  void parseAcceptanceResponse_classifiesBlockersAndSuggestions() {
    String response =
        """
        2. CRITIC FINDINGS:
           - No null guard on input: BLOCKER
           - Consider Optional instead of null: SUGGESTION
           - Unused import: SUGGESTION
        3. VERDICT: REWORK
        4. REQUIRED CHANGES:
           1. Add null guard.
        """;
    AcceptanceResult result = GenerateWithPlanTool.parseAcceptanceResponse(response);
    assertThat(result.blockers()).hasSize(1).allMatch(b -> b.contains("BLOCKER"));
    assertThat(result.suggestions()).hasSize(2).allMatch(s -> s.contains("SUGGESTION"));
  }

  @Test
  void parseAcceptanceResponse_reworkTakesPrecedenceOverAccept() {
    // Malformed model output — REWORK wins
    String response = "VERDICT: ACCEPT VERDICT: REWORK";
    AcceptanceResult result = GenerateWithPlanTool.parseAcceptanceResponse(response);
    assertThat(result.accepted()).isFalse();
  }

  @Test
  void parseAcceptanceResponse_nullInput_returnsNotAccepted() {
    AcceptanceResult result = GenerateWithPlanTool.parseAcceptanceResponse(null);
    assertThat(result.accepted()).isFalse();
    assertThat(result.blockers()).isEmpty();
    assertThat(result.feedback()).isEmpty();
  }

  @Test
  void parseAcceptanceResponse_extractsFeedbackSection() {
    String response =
        """
        3. VERDICT: REWORK
        4. REQUIRED CHANGES:
           1. Add input validation.
           2. Handle empty string case.
        """;
    AcceptanceResult result = GenerateWithPlanTool.parseAcceptanceResponse(response);
    assertThat(result.feedback()).contains("Add input validation").contains("Handle empty string");
  }
}

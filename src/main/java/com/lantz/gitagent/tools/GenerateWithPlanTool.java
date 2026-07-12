package com.lantz.gitagent.tools;

import com.lantz.gitagent.git.GitRunner;
import com.lantz.gitagent.git.GitWorkspace;
import com.lantz.gitagent.util.FileWalker;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.ollama.OllamaChatModel;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

/**
 * MCP tool: {@code generate_with_plan}.
 *
 * <p>Multi-stage code generation pipeline:
 *
 * <ol>
 *   <li><b>Plan</b> — PlannerAgent decomposes the description into a numbered implementation plan.
 *   <li><b>Plan Sanity Check</b> — Verifies the plan fully addresses the original requirement; one
 *       revision pass is attempted if gaps are found. Uses the same planner model.
 *   <li><b>Code + Review loop</b> — CoderAgent implements the plan; both Critics review the diff in
 *       parallel; an Acceptance Agent classifies findings and issues an ACCEPT or REWORK verdict.
 *       On REWORK, synthesised feedback is fed back to the Coder (max {@value #MAX_CODER_ATTEMPTS}
 *       total attempts).
 * </ol>
 *
 * <p>All results are committed to a proposal branch — the source branch is never modified.
 */
@Component
public class GenerateWithPlanTool {

  private static final Logger log = LoggerFactory.getLogger(GenerateWithPlanTool.class);
  private static final DateTimeFormatter TIMESTAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

  /** Maximum number of Coder attempts before committing the best available result. */
  static final int MAX_CODER_ATTEMPTS = 3;

  // ── Prompts ──────────────────────────────────────────────────────────────────

  private static final String PLANNER_PROMPT =
      "/think You are a senior software architect. "
          + "Break down the following feature into a clear, numbered implementation plan. "
          + "Be specific about what each step produces. "
          + "Output only the numbered plan — no preamble, no closing remarks.";

  private static final String SANITY_CHECK_PROMPT =
      "You are a senior software architect performing a completeness check. "
          + "Review the implementation plan below against the original requirement. "
          + "If the plan fully addresses all aspects of the requirement, respond with the single "
          + "word APPROVED and nothing else. "
          + "If there are gaps or incorrect assumptions, respond with a short bulleted list of "
          + "what is missing or incorrect.";

  private static final String PLANNER_REVISION_PROMPT =
      "/think You are a senior software architect. "
          + "Your original implementation plan had gaps identified by a completeness review. "
          + "Revise the plan to address all gaps listed below. "
          + "Output only the revised numbered plan — no preamble, no closing remarks.";

  private static final String CODER_PROMPT =
      "You are a senior software engineer. "
          + "Implement the following plan step by step, producing the complete target file. "
          + "Output ONLY the Java source — no explanation, no markdown fences.";

  private static final String CRITIC1_SYSTEM =
      "You are a code reviewer focused on correctness. "
          + "Review the following diff for bugs, logic errors, edge cases, and null-safety risks. "
          + "Format your response as a numbered list of findings, or 'No issues found.' if clean.";

  private static final String CRITIC2_SYSTEM =
      "You are a code reviewer focused on design quality. "
          + "Review the following diff for SOLID/DRY violations, security issues, and performance "
          + "concerns. "
          + "Format your response as a numbered list of findings, or 'No issues found.' if clean.";

  private static final String ACCEPTANCE_PROMPT =
      "You are an acceptance agent. Given the original requirement, the implementation plan, "
          + "the code diff, and two critic reviews, determine whether the implementation is "
          + "acceptable.\n\n"
          + "Respond in exactly this format:\n"
          + "1. PLAN COVERAGE: [one sentence — does the diff implement all plan steps?]\n"
          + "2. CRITIC FINDINGS:\n"
          + "   - [finding]: [BLOCKER or SUGGESTION]\n"
          + "   (repeat for each finding, or write 'None' if both critics found no issues)\n"
          + "3. VERDICT: ACCEPT or REWORK\n"
          + "4. REQUIRED CHANGES: (include only if REWORK — a numbered, actionable list for the "
          + "Coder)";

  // ── Fields ───────────────────────────────────────────────────────────────────

  private final GitWorkspace workspace;
  private final GitRunner git;
  private final OllamaChatModel plannerModel;
  private final OllamaChatModel coderModel;
  private final OllamaChatModel critic1Model;
  private final OllamaChatModel critic2Model;

  /**
   * Creates the tool with its git workspace, git runner, planner model, coder model, and both
   * critic model dependencies.
   *
   * @param workspace manages the bare clone cache and ephemeral working trees
   * @param git wraps git command execution (add/commit/push, and staging/unstaging between Coder
   *     attempts)
   * @param plannerModel Ollama chat model used for planning, sanity-checking, and the acceptance
   *     verdict
   * @param coderModel Ollama chat model used to implement the plan
   * @param critic1Model Ollama chat model used for the correctness/bugs review
   * @param critic2Model Ollama chat model used for the design-quality/security review
   */
  public GenerateWithPlanTool(
      GitWorkspace workspace,
      GitRunner git,
      @Qualifier("plannerChatModel") OllamaChatModel plannerModel,
      @Qualifier("coderChatModel") OllamaChatModel coderModel,
      @Qualifier("critic1ChatModel") OllamaChatModel critic1Model,
      @Qualifier("critic2ChatModel") OllamaChatModel critic2Model) {
    this.workspace = workspace;
    this.git = git;
    this.plannerModel = plannerModel;
    this.coderModel = coderModel;
    this.critic1Model = critic1Model;
    this.critic2Model = critic2Model;
  }

  /**
   * Generates a file from the given description and commits it to a proposal branch.
   *
   * @param ref {@code repo:branch:filepath} — filepath is the target file to create or replace
   * @param description plain-English description of what to implement
   * @return proposal branch name, commit SHA, final plan, verdict, and critic classification
   * @throws IllegalArgumentException if the ref is malformed
   */
  public String generateWithPlan(String ref, String description) {
    String[] parts = ref.split(":", 3);
    if (parts.length != 3) {
      throw new IllegalArgumentException("ref must be repo:branch:filepath, got: " + ref);
    }
    String repo = parts[0];
    String branch = parts[1];
    String filepath = parts[2];

    log.info("GenerateWithPlanTool: repo={} branch={} file={}", repo, branch, filepath);

    String timestamp = LocalDateTime.now().format(TIMESTAMP);
    String proposalBranch = "git-agent/generate-with-plan/" + branch + "/" + timestamp;
    String label = "generate-with-plan/" + timestamp;

    File bareDir = workspace.bareRepo(repo);
    workspace.createProposalBranch(bareDir, branch, proposalBranch);
    File treeDir = workspace.checkoutWorkingTree(bareDir, repo, proposalBranch, label);

    try {
      return runPipeline(treeDir, filepath, description, proposalBranch);
    } finally {
      workspace.removeWorkingTree(bareDir, treeDir);
    }
  }

  private String runPipeline(
      File treeDir, String filepath, String description, String proposalBranch) {

    File targetFile = new File(treeDir, filepath);
    String existingContext = "";
    if (targetFile.exists()) {
      try {
        existingContext =
            "\n\nExisting file (modify rather than replace if appropriate):\n"
                + Files.readString(targetFile.toPath());
      } catch (IOException e) {
        log.warn("GenerateWithPlanTool: could not read existing file — treating as new");
      }
    }

    // ── Stage 1: Plan ─────────────────────────────────────────────────────────
    log.info("GenerateWithPlanTool: Stage 1 — Planner");
    String plan = chat(plannerModel, PLANNER_PROMPT + "\n\nFeature: " + description);

    // ── Stage 2: Plan Sanity Check (one revision max) ─────────────────────────
    log.info("GenerateWithPlanTool: Stage 2 — Plan sanity check");
    String sanityInput =
        SANITY_CHECK_PROMPT
            + "\n\nOriginal requirement:\n"
            + description
            + "\n\nImplementation plan:\n"
            + plan;
    String sanityResponse = chat(plannerModel, sanityInput);

    String finalPlan;
    if (isApproved(sanityResponse)) {
      log.info("GenerateWithPlanTool: Plan APPROVED — proceeding to Coder");
      finalPlan = plan;
    } else {
      log.info("GenerateWithPlanTool: Plan has gaps — requesting one revision");
      String revisionInput =
          PLANNER_REVISION_PROMPT
              + "\n\nOriginal requirement:\n"
              + description
              + "\n\nOriginal plan:\n"
              + plan
              + "\n\nGaps identified:\n"
              + sanityResponse;
      finalPlan = chat(plannerModel, revisionInput);
    }

    // ── Stage 3+4: Code → Critics → Acceptance loop ───────────────────────────
    String relPath = FileWalker.repoRelativePath(treeDir, targetFile);
    String acceptanceFeedback = null;
    AcceptanceResult lastAcceptance = null;
    String lastGenerated = null;
    int attempts = 0;

    for (int attempt = 1; attempt <= MAX_CODER_ATTEMPTS; attempt++) {
      attempts = attempt;
      log.info("GenerateWithPlanTool: Stage 3 — Coder attempt {}/{}", attempt, MAX_CODER_ATTEMPTS);

      String coderInput =
          buildCoderPrompt(filepath, finalPlan, description, existingContext, acceptanceFeedback);
      lastGenerated = chat(coderModel, coderInput);

      try {
        targetFile.getParentFile().mkdirs();
        Files.writeString(targetFile.toPath(), lastGenerated);
      } catch (IOException e) {
        throw new RuntimeException("Failed to write " + filepath, e);
      }

      git.run(treeDir, "add", relPath);
      String diff = git.run(treeDir, "diff", "--cached", "--unified=5");

      log.info("GenerateWithPlanTool: Stage 3 — Critics in parallel (attempt {})", attempt);
      String criticInput = "File: " + filepath + "\n\nDiff:\n" + diff;
      String[] criticResults = runCriticsParallel(criticInput);

      log.info("GenerateWithPlanTool: Stage 4 — Acceptance Agent (attempt {})", attempt);
      String acceptanceInput =
          ACCEPTANCE_PROMPT
              + "\n\n---\nOriginal requirement:\n"
              + description
              + "\n\n---\nImplementation plan:\n"
              + finalPlan
              + "\n\n---\nCode diff:\n"
              + diff
              + "\n\n---\nCritic 1 (Correctness):\n"
              + criticResults[0]
              + "\n\n---\nCritic 2 (Design Quality):\n"
              + criticResults[1];
      lastAcceptance = parseAcceptanceResponse(chat(plannerModel, acceptanceInput));

      if (lastAcceptance.accepted() || attempt == MAX_CODER_ATTEMPTS) {
        break;
      }

      // Unstage so the next coder attempt diffs cleanly from HEAD
      git.run(treeDir, "restore", "--staged", relPath);
      acceptanceFeedback = lastAcceptance.feedback();
      log.info(
          "GenerateWithPlanTool: REWORK — feeding back to Coder (attempts left: {})",
          MAX_CODER_ATTEMPTS - attempt);
    }

    boolean accepted = lastAcceptance != null && lastAcceptance.accepted();
    git.run(
        treeDir,
        "commit",
        "-m",
        "Implement: " + description + " [git-agent]" + (accepted ? "" : " [max-retries]"));

    String sha = git.run(treeDir, "rev-parse", "HEAD").strip();
    workspace.pushProposalBranch(treeDir, proposalBranch);

    return formatResult(
        proposalBranch, sha, description, finalPlan, lastGenerated, lastAcceptance, attempts);
  }

  private static String buildCoderPrompt(
      String filepath, String plan, String description, String existingContext, String feedback) {
    StringBuilder sb = new StringBuilder(CODER_PROMPT);
    sb.append("\n\nTarget file: ").append(filepath);
    sb.append("\n\nImplementation plan:\n").append(plan);
    sb.append("\n\nOriginal requirement: ").append(description);
    sb.append(existingContext);
    if (feedback != null && !feedback.isBlank()) {
      sb.append("\n\nPrevious attempt was rejected. Required changes:\n").append(feedback);
    }
    return sb.toString();
  }

  private String[] runCriticsParallel(String criticInput) {
    CompletableFuture<String> c1 =
        CompletableFuture.supplyAsync(
            () -> chat(critic1Model, CRITIC1_SYSTEM + "\n\n" + criticInput));
    CompletableFuture<String> c2 =
        CompletableFuture.supplyAsync(
            () -> chat(critic2Model, CRITIC2_SYSTEM + "\n\n" + criticInput));
    try {
      return new String[] {c1.get(), c2.get()};
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new RuntimeException("Critic review interrupted", e);
    } catch (ExecutionException e) {
      throw new RuntimeException("Critic review failed", e);
    }
  }

  private static String chat(OllamaChatModel model, String prompt) {
    return model.chat(UserMessage.from(prompt)).aiMessage().text();
  }

  // ── Parsing helpers (package-private for unit testing) ───────────────────────

  /**
   * Returns {@code true} if the sanity-check response indicates the plan is approved.
   *
   * <p>The sanity-check prompt instructs the model to respond with the single word {@code APPROVED}
   * if the plan is complete. Any other response signals gaps. The check is case-insensitive and
   * accepts a trailing period or whitespace in case the model adds punctuation.
   */
  static boolean isApproved(String sanityResponse) {
    if (sanityResponse == null || sanityResponse.isBlank()) {
      return false;
    }
    return sanityResponse.strip().toUpperCase().startsWith("APPROVED");
  }

  /**
   * Parses the acceptance agent's structured response into an {@link AcceptanceResult}.
   *
   * <p>The acceptance prompt constrains the model to include {@code VERDICT: ACCEPT} or {@code
   * VERDICT: REWORK}, classify each critic finding as {@code BLOCKER} or {@code SUGGESTION}, and
   * provide a {@code REQUIRED CHANGES:} section on a REWORK verdict.
   */
  static AcceptanceResult parseAcceptanceResponse(String response) {
    if (response == null || response.isBlank()) {
      return new AcceptanceResult(false, List.of(), List.of(), "");
    }

    String upper = response.toUpperCase();
    // REWORK takes precedence — if both appear (model error), treat as REWORK
    boolean accepted = upper.contains("VERDICT: ACCEPT") && !upper.contains("VERDICT: REWORK");

    List<String> blockers = new ArrayList<>();
    List<String> suggestions = new ArrayList<>();
    for (String line : response.lines().toList()) {
      String lineUpper = line.toUpperCase();
      if (lineUpper.contains("BLOCKER")) {
        blockers.add(line.strip());
      } else if (lineUpper.contains("SUGGESTION")) {
        suggestions.add(line.strip());
      }
    }

    String feedback = extractSection(response, "REQUIRED CHANGES:");
    return new AcceptanceResult(
        accepted, List.copyOf(blockers), List.copyOf(suggestions), feedback);
  }

  private static String extractSection(String response, String marker) {
    int idx = response.toUpperCase().indexOf(marker.toUpperCase());
    if (idx < 0) {
      return "";
    }
    return response.substring(idx + marker.length()).strip();
  }

  // ── Result types ─────────────────────────────────────────────────────────────

  /**
   * Result of the acceptance agent evaluation.
   *
   * @param accepted {@code true} if the Acceptance Agent issued an ACCEPT verdict
   * @param blockers critic findings classified as BLOCKER
   * @param suggestions critic findings classified as SUGGESTION
   * @param feedback actionable numbered list for the Coder on a REWORK verdict; empty if accepted
   */
  record AcceptanceResult(
      boolean accepted, List<String> blockers, List<String> suggestions, String feedback) {}

  // ── Output formatting ────────────────────────────────────────────────────────

  private static String formatResult(
      String proposalBranch,
      String sha,
      String description,
      String plan,
      String generated,
      AcceptanceResult acceptance,
      int attempts) {

    boolean accepted = acceptance != null && acceptance.accepted();
    boolean maxRetries = !accepted && attempts >= MAX_CODER_ATTEMPTS;

    StringBuilder sb = new StringBuilder();
    sb.append("## Implementation: ").append(description).append("\n\n");
    sb.append("**Proposal branch:** `").append(proposalBranch).append("`\n");
    sb.append("**Commit:** `").append(sha).append("`\n");
    sb.append("**Verdict:** ").append(accepted ? "ACCEPT" : "REWORK").append("\n");
    sb.append("**Coder attempts:** ").append(attempts).append(" / ").append(MAX_CODER_ATTEMPTS);
    sb.append("\n");

    if (maxRetries) {
      sb.append(
          "\n> Warning: max coder retries reached — committed best available result. "
              + "Manual review recommended.\n");
    }

    sb.append("\nTo accept:\n```\ngit merge ").append(proposalBranch).append("\n```\n");
    sb.append("To discard:\n```\ngit push origin --delete ").append(proposalBranch).append("\n```");

    sb.append("\n\n---\n\n### Implementation Plan\n\n").append(plan.strip());

    sb.append("\n\n---\n\n### Generated Code\n\n```java\n")
        .append(generated != null ? generated.strip() : "")
        .append("\n```");

    if (acceptance != null && !acceptance.blockers().isEmpty()) {
      sb.append("\n\n---\n\n### Blockers\n");
      for (String b : acceptance.blockers()) {
        sb.append("\n- ").append(b);
      }
    }

    if (acceptance != null && !acceptance.suggestions().isEmpty()) {
      sb.append("\n\n---\n\n### Suggestions\n");
      for (String s : acceptance.suggestions()) {
        sb.append("\n- ").append(s);
      }
    }

    return sb.toString();
  }
}

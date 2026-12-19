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
package com.lantz.gitagent.tools;

import com.lantz.gitagent.config.GitAgentProperties;
import com.lantz.gitagent.git.GitRef;
import com.lantz.gitagent.git.GitRunner;
import com.lantz.gitagent.git.GitWorkspace;
import com.lantz.gitagent.util.LlmText;
import dev.langchain4j.model.ollama.OllamaChatModel;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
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
 *   <li><b>Code + Review loop</b> — CoderAgent implements the plan; the result is compiled with
 *       {@link BuildVerifier} (a build failure goes straight back to the Coder as feedback); both
 *       Critics review the diff in parallel; an Acceptance Agent classifies findings and issues an
 *       ACCEPT or REWORK verdict. On REWORK, synthesised feedback is fed back to the Coder (max
 *       {@value #MAX_CODER_ATTEMPTS} total attempts).
 * </ol>
 *
 * <p>The best attempt is committed (accepted, else one that builds with the fewest blockers, else
 * one that compiles; later ones win ties), to a proposal branch — the source branch is never
 * modified. A rework prompt carries the rejected attempt itself as well as the required changes.
 *
 * <p>All results are committed to a proposal branch — the source branch is never modified.
 */
@Component
public class GenerateWithPlanTool {

  private static final Logger log = LoggerFactory.getLogger(GenerateWithPlanTool.class);

  /** Maximum number of Coder attempts before committing the best available result. */
  static final int MAX_CODER_ATTEMPTS = 3;

  /** Verdict recorded for an attempt that did not compile (the Critics are not run on it). */
  static final AcceptanceResult BUILD_FAILED =
      new AcceptanceResult(false, List.of(), List.of(), "");

  // ── Prompts ──────────────────────────────────────────────────────────────────

  private static final String PLANNER_PROMPT =
      "/think You are a senior software architect. "
          + "Break down the following feature into a clear, numbered implementation plan. "
          + "Be specific about what each step produces. "
          + "Output only the numbered plan — no preamble, no closing remarks.";

  private static final String SANITY_CHECK_PROMPT =
      Prompts.text("generate-with-plan-tool/sanity-check-prompt.txt");

  private static final String PLANNER_REVISION_PROMPT =
      "/think You are a senior software architect. "
          + "Your original implementation plan had gaps identified by a completeness review. "
          + "Revise the plan to address all gaps listed below. "
          + "Output only the revised numbered plan — no preamble, no closing remarks.";

  private static final String CODER_PROMPT =
      "You are a senior software engineer. "
          + "Implement the following plan step by step, producing the complete target file. "
          + "Output ONLY the complete contents of the target file, in its own language — no"
          + " explanation, no markdown fences.";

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
      Prompts.text("generate-with-plan-tool/acceptance-prompt.txt");

  // ── Fields ───────────────────────────────────────────────────────────────────

  private final GitWorkspace workspace;
  private final GitRunner git;
  private final OllamaChatModel plannerModel;
  private final OllamaChatModel coderModel;
  private final OllamaChatModel critic1Model;
  private final OllamaChatModel critic2Model;
  private final BuildVerifier verifier;
  private final GitAgentProperties props;

  /**
   * Creates the tool.
   *
   * @param workspace manages the bare clone cache and per-run working trees
   * @param git wraps git command execution (add/commit, and staging/unstaging between Coder
   *     attempts)
   * @param plannerModel Ollama chat model used for planning, sanity-checking, and the acceptance
   *     verdict
   * @param coderModel Ollama chat model used to implement the plan
   * @param critic1Model Ollama chat model used for the correctness/bugs review
   * @param critic2Model Ollama chat model used for the design-quality/security review
   * @param verifier compiles each Coder attempt before it goes to the Critics
   * @param props git-agent configuration (report size limits)
   */
  public GenerateWithPlanTool(
      GitWorkspace workspace,
      GitRunner git,
      @Qualifier("plannerChatModel") OllamaChatModel plannerModel,
      @Qualifier("coderChatModel") OllamaChatModel coderModel,
      @Qualifier("critic1ChatModel") OllamaChatModel critic1Model,
      @Qualifier("critic2ChatModel") OllamaChatModel critic2Model,
      BuildVerifier verifier,
      GitAgentProperties props) {
    this.workspace = workspace;
    this.git = git;
    this.plannerModel = plannerModel;
    this.coderModel = coderModel;
    this.critic1Model = critic1Model;
    this.critic2Model = critic2Model;
    this.verifier = verifier;
    this.props = props;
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
    GitRef r = GitRef.parseWithPath(ref);
    if (description == null || description.isBlank()) {
      throw new IllegalArgumentException("description is required");
    }
    ProtectedPaths.check(List.of(r.path()), props.getProtectedPaths(), "generate_with_plan");
    log.info("GenerateWithPlanTool: repo={} branch={} file={}", r.repo(), r.branch(), r.path());

    String runId = GitWorkspace.newRunId();
    String proposalBranch = "git-agent/generate-with-plan/" + r.branch() + "/" + runId;
    File treeDir = workspace.checkout(r.repo(), r.branch(), "generate-with-plan/" + runId);
    try {
      File targetFile = r.resolve(treeDir);
      if (targetFile.isDirectory()) {
        throw new IllegalArgumentException("Target is a directory, not a file: " + r.path());
      }
      workspace.startProposalBranch(treeDir, proposalBranch);
      return runPipeline(treeDir, targetFile, r.repo(), r.path(), description, proposalBranch);
    } finally {
      workspace.remove(treeDir);
    }
  }

  /**
   * The repo map and related code for the prompts (git-agent#21); none in tests that don't set it.
   */
  private RepoContext repoContext;

  /**
   * Gives the prompts the repo map and related code (git-agent#21).
   *
   * @param repoContext the context source
   */
  @org.springframework.beans.factory.annotation.Autowired(required = false)
  public void setRepoContext(RepoContext repoContext) {
    this.repoContext = repoContext;
  }

  private String context(File tree, String repo, String query, java.util.Set<String> changing) {
    return repoContext == null ? "" : repoContext.section(tree, repo, query, changing);
  }

  private String runPipeline(
      File treeDir,
      File targetFile,
      String repo,
      String filepath,
      String description,
      String proposalBranch) {

    String existingContext = "";
    String existing = "";
    if (targetFile.isFile()) {
      existing = ToolSupport.read(targetFile, filepath);
      existingContext =
          "\n\nExisting file (modify rather than replace if appropriate):\n" + existing;
    }

    // ── Stage 1: Plan ─────────────────────────────────────────────────────────
    log.info("GenerateWithPlanTool: Stage 1 — Planner");
    // The repo map and related code (git-agent#21): the planner and the sanity check saw only the
    // description, never the file or the repo.
    String repoSection =
        context(
            treeDir, repo, description + " " + targetFile.getName(), java.util.Set.of(filepath));
    // The planner may ask for what that left out (git-agent#22); the coder sees it too.
    if (repoContext != null) {
      repoSection +=
          repoContext.lookups(
              treeDir,
              repo,
              description,
              "Target file: " + filepath + existingContext + repoSection,
              java.util.Set.of(filepath),
              p -> ToolSupport.chatProse(plannerModel, p));
    }
    String target = "\n\nTarget file: " + filepath + existingContext + repoSection;
    String plan =
        ToolSupport.chatProse(
            plannerModel, PLANNER_PROMPT + "\n\nFeature: " + description + target);

    // ── Stage 2: Plan Sanity Check (one revision max) ─────────────────────────
    log.info("GenerateWithPlanTool: Stage 2 — Plan sanity check");
    String sanityResponse =
        ToolSupport.chatProse(
            plannerModel,
            SANITY_CHECK_PROMPT
                + "\n\nOriginal requirement:\n"
                + description
                + target
                + "\n\nImplementation plan:\n"
                + plan);

    String finalPlan;
    if (isApproved(sanityResponse)) {
      log.info("GenerateWithPlanTool: Plan APPROVED — proceeding to Coder");
      finalPlan = plan;
    } else {
      log.info("GenerateWithPlanTool: Plan has gaps — requesting one revision");
      finalPlan =
          ToolSupport.chatProse(
              plannerModel,
              PLANNER_REVISION_PROMPT
                  + "\n\nOriginal requirement:\n"
                  + description
                  + target
                  + "\n\nOriginal plan:\n"
                  + plan
                  + "\n\nGaps identified:\n"
                  + sanityResponse);
    }

    // ── Stage 3+4: Code → Build → Critics → Acceptance loop ───────────────────
    String feedback = null;
    String previous = null;
    String diff = "";
    int attempts = 0;
    Attempt best = null;

    for (int attempt = 1; attempt <= MAX_CODER_ATTEMPTS; attempt++) {
      attempts = attempt;
      log.info("GenerateWithPlanTool: Stage 3 — Coder attempt {}/{}", attempt, MAX_CODER_ATTEMPTS);

      // A long file is changed with edit blocks (git-agent#16): to the rejected attempt on rework,
      // else to the existing file.
      final String generated =
          ToolSupport.changeFile(
              coderModel,
              buildCoderPrompt(
                  filepath,
                  finalPlan,
                  description,
                  existingContext + repoSection,
                  feedback,
                  previous),
              filepath,
              // The prompt shows the rejected attempt only with required changes.
              previous != null && feedback != null && !feedback.isBlank() ? previous : existing,
              props.getEditMinLines());
      ToolSupport.writeCode(treeDir, targetFile, generated, filepath);

      final BuildVerifier.Result build = verifier.verify(treeDir);
      final AcceptanceResult acceptance;
      git.run(treeDir, "add", "--", filepath);
      diff = git.run(treeDir, "diff", "--cached", "--unified=5");

      if (build.ok()) {
        log.info("GenerateWithPlanTool: Stage 3 — Critics in parallel (attempt {})", attempt);
        String criticInput = "File: " + filepath + "\n\nDiff:\n" + diff;
        String[] criticResults =
            ToolSupport.critics(
                critic1Model,
                CRITIC1_SYSTEM + "\n\n" + criticInput,
                critic2Model,
                CRITIC2_SYSTEM + "\n\n" + criticInput);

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
        final AcceptanceResult verdict =
            parseAcceptanceResponse(ToolSupport.chatProse(plannerModel, acceptanceInput));
        // The critics are advice until they score above the bar (git-agent#35): a build that passes
        // is the gate, and what they found goes in the report.
        acceptance = props.isCriticsGate() ? verdict : verdict.asAdvice();
        feedback = acceptance.feedback();
      } else {
        log.info("GenerateWithPlanTool: build failed on attempt {} — skipping Critics", attempt);
        acceptance = BUILD_FAILED;
        feedback = BuildVerifier.coderFeedback(build);
      }
      // The file as the build left it (Spotless may have reformatted it), for the next prompt and
      // in case this attempt is the one committed.
      previous = readFile(targetFile, generated);
      final Attempt current = new Attempt(attempt, previous, generated, build, acceptance, diff);
      if (best == null || current.atLeastAsGoodAs(best)) best = current;

      if (acceptance.accepted() || attempt == MAX_CODER_ATTEMPTS) {
        break;
      }

      // Unstage so the next coder attempt diffs cleanly from HEAD
      git.run(treeDir, "restore", "--staged", "--", filepath);
      log.info(
          "GenerateWithPlanTool: REWORK — feeding back to Coder (attempts left: {})",
          MAX_CODER_ATTEMPTS - attempt);
    }

    // Commit the best attempt, not merely the last (git-agent#15).
    final Attempt chosen = Objects.requireNonNull(best, "the loop makes at least one attempt");
    if (chosen.number() != attempts) {
      log.info(
          "GenerateWithPlanTool: committing attempt {} of {}, the best", chosen.number(), attempts);
      writeFile(targetFile, chosen.content());
      git.run(treeDir, "add", "--", filepath);
      diff = git.run(treeDir, "diff", "--cached", "--unified=5");
    }
    final AcceptanceResult lastAcceptance = chosen.acceptance();
    final BuildVerifier.Result lastBuild = chosen.build();
    final String lastGenerated = chosen.generated();

    if (diff.isBlank()) {
      return "## Implementation: "
          + description
          + "\n\nNo changes — the Coder's final attempt was identical to the existing file, so "
          + "nothing was committed.\n\n### Implementation Plan\n\n"
          + finalPlan;
    }

    boolean accepted = lastAcceptance.accepted();
    git.run(
        treeDir,
        ToolSupport.commitArgs(
            "Implement: ",
            description,
            " [git-agent]" + (accepted ? "" : " [max-retries]") + lastBuild.failureTag()));

    String sha = git.run(treeDir, "rev-parse", "HEAD").strip();
    workspace.pushProposalBranch(treeDir, proposalBranch);

    return formatResult(
        proposalBranch,
        sha,
        description,
        finalPlan,
        LlmText.truncateLines(
            lastGenerated.strip(), props.getReportMaxDiffLines(), "the proposal branch"),
        lastAcceptance,
        lastBuild,
        attempts,
        chosen.number(),
        filepath);
  }

  /**
   * The Markdown fence language for a file.
   *
   * @param filepath the file's path
   * @return {@code java}, {@code ts}, … or {@code ""} when unknown
   */
  static String fenceLanguage(final String filepath) {
    final String name = filepath.toLowerCase(java.util.Locale.ROOT);
    final int dot = name.lastIndexOf('.');
    final String ext = dot < 0 ? "" : name.substring(dot + 1);
    return switch (ext) {
      case "java" -> "java";
      case "kt", "kts" -> "kotlin";
      case "ts", "tsx" -> "ts";
      case "js", "jsx", "mjs" -> "js";
      case "py" -> "python";
      case "md" -> "markdown";
      case "json" -> "json";
      case "yml", "yaml" -> "yaml";
      case "sh" -> "sh";
      case "gradle" -> "groovy";
      default -> "";
    };
  }

  /**
   * One coder attempt.
   *
   * @param number its number, from 1
   * @param content the file as the build left it
   * @param generated the coder's answer (for the report)
   * @param build its build check
   * @param acceptance its verdict ({@code BUILD_FAILED} when it didn't build)
   * @param diff its staged diff
   */
  record Attempt(
      int number,
      String content,
      String generated,
      BuildVerifier.Result build,
      AcceptanceResult acceptance,
      String diff) {

    /** Accepted, then builds, then compiles (only the check failed), then nothing. */
    int rank() {
      if (acceptance.accepted()) return 3;
      if (build.ok()) return 2;
      return build.checkStage() ? 1 : 0;
    }

    /**
     * Whether this attempt should replace {@code other} as the one to commit: a higher rank, or the
     * same rank with no more blockers (a later attempt had the feedback).
     */
    boolean atLeastAsGoodAs(final Attempt other) {
      if (rank() != other.rank()) return rank() > other.rank();
      return acceptance.blockers().size() <= other.acceptance.blockers().size();
    }
  }

  private static String readFile(final File file, final String fallback) {
    try {
      return java.nio.file.Files.readString(file.toPath());
    } catch (java.io.IOException e) {
      return fallback;
    }
  }

  private static void writeFile(final File file, final String content) {
    try {
      java.nio.file.Files.writeString(file.toPath(), content);
    } catch (java.io.IOException e) {
      throw new java.io.UncheckedIOException(e);
    }
  }

  /** Previous attempts are cut at this many characters in a rework prompt. */
  static final int MAX_PREVIOUS_CHARS = 60_000;

  private static String buildCoderPrompt(
      String filepath,
      String plan,
      String description,
      String existingContext,
      @Nullable String feedback,
      @Nullable String previous) {
    StringBuilder sb = new StringBuilder(CODER_PROMPT);
    sb.append("\n\nTarget file: ").append(filepath);
    sb.append("\n\nImplementation plan:\n").append(plan);
    sb.append("\n\nOriginal requirement: ").append(description);
    sb.append(existingContext);
    if (feedback != null && !feedback.isBlank()) {
      if (previous != null && !previous.isBlank()) {
        sb.append("\n\nYour rejected attempt (start from it, changing what is required):\n")
            .append(
                previous.length() > MAX_PREVIOUS_CHARS
                    ? previous.substring(0, MAX_PREVIOUS_CHARS) + "\n[… cut]"
                    : previous);
      }
      sb.append("\n\nPrevious attempt was rejected. Required changes:\n").append(feedback);
    }
    return sb.toString();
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
    return sanityResponse.strip().toUpperCase(Locale.ROOT).startsWith("APPROVED");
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

    String upper = response.toUpperCase(Locale.ROOT);
    // REWORK takes precedence — if both appear (model error), treat as REWORK
    boolean accepted = upper.contains("VERDICT: ACCEPT") && !upper.contains("VERDICT: REWORK");

    List<String> blockers = new ArrayList<>();
    List<String> suggestions = new ArrayList<>();
    for (String line : response.lines().toList()) {
      String lineUpper = line.toUpperCase(Locale.ROOT);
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
    int idx = response.toUpperCase(Locale.ROOT).indexOf(marker.toUpperCase(Locale.ROOT));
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
   * @param advisory {@code true} when the critics asked for rework but the build and tests are the
   *     gate, so the attempt was accepted anyway
   */
  record AcceptanceResult(
      boolean accepted,
      List<String> blockers,
      List<String> suggestions,
      String feedback,
      boolean advisory) {

    AcceptanceResult(
        boolean accepted, List<String> blockers, List<String> suggestions, String feedback) {
      this(accepted, blockers, suggestions, feedback, false);
    }

    /**
     * This verdict as advice: accepted whatever the critics said, with their findings kept.
     *
     * @return the same findings, accepted, marked advisory when the critics wanted rework
     */
    AcceptanceResult asAdvice() {
      return accepted ? this : new AcceptanceResult(true, blockers, suggestions, "", true);
    }
  }

  // ── Output formatting ────────────────────────────────────────────────────────

  private static String formatResult(
      String proposalBranch,
      String sha,
      String description,
      String plan,
      String generated,
      AcceptanceResult acceptance,
      BuildVerifier.Result build,
      int attempts,
      int committed,
      String filepath) {

    boolean accepted = acceptance.accepted();
    boolean maxRetries = !accepted;

    StringBuilder sb = new StringBuilder();
    sb.append("## Implementation: ").append(description).append("\n\n");
    sb.append("**Proposal branch:** `").append(proposalBranch).append("`\n");
    sb.append("**Commit:** `").append(sha).append("`\n");
    sb.append("**Verdict:** ")
        .append(
            acceptance.advisory()
                ? "ACCEPT (build and tests pass; the critics asked for rework, as advice only)"
                : accepted ? "ACCEPT" : "REWORK")
        .append("\n");
    sb.append("**Coder attempts:** ").append(attempts).append(" / ").append(MAX_CODER_ATTEMPTS);
    if (committed != attempts) {
      sb.append(" (committed attempt ").append(committed).append(", the best of them)");
    }
    sb.append("\n").append(build.summary()).append("\n");

    if (maxRetries) {
      sb.append(
          "\n> Warning: max coder retries reached — committed best available result. "
              + "Manual review recommended.\n");
    }

    sb.append('\n').append(ToolSupport.acceptDiscard(proposalBranch).strip());

    sb.append("\n\n---\n\n### Implementation Plan\n\n").append(plan.strip());

    sb.append("\n\n---\n\n### Generated Code\n\n```")
        .append(fenceLanguage(filepath))
        .append('\n')
        .append(generated)
        .append("\n```");

    if (!acceptance.blockers().isEmpty()) {
      sb.append(
          acceptance.advisory()
              ? "\n\n---\n\n### Blockers the critics raised (advice, not a gate)\n"
              : "\n\n---\n\n### Blockers\n");
      for (String b : acceptance.blockers()) {
        sb.append("\n- ").append(b);
      }
    }

    if (!acceptance.suggestions().isEmpty()) {
      sb.append("\n\n---\n\n### Suggestions\n");
      for (String s : acceptance.suggestions()) {
        sb.append("\n- ").append(s);
      }
    }

    sb.append(BuildVerifier.failureSection(build));
    return sb.toString();
  }
}

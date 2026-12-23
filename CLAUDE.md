# git-agent — Autonomous AI Coding Agent

Spring Boot 4.2.0 service (port **8082**) that exposes eight AI-powered tools, plus five
model-free repo tools for Spock (`git_ls_tree`, `git_cat_file`, `git_apply_files`, `git_list_pulls`,
`git_close_pull`) and `revise_pr` (asks for a revision of one of its pull requests), over the MCP
protocol (HTTP JSON-RPC 2.0). Most tools accept a `repo:branch:path` ref, clone the branch into a per-run
working directory (a `git clone --local` of a bare cache), run one or more LLM pipelines, and
return a markdown result. Write-back tools commit to
a `git-agent/<tool>/<source-branch>/<timestamp>` proposal branch and push to origin — the source
branch is never modified. `create_app` works differently: it scaffolds a new repo from scratch in
`{workspace}/new/` rather than operating on an existing one, and `enhance_app` changes such a repo
with a commit on its current branch.

This file holds what every session needs (build and run, the source map, the tools); the rest of
the reference is in `documentation/reference/`, listed under "Reference by topic" below (the
split Ai-router#46 asked for). Read the topic file before working in its area. How the rules came
about, run by run, is in `docs/HISTORY.md`.

## Build & run

Build through the composite build in `~/git/ai/cluster-build`, which substitutes the `net.blantz:*`
libraries (mcpserver, mcp-api) from source — no publish step:

```bash
cd ~/git/ai/cluster-build
./check-all.sh git-agent             # Spotless + PMD + tests + coverage
./gradlew :git-agent:bootJar         # fat JAR in ~/git/ai/git-agent/build/libs
```

A standalone `./gradlew bootJar` in this directory also works, but resolves the library snapshots
from the `ai` org's Maven registry on Forgejo (CI publishes them after a passing push to a library's
master; credentials `forgejoMavenUser` / `forgejoMavenToken` in `~/.gradle/gradle.properties`).

Mutation testing (PIT, STRONGER mutators, from the build-logic convention plugin): 96.1%
(7,494 of 7,795 mutants detected, 2026-12-03; 92.2% on 2026-12-02, 81.0% before). Run it only in a scratch copy of this
repo, never in `~/git/ai` (it takes about an hour). The model-free generators (`CrudBackend`,
`CrudWeb`, `CrudMobile`, `Scaffolds`, `Workspace`, `AppDocs`, `FileOutlines.outline`) are pinned by
golden files in `src/test/resources/golden/` (`CrudGoldenTest`); after an intended template change,
regenerate them with `GOLDEN_UPDATE=1 ./gradlew :git-agent:test --tests '*CrudGoldenTest'` and
review the diff.

```bash
./run.sh               # start on port 8082 (plain java -jar, no special JVM flags needed)
./run.sh -d            # remote debug port 5005 (suspends until debugger attaches)
./run.sh -d 5006       # remote debug on custom port
```

Deployed as the launchd system daemon `net.blantz.git-agent` on defiant (plist in `deploy/`, runs
`run.sh` from this checkout, which starts `~/ai-env/git-agent/git-agent-*.jar`, or `build/libs` if
that is missing). `./deploy.sh` runs `check-all.sh git-agent`, rebuilds the jar and hands it to
`cluster-build/ops/activate.sh`: the jar is kept as a release in `~/ai-env/git-agent/releases` (newest 3)
and copied into `~/ai-env/git-agent`, `./restart.sh` restarts the daemon, and `ops/smoke.sh git-agent`
checks health, Ollama and all 14 MCP tools; a failed smoke test puts the previous release back.
`./deploy.sh --rollback` goes back one release, `--list` shows them. Since 2026-11-14 a local
`bootJar` no longer replaces the jar the service runs. Claude runs `deploy.sh` only after the user
approves each deploy.

Unlike ai-router, git-agent has no ONNX/gRPC native libraries. `./run.sh` is a plain
`java -jar` with no extra JVM flags.

Override properties at runtime without rebuilding:
```bash
./run.sh --server.port=9090 --ollama.planner-model=<model>
```

Health (includes an `ollama` component that checks each endpoint is up and has the configured
models pulled; the same check is logged once at startup):
```bash
curl -s localhost:8082/actuator/health
```

Status page at `http://defiant.blantz.net:8082/` (`static/index.html`): Ollama role cards
(planner/coder/critic → model, endpoint, context, live up/down), queued runs (each lane's line, first in line first, with time waited), in-flight tool runs with elapsed
time, the last 50 finished runs (outcome, duration, report headline or exception, proposal
branch), the pull-request flow's issue queue (in the order it's worked, each with its tool and ref) and git-agent's
open pull requests (checks, labels, the task one waits for) as the worker last read them
(`QueueView`, git-agent#6: no Forgejo call per page poll; each list says when it was read), the effective config, and a log viewer (the end of `git-agent.log-file`, default
`logs/git-agent.log`, the launchd `StandardOutPath`; `run.sh` starts it fresh at each launchd start and
keeps the one before as `logs/git-agent.previous.log`, and every run's as `logs/git-agent-<time>.log` for 30 days), via `GET /api/status/log?lines=N`; filter and
warnings-only in the page). Clicking a run's Arguments opens them in full (`ToolRun.fullArgs`). It polls `GET /api/status` every 5 s and
`GET /api/status/ollama` every 30 s. Run history is in memory only — it is empty after a restart.

## Reference by topic

The rest of the reference is in `documentation/reference/`, one file per area. **Read the file
before working in its area**; a section this file or the code comments name in quotes (see
"Sandbox") is in the file that lists it here.

| File | Read it when | Sections |
|---|---|---|
| `documentation/reference/create-app.md` | changing `create_app` or `enhance_app`: the scaffolds, CRUD templates, the workspace, layer checks, build and repair rounds, the coverage gate, generated docs | create_app and enhance_app |
| `documentation/reference/pulls.md` | changing the issue queue, the worker, the PR scanner and revisions, review issues, app requests or app issues | Pull-request flow (enhancement #4, phases B and C; on since 2026-11-20) |
| `documentation/reference/sandbox.md` | changing how a build runs (`BuildVerifier.run`, the Tart VM), what the planners may not change, or which npm packages a repair may add | Sandbox (git-agent#12) |
| `documentation/reference/runs-and-alerts.md` | changing what is recorded per run, a `gitagent_*` metric, or how a Grafana alert becomes an issue | A record of each run (git-agent#18); Alerts into issues (cluster-build#13) |
| `documentation/reference/configuration.md` | adding, renaming or looking up a property; changing a model bean, the repo context or lookups in prompts, edit blocks, or the cut-off check | Configuration reference (Service, Git workspace, Disk prune (`git-agent.prune.*`, git-agent#19), Reports and build check, Sandbox and protected paths (`git-agent.sandbox.*`, `git-agent.protected-paths.*`), create_app / enhance_app (`git-agent.create-app.*`), Run queue (`git-agent.queue.*`), Pull-request flow (`git-agent.forgejo.*`, `git-agent.pulls.*`), API compatibility note (`git-agent.api-compat.*`, cluster-build#81), Skills, Ollama models) |
| `documentation/reference/design.md` | adding a tool, changing a dependency, the MCP link to the router, how skills reach prompts, or questioning why something is built the way it is | Architectural decisions; Key dependency notes; Agent Skills; Integration with ai-router; Adding a new tool |

## Rules that hold everywhere

Short forms of rules whose reasons are in the topic files; they are here because breaking one is
easy without having read its file.

- **Skills live in two places.** A skill git-agent uses is a copy in
  `Ai-router/src/main/resources/skills/<name>/` and `git-agent/src/main/resources/skills/<name>/`:
  change both in the same change (`design.md`, "Agent Skills").
- **Tool arguments come from a model.** Parse every ref with `GitRef`, resolve paths with
  `GitRef.resolveInside`, and never pass caller text to git where it could be read as an option
  (`design.md`).
- **Every build is model-written code.** Run it through `BuildVerifier.run`, never a process of
  your own, so it goes into the sandbox VM when that is on (`sandbox.md`).
- **The source branch is never modified.** Write-back tools commit to a `git-agent/…` proposal
  branch; with the pull-request flow on it goes to git-agent's fork (`pulls.md`).
- **Model output is cleaned before use**: call `ToolSupport.chatProse` / `chatCode` / `chatFile`,
  not the model directly; every model bean keeps `truncate(false)` and the `background` priority
  header (`configuration.md`, "Ollama models").
- **Same host and model, same `num_ctx`** as the router's, or Ollama reloads the model.
- **A prompt or template is a resource**, not a Java string (`create-app.md`, "Prompts (git-agent#20)").

## Source layout

```
src/main/java/net/blantz/gitagent/
├── GitAgentApplication.java       Spring Boot entry; scans net.blantz.gitagent + net.blantz.mcp
├── config/
│   ├── GitAgentProperties.java    @ConfigurationProperties(prefix="git-agent") — workspace,
│   │                              sshKey, repos map, commit identity, gitTimeout, report limits,
│   │                              newRepoUrlTemplate, nested Verify (verify.*)
│   ├── OllamaHealthIndicator.java Actuator "ollama" health: GET /api/tags on each endpoint, checks
│   │                              configured models are present; also logged at startup
│   ├── SandboxSettings.java       git-agent.sandbox.* (git-agent#12)
│   └── ProtectedPathSettings.java git-agent.protected-paths.* (git-agent#12)
├── sandbox/
│   └── TartSandbox.java           A build in a throwaway Tart VM: clone, run (Softnet, only the
│                                  build's folder shared), exec as the guest's build user, stop,
│                                  delete; output paths mapped back ("Sandbox")
├── git/
│   ├── GitRef.java                Parses + validates repo:branch[:path]; resolveInside() rejects
│   │                              paths escaping a root (.. / absolute / into .git); branch names
│   │                              starting with '-' or containing forbidden ref chars rejected
│   ├── GitRunner.java             Runs git via ProcessRunner with GIT_SSH_COMMAND (BatchMode,
│   │                              accept-new, -i key only if the file exists), GIT_TERMINAL_PROMPT=0,
│   │                              GIT_AUTHOR_* / GIT_COMMITTER_*; run() throws GitException on
│   │                              non-zero exit or timeout; test() returns exit==0 for probes
│   ├── FileWalker.java            Resolves a path in the tree to sorted .java files; always excludes
│   │                              src/test/ at any depth; repoRelativePath() uses forward slashes
│   └── GitWorkspace.java          Bare cache under repos/ (fetch refspec +refs/heads/*:refs/heads/*,
│                                  fetch --prune under a per-repo lock); checkout() = refresh cache +
│                                  git clone --local into work/{repo}/{label} + origin re-pointed at
│                                  the server; startProposalBranch(); pushProposalBranch(); remove();
│                                  newRunId() = timestamp + random suffix
├── mcp/
│   └── GitAgentMcpTools.java      Implements McpToolProvider; registers all fourteen tools;
│                                  mcpServerName() = "git-agent"; every handler goes through
│                                  run(), which records the call in ToolRunTracker
├── forgejo/
│   ├── ForgejoClient.java         The Forgejo API as git-agent's user: labelled open issues, file an
│   │                              issue, set labels, comment, open a PR from its fork; token read
│   │                              from git-agent.forgejo.token-file on each call
│   └── ForgejoConfig.java         The client bean from git-agent.forgejo.*
├── pulls/
│   ├── AppRequests.java           App requests: create_app, each repo pushed to apps/<repo> master
│   ├── AppIssues.java             Issues in the apps' repos (enhance_app on the whole app, a PR per
│   │                              changed repo) and revisions on the apps' PRs (git-agent#11)
│   ├── IssueForm.java             The job an issue asks for: ### Tool / ### Ref / ### Description
│   ├── IssueQueue.java            The queue: labelled issues, one at a time; claim, run, open the PR
│   ├── PullScanner.java           git-agent's open PRs: labels, fork-branch cleanup, the next task
│   ├── PullTools.java             git_list_pulls / git_close_pull: Spock's view of git-agent's PRs
│   ├── PullTriage.java            What a PR needs, from its comments, reviews and checks (markers)
│   ├── RepoNames.java             Forgejo's repo names ↔ git-agent.repos keys
│   ├── Worker.java                The scheduled loop: review issues and a PR's task each turn;
│   │                              issues and app requests one at a time on the long-jobs thread
│   └── WriteBackRunner.java       Runs a job with fix_issue / document_file / add_unit_tests /
│                                  generate_with_plan
├── alerts/                        Grafana alerts → explained issues (cluster-build#13): AlertController
│                                  (POST /api/alerts), Alert, AlertScope, AlertDiagnosis, Telemetry
│                                  (Loki, Prometheus), AlertSettings (git-agent.alerts.*)
├── status/
│   ├── ToolRunTracker.java        In-memory in-flight map + last 50 finished runs; track() wraps a
│   │                              call, passes result/exception through; parses the report's
│   │                              headline and git-agent/… proposal branch
│   ├── DiskPruner.java            Daily (and 2 min after start) prune: the run kit's old app runs
│   │                              and leftover per-run clones in work/ (git-agent.prune.*)
│   └── ToolRun.java               Record shown on the page (id, tool, args summary, times,
│                                  outcome running/ok/error, detail, branch)
├── web/
│   └── StatusController.java      GET /api/status (service, config, tools, runs) and
│                                  GET /api/status/ollama (OllamaHealthIndicator); page is
│                                  src/main/resources/static/index.html
├── review/                        review_file / deep_code_review; above tools and pulls (files
│                                  its findings as review issues through pulls.ReviewIssues)
│   ├── ReviewPipeline.java        Coder rewrite → git diff → restore original → Critic1 ∥ Critic2
│   │                              (each critic answers in two parts: the current file, the
│   │                              proposed change; ReviewReport keeps them apart, git-agent#2)
│   │                              (critics skipped when the Coder changes nothing)
│   ├── ReviewFileTool.java        Read-only: ReviewPipeline on one file
│   └── DeepCodeReviewTool.java    Read-only: ReviewPipeline per .java file (FileWalker), capped at
│                                  deep-review-max-files; per-file failures reported, run continues
├── tools/
│   ├── ToolSupport.java           Shared helpers (review uses a few): chat/chatProse/chatCode,
│   │                              parallel critics, read/write, accept/discard + diff fragments
│   ├── BuildVerifier.java         Links included sibling builds (../build-logic) next to the clone,
│   │                              then runs git-agent.verify.command (sh -c) in it; PASSED /
│   │                              FAILED / SKIPPED (disabled, or ./gradlew missing); output tail.
│   │                              Every build goes through run(): in the sandbox VM when it's on
│   ├── ProtectedPaths.java        Build scripts, wrapper, CI workflows the planners may not change
│   │                              (globs from git-agent.protected-paths.patterns; git-agent#12)
│   ├── RepoReadTools.java         git_ls_tree / git_cat_file: JSON reads of the
│   │                              bare cache (Spock)
│   ├── ApiCompatNote.java         A library PR's "API compatibility" section (cluster-build#81):
│   │                              builds base and proposal like any build check, compares their
│   │                              classes (ApiCompatChecker; McpApiCompatChecker starts the
│   │                              api-compat-mcp jar over stdio via mcpclient). A note, never a
│   │                              gate; added by IssueQueue and ApplyChangeTool, refreshed by PullScanner after a
│   │                              revision
│   ├── PullReviser.java           Changes a PR's fork branch: merge the base, planner picks files,
│   │                              coder rewrites, build check, one new commit pushed; a protected
│   │                              path (planned or changed by the build) → needs-you
│   ├── ApplyChangeTool.java       git_apply_files: reviewed whole files → base-blob check → build
│   │                              check → commit + push git-agent/apply/<branch>/<run> (Spock)
│   ├── DocumentFileTool.java      Write-back: Coder adds/updates Javadoc; a file is rejected (left
│   │                              untouched) unless JavaSource.sameCode() — comments-only change
│   ├── AddUnitTestsTool.java      Write-back: JUnit 5 + Mockito test class per source file lacking
│   │                              one; build check; test files named in compiler output are
│   │                              regenerated once with the errors; [does-not-compile] if still red
│   ├── FixIssueTool.java          Write-back: Coder minimal fix; build check with one retry;
│   │                              single-file only
│   ├── GenerateWithPlanTool.java  Write-back: Plan → Sanity-check → (Code → Build → Critics →
│   │                              Acceptance) loop, max 3 attempts; build failure skips critics and
│   │                              becomes the rework feedback; isApproved()/parseAcceptanceResponse()
│   │                              package-private for unit tests
│   ├── CreateAppTool.java         Scaffold: [name chosen if none] → [OpenAPI contract for a
│   │                              backend + frontend] → Plan (numbered file list) → Coder one call
│   │                              per file → write → provided files → build + repair → git init +
│   │                              commit; falls back to one multi-file call if no paths parse
│   ├── EnhanceAppTool.java        Changes a create_app repo (or -api/-web/-mobile set): [contract
│   │                              update] → change plan (write / DELETE per file) → Coder per file
│   │                              → build + repair → commit on the current branch (undo in report)
│   ├── OllamaConfig.java          Creates four OllamaChatModel beans: plannerChatModel,
│   │                              coderChatModel, critic1ChatModel, critic2ChatModel
│   ├── SkillLibrary.java          Agent Skills for git-agent's own prompts: classpath
│   │                              skills/<name>/SKILL.md, attached per tool (git-agent.tool-skills)
│   ├── AppGenerator.java          Shared by both: the stack notes, the per-file coder prompt, writing
│   │                              and fixing one file, contract + name prompts, Gradle wrapper /
│   │                              contract / .gitignore. The stages split from it (git-agent#38):
│   ├── AppBuild.java              The build stage: build with planner-diagnosed repair rounds, layer
│   │                              checks, dropped test cases, optional-dependency pruning
│   │                              (AppGenerator.buildAndRepair / buildWithoutModel / checkLayer
│   │                              delegate to it; the rest through AppGenerator.builds())
│   ├── AnswerText.java            A coder answer cut down to one file (singleFile, tidyExports,
│   │                              checkedJson, the withoutX cleanups)
│   ├── FileOutlines.java          What a prompt says of the other files (filesContext, outline,
│   │                              scriptOutline, cssOutline)
│   ├── PlanText.java              Reading a plan: parsePlanPaths, parseActions, generationOrder
│   └── RepairHints.java           What is read from a failed build: errorFiles, the repair lines
│                                  (missingClassLines, …), isTestFile, testTask, focus
└── util/
    ├── LlmText.java               prose(): strips <think>…</think>; code(): also unwraps markdown
    │                              fences (largest block); truncateLines() for reports
    ├── JavaSource.java            stripComments() (literal/text-block aware), sameCode()
    └── ProcessRunner.java         Process with timeout; stdout/stderr redirected to temp files
```

No package cycles (ArchUnit's noCycles rule, build-logic): roughly bottom to top util, config, git,
status, sandbox, forgejo, tools, pulls, review, alerts, mcp, web. A lower package never imports a
higher one.

## Tool summary

| MCP tool name | Class | Mode | Model pipeline |
|---|---|---|---|
| `review_file` | `ReviewFileTool` | Read-only | Coder → diff → Critic1 ∥ Critic2 |
| `deep_code_review` | `DeepCodeReviewTool` | Read-only | Same pipeline per file (FileWalker, capped) |
| `document_file` | `DocumentFileTool` | Write-back | Coder (Javadoc) → comments-only check → commit + push |
| `add_unit_tests` | `AddUnitTestsTool` | Write-back | Coder (test gen) → build → repair once → commit + push |
| `fix_issue` | `FixIssueTool` | Write-back | Coder (minimal fix) → build → retry once → commit + push |
| `generate_with_plan` | `GenerateWithPlanTool` | Write-back | Plan → Sanity → Coder → Build → Critics → Acceptance (loop) |
| `create_app` | `CreateAppTool` | Scaffold | [Contract] → Plan (file tree) → Coder (per file) → build + repair → git init + commit |
| `enhance_app` | `EnhanceAppTool` | Scaffold | [Contract update] → change plan → Coder (per file) → build + repair → commit on the current branch |
| `git_ls_tree` | `RepoReadTools` | Read-only | None. `ref` `repo:branch[:dir]` → JSON `{files[], truncated}` (≤ 5000); no ref → `{repos[]}` |
| `git_cat_file` | `RepoReadTools` | Read-only | None. `ref` `repo:branch:path` → JSON `{path, blob, content}` (≤ 1 MB, text only) |
| `git_list_pulls` | `PullTools` | Read-only | None. optional `repo` → JSON `{pulls:[{repo, number, title, base, branch, checks, labels[], url}], errors?}`: git-agent's open PRs (Spock's "git-agent pull requests") |
| `git_close_pull` | `PullTools` | Write-back | None. `repo`, `pr` → closes one of git-agent's open PRs unmerged and deletes its fork branch → JSON `{repo, number, closed, branchDeleted}` or `{error}` |
| `revise_pr` | `PullScanner.request` | Write-back | None at once: posts `/git-agent <instructions>` on one of git-agent's open PRs (`repo`, `pr`, `instructions`), which the scanner answers like a comment of yours |
| `git_apply_files` | `ApplyChangeTool` | Write-back | None. `files` (JSON string `[{path, content, base}]`) → base-blob check → write → build check → commit + push `git-agent/apply/<branch>/<run>` → JSON `{branch, commit, build, buildOutput?, files[]}` or `{error[, conflicts[]]}` |

**Spock's repo tools** (2026-11-10). Spock reaches them through the router's `/mcp`. They are named
after git plumbing so the router's keyword matching (`keyword-match=all`) never picks them for a
chat prompt. Reads use the bare cache directly (`GitWorkspace.listFiles` / `readFile`: `git
ls-tree`, `git cat-file`), no working clone, and reuse a fetch younger than 15 s so a file picker
doesn't fetch per file; write tools still fetch every time. Reads aren't recorded on the status
page; `git_apply_files` is (ref and paths only, never content). `git_apply_files` writes exactly
what the user reviewed (no model, no repair): a file whose blob on the branch isn't its `base`
(or that exists when no `base` was given) is a conflict and nothing is pushed; a failed build is
still committed, tagged `[does-not-compile]`.
`git_for_each_ref`, `git_push_delete` and the nightly `ProposalBranchPruner` (Spock's old
"git-agent branches" list, "Discard branch", and the cleanup of merged `git-agent/…` branches on
`ai/`) were retired on 2026-11-20 (enhancement #4 phase E): proposal branches go to git-agent's fork
and become pull requests, whose fork branches the PR scanner deletes after a merge or close. With
the PR flow off they are pushed to origin as before, and deleted by hand.

Commit-message tags on write-back commits: `[git-agent]` always; `[max-retries]` when
`generate_with_plan` ran out of attempts without an ACCEPT; `[does-not-compile]` when the build
check still failed after the retry. Reports from the tools that build (`fix_issue`,
`add_unit_tests`, `generate_with_plan`) have a **Build check:** line and, on failure, the tail of
the build output.

## Build quality gates

`./gradlew check` runs:
- **Spotless** (google-java-format) — `compileJava` depends on `spotlessApply`; sources are
  auto-formatted on every build.
- **PMD 7.29.0** (shared `blantz-pmd-ruleset.xml` from build-logic) — `pmdMain` runs after `test`;
  `pmdTest` is disabled.
- **JUnit 6 tests** — unit tests per class; the git layer and tools are tested end-to-end against
  throwaway local repos (a bare "server" repo on disk used as the configured remote URL) with
  mocked `OllamaChatModel`s, so no network or Ollama is needed.
- **JaCoCo** — `jacocoTestCoverageVerification` at LINE ≥ 0.95 and BRANCH ≥ 0.95, wired into
  `check` (`GitAgentApplication` is excluded).

## Git workspace layout

```
{git-agent.workspace}/
  repos/{repo}.git/       bare cache; fetch refspec +refs/heads/*:refs/heads/*, fetch --prune per run
  work/{repo}/{label}/    per-run clone; label = "tool-name/yyyyMMdd-HHmmss-xxxx"
  new/{repoName}/         scaffolded new repos created by create_app; persisted permanently
```

Per-run clones are deleted in a `finally` block. The bare cache is never deleted; it is the
object store every clone hard-links from, so a run costs one `git fetch` plus a local clone.

## Licence headers

Every new file carries the licence notice (cluster-build#55; the rule is in `~/git/ai/CLAUDE.md`,
"Licence headers on every new file"). Java: Spotless adds it on compile. Shell, Python, JavaScript
and TypeScript: add `# SPDX-License-Identifier: GPL-3.0-or-later` and
`# Copyright (C) 2026 Brian Lantz` (`//` in JS/TS) after any `#!` line, or run
`python3 ../cluster-build/ops/lint/licence_headers.py apply .`. CI's lint fails a push without them.

# git-agent — Autonomous AI Coding Agent

Spring Boot 3.5.16 service (port **8082**) that exposes seven AI-powered tools, plus four
model-free repo tools for Spock (`git_ls_tree`, `git_cat_file`, `git_apply_files`,
`git_push_delete`), over the MCP
protocol (HTTP JSON-RPC 2.0). Most tools accept a `repo:branch:path` ref, clone the branch into a per-run
working directory (a `git clone --local` of a bare cache), run one or more LLM pipelines, and
return a markdown result. Write-back tools commit to
a `git-agent/<tool>/<source-branch>/<timestamp>` proposal branch and push to origin — the source
branch is never modified. `create_app` works differently: it scaffolds a new repo from scratch in
`{workspace}/new/` rather than operating on an existing one.

## Build & run

Build through the composite build in `~/git/ai/cluster-build`, which substitutes the `com.lantz:*`
libraries (mcpserver, mcp-api) from source — no `publishToMavenLocal` step:

```bash
cd ~/git/ai/cluster-build
./check-all.sh git-agent             # Spotless + PMD + tests + coverage
./gradlew :git-agent:bootJar         # fat JAR in ~/git/ai/git-agent/build/libs
```

A standalone `./gradlew bootJar` in this directory also works, but resolves the libraries from
`~/.m2` (refresh them with `./gradlew publishLibraries` in cluster-build).

```bash
./run.sh               # start on port 8082 (plain java -jar, no special JVM flags needed)
./run.sh -d            # remote debug port 5005 (suspends until debugger attaches)
./run.sh -d 5006       # remote debug on custom port
```

Deployed as the launchd system daemon `com.lantz.git-agent` on defiant (plist in `deploy/`, runs
`run.sh` from this checkout). `./deploy.sh` runs `check-all.sh git-agent`, rebuilds the jar and calls
`./restart.sh` (`cluster-build/ops/restart-service.sh`: `launchctl kickstart` + wait for
`/actuator/health`). Claude runs `deploy.sh` only after the user approves each deploy.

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
(planner/coder/critic → model, endpoint, context, live up/down), in-flight tool runs with elapsed
time, the last 50 finished runs (outcome, duration, report headline or exception, proposal
branch), and the effective config. It polls `GET /api/status` every 5 s and
`GET /api/status/ollama` every 30 s. Run history is in memory only — it is empty after a restart.

## Source layout

```
src/main/java/com/lantz/gitagent/
├── GitAgentApplication.java       Spring Boot entry; scans com.lantz.gitagent + com.lantz.mcp
├── config/
│   ├── GitAgentProperties.java    @ConfigurationProperties(prefix="git-agent") — workspace,
│   │                              sshKey, repos map, commit identity, gitTimeout, report limits,
│   │                              newRepoUrlTemplate, nested Verify (verify.*)
│   ├── OllamaConfig.java          Creates four OllamaChatModel beans: plannerChatModel,
│   │                              coderChatModel, critic1ChatModel, critic2ChatModel
│   └── OllamaHealthIndicator.java Actuator "ollama" health: GET /api/tags on each endpoint, checks
│                                  configured models are present; also logged at startup
├── git/
│   ├── GitRef.java                Parses + validates repo:branch[:path]; resolveInside() rejects
│   │                              paths escaping a root (.. / absolute / into .git); branch names
│   │                              starting with '-' or containing forbidden ref chars rejected
│   ├── GitRunner.java             Runs git via ProcessRunner with GIT_SSH_COMMAND (BatchMode,
│   │                              accept-new, -i key only if the file exists), GIT_TERMINAL_PROMPT=0,
│   │                              GIT_AUTHOR_* / GIT_COMMITTER_*; run() throws GitException on
│   │                              non-zero exit or timeout; test() returns exit==0 for probes
│   └── GitWorkspace.java          Bare cache under repos/ (fetch refspec +refs/heads/*:refs/heads/*,
│                                  fetch --prune under a per-repo lock); checkout() = refresh cache +
│                                  git clone --local into work/{repo}/{label} + origin re-pointed at
│                                  the server; startProposalBranch(); pushProposalBranch(); remove();
│                                  newRunId() = timestamp + random suffix
├── mcp/
│   └── GitAgentMcpTools.java      Implements McpToolProvider; registers all eleven tools;
│                                  mcpServerName() = "git-agent"; every handler goes through
│                                  run(), which records the call in ToolRunTracker
├── status/
│   ├── ToolRunTracker.java        In-memory in-flight map + last 50 finished runs; track() wraps a
│   │                              call, passes result/exception through; parses the report's
│   │                              headline and git-agent/… proposal branch
│   ├── ToolRun.java               Record shown on the page (id, tool, args summary, times,
│   │                              outcome running/ok/error, detail, branch)
│   └── StatusController.java      GET /api/status (service, config, tools, runs) and
│                                  GET /api/status/ollama (OllamaHealthIndicator); page is
│                                  src/main/resources/static/index.html
├── tools/
│   ├── ToolSupport.java           Package-private helpers: chat/chatProse/chatCode, parallel
│   │                              critics, read/write, accept/discard + diff report fragments
│   ├── ReviewPipeline.java        Coder rewrite → git diff → restore original → Critic1 ∥ Critic2
│   │                              (critics skipped when the Coder changes nothing)
│   ├── BuildVerifier.java         Links included sibling builds (../build-logic) next to the clone,
│   │                              then runs git-agent.verify.command (sh -c) in it; PASSED /
│   │                              FAILED / SKIPPED (disabled, or ./gradlew missing); output tail
│   ├── RepoReadTools.java         git_ls_tree / git_cat_file: JSON reads of the bare cache (Spock)
│   ├── ApplyChangeTool.java       git_apply_files: reviewed whole files → base-blob check → build
│   │                              check → commit + push git-agent/apply/<branch>/<run> (Spock)
│   ├── ReviewFileTool.java        Read-only: ReviewPipeline on one file
│   ├── DeepCodeReviewTool.java    Read-only: ReviewPipeline per .java file (FileWalker), capped at
│   │                              deep-review-max-files; per-file failures reported, run continues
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
│   └── CreateAppTool.java         Scaffold: Plan (numbered file list) → Coder one call per file
│                                  (plan + earlier files as context) → write → git init + commit;
│                                  falls back to one multi-file call if no paths parse from the plan;
│                                  binary paths skipped; refuses an existing new/{repoName}
└── util/
    ├── FileWalker.java            Resolves a path in the tree to sorted .java files; always excludes
    │                              src/test/ at any depth; repoRelativePath() uses forward slashes
    ├── LlmText.java               prose(): strips <think>…</think>; code(): also unwraps markdown
    │                              fences (largest block); truncateLines() for reports
    ├── JavaSource.java            stripComments() (literal/text-block aware), sameCode()
    └── ProcessRunner.java         Process with timeout; stdout/stderr redirected to temp files
```

## Tool summary

| MCP tool name | Class | Mode | Model pipeline |
|---|---|---|---|
| `review_file` | `ReviewFileTool` | Read-only | Coder → diff → Critic1 ∥ Critic2 |
| `deep_code_review` | `DeepCodeReviewTool` | Read-only | Same pipeline per file (FileWalker, capped) |
| `document_file` | `DocumentFileTool` | Write-back | Coder (Javadoc) → comments-only check → commit + push |
| `add_unit_tests` | `AddUnitTestsTool` | Write-back | Coder (test gen) → build → repair once → commit + push |
| `fix_issue` | `FixIssueTool` | Write-back | Coder (minimal fix) → build → retry once → commit + push |
| `generate_with_plan` | `GenerateWithPlanTool` | Write-back | Plan → Sanity → Coder → Build → Critics → Acceptance (loop) |
| `create_app` | `CreateAppTool` | Scaffold | Plan (file tree) → Coder (per file) → write → git init + commit |
| `git_ls_tree` | `RepoReadTools` | Read-only | None. `ref` `repo:branch[:dir]` → JSON `{files[], truncated}` (≤ 5000); no ref → `{repos[]}` |
| `git_cat_file` | `RepoReadTools` | Read-only | None. `ref` `repo:branch:path` → JSON `{path, blob, content}` (≤ 1 MB, text only) |
| `git_push_delete` | `ApplyChangeTool` | Write-back | None. `ref` `repo:git-agent/…` → deletes that branch from the server → JSON `{branch, deleted}`; any other branch is refused (Spock's "Discard branch") |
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

Commit-message tags on write-back commits: `[git-agent]` always; `[max-retries]` when
`generate_with_plan` ran out of attempts without an ACCEPT; `[does-not-compile]` when the build
check still failed after the retry. Reports from the tools that build (`fix_issue`,
`add_unit_tests`, `generate_with_plan`) have a **Build check:** line and, on failure, the tail of
the build output.

### create_app type → tech stack

| `type` value | Stack scaffolded | Repo suffix (multi-type) |
|---|---|---|
| `react` (alias: none) | Vite 5 + React 18 + TypeScript + CSS modules | `-web` |
| `react-native` (aliases: `reactnative`, `mobile`) | Expo SDK + TypeScript + Expo Router | `-mobile` |
| `backend` (aliases: `api`, `server`, `spring`) | Spring Boot 3 + Java 21 + Gradle (Kotlin DSL) | `-api` |

Multiple types are separated by `+` or `,` (e.g. `react+backend`). Each gets its own repo.
Output is written to `{workspace}/new/{repoName}/` as a committed git repo ready to push.

## Configuration reference

All properties in `src/main/resources/application.properties`.

### Service

| Property | Default | Notes |
|---|---|---|
| `server.port` | `8082` | HTTP listen port |
| `mcp.server.http` | `true` | Enables McpController from mcpserver library |
| `mcp.server.name` | `git-agent` | MCP initialize handshake identity |

### Git workspace

| Property | Default | Notes |
|---|---|---|
| `git-agent.workspace` | `${user.home}/ai-env/git-agent-workspace` | Root dir; `repos/`, `work/` (and `new/`) created automatically; startup fails if not writable |
| `git-agent.ssh-key` | blank | Blank (chosen 2026-11-10): the default SSH identity / `~/.ssh/config`. A path is passed as `ssh -i` only if the file exists (otherwise a warning is logged and the default is used) |
| `git-agent.git-timeout` | `PT10M` | Per git command; the process is killed after this |
| `git-agent.commit-name` | `git-agent` | Git author/committer name on all proposal commits |
| `git-agent.commit-email` | `git-agent@local` | Git author/committer email |
| `git-agent.repos.<name>` | — | Short-name → remote URL, e.g. `Ai-router=ssh://brian@synology.blantz.net:29418/Ai-router.git` |
| `git-agent.new-repo-url-template` | `ssh://brian@synology.blantz.net:29418/{name}.git` | Remote shown in `create_app` push instructions |

### Reports and build check

| Property | Default | Notes |
|---|---|---|
| `git-agent.deep-review-max-files` | `25` | Files reviewed per `deep_code_review` call; the rest are listed |
| `git-agent.report-max-diff-lines` | `300` | Diff / generated-code lines per report section; full change is on the branch |
| `git-agent.verify.enabled` | `true` | Build check before write-back commits |
| `git-agent.verify.command` | `./gradlew compileJava compileTestJava -PskipFrontend --console=plain -q` | Run via `sh -c` in the clone root; skipped if it starts with `./` and that file is absent |
| `git-agent.verify.timeout` | `PT15M` | Build is killed and counted as failed after this |
| `git-agent.prune.enabled` / `.cron` | `true` / `0 30 3 * * *` | `ProposalBranchPruner`: daily, deletes every repo's `git-agent/<tool>/<source>/<run>` branches already merged into `<source>` (`git merge-base --is-ancestor`; squash merges aren't detected). Unmerged branches are never deleted. Scheduling enabled in `GitAgentApplication` |
| `git-agent.verify.included-branch` | `master` | Branch of a sibling build a repo includes (`includeBuild '../build-logic'`). Before the check, `BuildVerifier` links `work/<repo>/<tool>/<name>` to a shared clone `{workspace}/included/<name>` (`GitWorkspace.includedBuild`: from the server, reset at most every 60 s). Without it every app repo's check failed with "Included build … does not exist" (found 2026-11-11) |

The build check runs in the per-run clone with the service's own JDK and `~/.gradle`. A clone is
a standalone build (not the composite), so for the cluster repos the `com.lantz:*` libraries must be
in `~/.m2` on the git-agent host (`cd ~/git/ai/cluster-build && ./gradlew publishLibraries`), and Spotless's `spotlessApply` will reformat generated files as part of
`compileJava` — which is why files are staged after the check.

### Ollama models

Hosts, models and `num_ctx` come from the shared cluster file:
`application.properties` imports `${cluster.config:~/ai-env/cluster/cluster.properties}` (canonical copy
`~/git/ai/cluster-build/config/cluster.properties`, the same file the router reads) and each property
below is `${cluster.<key>:<fallback>}`, the fallback being used only for a standalone run. Keep
`num_ctx` equal to the router's for the same host+model, or Ollama reloads the model on every switch.

| Property | Cluster key | Notes |
|---|---|---|
| `ollama.base-url` | `cluster.ollama.ultra64.url` | Planner, Coder, and Acceptance models (plan/code node) |
| `ollama.planner-model` | `cluster.model.plan` | Plan, Sanity-check, Acceptance judge |
| `ollama.planner-num-ctx` | `cluster.num-ctx.plan` | Planner context window (tokens) |
| `ollama.coder-model` | `cluster.model.code` | Code gen, doc, tests, fix |
| `ollama.coder-num-ctx` | `cluster.num-ctx.code` | Coder context window (tokens) |
| `ollama.critic-base-url` | `cluster.ollama.m2max.url` | Critic endpoint (critic node); blank = same as base-url |
| `ollama.critic-model` | `cluster.model.critic` | Both critics use the same model |
| `ollama.critic-num-ctx` | `cluster.num-ctx.critic` | Critic context window — the prompt carries the whole file plus the diff |
| `ollama.timeout` | — (`PT10M`) | ISO-8601 duration; applies to all four model beans |

Placement mirrors Ai-router's `ultra-plan` / `ultra-code` / `macstudio-critic*` backends in
`Ai-router/src/main/resources/backends.properties`.

The coder bean also sets `.think(false)` (hardcoded): qwen3.8 reasons by default, which only adds
latency to code/doc/test generation.

All four beans also set `.truncate(false)` (hardcoded in `OllamaConfig`, not a property). Ollama's
server-side default silently truncates a prompt that exceeds `numCtx` and answers from what's left,
with a normal `200` and no signal that content was dropped; `truncate(false)` makes Ollama return an
error instead, so an over-budget plan/coder/critic call fails loudly rather than the pipeline
silently working from a truncated source file or plan. In `deep_code_review` that failure is
reported for the one file and the review continues.

Model output is always cleaned before use (`LlmText`): `<think>…</think>` reasoning blocks are
removed from every response (qwen3-family models put them in the content), and file-producing
calls also have markdown fences unwrapped — models add them despite the "no fences" instruction.

## Key dependency notes

- **Spring Boot 3.5.16** — starter-web + starter-actuator. No Spring Data, no JPA.
- **LangChain4j BOM `1.23.0`** — only `langchain4j-ollama` is used (no `langchain4j-mcp` — git-agent
  is an MCP *server* via `com.lantz:mcpserver`, not an MCP client). No `@AiService` interfaces.
  All LLM calls are direct `OllamaChatModel.chat(UserMessage.from(…)).aiMessage().text()`.
- **`com.lantz:mcpserver:2.1.0`** — the MCP server library (built on the official MCP Java SDK);
  provides `McpController` (Streamable HTTP, JSON-RPC 2.0) and `McpToolProvider`, and brings
  `com.lantz:mcp-api` (`ToolDefinition`, `ToolParameter`) transitively. Inside cluster-build it is
  substituted from `~/git/ai/mcpserver` source. The component scan includes `com.lantz.mcp`
  (`@ComponentScan({"com.lantz.gitagent", "com.lantz.mcp"})`) for this library's beans.
  `mcp.server.session-recovery=true` serves a client's stale `Mcp-Session-Id` on a fresh session
  after a restart instead of answering 404.
- **Logback 1.5.34** — force-pinned via `resolutionStrategy` to prevent transitive downgrades
  that cause `AbstractMethodError` with Spring Boot 3.5.x.
- **Java 27**, Spotless, PMD and JaCoCo all come from the `lantz.app-conventions` plugin
  (`~/git/ai/build-logic`).
- **No Lombok** — manual getters/setters in `GitAgentProperties`; no annotation processors.
- **No ONNX, no gRPC, no native libs** — no JVM flags required.

## Build quality gates

`./gradlew check` runs:
- **Spotless** (google-java-format) — `compileJava` depends on `spotlessApply`; sources are
  auto-formatted on every build.
- **PMD 7.29.0** (shared `lantz-pmd-ruleset.xml` from build-logic) — `pmdMain` runs after `test`;
  `pmdTest` is disabled.
- **JUnit 5 tests** — unit tests per class; the git layer and tools are tested end-to-end against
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

## Architectural decisions

1. **Bare cache + per-run `git clone --local`** (not `git worktree`) — a local clone hard-links
   the cache's objects, so it is nearly as cheap as a worktree, but each run is independent: any
   number of runs can check out the same branch at once (worktrees refuse a branch that is already
   checked out), there is no worktree registry to prune, and cleanup is deleting a directory. The
   clone's `origin` is re-pointed at the server, so the proposal branch is created in the clone and
   pushed straight to the server — nothing accumulates in the cache. The cache's fetch refspec is
   set explicitly because `git clone --bare` configures none (a plain `git fetch` would then never
   move the cached branches). Fetch + clone run under a per-repo lock.

2. **Proposal branches only** — all write-back tools create a `git-agent/…` branch and push it.
   The human decides whether to `git merge` or `git push origin --delete`. Source branches are
   read-only from git-agent's perspective.

3. **Parallel critics via `CompletableFuture.allOf()`** — Critic1 (correctness/bugs) and Critic2
   (design/security) run simultaneously in `ReviewFileTool`, `DeepCodeReviewTool`, and
   `GenerateWithPlanTool`. Latency is max(critic1, critic2) instead of sum.

4. **Acceptance loop in `GenerateWithPlanTool`** — the planner model acts as an acceptance judge
   after each coder attempt. On REWORK, synthesized critic feedback is fed back to the coder (up
   to `MAX_CODER_ATTEMPTS = 3`). After the loop, the best result is committed regardless of
   verdict, tagged `[max-retries]` in the commit message if retries were exhausted.

5. **Plan sanity check** — between the planner and coder stages, a second planner call verifies
   the plan addresses the original requirement. One revision pass is attempted if gaps are found.
   The sanity-check response is APPROVED (case-insensitive startsWith, after reasoning blocks are
   stripped) or a bulleted gap list.

6. **No `@AiService` or tool wiring** — all LLM calls are direct `model.chat()` invocations.
   No LangChain4j agent proxies, no `@Tool` annotations. There is no ambiguity issue (unlike
   ai-router's five `OllamaChatModel` beans), but `@Qualifier` is still used for clarity since
   all four beans share the same type.

7. **`FileWalker` always excludes `src/test/`** — the exclusion is structural (path segment check
   `src` followed by `test`), not a glob. Applies at any depth in the tree. Test sources must be
   added by the user; git-agent only reads and generates main sources.

8. **`ReviewPipeline` restores originals** — after writing the Coder's revision and running
   `git diff`, it immediately writes the original content back, so each file's diff is isolated
   and nothing is ever staged by the read-only tools.

9. **Non-interactive SSH** — `GIT_SSH_COMMAND` sets `BatchMode=yes` (a missing credential fails
   instead of hanging) and `StrictHostKeyChecking=accept-new` (first contact records the host key
   without prompting; a changed key is still rejected). The dedicated key is added with
   `-i … -o IdentitiesOnly=yes` only when the file exists. Commit identity is injected via
   environment variables, not from `~/.gitconfig`.

10. **Validate refs once, in `GitRef`** — tool arguments come from an LLM via the router, so every
    tool parses its ref with `GitRef`, resolves paths with `GitRef.resolveInside`, and never
    passes caller text to git where it could be read as an option.

11. **Verify generated code before committing** — write-back tools compile with `BuildVerifier`
    and feed compiler output back to the Coder once (`generate_with_plan`: as the rework feedback).
    Code that still fails is committed anyway but tagged `[does-not-compile]`, matching the
    `[max-retries]` approach: the human always gets the best attempt plus the reason.

12. **Status from an in-memory tracker, not logs or a database** — `ToolRunTracker` wraps every
    MCP call at the single dispatch point (`GitAgentMcpTools.run()`), so the tools themselves know
    nothing about it. History is bounded (50 runs) and lost on restart, which is fine for "what is
    it doing / what did it just do"; the full report still goes back to the caller and the change
    is on its proposal branch. The tracker sees the run end even when the router's MCP client has
    already timed out, which is the case the page is most useful for.

## Integration with ai-router

git-agent is an MCP server consumed by the ai-router (`~/git/ai/Ai-router`). The ai-router's
`ExternalMcpRegistry` discovers git-agent's tools and proxies them to Claude Code. The router's
entry is in `Ai-router/src/main/resources/mcp.properties`:

```properties
mcp.http.servers[0].name=git-agent
mcp.http.servers[0].url=${cluster.git-agent.url}
mcp.http.servers[0].timeout-seconds=3600
mcp.http.servers[0].enabled=true
mcp.http.servers[0].keyword-match=all
```

`keyword-match=all` makes a chat message trigger a tool only when it contains every word of the
tool's name. How to call and test every tool: [`docs/TESTING.md`](docs/TESTING.md).

`timeout-seconds` matters: the router's default per-call timeout is 90 s, and these tools run for
many minutes. To use git-agent directly from Claude Code instead, the `~/.claude.json` entry is:

```json
{
  "mcpServers": {
    "git-agent": {
      "type": "http",
      "url": "http://defiant.blantz.net:8082/mcp",
      "timeout": 3600000
    }
  }
}
```

`timeout` is milliseconds. `generate_with_plan` with three coder attempts and build checks can run
20+ minutes; `deep_code_review` at the 25-file cap and `create_app` (one call per file, per
component) are similar. Set it generously.

Both projects use `com.lantz:mcpserver:2.1.0`. If the mcpserver library changes, run
`./check-all.sh mcpserver` in cluster-build (it checks every dependent) and redeploy both.

The ai-router's own repo (`Ai-router`) is registered in `git-agent.repos.Ai-router`, so git-agent
can review and propose changes to the router codebase directly.

## Adding a new tool

1. Create `src/main/java/com/lantz/gitagent/tools/MyTool.java` — `@Component`, inject the
   `OllamaChatModel` beans you need via `@Qualifier`, plus `GitWorkspace`, `GitRunner`,
   `BuildVerifier` and `GitAgentProperties` as needed (scaffold tools like `CreateAppTool` only
   need `GitRunner` and `GitAgentProperties`).
2. Register it in `GitAgentMcpTools` — add a field, constructor parameter, and a
   `buildMyTool()` private method that returns a `ToolDefinition.of(name, description, params,
   matchPredicate, handler)`. Add the result to the `List.of(...)` in the constructor. The
   handler must be `(args, memoryKey) -> run("my_tool", args, () -> myTool.doIt(...))` — `run()`
   records the call in `ToolRunTracker` (so it appears on the status page) and wraps the report
   as the MCP text block. Pass the same name as the `ToolDefinition`.
3. Parse the ref with `GitRef.parse()` / `parseWithPath()` and resolve paths with
   `ref.resolve(treeDir)` or `GitRef.resolveInside()` — never `new File(treeDir, userPath)`.
4. For **read-only** tools: `File tree = workspace.checkout(repo, branch, "my-tool/" +
   GitWorkspace.newRunId())`, then run your pipeline in `try { … } finally { workspace.remove(tree);
   }`.
5. For **write-back** tools: also call `workspace.startProposalBranch(tree, proposalBranch)` after
   checkout, run `verifier.verify(tree)` before committing, then
   `workspace.pushProposalBranch(tree, proposalBranch)`. Proposal branch name convention:
   `git-agent/<tool-slug>/<source-branch>/<runId>`.
6. Clean model output with `ToolSupport.chatProse()` / `chatCode()` rather than calling the model
   directly.
7. For **scaffold** tools (new repo): create the directory under `{workspace}/new/` (refuse an
   existing one), write files, then `git init -b main`, `git add .`, `git commit`. No
   `GitWorkspace` needed.
8. Add unit tests in `src/test/java/com/lantz/gitagent/tools/MyToolTest.java` — see the existing
   tool tests for the local-repo + mocked-model fixtures. Coverage must stay ≥ 95% line and branch.

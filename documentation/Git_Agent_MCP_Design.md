# Git Agent MCP Service — Design

**Status:** Implemented — seven tools, build verification and a status page; runs on `defiant`
next to the router (refreshed 2026-10-28 to match the code)  
**Depends on:** Ollama on the plan/code node and the critic node (hosts and models from
`~/git/ai/cluster-build/config/cluster.properties`), Synology git server over SSH
(Forgejo, `synology.blantz.net:2222`; GitBlit on 29418 until 2026-11)  
**Related:** operational reference in `../CLAUDE.md` and `../README.md`

---

## 1. Overview

`git-agent` is a standalone Spring Boot service that exposes git-aware code operations as MCP
tools. The router imports it as an external HTTP MCP server (`net.blantz:mcpclient`) and advertises
its tools to Claude Code alongside the cluster's own tools. From the client's perspective, calling
`review_file`, `add_unit_tests` or `fix_issue` is identical to calling any other MCP tool — the git
operations, Ollama inference, build checks and diff generation are all inside the service.

### Problem it solves

The router's original `review_file` pipeline read file content and passed it as raw text to the
Coder and Critics. That forced chunking (4 000 chars per chunk, driven by the 8 k context window of
the 7b models of the time), produced bullet-point suggestions rather than an actionable revised
file, and meant Critics reviewed the original code rather than a proposed change.

Passing a git reference (`repo:branch:filepath`) instead of raw content fixes all three problems:

| Original router pipeline | git-agent pipeline |
|---|---|
| Router reads file, chunks at 4 000 chars | Service checks the branch out via git; whole file, no chunking |
| Coder returns bullet-point suggestions | Coder returns a complete revised file |
| Critics review the original code | Critics review a compact `git diff` |
| No traceability | Every operation tied to a repo/branch/commit |
| No write-back | Write-back tools push a proposal branch; the source branch is never touched |
| No ground truth | Generated code is compiled before it is committed |

---

## 2. Infrastructure

### 2.1 Placement

git-agent runs on **`defiant`** (Mac Studio M1 Ultra 128GB, `10.0.0.247`), co-located with the
router (`defiant.blantz.net:8080`); git-agent listens on `:8082`. It does no inference itself — every
model call goes over the LAN to Ollama on the plan/code and critic nodes, which are the same
placements as the router's `ultra-plan` / `ultra-code` / `macstudio-critic*` backends. Hosts, models
and `numCtx` are read from the shared `cluster.properties` (the same file the router reads), so the
two always agree:

| Role | Node | Endpoint key | Model key | `numCtx` key |
|---|---|---|---|---|
| Planner (plan, sanity check, acceptance judge, `create_app` file plan) | M1 Ultra 64GB (plan/code) | `cluster.ollama.ultra64.url` | `cluster.model.plan` | `cluster.num-ctx.plan` |
| Coder (revise, fix, Javadoc, tests, generate, scaffold) | M1 Ultra 64GB (plan/code) | `cluster.ollama.ultra64.url` | `cluster.model.code` | `cluster.num-ctx.code` |
| Critic 1 (correctness) and Critic 2 (design/security) | M2 Max (critic/vision) | `cluster.ollama.m2max.url` | `cluster.model.critic` | `cluster.num-ctx.critic` |

Model settings that are hardcoded in `OllamaConfig` rather than properties:

- **Coder `.think(false)`** — `qwen3.8` reasons by default, which only adds latency to code output.
  The planner prompts instead start with `/think`.
- **`.truncate(false)` on all four beans** — Ollama otherwise silently truncates a prompt longer
  than `numCtx` and answers from what is left. With it off, an over-budget call fails loudly.
- One `ollama.timeout` (`PT10M`) for all four beans.

Model output is always cleaned (`LlmText`): `<think>…</think>` blocks are stripped from every
response, and file-producing calls also have markdown fences unwrapped.

Critic 1 and Critic 2 are separate beans on the same model and run in parallel
(`CompletableFuture`), so a review costs max(critic1, critic2), not the sum.

The `OllamaHealthIndicator` checks at startup, on `/actuator/health` and on the status page that
each endpoint answers `/api/tags` and has its configured models pulled.

### 2.2 Git server access

- Git server: Forgejo on the Synology NAS, SSH on port 2222 (GitBlit on 29418 before 2026-11).
- Repos are addressed by short name mapped to full SSH URLs in `application.properties`, e.g.
  `git-agent.repos.Ai-router=ssh://git@synology.blantz.net:2222/ai/Ai-router.git`.
- The service shells out to the system `git` binary (`GitRunner` → `ProcessRunner`) — no JGit.
- Every git command is non-interactive: `GIT_SSH_COMMAND` sets `BatchMode=yes` (a missing
  credential fails instead of hanging) and `StrictHostKeyChecking=accept-new`;
  `GIT_TERMINAL_PROMPT=0`; commit identity comes from `GIT_AUTHOR_*` / `GIT_COMMITTER_*`, not
  `~/.gitconfig`. Each command is killed after `git-agent.git-timeout` (`PT10M`).

#### SSH key (optional)

`git-agent.ssh-key` defaults to `${user.home}/.ssh/id_git_agent`. If that file exists it is passed
as `-i … -o IdentitiesOnly=yes`; if not, the default SSH identity and `~/.ssh/config` are used and
a warning is logged at startup. On `defiant` no dedicated key exists, so the service uses the
host's normal identity for the Synology. To give git-agent its own key:

```bash
ssh-keygen -t ed25519 -f ~/.ssh/id_git_agent -C "git-agent@defiant" -N ""
cat ~/.ssh/id_git_agent.pub     # authorise this on the Synology git account
GIT_SSH_COMMAND="ssh -i ~/.ssh/id_git_agent -o IdentitiesOnly=yes" \
  git ls-remote ssh://git@synology.blantz.net:2222/ai/Ai-router.git   # smoke test
```

### 2.3 Local workspace layout

```
{git-agent.workspace}/              default ${user.home}/ai-env/git-agent-workspace
├── repos/
│   ├── Ai-router.git/              bare cache; fetch refspec +refs/heads/*:refs/heads/*
│   └── ingest-watcher.git/
├── work/
│   └── {repo}/{tool}/{runId}/      per-run clone; deleted in a finally block
└── new/
    └── {repoName}/                 create_app output; kept
```

`repos/` and `work/` are created at startup; startup fails if the workspace is not writable.

**Checkout = bare cache + `git clone --local`, not `git worktree`.** Per call, under a per-repo
lock, `GitWorkspace.checkout()`:

1. clones the bare cache on first use (`git clone --bare`);
2. sets `remote.origin.fetch` to `+refs/heads/*:refs/heads/*` (a bare clone configures no
   refspec, so a plain fetch would never move the cached branches) and runs `git fetch --prune`;
3. checks the branch exists, then `git clone --local --branch={branch}` into
   `work/{repo}/{tool}/{runId}` — a local clone hard-links the cache's objects, so it is nearly as
   cheap as a worktree;
4. re-points the clone's `origin` at the server, so a proposal branch is pushed straight to the
   Synology and nothing accumulates in the cache.

Because every run has its own clone, any number of runs can use the same branch at once (worktrees
refuse a branch that is already checked out), and cleanup is deleting one directory. There is no
startup sweep of `work/`; if the JVM is killed mid-run its clone is left behind and can be deleted
by hand.

`runId` is `yyyyMMdd-HHmmss-xxxx` (timestamp plus 4 random hex digits), so two runs in the same
second never collide.

### 2.4 Proposal-branch model

All write-back tools (`document_file`, `add_unit_tests`, `fix_issue`, `generate_with_plan`) follow
a **propose-don't-commit-to-source** model:

1. In the per-run clone, a branch `git-agent/{tool-slug}/{source-branch}/{runId}` is created from
   the source branch (e.g. `git-agent/fix-issue/main/20261028-143022-9f3a`).
2. The change is committed there and pushed to the git server (`git push origin
   refs/heads/{proposal}`).
3. The clone is deleted. The source branch is never modified.

The report always names the branch and commit, and ends with:

| Action | Command |
|---|---|
| Accept | `git fetch origin && git merge origin/{proposal}` |
| Discard | `git push origin --delete {proposal}` |

Commit-message tags: `[git-agent]` always; `[does-not-compile]` when the build check still failed
after the retry; `[max-retries]` when `generate_with_plan` ran out of attempts without an ACCEPT.
The best attempt is always committed, with the tag saying why it may need work.

`review_file` and `deep_code_review` are read-only and never create a branch. `create_app` writes a
new local repo instead (Section 4.7).

### 2.5 Ref validation

Tool arguments come from an LLM via the router, so they are validated once, in `GitRef`:
`repo:branch[:path]` is parsed, branch names starting with `-` or containing characters git forbids
in refs are rejected, and paths are resolved with `GitRef.resolveInside()`, which rejects `..`,
absolute paths and paths into `.git`. Caller text is never passed to git where it could be read as
an option.

---

## 3. Router Integration

### 3.1 Import mechanism

The router supports two MCP import modes via `mcpclient`:

- **Subprocess JAR** — JAR in `src/main/resources/mcp/`, launched at startup, stdio transport
  (this is how `mcpsample` runs).
- **HTTP endpoint** — external service at a configured URL, MCP JSON-RPC over HTTP.

git-agent uses the **HTTP endpoint** mode. It is a long-running service with its own process,
because it keeps the bare clone cache between calls, runs for many minutes per call, and can be
restarted or redeployed without touching the router.

```properties
# Ai-router src/main/resources/mcp.properties
# (The base URL is the host; the client appends /mcp itself.)
mcp.http.servers[0].name=git-agent
mcp.http.servers[0].url=${cluster.git-agent.url}
mcp.http.servers[0].timeout-seconds=3600
mcp.http.servers[0].enabled=false                # currently off in the router; remove to enable
# mcp.http.servers[0].protocol-version=2025-11-25 # pin if the handshake's version probe fails
```

`timeout-seconds` matters: the router's default per-call timeout
(`mcp.external.tool-timeout-seconds`) is 90 s, and `generate_with_plan`, `deep_code_review` and
`create_app` routinely run 20+ minutes. If the router does give up, git-agent keeps running the call
to completion; its status page shows how it ended.

The router's `ExternalMcpRegistry` connects each enabled `mcp.http.servers[*]` entry at startup and
discovers its tools via `listTools()`; a server that is down at startup is retried by its health
check, so the router starts fine without git-agent. The tools reach `ClusterMcpTools` through
`ClusterConfig.allToolDefinitions()` and are advertised to Claude Code. The router's dashboard
(`/api/status`) probes git-agent live as `mcp_git-agent`.

git-agent can also be used from Claude Code directly, without the router — see the
`~/.claude.json` entry in `../CLAUDE.md`.

### 3.2 Tool name prefix

Through the router, tools are advertised under the router's MCP server name, `private-cluster`:

```
mcp__private-cluster__review_file
mcp__private-cluster__document_file
mcp__private-cluster__add_unit_tests
mcp__private-cluster__fix_issue
mcp__private-cluster__deep_code_review
mcp__private-cluster__generate_with_plan
mcp__private-cluster__create_app
```

---

## 4. MCP Tool Definitions

Tools registered in `GitAgentMcpTools`, in this order:

| Tool | Class | Mode | Parameters |
|---|---|---|---|
| `review_file` | `ReviewFileTool` | Read-only | `ref` (file) |
| `document_file` | `DocumentFileTool` | Write-back | `ref` (file, directory or repo) |
| `add_unit_tests` | `AddUnitTestsTool` | Write-back | `ref` (file, directory or repo) |
| `fix_issue` | `FixIssueTool` | Write-back | `ref` (file), `description` |
| `deep_code_review` | `DeepCodeReviewTool` | Read-only | `ref` (file, directory or repo) |
| `generate_with_plan` | `GenerateWithPlanTool` | Write-back | `ref` (target file), `description` |
| `create_app` | `CreateAppTool` | Scaffold | `description`, `baseName`, `type` |

`ref` is `repo:branch:path`, path relative to the repository root, e.g.
`Ai-router:main:src/main/java/net/blantz/airouter/service/ClusterService.java`. Tools that accept a
directory or repo resolve files with `FileWalker`: a `.java` file → that file; a directory → every
`.java` file under it, recursively and sorted; no path → the whole clone. `src/test/` is always
excluded, at any depth.

Every call goes through `GitAgentMcpTools.run()`, which records it in `ToolRunTracker` for the
status page (Section 7) and wraps the markdown report as one MCP text block. A tool that throws
(bad ref, unknown repo or branch, file not found) returns an MCP error result with the message.

---

### 4.1 `review_file`

**Purpose:** Coder + dual-Critic review of one file. The Coder produces a revised file; the Critics
review the diff between original and revised.

**Output:** `## Review: {path} @ {branch}` with the unified diff (cut to
`git-agent.report-max-diff-lines`), Critic 1 findings and Critic 2 findings. If the Coder changes
nothing, the report says so and the Critics are not run.

**Pipeline (`ReviewPipeline`, shared with `deep_code_review`):**

```
1. GitWorkspace.checkout(repo, branch, "review-file/{runId}")   → per-run clone
2. Read {path}                                                   → original
3. Coder — "Return the complete revised file with all improvements applied…
            Output ONLY the file content"                        → revised
4. Write revised; git diff --unified=5 -- {path}; write original back
                                                                 → diff (nothing staged)
5. Critic 1 (correctness: bugs, logic, edge cases, null safety)  ─┐ parallel;
   Critic 2 (design: SOLID/DRY, security, performance)           ─┘ both get path + original + diff
6. Delete clone; return report
```

---

### 4.2 `add_unit_tests`

**Purpose:** Generate a JUnit 5 + Mockito test class for each source file in scope that has none,
compile them, and commit them to one proposal branch.

**Output:** proposal branch, commit, build-check line, accept/discard commands, generated test
paths, skipped paths (test already exists, or the file is itself a `*Test.java`), files the Coder
returned nothing for, the diff, and the build output tail if the check failed.

**Pipeline:**

```
1. Checkout; FileWalker → source files (error if none)
2. git checkout -b git-agent/add-unit-tests/{branch}/{runId}
3. For each source file:
     test path = src/main/… → src/test/…, Foo.java → FooTest.java
     skip if that file exists (or source is *Test.java)
     Coder — JUnit 5 + Mockito, all public methods, mock dependencies → write test file
4. Build check (Section 5). If it fails:
     for each generated test whose path appears in the build output:
       Coder again with the compiler output + its previous version
     build check again
5. git add the generated tests; commit
   "Add unit tests for {path | n classes} [git-agent][ [does-not-compile]]"
6. Push the proposal branch; delete clone
```

For large repos prefer a directory ref — one proposal branch holds every generated test.

---

### 4.3 `fix_issue`

**Purpose:** Apply a described fix to one file, compile it, and commit it.

**Output:** issue, proposal branch, commit, build-check line, accept/discard commands, the diff, and
the build output tail if the check failed. "No changes" if the Coder returned nothing or identical
content (nothing is committed).

**Pipeline:**

```
1. Checkout; file must exist; git checkout -b git-agent/fix-issue/{branch}/{runId}
2. Coder — "Fix the following issue…: {description}. Apply the minimal change…
            Do not refactor unrelated code. Output ONLY the complete revised file"
3. Write; if git diff is empty → "No changes"
4. Build check. If it fails: Coder again with the original, its revision and the compiler
   output; write; build check again
5. git add; commit "Fix: {description} [git-agent][ [does-not-compile]]"
6. Push; delete clone
```

---

### 4.4 `document_file`

**Purpose:** Add or update Javadoc for all public classes, methods and fields in a file or every
`.java` file under a directory (or the repo), committed together on one proposal branch.

**Output:** proposal branch, commit, accept/discard commands, rejected files, and the diff.

**Pipeline:**

```
1. Checkout; FileWalker → files (error if none)
2. git checkout -b git-agent/document-file/{branch}/{runId}
3. For each file:
     Coder — "Add or update Javadoc… Preserve ALL existing code exactly…
              Do not add @author or @version tags"
     Reject the file (left untouched, listed in the report) if the output is empty or
     JavaSource.sameCode(original, revised) is false — i.e. anything other than comments changed
     Otherwise write and git add
4. If nothing staged → "No changes committed"
5. Commit "Add Javadoc to {path | n files} [git-agent]"; push; delete clone
```

There is no build check: a comments-only change cannot break compilation, and `sameCode()` (which
strips comments, aware of string literals and text blocks) is a stricter guard.

---

### 4.5 `deep_code_review`

**Purpose:** `review_file`'s pipeline over every `.java` file in a directory or the whole repo.
Replaced the router's paste-based `deep_code_review` and `review_directory`, which failed on large
inputs.

**Output:** `# Deep Code Review @ {branch}` with one section per file (diff, Critic 1, Critic 2 — or
"no suggested changes"), in path order. At most `git-agent.deep-review-max-files` (25) files are
reviewed; the rest are listed under "Not reviewed" with a hint to call again with a narrower path.
Read-only — no branch, no commit.

**Pipeline:**

```
1. Checkout once; FileWalker → files (error if none); take the first 25
2. For each file: ReviewPipeline.review() (Section 4.1, steps 2–5)
   A failure on one file (e.g. a prompt over numCtx, which truncate(false) turns into an error)
   is reported in that file's section and the run continues
3. Delete clone; return the aggregated report
```

---

### 4.6 `generate_with_plan`

**Purpose:** Multi-stage generation of one target file (new or existing) from a description, with a
plan sanity check before coding and an acceptance loop after it, committed to a proposal branch.

**Output:** proposal branch, commit, verdict (ACCEPT / REWORK), coder attempts used (of 3),
build-check line, a warning if retries ran out, accept/discard commands, the final plan, the
generated code (cut to `report-max-diff-lines`), blockers and suggestions from the acceptance judge,
and the build output tail if the last build failed.

**Pipeline overview:**

```
Description
    │
    ▼
[1] Planner (/think) ─► plan
    │
    ▼
[2] Sanity check ── APPROVED ───────────────────┐
    └── gaps ─► Planner revision (once) ────────┤
                                                ▼ final plan
[3] Coder ◄───────────────────────────────────────────────┐
    │                                                     │
    ▼                                                     │
    Build check ── failed ─► feedback = compiler output ──┤
    │ passed                                              │
    ▼                                                     │ (max 3
    Critic 1 ∥ Critic 2 (on the diff)                     │  attempts)
    │                                                     │
    ▼                                                     │
[4] Acceptance judge (planner model)                      │
    ├── ACCEPT ─► commit                                  │
    └── REWORK ─► feedback = REQUIRED CHANGES ────────────┘
                  (after attempt 3: commit the last attempt with
                   [max-retries] and/or [does-not-compile])
```

**Details:**

```
1. Checkout; target must not be a directory;
   git checkout -b git-agent/generate-with-plan/{branch}/{runId}
   If the target exists, its content is added to the Coder prompt
   ("modify rather than replace if appropriate")

2. Planner — "/think … numbered implementation plan … Output only the numbered plan"

3. Sanity check (planner model) — requirement + plan
   → response starting with APPROVED (case-insensitive), or a bulleted gap list
   If gaps: one revision call with requirement + plan + gaps → final plan

4. For attempt 1..3:
   a. Coder — target path + final plan + requirement [+ existing file]
      [+ "Previous attempt was rejected. Required changes: {feedback}"]
   b. Write; build check; git add; diff = git diff --cached --unified=5
   c. Build failed → skip critics; verdict REWORK; feedback = compiler output
      Build passed →
        Critic 1 ∥ Critic 2 on path + diff
        Acceptance judge (planner model) on requirement + plan + diff + both critic outputs,
          answering in a fixed format:
            1. PLAN COVERAGE  2. CRITIC FINDINGS (each BLOCKER or SUGGESTION)
            3. VERDICT: ACCEPT or REWORK  4. REQUIRED CHANGES (only if REWORK)
        ACCEPT only if "VERDICT: ACCEPT" appears and "VERDICT: REWORK" does not;
        feedback = text after "REQUIRED CHANGES:"
   d. ACCEPT or last attempt → stop; otherwise git restore --staged and loop

5. If the final diff is empty → "No changes", nothing committed
6. Commit "Implement: {description} [git-agent][ [max-retries]][ [does-not-compile]]"
7. Push; delete clone
```

**Notes:**

- All planner, judge and coder calls are direct `OllamaChatModel.chat()` calls — no `@AiService`.
- Critics re-run on every attempt that compiles, since the diff changes each pass.
- Unlike `review_file`, these critics see the diff only, not the original file — the target is
  usually new.

---

### 4.7 `create_app`

**Purpose:** Scaffold a new application from a description into a new local git repo, one repo
per component type.

**Parameters:**

| Parameter | Description |
|---|---|
| `description` | What the application should do |
| `baseName` | Repo name; letters, digits, `.`, `_`, `-`, starting with a letter or digit |
| `type` | One or more of `react`, `react-native` (aliases `reactnative`, `mobile`), `backend` (aliases `api`, `server`, `spring`), separated by `+` or `,` |

| Type | Stack | Repo name in a combination |
|---|---|---|
| `react` | Vite 5 + React 18 + TypeScript, CSS modules | `{baseName}-web` |
| `react-native` | Expo SDK + TypeScript + Expo Router | `{baseName}-mobile` |
| `backend` | Spring Boot 3 + Java 21 + Gradle (Kotlin DSL) | `{baseName}-api` |

A single type uses `baseName` as-is.

**Output:** `# App scaffolded: {baseName}`, then per repo: local path, number of files written,
files not generated (binary or empty), and push commands using `git-agent.new-repo-url-template`.

**Pipeline (per type):**

```
0. Before anything: refuse if any target {workspace}/new/{repoName} already exists, so a
   combination never half-overwrites an earlier scaffold
1. Planner (/think) — numbered list of every file to create, one line each, no .gitignore'd
   paths
2. Parse paths from the numbered list. For each path:
     binary extension (jar, png, ttf, …) → skip
     Coder — one call per file, with the description, stack notes, the full plan and the files
     generated so far (up to 40 000 chars of context) → file content (empty → skip)
   If no paths could be parsed: fall back to one Coder call that returns every file between
   "=== FILE: path ===" / "=== END ===" markers
3. Write files under new/{repoName}/ (paths resolved with GitRef.resolveInside; anything
   escaping the root is skipped). Zero files written → delete the directory and fail
4. git init -b main; git add .; commit "chore: initial scaffold — {description} [git-agent]"
```

No `GitWorkspace` or remote is involved; the user adds the remote and pushes.

---

## 5. Build Verification

Write-back tools that generate code compile it in the per-run clone before committing
(`BuildVerifier`). This gives the ground-truth signal LLM review cannot: the code compiles or it
does not.

| Property | Default | Notes |
|---|---|---|
| `git-agent.verify.enabled` | `true` | `false` → every check is SKIPPED |
| `git-agent.verify.command` | `./gradlew compileJava compileTestJava --console=plain -q` | Run with `sh -c` in the clone root |
| `git-agent.verify.timeout` | `PT15M` | The build is killed and counted as FAILED |

Results: **PASSED**, **FAILED** (non-zero exit, timeout, or could not start), or **SKIPPED**
(disabled, or the command starts with `./` and that file is not in the repo — e.g. a repo without
`./gradlew`). Only FAILED blocks; a SKIPPED check is reported but treated like a pass. The last 80
lines of output are kept for the report and the Coder.

| Tool | On a failed build |
|---|---|
| `fix_issue` | Coder retries once with the compiler output; re-check |
| `add_unit_tests` | Test files named in the compiler output are regenerated once with the errors; re-check |
| `generate_with_plan` | Critics and judge are skipped; the compiler output is the rework feedback for the next attempt (up to 3) |
| `document_file` | No build check (comments-only changes; see Section 4.4) |

Code that still fails is **committed anyway**, tagged `[does-not-compile]`, with a
`**Build check:** FAILED` line and the build-output tail in the report. This matches the
`[max-retries]` approach: the human always gets the best attempt plus the reason.

The build runs with the service's own JDK and `~/.gradle`. For the cluster repos that means the
`net.blantz:*` snapshots come from the `ai` org's Maven registry on Forgejo, where CI publishes them
(credentials in `~/.gradle/gradle.properties` on `defiant`; a per-run clone is a standalone build,
not the composite). Spotless's
`spotlessApply` reformats generated files as part of `compileJava`, which is why files are staged
after the check rather than before.

### Future: sandboxed test execution

The build check compiles but does not run tests. Running generated tests safely would need
isolation — e.g. delegating to sandboxed Docker containers on a separate host (no network,
`--cap-drop ALL`, resource limits) over HTTP, keeping that concern out of git-agent. Not started;
no sandbox host is in the cluster today.

---

## 6. Configuration

### 6.1 git-agent `application.properties`

```properties
server.port=8082
spring.application.name=git-agent

# MCP server identity
mcp.server.http=true
mcp.server.name=git-agent
mcp.server.version=0.0.1

# Show per-component details (incl. the "ollama" check) on /actuator/health
management.endpoint.health.show-details=always

# Restart with a stale Mcp-Session-Id serves it on a fresh session instead of 404 (mcpserver 2.1.0)
mcp.server.session-recovery=true

# Hosts, models and num_ctx from the shared cluster file; values after ':' are standalone fallbacks
spring.config.import=optional:file:${cluster.config:${user.home}/ai-env/cluster/cluster.properties}
# Planner, Sanity-Check, Acceptance and Coder on the plan/code node
ollama.base-url=${cluster.ollama.ultra64.url:…}
ollama.planner-model=${cluster.model.plan:…}
ollama.planner-num-ctx=${cluster.num-ctx.plan:32768}
ollama.coder-model=${cluster.model.code:…}
ollama.coder-num-ctx=${cluster.num-ctx.code:32768}
ollama.timeout=PT10M

# Critics on the critic node; defaults to base-url if not set
ollama.critic-base-url=${cluster.ollama.m2max.url:…}
ollama.critic-model=${cluster.model.critic:…}
ollama.critic-num-ctx=${cluster.num-ctx.critic:32768}

# Git workspace — repos/, work/, new/
git-agent.workspace=${user.home}/ai-env/git-agent-workspace
git-agent.git-timeout=PT10M
# git-agent.ssh-key defaults to ${user.home}/.ssh/id_git_agent (used only if it exists)

# Git commit identity (used for all write-back tool commits)
git-agent.commit-name=git-agent
git-agent.commit-email=git-agent@blantz.net

# Repo name → remote URL
git-agent.repos.Ai-router=ssh://git@synology.blantz.net:2222/ai/Ai-router.git
git-agent.repos.ingest-watcher=ssh://git@synology.blantz.net:2222/ai/ingest-watcher.git

# Remote shown in create_app push instructions; {name} is the new repo's name
git-agent.new-repo-url-template=ssh://git@synology.blantz.net:2222/brian/{name}.git

# Report limits
git-agent.deep-review-max-files=25
git-agent.report-max-diff-lines=300

# Build check (Section 5)
git-agent.verify.enabled=true
git-agent.verify.command=./gradlew compileJava compileTestJava --console=plain -q
git-agent.verify.timeout=PT15M
```

Any property can be overridden at start-up: `./run.sh --ollama.planner-model=…`.

### 6.2 Ai-router `mcp.properties`

See Section 3.1.

---

## 7. Observability

- **Startup log** — the Ollama check logs each endpoint as OK or not ready (wrong URL, model not
  pulled). Startup never fails on it; a node that is down now may be up when it is needed.
- **`GET /actuator/health`** — includes the `ollama` component with per-endpoint details.
- **Status page at `/`** (`src/main/resources/static/index.html`):
  - Ollama role cards (planner/coder/critic → model, endpoint, context, live up/down), rechecked
    every 30 s via `GET /api/status/ollama`;
  - in-flight tool runs with elapsed time, and the last 50 finished runs (ok/error, duration,
    report headline or exception, proposal branch), from `GET /api/status` every 5 s;
  - the effective configuration and tool list.

`ToolRunTracker` wraps every MCP call at the single dispatch point (`GitAgentMcpTools.run()`), so
the tools know nothing about it. History is bounded and in memory — it is empty after a restart.
That is enough for "what is it doing, and what did it just do"; the full report goes back to the
caller and the change is on its proposal branch. The tracker sees a run end even after the
router's MCP client has timed out on it, which is when the page is most useful.

---

## 8. Spring Boot Project Structure

```
git-agent/
├── build.gradle
│     Spring Boot 4.2.0 (starter-webmvc, starter-actuator)
│     net.blantz:mcpserver:2.1.1-SNAPSHOT  ← MCP server library on the official MCP SDK (same as the router)
│     langchain4j-ollama (BOM 1.24.0)
│     net.blantz.app-conventions (build-logic): Java 27, Spotless, PMD 7.29.0,
│       JaCoCo (LINE and BRANCH ≥ 0.95) in ./gradlew check
│
├── src/main/resources/
│   ├── application.properties
│   └── static/index.html           status page served at /
│
└── src/main/java/net/blantz/gitagent/
    ├── GitAgentApplication.java     scans net.blantz.gitagent + net.blantz.mcp
    ├── config/
    │   ├── GitAgentProperties.java  @ConfigurationProperties("git-agent"): workspace, sshKey, repos,
    │   │                            commit identity, gitTimeout, report limits, newRepoUrlTemplate,
    │   │                            verify.*
    │   ├── OllamaConfig.java        planner, coder, critic1, critic2 OllamaChatModel beans
    │   └── OllamaHealthIndicator.java  "ollama" health: /api/tags + models present; startup log
    ├── git/
    │   ├── GitRef.java              parse/validate repo:branch[:path]; resolveInside()
    │   ├── GitRunner.java           git via ProcessRunner; non-interactive SSH; commit identity env
    │   └── GitWorkspace.java        bare cache, clone --local checkout, proposal branch, push, remove
    ├── mcp/
    │   └── GitAgentMcpTools.java    McpToolProvider; registers the seven tools; run() → tracker
    ├── status/
    │   ├── ToolRunTracker.java      in-flight map + last 50 finished runs
    │   ├── ToolRun.java             one call: tool, args summary, times, outcome, detail, branch
    │   └── StatusController.java    GET /api/status, GET /api/status/ollama
    ├── tools/
    │   ├── ToolSupport.java         chat/chatProse/chatCode, parallel critics, read/write, report bits
    │   ├── ReviewPipeline.java      Coder → diff → restore → Critic1 ∥ Critic2
    │   ├── BuildVerifier.java       build check: PASSED / FAILED / SKIPPED + output tail
    │   ├── ReviewFileTool.java      review_file
    │   ├── DeepCodeReviewTool.java  deep_code_review
    │   ├── DocumentFileTool.java    document_file
    │   ├── AddUnitTestsTool.java    add_unit_tests
    │   ├── FixIssueTool.java        fix_issue
    │   ├── GenerateWithPlanTool.java  generate_with_plan
    │   └── CreateAppTool.java       create_app
    └── util/
        ├── FileWalker.java          file/dir/repo → sorted .java files, excluding src/test/
        ├── LlmText.java             strip <think>, unwrap fences, truncateLines
        ├── JavaSource.java          stripComments(), sameCode()
        └── ProcessRunner.java       process with timeout, output via temp files
```

Tests run the git layer and tools end-to-end against throwaway local repos (a bare repo on disk as
the configured remote) with mocked `OllamaChatModel`s — no network or Ollama needed.

---

## 9. Implementation History

| Phase | Deliverable | Status |
|---|---|---|
| 1 | Service scaffold, SSH git access, `review_file` | ✅ Done |
| 2 | `document_file` — write-back, file/dir scope via FileWalker | ✅ Done |
| 3 | `add_unit_tests` — write-back, file/dir/repo scope, skip existing tests | ✅ Done |
| 4 | `fix_issue` — write-back, single file + description | ✅ Done |
| 5 | `deep_code_review` — read-only, file/dir/repo scope | ✅ Done |
| 6 | `generate_with_plan` — planner → coder → critics → proposal branch | ✅ Done |
| 6a | `generate_with_plan` — plan sanity check + acceptance loop (max 3 coder attempts) | ✅ Done |
| 7+8 | Remove the replaced tools from the router; deploy git-agent and register it in the router's `mcp.properties` | ✅ Done — git-agent runs on `defiant` (router entry currently `enabled=false`) |
| 9 | Build check in the write-back tools, Coder retry on failure (Section 5) | ✅ Done |
| — | `create_app` scaffold tool (Section 4.7) | ✅ Done |
| — | Workspace switched from `git worktree` to bare cache + `git clone --local` (Section 2.3) | ✅ Done |
| — | `deep_code_review` file cap; comments-only guard for `document_file`; `truncate(false)` | ✅ Done |
| 10 | Sandboxed test execution on a separate sandbox host | Future |
| 11 | Status page at `/` — Ollama health, in-flight / recent runs, config (Section 7) | ✅ Done |

---

## 10. Relation to the Router's Former Tools

git-agent replaced four tools that used to live in the router's `ClusterMcpTools`. All four have
been removed from the router; `generate_image`, `web_search` and `fetch_page` remain there.

| Former router tool | Replaced by | Why |
|---|---|---|
| `review_file` | `review_file` | Router version took pasted content; git-agent checks the file out so Coder and Critics have full context and review a diff |
| `deep_code_review` | `deep_code_review` | Router version failed on large inputs (everything in one context window); git-agent reviews file by file from a checkout |
| `review_directory` | `deep_code_review` | Directory and whole-repo scope via the git ref |
| `generate_with_plan` | `generate_with_plan` | Router version returned plain text; git-agent compiles, reviews, judges and commits to a proposal branch |

The router's `PromptClassifier` needed no changes: git-agent calls arrive as MCP `tools/call`
requests after Claude Code picks the tool by its description, and MCP detection runs before
classification in `ClusterService`.

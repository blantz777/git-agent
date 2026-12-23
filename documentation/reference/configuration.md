# Configuration reference

Reference for git-agent, moved out of `CLAUDE.md` (Ai-router#46). A section named in quotes
that isn't in this file is found through the table "Reference by topic" in `CLAUDE.md`.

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
| `git-agent.ssh-key` | `${user.home}/.ssh/id_git_agent` | git-agent's own key (since 2026-11-20; blank before, the default identity), so its pushes and forks are its own; the git-agent user's team gives it Write on the `ai` repos. A path is passed as `ssh -i` only if the file exists (otherwise a warning is logged and the default is used) |
| `git-agent.git-timeout` | `PT10M` | Per git command; the process is killed after this |
| `git-agent.commit-name` | `git-agent` | Git author/committer name on all proposal commits |
| `git-agent.commit-email` | `git-agent@blantz.net` | Git author/committer email |
| `git-agent.log-file` | `logs/git-agent.log` | git-agent's own log (relative to the working directory), shown on the status page |
| `git-agent.repos.<name>` | — | Short-name → remote URL, e.g. `Ai-router=ssh://git@synology.blantz.net:2222/ai/Ai-router.git` |
| `git-agent.new-repo-url-template` | `ssh://git@synology.blantz.net:2222/brian/{name}.git` | Remote shown in `create_app` push instructions |

### Disk prune (`git-agent.prune.*`, git-agent#19)

`DiskPruner` runs `initial-delay` (`PT2M`) after startup and then every `interval` (`PT24H`). Under
`runs-dir/apps/<run>/` (the run kit's copies, `runs/queue_runs.sh`) it keeps the newest
`keep-runs` run folders, by the folder's number (`run41`, `queue54`) and then its time, and removes
the older ones (each run makes apps of its own names, so a per-app count kept nearly everything). In the workspace's `work/<repo>/<tool>/<run>` it
removes clones (and the build links beside them) older than `work-max-age` and older than the start
of every run in progress (`ToolRunTracker.inFlight`). It never deletes outside those two folders and
removes symbolic links without following them. `new/` (create_app's output, which enhance_app and
app requests use) and `runs-dir/reports` are left alone.

| Property | Default | Notes |
|---|---|---|
| `enabled` | `true` | |
| `runs-dir` | `${user.home}/ai-env/git-agent-runs` | The run kit's `RUNS_DIR`; blank leaves it alone |
| `keep-runs` | `3` | Newest run folders kept (at least 1) |
| `work-max-age` | `P7D` | Age after which a leftover clone in `work/` goes |

### Reports and build check

| Property | Default | Notes |
|---|---|---|
| `git-agent.deep-review-max-files` | `25` | Files reviewed per `deep_code_review` call; the rest are listed |
| `git-agent.edit-min-lines` | `300` | From this length an existing file is changed with edit blocks, not rewritten whole (fix_issue, generate_with_plan, PR revisions; git-agent#16); 0: always whole |
| `git-agent.report-max-diff-lines` | `300` | Diff / generated-code lines per report section; full change is on the branch |
| `git-agent.verify.enabled` | `true` | Build check before write-back commits |
| `git-agent.verify.command` | `./gradlew compileJava compileTestJava -PskipFrontend --console=plain -q` | Run via `sh -c` in the clone root; skipped if it starts with `./` and that file is absent |
| `git-agent.verify.check-command` | `./gradlew check -PskipFrontend --console=plain -q` | Run after `command` passes: the repo's tests, PMD and coverage gate, as CI runs them (git-agent#14, 2026-11-22). Its failure goes back to the coder like a compile error, and a commit still failing it is tagged `[check-fails]` (`[does-not-compile]` stays for compile failures). Blank: compile only |
| `git-agent.verify.timeout` | `PT15M` | Build is killed and counted as failed after this |
| `git-agent.verify.included-branch` | `master` | Branch of a sibling build a repo includes (`includeBuild '../build-logic'`). Before the check, `BuildVerifier` links `work/<repo>/<tool>/<name>` to a shared clone `{workspace}/included/<name>` (`GitWorkspace.includedBuild`: from the server, reset at most every 60 s). Without it every app repo's check failed with "Included build … does not exist" (found 2026-11-11) |

The build check runs in the per-run clone with the service's own JDK and `~/.gradle`. A clone is
a standalone build (not the composite), so for the cluster repos the `net.blantz:*` snapshots
come from the Forgejo Maven registry (the git-agent host needs `forgejoMavenUser` / `forgejoMavenToken`
in `~/.gradle/gradle.properties`; a clone checks against the last snapshot CI published), and Spotless's `spotlessApply` will reformat generated files as part of
`compileJava` — which is why files are staged after the check. That is with the sandbox off; with
it on, the check runs in the VM with its own JDK and caches, and the registry needs the settings
under "Sandbox" ("Not covered").

### Sandbox and protected paths (`git-agent.sandbox.*`, `git-agent.protected-paths.*`)

| Property | Default | Notes |
|---|---|---|
| `git-agent.sandbox.enabled` | `false` | Builds run in a throwaway Tart VM ("Sandbox"); off: on the host, with a warning |
| `git-agent.sandbox.tart` | `/opt/homebrew/bin/tart` | The Tart command (the launchd `PATH` has no Homebrew) |
| `git-agent.sandbox.base-image` | `git-agent-sandbox` | Local VM each build clones (`deploy/sandbox/build-base-image.sh`) |
| `git-agent.sandbox.vm-prefix` / `.user` | `git-agent-` / `build` | Clone names get a random suffix; the guest user the build runs as (blank: the guest agent's) |
| `git-agent.sandbox.cpus` / `.memory-mb` | `4` / `8192` | Per clone (`tart set`); 0 keeps the image's |
| `git-agent.sandbox.clone-timeout` / `.boot-timeout` / `.stop-timeout` | `PT2M` / `PT3M` / `PT30S` | The build's own timeout is the caller's (`verify.timeout`, `create-app.build-timeout`) |
| `git-agent.sandbox.allow-cidrs` | blank | Private ranges the VM may reach after all (`--net-softnet-allow`) |
| `git-agent.sandbox.gradle-properties-dir` | blank | Folder with only a `gradle.properties` (read-only package token), shared read-only and appended to the VM's |
| `git-agent.protected-paths.allow-changes` | `false` | `true` lets the planners change protected paths |
| `git-agent.protected-paths.patterns` | build scripts, wrapper, `.forgejo/workflows/**` | Repo-relative globs (`**/`, `/**`, `*`, `?`) |

### create_app / enhance_app (`git-agent.create-app.*`)

| Property | Default | Notes |
|---|---|---|
| `default-port` | `8180` | Backend port when the request names none |
| `java-version` / `spring-boot-version` / `dependency-management-version` | `21` / `4.2.0` / `1.1.7` | Stack given to the planner and coder for backends. The Java 21 toolchain is found by Gradle in SDKMAN |
| `build-enabled` | `true` | Build and repair before the commit |
| `backend-build-command` | `./gradlew build --console=plain -q` | Compile and tests. Generated backends reformat their code first (Spotless, google-java-format, `compileJava` depends on `spotlessApply`; formatting never fails a build), and git-agent reads the reformatted Java back so repair rounds see the lines the errors count. They have Lombok for main and tests (entities are `@Data`, references excluded from toString/equals; the coder uses Lombok wherever it fits, DTOs stay records) and a `lombok.config` that keeps Lombok's methods out of JaCoCo |
| `web-build-command` | `npm install … --ignore-scripts --legacy-peer-deps && npx --no-install tsc --noEmit -p . && npx --no-install vite build` | `--legacy-peer-deps`: a peer-version clash in a dev tool (run 3: stylelint 16 vs a config for 15) stopped the install |
| `mobile-build-command` | `npm install … --ignore-scripts --legacy-peer-deps && npx --no-install tsc --noEmit -p .` | |
| `build-timeout` | `PT20M` | Per build |
| `repair-rounds` | `5` | Planner diagnosis + coder fixes after a failed build |
| `extra-path` | `/usr/local/bin:/opt/homebrew/bin` | Put in front of `PATH` for app builds: node and npm (the launchd PATH has neither) |
| `layer-checks` / `layer-check-attempts` | `true` / `2` | Compile and repair each layer of files before the next (`LayerCheck`) |
| `web-layer-check-command` / `backend-layer-check-command` | `npm install … && tsc --noEmit` / `./gradlew compileJava compileTestJava` | The compile between layers |
| `edit-repairs` / `edit-min-lines` | `true` / `40` | A file this long is repaired by search/replace edits (`EditBlocks`) |
| `escalate` / `best-of-two` | `true` / `true` | After a round that made the build worse: escalation-model diagnosis; two repairs, the better kept |
| `parallel-types` | `true` | Scaffold the web app and the API at the same time |
| `coverage-minimum` | `0.9` | JaCoCo line-coverage gate in a generated backend; 0 = none |
| `web-coverage-minimum` | `0.9` | Vitest line-coverage gate in a generated React app; 0 = none |
| `npm-allowlist` | 16 packages, `name@version` | The only npm packages a repair may add, at these pinned versions (git-agent#12) |

### Run queue (`git-agent.queue.*`)

| Property | Default | Notes |
|---|---|---|
| `lanes.<name>.tools` | `apps`: `create_app,enhance_app` | Tools that wait in this lane (`RunLane`, held by `ToolRunTracker`); a tool in no lane starts at once |
| `lanes.<name>.slots` | `1` | Runs of the lane's tools at once; the rest wait first come, first served (a fair semaphore), shown as queued on the status page. The caller's MCP call stays open while it waits; a wait that is interrupted ends as an error and holds no slot. In memory only, like the run history; enhancement #4's job queue is meant to replace it |

### Pull-request flow (`git-agent.forgejo.*`, `git-agent.pulls.*`)

| Property | Default | Notes |
|---|---|---|
| `git-agent.forgejo.url` | `http://synology.blantz.net:3000` | API base (plain HTTP on the LAN) |
| `git-agent.forgejo.token-file` | `${user.home}/ai-env/git-agent/forgejo-token` | git-agent's token (600); read on each call, so it can be added later |
| `git-agent.forgejo.org` / `.fork-owner` | `ai` / `git-agent` | Upstream organization; owner of git-agent's forks |
| `git-agent.pulls.enabled` | `true` (since 2026-11-20) | Write-back tools file issues; the queue runs |
| `git-agent.pulls.poll-interval` | `PT1M` | How often the labelled issues are read |
| `git-agent.pulls.label` | `git-agent` | The label that queues an issue and marks git-agent's PRs |
| `git-agent.pulls.reviewers` | `brian` | Asked to review every PR git-agent opens (Forgejo's requested reviewers), so it waits on their approval |
| `git-agent.pulls.allowed-users` | `brian` | Whose requests git-agent acts on, besides itself (git-agent#13): `/git-agent` comments and Request changes reviews on its PRs, picks on review issues, queued issues and app requests (by the issue's author). Anyone else gets a reply saying it was ignored (an `ignored=` marker on PRs, not a round); an issue goes back with `needs-you` |
| `git-agent.pulls.max-rounds` | `5` | Answers (repairs plus revisions) per PR before it stops until asked again |
| `git-agent.pulls.trigger` | `/git-agent` | The comment prefix that asks for a revision |
| `git-agent.pulls.ci-logs` | `${user.home}/ai-env/ci/logs` | Where CI saves each check's output; a repair reads the failed one |
| `git-agent.apps.enabled` / `.org` / `.request-repo` / `.repo-url-template` / `.branch` | `true` / `apps` / `app-requests` / `ssh://…/apps/{name}.git` / `master` | App requests (git-agent#8) and app issues (git-agent#11); `branch` is each app repo's default branch |
| `git-agent.pulls.review-issues` / `.review-label` | `true` / `git-agent-review` | Reviews filed as review issues whose findings can be picked for fixing (git-agent#9) |

### API compatibility note (`git-agent.api-compat.*`, cluster-build#81)

Before a pull request into a listed library is opened (`IssueQueue` and `ApplyChangeTool` → `ApiCompatNote`), the
base branch and the proposal (from git-agent's fork) are each checked out under
`work/<repo>/api-compat/`, compiled with `command` through `BuildVerifier.run` (so in the sandbox
VM when that is on), and their `build/classes/java/main` folders are compared by the
[api-compat-mcp](../../../api-compat-mcp/README.md) server, which `McpApiCompatChecker` starts from
its jar for that one call (stdio, through `mcpclient`) with only those two folders as roots. The
server reads class files and builds nothing. The result goes into the pull request's description
as a section "API compatibility": one sentence for the verdict and the report
folded under "Report". **A note, never a gate**: the pull request is opened whatever the verdict;
an unchanged public API adds nothing; a check that cannot be made (a branch that does not compile,
no jar, a server that does not start) adds "Not checked: why".

| Property | Default | Meaning |
|---|---|---|
| `git-agent.api-compat.enabled` | `true` (since 2026-12-23) | The switch |
| `git-agent.api-compat.jar` | `~/ai-env/api-compat-mcp/api-compat-mcp.jar` | The api-compat-mcp boot jar to start (built from `blantz/api-compat-mcp`, copied there by hand) |
| `git-agent.api-compat.libraries` | the seven shared libraries | Repos (`git-agent.repos` keys, any case) whose pull requests are checked |
| `git-agent.api-compat.workspace` | `~/git/ai` | A folder of checkouts searched for uses of what breaks; its `cluster-build/check-all.sh` names each library's dependents. Blank: nothing is searched and the note says only what breaks. On defiant `~/git/ai`: your checkouts as they are, uncommitted work included |
| `git-agent.api-compat.command` | `./gradlew classes -PskipFrontend --console=plain -q` | Compiles a branch's main classes |
| `git-agent.api-compat.timeout` | `PT10M` | For each build and for the comparison |

After a revision is pushed to an open pull request (`PullScanner` → `ApiCompatNote.refreshed`),
the check runs again on the branch as it is now and the description's section is replaced where it
stood, so the note never describes a proposal that has since changed; when the revision leaves the
public API unchanged, the old section becomes one line saying so. A refresh that fails is logged
and leaves the revision and its answer as they are.

Not covered: a library with more than one module (classes outside the root's
`build/classes/java/main`) is reported as not checked.

### Skills

| Property | Default | Notes |
|---|---|---|
| `git-agent.tool-skills[add_unit_tests]` | `increase-code-coverage` | Skills added to the tool's coder prompt (comma-separated); see "Agent Skills" |

### Ollama models

Hosts, models and `num_ctx` come from the shared cluster file:
`application.properties` imports `${cluster.config:~/ai-env/cluster/cluster.properties}` (canonical copy
`~/git/ai/cluster-build/config/cluster.properties`, the same file the router reads) and each property
below is `${cluster.<key>:<fallback>}`, the fallback being used only for a standalone run. Keep
`num_ctx` equal to the router's for the same host+model, or Ollama reloads the model on every switch.

| Property | Cluster key | Notes |
|---|---|---|
| `ollama.base-url` | `cluster.ollama.ultra64.gateway-url`, else `.url` | Planner, Coder, and Acceptance models (plan/code node) |
| `ollama.planner-model` | `cluster.model.plan` | Plan, Sanity-check, Acceptance judge |
| `ollama.planner-num-ctx` | `cluster.num-ctx.plan` | Planner context window (tokens) |
| `ollama.coder-model` | `cluster.model.code` | Code gen, doc, tests, fix |
| `ollama.coder-num-ctx` | `cluster.num-ctx.code` | Coder context window (tokens) |
| `ollama.coder-repair-model` / `-think` / `-num-predict` | — (blank = coder model / `true` / `12000`) | create_app's repair coder (`repairCoderChatModel`): thinks before fixing; thinking counts against `num_predict`. No retries; a failed call falls back to the plain coder |
| `ollama.escalation-base-url` / `-model` / `-num-ctx` | `cluster.ollama.ultra128.gateway-url` (else `.url`) / `cluster.model.brainiac` / `cluster.num-ctx.brainiac` | create_app's escalation model (`escalationChatModel`): diagnoses a round after one that made the build worse |
| `ollama.critic-base-url` | `cluster.ollama.m2max.gateway-url`, else `.url` | Critic endpoint (critic node); blank = same as base-url |
| `ollama.critic-model` | `cluster.model.critic` | Both critics use the same model |
| `ollama.critic-num-ctx` | `cluster.num-ctx.critic` | Critic context window — the prompt carries the whole file plus the diff |
| `ollama.timeout` | — (`PT10M`) | ISO-8601 duration; applies to every model bean |

**Through the router's node gates** (Ai-router#2 step 5, 2026-11-21): the base URLs are each node's
pass-through on the router (`cluster.ollama.<node>.gateway-url`, `/ollama/<node>`), and every model
bean sends `X-Cluster-Priority: background` (`OllamaConfig.PRIORITY`), so git-agent's calls wait in
the node's line behind chats (the router's `cluster.node.<id>.max-wait`, 10 minutes on the 64 GB
Ultra and the M2 Max, counts toward `ollama.timeout`). Without a gateway URL a call goes straight
to the node.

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

**Cut-off answers are refused (git-agent#16).** A coder answer is capped at
`ollama.coder-num-predict` tokens (12000), about 1,000 lines of Java. Where a whole file is written
from one answer (`fix_issue`, `generate_with_plan`, `add_unit_tests`, and `PullReviser` for
`revise_pr` and repairs), `ToolSupport.chatFile` checks the answer's finish reason and throws when
it is `LENGTH` (Ollama's `done_reason` "length"), naming the file, instead of writing a truncated
file: the run fails (a queued issue goes back with `needs-you`; a PR gets a "revision … failed"
reply).

**Repo context in the prompts (git-agent#21).** `tools/RepoContext` gives `fix_issue` (before the
file it changes), `generate_with_plan` (planner, sanity check, revision and coder, with the target
path and the existing file) and `PullReviser`'s planner two sections:
- **the repo map**: `git ls-files` of the clone, main sources first and tests last, each source
  file with its declarations (Java types and public/protected members, TS/JS exports, Python
  `def`/`class`, Kotlin declarations; 12 a file), cut at `git-agent.context.map-chars` (8,000);
- **related code**: the router's `/api/code/search` for the task (`context.router-url`,
  `http://localhost:8080`; it answers this host only, Ai-router#24), tests included, the files
  being changed left out, `related-limit` (6) hits with summary and code, cut at `related-chars`
  (8,000). The index is of the working copies on defiant, so it can be a commit behind the branch;
  a failed or empty search adds nothing.

About 4k tokens in all, against the planner's and coder's 32k. `git-agent.context.enabled=false`
turns both off.

**The planner asks for what it's missing (git-agent#22).** Before `generate_with_plan` plans,
`RepoContext.lookups` shows the planner the task, the target and those two sections and asks
(`prompts/repo-context/lookup.txt`) whether it needs more: it answers `NONE` or up to 4 lines of
`READ <path>` (a file of the clone, read whole; outside the clone or missing says so) and
`SEARCH <words>` (the code search, files already shown left out). The answers are added and it is
asked again, for at most `git-agent.context.lookup-rounds` (2) rounds and `lookup-chars` (12,000)
characters in all; a repeated request, an answer with none, or a failed call ends it. What was read
and found goes to the planner, sanity check, revision and coder with the rest. `lookup-rounds=0`
turns it off. One extra planner call when nothing is needed; whether it is worth it is measured
by the nightly evals' pipeline tasks (evals#1).

**Long files are changed with edit blocks (git-agent#16).** `fix_issue`, `generate_with_plan` and
`PullReviser` change an existing file of `git-agent.edit-min-lines` (300) lines or more through
`ToolSupport.changeFile`: the tool's prompt is followed by a note that the file is too long to
write out whole and `EditBlocks.PROMPT_FORMAT`, and the coder's search/replace blocks are applied
to the current content (the rejected attempt on a `generate_with_plan` rework, the previous
revision on `fix_issue`'s retry). Edits that don't apply are logged and the rest kept; an answer
with no block, or none that applies, fails the run with the reason. Shorter and new files are still
written whole. `add_unit_tests` writes new files; `document_file` and `review_file` still rewrite
whole files.

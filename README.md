# git-agent


Every tool, with sample calls and how to check the results: [`docs/TESTING.md`](docs/TESTING.md).

An autonomous AI coding agent that exposes eight AI-powered tools over the MCP protocol. It checks
out code from configured git repositories, runs it through an LLM pipeline (plan, code, build
check, review, accept), and either returns a read-only report, commits and pushes a proposal branch for human
review, or scaffolds a brand-new application from scratch.

## What it does

git-agent is a Spring Boot service (port 8082) that acts as an MCP server. Most tools accept a git
reference in the form `repo:branch:path`, clone the branch into a throwaway working directory, run
one or more LLM models, and return a markdown result. Write-back tools push a `git-agent/…` proposal branch to
origin — the source branch is never modified directly. `create_app` works differently: it builds a
new repo from scratch in `{workspace}/new/` rather than operating on an existing one.

### Tools

| Tool | Mode | What it does |
|------|------|--------------|
| `review_file` | Read-only | Coder rewrites a file; both Critics review the diff in parallel |
| `deep_code_review` | Read-only | Full Coder + dual-Critic review of every `.java` file in a path |
| `document_file` | Write-back | Adds or updates Javadoc on all public classes, methods, and fields; rejects any file where the model changed code |
| `add_unit_tests` | Write-back | Generates a JUnit 5 + Mockito test class for each source file that lacks one, following the `increase-code-coverage` skill; compiles and repairs once |
| `fix_issue` | Write-back | Applies a described fix to a single file; compiles and retries once |
| `generate_with_plan` | Write-back | Full Plan → Sanity-check → Code → Build → Review → Accept loop (up to 3 coder attempts) |
| `create_app` | Scaffold | Generates a new React, React Native, or Spring Boot app (or any combination) from a description, builds it and repairs build errors |
| `enhance_app` | Scaffold | Changes an app `create_app` made (adds what it missed, redoes what it got wrong), builds, repairs and commits |
| `git_ls_tree`, `git_cat_file` | Read-only | For Spock: list a branch's files, read one file; no model |
| `git_apply_files` | Write-back | For Spock: commit reviewed files and open a pull request; no model |
| `git_list_pulls`, `git_close_pull` | Read-only / write-back | For Spock: list git-agent's open pull requests, close one unmerged; no model |
| `revise_pr` | Write-back | Asks git-agent to revise one of its pull requests (a `/git-agent` comment it answers) |

Write-back tools work through Forgejo pull requests (`git-agent.pulls.enabled`, on since
2026-11-20): a tool call files an issue labelled `git-agent`, git-agent works it, pushes a
`git-agent/<tool>/<source-branch>/<timestamp>` branch to its fork (`git-agent/<repo>`) and opens a
pull request with you as reviewer. It answers review comments, `/git-agent` comments and failed
checks with new commits; you merge (see `documentation/reference/pulls.md`). With the flow off, the
branch is pushed to origin and you merge or delete it yourself. Write-back tools
that generate code compile it first (`./gradlew compileJava compileTestJava` by default); a result
that still fails after one retry is committed anyway with `[does-not-compile]` in the commit message
and the build output in the report.

## Requirements

- Java 27
- Gradle 9.9.1 (wrapper included)
- Ollama on the plan/code node (planner + coder models) and the critic node (can be the same host)
- SSH access with push rights to the configured git repositories (a dedicated key, or the default
  SSH identity if the dedicated key file is absent)
- A writable workspace directory (default `~/ai-env/git-agent-workspace`, created on startup)
- For the build check on the cluster repos: read access to the `ai` org's Maven registry on Forgejo,
  where CI publishes the `net.blantz:*` library snapshots (`forgejoMavenUser` and
  `forgejoMavenToken` in `~/.gradle/gradle.properties`)

## Build

Build through the cluster's composite build, which uses the `net.blantz:*` libraries from source:

```bash
cd ~/git/ai/cluster-build
./check-all.sh git-agent          # Spotless, PMD, tests, coverage
./gradlew :git-agent:bootJar
```

This produces `build/libs/git-agent-0.0.1-SNAPSHOT.jar`. A standalone `./gradlew bootJar` in this
directory also works, resolving the library snapshots from that registry; `./gradlew bootJar -x check` skips the
quality gates.

## Deploy

git-agent runs on defiant as the launchd system daemon `net.blantz.git-agent`
(`deploy/net.blantz.git-agent.plist`, which runs `run.sh` from this checkout). `./deploy.sh` checks
and rebuilds through cluster-build, then calls `./restart.sh`, which kickstarts the daemon and waits
for `/actuator/health`.

## Run

```bash
./run.sh                  # start on port 8082
./run.sh -d               # remote debug on port 5005 (suspends until debugger attaches)
./run.sh -d 5006          # remote debug on a custom port
./run.sh --server.port=9090   # override any Spring property at the command line
```

Unlike the ai-router, git-agent has no native libraries and does not require special JVM flags —
`./run.sh` is a thin wrapper that simply runs `java -jar`.

## Status page

Open `http://defiant.blantz.net:8082/` (or `http://localhost:8082/` on the host) in a browser.
The page shows:

- **Ollama backends** — one card per role (planner, coder, critic) with its model, endpoint and
  context window, and whether the endpoint is reachable with the model pulled. Rechecked every 30 s.
- **In-flight runs** — tool calls running now, with their arguments and elapsed time.
- **Recent runs** — the last 50 finished calls: ok or error, how long they took, the first line of
  the report (or the exception), and the `git-agent/…` proposal branch a write-back tool pushed.
- **Configuration** — registered repos, workspace, commit identity, build check, report limits, and
  the tool list.

Run history is kept in memory, so it starts empty after a restart. A call keeps running (and is
recorded when it ends) even if the caller — e.g. the router's `timeout-seconds` — gave up first.

The same data is available as JSON:

```bash
curl -s localhost:8082/api/status          # service, config, tools, runs.inFlight, runs.recent
curl -s localhost:8082/api/status/ollama   # {"status":"UP"|"DOWN","endpoints":{url: "ok" | problem}}
```

## Configuration

All settings live in `src/main/resources/application.properties`. Override any property at runtime
by passing it as a `--key=value` argument to `run.sh`. Ollama hosts, models and context sizes are
read from the shared cluster file (`~/ai-env/cluster/cluster.properties`, canonical copy in
`~/git/ai/cluster-build/config/cluster.properties`) when present.

### Core properties

| Property | Default | Description |
|----------|---------|-------------|
| `server.port` | `8082` | HTTP listen port |
| `git-agent.workspace` | `~/ai-env/git-agent-workspace` | Root for the bare clone cache, per-run clones, and `create_app` output |
| `git-agent.ssh-key` | blank | SSH private key for git; blank = your default SSH identity and `~/.ssh/config`; a path is used only if the file exists |
| `git-agent.commit-name` | `git-agent` | Git author/committer name for proposal commits |
| `git-agent.commit-email` | `git-agent@blantz.net` | Git author/committer email for proposal commits |
| `git-agent.log-file` | `logs/git-agent.log` | git-agent's own log, shown on the status page (`GET /api/status/log`) |
| `git-agent.deep-review-max-files` | `25` | Files reviewed per `deep_code_review` call; the rest are listed |
| `git-agent.report-max-diff-lines` | `300` | Lines of diff / generated code per report section |
| `git-agent.verify.enabled` | `true` | Compile generated code before committing |
| `git-agent.verify.command` | `./gradlew compileJava compileTestJava -PskipFrontend --console=plain -q` | Build check command (skipped if the repo has no `./gradlew`) |
| `git-agent.new-repo-url-template` | `ssh://git@synology.blantz.net:2222/brian/{name}.git` | Remote shown in `create_app` push instructions |
| `git-agent.tool-skills[add_unit_tests]` | `increase-code-coverage` | Agent Skills added to a tool's coder prompt, from `src/main/resources/skills/<name>/SKILL.md` |

**Skills live in two places — change both.** A skill git-agent uses is a copy: `Ai-router/src/main/resources/skills/<name>/SKILL.md` (router chat) and `git-agent/src/main/resources/skills/<name>/SKILL.md` (git-agent tool prompts). A change in one location must be made in the other in the same change (`diff -r` the two `skills/<name>` folders to check). Today: `increase-code-coverage`, copied from `~/.claude/skills/increase-code-coverage`.

### Repo registration

Repositories must be registered by name before git-agent can access them:

```properties
git-agent.repos.Ai-router=ssh://git@synology.blantz.net:2222/ai/Ai-router.git
git-agent.repos.ingest-watcher=ssh://git@synology.blantz.net:2222/ai/ingest-watcher.git
```

The key (`Ai-router`, `ingest-watcher`) is the short name used in tool refs. Since 2026-11-10 all
fifteen `~/git/ai` repos are registered, so each can be a Spock project; `git_ls_tree` with no ref
lists them.

### Ollama models

| Property | Source (`cluster.properties` key) | Description |
|----------|---------|-------------|
| `ollama.base-url` | `cluster.ollama.ultra64.url` | Planner and coder Ollama endpoint |
| `ollama.planner-model` | `cluster.model.plan` | Planner, sanity-check, and acceptance judge |
| `ollama.planner-num-ctx` | `cluster.num-ctx.plan` | Planner context window |
| `ollama.coder-model` | `cluster.model.code` | Code generation, docs, tests, fixes |
| `ollama.coder-num-ctx` | `cluster.num-ctx.code` | Coder context window |
| `ollama.critic-base-url` | `cluster.ollama.m2max.url` | Critic Ollama endpoint; defaults to `base-url` if blank |
| `ollama.critic-model` | `cluster.model.critic` | Critic 1 (correctness) and Critic 2 (design) |
| `ollama.critic-num-ctx` | `cluster.num-ctx.critic` | Critic context window (holds the whole file plus the diff) |
| `ollama.timeout` | `PT10M` | Ollama HTTP timeout (ISO-8601 duration) |

Each has a fallback default in `application.properties` for a run without the cluster file.

`GET /actuator/health` includes an `ollama` component that checks each endpoint is reachable and
has these models pulled; the same check is logged at startup and shown on the
[status page](#status-page).

## Integration with ai-router

git-agent is designed to be called as an MCP server by the ai-router at `~/git/ai/Ai-router`, which
registers it in `src/main/resources/mcp.properties`:

```properties
mcp.http.servers[0].name=git-agent
mcp.http.servers[0].url=${cluster.git-agent.url}
mcp.http.servers[0].timeout-seconds=3600
```

(The router's entry currently also has `enabled=false`; remove it to route through the router.)

The router's default per-call timeout is 90 seconds, far too short for these tools. To call
git-agent directly from Claude Code instead, add it to `~/.claude.json`:

```json
{
  "mcpServers": {
    "git-agent": {
      "type": "http",
      "url": "http://defiant.blantz.net:8082/mcp",
      "timeout": 10800000
    }
  }
}
```

`/mcp` answers the machine git-agent runs on only (`McpGate`, cluster-build#44): the router there,
and Claude Code on defiant itself. Anything else on the home network gets 403; a machine that is to
call the tools directly is named by its address in `git-agent.mcp.callers` (commas between), and
the owner's other machines in `cluster.web.trusted` (cluster.properties, cluster-build#69) count as
defiant itself here too. A
request whose `Host` is not one of `cluster.web.hosts` (cluster.properties), or whose `Origin` is
another site, gets 421 on every path.

`timeout` is in milliseconds. `deep_code_review`, `create_app`, and `generate_with_plan` with
multiple rework cycles can run for many minutes — set it generously.

The ai-router's own repository (`Ai-router`) is pre-registered in `application.properties`, so
git-agent can review and propose changes to the router codebase directly.

## Using the tools

All tools take a `ref` parameter in the form `repo:branch:path`:

- `repo` — short name matching a key in `git-agent.repos.*`
- `branch` — source branch (e.g. `main`)
- `path` — `.java` file, directory, or omitted for the whole repo (not valid for single-file tools);
  must stay inside the repo — `..` and absolute paths are rejected

Examples:

```
review_file         ref=Ai-router:main:src/main/java/net/blantz/airouter/service/ClusterService.java
deep_code_review    ref=Ai-router:main:src/main/java/net/blantz/airouter/service
add_unit_tests      ref=Ai-router:main:src/main/java/net/blantz/airouter/tools
fix_issue           ref=Ai-router:main:src/main/java/net/blantz/airouter/service/ClusterService.java
                    description=Fix the NPE when the backend list is empty
generate_with_plan  ref=Ai-router:main:src/main/java/net/blantz/airouter/service/NewService.java
                    description=Implement a service that rate-limits requests per client IP
```

Write-back tools print the proposal branch name and the git commands to accept or discard:

```
To accept:
git fetch origin && git merge origin/git-agent/fix-issue/main/20250620-143022-3fa9

To discard:
git push origin --delete git-agent/fix-issue/main/20250620-143022-3fa9
```

### create_app

`create_app` does not take a `ref` parameter. It scaffolds a new application and places it in
`{workspace}/new/{repoName}/`, already committed as an initial git commit. You then push it to a
new remote of your choice. It refuses to reuse an existing `new/{repoName}` directory. Each planned
file is generated in its own model call, then the app is built and build errors are repaired (up
to three rounds), so a full app takes an hour or more. A backend with a frontend shares one
OpenAPI contract, `openapi.yaml`; git-agent adds the Gradle wrapper itself.

| Parameter | Description |
|-----------|-------------|
| `description` | Plain-English description of what the app should do |
| `type` | One or more of `react`, `react-native` (or `mobile`), `backend` (or `api`), separated by `+` or `,` |
| `baseName` | Optional. Base repo name (e.g. `todo-app`; letters, digits, `.`, `_`, `-`). Used as-is for a single type; suffixed for combinations. Left out, the planner chooses one |
| `port` | Optional. The backend's port, which the frontend's proxy targets too (default 8180) |

`enhance_app` takes `name` (a repo `create_app` made, or the base name of a set) and `description`
(the change). It commits on the repo's current branch and reports how to undo it.

**Type → tech stack mapping:**

| Type | Stack |
|------|-------|
| `react` | Vite 5 + React 18 + TypeScript |
| `react-native` | Expo (latest) + TypeScript + Expo Router |
| `backend` | Spring Boot 4.2 + Java 21 + Gradle (Kotlin DSL) |

**Repo naming for combinations:** a single type uses `baseName` unchanged; multiple types append
suffixes — `baseName-web`, `baseName-mobile`, `baseName-api`.

Example output:

```
# App scaffolded: todo-app

## todo-app-web (React (Vite + TypeScript))

**Local path:** `/Users/brian/ai-env/git-agent-workspace/new/todo-app-web`
**Files written:** 14

Push to a new remote:
cd /Users/brian/ai-env/git-agent-workspace/new/todo-app-web
git remote add origin ssh://git@synology.blantz.net:2222/brian/todo-app-web.git
git push -u origin main

## todo-app-api (Spring Boot (Java / Gradle))
…
```

## Exploring the codebase

This project has an [Understand Anything](https://github.com/Egonex-AI/Understand-Anything)
knowledge graph checked into `.ua/`, mapping its architecture, layers, and a guided tour of the
source. To browse it, run:

```bash
npx https://github.com/Egonex-AI/Understand-Anything/releases/latest/download/understand-anything-viewer.tgz /path/to/git-agent
```

This starts a local dashboard server and prints a one-time tokenized URL to open in your
browser (the token is generated fresh per run, so there's no fixed link to bookmark here).

## Licence

This project is licensed under the GNU General Public License, version 3 or later (GPL-3.0-or-later). See [LICENSE](LICENSE).

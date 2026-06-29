# git-agent

An autonomous AI coding agent that exposes seven AI-powered tools over the MCP protocol. It checks
out code from configured git repositories, runs it through an LLM pipeline (plan, code, review,
accept), and either returns a read-only report, commits and pushes a proposal branch for human
review, or scaffolds a brand-new application from scratch.

## What it does

git-agent is a Spring Boot service (port 8082) that acts as an MCP server. Most tools accept a git
reference in the form `repo:branch:path`, check out an ephemeral working tree, run one or more LLM
models, and return a markdown result. Write-back tools push a `git-agent/…` proposal branch to
origin — the source branch is never modified directly. `create_app` works differently: it builds a
new repo from scratch in `{workspace}/new/` rather than operating on an existing one.

### Tools

| Tool | Mode | What it does |
|------|------|--------------|
| `review_file` | Read-only | Coder rewrites a file; both Critics review the diff in parallel |
| `deep_code_review` | Read-only | Full Coder + dual-Critic review of every `.java` file in a path |
| `document_file` | Write-back | Adds or updates Javadoc on all public classes, methods, and fields |
| `add_unit_tests` | Write-back | Generates a JUnit 5 + Mockito test class for each source file that lacks one |
| `fix_issue` | Write-back | Applies a described fix to a single file |
| `generate_with_plan` | Write-back | Full Plan → Sanity-check → Code → Review → Accept loop (up to 3 coder attempts) |
| `create_app` | Scaffold | Generates a new React, React Native, or Spring Boot app (or any combination) from a description |

All write-back tools commit to a proposal branch named `git-agent/<tool>/<source-branch>/<timestamp>`
and push it to origin. The human decides whether to merge or delete the branch.

## Requirements

- Java 21
- Gradle 9.2.1 (wrapper included)
- Ollama running locally (planner + coder models)
- Ollama running on the critic node (can be the same host for single-node setups)
- SSH key with push access to the configured git repositories
- The workspace directory (default `/opt/git-agent`) must exist and be writable

## Build

```bash
./gradlew bootJar
```

This produces `build/libs/git-agent-0.0.1-SNAPSHOT.jar`. The build runs Spotless (auto-formats
source), PMD (static analysis), and tests.

To build without running quality gates:

```bash
./gradlew bootJar -x check
```

## Run

```bash
./run.sh                  # start on port 8082
./run.sh -d               # remote debug on port 5005 (suspends until debugger attaches)
./run.sh -d 5006          # remote debug on a custom port
./run.sh --server.port=9090   # override any Spring property at the command line
```

Unlike the ai-router, git-agent has no native libraries and does not require special JVM flags —
`./run.sh` is a thin wrapper that simply runs `java -jar`.

## Configuration

All settings live in `src/main/resources/application.properties`. Override any property at runtime
by passing it as a `--key=value` argument to `run.sh`.

### Core properties

| Property | Default | Description |
|----------|---------|-------------|
| `server.port` | `8082` | HTTP listen port |
| `git-agent.workspace` | `/opt/git-agent` | Root for bare clone cache and ephemeral worktrees |
| `git-agent.ssh-key` | `/home/brian/.ssh/id_git_agent` | SSH private key used for all git operations |
| `git-agent.commit-name` | `git-agent` | Git author/committer name for proposal commits |
| `git-agent.commit-email` | `git-agent@local` | Git author/committer email for proposal commits |

### Repo registration

Repositories must be registered by name before git-agent can access them:

```properties
git-agent.repos.Ai-router=git@gitserver:brian/Ai-router.git
git-agent.repos.ingest-watcher=git@gitserver:brian/ingest-watcher.git
```

The key (`Ai-router`, `ingest-watcher`) is the short name used in tool refs.
`gitserver` resolves via `~/.ssh/config` to the actual git server host.

### Ollama models

| Property | Default | Description |
|----------|---------|-------------|
| `ollama.base-url` | `http://localhost:11434` | Planner and coder Ollama endpoint |
| `ollama.planner-model` | `qwen3:235b-a22b` | Planner, sanity-check, and acceptance judge |
| `ollama.planner-num-ctx` | `32768` | Planner context window |
| `ollama.coder-model` | `qwen2.5-coder:32b` | Code generation, docs, tests, fixes |
| `ollama.coder-num-ctx` | `32768` | Coder context window |
| `ollama.critic-base-url` | (same as base-url) | Critic Ollama endpoint; defaults to `base-url` if unset |
| `ollama.critic-model` | `qwen2.5:32b` | Critic 1 (correctness) and Critic 2 (design) |
| `ollama.critic-num-ctx` | `8192` | Critic context window |
| `ollama.timeout` | `PT10M` | Ollama HTTP timeout (ISO-8601 duration) |

## Integration with ai-router

git-agent is designed to be called as an MCP server by the ai-router at `~/git/Ai-router`. Add it
to `~/.claude.json`:

```json
{
  "mcpServers": {
    "git-agent": {
      "type": "http",
      "url": "http://10.0.1.251:8082/mcp",
      "timeout": 600000
    }
  }
}
```

`timeout` is in milliseconds. `deep_code_review` on a large project and `generate_with_plan` with
multiple rework cycles can run for several minutes — set it generously.

The ai-router's own repository (`Ai-router`) is pre-registered in `application.properties`, so
git-agent can review and propose changes to the router codebase directly.

## Using the tools

All tools take a `ref` parameter in the form `repo:branch:path`:

- `repo` — short name matching a key in `git-agent.repos.*`
- `branch` — source branch (e.g. `main`)
- `path` — `.java` file, directory, or omitted for the whole repo (not valid for single-file tools)

Examples:

```
review_file         ref=Ai-router:main:src/main/java/com/lantz/airouter/service/ClusterService.java
deep_code_review    ref=Ai-router:main:src/main/java/com/lantz/airouter/service
add_unit_tests      ref=Ai-router:main:src/main/java/com/lantz/airouter/tools
fix_issue           ref=Ai-router:main:src/main/java/com/lantz/airouter/service/ClusterService.java
                    description=Fix the NPE when the backend list is empty
generate_with_plan  ref=Ai-router:main:src/main/java/com/lantz/airouter/service/NewService.java
                    description=Implement a service that rate-limits requests per client IP
```

Write-back tools print the proposal branch name and the git commands to accept or discard:

```
To accept:
git merge git-agent/fix-issue/main/20250620-143022

To discard:
git push origin --delete git-agent/fix-issue/main/20250620-143022
```

### create_app

`create_app` does not take a `ref` parameter. It scaffolds a new application and places it in
`{workspace}/new/{repoName}/`, already committed as an initial git commit. You then push it to a
new remote of your choice.

| Parameter | Description |
|-----------|-------------|
| `description` | Plain-English description of what the app should do |
| `baseName` | Base repo name (e.g. `todo-app`). Used as-is for a single type; suffixed for combinations |
| `type` | One or more of `react`, `react-native` (or `mobile`), `backend` (or `api`), separated by `+` or `,` |

**Type → tech stack mapping:**

| Type | Stack |
|------|-------|
| `react` | Vite 5 + React 18 + TypeScript |
| `react-native` | Expo (latest) + TypeScript + Expo Router |
| `backend` | Spring Boot 3 + Java 21 + Gradle (Kotlin DSL) |

**Repo naming for combinations:** a single type uses `baseName` unchanged; multiple types append
suffixes — `baseName-web`, `baseName-mobile`, `baseName-api`.

Example output:

```
# App scaffolded: todo-app

## todo-app-web (React (Vite + TypeScript))

**Local path:** `/opt/git-agent/new/todo-app-web`
**Files written:** 14

Push to a new remote:
cd /opt/git-agent/new/todo-app-web
git remote add origin git@gitserver:brian/todo-app-web.git
git push -u origin main

## todo-app-api (Spring Boot 3 (Java 21 / Gradle))
…
```

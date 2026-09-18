# git-agent — Autonomous AI Coding Agent

Spring Boot 3.5.3 service (port **8082**) that exposes seven AI-powered tools over the MCP protocol
(HTTP JSON-RPC 2.0). Most tools accept a `repo:branch:path` ref, check out an ephemeral git
worktree, run one or more LLM pipelines, and return a markdown result. Write-back tools commit to
a `git-agent/<tool>/<source-branch>/<timestamp>` proposal branch and push to origin — the source
branch is never modified. `create_app` works differently: it scaffolds a new repo from scratch in
`{workspace}/new/` rather than operating on an existing one.

## Build & run

```bash
./gradlew bootJar      # build fat JAR; runs Spotless + PMD + tests
./gradlew bootJar -x check  # build without quality gates
./run.sh               # start on port 8082 (plain java -jar, no special JVM flags needed)
./run.sh -d            # remote debug port 5005 (suspends until debugger attaches)
./run.sh -d 5006       # remote debug on custom port
./gradlew test         # run tests only
./gradlew check        # Spotless + PMD + tests (same as a full build)
```

Unlike ai-router, git-agent has no ONNX/gRPC native libraries. `./run.sh` is a plain
`java -jar` with no extra JVM flags.

Override properties at runtime without rebuilding:
```bash
./run.sh --server.port=9090 --ollama.planner-model=qwen3:30b-a3b
```

## Source layout

```
src/main/java/com/lantz/gitagent/
├── GitAgentApplication.java       Spring Boot entry; scans com.lantz.gitagent + com.lantz.mcp
├── config/
│   ├── GitAgentProperties.java    @ConfigurationProperties(prefix="git-agent") — workspace,
│   │                              sshKey, repos map, commitName/commitEmail
│   └── OllamaConfig.java          Creates four OllamaChatModel beans: plannerChatModel,
│                                  coderChatModel, critic1ChatModel, critic2ChatModel
├── git/
│   ├── GitRunner.java             ProcessBuilder wrapper; sets GIT_SSH_COMMAND, GIT_AUTHOR_NAME,
│   │                              GIT_AUTHOR_EMAIL, GIT_COMMITTER_* on every git invocation;
│   │                              throws GitRunner.GitException on non-zero exit
│   └── GitWorkspace.java          Manages bare clone cache + ephemeral worktrees under
│                                  {workspace}/repos/ and {workspace}/work/; bareRepo() clones
│                                  then fetches; createProposalBranch(); checkoutWorkingTree()
│                                  (git worktree add); removeWorkingTree() with fallback delete
├── mcp/
│   └── GitAgentMcpTools.java      Implements McpToolProvider; registers all seven tools;
│                                  mcpServerName() = "git-agent"
├── tools/
│   ├── ReviewFileTool.java        Read-only: Coder rewrites → git diff → Critic1 + Critic2 parallel
│   ├── DeepCodeReviewTool.java    Read-only: ReviewFileTool pipeline applied to every .java file
│   │                              in the ref; restores originals after diffing (never stages)
│   ├── DocumentFileTool.java      Write-back: Coder adds/updates Javadoc; stages + commits + pushes
│   ├── AddUnitTestsTool.java      Write-back: Coder generates JUnit 5 + Mockito test class per
│   │                              source file; skips files that already have a *Test.java;
│   │                              derives test path by replacing src/main/ → src/test/
│   ├── FixIssueTool.java          Write-back: Coder applies minimal fix; skips if diff is blank;
│                                  single-file only
│   ├── GenerateWithPlanTool.java  Write-back: Plan → Sanity-check → Code+Critics+Acceptance loop
│   │                              (max 3 coder attempts); AcceptanceResult record; isApproved()
│   │                              and parseAcceptanceResponse() package-private for unit tests
│   └── CreateAppTool.java         Scaffold: Plan → Generate all files → Write → git init + commit;
│                                  no GitWorkspace (new repo, not an existing one); files written to
│                                  {workspace}/new/{repoName}/; AppType enum (REACT, REACT_NATIVE,
│                                  BACKEND) with suffix/label; parseTypes() and parseFiles()
│                                  package-private for unit tests; supports type combinations
└── util/
    └── FileWalker.java            Resolves repo:branch:path to sorted List<File>; always excludes
                                   src/test/ at any depth; repoRelativePath() uses forward slashes
```

## Tool summary

| MCP tool name | Class | Mode | Model pipeline |
|---|---|---|---|
| `review_file` | `ReviewFileTool` | Read-only | Coder → diff → Critic1 ∥ Critic2 |
| `deep_code_review` | `DeepCodeReviewTool` | Read-only | Same pipeline per file (FileWalker) |
| `document_file` | `DocumentFileTool` | Write-back | Coder (Javadoc) → commit + push |
| `add_unit_tests` | `AddUnitTestsTool` | Write-back | Coder (test gen) → commit + push |
| `fix_issue` | `FixIssueTool` | Write-back | Coder (minimal fix) → commit + push |
| `generate_with_plan` | `GenerateWithPlanTool` | Write-back | Plan → Sanity → Coder → Critics → Acceptance (loop) |
| `create_app` | `CreateAppTool` | Scaffold | Plan (file tree) → Coder (all files) → write → git init + commit |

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
| `git-agent.workspace` | `/opt/git-agent` | Root dir; `repos/` and `work/` subdirs are created automatically |
| `git-agent.ssh-key` | `/home/brian/.ssh/id_git_agent` | Injected as `GIT_SSH_COMMAND ssh -i …` on every git call |
| `git-agent.commit-name` | `git-agent` | Git author/committer name on all proposal commits |
| `git-agent.commit-email` | `git-agent@local` | Git author/committer email |
| `git-agent.repos.<name>` | — | Short-name → SSH URL mapping; e.g. `Ai-router=git@gitserver:brian/Ai-router.git` |

`gitserver` is an SSH config alias (`~/.ssh/config Host gitserver`) that resolves to the actual
git server host. The alias must be present on whatever machine git-agent runs on.

### Ollama models

| Property | Default | Notes |
|---|---|---|
| `ollama.base-url` | `http://localhost:11434` | Planner, Coder, and Acceptance models |
| `ollama.planner-model` | `qwen3:32b` | Plan, Sanity-check, Acceptance judge |
| `ollama.planner-num-ctx` | `32768` | Planner context window (tokens) |
| `ollama.coder-model` | `qwen2.5-coder:32b` | Code gen, doc, tests, fix |
| `ollama.coder-num-ctx` | `32768` | Coder context window (tokens) |
| `ollama.critic-base-url` | _(same as base-url)_ | Critic Ollama endpoint; leave blank for single-node |
| `ollama.critic-model` | `qwen2.5:32b` | Both critics use the same model |
| `ollama.critic-num-ctx` | `8192` | Critic context window (tokens) |
| `ollama.timeout` | `PT10M` | ISO-8601 duration; applies to all four model beans |

All four beans also set `.truncate(false)` (hardcoded in `OllamaConfig`, not a property). Ollama's
server-side default silently truncates a prompt that exceeds `numCtx` and answers from what's left,
with a normal `200` and no signal that content was dropped; `truncate(false)` makes Ollama return an
error instead, so an over-budget plan/coder/critic call fails loudly rather than the pipeline
silently working from a truncated source file or plan.

In production, `ollama.base-url` points to the M2 Ultra (large models) and
`ollama.critic-base-url` points to the M2 Max (`10.0.1.247:11434`). Both critics run the same
model in parallel using separate bean instances (`critic1ChatModel`, `critic2ChatModel`).

## Key dependency notes

- **Spring Boot 3.5.3** — starter-web + starter-actuator. No Spring Data, no JPA.
- **LangChain4j BOM `1.20.0`** — only `langchain4j-ollama` is used (no `langchain4j-mcp` — git-agent
  is an MCP *server* via `com.lantz:mcpserver`, not an MCP client, so it's unexposed to the MCP
  protocol-version changes in langchain4j-mcp 1.19.0; see `mcpclient`'s CLAUDE.md for that). No
  `@AiService` interfaces. All LLM calls are direct
  `OllamaChatModel.chat(UserMessage.from(…)).aiMessage().text()`.
- **`com.lantz:mcpserver:1.6.0`** — provides `McpController` (JSON-RPC 2.0 over HTTP),
  `McpToolProvider`, and `ToolDefinition`. Published to `~/.m2`. Rebuild with
  `cd ../mcpserver && ./gradlew publishToMavenLocal` if the MCP library changes. The component
  scan includes `com.lantz.mcp` for this library's controllers.
- **Logback 1.5.18** — force-pinned via `resolutionStrategy` to prevent transitive downgrades
  that cause `AbstractMethodError` with Spring Boot 3.5.x.
- **Java 21** — `sourceCompatibility = JavaVersion.VERSION_21`.
- **No Lombok** — manual getters/setters in `GitAgentProperties`; no annotation processors.
- **No ONNX, no gRPC, no native libs** — no JVM flags required.

## Build quality gates

`./gradlew check` runs:
- **Spotless** (google-java-format) — `compileJava` depends on `spotlessApply`; sources are
  auto-formatted on every build.
- **PMD 7.3.0** (`pmd-ruleset.xml`) — `pmdMain` runs after `test`; `pmdTest` is disabled.
- **JUnit 5 tests** — three test classes: `GitAgentApplicationTest` (Spring context smoke),
  `GenerateWithPlanToolTest` (pure unit tests for `isApproved()` and `parseAcceptanceResponse()`),
  and `CreateAppToolTest` (unit tests for `parseTypes()` and `parseFiles()`).

## Git workspace layout

```
{git-agent.workspace}/
  repos/{repo}.git/       bare clone cache; git fetch on every bareRepo() call
  work/{repo}/{label}/    ephemeral worktree; label = "tool-name/yyyyMMdd-HHmmss"
  new/{repoName}/         scaffolded new repos created by create_app; persisted permanently
```

Worktrees are created in a `finally` block and always cleaned up via `git worktree remove --force`
with a fallback recursive delete. The bare clone is never deleted — it accumulates fetches and
serves as the object store for all worktrees of the same repo, avoiding redundant downloads.

## Architectural decisions

1. **Bare clone cache + git worktrees** — avoids re-cloning on every tool call. `git worktree add`
   shares object storage with the bare repo; cost is one `git fetch` per tool invocation.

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
   The sanity-check response is APPROVED (case-insensitive startsWith) or a bulleted gap list.

6. **No `@AiService` or tool wiring** — all LLM calls are direct `model.chat()` invocations.
   No LangChain4j agent proxies, no `@Tool` annotations. There is no ambiguity issue (unlike
   ai-router's five `OllamaChatModel` beans), but `@Qualifier` is still used for clarity since
   all four beans share the same type.

7. **`FileWalker` always excludes `src/test/`** — the exclusion is structural (path segment check
   `src` followed by `test`), not a glob. Applies at any depth in the tree. Test sources must be
   added by the user; git-agent only reads and generates main sources.

8. **`DeepCodeReviewTool` restores originals** — after writing the Coder's revision and running
   `git diff`, it immediately writes the original content back. No staged changes are left in the
   working tree. This makes the tool read-only even though it temporarily mutates the tree.

9. **SSH key isolation** — a dedicated key (`id_git_agent`) is injected via `GIT_SSH_COMMAND` on
   every git process. The key is never added to `ssh-agent`; `StrictHostKeyChecking=no` is set
   so the first connection to a new server does not prompt. Commit identity is also injected via
   environment variables, not from `~/.gitconfig`.

## Integration with ai-router

git-agent is an MCP server consumed by the ai-router (`~/git/Ai-router`). The ai-router's
`ExternalMcpRegistry` discovers git-agent's tools and proxies them to Claude Code. Claude Code
`~/.claude.json` entry:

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

`timeout` is milliseconds. `generate_with_plan` with three coder attempts can run 10+ minutes;
`deep_code_review` on a large repo is similarly long. Set it generously.

Both projects use `com.lantz:mcpserver:1.6.0`. If the mcpserver library is updated, rebuild and
republish both before deploying.

The ai-router's own repo (`Ai-router`) is registered in `git-agent.repos.Ai-router`, so git-agent
can review and propose changes to the router codebase directly.

## Adding a new tool

1. Create `src/main/java/com/lantz/gitagent/tools/MyTool.java` — `@Component`, inject the
   `OllamaChatModel` beans you need via `@Qualifier`, plus `GitWorkspace` and `GitRunner` for
   tools that operate on existing repos (scaffold tools like `CreateAppTool` only need
   `GitRunner` and `GitAgentProperties`).
2. Register it in `GitAgentMcpTools` — add a field, constructor parameter, and a
   `buildMyTool()` private method that returns a `ToolDefinition.of(name, description, params,
   matchPredicate, handler)`. Add the result to the `List.of(...)` in the constructor.
3. For **read-only** tools: call `workspace.bareRepo()`, `workspace.checkoutWorkingTree()`, run your
   pipeline in `try { … } finally { workspace.removeWorkingTree(…) }`.
4. For **write-back** tools: also call `workspace.createProposalBranch()` before `checkoutWorkingTree()`,
   then `workspace.pushProposalBranch()` after committing. Proposal branch name convention:
   `git-agent/<tool-slug>/<source-branch>/<yyyyMMdd-HHmmss>`.
5. For **scaffold** tools (new repo): create the directory under `{workspace}/new/`, write files,
   then call `git.run(dir, "init", "-b", "main")`, `git.run(dir, "add", ".")`,
   `git.run(dir, "commit", "-m", "…")`. No `GitWorkspace` needed.
6. Add unit tests in `src/test/java/com/lantz/gitagent/tools/MyToolTest.java`. Extract any
   parsing/classification logic into package-private static methods so tests don't require
   mocking the full LLM stack.

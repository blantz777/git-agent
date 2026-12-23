# Design: decisions, dependencies, the router, adding a tool

Reference for git-agent, moved out of `CLAUDE.md` (Ai-router#46). A section named in quotes
that isn't in this file is found through the table "Reference by topic" in `CLAUDE.md`.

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
   to `MAX_CODER_ATTEMPTS = 3`), together with its rejected attempt (the file as the build left
   it, at most 60,000 characters). After the loop the best attempt is committed (git-agent#15;
   before, the last): accepted, else one that builds with the fewest blockers, else one that
   compiles and only fails the check, else the last; later attempts win ties. The report names
   the attempt committed when it isn't the last. Tagged `[max-retries]` when none was accepted.
   The coder is asked for the target file's contents in its own language (the prompt used to say
   "Java source" for every file).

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

11. **Verify generated code before committing** — write-back tools compile with `BuildVerifier`,
    then run the repo's `check` (tests, PMD, coverage; `verify.check-command`, git-agent#14), and
    feed the failing output back to the Coder once (`generate_with_plan`: as the rework feedback).
    Code that still fails is committed anyway but tagged `[does-not-compile]` (or `[check-fails]`
    when it compiles), matching the
    `[max-retries]` approach: the human always gets the best attempt plus the reason.

12. **Status from an in-memory tracker, not logs or a database** — `ToolRunTracker` wraps every
    MCP call at the single dispatch point (`GitAgentMcpTools.run()`), so the tools themselves know
    nothing about it. History is bounded (50 runs) and lost on restart, which is fine for "what is
    it doing / what did it just do"; the full report still goes back to the caller and the change
    is on its proposal branch. The tracker sees the run end even when the router's MCP client has
    already timed out, which is the case the page is most useful for.

## Key dependency notes

- **Spring Boot 4.2.0** (Spring Framework 7.1, Tomcat 11) — starter-webmvc + starter-actuator. No
  Spring Data, no JPA. Our code is Jackson 2 (`com.fasterxml.jackson.*`); Spring MVC uses Boot 4's
  default Jackson 3 since it only serves Maps, records and Strings (`/api/status`), and mcpserver
  writes `/mcp` to the servlet response itself, so no `spring-boot-jackson2` (build-logic README,
  "Spring Boot 4 and Jackson"). Tests: `spring-boot-starter-webmvc-test` for `@AutoConfigureMockMvc`
  (`org.springframework.boot.webmvc.test.autoconfigure`); JUnit 6. Health contributors are in
  `org.springframework.boot.health.contributor`. The Boot version of the apps create_app generates
  (`git-agent.create-app.spring-boot-version`, 4.2.0 since 2026-11-22) is set apart from git-agent's
  own; see "Generated apps on Spring Boot 4".
- **LangChain4j BOM `1.24.1`** — only `langchain4j-ollama` is used (no `langchain4j-mcp` — git-agent
  is an MCP *server* via `net.blantz:mcpserver`, not an MCP client). No `@AiService` interfaces.
  All LLM calls are direct `OllamaChatModel.chat(UserMessage.from(…)).aiMessage().text()`.
- **`net.blantz:mcpserver:2.1.1-SNAPSHOT`** — the MCP server library (built on the official MCP Java SDK);
  provides `McpController` (Streamable HTTP, JSON-RPC 2.0) and `McpToolProvider`, and brings
  `net.blantz:mcp-api` (`ToolDefinition`, `ToolParameter`) transitively. Inside cluster-build it is
  substituted from `~/git/ai/mcpserver` source. The component scan includes `net.blantz.mcp`
  (`@ComponentScan({"net.blantz.gitagent", "net.blantz.mcp"})`) for this library's beans.
  `mcp.server.session-recovery=true` serves a client's stale `Mcp-Session-Id` on a fresh session
  after a restart instead of answering 404.
- **Logback 1.6.6** (Boot 4.2.0's version) — force-pinned via `resolutionStrategy` to prevent
  transitive downgrades that cause `AbstractMethodError`.
- **Java 27**, Spotless, PMD and JaCoCo all come from the `net.blantz.app-conventions` plugin
  (`~/git/ai/build-logic`).
- **No Lombok** — manual getters/setters in `GitAgentProperties`; no annotation processors.
- **No ONNX, no gRPC, no native libs** — no JVM flags required.

## Agent Skills

git-agent calls Ollama directly, so the router's skill injection never reaches its prompts.
`SkillLibrary` adds skills itself: `git-agent.tool-skills[<tool>]=<skill>,…` names the skills a
tool's coder prompt gets, read from `src/main/resources/skills/<name>/SKILL.md` (front matter
dropped, body in a `<skill name="…">` block after a line saying the model can't run tools). A fixed
list per tool, not similarity matching: a tool's job is known. A missing skill is logged and left
out. Wired today: `add_unit_tests` → `increase-code-coverage` (`AddUnitTestsTool.generate`; about
7.6k characters per test-generation prompt). Another tool needs a `skills.forTool("<tool>")` call
in its prompt as well as the property.

**Skills live in two places — change both.** A skill git-agent uses is a copy: `Ai-router/src/main/resources/skills/<name>/SKILL.md` (router chat) and `git-agent/src/main/resources/skills/<name>/SKILL.md` (git-agent tool prompts). A change in one location must be made in the other in the same change (`diff -r` the two `skills/<name>` folders to check). Today: `increase-code-coverage`, copied from `~/.claude/skills/increase-code-coverage`.

## Integration with ai-router

git-agent is an MCP server consumed by the ai-router (`~/git/ai/Ai-router`). The ai-router's
`ExternalMcpRegistry` discovers git-agent's tools and proxies them to Claude Code. The router's
entry is in `Ai-router/src/main/resources/mcp.properties`:

```properties
mcp.http.servers[0].name=git-agent
mcp.http.servers[0].url=${cluster.git-agent.url}
mcp.http.servers[0].timeout-seconds=10800
mcp.http.servers[0].enabled=true
mcp.http.servers[0].keyword-match=all
```

`keyword-match=all` makes a chat message trigger a tool only when it contains every word of the
tool's name. How to call and test every tool: [`docs/TESTING.md`](../../docs/TESTING.md).

`timeout-seconds` matters: the router's default per-call timeout is 90 s, and these tools run for
many minutes. To use git-agent directly from Claude Code instead, the `~/.claude.json` entry is:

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

`timeout` is milliseconds. `generate_with_plan` with three coder attempts and build checks can run
20+ minutes; `deep_code_review` at the 25-file cap is similar, and `create_app` (one call per file,
per component, then build and repair) took 51 minutes for a backend + frontend before the build
check was added. Set it generously; the router's own limit to git-agent is 3 hours.

Both projects use `net.blantz:mcpserver:2.1.1-SNAPSHOT`. If the mcpserver library changes, run
`./check-all.sh mcpserver` in cluster-build (it checks every dependent) and redeploy both.

The ai-router's own repo (`Ai-router`) is registered in `git-agent.repos.Ai-router`, so git-agent
can review and propose changes to the router codebase directly.

## Adding a new tool

1. Create `src/main/java/net/blantz/gitagent/tools/MyTool.java` — `@Component`, inject the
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
8. Add unit tests in `src/test/java/net/blantz/gitagent/tools/MyToolTest.java` — see the existing
   tool tests for the local-repo + mocked-model fixtures. Coverage must stay ≥ 95% line and branch.

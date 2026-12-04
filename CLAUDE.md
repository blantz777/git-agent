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

## Build & run

Build through the composite build in `~/git/ai/cluster-build`, which substitutes the `com.lantz:*`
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
`CrudWeb`, `CrudMobile`, `Scaffolds`, `Workspace`, `AppDocs`, `AppGenerator.outline`) are pinned by
golden files in `src/test/resources/golden/` (`CrudGoldenTest`); after an intended template change,
regenerate them with `GOLDEN_UPDATE=1 ./gradlew :git-agent:test --tests '*CrudGoldenTest'` and
review the diff.

```bash
./run.sh               # start on port 8082 (plain java -jar, no special JVM flags needed)
./run.sh -d            # remote debug port 5005 (suspends until debugger attaches)
./run.sh -d 5006       # remote debug on custom port
```

Deployed as the launchd system daemon `com.lantz.git-agent` on defiant (plist in `deploy/`, runs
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

## Source layout

```
src/main/java/com/lantz/gitagent/
├── GitAgentApplication.java       Spring Boot entry; scans com.lantz.gitagent + com.lantz.mcp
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
│   └── AppGenerator.java          Shared by both: per-file coder prompt (contract, declarations of
│                                  every other file, full text of related ones), single-file clean-
│                                  up, contract + name prompts, Gradle wrapper / contract /
│                                  .gitignore, build with planner-diagnosed repair rounds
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

### create_app and enhance_app

| `type` value | Stack scaffolded | Repo suffix (multi-type) | Build check |
|---|---|---|---|
| `react` | Vite 8 + React 19 + TypeScript, React Router 8 (`react-router`), Vitest 5, in the workspace's `apps/web` | `-app` | root install + core check + `tsc --noEmit` + `vite build` + `vitest run` |
| `react-native` (`reactnative`, `mobile`) | Expo SDK 58 + TypeScript + Expo Router, in the workspace's `apps/mobile` | `-app` (shared with the web app) | root install + core check + `tsc --noEmit` + Jest (coverage gate) + `expo export --platform ios --no-bytecode`, on Node 22 |
| `backend` (`api`, `server`, `spring`) | Spring Boot 4.2.0 + Java 21 toolchain + Gradle (Kotlin DSL) | `-api` | `./gradlew build` (compile + tests) |

**Generated apps on Spring Boot 4 (since 2026-11-22; before: 3.5.16).** The backend scaffold has
`spring-boot-starter-webmvc`, `-validation`, `-data-jpa`, springdoc 3.2.1, and the test starters
`spring-boot-starter-webmvc-test` and `spring-boot-starter-data-jpa-test` (Boot 4 split the test
slices into modules). Models trained on Boot 3 get Boot 4 wrong in known ways, so:
- the backend's stack notes add `AppGenerator.BOOT4_NOTES` (test-slice packages, MockMvc's own
  `MockMvcRequestBuilders`/`MockMvcResultMatchers` unmoved (run 79 imported them from a package that
  doesn't exist), `@MockitoBean`
  not `@MockBean`, MockMvc not `TestRestTemplate`, Jackson 3: `tools.jackson.databind.ObjectMapper`,
  `JacksonException`, annotations still `com.fasterxml.jackson.annotation`), and the app's
  CLAUDE.md gets the same rule (`AppDocs.backendConventions`);
- `CrudBackend`'s generated tests and the scaffold's `OpenApiDocsTest` use the Boot 4 packages;
- the stack notes read the app's own Boot version from its build file
  (`AppGenerator.bootVersion`/`isBoot4`). The Boot 4 repairs that used it (`jackson2Imports`,
  `mockitoBeans`, `autoConfiguredMockMvc`, `javaTimeJson`) never fired in runs 71-78 and were
  removed (git-agent#20): the notes and templates already get these right.
  `ImportFixer` already finds a moved class (`WebMvcTest`, `DataJpaTest`) on the app's classpath.
- **enhance_app moves a Boot 3 backend to Boot 4 first** (`EnhanceAppTool.migrateToBoot4`,
  `BootMigration`): before planning, it rewrites the build file (plugin version, `-webmvc`,
  springdoc 3.2.1, the two test starters) and the Java files (test-slice packages, `@MockitoBean`,
  Jackson 3 imports, `JacksonException`, the Jackson 2 `JavaTimeModule`/`WRITE_DATES_AS_TIMESTAMPS`
  setup dropped), then builds with only the model-free fixes (`AppGenerator.buildWithoutModel`).
  A passing build is committed on its own (`build: Spring Boot 3.5.16 → 4.2.0 [git-agent]`), so
  `git revert` undoes just the move; a failing one is reset and the app is enhanced on Boot 3 as
  before, with a "**Spring Boot:** stays on …" line in the report. Either way the planner is told
  the version in the app's build file.

Checked: `CrudSampleTest`'s four sample APIs (clinic, kitchen, meals, tasks) build on 4.2.0 with
283 tests passing and the coverage gate met. `BootMigrationSampleTest` (`BOOT_MIGRATION_DIR=<a copy
of an app>`) migrated copies of herb-garden-api and vet-clinic-app-api (both 3.5.16), which built
on 4.2.0 with all 60 and 122 tests passing and no fix needed. A full create_app or enhance_app run
with the models on Boot 4 is still to do.

**Scaffold versions (git-agent#24, 2026-11-25).** Renovate leaves the scaffolds alone; they move
on purpose, a step at a time, each checked by building `CrudSampleTest`'s samples and a create_app
run. Step 1: React 19.3.0 (web and mobile share one React at the workspace root) and React Router 7
(`react-router-dom` 7.18.7), since git-agent#26 (2026-11-27) React Router 8 (`react-router`
8.5.2: v8 has no `react-router-dom`; everything the templates use comes from `react-router`, and
the React notes say never to import or list `react-router-dom`). The model-free repair
`BuildRepairs.routerDomImports` rewrites a stray `react-router-dom` import in a v8 app to
`react-router` (`RouterProvider`/`HydratedRouter` to `react-router/dom`) and drops it from
`package.json`; npm would otherwise install v7's package and a second router. Apps made before
stay on React Router 7 (`enhance_app` doesn't move them; the repair leaves an app without a
`react-router` entry alone, and `react-router` resolves there too, as `react-router-dom` 7's
dependency). Step 2: Vite 8.3.8 with `@vitejs/plugin-react` 6.3.0, Vitest 5.1.2
with `@vitest/coverage-v8`, jsdom 31.0.1, jest-dom 8.0.0, `@types/node` 22.20.7; they need Node
22.12+, so `create-app.extra-path` puts nvm's Node 22 first (the sandbox VM has 22.23.2). **Vitest
4+ measures coverage differently:** V8 coverage is mapped through the source's AST and agrees with
Istanbul, so a change handler or a `.map` callback that never runs now counts, where Vitest 2
counted the whole JSX block as covered (the kitchen sample read 99% on Vitest 2, 84% on Vitest 5,
with the same tests). The templates' tests were raised to match: each form page's test changes every
field by its type (`CrudWeb.CHANGE_FIELD`: checkbox clicked, select moved, date/number/text
typed), and the App test routes one custom page (kitchen 97%, tasks 98%). Step 3: TypeScript 7.0.2 (the native
compiler; per-platform binaries as optional dependencies, so it installs with `--ignore-scripts`)
in the web app and the mobile app; TypeScript 7 removed `baseUrl`, so the web tsconfig's `paths`
start with `./` (`"@/*": ["./src/*"]`) and the React notes say so; `@testing-library/user-event`
14.6.13; the backend's Spotless 8.12.0 and springdoc 3.2.1 (`BootMigration` too). React stays
19.3.0, the mobile app's React Native version, so both apps share one React.

**create_app's flow (since 2026-11-16).** Each step is its own small class, so it can be read and
tested on its own:

1. **Scaffold** (`Scaffolds`, templates in `src/main/resources/scaffolds/<stack>/`, see its README).
   git-agent writes the known-good build and config files: `package.json`, `tsconfig.json`,
   `vite.config.ts` with Vitest, `index.html`, `src/main.tsx`, `vite-env.d.ts` and `setupTests.ts`
   for the web app; `build.gradle.kts`, `settings.gradle.kts`, `application.properties`,
   `Application`, `CorsConfig` and `ApplicationTests` for the API. The planner and coder are told
   these exist (`Scaffolds.notes`), and planned stand-ins for them are skipped (`Scaffolds.covers`:
   an `XxxApplication.java`, an `application.yml`, a `vitest.config.ts`). Runs 19–24 spent many
   repair rounds on coder-written config.
2. **Write in layers, compiling each** (`LayerCheck`). Files are written in `generationOrder`:
   types, clients, hooks, components, pages, app, entry, tests; entities, repositories, services,
   controllers, seeders, tests. After each layer the app is compiled (`*-layer-check-command`:
   `tsc --noEmit`, `gradlew compileJava compileTestJava`), and that layer's errors are repaired
   before the next layer is written: first the fixes without a model, then the repair coder, at
   most `layer-check-attempts` times, undone if they make it worse. Errors about planned files not
   written yet don't count. Later files are written against code that compiles, so one wrong
   signature isn't copied into every page. The report lists each layer that had errors.
3. **Tests from the code** (`AppGenerator.testTask`). A test is written last, with the full text of
   the class it's named for and what that class uses, rather than from the plan.
4. **Build and repair rounds** (`buildAndRepair`).
   - **How files are fixed:** the repair coder (thinking on) fixes a long file with search/replace
     edits (`EditBlocks`, `fixFile`; `edit-min-lines`), and falls back to a whole rewrite when the
     edits don't apply.
   - **After a round that made the build worse,** the next round:
     - takes its diagnosis from the escalation model, gpt-oss:120b on defiant (`escalate`);
     - builds two candidate repairs, written in parallel: the repair coder's, and the plain coder's
       whole files (`best-of-two`). It keeps the better build.
   - **After the last round,** the fixes without a model run once more.
5. **Parallel apps.** The web app and the API are scaffolded at the same time (`parallel-types`).
   While one app builds, the other's files are written. ultra64's Ollama is not set to serve two
   requests at once: both of its models (~62 of 64 GB) are loaded, and more parallel slots would
   multiply their context memory.
6. **Coverage gate.** `coverage-minimum` (0.9; 0.8 until 2026-11-19) adds a JaCoCo line-coverage gate to a generated
   backend's `build.gradle.kts`, and `web-coverage-minimum` (0.9; 0.6 until 2026-11-19) a Vitest v8 gate (thresholds,
   entry point, declarations and tests excluded) to a React app's `vite.config.ts`; the planner
   and coder are told to plan a test for each service, controller, hook, component and page
   (`Scaffolds.notes`). A build where every test passes but the gate fails scores as
   `BuildScore.COVERAGE` (between failing tests and passing; errors = points short), and its repair
   round asks no planner: it writes tests, from the code they cover (`testTask`), for up to 5 files
   no test names, largest first (`CoverageGate.newTests`), keeping those that pass if some fail.
   Turned on 2026-11-17 after run 31 built clean (on a copy, its API had 93.9% line coverage and
   its web app 26.5%: 18 of its files had no test).

7. **README.md and CLAUDE.md** (`AppDocs`, since 2026-11-20, git-agent#4). Written after the build,
   without a model, from the app's own files: the stack, how to run, test and build it, the
   coverage gate read from `build.gradle.kts` / `vite.config.ts`, the endpoints read from the
   controllers (the contract's summaries name what each does; an endpoint only the contract has is
   left out), the pages from `App.tsx` and `customRoutes.tsx`, the layout from the paths, the
   conventions the templates rely on, and the entities from the domain model. A planned
   `README.md` or `CLAUDE.md` is never sent to the coder. The parts that follow the code are blocks
   between `<!-- git-agent:NAME start -->` and `<!-- git-agent:NAME end -->`: `enhance_app` rewrites
   only those after a change (or writes both files whole in an app that has none), so text written
   by hand outside them stays.

8. **The frontends are one npm workspace** (git-agent#5, 2026-11-20; `Workspace`). The web app and
   the mobile app go in one repo, `<name>-app` (or just `<name>` for a single type; a name already
   ending in `-app` isn't given it twice), with the API still its own `-api` repo:
   - `packages/core` (`@app/core`): the logic once, in plain TypeScript with no React and no DOM.
     It holds the CRUD templates' `types.ts`, `labels.ts`, `format.ts`, `api/client.ts` and
     `api/<plural>.ts`, and `test/samples.ts`, with their Vitest tests (`labels.test.ts` too) and the
     same line-coverage gate. `Workspace.split` moves them out of `CrudWeb`'s output and rewrites the
     web app's imports to `@app/core/…`. A coder's relative import of a real core module is
     rewritten the same way (`AppGenerator.toCore`); a coder's own `src/api/x.ts` stays in the app.
     The client takes `setApiBase` (default `/api`), so the mobile app can point it at a URL.
     `labels.ts` names each row by its `name`, `title` or `label`, else its first short text; an
     entity with none is named by its first long text, cut to 60 characters, else its first date
     (`DomainModel.Entity.fallbackLabel`, git-agent#10; run 70's visits showed as "#1"), and only
     then by its id. The web list makes that the link column.
   - `apps/web`: today's Vite app, unchanged except its imports. Its folder is built as before, so
     the model-free repairs see `package.json`, `vite.config.ts` and `src/` where they expect them.
   - `apps/mobile` (`CrudMobile`, scaffold `scaffolds/mobile/`): Expo SDK 58 (React 19.3, React
     Native 0.88, Expo Router), screens per entity (list, new, `[id]`) over two generic components
     (`EntityList`, `EntityForm`, with `src/form.ts` and a field list in `src/fields.ts`), Jest +
     jest-expo + the React Native Testing Library 14 (`render` and `fireEvent` are async: always
     awaited). The coder writes only extra screens, listed in `src/customScreens.ts`. The scaffold's `app/_layout.tsx` makes the header opaque (`headerTransparent: false`): on iOS 27 the glass header covered every screen's first rows (seen in the Simulator on run 70).
   - **Installs run at the workspace root** (`Workspace.inWorkspace`): `npm install` inside an app
     folder installs only that app. Since git-agent#24 (2026-11-25) both apps are on React 19.3.0:
     the root `package.json` pins it and its types, so npm keeps one React at the root, which the
     web app, the mobile app and React Native share. (Before, the web app was on React 18 at the
     root and the mobile app's React 19 sat in `apps/mobile/node_modules`, which Jest, Metro and
     tsconfig were pointed at; apps made then keep that.) Metro still has
     `disableHierarchicalLookup` with `apps/mobile/node_modules` first, then the root's, and
     `app.json` keeps `experiments.tsconfigPaths: false`.
   - **Builds:** in a workspace, an app's build installs at the root, then checks the core (`tsc`,
     Vitest; `create-app.core-check`), then the app. The mobile build (`mobile-build-command`) runs
     on Node 22 from nvm (Expo 58 needs 22.13+; the PATH's Node 20 builds the web app):
     type-check, Jest with the coverage gate, and `expo export --platform ios --no-bytecode`, which
     bundles the app without a simulator (no Hermes bytecode: the sandbox VM is arm64 Linux, and
     hermes-compiler ships only an x86-64 Linux `hermesc`, so runs 78 and 80 failed there).
   - **One commit per repo:** apps sharing a repo are scaffolded one after the other and committed
     together; repos still run in parallel (`scaffoldAll`).
   - `enhance_app` expands a workspace repo into its app folders and changes each as a single app,
     with git at the repo root (`EnhanceAppTool.appFolders`, `repoRoot`); `-web` and `-mobile` repos
     made before the workspace still work.
   - **The core changes first** (git-agent#23, after the git-agent#11 live test, where a rating
     never reached `Book` in `types.ts` and the web PR didn't build): before a workspace's first
     app folder, `EnhanceAppTool.updateCore` asks the planner which core files the change needs
     (`enhance-app-tool/core-plan.txt`: types, labels, samples, API modules; `NONE` when none),
     and the coder rewrites each (`AppGenerator.writeCoreFile`: no `@app/core` import rewrite).
     Each app's planner and coder then get the core's real declarations
     (`Spec.core` → `Workspace.notes`), its build checks the core, and its commit includes it.
     Once per repo; a PR revision runs it too. The apps' repair rounds still can't write the core.
   - Checked on `CrudSampleTest`'s three samples (tasks, meals, kitchen: every field type, a
     self-reference): core 100% lines, web 99%, mobile 98%, the iOS bundle exported.

9. **The API documents itself** (git-agent#3, 2026-11-20). The backend scaffold adds springdoc
   (`springdoc-openapi-starter-webmvc-ui` 3.2.1, the Boot 4 line; 2.9.1 for Boot 3.5 apps) and `config/OpenApiConfig`:
   Swagger UI at `/swagger-ui.html`, the spec at `/v3/api-docs`, checked by the scaffold's
   `OpenApiDocsTest`. `OpenApiAnnotations.annotate` gives a `@RestController` its `@Tag` and each
   mapping method its `@Operation` (a summary from the method: "List meal plans", "Get a meal plan";
   otherwise its name in words) and, on an `{id}` path, a 404 `@ApiResponse`. It runs on the
   templated controllers (`CrudBackend`) and on every Java file the coder writes for a backend
   (`AppGenerator.toCore`, so `enhance_app` too), and on a Java file `fix_issue`,
   `generate_with_plan` or a PR revision writes in a repo whose build file names springdoc
   (`ToolSupport.writeCode`, `OpenApiAnnotations.documented`; elsewhere the annotations wouldn't
   compile); what is there stays, and it is idempotent. With
   CRUD templates, `OpenApiPathsTest` checks every entity's paths are in the spec. The API's README
   links its Swagger UI. The contract stays the planner's `openapi.yaml`; spec-first generation
   (openapi-generator) was not adopted: the templates already write the CRUD from the domain model.

Multiple types are separated by `+` or `,` (e.g. `react+backend`); each gets its own repo under
`{workspace}/new/{repoName}/`, committed and ready to push. Arguments: `description` and `type`
required; `baseName` optional (the planner suggests one, made free with `-2`, `-3`, …); `port`
optional (the backend's `server.port` and the frontend's proxy target; default
`git-agent.create-app.default-port`, 8180, since 8080 is the router's on defiant).

Why it works the way it does (the 2026-11-12 company-admin run, where neither app built — see
`Ai-router/documentation/pending/Claude_Code_Frontend_Design.md`):

- **Contract.** A backend with a frontend gets one OpenAPI 3 contract (`openapi.yaml`, written by
  the planner, checked with SnakeYAML, one retry) in both repos and in every planner and coder
  prompt, so paths and schemas agree (they didn't: `/employees` vs `/employee`).
- **Context.** Each coder prompt has the declarations of every other file (Java members and
  mapping annotations, TS exports, the start of config files) and the full text of as many files
  as fit in 40,000 characters, those named in the task first. Before, later files saw only the
  first ~40,000 characters of earlier ones, and names drifted.
- **Paths per repo.** Every planner prompt says paths are relative to the repo root and the repo
  holds only its own part; `AppGenerator.inRepo` drops a leading `<repoName>/` and leaves out
  paths under `frontend/`, `backend/`, `web/`, `client/`, `ui/`, `server/`, `api/` or `mobile/`.
  In the 2026-11-13 run the backend's files all went under `hr-payroll-tracker-api/` next to a
  `frontend/` folder, Gradle found no build at the root, and all three repair rounds were spent
  on "does not contain a Gradle build".
- **Fixed package and build files** (backend). The Java package is `com.example.<name>`
  (`AppGenerator.javaPackage`: the repo name without `-api`, letters and digits; `enhance_app`
  uses the existing `*Application.java`'s package) and every prompt says where Java files go.
  git-agent writes `build.gradle.kts` (Boot + dependency-management plugins, the Java toolchain,
  web, validation, data-jpa, H2, test) and `settings.gradle.kts` itself (`starterFiles`); the coder
  is told to use no other library, and a repair round may still edit them. In the second
  2026-11-13 run the plan's folders said `commanitymanager` while half the classes declared
  `companymanager` (101 compile errors), and a coder-written `filtering { }` block in
  `build.gradle.kts` survived all three repair rounds.
- **One file per answer.** `AppGenerator.singleFile` drops a leading `=== FILE:` line, cuts at a
  later marker, and cuts a Java file at a second `package` line (the coder had written whole
  classes twice). It also drops bare tag lines (and lone `<`/`>`) at either end of a non-markup
  file: in run 3 the coder's own markup (`</parameter>`, `</antThinking>`, `</output>`) ended up
  in two Java tests and two `.tsx` files, and javac stopped there. And it joins the code blocks of
  one answer that share the largest block's language (`LlmText.codeJoined`): in run 4 the coder
  split two files into an imports block and a body block, and keeping only the larger dropped
  every import. Import-only blocks go first (after a `package` line): in run 5 the coder sent the
  class, then the missing import in a block of its own, and joined in order it landed after the
  class.
- **Provided files.** git-agent writes the Gradle wrapper itself (its own, bundled from
  `gradlew` + `gradle/wrapper` by `processResources` into `create-app/`), the contract, and the
  build folders in `.gitignore`; the coder never writes these (`AppGenerator.PROVIDED`).
- **Build and repair.** The app is built in its folder; on failure the planner reads the end of the
  build output and lists files to fix, create or `DELETE`, and the coder rewrites each, up to
  `repair-rounds` times. git-agent adds a "create class X" line for every javac `symbol: class X /
  location: package <app package>` (run 4's planner never created two missing exception classes in
  three rounds), and a round rewrites at most 10 files, new and build-output-named ones first
  (`AppGenerator.focus`; run 4's third round rewrote 31 and fixed nothing). Every project file the
  build output names (a path with a folder) also gets a repair line (`AppGenerator.namedFileLines`):
  in run 5 the web planner's answer named no file git-agent could parse, the loop stopped after one
  round, and tsc's errors in one page stayed. When every error line names a test file (the app's
  code compiles), the planner is skipped: each failing test is repaired on its own with the full
  text of the app files it refers to by name and the instruction to change the test, not the code
  (`AppGenerator.errorFiles`, `isTestFile`, `codeUnderTest`); in run 6 both apps' code compiled but
  their tests called methods and a constructor by other names or argument orders, and three planner
  rounds rewrote the code instead. Before each round, a wrong Java import (javac "cannot find
  symbol" / "package does not exist" on an `import a.b.C;` line) is corrected without a model when
  `C` is in exactly one other package of the app's own sources or its test compile classpath (read
  with a Gradle init script; `ImportFixer`): run 7's last API error imported `MockitoExtension` from
  a Spring package. Each build is scored (`BuildScore`: setup/dependencies < app code doesn't compile
  < only tests don't < later step < passed, then fewer error lines), and a round that makes the
  score worse is undone (files written back, new ones deleted): run 7's third web round rewrote
  `package.json` and turned 7 type errors into a failed install. A coder-written `.json` must parse
  (`AppGenerator.checkedJson`: strict, a trailing comma removed if that fixes it; `tsconfig*.json`
  may have comments) or the file isn't written. The report lists each build's score and first
  errors under "Repair rounds:". Run 8 added: a top-level file counts as named when a line gives it
  as a compiler location (`tsconfig.json(25,18):`; `AppGenerator.names`); a `tsconfig` reference to
  a file tsc reports missing (TS6053) was dropped without a model (removed in git-agent#20);
  a TypeScript/JavaScript answer that repeats the file (its first `import` line again after code) is
  cut there (`singleFile`); and when a Gradle app's tests ran and failed, the failed tests (file,
  test, first message line, first app stack frame) are read from `build/test-results` and added to
  the build output the planner and coder see, and the score counts failed tests
  (`BuildRepairs.withTestFailures`). Run 9 added: blank lines around a stray tag no longer keep it
  (a test ended `}`, `</thinking>`, blank); a missing `@testing-library/dom` (the peer of React
  Testing Library 16, which `--legacy-peer-deps` doesn't install) is added to `package.json` when tsc
  says `@testing-library/react` doesn't export `screen`/`waitFor` (`BuildRepairs.testingLibraryDom`, removed in git-agent#20),
  and the React notes name it; and a round that clears javac syntax errors isn't undone for the
  errors they were hiding (`BuildScore.syntaxOnly`). Run 10 added: any `import` line after code in a TypeScript/JavaScript answer
  starts another file and is cut (a vitest test had been appended to a page); the import fixer moves an
  import of the app's own package only to another of its packages, never to a library class of the
  same name; and a method javac reports missing on one of the app's classes gets a repair line on that
  class (`AppGenerator.missingMethodLines`). Run 11 added: a TypeScript file's declarations list the members of its exported objects, interfaces, types, classes and enums and its props interfaces, and a stylesheet's are its class names (`AppGenerator.scriptOutline`, `cssOutline`; the pages had guessed the API client's method names and `App.tsx` every page's props); files are written in dependency order, types → API clients and utilities → hooks → components → pages → `App` → entry point, tests last (`AppGenerator.generationOrder`); and a coder answer is capped at `ollama.coder-num-predict` tokens (12000), so a looping answer stops instead of running into the 10-minute timeout (run 11 lost 30 minutes to three). Run 12 added: Java and Kotlin sources are ordered by package too, entities and DTOs → repositories, exceptions and config → services (interface before `Impl`) → controllers → seeders → the application class (`AppGenerator.jvmRank`; the plan's alphabetical order had every controller guess its service's method names); an exported TypeScript function's outline adds the keys of the object it returns (`returns { … }`, so pages see what a hook gives them); before a repair round's model calls, a package tsc can't find is added to `package.json` (`BuildRepairs.missingPackages`; same-scope version, a known one, else `latest`) and a React hook or React Router name used without an import gets one (`BuildRepairs.missingNamedImports`); a tool call the model writes out (`</parameter>`, `</invoke>` lines) is stripped from its answer (`LlmText.prose`; one leaked into `package.json`); and the React notes say interfaces are compile-time only and a catch variable is `unknown`. Run 13 added: redundant export statements at the end of a TypeScript file (a second default export, `export { X }` for an exported `X`) are dropped from every coder answer (`AppGenerator.tidyExports`; half of run 13's web errors); fixes without a model repeat within a round while they find something; npm's 404 on a package renames a known misspelling (`vitest-ui` → `@vitest/ui`) or removes it, and a version npm can't match becomes `latest` (`BuildRepairs.unknownPackages`); a Spring test reading the port under a bare `@SpringBootTest` gets `webEnvironment = RANDOM_PORT` (`BuildRepairs.randomPortTests`); and `repair-rounds` went from 3 to 5 (run 13's API compiled in round 3, leaving no round for its failing tests). Run 14 (web 2 errors, API 1 left) added: in a chained Java statement javac reports "')' or ',' expected" for, each `.call(…)` line that leaves parentheses open is closed (`BuildRepairs.unbalancedChainCalls`; javac names the statement's last line, so three model rounds rewrote the wrong one); invented Hamcrest matchers (`isString()`, `isList()`) become `instanceOf(…)` (`BuildRepairs.hamcrestMatchers`) and the Spring notes list the real ones; and a component rendered with children it doesn't take gets a repair line for its own file, found through the renderer's import (`AppGenerator.childrenPropLines`; five rounds rewrote `App.tsx` around `<MainLayout>`). Run 15 (web 1 error, API 11 failed tests) added: tsc's parse errors (TS1005 and the like) count as syntax-only, so fixing one and uncovering the type errors it hid is progress, not worse (`BuildScore.syntaxOnly`; three rounds that fixed `main.tsx` were undone); with Hibernate creating the tables, a `data.sql` and no `schema.sql`, `application.properties` gets `spring.jpa.defer-datasource-initialization=true` (`BuildRepairs.deferredDataSql`; the context failed on "Table not found"); a `@RestControllerAdvice` whose catch-all `@ExceptionHandler(Exception.class)` would turn the services' `ResponseStatusException`s into 500s gets a handler that keeps their status (`BuildRepairs.responseStatusHandler`); a failed test's line ends with the root `Caused by:` of its stack trace (`BuildRepairs.testFailures`; "Failed to load ApplicationContext" alone hid it); and the Spring notes say a controller test's mock throws what the service throws and stubs only what it uses. Run 16 (web 3 errors, API 47 failed tests) added: when tsc says a value from `const x = await f(…)` doesn't fit and the imported `f` is declared to return exactly that type, `f`'s file gets a repair line (`AppGenerator.returnTypeLines`; four rounds rewrote a page while `departmentService.ts` declared the wrong return type); a root cause keeps the lines its message continues on, up to 600 characters (`BuildRepairs.rootCause`; Spring's "Ambiguous mapping" names both beans on later lines); a non-public controller class written into another class's file is removed when Spring reports its mapping as ambiguous (`BuildRepairs.duplicateMappingClasses`); a `@SpringBootTest` that autowires `MockMvc` gets `@AutoConfigureMockMvc` (`BuildRepairs.autoConfiguredMockMvc`); and the Spring notes say tests check a `ResponseStatusException`'s status, not its text, and verify the repository method the service really calls. Run 17 (web passed in round 2; API 36 failed tests) added Mockito repairs (`MockitoRepairs`): stubs Mockito reports as unnecessary are deleted from the test method, or marked `lenient()` in shared setup (`unnecessaryStubs`; the failed-test line now names where, from Mockito's message); a mocked call mixing a raw value with a matcher gets `eq(…)`, and a `MockMvc` test stubbing with a request object whose class has no `equals` uses `any(Type.class)` (`argumentMatchers`; the controller sees a copy read from JSON, so the stub never matched and the body was empty); a service test failing on a 404 from an `orElseThrow` gets a repair line naming the lookup it didn't stub (`unstubbedLookupLines`; a round rewrote the services instead and broke them). A failed test's message keeps the lines after a first line ending in ":" (`BuildRepairs.summary`: Mockito's "Wanted but not invoked" names the calls made), and `HttpStatus x = e.getStatusCode()` becomes `HttpStatus.valueOf(….value())` (`BuildRepairs.httpStatusCodes`). On run 17's API these took 36 failures to 15. Run 18 (web passed in round 3; API 2 errors) added: a file the coder answers with nothing is asked for once more (`CreateAppTool`; `SalaryRecordServiceImpl.java` came back empty); and a class javac reports missing from the app's own package where it's used unqualified ("location: class FooServiceTest") gets a create line when its name is an app class's (`…Impl`, `…Service`, `…Controller`, …) and no file declares it, which also stops the round being tests-only (`AppGenerator.missingClassLines`; five tests-only rounds rewrote the tests around the missing service). Run 19 (web 34 errors, API 1 error) added: javac's "')' or ',' expected" counts as a syntax error, so the errors fixing it uncovers are progress (`BuildScore.syntaxOnly`; three rounds that closed a test's missing ")" were undone); and a Java or script answer that is one line ending in ":" ("Here's the corrected file:" and no code) counts as empty, so the file keeps its content (`AppGenerator.singleFile`; it replaced `EmployeeForm.tsx`). Run 20 (web 3 errors, API 10 failed tests) added: an `@InjectMocks` field with an initializer (`= new FooServiceImpl(repo, …)`, run before the mocks exist) is declared as that class and left to Mockito (`MockitoRepairs.injectMocksInitializers`); a failed test's line names the calls the code made when Mockito says "Wanted but not invoked" (`BuildRepairs.unwantedCalls`), and a verify of `deleteById` where the code called only the namesake `delete` verifies that with `any()` arguments and drops its `doNothing()` stub (`MockitoRepairs.unwantedVerifies`; on a copy of run 20's API these two took 10 failed tests to none); and a script answer's closer lines after its last top-level `}` are dropped (`AppGenerator.withoutTrailingClosers`; answers repeated `</div>`, `);`, `}` once or for thousands of lines). Run 21 (web 4 errors, API 12 test compile errors) added: a class javac can't find with no import gets one: the app's one class of that name, else a JDK class (`java.util`, `java.time`, …), else the one library class (`ImportFixer.missingImports`; a service test lacked `Optional`, two repositories and `ResponseStatusException`, and three rounds created a `ResponseStatusException` class in the service package instead); `when(mock.voidMethod(…)).thenThrow(e)` (javac: "'void' type not allowed here") becomes `doThrow(e).when(mock).voidMethod(…)` (`MockitoRepairs.voidStubs`); and a page awaiting a hook function that returns nothing gets a repair line for the hook's file (`AppGenerator.returnTypeLines` via `hookFile`). Run 22 (web 3 errors, API 20 failed tests, all after the last round) added: when the last round leaves the build failing, the fixes without a model run once more (`AppGenerator.withoutModel`; the last round's tests lacked `@AutoConfigureMockMvc`, which `autoConfiguredMockMvc` adds, but no round followed); a Vite app tsc fails on `import.meta.env` or a CSS or image import gets `src/vite-env.d.ts` with the `vite/client` reference, or the reference put first in its own (`BuildRepairs.viteClientTypes`; the coder's replacement was 580 lines that didn't parse); and a package Node can't find while loading `vite.config.ts` ("Cannot find package '@vitejs/plugin-react'") is added to `package.json` like one tsc can't find (`BuildRepairs.missingPackages`). Run 23 (web 1 error hiding 153, API 4 test compile errors) added: a build whose tests ran is never scored as setup (`BuildScore.of`; Hibernate's "Could not resolve attribute" matched the setup pattern, so three rounds that made the tests compile were undone); a derived `findByXId` or a `@Query`'s `alias.xId` that Hibernate can't resolve, where the entity has a relation `x`, queries `x.id` (`BuildRepairs.relationIdQueries`); `jsonPath(…).value(n, delta)` loses the delta (`jsonPathDeltas`); a tsconfig with non-relative `paths` and no `baseUrl` gets `"baseUrl": "."` (`tsconfigBaseUrl`); top-level `void name;` lines are dropped from every script answer and file (`withoutVoidLines`, `voidLines`; 40 errors); tsc lacking jest-dom matchers gets `import '@testing-library/jest-dom/vitest'` in the config's `setupFiles` file, written when missing (`jestDomMatchers`); `vite.config.ts` using `path` or `__dirname` gets `@types/node` (`nodeTypes`); and a test whose `vi.mocked(api)` members lack mock methods gets `vi.mocked(api, true)` (`deepMocked`). On copies of run 23's apps, the API passed and the web went from 153 errors to 47. Run 24 (web 1 error, API 8 test compile errors) added: Vite's 'Could not resolve "./A.css"' is scored after compiling, not as setup (`BuildScore`; three rounds that made tsc pass were undone), and a relative stylesheet import with no file gets an empty one (`BuildRepairs.missingStylesheets`); javac's "illegal character" counts as syntax, as does a cascade of errors all on one line (`BuildScore.syntaxOnly`); markdown notes a coder writes after the last top-level `}` are dropped from every Java and script answer and file (`AppGenerator.withoutTrailingProse`, `BuildRepairs.trailingProse`; a repair answer ended a test with "- **Stubbing discipline**" bullets and four rounds never got past them); `import static org.hamcrest.Matchers.*` beside a Mockito wildcard becomes imports of the matchers used (`hamcrestWildcard`; `any` was ambiguous); `ResponseStatusException.getStatus()` becomes `getStatusCode()` (`responseStatusGetStatus`), Jackson 3 imports become Jackson 2's (`jackson2Imports`), `jsonPath(…).isList()` becomes `isArray()`, and `voidStubs` handles BDD `given(…).willThrow(…)`. Repair rounds now rewrite files with `repairCoderChatModel`: the coder with thinking on and a 24000-token cap (`ollama.coder-repair-think`, `ollama.coder-repair-num-predict`); first-pass files keep the plain coder. On a copy of run 24's API these took 8 compile errors (hiding 13 more) to a build that compiles with 23 of 67 tests failing. Run 25 (the last before the restructured flow; web passed in round 5, API 1 failed test) added: a service test failing on a 404 thrown right after `if (!repo.existsById(…))` in the service gets `when(repo.existsById(any())).thenReturn(true)` as its first line, unless it already stubs that check (`MockitoRepairs.existenceStubs`; the test stubbed only `findById`); on a copy of run 25's API that made the build pass. Run 26 (the first of the flow above; 3 h 16 m; API passed with 87 tests, web compiled with 13 of 54 tests failing in one file) added: a vitest spy expecting `/api/items` where the service passes `/items` to a client that adds `/api` drops that prefix from the test's `toHaveBeenCalledWith` paths, when every mismatch vitest shows in the file is the same leading segment (`BuildRepairs.calledPathPrefixes`; on a copy of run 26's web all 54 tests then pass); and the repair coder caps its answer at 12000 tokens, isn't retried, and falls back to the plain coder when its call fails (`fixFile`; four thinking repairs ran into the 10-minute timeout, each retried twice, about two hours lost). Run 27 (4 h 4 m; API passed, web compiled with 51 tests failing) added: where the code calls its client with `/api/items` though a file of the app sets `'/api'` as the client's base (so requests go to `/api/api/items`), the modules the failing test imports lose that prefix from their path literals, when every mismatch vitest shows for that test is the same leading segment (`BuildRepairs.doubledPathPrefixes`; two of four services); and the React scaffold's `src/setupTests.ts` stubs jsdom's missing `ResizeObserver`, `IntersectionObserver`, `matchMedia` and `scrollTo` (16 tests failed on `ResizeObserver`). On a copy of run 27's web these took 51 failures to 11, all tests that mock one `fetch` response and call twice. Run 28 (2 h 21 m; neither built: the web's route table was a `.ts` file with JSX, and the API had a service test written into the controller test's file) added: a `.ts` file tsc can't parse that has JSX is renamed `.tsx` (`BuildRepairs.jsxInTs`; a fix's changes can now map a path to `null`, which `writeFiles` deletes); `export const P = P;` after `export function P` is dropped from every answer (`AppGenerator.tidyExports`; 66 errors); a name imported from a module that doesn't export it, when exactly one app file does, is imported from that file (`misplacedNamedImports`; the route table took every page from the list page); a test class is renamed after its file (`testClassNames`); a decimal `jsonPath(…, is(2000000.0))` or `closeTo(…)` becomes `jsonPath(…).value(…)`, which converts the JSON number (`jsonPathNumbers`; a whole `BigDecimal` is written as an integer); and a failing test using `java.time` with its own `new ObjectMapper()` or standalone `MockMvc` reads and writes ISO dates (`javaTimeJson`). On copies of run 28's apps these took the API from 16 failed tests to 5 and the web from 14 errors (hiding 83) to 10. Run 29 added (API clean; web compiled with 8 failing tests): a custom hook's function parameter listed in a dependency array moves into a ref (`BuildRepairs.unstableHookCallbacks`; an inline fetcher re-ran `useApiData` forever and the page never left "loading"); a test file vitest found no suite in and with no test call is removed (`emptyTestSuites`; a cut-off file of mocks); a test rendering a `useParams` page bare in a `MemoryRouter` renders it on the app's own parameterized route (`routeParamsInTests`); `getByRole('alert'|'status', { name })` in a test that failed on it becomes `getByText(…, { selector })` (`alertNames`; those roles take no name from their text); and the React notes state all three. On a copy, run 29's web tests went from 8 failures to 2 (both real logic). Run 30 (new planner names; API clean again; web compiled with 12 failing tests and 4 empty test files) found two older faults: the build output the repairs read was only its last 80 lines, which in a vitest run are one Testing Library DOM dump, so no fix or coder saw a failure's name or message (`BuildVerifier.condense` now keeps up to 60 failure lines from before the tail, and create_app builds run with `NO_COLOR`, `COLORS=false` and `DEBUG_PRINT_LIMIT=1500`, `AppGenerator.QUIET_TEST_OUTPUT`); and `singleFile` cut a test at its first `import` after a `vi.mock` call as if a second copy of the file began there (four of seven tests lost; in a test only a repeated import starts a copy now). Also: `getByText('X')` that found several elements becomes `getByRole('button', { name })` on a line that clicks or names a button, else `getAllByText(…)[0]` (`BuildRepairs.ambiguousTextQueries`). On a copy, run 30's web tests went from 12 failures and 4 empty files to 5 failures. Run 31 (API clean; web compiled with 1 of 135 tests failing): a failing test whose mock resolves through `setTimeout(…, 1000)` or longer never shows up in a `waitFor`, which gives up at 1000 ms, so those delays become 50 ms (`BuildRepairs.slowTestTimers`), and the React notes say so. On a copy, that made run 31 build clean: both apps, all tests. Run 32 (the last without coverage gates; web 2 errors, API 1 failed test) added: merge-conflict marker lines are dropped from every Java and script answer and file, keeping the part after `=======` in a `<<<<<<<` block (`BuildRepairs.withoutConflictMarkers`, `conflictMarkers`; a lone `=======` in a hook stopped tsc, and all five rounds' edits tripped over it); and a service whose failing test stubs `repo.save(…)` with a return value keeps that value, `entity = repo.save(entity);` (`MockitoRepairs.discardedSaves`; the test saw the unsaved entity's null id). On a copy, run 32's API then passed and its web was down to one missing `}`. Run 33 (library app, the first with coverage gates; 4 h 17 m; API passed, gate included; web compiled but `vite build` failed) added: a stylesheet a script imports as an object (`import styles from './Header.css'`, which Vite gives no default export) becomes a CSS module: the import names `Header.module.css` and the file is renamed, or copied when another file still imports it plainly (`BuildRepairs.cssModuleImports`; 18 files); the React scaffold's Vitest keeps CSS-module class names as written (`css.modules.classNameStrategy: 'non-scoped'`), since tests assert them; and the React notes say so. On a copy these took the web from a failed `vite build` to 223 of 256 tests passing (33 failures in test and page logic, for the repair rounds). Run 34 (event ticketing; 6 h 37 m; web 12 failing tests, API 7) added: vitest messages are tied to their test file from the summary list (`❯ path (n tests | m failed)`, `×`, `→`) as well as the detailed `FAIL path >` block (`BuildRepairs.vitestMessages`, now used by `ambiguousTextQueries` and `alertNames`; seven VenueDetailPage tests' "Found multiple elements" came only in the summary, and no fix saw them in five rounds); and a test Mockito fails with "Wanted 2 times: But was 1 time" verifies the count the code makes (`MockitoRepairs.invocationCounts`; the last rounds traded "wanted 1, was 2" for "wanted 2, was 1" by rewriting the test and the service in turn). Its Alert tests failed on hashed CSS-module class names, which run 33's scaffold change already covers. Run 35 (warehouse inventory; 6 h 59 m; web 57 failing tests, API 7 syntax errors) added: Java types pasted after a file's own, each from its `package` line, move to files of their own, or are dropped where the type has its file (`BuildRepairs.concatenatedJavaTypes`; a repair rewrote `ProductServiceImpl.java` with four DTO records after the class, and all five rounds were undone); vitest builds are scored by failed tests (`Tests  N failed`), not error lines, and the condensed output always keeps the test summaries (`BuildScore.of`, `BuildVerifier.condense`; vitest prints its summary on stdout, before the failures on stderr, so 57 failures and 10 both scored "11 error lines"); and repairs stop after `create-app.stall-rounds` (2) rounds in a row that didn't improve the build (`BuildScore.progressedFrom`; the web's last four rounds took over two hours and ended where they began). Run 36 (workout log; 4 h 29 m; web stopped at a stylesheet, API 2 failing tests) added: a build that fails before any test runs (bundling, a stylesheet, or no known cause) is its own stage, below one whose tests ran (`BuildScore.BUNDLE`; fixing `FormInput.module.css` let 104 failing tests run, which scored as worse than the bundler's 3 error lines, so the round was undone and the stall stop ended the repairs); a stylesheet rule's opening line written twice in a row, leaving the braces unclosed, loses the repeat (`BuildRepairs.doubledCssOpeners`); fully qualified Mockito matchers (`org.mockito.ArgumentMatchers.any(…)`) count as matchers, and `eq(…)` around a matcher is removed (`MockitoRepairs.argumentMatchers`; our own `eq(…)` fix had wrapped one); and a void method's `doThrow(…).when(mock).m(…)` gets the same request-object and `eq(…)` handling as `when(mock.m(…))`. On copies, run 36's API then passed with its coverage gate, and its web bundled with 104 of 322 tests failing, for the model repair rounds. For speed (run 36 took 4 h 29 m; ultra64's Ollama serves the coder one request at a time, about 29 tokens/s, so time is tokens): test prompts ask for at most `AppGenerator.MAX_TESTS_PER_FILE` (6) tests per file, each running a different branch (run 36's web had 357 tests, ~67k tokens, 104 failing); the React notes keep styles short, one `src/index.css` under 120 lines and a module under 40 lines only where needed (its 15 stylesheets were ~47k tokens, more than the code); an edit-repair answer that is really the whole file (no edit blocks, at least 60% of the file's lines) is used instead of being asked for again (`AppGenerator.wholeFileAnswer`; about an hour of run 36's API repairs); and no repair round starts after `create-app.repair-minutes` (60) from the app's first build. Run 37 (vet clinic; 3 h 15 m; API passed with its gate; web 36 → 14 failing tests over five tests-only rounds of one or two files each) added: a test file vitest names as failing (`FAIL  path >`, `❯ path (n tests | m failed)`) counts as an error file even without the word "error" (`AppGenerator.errorFiles`; on run 37's last output 7 failing test files instead of 1). Run 38 (run 36's fitness spec again; 1 h 51 m against 4 h 29 m; web stopped at 5 parse errors, API passed its tests at 70% coverage of an 80% gate) added: a TypeScript or Java build whose error lines are all parse errors counts as syntax-only however many there are, not only the three shown (`BuildScore.allSyntax`; a round fixed five TS1005/TS1128 errors on five lines and showed six type errors, and both such rounds were undone as worse); and the scaffold's JaCoCo report prints a `COVERAGE <path> missed N of M lines` line per class (top 8), which with Vitest's coverage table lets a coverage round extend the existing tests of the least-covered files once every file has a test (`CoverageGate.underCovered`; every class had a test, so the round found "no file to change"). Run 39 (meal planner; 3 h 23 m; web passed with its coverage gate after two tests-only rounds; API stopped on the 60-minute repair budget with 2 failing tests) added: a failing test that calls a service method checking `repo.existsById(id)` and never `findById` stubs and verifies that check (`Optional.of(…)` → `true`, `Optional.empty()` → `false`), and verifies `deleteById(id)` instead of `delete(x)` where the method deletes by id (`MockitoRepairs.existenceLookups`; two delete tests written for `findById` + `delete` failed through three rounds of ten files each); and `existenceStubs` also takes an app's own `…NotFound…Exception`, not only `ResponseStatusException: 404`. On a copy, run 39's API then passed with its gate. After run 40 (4 h 44 m, both apps failing; since coverage gates no run had both apps clean), create_app writes each entity's CRUD from templates (`create-app.crud-templates`, on): one planner call lists the description's entities as JSON (`AppGenerator.domainModel`, `DomainModel`: typed fields, enums, references, required/unique/positive/notPast; one retry naming the problem; on failure the coder writes everything as before), and git-agent writes the API's entity, enums, DTO, repository, service, controller, error handler, seeder and their tests (`CrudBackend`) and the web app's types, API client and modules, list/form/detail pages, routes, styles and their tests (`CrudWeb`). The coder writes only each entity's `<Entity>Rules.check(before, after)` (called before every save) and extra endpoints, and extra pages listed in `src/customRoutes.tsx`; those two templated files are rewritable (`AppGenerator.rewritable`), and a planned file that duplicates a templated one by name (or with `Impl`) is skipped (`AppGenerator.crudCovers`). The contract prompt gets the fixed CRUD endpoints (`CreateAppTool.contractDescription`). `CrudSampleTest` writes whole sample apps when `CRUD_SAMPLE_DIR` is set; built for real, the task-tracker, meal-planner and every-field-type samples all pass (API 60–79 tests at 97% lines, web 43–91 tests at 99%). Run 41 (task tracker, the first with templates; 1 h 39 m against run 40's 4 h 44 m on the same spec; web passed after one round fixing the coder's `customRoutes.tsx`; API 3 failing tests, all in the coder's progress endpoint, when the 60-minute budget ran out after two rounds) added: Gradle's failed tests (`FAILED path test(): …AssertionError`) count as error files unless the context failed to load (`AppGenerator.errorFiles`; they never say "error" as a word, so the round asked the planner instead of repairing the tests); a repair round leaves git-agent's own templated and scaffold sources alone unless the build names them in an error (`AppGenerator.templated`, `withoutTemplated`; the planner had rewritten the application class, the seeder, a service and two rules for three failing tests); and a `closeTo` jsonPath check reads the value as a `Double` (`value(closeTo(…), Double.class)`, `BuildRepairs.jsonPathNumbers`; a whole `BigDecimal` is JSON `0` or `1`, an Integer). On a copy these left run 41's API one test where the test and the code disagree. A build still failing is committed tagged `[does-not-compile]`, with the
  output in the report. npm runs with `--ignore-scripts`, since the packages are the model's
  choice; the build itself still runs generated code (Gradle scripts, Vite config), as every
  git-agent build check does: in the sandbox VM when `git-agent.sandbox.enabled` (see "Sandbox").
  Since git-agent#12 a repair adds an npm package only from `create-app.npm-allowlist`, at its
  pinned version (the `latest` and same-scope fallbacks of runs 12 and 13 are gone).

**Templates and repair counts (git-agent#20).** The fixed files `CrudWeb` and `CrudMobile` write
whole (the API client, format helpers, styles, the mobile form and list components, their tests)
are resources under `src/main/resources/templates/web/` and `templates/mobile/`, read by
`tools/Templates`, so they read and diff as TypeScript and CSS (moved byte for byte, checked
before the text blocks went). The model-free repairs run before each repair round
(`AppGenerator.modelFreeFixes`) are a named list; each that changes a file is counted in
`<records.dir>/repair-counts.json` (`status/RepairCounts`: `fired`, `last`, every repair listed
from 0). Runs 71-78 (eight apps, web, API and mobile) fired 8 of the 55; the other 44 were removed
with their helpers and tests, and so was all of `MockitoRepairs` but `unstubbedLookupLines` (a
repair-plan hint, not a repair). Kept: `ImportFixer`, `missingPackages` and `unknownPackages` (general,
driven by the classpath and the npm allowlist, not one failure) and the eight that fired:
`trailingProse`, `cssModuleImports`, `jsxInTs`, `misplacedNamedImports`, `jsonPathNumbers`,
`routeParamsInTests`, `ambiguousTextQueries`; since git-agent#28 also `missingStarters`, and since
run 86 `overloadedBodyStubs`; run 95 brought back `missingStylesheets`, which now points an import at the app's one stylesheet of that name before writing an empty one (the coder wrote `src/CoursesSeatsPage.module.css` for `src/pages/CoursesSeatsPage.tsx`; a repair round went on it). Run 95 also had a repair answer with its edit markers spaced out (`< < < < < < SEARCH`), so no block was read; `EditBlocks` now allows spaces between the marker characters. The run-by-run narrative above still names removed
repairs; any `BuildRepairs`/`MockitoRepairs` method it names that isn't in this list is gone. A
failure they used to fix now goes to the model's repair rounds.

**Optional dependencies (git-agent#28, 2026-11-29).** A missing Spring Boot starter isn't a
compile error: run 83's API compiled and every context test failed on "No qualifying bean of type
RestClient$Builder" (Boot 4 moved it to `spring-boot-starter-restclient`); the repair rounds rewrote
tests. So the backend scaffold's `build.gradle.kts` has a block between `// git-agent:optional start`
and `// git-agent:optional end` with starters that stay inert until code uses them (`restclient`,
`cache`, `aspectj`, `mail`) and `commons-lang3`; the stack notes say they're there. Not security,
data-redis/mongo, kafka, batch or quartz: they change behaviour (or connect) just by being present.
Once a backend's build passes (`AppGenerator.pruneOptional`, so create_app and enhance_app), the ones
its main Java sources don't name (`OptionalDependencies.used`: `RestClient`, `@Cacheable`, `@Aspect`,
`JavaMailSender`, `org.apache.commons.lang3.`) are tried out together, and when the build (tests
included: the scaffold's `ApplicationTests` loads the context) fails, one at a time; one is left out
only if the build still passes. The report's **Optional dependencies:** line says what was kept and
removed. The model-free repair `missingStarters` adds the starter a "No qualifying bean of type X"
needs (RestClient/RestTemplate builders, WebClient, mail, cache), for an app pruned earlier or a bean
outside the block. Checked: `CrudSampleTest`'s tasks API builds with the whole block (62 tests).

**Client paths (git-agent#29, 2026-11-29).** Run 83's web module called the core client with
`'/api/resumes/tailor'`; the client adds its base, so the request went to `/api/api/…` and 404'd,
and the tests (which mock the client) never saw it. Every coder answer for a workspace app now has
the leading `/api` of a path passed to the core client's `request` removed (`AppGenerator.toCore` →
`Workspace.undoubledApiPaths`), the core notes say paths are relative to the base, and the core
client (`templates/web/client.ts`) throws on a path that repeats its base, so a test with the real
client fails loudly.

**LLM calls and stalled test repairs (run 86, 2026-11-30).** Run 86's résumé API failed 2 of 38
tests when the repair budget ran out. Its tests stubbed `RestClient`'s `body(any())`, which binds
to another overload than the service's `body(map)`, so Mockito's strict stubs threw and the
service's catch-all reported a 502. Behind that, the service read the résumé's fields from the
chat-completions envelope instead of `choices[0].message.content`, which the test-only rounds
could never fix. Now:
- a backend whose description calls a chat completions API or an LLM (`LlmClient.wanted`) gets
  `<package>.llm.ChatCompletionsClient` and its `MockRestServiceServer` test from
  `templates/backend/llm/` (`Spec.llmClient`, set by create_app). The notes tell the coder to
  make it a `@Bean`, call it for every completion, parse the text it returns, and mock it, never
  `RestClient`, in tests. enhance_app doesn't add it;
- after a tests-only round that didn't improve the build, the next one also gets a repair line
  for each main source file a failed test's first app frame is in (`codeFrameLines`): fix the
  code if the tests are right about it;
- a test repair whose output has Mockito's "Strict stubbing argument mismatch" gets a hint
  (`stubbingHint`), and the model-free `overloadedBodyStubs` rewrites `.body(any())` to
  `.body(any(Object.class))` on that mismatch.

On a copy of run 86's API, the stub fix and unwrapping the content passed all 38 tests and the
coverage gate.

**Failing test cases (run 87, 2026-11-30).** Run 87's API passed with the LLM client, but both
frontends failed. The web app was 19 coverage points short: twice a coverage round's one new
test file had a few failing cases among passing ones, and the whole file was undone. The mobile
app's tests looked for text the components don't show ("Résumé exceeds…" against "Résumé text
exceeds ${MAX_RESUME}…"). Now (`tools/FailingCases`):
- a coverage round that made the build worse, and that dropping whole failing files didn't save,
  drops just the failing cases (Vitest `×`/`FAIL … >`, Jest `●`/`✕`, JUnit `Foo.bar()`) from its
  new test files and tries again; a file left with no test is left out;
- a repair's build output gets a hint for each "Unable to find an element with (the) text" (up
  to 5): the closest string, template or JSX text in the app's non-test JS/TS files
  (`missingTextHint`).

**Unfixed test cases (run 89, 2026-11-30).** Run 89's web app and API passed; the mobile app
failed on one Jest case that waited on a promise it never resolved (5 s timeout), and two
tests-only rounds couldn't fix it. Now, once the rounds stop with only test files failing,
`dropUnfixedCases` drops the failing cases (`FailingCases`) and keeps that only if the build then
passes, coverage gate included; the report says which ("after round N: dropped …").
`git-agent.create-app.drop-failing-tests` (default true) turns it off.
Run 90 (web passed through this, dropping 2 cases): the mobile suite failed to run, naming no
case, so a failing test file that can't be pruned is deleted, again kept only if the build passes.
That suite had mocked all of react-native to stub Share (run 87's broken Share mock too): the
mobile notes (`CrudMobile`) say never `jest.mock('react-native')`, spy on the one API, and a test
repair whose output has `TurboModuleRegistry.getEnforcing` or "mockResolvedValue is not a
function" gets `RN_MOCK_HINT` (`stubbingHint`).
Run 91 (meeting notes, a new spec): the web app's one failing case wasn't dropped, because the
output also named two passing test files in stderr `act(...)` warnings and the run-90 rule deleted
them, so coverage fell and the trial failed. A file is now deleted only when no failing case is
named at all; a file whose cases all pass is left alone. The API never declared the client a bean
(`NoSuchBeanDefinitionException` in every context test, four tests-only rounds): `LlmClient` now
also writes `<package>.llm.LlmClientConfig`, a `@Bean` from `@Value("${<prefix>.base-url:…}")`,
`.model`, `.timeout`, with the prefix and defaults read from the description ("property
meetings.llm.base-url (default …)", "a request timeout of 3 minutes"; else `app.llm`, localhost,
`default`, PT2M), and the notes tell the coder to declare no other.
Run 92 (habit tracker, web + mobile + API): web and mobile passed (mobile via the file drop). The
API's only error was `import java.time.temporal.IsoWeeks` (no such class); javac stops at an
unresolvable import, so both rounds that removed it showed the eight errors it had hidden and were
undone as "worse". `BuildScore.hidesRest` now counts a javac error whose next line is an `import`
like a parse error (`allSyntax`), so fixing it is progress (`worseThan`, `progressedFrom`). tsc
keeps checking past a missing module, so only `.java` errors qualify.

**Prompts (git-agent#20).** The model prompts that were Java string constants (18: the review
pipeline's coder and critics, generate_with_plan's sanity and acceptance checks, create_app's
planner/coder preambles, contract, data model, repair plan and test tasks, enhance_app's change
plan, fix_issue's, add_unit_tests' and document_file's coder prompts, the edit-block format) are
resources under `src/main/resources/prompts/<class>/<name>.txt`, read by `tools/Prompts` (moved
byte for byte: jshell wrote each constant's value). A value shared with code is `{{NAME}}` in the
file and filled in by `Prompts.text(path, Map)` (the critics' `TWO_PARTS`, `MAX_TESTS_PER_FILE`,
the icon list); `%s` stays for `formatted`. `PromptsTest` fails on a prompt file nothing reads.
Prompts built inside methods are still in Java.

**Test runs:** `runs/` holds the run kit (`queue_runs.sh`, `launch_run.sh`, `verify_run.sh`,
`mcp_call.py`) and the `spec-*.json` specs used for create_app runs against the deployed service;
outputs go to `~/ai-env/git-agent-runs`, never the repo (`runs/README.md`).

`enhance_app` (`name`, `description`): `name` is a repo under `new/` or the base name of a set (the
backend is changed first). It refuses a repo with uncommitted changes, updates the contract first
if the change needs it (planner answers `UNCHANGED` otherwise), plans per repo with every file's
declarations, rewrites the planned files from their current content, builds and repairs, and
commits `feat: <change> [git-agent]` on the current branch. The report gives `git reset --hard
<previous>` to undo. The app's description comes from create_app's first commit subject.

## A record of each run (git-agent#18)

Every tool run (MCP calls, queued issues, app requests, PR revisions: all go through
`ToolRunTracker.track`) gets a folder in `git-agent.records.dir` (`~/ai-env/git-agent/records`,
`<time>-<tool>-<id>`, kept `records.keep-days`, 14), written by `status/RunRecords`:
- `run.json`: tool, arguments, start and end, outcome, the report's headline, the proposal branch,
  totals (model calls, prompt and answer tokens, model milliseconds, builds) and, once its pull
  request is closed, `pull: {outcome: merged | closed}` (the PR scanner writes it when it deletes
  the fork branch: `ForgejoClient.closedPulls` says which);
- `calls.jsonl` and `NNN-<model>.prompt.txt` / `.answer.txt`: each model call
  (`RunRecordingListener` on every model bean; the critics' threads carry the run with
  `RunRecords.carry`), with Ollama's token counts, time and finish reason;
- `build-NNN.txt`: each `BuildVerifier.verify` output; `report.md`: the tool's report.

`/actuator/prometheus` (scraped by mini3's Prometheus since 2026-11-22) has
`gitagent_runs_total{tool,outcome}`, `gitagent_run_seconds{tool}`,
`gitagent_tokens_total{model,kind}` and `gitagent_pulls_total{tool,outcome}`, so a success rate
over time is `merged / (merged + closed)` per tool. Since Ai-router#1 phase E also
(`status/AgentMeters`): `gitagent_lane_waiting{lane}` and `gitagent_lane_wait_seconds{lane,tool}`;
`gitagent_issues_queued{queue}` (ai, app-issues, app-requests: what each saw at its last read);
`gitagent_pulls_open{state}` (the ai repos' PRs at the last scan: on-hold, needs-you, ci-failing,
checks-pending, open) and `gitagent_pulls_answers_total{repos,kind,outcome}` (revised, unchanged,
failed, declined, no-log); `gitagent_app_build_rounds{type,outcome}` and
`gitagent_app_build_duration_seconds{type,outcome}` per app built by create_app or enhance_app
(`AppGenerator.buildAndRepair`); `gitagent_model_calls_total{role,outcome}` and
`gitagent_model_duration_seconds{role}`, the role from each model bean's own
`RunRecordingListener.forRole` (planner, coder, repair, escalation, critic1, critic2). Writing never fails a run: an I/O error is
logged once and that run isn't recorded.

## Alerts into issues (cluster-build#13)

Grafana's webhook contact point `diagnose` (cluster-build `ops/monitoring/grafana/alerts.py`) posts
every alert to `POST /api/alerts` with `Authorization: Bearer <token>`, the token in
`git-agent.alerts.token-file` (`~/ai-env/git-agent/alerts-token`, written by alerts.py). Package
`alerts`; plan: cluster-build `docs/Alert_Diagnosis_Plan.md`.

- `AlertController` answers 202 at once (404 while `git-agent.alerts.enabled=false`, 503 without a
  token file, 401 for a wrong token, 400 for a body that isn't JSON; the body is read as a String
  and parsed with Jackson 2, since Spring MVC here is on Jackson 3). `Alert.of` reads the webhook's
  alerts; a repeated one (same series, start, status) is dropped.
- `AlertDiagnosis` works them on its own `alerts` thread, one at a time, each a run of tool
  `diagnose_alert` (status page, run records):
  - **Repo** (`AlertScope.repo`): the rule's own `repo` label, else
    `git-agent.alerts.repos.<service>`, else `default-repo` (cluster-build). The service is the
    first of the labels `service`, `node`, `application`, `job` (`router` read as `ai-router`).
  - **Its issue:** an open issue labelled `git-agent.alerts.label` (`bug`) whose text has
    `<!-- alert=<rule>/<scope> -->`.
  - **Resolved:** a comment on that issue ("Resolved at …, after N minutes"); nothing else.
  - **Firing:** the logs (`Telemetry.logs`, Loki: the service's warnings and errors from
    `log-window` (30 min) before the start, or all its lines when fewer than 50; at most
    `max-log-lines`; repeats folded, secrets masked, lines cut to 500 characters, the newest 30,000
    characters kept), a few series (`Telemetry.series`, Prometheus, the last hour every 5 minutes:
    probe, `up`, restarts, heap, `ollama_up`, the host's memory pressure and disk), then one call to
    `escalationChatModel` (gpt-oss, background) with `prompts/alert-diagnosis/diagnose.txt`. The
    data is fenced as data; the model has no tools. The answer (What happened, Likely cause,
    Evidence, What to check next, Confidence) becomes a new issue with the evidence folded under
    it, or a "Fired again" comment on the open one.
  - **Limits:** within `quiet-period` (12 h) after a diagnosis, the same alert only gets a short
    "Fired again" comment; past `max-per-hour` (6) model calls in an hour, a new alert is filed
    without a diagnosis. Nothing is fixed: the issue isn't labelled `git-agent`.
  - **One issue per host outage** (`HostGroup`, `group-window`, 10 min; 2026-12-01, after a
    reboot of defiant filed five issues and ten mails): a firing alert on a host whose group
    started within the window joins the first alert's issue instead of opening its own. It is
    listed under "Also firing on <host>" in the issue's body with its marker (a body edit sends no
    mail), with no diagnosis or model call. The group's resolves wait until every member has
    resolved, then make one comment listing each with its time. A member firing again outside the
    window is handled on its own. Groups are in memory: after a restart the next alert starts a new
    one. `group-window=PT0S` turns it off. Planned work is kept out altogether by a Grafana silence
    (cluster-build `ops/maintenance.py`).
- `gitagent_alerts_total{rule, outcome}` (diagnosed, commented, grouped, resolved, skipped, failed).
- Not built: a catch-up at startup for alerts that fired while git-agent was down.

## Sandbox (git-agent#12)

Every build git-agent runs is model-written code: a generated `build.gradle`, a test, a Vite
config, an npm package. Without the sandbox it runs as `sh -c` on defiant as the service's user,
with its environment, home folder (`~/.gradle/gradle.properties`, `~/.ssh`, the Forgejo token in
`~/ai-env/git-agent/forgejo-token`) and the whole LAN; only the timeout limits it. Three guards:

**1. Builds in a throwaway VM** (`sandbox/TartSandbox`, behind `BuildVerifier.run`, which every
build check and every create_app/enhance_app build goes through, the layer checks and the
classpath probe included). With `git-agent.sandbox.enabled=true` each build:

1. `tart clone git-agent-sandbox git-agent-<random>` (APFS clone, copy-on-write), `tart set` CPUs
   and memory;
2. `tart run … --no-graphics --net-softnet --dir=work:<root>` with only the build's folder shared
   (read-write) as `/mnt/shared/work`, plus each sibling build its settings file includes
   (`../build-logic`) read-only under its own name so `../build-logic` still resolves. `<root>` is
   the clone (or, for a create_app workspace app, the workspace root the build `cd`s up to); a
   home folder or anything above one is never shared;
3. waits for `tart exec <vm> true` (the guest agent), then `tart exec <vm> sudo -n -H -u build sh
   -c '<profile>; cd /mnt/shared/work/<dir>; export <env>; <command>'`. The host's `PATH` is not
   passed; the guest's profile sets the JDK, Node and the caches;
4. `tart stop` and `tart delete` in a `finally`, whatever happened.

Paths under `/mnt/shared/…` in the output are mapped back to the host's, so the repairs read the
same paths as before. The classpath probe for `ImportFixer` writes its init script into the app's
`build/git-agent-classpath/` and copies the jars there (the VM's Gradle cache is gone after the
run). It fails closed: a clone or boot that fails is a failed build; with the sandbox on but Tart
not runnable, every build fails ("Sandbox: Tart … can't be run"). With it off (the default until
you switch it on) builds run on the host as before and git-agent logs a warning once.

**What the VM has:** Ubuntu (arm64) from `ghcr.io/cirruslabs/ubuntu`, JDK 27 and 21 (Corretto,
`/opt/jdk-27`, `/opt/jdk-21`, registered as Gradle toolchains; Gradle runs on 27), Node 22
(`/opt/node`), git, and the user `build` with the host user's uid (virtiofs shows the shared folder
with the host owner, so only that uid can write it). Its `~/.gradle/gradle.properties` holds only
the toolchain paths. Each run starts from the image's caches (`--warm` fills them once) and its
downloads are thrown away with the clone.

**What is enforced:**
- *Secrets:* the VM has no host home folder, no SSH key, no Forgejo token, no
  `~/.gradle/gradle.properties`; it sees only the shared folders. A per-run clone has no
  credentials in it (git-agent pushes over SSH from the host, outside the VM).
- *Network:* Softnet blocks the private IPv4 ranges (10/8, 172.16/12, 192.168/16: the NAS and
  every cluster node) but always lets the VM reach its gateway, which is the host: the first
  `sandbox-check.sh` (2026-11-22) reached git-agent's `/actuator/health` there, and an explicit
  `--net-softnet-block` doesn't stop it (the gateway's subnet changes every boot). So the image
  also has a firewall (`provision.sh`, `git-agent-sandbox-firewall.service`, iptables owner
  match): every connection the `build` user opens to 10/8, 172.16/12, 192.168/16, 169.254/16,
  100.64/10, fc00::/7 or fe80::/10 is rejected, the gateway included; DNS goes through
  systemd-resolved, another user. `build` has no sudo (provision.sh checks). `allow-cidrs` opens
  its IPv4 ranges in both: Softnet's flag and, as root after boot, the guest firewall (a failure
  to open them fails the build). Everything else is let out: Maven Central, the Gradle plugin portal and npm work, but so does any other internet
  host. An exact registry allowlist is **not** enforced (Softnet filters by address range, not by
  name; a proxy would be the next step). `allow-cidrs` opens private ranges on purpose.
- *Process:* the build runs as an unprivileged guest user in a VM that is deleted afterwards;
  nothing it writes outside the shared folder survives. Inside the shared folder it can write
  anything, which is why the next guard checks what a revision commits.
- *The ai repos' builds* (since 2026-11-22): their `com.lantz:*` snapshots come from the Forgejo
  Maven registry on the NAS. `allow-cidrs=10.0.0.254/32:3000` opens only Forgejo's HTTP port on the
  NAS (the guest firewall takes the `:port`; Softnet the address), and
  `gradle-properties-dir=~/ai-env/git-agent/sandbox-gradle` holds a `gradle.properties` with a
  **read:package** token (`forgejoMavenUser`, `forgejoMavenToken`; the build can read it, so the
  token allows nothing else). Without the file the folder isn't shared and those builds fail to
  resolve. Sibling builds (`../build-logic`) are shared read-only, but Gradle must write in an
  included build and stops silently when it can't, so as root the guest copies each one to its
  own disk and bind-mounts the copy over the shared path (`readOnlyCopiesCommand`); the host's
  folder is never written. Checked: mcpsample built and passed its 39 tests in a VM (51 s).

**Setup (once, on defiant, as the user git-agent runs as):**
1. Install Tart. It moved from `cirruslabs/cli` to `openai/tools`, and Homebrew 7 needs a tap's
   formulas trusted first: `brew trust --formula openai/tools/softnet`, `brew trust --formula
   openai/tools/tart`, then `brew install openai/tools/tart` (Softnet comes with it; Tart 2.42.0
   installed 2026-11-22). Homebrew refuses to build while `/Library/Developer/CommandLineTools`
   is an old copy ("CLT: unknown" in `brew config`): replace it with the macOS 27 tools. Softnet needs root: let Tart run it
   with `sudo chown root "$(brew --prefix)/bin/softnet" && sudo chmod u+s
   "$(brew --prefix)/bin/softnet"` (Tart's docs; otherwise Tart asks `sudo softnet`). On the
   Cellar file, not the symlink, and again after every `brew upgrade softnet`.
2. `deploy/sandbox/build-base-image.sh [--warm <a generated app>]…` builds the VM
   `git-agent-sandbox` in `~/.tart` from `ghcr.io/cirruslabs/ubuntu:latest` with
   `deploy/sandbox/provision.sh` (runs inside the guest). Rebuild it when the toolchains change.
   `--warm` builds a project once inside so its Gradle and npm dependencies are in the image
   (2026-11-22: warmed with `CrudSampleTest`'s clinic-api on Boot 4.2.0 and run58's vet-clinic
   web app). It runs `sync` in the guest before stopping it; without that the warmed Gradle cache
   lost files and the first sandboxed build failed on a missing `descriptor.bin`.
3. `deploy/sandbox/sandbox-check.sh <dir> '<command>'` runs one build the way git-agent does and
   then checks the network and secrets from inside (expect Maven/Gradle/npm reached; the NAS,
   defiant and the VM's gateway blocked, ports 8080, 8082, 11434 and 22 on the gateway too; no
   host files). It prints clone, boot and build times. 2026-11-22: clone 0.1 s, boot 6 s, a
   generated Boot 4 API's `./gradlew build` 22 s.
4. `git-agent.sandbox.enabled=true` (on since 2026-11-22). At every start `SandboxSelfCheck`
   boots one VM from the running service (a launchd daemon) and runs `java -version` and
   `node --version` there; the result is `sandbox` in `/api/status` and a log line ("Sandbox
   self-check passed" or "FAILED"). A failed check means every build will fail (the sandbox fails
   closed): fix Tart or the image, or set it back to false.

**2. Protected paths** (`tools/ProtectedPaths`, `git-agent.protected-paths.*`). In an existing
repo the planners may not change `build.gradle(.kts)`, `settings.gradle(.kts)`, `gradlew(.bat)`,
`gradle/wrapper/**` or `.forgejo/workflows/**` (at any depth): they run code in the build and in
CI. A PR revision (`PullReviser`) whose planner lists one changes nothing and answers with the
reason, and the PR gets `needs-you`; after its build check a revision also refuses to commit a
protected file the build changed. `fix_issue` and `generate_with_plan` on a protected path throw,
so a queued issue goes back with `needs-you` and the reason. `allow-changes=true` turns the guard
off; `patterns` replaces the list. create_app and enhance_app work on git-agent's own new repos
and are exempt; Spock's Apply (`git_apply_files`) writes what you reviewed and is exempt too.

**3. npm packages from an allowlist** (`git-agent.create-app.npm-allowlist`, `name@version`,
comma-separated). The model-free repairs add a package tsc or Node can't find, the real name of a
misspelt one, or a version for one npm can't match only when it is on the list, at the pinned
version; any other is left out and the report says "did not add … not on
git-agent.create-app.npm-allowlist". Seeded with what the repairs added before: react-router (react-router-dom until git-agent#26),
axios, @tanstack/react-query, date-fns, react-icons, lucide-react, clsx, uuid,
@vitejs/plugin-react, the Testing Library packages, @types/node and @vitest/ui/coverage-v8, at
the scaffold's versions. A coder that writes `package.json` itself (a repair round may) is not
filtered; npm still runs with `--ignore-scripts`, and in the sandbox whatever it installs runs in
the VM.

## Pull-request flow (enhancement #4, phases B and C; on since 2026-11-20)

Plan: `cluster-build/ops/forgejo/PULL_REQUESTS.md`. On with `git-agent.pulls.enabled=true`, which
needs `git-agent.ssh-key=${user.home}/.ssh/id_git_agent` (git-agent pushes to its own fork as
itself); `false` goes back to proposal branches on origin. Spock's Apply (`git_apply_files`) also
pushes to the fork and opens a PR (`PullRequests.open`: label, reviewer) since phase D; its JSON adds
`pr` and `url` (or `prError`, the branch still pushed). Spock lists and closes git-agent's PRs with
`git_list_pulls` / `git_close_pull` and asks for revisions with `revise_pr`. When it's on:

- **A write-back tool call files an issue** (`IssueQueue.file`) in the ref's repo, labelled
  `git-agent`, with `### Tool`, `### Ref` and `### Description` sections, and answers with its link
  and how many jobs are ahead. `fix_issue`, `document_file`, `add_unit_tests` and
  `generate_with_plan` go this way; reviews, create_app, enhance_app and Spock's Apply don't.
- **The queue is the open issues labelled `git-agent`** in the repos of `git-agent.repos.*` (a
  repo's Forgejo name is its URL's last part). You can file one yourself and add the label when it's
  ready; a hand-written issue needs the Tool and Ref sections (its title and text describe the
  work). Every repo has an issue form for it, **git-agent job**
  (`.forgejo/issue_template/git-agent.yaml`, edited in `cluster-build/ops/forgejo/issue_template/`
  and copied to all 15; git-agent#7), which writes those sections and adds the label; a field left
  empty (`_No response_`) counts as empty. Every `poll-interval` (1 min) git-agent works the first: one it had claimed before a
  restart, else the oldest. The run is on the status page like a tool call.
- **Working one:** label `in-progress` and a comment, run the tool (`WriteBackRunner`), push the
  proposal branch to `git-agent/<repo>` (`GitWorkspace.pushProposalBranch`, `forkUrl`), open a PR
  into `ai/<repo>` against the ref's branch with the report and `Closes #N`, label the PR
  `git-agent`, request a review from `git-agent.pulls.reviewers` (`brian`), label the issue `pr-open`, and comment the PR's link. Merging the PR closes the issue.
- **Handed back** (`needs-you`, the `git-agent` label removed, and a comment saying why): an issue
  it can't read, a run that failed, or one with nothing to propose. Add the label again to retry.
- Nothing is kept on git-agent's disk; the labels are the state.
- **On hold** (`on-hold`, an org label since 2026-11-22; `IssueQueue.ON_HOLD`): an issue, app
  request, review issue or pull request with it is left alone until it's removed: not started,
  ticked findings not turned into jobs, no PR revision or CI repair, its labels untouched. A
  `/git-agent` comment made meanwhile is answered once the label is off.
- **Attempt limit (git-agent#17).** An issue (or app request) still labelled `in-progress` when the
  worker takes it was left by a restart or crash mid-run. `Attempts` counts git-agent's claim
  comments ("git-agent is working on this…", "git-agent is creating this app…") after its last other
  comment on it, the starts that never finished; at 3 (`Attempts.MAX`) it goes back with
  `needs-you` and a comment instead of being tried again. Comments it can't read count as none.
- **Commit messages.** `fix_issue` and `generate_with_plan` commit with `Fix: ` / `Implement: ` and
  the description's first line, cut to 72 characters (`ToolSupport.commitArgs`), then the tags; the
  whole description is the body when the subject doesn't already say all of it.
- **Two lanes (git-agent#17).** Every `poll-interval` the worker (`Worker`) syncs the review
  issues and gives git-agent's open PRs a turn on the scheduler's thread. Issues, app requests,
  app issues and the apps' pull requests (git-agent#11) run one at a time on their own `long-jobs` thread, started only when none is running, so a
  create_app of hours no longer holds up label sync, review issues or PR answers. A revision can
  now run beside a long job: both wait in the router's node gates at `background`, and each works
  in its own clone.
- **The scanner (phase C).** Each turn the worker gives git-agent's open PRs a turn
  (`PullScanner`): it deletes the fork branch of each PR closed or
  merged, sets each open PR's labels to match its state (`ci-failing` when its newest commit's check
  failed; `needs-you` when it's green, or stopped, and nothing is asked), and does the first task
  one needs (`PullTriage`): a comment starting `/git-agent` (from anyone, or `revise_pr`), then a
  "Request changes" review (its text and line comments), then a failed check on the newest
  commit. `PullReviser` clones the PR's branch from the fork, merges the base branch in (a conflict
  is left to you: the PR gets `needs-you` and a comment, git-agent#17), lets the planner pick files, has the coder rewrite them, runs the build check
  (one retry), and pushes one new commit (never a force push). A repair reads the check's output
  from `git-agent.pulls.ci-logs` (`~/ai-env/ci/logs/<repo>-<commit>.log`, written by
  cluster-build's `ops/ci/ci-check.sh`); without it, git-agent says so and changes nothing.
- **Review issues (git-agent#9).** With the flow on, `review_file` and `deep_code_review` also
  file their report as an issue in the reviewed repo, labelled `git-agent-review`
  (`git-agent.pulls.review-label`; `review-issues=false` turns it off), and the tool's answer starts
  with its link. The issue lists the critics' findings in the current files as a numbered checklist
  grouped by file (`ReviewReport.items` splits each critic's numbered or bulleted list; a finding
  both critics tie to the same line is marked "both critics"), with the full report folded under
  it (`ReviewIssue`). You tick findings or comment `/git-agent fix 1, 4` (ranges too); each worker
  turn (`ReviewIssues.sync`, before the queue, no model) files one `fix_issue` job per file for
  what's picked, answers each such comment once (`<!-- git-agent answered=comment:<id> -->`), and
  writes each item's job and state into its line (`queued`, `being worked on`, `pull request open:
  <link>`, `needs you`, `closed`; marker `<!-- finding=N file=PATH job=J -->`). Reviews stay
  read-only: findings become small PRs, not the coder's whole rewrite.
- **App requests (git-agent#8).** An issue labelled `git-agent` in `apps/app-requests` (its
  **New app** form: Type, Base name, Port, Description) asks for a new app. After the issue queue
  and before the pull requests, the worker (`AppRequests`) claims the oldest (`in-progress`), runs
  `create_app` (in the `apps` lane, on the status page), and for each repo it made creates
  `apps/<repo>` (private, default branch `git-agent.apps.branch`, `master`; git-agent's token needs
  `write:organization`) and pushes the app there as `master` (since git-agent#11, 2026-11-23; before,
  an empty `main` and a pull request from `create-app`). The request gets the repos' links and
  create_app's report (folded) and is closed; a failure goes back with `needs-you`. Generated apps
  live in the `apps` org (no GitHub mirrors). Direct `create_app` calls still only write `new/` (the
  run kit uses them). Settings: `git-agent.apps.*`.
- **App issues and the apps' pull requests (git-agent#11, `AppIssues`).** After app requests, on
  the same `long-jobs` thread:
  - An issue labelled `git-agent` in an app's repo (any repo of the `apps` org but the request
    repo) says what to change: its `### Description` section, else its title and text. git-agent
    clones every repo of the app from `master` into `work/apps/<run>/` (`x-api` goes with `x`,
    `x-app`, `x-web`, `x-mobile`; another repo `y` with `y-api`, and `x-app` with `x-api`:
    `AppIssues.siblings`), on the branch `git-agent/enhance/<repo>-<issue>`, and runs
    `enhance_app` on them as one app (`EnhanceAppTool.enhanceRepos`: the API first, the contract
    shared). Each repo that changed gets its branch pushed and a pull request into `master`
    (labelled, you as reviewer; the issue's own repo's says `Closes #N`); the issue gets the links
    and `pr-open`. No change, a failure, someone not allowed or a fourth start goes back with
    `needs-you` (claim comment: "git-agent is changing this app").
  - git-agent's open pull requests in the apps' repos are triaged as in the `ai` repos
    (`PullTriage`, no CI: no check repairs): a `/git-agent` comment or a Request changes review
    runs `enhance_app` on a clone of that PR's branch, in that repo only, and pushes the commit; the
    reply carries the answered marker and the report, folded. The branch of a closed one is
    deleted (`ForgejoClient.deleteBranch`). enhance_app waits in the `apps` lane, so a run kit's
    create_app holds these up.
  - enhance_app reads the app's description from the oldest scaffold commit, so apps published
    before 2026-11-23 (an empty "Start …" commit first) work too.
- **Markers instead of state.** Each reply carries a hidden `<!-- git-agent answered=ci:<sha> -->`,
  `…=review:<id>` or `…=comment:<id>`, and nothing is answered twice. The revision's commits carry
  the same key as a `git-agent-answered: <key>` line (the merge of the base too), and
  `PullReviser` first looks for it on the branch: a revision pushed before its reply failed to post
  is answered with that commit instead of being made again (git-agent#17). After `max-rounds` (5)
  answers on a PR git-agent comments once (`<!-- git-agent cap -->`) and stops until a new
  `/git-agent` comment starts the count again.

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
a standalone build (not the composite), so for the cluster repos the `com.lantz:*` snapshots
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
- **LangChain4j BOM `1.24.0`** — only `langchain4j-ollama` is used (no `langchain4j-mcp` — git-agent
  is an MCP *server* via `com.lantz:mcpserver`, not an MCP client). No `@AiService` interfaces.
  All LLM calls are direct `OllamaChatModel.chat(UserMessage.from(…)).aiMessage().text()`.
- **`com.lantz:mcpserver:2.1.1-SNAPSHOT`** — the MCP server library (built on the official MCP Java SDK);
  provides `McpController` (Streamable HTTP, JSON-RPC 2.0) and `McpToolProvider`, and brings
  `com.lantz:mcp-api` (`ToolDefinition`, `ToolParameter`) transitively. Inside cluster-build it is
  substituted from `~/git/ai/mcpserver` source. The component scan includes `com.lantz.mcp`
  (`@ComponentScan({"com.lantz.gitagent", "com.lantz.mcp"})`) for this library's beans.
  `mcp.server.session-recovery=true` serves a client's stale `Mcp-Session-Id` on a fresh session
  after a restart instead of answering 404.
- **Logback 1.6.6** (Boot 4.2.0's version) — force-pinned via `resolutionStrategy` to prevent
  transitive downgrades that cause `AbstractMethodError`.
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
tool's name. How to call and test every tool: [`docs/TESTING.md`](docs/TESTING.md).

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

Both projects use `com.lantz:mcpserver:2.1.1-SNAPSHOT`. If the mcpserver library changes, run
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

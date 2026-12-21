# create_app and enhance_app

Reference for git-agent, moved out of `CLAUDE.md` (Ai-router#46). A section named in quotes
that isn't in this file is found through the table "Reference by topic" in `CLAUDE.md`.

## create_app and enhance_app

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
3. **Tests from the code** (`RepairHints.testTask`). A test is written last, with the full text of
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

How it works, as rules. Each came from a run that failed without it; which run, and what
happened, is in `docs/HISTORY.md` (not loaded here: read it when changing one of these).

- **Contract.** A backend with a frontend gets one OpenAPI 3 contract (`openapi.yaml`, written by
  the planner, checked with SnakeYAML, one retry) in both repos and in every planner and coder
  prompt, so paths and schemas agree. With CRUD templates it gets the fixed CRUD endpoints
  (`CreateAppTool.contractDescription`).
- **CRUD from templates** (`create-app.crud-templates`, on). One planner call lists the
  description's entities as JSON (`AppGenerator.domainModel`, `DomainModel`; one retry; on failure
  the coder writes everything). git-agent writes the API's entity, enums, DTO, repository,
  service, controller, error handler, seeder and tests (`CrudBackend`) and the web app's types,
  client, pages, routes, styles and tests (`CrudWeb`). The coder writes only each entity's
  `<Entity>Rules.check(before, after)`, extra endpoints, and extra pages listed in
  `src/customRoutes.tsx` (`AppGenerator.rewritable`); a planned file that duplicates a templated
  one is skipped (`crudCovers`). `CrudSampleTest` writes whole sample apps when `CRUD_SAMPLE_DIR`
  is set.
- **Context.** Each coder prompt has the declarations of every other file (Java members and
  mapping annotations; TypeScript exports with their members, props and returned keys,
  `FileOutlines.scriptOutline`; a stylesheet's class names, `cssOutline`) and the full text of as
  many files as fit in 40,000 characters, those named in the task first.
- **Order.** Files are written in dependency order (`PlanText.generationOrder`: types → API
  clients and utilities → hooks → components → pages → `App` → entry point, tests last; Java by
  package, `jvmRank`: entities and DTOs → repositories, exceptions, config → services →
  controllers → seeders → the application class).
- **Paths per repo.** Planner prompts say paths are relative to the repo root; `PlanText.inRepo`
  drops a leading `<repoName>/` and leaves out paths under `frontend/`, `backend/`, `web/`,
  `client/`, `ui/`, `server/`, `api/` or `mobile/`.
- **Fixed package and build files** (backend). The package is `com.example.<name>`
  (`AppGenerator.javaPackage`; `enhance_app` uses the existing `*Application.java`'s). git-agent
  writes `build.gradle.kts` and `settings.gradle.kts` (`starterFiles`), the Gradle wrapper, the
  contract and `.gitignore` (`AppGenerator.PROVIDED`); the coder is told to use no other library.
- **One file per answer** (`AnswerText.singleFile`). It drops a leading `=== FILE:` line, cuts
  at a later marker, a second `package` line or a repeated import (a second copy of the file),
  drops stray tag lines, written-out tool calls (`LlmText.prose`), trailing prose and closers
  (`withoutTrailingProse`, `withoutTrailingClosers`), `void name;` lines, merge-conflict markers
  and redundant exports (`tidyExports`), and joins the code blocks of one answer
  (`LlmText.codeJoined`, import-only blocks first). An answer that is one line ending in ":"
  counts as empty and the file keeps its content; an empty answer is asked for once more. A
  coder-written `.json` must parse (`checkedJson`) or isn't written. A coder answer is capped at
  `ollama.coder-num-predict` tokens.
- **Build output.** `BuildVerifier.condense` keeps up to 60 failure lines from before the tail and
  always the test summaries; create_app builds run with `AppBuild.QUIET_TEST_OUTPUT`. A Gradle
  app's failed tests (file, test, message, root `Caused by:`, first app frame) are read from
  `build/test-results` and added (`BuildRepairs.withTestFailures`); Vitest messages are tied to
  their test file (`BuildRepairs.vitestMessages`).
- **Score** (`BuildScore`). setup/dependencies < app code doesn't compile < only tests don't <
  fails before any test runs (`BUNDLE`) < tests ran < passed; then fewer error lines, or for Vitest
  fewer failed tests. A round that makes the score worse is undone. Parse errors, and a javac
  error on an `import` line, count as hiding the rest (`syntaxOnly`, `allSyntax`, `hidesRest`), so
  fixing one and uncovering more is progress. A build whose tests ran is never scored as setup.
- **Repair rounds.** The planner reads the build output and lists files to fix, create or
  `DELETE`; the coder rewrites each. git-agent adds repair lines of its own: every project file
  the output names (`namedFileLines`), a missing class or method of the app (`missingClassLines`,
  `missingMethodLines`), a component given children it doesn't take (`childrenPropLines`), a
  function declared with the wrong return type (`returnTypeLines`). A round rewrites at most 10
  files, new and named ones first (`RepairHints.focus`), and leaves git-agent's own templated and
  scaffold sources alone unless an error names them (`withoutTemplated`). When only test files
  fail (`errorFiles`, `isTestFile`), the planner is skipped and each test is repaired with the
  code it refers to (`codeUnderTest`), changing the test, not the code. Repairs use
  `repairCoderChatModel` (thinking on, `ollama.coder-repair-num-predict`; not retried, falls back
  to the plain coder, `fixFile`); an edit answer that is really the whole file is used as it is
  (`wholeFileAnswer`).
- **When repairs stop.** After `repair-rounds` (5), after `create-app.stall-rounds` (2) rounds in
  a row without progress (`BuildScore.progressedFrom`), or `create-app.repair-minutes` (60) after
  the app's first build. The fixes without a model then run once more (`withoutModel`). A build
  still failing is committed tagged `[does-not-compile]`, with the output in the report.
- **Tests and coverage.** Test prompts ask for at most `AppGenerator.MAX_TESTS_PER_FILE` tests
  per file. The scaffold's JaCoCo report prints `COVERAGE <path> missed N of M lines` per class,
  which with Vitest's table lets a coverage round extend the tests of the least-covered files
  (`CoverageGate.underCovered`).
- **npm.** Runs with `--ignore-scripts`, since the packages are the model's choice; the build
  itself still runs generated code (Gradle scripts, Vite config), in the sandbox VM when
  `git-agent.sandbox.enabled` (see "Sandbox"). A repair adds an npm package only from
  `create-app.npm-allowlist`, at its pinned version.

**Templates and repair counts (git-agent#20).** The fixed files `CrudWeb` and `CrudMobile` write
whole (the API client, format helpers, styles, the mobile form and list components, their tests)
are resources under `src/main/resources/templates/web/` and `templates/mobile/`, read by
`tools/Templates`, so they read and diff as TypeScript and CSS (moved byte for byte, checked
before the text blocks went). The model-free repairs run before each repair round
(`AppBuild.modelFreeFixes`) are a named list; each that changes a file is counted in
`<records.dir>/repair-counts.json` (`status/RepairCounts`: `fired`, `last`, every repair listed
from 0). Runs 71-78 (eight apps, web, API and mobile) fired 8 of the 55; the other 44 were removed
with their helpers and tests, and so was all of `MockitoRepairs` but `unstubbedLookupLines` (a
repair-plan hint, not a repair). Kept: `ImportFixer`, `missingPackages` and `unknownPackages` (general,
driven by the classpath and the npm allowlist, not one failure) and the eight that fired:
`trailingProse`, `cssModuleImports`, `jsxInTs`, `misplacedNamedImports`, `jsonPathNumbers`,
`routeParamsInTests`, `ambiguousTextQueries`; since git-agent#28 also `missingStarters`, and since
run 86 `overloadedBodyStubs`; run 95 brought back `missingStylesheets`, which points an import at
the app's one stylesheet of that name before writing an empty one. `EditBlocks` allows spaces
between an edit marker's characters. `docs/HISTORY.md` names many removed repairs: a
`BuildRepairs`/`MockitoRepairs` method it names that isn't in this list is gone, and a
failure it used to fix now goes to the model's repair rounds.

**Optional dependencies (git-agent#28, 2026-11-29).** A missing Spring Boot starter isn't a
compile error: run 83's API compiled and every context test failed on "No qualifying bean of type
RestClient$Builder" (Boot 4 moved it to `spring-boot-starter-restclient`); the repair rounds rewrote
tests. So the backend scaffold's `build.gradle.kts` has a block between `// git-agent:optional start`
and `// git-agent:optional end` with starters that stay inert until code uses them (`restclient`,
`cache`, `aspectj`, `mail`) and `commons-lang3`; the stack notes say they're there. Not security,
data-redis/mongo, kafka, batch or quartz: they change behaviour (or connect) just by being present.
Once a backend's build passes (`AppBuild.pruneOptional`, so create_app and enhance_app), the ones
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

**After the model's repairs (runs 86 to 92; the story is in `docs/HISTORY.md`).**
- **LLM client.** A backend whose description calls a chat completions API or an LLM
  (`LlmClient.wanted`) gets `<package>.llm.ChatCompletionsClient`, its `MockRestServiceServer`
  test (`templates/backend/llm/`, `Spec.llmClient`) and `<package>.llm.LlmClientConfig`, a
  `@Bean` from `@Value("${<prefix>.base-url:…}")`, `.model`, `.timeout` (prefix and defaults read
  from the description; else `app.llm`, localhost, `default`, PT2M). The notes tell the coder to
  call it for every completion, declare no other, and mock it, never `RestClient`, in tests.
  enhance_app doesn't add it.
- **Stalled test repairs.** After a tests-only round that didn't improve the build, the next one
  also gets a repair line for each main source file a failed test's first app frame is in
  (`codeFrameLines`). A test repair gets hints: Mockito's "Strict stubbing argument mismatch"
  and a react-native mocked whole (`stubbingHint`, `RN_MOCK_HINT`), and for "Unable to find an
  element with the text" the closest text in the app (`missingTextHint`).
- **Failing cases** (`tools/FailingCases`). A coverage round that made the build worse, and that
  dropping whole failing files didn't save, drops just the failing cases from its new test files
  and tries again. Once the rounds stop with only test files failing, `dropUnfixedCases` drops
  the failing cases, or deletes a test file when no failing case is named at all, and keeps that
  only if the build then passes, coverage gate included; the report says which.
  `git-agent.create-app.drop-failing-tests` (default true) turns it off.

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

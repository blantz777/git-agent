# git-agent's tools, and how to test them

git-agent (`:8082`) exposes 12 MCP tools. Eight run models: they review, document, test, fix, or
generate code, or scaffold a new app and change it. Four are plain git operations for Spock: list, read, apply,
delete. This page describes each tool, how to call it, what it returns, and how to check it on the
live cluster.

For the Spock features built on the git tools (projects, Apply to branch, Discard), see
`~/git/ai/spock/docs/TESTING.md`.

## The tools at a glance

| Tool | Writes? | Models | Typical time | Result |
|---|---|---|---|---|
| `review_file` | no | coder + 2 critics | 1–3 min | Markdown review with a diff |
| `deep_code_review` | no | the same, per file (≤ 25) | 5–60 min | Combined Markdown review |
| `document_file` | proposal branch | coder | 1–10 min | Javadoc-only changes, report |
| `add_unit_tests` | proposal branch | coder (+ 1 repair) | 2–20 min | New test classes, build check |
| `fix_issue` | proposal branch | coder (+ 1 retry) | 1–5 min | One-file fix, build check |
| `generate_with_plan` | proposal branch | planner, coder, critics, acceptance | 5–30 min | New or replaced file, verdict |
| `create_app` | new local repo | planner + coder per file, build + repair | 30–120 min | Scaffold under `{workspace}/new/` |
| `enhance_app` | commit in a `create_app` repo | planner + coder per file, build + repair | 10–60 min | Changes, build result, undo command |
| `git_ls_tree` | no | none | < 1 s | JSON file list (or repo list) |
| `git_cat_file` | no | none | < 1 s | JSON file content and blob id |
| `git_for_each_ref` | no | none | seconds (fetches each repo) | JSON `git-agent/…` branches per repo |
| `git_apply_files` | proposal branch | none | seconds + build | JSON branch, commit, build result |
| `git_push_delete` | deletes a `git-agent/…` branch | none | seconds | JSON `{branch, deleted}` |

**Common rules:**

- **References.** Most tools take a `ref` of the form `repo:branch[:path]`, for example
  `spock:master:src/main/java/com/lantz/spock/ConfigController.java`. `repo` is a name from
  `git-agent.repos.*`; all 15 `~/git/ai` repos are registered. The branch is read from the git
  server (the Synology), not from your local checkout, so push anything you want git-agent to see.
- **Your branches are never modified.** Tools that write commit to a new branch,
  `git-agent/<tool>/<source-branch>/<run>` (for example
  `git-agent/fix-issue/master/20261111-140212-ab12`), and push it to `origin`. The report gives
  the branch name, with commands to merge or delete it.
- **Build check.** The tools that write run `./gradlew compileJava compileTestJava -PskipFrontend`
  in their working copy, with a shared clone of `build-logic` linked beside it. A failed build is
  still committed, tagged `[does-not-compile]`, and the report includes the end of the build
  output.
- **Cleanup.** Every night at 03:30 git-agent deletes `git-agent/…` branches already merged into
  the branch they came from. It never deletes unmerged ones; delete those yourself (see
  [Cleaning up](#cleaning-up)).

## How to call a tool

### Through Claude Code (recommended for the model tools)

Claude Code connects to the router's `/mcp` as the `private-cluster` server, and git-agent's tools
appear there.

- **Ask for it in plain words:** for example, "use review_file on
  spock:master:src/main/java/com/lantz/spock/ConfigController.java". Claude fills in the
  arguments and shows you the call before running it.
- **Slash command:** each tool is also a slash command, such as
  `/mcp__private-cluster__review_file`, which asks for the arguments.

### Through Claude Code on the cluster's models (`claude-local --cluster`)

`~/git/ai/cluster-build/ops/claude-local --cluster` runs Claude Code on brainiac with the same
`private-cluster` tools, a three-hour per-server timeout, and a note naming the folder's repo and
branch (see "Mode B" in `cluster-build/README.md`). Run these from `~/git/ai/spock`:

```bash
claude-local --cluster -p "Using git_cat_file, read src/main/resources/application.properties from this repo's branch on the git server and tell me the server port." --allowedTools mcp__private-cluster__git_cat_file
```

**Expected:** one `git_cat_file` call with the ref `spock:master:src/main/resources/application.properties`
and the answer `8083`, in under a minute.

```bash
claude-local --cluster -p "Run review_file on src/main/java/com/lantz/spock/ConfigController.java in this repo's branch on the git server. Then list the three most important points, and say for each whether it is about the current file or the proposed rewrite." --allowedTools mcp__private-cluster__review_file
```

**Expected:** one `review_file` call (1–3 minutes). The critics review the coder's proposed
rewrite, not the current file, so their points must be reported as about the proposed rewrite.

### Through `curl`/Python (exact and scriptable)

Save this as `mcp_call.py`. It opens an MCP session, calls one tool, and prints the text it
returns. Long tools need the long timeout.

```python
#!/usr/bin/env python3
"""Usage: mcp_call.py <tool> '<json arguments>' [endpoint]

endpoint: http://defiant.blantz.net:8080/mcp (router, default) or
          http://defiant.blantz.net:8082/mcp (git-agent directly)
"""
import json, sys, urllib.request

tool, args = sys.argv[1], json.loads(sys.argv[2])
url = sys.argv[3] if len(sys.argv) > 3 else "http://defiant.blantz.net:8080/mcp"
headers = {"Content-Type": "application/json", "Accept": "application/json, text/event-stream"}

def post(body, session=None, timeout=60):
    h = dict(headers, **({"Mcp-Session-Id": session} if session else {}))
    req = urllib.request.Request(url, json.dumps(body).encode(), h)
    with urllib.request.urlopen(req, timeout=timeout) as r:
        text = r.read().decode()
        sid = r.headers.get("Mcp-Session-Id")
        sse = (r.headers.get("Content-Type") or "").startswith("text/event-stream")
    if sse:  # tool calls answer as an event stream: the result is the last "data:" line
        text = [l[5:] for l in text.splitlines() if l.startswith("data:")][-1]
    return (json.loads(text) if text.strip() else None), sid

_, sid = post({"jsonrpc": "2.0", "id": 1, "method": "initialize", "params": {
    "protocolVersion": "2025-11-25", "capabilities": {},
    "clientInfo": {"name": "mcp_call", "version": "1"}}})
post({"jsonrpc": "2.0", "method": "notifications/initialized"}, sid)
out, _ = post({"jsonrpc": "2.0", "id": 2, "method": "tools/call",
               "params": {"name": tool, "arguments": args}}, sid, timeout=3600)
if "error" in out:
    sys.exit("MCP error: " + out["error"].get("message", ""))
result = out["result"]
for block in result.get("content", []):
    print(block.get("text", ""))
if result.get("isError"):
    sys.exit(1)
```

To list the tools a server offers, ask for `tools/list` the same way (or open git-agent's status
page; see [Watching runs](#watching-runs)).

### From a chat (Spock, OpenWebUI)

The router starts a tool when your message contains every word of its name: "review" and "file"
for `review_file`, "fix" and "issue" for `fix_issue`. It shows the arguments it found and asks you
to reply **yes** before running. A bare **no** cancels.

**What it fills in from your typed words** (attached files are ignored):

| Argument | Taken from |
|---|---|
| `ref` | The first `repo:branch[:path]` in your message |
| `description` | Your message without the ref |
| `baseName` | The name after "called", "named" or "baseName" |
| `type` | App types you mention: react, React Native or mobile, backend, API, server or Spring |

If a required argument isn't there, it asks for it instead of running.

**Example messages:**

- Review: `review the file spock:master:src/main/java/com/lantz/spock/ConfigController.java`
- Fix: `fix issue in spock:master:src/main/java/com/lantz/spock/ConfigController.java: config() should return keys in a stable order`
- Scaffold: `create an app called todo-demo: a to-do list backend API`

Claude Code and the script stay the most direct ways to call a tool: you give the exact arguments
and there's no confirmation step.

### Watching runs

git-agent's status page at `http://defiant.blantz.net:8082/` lists:

- runs in progress, with their arguments and elapsed time;
- recent runs, with the outcome and the branch pushed;
- the tools, the Ollama models and the effective settings.

The page updates every 5 seconds, and a restart clears the run history. The read tools aren't
listed, because Spock's file picker calls them constantly. The log is
`~/git/ai/git-agent/logs/git-agent.log`.

## The model tools

The samples use Spock's repo (`spock:master`). It's small, so the runs are quick. Replace it with
any repo and branch you like.

### review_file: review one file (read-only)

**What it does:** the coder rewrites the file as it thinks best, then both critics review that
diff (correctness and bugs; design and security). Nothing is committed.

**Arguments:**

| Argument | Required | Meaning |
|---|---|---|
| `ref` | yes | `repo:branch:path` of one file |

```bash
python3 mcp_call.py review_file '{"ref":"spock:master:src/main/java/com/lantz/spock/ConfigController.java"}'
```

**Expected:** a Markdown report with the coder's diff, then a section from each critic. If the
coder changes nothing, the critics are skipped and the report says so.

**Check the errors:**

- an unknown file: `…:nope.java` gives "File not found in branch";
- a bad branch gives "Unknown branch 'x' in repo spock (after fetching origin)";
- a directory instead of a file is refused (use `deep_code_review` for directories).

### deep_code_review: review a package or a whole repo (read-only)

**What it does:** runs `review_file`'s pipeline on every `.java` file under the path. `src/test/`
is excluded, and at most 25 files are reviewed per call; the rest are listed so you can call it
again with a narrower path. A file that fails is reported and the run continues.

**Arguments:**

| Argument | Required | Meaning |
|---|---|---|
| `ref` | yes | `repo:branch[:path]`: a file, a directory, or the whole repo |

```bash
python3 mcp_call.py deep_code_review '{"ref":"spock:master:src/main/java/com/lantz/spock/repo"}'
```

**Expected:** one combined report with a section per file (`RepoController.java`,
`RouterMcpClient.java`). Try the whole repo (`spock:master`) to see the 25-file limit at work.

### document_file: add Javadoc (proposal branch)

**What it does:** the coder adds or updates Javadoc for public classes, methods and fields. A file
whose code changed in any other way is rejected (left untouched) and listed in the report. Only
comment changes are committed.

**Arguments:**

| Argument | Required | Meaning |
|---|---|---|
| `ref` | yes | `repo:branch[:path]`: a `.java` file or a directory (`src/test/` excluded) |

```bash
python3 mcp_call.py document_file '{"ref":"spock:master:src/main/java/com/lantz/spock/conversations/Project.java"}'
```

**Expected:** a report naming the branch `git-agent/document-file/master/<run>`, plus a diff of
comment-only changes.

**Verify on the branch:**

```bash
cd ~/git/ai/spock && git fetch origin && git diff master origin/<branch-from-the-report>
```

The diff should contain only lines inside `/** … */` comments.

### add_unit_tests: generate JUnit 5 tests (proposal branch)

**What it does:** writes a JUnit 5 + Mockito test class for each source file that doesn't have one,
then compiles. Test files named in compiler errors are regenerated once with those errors. Files
that already have a test are skipped.

**Arguments:**

| Argument | Required | Meaning |
|---|---|---|
| `ref` | yes | `repo:branch[:path]`: a `.java` file, a directory, or the whole repo |

```bash
python3 mcp_call.py add_unit_tests '{"ref":"spock:master:src/main/java/com/lantz/spock/conversations"}'
```

**Expected:** `ConversationMessage`, `Project` and `AttachedFile` have no tests yet, so three new
classes under `src/test/java/com/lantz/spock/conversations/`. The other classes in the package are
skipped because they have tests. The report shows the branch `git-agent/add-unit-tests/master/<run>`
and a **Build check:** line.

**Run the new tests:**

```bash
cd ~/git/ai/spock && git fetch origin && git switch -c try-tests origin/<branch-from-the-report>
```

```bash
cd ~/git/ai/cluster-build && ./gradlew :spock:test
```

```bash
cd ~/git/ai/spock && git switch master && git branch -D try-tests
```

### fix_issue: fix a described problem in one file (proposal branch)

**What it does:** the coder applies the smallest fix for your description, then compiles. On a
build failure it retries once with the compiler output.

**Arguments:**

| Argument | Required | Meaning |
|---|---|---|
| `ref` | yes | `repo:branch:path` of one file |
| `description` | yes | The problem, in plain English |

```bash
python3 mcp_call.py fix_issue '{"ref":"spock:master:src/main/java/com/lantz/spock/ConfigController.java","description":"config() should return the keys in a stable order; use a LinkedHashMap"}'
```

**Expected:** branch `git-agent/fix-issue/master/<run>`, the commit, a **Build check: passed**
line, and the diff.

**Check:** a description of something already true ("make the class public") should answer "No
changes — …", and nothing is pushed.

### generate_with_plan: plan, write, build, review, accept (proposal branch)

**What it does:** runs a pipeline with up to 3 attempts:

1. the planner writes a numbered plan;
2. a sanity check compares the plan with your request and revises it once if needed;
3. the coder writes the file, which is compiled; build errors go back to the coder;
4. both critics review the diff;
5. an acceptance step sorts their findings into blockers and suggestions, then answers **ACCEPT**
   or **REWORK**. REWORK feedback goes back to the coder.

The result is committed whatever the verdict, tagged `[max-retries]` if it never reached ACCEPT.

**Arguments:**

| Argument | Required | Meaning |
|---|---|---|
| `ref` | yes | `repo:branch:path` of the file to create or replace |
| `description` | yes | What to implement |

```bash
python3 mcp_call.py generate_with_plan '{"ref":"spock:master:src/main/java/com/lantz/spock/VersionController.java","description":"A Spring @RestController with GET /api/version returning {\"version\": \"1.0.0\"} as JSON, in package com.lantz.spock, with Javadoc"}'
```

**Expected:** a report with the plan, each attempt's build result and critics' findings, the final
verdict, and the branch `git-agent/generate-with-plan/master/<run>`. Expect 5–30 minutes; watch it
on the status page.

### create_app: scaffold a new application (local repo)

**What it does:** plans a file tree from your description, generates each file, builds the app and
repairs build errors, then commits the result as a new git repo under
`~/ai-env/git-agent-workspace/new/<name>/`. Nothing is pushed: the report tells you how to create
the remote and push, and how to run the app.

**Types:**

- `react` (Vite + React + TypeScript), built with `npm install`, `tsc --noEmit` and `vite build`;
- `react-native` or `mobile` (Expo), built with `npm install` and `tsc --noEmit`;
- `backend` or `api` (Spring Boot 3.5, Java 21, Gradle), built with `./gradlew build` (tests too).

Combine them with `+`. Each part then gets its own repo, suffixed `-web`, `-mobile` or `-api`. A
backend with a frontend shares one OpenAPI contract, `openapi.yaml`, in both repos.

**Arguments:**

| Argument | Required | Meaning |
|---|---|---|
| `description` | yes | What the app should do |
| `type` | yes | `react`, `react-native`/`mobile`, `backend`/`api`, or combinations like `react+backend` |
| `baseName` | no | Repo name, e.g. `todo-demo` (suffixed for combinations). Left out, the planner picks one |
| `port` | no | The backend's port and the frontend's proxy target; default 8180 |

```bash
python3 mcp_call.py create_app '{"description":"A to-do list: add, complete and delete items, kept in memory","baseName":"todo-demo","type":"backend","port":8191}'
```

**Expected:** the path `~/ai-env/git-agent-workspace/new/todo-demo/` (a git repo with one commit),
the file count, `**Build check:** passed` (possibly "after N repair rounds" with the files they
touched), how to run it, and push instructions. A build that still fails is committed with
`[does-not-compile]` in the message and the end of the build output in the report. An existing
directory with a name you gave is never reused; the call fails instead.

**Checks:**

```bash
cd ~/ai-env/git-agent-workspace/new/todo-demo && git log --oneline && ls gradlew gradle/wrapper && grep server.port src/main/resources/application.properties && ./gradlew build
```

- one commit, with no `[does-not-compile]`;
- `gradlew` and the wrapper jar present (git-agent adds them);
- `server.port=8191`;
- `./gradlew build` passes here too.

For `react+backend`, also check that `openapi.yaml` is the same in both repos, that the web app's
`vite.config.ts` proxies `/api` to the backend's port, and that the paths the web app calls appear
in the contract.

**Cleanup:**

```bash
rm -rf ~/ai-env/git-agent-workspace/new/todo-demo
```

### enhance_app: change an app create_app made (commit in its repo)

**What it does:** for a repo under `new/` (or every `-api`/`-web`/`-mobile` repo of a base name),
updates the shared contract if the change needs it, plans which files to change, create or delete,
rewrites them, builds and repairs, and commits on the repo's current branch.

**Arguments:**

| Argument | Required | Meaning |
|---|---|---|
| `name` | yes | A repo `create_app` reported (`todo-demo`), or the base name of a set |
| `description` | yes | The change |

```bash
python3 mcp_call.py enhance_app '{"name":"todo-demo","description":"Add a due date to each item, and an endpoint listing the items due today"}'
```

**Expected:** per repo, the plan, the files written, the build result, the new commit, and `git
reset --hard <previous>` to undo it.

**Checks:**

- `git -C ~/ai-env/git-agent-workspace/new/todo-demo log --oneline` shows `feat: Add a due date…
  [git-agent]` on top;
- **Uncommitted changes refused:** edit any file in the repo and call again: "has uncommitted
  changes — commit or discard them first";
- **Unknown name:** `{"name":"nope", …}` lists the apps under `new/`.

## The git tools (Spock's)

These four use no model, so they answer JSON in seconds. They're named after git commands so that
no chat message triggers them by accident. The Spock endpoints `/api/repos`, `/api/repo/files`,
`/api/repo/file`, `/api/repo/apply` and `/api/repo/discard` call them; you can also call them
directly.

### git_ls_tree: list a branch's files, or the repos

**Arguments:**

| Argument | Required | Meaning |
|---|---|---|
| `ref` | no | `repo:branch[:directory]`; leave it out to list the repos |

```bash
python3 mcp_call.py git_ls_tree '{}'
```

```bash
python3 mcp_call.py git_ls_tree '{"ref":"spock:master:src/main"}'
```

**Expected:** `{"repos":[…15 names…]}`, then
`{"repo":"spock","branch":"master","path":"src/main","truncated":false,"files":[…]}`. A listing
stops at 5,000 paths, with `"truncated":true`.

### git_cat_file: read one file

**Arguments:**

| Argument | Required | Meaning |
|---|---|---|
| `ref` | yes | `repo:branch:path` |

```bash
python3 mcp_call.py git_cat_file '{"ref":"spock:master:README.md"}'
```

**Expected:** `{"repo":"spock","branch":"master","path":"README.md","blob":"4f55…","content":"…"}`.

**Errors**, each as `{"error":…}`:

- a missing file: "No file … on spock:master";
- a directory: "… is a directory, not a file";
- a file over 1 MB: "too large";
- a binary file: "is a binary file";
- `..` or a leading `/` or `-`: "Invalid path".

### git_for_each_ref: list git-agent's branches

**Arguments:**

| Argument | Required | Meaning |
|---|---|---|
| `repo` | no | One repo; leave it out for every repo git-agent knows |

```bash
python3 mcp_call.py git_for_each_ref '{"repo":"spock"}'
```

**Expected:** `{"repos":[{"repo":"spock","branches":[{"branch":"git-agent/apply/master/<run>",
"source":"master","sourceExists":true,"merged":false,"ahead":1,"commit":"…","date":"2026-…",
"subject":"…"}]}]}`, oldest first, or `"branches":[]`.

**Checks:**

- **Every repo:** `'{}'` lists all of them; one that can't be read (server down) has
  `{"repo":…,"error":"Read failed: …"}` and the rest still answer.
- **Unknown repo:** `{"repo":"nope"}` gives `{"repos":[{"repo":"nope","error":"Unknown repo: nope. …"}]}`.
- **Merged:** after merging a branch into its source, it shows `"merged":true,"ahead":0` until the
  03:30 prune deletes it.

### git_apply_files: commit reviewed whole files (proposal branch)

**Arguments:**

| Argument | Required | Meaning |
|---|---|---|
| `ref` | yes | `repo:branch` to start from |
| `files` | yes | JSON array **as a string**: `[{"path", "content", "base"}]`. `base` is the blob id the change was made against; leave it out only for a new file |
| `message` | no | Commit message |

The base check makes the safe path read, then apply. This script does both, then discards the
branch:

```bash
python3 - <<'EOF'
import json, subprocess
def call(tool, args):
    out = subprocess.run(["python3", "mcp_call.py", tool, json.dumps(args)],
                         capture_output=True, text=True)
    return json.loads(out.stdout)
f = call("git_cat_file", {"ref": "spock:master:README.md"})
files = json.dumps([{"path": "README.md", "content": f["content"] + "\n<!-- test -->\n",
                     "base": f["blob"]}])
r = call("git_apply_files", {"ref": "spock:master", "files": files, "message": "apply test"})
print(r)
print(call("git_push_delete", {"ref": "spock:" + r["branch"]}))
EOF
```

**Expected:** `{"branch":"git-agent/apply/master/<run>","commit":"…","build":"passed","files":["README.md"]}`,
then `{"branch":…,"deleted":true}`.

**Checks:**

- **Stale base:** `"base":"0000…"` returns `{"error":"Changed on master since you read it: …","conflicts":["README.md"]}`,
  and nothing is pushed.
- **No change:** the same content returns `{"error":"No changes: …"}`.
- **Bad paths:** `../x`, `.git/config`, a path given twice, or more than 50 files is refused.

### git_push_delete: delete one of git-agent's branches

**Arguments:**

| Argument | Required | Meaning |
|---|---|---|
| `ref` | yes | `repo:git-agent/…` |

```bash
python3 mcp_call.py git_push_delete '{"ref":"spock:git-agent/apply/master/<run>"}'
```

**Expected:** `{"branch":…,"deleted":true}`, or `"deleted":false` if the branch is already gone.
Any branch not starting with `git-agent/` is refused: `{"ref":"spock:master"}` returns "Only
git-agent's own branches (git-agent/…) can be deleted: master".

## Cleaning up

List what the tests left on the server (or open **git-agent branches** in Spock's sidebar, or
call `git_for_each_ref`):

```bash
git -C ~/git/ai/spock ls-remote origin 'refs/heads/git-agent/*'
```

Delete a branch with `git_push_delete` (above) or from the shell:

```bash
cd ~/git/ai/spock && git push --no-verify origin --delete <branch>
```

Remove `create_app` output from `~/ai-env/git-agent-workspace/new/`. Branches you merged into
their source branch disappear on their own at 03:30.

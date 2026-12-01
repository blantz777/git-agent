# create_app run kit

Scripts and specs for test runs of git-agent's `create_app` against the deployed service
(`http://localhost:8082/mcp`). Outputs go to `$RUNS_DIR`, default `~/ai-env/git-agent-runs`
(reports, apps), never into this repo; `~/ai-env/git-agent-runs` links to these files.

| File | What it does |
|---|---|
| `queue_runs.sh <first run> <spec…>` | Clears `~/ai-env/git-agent-workspace/new/`, submits every spec at once (git-agent's run queue orders them), writes `reports/runN.{spec,report,done}`, then copies the apps to `apps/queue<first>/` |
| `launch_run.sh <run> <spec>` | One run, same reports |
| `verify_run.sh <run>` | Copies `new/*` to `run<N>-apps/` and rebuilds each app on its own, printing tests and coverage |
| `mcp_call.py <url> <tool> <args json>` | Calls one MCP tool and prints its text (10-hour timeout) |
| `spec-*.json` | `create_app` arguments: description, type, base name. Since run 98 every spec builds the API, the web app and the iPhone app (`react+react-native+backend`), except `spec-vet.json`, the web-only twin of `spec-vet-mobile.json` |

A spec named without a path is taken from this folder. Both run scripts delete every app under
`new/` first: save anything there you want to keep.

```bash
runs/queue_runs.sh 67 spec-vet.json spec-tasks.json
```

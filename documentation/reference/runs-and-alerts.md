# Run records, metrics and alert diagnosis

Reference for git-agent, moved out of `CLAUDE.md` (Ai-router#46). A section named in quotes
that isn't in this file is found through the table "Reference by topic" in `CLAUDE.md`.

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

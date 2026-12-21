# Pull-request flow

Reference for git-agent, moved out of `CLAUDE.md` (Ai-router#46). A section named in quotes
that isn't in this file is found through the table "Reference by topic" in `CLAUDE.md`.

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

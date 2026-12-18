#!/bin/bash
# SPDX-License-Identifier: GPL-3.0-or-later
# Copyright (C) 2026 Brian Lantz

# Usage: queue_runs.sh <first run number> <spec...>
# Submits every spec at once (git-agent's run queue orders them), then saves the apps.
# Outputs go to $RUNS_DIR (default ~/ai-env/git-agent-runs): reports/runN.*, apps/queueN/.
set -u
KIT=$(cd "$(dirname "$0")" && pwd)
cd "${RUNS_DIR:-$HOME/ai-env/git-agent-runs}" || exit 1; mkdir -p reports
N=$1; shift
FIRST=$N
rm -rf "${HOME:?}"/ai-env/git-agent-workspace/new/*
for spec in "$@"; do
  [ -f "$spec" ] || spec="$KIT/$spec"
  ( S=$(date +%s)
    echo "$spec" > reports/run$N.spec
    python3 "$KIT/mcp_call.py" http://localhost:8082/mcp create_app "$(cat "$spec")" > reports/run$N.report 2>&1
    echo "rc=$? took=$(( $(date +%s) - S ))s spec=$spec" > reports/run$N.done ) &
  N=$((N+1))
  sleep 2
done
wait
mkdir -p "apps/queue$FIRST" && cp -R "$HOME"/ai-env/git-agent-workspace/new/. "apps/queue$FIRST/"
for f in reports/run*.done; do echo "$f $(cat "$f")"; done | tail -5

#!/bin/bash
# SPDX-License-Identifier: GPL-3.0-or-later
# Copyright (C) 2026 Brian Lantz

# Usage: launch_run.sh <run number> <spec>  (clears new/*, runs create_app, writes runN.report and runN.done)
# Outputs go to $RUNS_DIR (default ~/ai-env/git-agent-runs)/reports.
set -u
KIT=$(cd "$(dirname "$0")" && pwd)
cd "${RUNS_DIR:-$HOME/ai-env/git-agent-runs}" || exit 1; mkdir -p reports
N=$1; ARGS=$2
[ -f "$ARGS" ] || ARGS="$KIT/$ARGS"
rm -rf "${HOME:?}"/ai-env/git-agent-workspace/new/*
S=$(date +%s)
echo "$ARGS" > reports/run$N.spec
python3 "$KIT/mcp_call.py" http://localhost:8082/mcp create_app "$(cat "$ARGS")" > reports/run$N.report 2>&1
echo "rc=$? took=$(( $(date +%s) - S ))s spec=$ARGS" > reports/run$N.done

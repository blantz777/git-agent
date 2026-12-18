#!/bin/bash
# SPDX-License-Identifier: GPL-3.0-or-later
# Copyright (C) 2026 Brian Lantz

# Checks and builds git-agent, then cluster-build/ops/activate.sh puts the jar in ~/ai-env/git-agent
# (keeping the previous releases), restarts it through launchd and smoke-tests it; a failed smoke test
# rolls back. SKIP_CHECKS=1 skips the checks. --rollback / --list: see below. Any failed step stops it.
set -euo pipefail

# --rollback: the previous release, restarted and smoke-tested; --list: the releases kept.
case "${1:-}" in --rollback | --list) exec "$(dirname "$0")/../cluster-build/ops/activate.sh" git-agent "$1" ;; esac
GIT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$GIT/cluster-build"
[[ "${SKIP_CHECKS:-0}" == 1 ]] || ./check-all.sh git-agent
./gradlew :git-agent:clean :git-agent:bootJar
"$GIT/cluster-build/ops/activate.sh" git-agent "$GIT"/git-agent/build/libs/git-agent-*.jar

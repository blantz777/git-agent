#!/bin/bash
# Checks and builds git-agent (run.sh runs build/libs in this checkout), then restarts it through
# launchd. SKIP_CHECKS=1 skips the checks. Any failed step stops the script.
set -euo pipefail
GIT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$GIT/cluster-build"
[[ "${SKIP_CHECKS:-0}" == 1 ]] || ./check-all.sh git-agent
./gradlew :git-agent:clean :git-agent:bootJar
"$GIT/git-agent/restart.sh"

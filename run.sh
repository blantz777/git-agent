#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-or-later
# Copyright (C) 2026 Brian Lantz

set -euo pipefail

DEBUG_PORT=5005
DEBUG_SUSPEND=y
EXTRA_ARGS=()
DEBUG=false

while [[ $# -gt 0 ]]; do
  case "$1" in
    -d)
      DEBUG=true
      if [[ ${2-} =~ ^[0-9]+$ ]]; then DEBUG_PORT="$2"; shift; fi
      ;;
    *) EXTRA_ARGS+=("$1") ;;
  esac
  shift
done

JVM_ARGS=()
if $DEBUG; then
  JVM_ARGS+=("-agentlib:jdwp=transport=dt_socket,server=y,suspend=${DEBUG_SUSPEND},address=*:${DEBUG_PORT}")
  echo "Remote debug on port ${DEBUG_PORT} (suspend=${DEBUG_SUSPEND})"
fi

# ${a[@]+"${a[@]}"}: macOS /bin/bash 3.2 (what launchd runs) treats an empty array as unbound
# under set -u, so a plain "${a[@]}" aborts the script when neither -d nor extra args are given.
# deploy.sh puts the jar in ~/ai-env/git-agent (cluster-build/ops/activate.sh keeps the previous ones),
# so a build in this checkout never replaces the jar the service is running.
# Under launchd (stdout is not a terminal) each start begins a fresh log, so it holds only this
# run; the one before is kept as git-agent.previous.log. Redirecting here (rather than truncating the
# file launchd opened) works whatever mode launchd opened it in.
if [[ ! -t 1 ]]; then
  LOG_DIR="$(cd "$(dirname "$0")" && pwd)/logs"
  mkdir -p "$LOG_DIR"
  if [[ -f "$LOG_DIR/git-agent.log" ]]; then
    # Each run's log is also kept as git-agent-<time>.log for 30 days (cluster-build#20).
    cp -p "$LOG_DIR/git-agent.log" \
      "$LOG_DIR/git-agent-$(date -r "$LOG_DIR/git-agent.log" +%Y%m%d-%H%M%S).log" || true
    find "$LOG_DIR" -name 'git-agent-*.log' -mtime +30 -delete 2>/dev/null || true
    mv -f "$LOG_DIR/git-agent.log" "$LOG_DIR/git-agent.previous.log"
  fi
  exec >"$LOG_DIR/git-agent.log" 2>&1
fi

JAR=$(ls -1 "$HOME"/ai-env/git-agent/git-agent-*.jar "$(dirname "$0")"/build/libs/git-agent-*.jar 2>/dev/null | head -1 || true)
[[ -n "$JAR" ]] || { echo "No git-agent jar in ~/ai-env/git-agent or build/libs" >&2; exit 1; }
exec java ${JVM_ARGS[@]+"${JVM_ARGS[@]}"} \
  -jar "$JAR" \
  ${EXTRA_ARGS[@]+"${EXTRA_ARGS[@]}"}

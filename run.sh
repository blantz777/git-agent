#!/usr/bin/env bash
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
exec java ${JVM_ARGS[@]+"${JVM_ARGS[@]}"} \
  -jar "$(dirname "$0")"/build/libs/git-agent-*.jar \
  ${EXTRA_ARGS[@]+"${EXTRA_ARGS[@]}"}

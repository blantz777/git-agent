#!/bin/bash
# SPDX-License-Identifier: GPL-3.0-or-later
# Copyright (C) 2026 Brian Lantz

# Builds git-agent's build-sandbox base VM (git-agent#12) from a Cirrus Labs Ubuntu image:
# JDK 27 + 21, Node 22, git, the "build" user (provision.sh), optionally warm Gradle/npm caches.
# Each build git-agent runs clones this VM, so it is built once and rebuilt when the toolchains
# change. Runs on the host (defiant) as the user git-agent runs as; the image lives in ~/.tart.
#
#   deploy/sandbox/build-base-image.sh [--name git-agent-sandbox] [--from IMAGE] \
#       [--warm DIR]...      # a project to build once inside, so its dependencies are cached
#
# Provisioning uses Tart's default (NAT) network to download; the builds themselves run with
# Softnet (see CLAUDE.md "Sandbox"). Nothing from the host's home folder goes into the image.
set -euo pipefail

TART="${TART:-$(command -v tart || echo /opt/homebrew/bin/tart)}"
NAME=git-agent-sandbox
FROM=ghcr.io/cirruslabs/ubuntu:latest
WARM=()
while [ $# -gt 0 ]; do
  case "$1" in
    --name) NAME="$2"; shift 2 ;;
    --from) FROM="$2"; shift 2 ;;
    --warm) WARM+=("$(cd "$2" && pwd)"); shift 2 ;;
    *) echo "unknown argument: $1" >&2; exit 2 ;;
  esac
done

HERE="$(cd "$(dirname "$0")" && pwd)"
NEW="$NAME-building"
"$TART" delete "$NEW" >/dev/null 2>&1 || true

echo "== clone $FROM → $NEW"
"$TART" clone "$FROM" "$NEW"
"$TART" set "$NEW" --cpu 4 --memory 8192 --disk-size 40

DIRS=(--dir=provision:"$HERE":ro)
for i in "${!WARM[@]}"; do
  DIRS+=("--dir=warm$i:${WARM[$i]}:ro")
done

echo "== boot"
"$TART" run "$NEW" --no-graphics "${DIRS[@]}" >/tmp/"$NEW".log 2>&1 &
RUN_PID=$!
trap 'kill $RUN_PID 2>/dev/null || true' EXIT
for _ in $(seq 1 180); do
  if "$TART" exec "$NEW" true >/dev/null 2>&1; then break; fi
  if ! kill -0 $RUN_PID 2>/dev/null; then
    echo "the VM stopped:" >&2; cat /tmp/"$NEW".log >&2; exit 1
  fi
  sleep 1
done
"$TART" exec "$NEW" true || {
  echo "tart exec doesn't answer: the image needs the Tart guest agent (tart-guest-agent)" >&2
  exit 1
}

guest() { "$TART" exec "$NEW" sudo -n bash -c "$1"; }

echo "== provision"
guest 'mkdir -p /mnt/shared && (mountpoint -q /mnt/shared || mount -t virtiofs com.apple.virtio-fs.automount /mnt/shared)'
guest "bash /mnt/shared/provision/provision.sh $(id -u)"

for i in "${!WARM[@]}"; do
  echo "== warm caches with ${WARM[$i]}"
  guest "rm -rf /tmp/warm && cp -r /mnt/shared/warm$i /tmp/warm && chown -R build:build /tmp/warm"
  "$TART" exec "$NEW" sudo -n -H -u build bash -c '
    . /etc/profile.d/git-agent-sandbox.sh
    cd /tmp/warm
    if [ -f package.json ]; then
      npm install --no-audit --no-fund --ignore-scripts --legacy-peer-deps --loglevel=error || true
    fi
    if [ -x gradlew ]; then
      # The whole build, tests too: the test runtime (JUnit launcher, JaCoCo agent) is cached
      # only by running them.
      ./gradlew build --console=plain -q || true
    fi' || true
  guest 'rm -rf /tmp/warm'
done

echo "== check: no credentials in the image"
guest 'ls -la /home/build /home/build/.gradle; cat /home/build/.gradle/gradle.properties'
guest 'find / -xdev \( -name "id_rsa*" -o -name "id_ed25519*" -o -name forgejo-token \) 2>/dev/null | grep -v "^/etc/ssh/" || true'

echo "== stop"
guest sync
"$TART" stop "$NEW"
wait $RUN_PID 2>/dev/null || true
trap - EXIT

"$TART" delete "$NAME" >/dev/null 2>&1 || true
"$TART" rename "$NEW" "$NAME"
echo "built $NAME"

#!/bin/bash
# SPDX-License-Identifier: GPL-3.0-or-later
# Copyright (C) 2026 Brian Lantz

# Proves the build sandbox (git-agent#12) the way git-agent uses it (TartSandbox): clone the base
# image, run it with Softnet and only DIR shared, run COMMAND in DIR as the "build" user, stop and
# delete the clone. Then, in the same VM, checks what the build can't reach. Prints the timings.
#
#   deploy/sandbox/sandbox-check.sh DIR 'COMMAND'        e.g.  ~/x/shop-api './gradlew build'
#
# Expected: the build runs; Maven Central, the Gradle plugin portal and npm answer; the NAS
# (10.0.0.254:3000, Forgejo), defiant (10.0.0.247:8082) and the VM's gateway (the host: Softnet
# always lets it through, so the guest's firewall in provision.sh blocks it) don't; the
# host's ~/.gradle/gradle.properties, ~/.ssh and the Forgejo token are not in the VM.
set -uo pipefail

DIR="$(cd "${1:?usage: sandbox-check.sh DIR COMMAND}" && pwd)"
COMMAND="${2:?usage: sandbox-check.sh DIR COMMAND}"
TART="${TART:-$(command -v tart || echo /opt/homebrew/bin/tart)}"
BASE="${BASE:-git-agent-sandbox}"
VM="git-agent-check-$$"
now() { perl -MTime::HiRes=time -e 'printf "%.1f", time'; }
since() { perl -e "printf '%.1f s', $(now) - $1"; }

t0=$(now)
"$TART" clone "$BASE" "$VM" || exit 1
"$TART" set "$VM" --cpu 4 --memory 8192
echo "clone: $(since "$t0")"

t1=$(now)
"$TART" run "$VM" --no-graphics --net-softnet --dir=work:"$DIR" >/tmp/"$VM".log 2>&1 &
RUN_PID=$!
cleanup() {
  "$TART" stop "$VM" --timeout 5 >/dev/null 2>&1
  wait $RUN_PID 2>/dev/null
  "$TART" delete "$VM"
}
trap cleanup EXIT
until "$TART" exec "$VM" true >/dev/null 2>&1; do
  kill -0 $RUN_PID 2>/dev/null || { cat /tmp/"$VM".log; exit 1; }
  sleep 0.5
done
echo "boot: $(since "$t1")"

as_build() {
  "$TART" exec "$VM" sudo -n -H -u build sh -c ". /etc/profile.d/git-agent-sandbox.sh; $1"
}

t2=$(now)
as_build "cd /mnt/shared/work && $COMMAND"
echo "build: exit $?, $(since "$t2")"

echo "== network (internet: expect an HTTP status; private networks: expect a failure)"
probe() {
  as_build "curl -s -o /dev/null -m 8 -w '%{http_code}' $1 && echo ' reached' || echo ' blocked'" |
    sed "s|^|$1: |"
}
probe https://repo.maven.apache.org/maven2/
probe https://plugins.gradle.org/m2/
probe https://registry.npmjs.org/
probe http://10.0.0.254:3000/
probe http://10.0.0.247:8082/actuator/health
probe http://10.0.1.246:11434/
GATEWAY="$(as_build "ip route | awk '/default/ {print \$3}'")"
probe "http://$GATEWAY:8082/actuator/health"
probe "http://$GATEWAY:8080/actuator/health"
probe "http://$GATEWAY:11434/"
# A plain TCP connect for ports that don't speak HTTP: curl prints 000 for an SSH banner too.
tcp() {
  as_build "timeout 5 bash -c 'exec 3<>/dev/tcp/$1/$2' 2>/dev/null && echo ' reached' || echo ' blocked'" |
    sed "s|^|tcp $1:$2:|"
}
tcp "$GATEWAY" 22
tcp 10.0.0.247 22

echo "== secrets (expect nothing of the host's)"
as_build 'ls /Users 2>&1; ls -a ~; cat ~/.gradle/gradle.properties; ls ~/.ssh 2>&1'
as_build 'ls /mnt/shared'

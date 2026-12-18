#!/bin/bash
# SPDX-License-Identifier: GPL-3.0-or-later
# Copyright (C) 2026 Brian Lantz

# Provisions git-agent's build sandbox image (git-agent#12). Runs as root INSIDE the Linux guest,
# started by build-base-image.sh; never on the host. Installs what the generated apps and the ai
# repos build with, and nothing that is a credential:
#   - JDK 27 (Corretto, the ai repos' toolchain) and JDK 21 (Corretto, create_app's backends),
#     both registered as Gradle toolchains; Gradle runs on 27
#   - Node 22 (create_app's web and mobile apps; Expo 58 needs 22.13+), npm
#   - git (build-logic's appInfo reads the commit), curl, unzip
#   - libatomic1: the ai repos' frontends download their own pinned Node (26), which needs it;
#     without it npm ended with 127 (cluster-build#43)
#   - the user "build" with the host user's uid, so the shared folder is writable, and its own
#     ~/.gradle and ~/.npm (caches only; warmed by build-base-image.sh --warm, if asked)
#   - an fstab entry mounting Tart's shared folders at /mnt/shared
set -euo pipefail

HOST_UID="${1:?usage: provision.sh <host uid>}"
JDK27_URL="${JDK27_URL:-https://corretto.aws/downloads/latest/amazon-corretto-27-aarch64-linux-jdk.tar.gz}"
JDK21_URL="${JDK21_URL:-https://corretto.aws/downloads/latest/amazon-corretto-21-aarch64-linux-jdk.tar.gz}"
NODE_VERSION="${NODE_VERSION:-v22.23.2}"
NODE_URL="https://nodejs.org/dist/${NODE_VERSION}/node-${NODE_VERSION}-linux-arm64.tar.xz"

export DEBIAN_FRONTEND=noninteractive
apt-get update -q
apt-get install -y -q --no-install-recommends ca-certificates curl git unzip xz-utils sudo iptables \
  libatomic1
apt-get clean

install_tarball() { # url dest
  local tmp
  tmp="$(mktemp)"
  curl -fsSL "$1" -o "$tmp"
  rm -rf "$2"
  mkdir -p "$2"
  tar -xf "$tmp" -C "$2" --strip-components=1
  rm -f "$tmp"
}
install_tarball "$JDK27_URL" /opt/jdk-27
install_tarball "$JDK21_URL" /opt/jdk-21
install_tarball "$NODE_URL" /opt/node

# The build user, with the host user's uid: virtiofs shows the shared folder with the host's
# owner, so only that uid (or root) can write it.
if id build >/dev/null 2>&1; then
  usermod -u "$HOST_UID" build
else
  existing="$(getent passwd "$HOST_UID" | cut -d: -f1 || true)"
  if [ -n "$existing" ]; then
    echo "uid $HOST_UID is taken by $existing in the guest" >&2
    exit 1
  fi
  useradd --create-home --uid "$HOST_UID" --shell /bin/bash build
fi

cat > /etc/profile.d/git-agent-sandbox.sh <<'PROFILE'
export JAVA_HOME=/opt/jdk-27
export PATH=/opt/node/bin:/opt/jdk-27/bin:/usr/local/bin:/usr/bin:/bin
export GRADLE_USER_HOME="${HOME:-/home/build}/.gradle"
export npm_config_cache="${HOME:-/home/build}/.npm"
export npm_config_update_notifier=false
PROFILE
chmod 644 /etc/profile.d/git-agent-sandbox.sh

install -d -o build -g build /home/build/.gradle /home/build/.npm
cat > /home/build/.gradle/gradle.properties <<'GRADLE'
# git-agent sandbox: toolchains only. No credentials here, ever.
org.gradle.java.installations.paths=/opt/jdk-21,/opt/jdk-27
org.gradle.java.installations.auto-detect=false
org.gradle.daemon=false
# Wins over a project's own gradle.properties: Ai-router's names the host's SDKMAN JDK, which
# doesn't exist here, and every build of it failed at once (2026-11-22).
org.gradle.java.home=/opt/jdk-27
GRADLE
chown build:build /home/build/.gradle/gradle.properties
# Git refuses a repo owned by another uid; the shared folder's owner is the host's.
git config --system --add safe.directory '*'

# Softnet blocks the private ranges but always lets the VM reach its gateway, which is the host
# (defiant): git-agent, the router and Ollama all answered there in sandbox-check.sh. The gateway's
# subnet changes with every boot, so Softnet's own lists can't name it. Instead the guest's
# firewall rejects every connection the build user opens to a private, link-local or loopback-free
# local range, IPv4 and IPv6. DNS still works: the build asks systemd-resolved at 127.0.0.53, and
# resolved (another user) forwards to the gateway. The build user has no sudo, so it can't undo it.
cat > /usr/local/sbin/git-agent-sandbox-firewall <<'FIREWALL'
#!/bin/sh
set -e
BUILD_UID="$(id -u build)"
for t in iptables ip6tables; do
  $t -N GIT_AGENT_SANDBOX 2>/dev/null || $t -F GIT_AGENT_SANDBOX
  $t -D OUTPUT -m owner --uid-owner "$BUILD_UID" -j GIT_AGENT_SANDBOX 2>/dev/null || true
  $t -A OUTPUT -m owner --uid-owner "$BUILD_UID" -j GIT_AGENT_SANDBOX
done
for net in 10.0.0.0/8 172.16.0.0/12 192.168.0.0/16 169.254.0.0/16 100.64.0.0/10; do
  iptables -A GIT_AGENT_SANDBOX -d "$net" -j REJECT
done
for net in fc00::/7 fe80::/10; do
  ip6tables -A GIT_AGENT_SANDBOX -d "$net" -j REJECT
done
FIREWALL
chmod 755 /usr/local/sbin/git-agent-sandbox-firewall
cat > /etc/systemd/system/git-agent-sandbox-firewall.service <<'UNIT'
[Unit]
Description=git-agent sandbox: no private networks for the build user
Before=network-pre.target
Wants=network-pre.target

[Service]
Type=oneshot
RemainAfterExit=yes
ExecStart=/usr/local/sbin/git-agent-sandbox-firewall

[Install]
WantedBy=multi-user.target
UNIT
systemctl daemon-reload
systemctl enable --now git-agent-sandbox-firewall.service
if grep -q 'may run' <<<"$(sudo -n -l -U build 2>/dev/null)"; then
  echo "the build user must not have sudo" >&2
  exit 1
fi

mkdir -p /mnt/shared
if ! grep -q 'com.apple.virtio-fs.automount' /etc/fstab; then
  echo 'com.apple.virtio-fs.automount /mnt/shared virtiofs rw,nofail 0 0' >> /etc/fstab
fi

/opt/jdk-27/bin/java -version
/opt/jdk-21/bin/java -version
/opt/node/bin/node --version
echo "provisioned"

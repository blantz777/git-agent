#!/bin/bash
# SPDX-License-Identifier: GPL-3.0-or-later
# Copyright (C) 2026 Brian Lantz

# Restarts git-agent (launchd daemon net.blantz.git-agent) and waits for its health endpoint.
exec "$(dirname "$0")/../cluster-build/ops/restart-service.sh" net.blantz.git-agent \
  http://localhost:8082/actuator/health 'git-agent-.*\.jar'

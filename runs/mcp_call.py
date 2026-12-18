#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
# Copyright (C) 2026 Brian Lantz

"""Usage: mcp_call.py <mcp url> <tool> <arguments json>  — calls one MCP tool, prints its text."""
import json
import sys
import urllib.request

URL, TOOL, ARGS = sys.argv[1], sys.argv[2], json.loads(sys.argv[3])
TIMEOUT = 10 * 3600
session = None


def post(payload):
    global session
    headers = {"Content-Type": "application/json", "Accept": "application/json, text/event-stream"}
    if session:
        headers["Mcp-Session-Id"] = session
    req = urllib.request.Request(URL, json.dumps(payload).encode(), headers)
    with urllib.request.urlopen(req, timeout=TIMEOUT) as resp:
        session = resp.headers.get("Mcp-Session-Id") or session
        body = resp.read().decode()
    if not body.strip():
        return None
    if body.lstrip().startswith("{"):
        return json.loads(body)
    msgs = [json.loads(l[5:]) for l in body.splitlines() if l.startswith("data:") and l[5:].strip()]
    return next((m for m in reversed(msgs) if "id" in m), None)


post({"jsonrpc": "2.0", "id": 1, "method": "initialize",
      "params": {"protocolVersion": "2025-06-18", "capabilities": {},
                 "clientInfo": {"name": "run-script", "version": "1"}}})
post({"jsonrpc": "2.0", "method": "notifications/initialized"})
r = post({"jsonrpc": "2.0", "id": 2, "method": "tools/call", "params": {"name": TOOL, "arguments": ARGS}})
if r is None or "error" in r:
    print(json.dumps(r, indent=2))
    sys.exit(1)
for c in r["result"].get("content", []):
    print(c.get("text", ""))
sys.exit(1 if r["result"].get("isError") else 0)

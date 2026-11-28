#!/usr/bin/env python3
"""Deploy, then time Jarvis on the same questions with two fast models.

Run on the VPS as root from the repo checkout:

    sudo python3 deploy/speedtest.py

What it does, with nothing to paste in between:
  1. runs deploy/vps-install-upstream.sh quietly (log in /tmp/jarvis-deploy.log)
  2. asks three questions in a fresh chat and prints each reply with the
     time every step took
  3. deletes its test chat and prints one summary to paste back

Pass --no-deploy to skip step 1. Pass --compare MODEL to also run the same
questions with JARVIS_BRAIN_FAST_MODEL=MODEL; that setting is kept only if it
is at least 20% faster and answered everything, otherwise /etc/jarvis.env is
put back exactly as it was.
It never prints the server token or API keys.
"""

from __future__ import annotations

import argparse
import json
import re
import subprocess
import sys
import time
import urllib.error
import urllib.request
from pathlib import Path

ENV_FILE = Path("/etc/jarvis.env")
SERVICE = "jarvis-serve"
BASE = "http://127.0.0.1:8787"
QUESTIONS = [
    "what is my dog's name",
    "what's the latest news about SpaceX Starship",
    "thanks",
]
STEP_NAMES = [
    ("You are a tool router", "router"),
    ("You are a planning assistant", "planner"),
    ("Extract search parameters", "memory-lookup"),
    ("Persona:", "reply"),
    ("You are a conversation summariser", "diary"),
    ("You extract NOVEL KNOWLEDGE", "graph"),
]


def env_value(name: str) -> str:
    for line in ENV_FILE.read_text().splitlines():
        if line.startswith(name + "="):
            return line.split("=", 1)[1].strip().strip('"').strip("'")
    return ""


def set_env(name: str, value: str) -> None:
    lines = [l for l in ENV_FILE.read_text().splitlines() if not l.startswith(name + "=")]
    lines.append("%s=%s" % (name, value))
    ENV_FILE.write_text("\n".join(lines) + "\n")


def request(method: str, path: str, token: str, body: dict | None = None, timeout: float = 300) -> dict:
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(
        BASE + path,
        data=data,
        method=method,
        headers={"Authorization": "Bearer " + token, "Content-Type": "application/json"},
    )
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        raw = resp.read().decode("utf-8", "replace")
    return json.loads(raw) if raw.strip() else {}


def restart_and_wait(token: str) -> None:
    subprocess.run(["systemctl", "restart", SERVICE], check=True)
    for _ in range(60):
        time.sleep(1)
        try:
            if request("GET", "/health", token, timeout=5).get("ok"):
                return
        except Exception:
            pass
    sys.exit("service did not come back after restart; see: journalctl -u %s -n 40" % SERVICE)


def step_name(label: str) -> str:
    for prefix, name in STEP_NAMES:
        if prefix in label:
            return name
    return " ".join(label.split()[:2]) or "?"


def timings_since(since: float) -> list:
    """Timing lines from the brain since ``since``, grouped per turn."""
    out = subprocess.run(
        ["journalctl", "-u", SERVICE, "--since", "@%d" % int(since), "-o", "cat", "--no-pager"],
        capture_output=True, text=True,
    ).stdout
    turns, current = [], []
    for line in out.splitlines():
        if "[  timing  ]" not in line:
            continue
        text = line.split("[  timing  ]", 1)[1].strip()
        llm = re.match(r"llm (\w+)\s+([\d.]+)s (\S+)\s*(.*)", text)
        tool = re.match(r"tool (\S+) ([\d.]+)s", text)
        if llm:
            name = "embed" if llm.group(1) == "embed" else step_name(llm.group(4))
            flag = "" if llm.group(3) == "ok" else " " + llm.group(3)
            current.append("%s %s%s" % (name, llm.group(2), flag))
        elif tool:
            current.append("%s %s" % (tool.group(1), tool.group(2)))
        elif text.startswith("turn reply after"):
            turns.append(current)
            current = []
    return turns


def run_round(label: str, token: str) -> dict:
    print("\n== %s" % label)
    # Wake the brain first so a cold start does not count against question 1.
    warm = request("POST", "/chat", token, {"message": "hi", "chat": ""})
    chat = warm.get("chat", "")
    # The journal filter works in whole seconds: start on a fresh second so
    # the warm-up's own timing lines are never counted as question 1.
    time.sleep(1)
    since = int(time.time()) + 1
    time.sleep(max(0.0, since - time.time()))
    results = []
    for question in QUESTIONS:
        started = time.monotonic()
        try:
            reply = request("POST", "/chat", token, {"message": question, "chat": chat}).get("reply", "")
        except Exception as exc:
            reply = "ERROR %s" % type(exc).__name__
        took = time.monotonic() - started
        results.append((question, took, reply))
    time.sleep(1)
    turns = timings_since(since)
    for index, (question, took, reply) in enumerate(results):
        steps = turns[index] if index < len(turns) else []
        short = " ".join(str(reply).split())[:110]
        print("  %5.1fs  %-46s %s" % (took, question, short))
        if steps:
            print("          steps: %s" % " | ".join(steps))
    total = sum(t for _, t, _ in results)
    answered = all(r and not str(r).startswith("ERROR") and "still on the previous" not in r for _, _, r in results)
    print("  total %.1fs, all answered: %s" % (total, "yes" if answered else "NO"))
    try:
        request("DELETE", "/chats/" + chat, token, timeout=10)
    except Exception:
        pass
    return {"total": total, "answered": answered}


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--no-deploy", action="store_true")
    parser.add_argument("--compare", default="", metavar="MODEL")
    args = parser.parse_args()
    if not ENV_FILE.is_file():
        sys.exit("run this on the VPS as root (%s not readable)" % ENV_FILE)

    repo = Path(__file__).resolve().parent.parent
    if not args.no_deploy:
        print("== deploying (log: /tmp/jarvis-deploy.log)")
        with open("/tmp/jarvis-deploy.log", "w") as log:
            done = subprocess.run(["bash", str(repo / "deploy" / "vps-install-upstream.sh")],
                                  cwd=str(repo), stdout=log, stderr=subprocess.STDOUT)
        if done.returncode != 0:
            print(Path("/tmp/jarvis-deploy.log").read_text()[-2000:])
            sys.exit("deploy failed")

    token = env_value("JARVIS_SERVER_TOKEN")
    if not token:
        sys.exit("JARVIS_SERVER_TOKEN is not set in %s" % ENV_FILE)
    original_env = ENV_FILE.read_text()
    current_fast = env_value("JARVIS_BRAIN_FAST_MODEL") or env_value("JARVIS_MODEL")

    restart_and_wait(token)
    health = request("GET", "/health", token, timeout=10)
    print("== version %s, model %s, brain %s" % (health.get("version"), health.get("model"), health.get("brain")))
    try:
        # The brain starts on the first message; ask once so /health has it.
        weather = request("POST", "/chat", token, {"message": "what's the weather like right now", "chat": ""})
        health = request("GET", "/health", token, timeout=10)
        print("== location %s, search %s" % (health.get("location"), health.get("search")))
        print("== weather: %s" % " ".join(str(weather.get("reply", "")).split())[:160])
        if weather.get("chat"):
            request("DELETE", "/chats/" + weather["chat"], token, timeout=10)
    except Exception as exc:
        print("== location check failed: %s" % type(exc).__name__)

    a = run_round("A: fast model = %s (current)" % current_fast, token)
    if not args.compare:
        return 0
    args.fast_model = args.compare
    if current_fast == args.fast_model:
        print("\nfast model is already %s, nothing to compare" % args.fast_model)
        return 0

    set_env("JARVIS_BRAIN_FAST_MODEL", args.fast_model)
    restart_and_wait(token)
    b = run_round("B: fast model = %s" % args.fast_model, token)

    print("\n== result")
    if b["answered"] and a["total"] > 0 and b["total"] <= a["total"] * 0.8:
        print("  B is %.0f%% faster: KEPT JARVIS_BRAIN_FAST_MODEL=%s"
              % (100 * (1 - b["total"] / a["total"]), args.fast_model))
        print("  check B's answers above look right. To undo:")
        print("  sudo sed -i '/^JARVIS_BRAIN_FAST_MODEL=/d' /etc/jarvis.env && sudo systemctl restart jarvis-serve")
    else:
        ENV_FILE.write_text(original_env)
        restart_and_wait(token)
        why = "did not answer everything" if not b["answered"] else "was not 20% faster"
        print("  B %s (A %.1fs, B %.1fs): put /etc/jarvis.env back as it was" % (why, a["total"], b["total"]))
    return 0


if __name__ == "__main__":
    sys.exit(main())

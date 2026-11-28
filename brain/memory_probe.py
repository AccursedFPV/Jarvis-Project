#!/usr/bin/env python3
"""Show why upstream's knowledge graph stays empty, on the real server.

Runs inside upstream's virtualenv, as the service user, with the service
environment loaded (see the one-liner in PROJECT_SUMMARY.md). It does two
things and prints what happened, never a key:

1. One raw call to the model with the same shape upstream's graph extraction
   uses (temperature 0, max_tokens 2048, no thinking flag), reporting how long
   it took, why it stopped, and how much went to reasoning versus the answer.
2. Upstream's own update_graph_from_dialogue on the newest diary entry, with
   upstream's debug log switched on so every silent failure is printed. Facts
   it finds are really stored, which is what should have happened already.
"""

from __future__ import annotations

import json
import os
import sys
import time
from pathlib import Path

# Upstream only prints its debug lines when this is set, and reads it per call.
os.environ["JARVIS_VOICE_DEBUG"] = "1"


def _home() -> Path:
    return Path(os.environ.get("JARVIS_HOME", "").strip() or "/var/lib/jarvis")


def raw_call(base_url: str, api_key: str, model: str) -> None:
    import requests

    prompt = (
        "Extract novel knowledge from this conversation summary as a JSON array of "
        '{"branch": "USER|DIRECTIVES|WORLD", "fact": "..."} objects. '
        "Respond with only the JSON array.\n\n"
        "Summary: The user said their favorite editor is vim."
    )
    payload = {
        "model": model,
        "messages": [{"role": "user", "content": prompt}],
        "stream": False,
        "temperature": 0.0,
        "max_tokens": 2048,
    }
    started = time.monotonic()
    try:
        resp = requests.post(
            base_url.rstrip("/") + "/chat/completions",
            json=payload,
            headers={"Authorization": "Bearer " + api_key},
            timeout=120,
        )
    except Exception as exc:
        print("  request failed: %s" % type(exc).__name__)
        return
    took = time.monotonic() - started
    print("  http %s in %.1fs" % (resp.status_code, took))
    try:
        data = resp.json()
    except ValueError:
        print("  body is not JSON: %r" % resp.text[:200])
        return
    choice = (data.get("choices") or [{}])[0]
    msg = choice.get("message") or {}
    content = msg.get("content") or ""
    reasoning = msg.get("reasoning_content") or ""
    print("  finish_reason: %s" % choice.get("finish_reason"))
    print("  usage: %s" % json.dumps(data.get("usage")))
    print("  reasoning chars: %d, answer chars: %d" % (len(reasoning), len(content)))
    print("  answer: %r" % content[:300])
    if took > 30:
        print("  NOTE: over 30s, upstream's graph extraction would have timed out")
    if choice.get("finish_reason") == "length":
        print("  NOTE: cut off at max_tokens, upstream throws this reply away")


def graph_update() -> None:
    config = _home() / "upstream" / "config.json"
    os.environ["JARVIS_CONFIG_PATH"] = str(config)
    from contextlib import closing

    from jarvis.config import load_settings
    from jarvis.memory.db import Database
    from jarvis.memory.graph import GraphMemoryStore
    from jarvis.memory.graph_ops import update_graph_from_dialogue

    cfg = load_settings()
    db = Database(cfg.db_path, cfg.sqlite_vss_path)
    row = db.conn.execute(
        "SELECT id, date_utc, summary FROM conversation_summaries ORDER BY id DESC LIMIT 1"
    ).fetchone()
    if not row:
        print("  no diary rows yet, nothing to learn from")
        return
    summary_id, date_utc, summary = row[0], row[1], row[2]
    print("  diary row %s (%s), %d chars" % (summary_id, date_utc, len(summary or "")))
    # The same budgets the brain gives it: diary timeout capped at 45s, graph at 30s.
    timeout = min(float(cfg.llm_chat_timeout_sec), 45.0, 30.0)
    started = time.monotonic()
    with closing(GraphMemoryStore(cfg.db_path)) as store:
        before = store.get_node_count()
        result = update_graph_from_dialogue(
            store=store,
            summary=summary,
            cfg=cfg,
            chat_model=cfg.llm_chat_model,
            timeout_sec=timeout,
            thinking=bool(getattr(cfg, "llm_thinking_enabled", False)),
            date_utc=date_utc,
            picker_model=cfg.fast_model,
        )
        after = store.get_node_count()
    print("  took %.1fs with a %.0fs budget" % (time.monotonic() - started, timeout))
    print("  stored %d facts, skipped %d duplicates, nodes %d -> %d"
          % (len(result.stored), result.skipped, before, after))
    for fact, node in result.stored:
        print("   + %s -> %s" % (fact, node))


def main() -> int:
    base_url = os.environ.get("JARVIS_BASE_URL", "").strip()
    api_key = os.environ.get("JARVIS_API_KEY", "").strip()
    model = os.environ.get("JARVIS_MODEL", "").strip()
    if not (base_url and model):
        print("JARVIS_BASE_URL / JARVIS_MODEL are not set: load /etc/jarvis.env first")
        return 1
    print("== 1. raw call to %s, the way graph extraction calls it" % model)
    raw_call(base_url, api_key, model)
    print("== 2. upstream graph update on the newest diary entry (debug on)")
    try:
        graph_update()
    except Exception as exc:
        import traceback

        traceback.print_exc()
        print("  graph update crashed: %s" % type(exc).__name__)
    return 0


if __name__ == "__main__":
    sys.exit(main())

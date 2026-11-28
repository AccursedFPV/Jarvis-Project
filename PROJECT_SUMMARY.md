# Jarvis — Project Handoff

Updated 2026-11-28 at version **0.9.14** (live on the VPS, confirmed via `/health`). Facts marked *verified* come from the user's server output; the rest come from the code.

## 1. Goal and actual state

**Goal:** a Jarvis-style personal AI companion, operated from a Pixel phone, on a small always-on Linux VPS: ask in plain language, it uses the internet and the server's own shell/files, and answers in chat with spoken replies and tappable links. Chosen over the original desktop-first design so it works with no PC on and no Android app.

**Works now:** phone web chat (PWA) with streaming thoughts/tool steps; real web search and page reading; shell and file tools on the VPS; per-chat history drawer; Stop that cancels server-side; spoken replies via the phone's TTS; photo attachments sent to a vision model; answers survive the phone screen turning off; a second "brain" from `isair/jarvis` (the one live now) wired to the same tools over MCP, searching with Exa, remembering facts in a knowledge graph, learning lessons from corrections, and knowing the user's home location.

**Not built:** phone background/wake-word listening (needs an Android foreground service); a local model on the VPS (no GPU); multi-user accounts; encryption of stored chats.

## 2. Setup

- **Hardware:** Hetzner CX23, 2 vCPU / 4 GB / 40 GB, Ubuntu 24.04.4 LTS (*verified*). Load and RAM use are low (~8-9%).
- **Services:** systemd unit `jarvis-serve`, user `jarvis`, `Restart=always`, on `0.0.0.0:8787`. `ufw` allows SSH and 8787 **only on `tailscale0`**.
- **Phone:** Pixel; commands pasted one line at a time into Termux over SSH (root), plus Chrome with the page added to the home screen. Tailscale joins phone and VPS. Give the user single-line commands only.
- **Paths:** app + venv `/opt/jarvis`, `/opt/jarvis/.venv`; state `/var/lib/jarvis` (`JARVIS_HOME`) holding `chats/`, `uploads/`, `memory.json`, `learnings.json`, `skills/`, `config.json`, `upstream/` (upstream's `config.json`, `jarvis.db` with diary and knowledge graph, `location.json`); the server token is `JARVIS_SERVER_TOKEN` in `/etc/jarvis.env` (*verified*: there is no `server_token` file); secrets `/etc/jarvis.env` (600); upstream engine `/opt/jarvis-upstream`; repo checkout `~/Jarvis-Project`.
- **Deploy loop:** assistant commits and pushes to `main`; user runs `cd ~/Jarvis-Project && git pull && sudo bash deploy/vps-install-upstream.sh`. Every code change must bump `jarvis/__init__.py` **and** `pyproject.toml` so `/health` shows which code is live. Pull before starting work: more than one tool pushes to `main`.
- **One-command check:** `cd ~/Jarvis-Project && git pull && sudo python3 deploy/speedtest.py` deploys, prints version, location, search and a weather answer, asks three fixed questions, prints each reply with per-step timings, and deletes its test chats. `--compare MODEL` also tries another fast model and keeps it only if 20% faster.

## 3. Stack

- **Python, standard library only** for the core (`urllib`, `http.server`, `subprocess`, `json`). No web framework, database server or JS build. `pyproject.toml` packages it as `jarvis-cli`; its version matches `jarvis/__init__.py` (**0.9.14**).
- **Extras:** `[stt]` = numpy + faster-whisper (server transcription); `[voice]` = SpeechRecognition; `[listen]` = numpy, sounddevice, openwakeword, faster-whisper. The VPS installs only `[stt]`.
- **Models (API, not local):** OpenAI-compatible `https://api.z.ai/api/paas/v4`; primary `glm-5.3`, fallback `glm-4.7-flashx`, vision `glm-4.6v-flash`. Env: `JARVIS_MODEL`, `JARVIS_BASE_URL`, `JARVIS_API_KEY`/`ZAI_API_KEY`/`OPENAI_API_KEY`, `JARVIS_FALLBACK_*`. Local Ollama (`qwen3:8b` on `:11434/v1`) remains the desktop default.
- **Search:** Exa API (`EXA_API_KEY`) first; else scraped DuckDuckGo HTML/lite and Bing, plus Wikipedia only for encyclopedic queries. No keyless engine is trusted from a datacenter IP.
- **Built on:** [isair/jarvis](https://github.com/isair/jarvis), an optional replacement brain (planner, tool loop, SQLite memory, MCP runtime) run headless in its own venv. This repo contributes the phone server, tools, search, UI and deployment.

### Upstream brain settings (`/etc/jarvis.env`)

The bridge (`brain/jarvis_brain.py`) patches upstream at startup. Defaults are tuned for GLM-5.3 on z.ai, which always reasons before answering:

| Variable | Default | What it does |
| --- | --- | --- |
| `EXA_API_KEY` | (set) | Replaces upstream's `webSearch` (DuckDuckGo, bot-walled from the VPS) with Exa; falls back to upstream's chain on error |
| `JARVIS_LOCATION` | `Austin, Texas, US` | Fixed home place for weather and local time, geocoded once and cached; upstream's IP lookup would find the data centre |
| `JARVIS_BRAIN_PLANNER_TIMEOUT` | 15 | Upstream's 3 s made the planner miss on every turn, forcing a 13-63 s memory lookup |
| `JARVIS_BRAIN_TOOLS_TIMEOUT` | 12 | Tool router limit (upstream: 300 s); past it, tools are picked by keyword |
| `JARVIS_BRAIN_TOKEN_BUDGET` | 4096 | Floor for upstream's 1024-token helper caps |
| `JARVIS_BRAIN_FAST_MODEL` | `JARVIS_MODEL` | Upstream's fast tier. `glm-4.7-flashx` was tested and was 2x slower |
| `JARVIS_VOICE_DEBUG` | 1 | Upstream's debug log; memory, llm, web, mcp, tools, planning and timing lines reach the journal as `brain: ...` |

Memory: the brain saves the conversation to the diary and knowledge graph after 5 quiet minutes, before **New**, and on shutdown (SIGTERM); the server waits up to 80 s for it. Lessons: a message that sounds like a correction is reviewed (in parallel with the reply) for a lasting rule, as is any turn where a tool failed; lessons go to `learnings.json`, are shown as `Learned: ...`, and are added to every prompt (relevant plus newest, max 8). `list_lessons` / `forget_lesson` let the user manage them by asking.

## 4. Architecture

```
Pixel Chrome PWA ──HTTPS over Tailscale──► jarvis-serve (http.server, :8787)
   │  bearer token                            │
   │                                          ├─ Chats store (one JSON per chat)
   │                                          ├─ Agent loop (agent.py) ──► LLM client (llm.py)
   │                                          │        │                      └─ SSE ─► z.ai API
   │                                          │        └─ Toolbox (tools.py)
   │                                          │             files / shell / system info
   │                                          │             web_search / fetch_url ─► Exa, DDG, Bing
   │                                          │             memory.json, learnings.json, skills/
   │                                          │             restart_self (sudo systemctl)
   │                                          └─ Optional UpstreamBrain (brain.py)
   │                                               spawns brain/jarvis_brain.py in upstream venv,
   │                                               registers brain/jarvis_tools_mcp.py (MCP stdio)
   │                                               exposing this toolbox as self__<tool>
   └── NDJSON stream: chat, ping, think, step, say, done, error
```

One turn: page POSTs `/chat` with `{message, chat, turn, files, stream:true}` → server takes a global lock, emits `{"t":"chat","chat":id}` before answering, rebuilds history from the stored transcript, calls the model with tool schemas, runs tools in a loop (max 16 steps, max 5 calls per tool), streams `think`/`step`/`say`, appends both messages to the chat file, emits `done`. A `_ping` thread writes `{"t":"ping"}` every 12 s so a silent turn keeps the connection alive.

**HTTP surface:** `GET /` (inline `INDEX_HTML`), `/health`, `/manifest.webmanifest`, `/icon-192.png`, `/icon-512.png`, `/chats`, `/chats/<id>`, `/file?name=`; `POST /upload`, `/chats`, `/cancel`, `/chat`, `/voice`; `DELETE /chats/<id>`. Auth is a bearer token (or `?token=`) checked with `hmac.compare_digest`; the page keeps it in `localStorage`. Token is `/var/lib/jarvis/server_token` or `JARVIS_SERVER_TOKEN`.

## 5. Features: status

| Area | State |
| --- | --- |
| Phone chat UI (dark, no logo, tappable links, activity block) | Works |
| Streaming + thoughts + tool steps + "Worked for Ns" | Works |
| Chats drawer, resume, delete | Works |
| Stop (server-side cancel event) | Works |
| Spoken replies via phone TTS, with switch | Works |
| Web search + page fetch | Works with Exa; scrapers unreliable from the VPS |
| Files/shell/system tools | Work, but approval is refused unless `JARVIS_AUTO_APPROVE=1` |
| Memory, lessons, self-written skills, self-restart | Work |
| Image attachments → vision model | Works in built-in brain; **not** in upstream mode |
| Screen-off recovery (`catching up...`) | Server side tested, **unverified on the phone** |
| Upstream brain + MCP tools (23 tools) | Live; *verified* |
| Exa search in upstream mode | Live; *verified* (current news with sources) |
| Knowledge graph learning | Live; *verified* (facts stored and recalled across chats) |
| Fixed home location, weather, local time | Live; *verified* |
| Lessons from corrections and tool failures | 0.9.14 deployed; tested against a fake model, **phone test pending** |
| Per-step timing in the journal | Live; typical turn 4-15 s (was ~40 s) |
| `POST /voice` (Whisper on VPS) | Implemented; unused since the mic was parked |
| Always-listening "Hey Jarvis" | Desktop-only (`--listen`); not on phone |
| Android app / background mic | Not started |

**Known issues**
- z.ai latency varies a lot: the tool router alone ranges 2-30 s on the same question (now capped at 12 s).
- A frozen Android tab cannot speak the answer until the screen wakes; the page only recovers it.
- Upstream mode: replies arrive whole (no token streaming), no images, and its tools run with **no approval prompt** — anyone with the token can use that shell.
- With `JARVIS_AUTO_APPROVE=0`, phone-initiated `write_file`/`run_command` are refused; the prompt tells the model to say "DENIED" rather than pretend.
- No-key search is slow: an engine with repeated junk/empty results is rested 10 minutes.
- The server token appeared in the journal and in shared screenshots: treat it as exposed and rotate `JARVIS_SERVER_TOKEN`. SSH (22) is open to the internet with root password login.
- Upstream `isair/jarvis` is licensed personal/non-commercial (GitHub reports NOASSERTION); this repo is public, so keep the distinction before redistributing.

## 6. Key decisions

1. **VPS runs the agent, not the model.** 2 vCPU cannot serve an 8B model; z.ai does the thinking. Ollama stays for a future GPU/PC.
2. **Stdlib-only server.** No framework or DB: tiny install, page + API in one file.
3. **Tailscale + bearer token, no port forwarding.** Datacenter IPs get bot-walled and 8787 must never be public.
4. **Server-durable turns instead of keeping JS alive.** Android freezes background tabs; the server saves, the page polls the saved chat. Bounded to ~12 min if the turn was accepted, ~3 min otherwise.
5. **Exa for search.** DDG/Bing treat the VPS as a bot; Wikipedia alone produced nonsense, so it is restricted to encyclopedic queries.
6. **Upstream brain behind a process bridge**, not imported, because it needs its own venv. Its missing machine tools come from an MCP server republishing this toolbox.
7. **Phone-first UI** — no logo, no settings pages, one dark screen and a chats drawer.
8. **Version in `/health`** is the only way to confirm which code is live.
9. **Patch upstream from the bridge, never fork it.** Every fix to upstream behaviour (search, location, timeouts, budgets, lessons, timing) is a runtime patch in `brain/jarvis_brain.py`, so upstream can still be updated by the installer. A patch that no longer applies logs to stderr and leaves upstream's own behaviour.
10. **Measure before tuning.** `deploy/speedtest.py` and the `[ timing ]` lines decide; two guesses (token caps, flashx) were wrong and the data showed it.

## 7. Dependencies, services, ports

- **apt:** python3, python3-venv, python3-pip, git, ufw, ca-certificates.
- **app venv:** the package + `[stt]` → numpy (<2.0), faster-whisper (pulls ctranslate2/tokenizers; `base.en` downloads on first use).
- **upstream venv:** `brain/requirements.txt` — python-dotenv, filelock, requests, curl_cffi, urllib3, beautifulsoup4, lxml, html2text, numpy<2, rapidfuzz, geoip2, mcp, pydantic. No PyQt6/torch/playwright/faiss.
- **Startup:** `jarvis-serve.service` (enabled), `ExecStart=/opt/jarvis/.venv/bin/jarvis --serve --host 0.0.0.0 --port 8787`, `EnvironmentFile=/etc/jarvis.env`. Optional `jarvis-listen.service` (user unit) for desktop wake word.
- **Ports:** 22 (open), 8787 (Tailscale only); UFW default deny.
- **Sudo:** `/etc/sudoers.d/jarvis-restart` allows only `systemctl restart|status jarvis-serve`.
- **Accounts/APIs:** Hetzner, Tailscale (free), z.ai (model), Exa (search), GitHub `AccursedFPV/Jarvis-Project`. Keys live in `/etc/jarvis.env`, never in the repo.

## 8. Next steps (ranked)

1. Phone test of lessons: correct it ("no, give me distances in miles only"), check `Learned: ...`, check it applies in a new chat, then "what have you learned" and "forget the lesson about miles".
2. Android app with a foreground service and "Hey Jarvis" wake word against the existing `/chat` + `/voice` API (upstream has none; its issue #17). Questions for the user come before any plan.
3. Security, when the user wants it: SSH key-only login, rotate the server token.
4. Test screen-off recovery on the phone.
5. Apply the pending Ubuntu updates (41 shown at login) and reboot.

## 9. Open questions

- Is `JARVIS_AUTO_APPROVE` currently 0 or 1? (Upstream mode runs tools with no approval either way.)
- Is the microphone permanently parked, or should `POST /voice` be revisited for the Android app?
- Should the repo stay a generic public base, or is it now personal enough to separate public history/state?

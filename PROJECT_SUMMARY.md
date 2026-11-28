# Jarvis — Project Handoff

Written 2026-11-28 from the repository at commit `a82c88d`, not from a live server. VPS details are marked unverified where the code could not confirm them.

## 1. Goal and actual state

**Goal:** a Jarvis-style personal AI companion, operated from a Pixel phone, on a small always-on Linux VPS: ask in plain language, it uses the internet and the server's own shell/files, and answers in chat with spoken replies and tappable links. Chosen over the original desktop-first design so it works with no PC on and no Android app.

**Works now:** phone web chat (PWA) with streaming thoughts/tool steps; real web search and page reading; shell and file tools on the VPS; per-chat history drawer; Stop that cancels server-side; spoken replies via the phone's TTS; photo attachments sent to a vision model; answers survive the phone screen turning off; optional second "brain" from `isair/jarvis` wired to the same tools over MCP.

**Not built:** phone background/wake-word listening (needs an Android foreground service); a local model on the VPS (no GPU); multi-user accounts; encryption of stored chats.

## 2. Setup

- **Hardware:** Hetzner CX23, 2 vCPU / 4 GB / 40 GB, ≈$7/month, per `deploy/README.md`. The current plan and exact OS image are **unknown**; the installer targets Ubuntu 22.04/24.04.
- **Services:** systemd unit `jarvis-serve`, user `jarvis`, `Restart=always`, on `0.0.0.0:8787`. `ufw` allows SSH and 8787 **only on `tailscale0`**.
- **Phone:** Pixel; commands pasted one line at a time into a phone terminal (Termux/SSH; client **unknown**), plus Chrome with the page added to the home screen. Tailscale joins phone and VPS.
- **Paths:** app + venv `/opt/jarvis`, `/opt/jarvis/.venv`; state `/var/lib/jarvis` (`JARVIS_HOME`) holding `chats/`, `uploads/`, `memory.json`, `learnings.json`, `skills/`, `config.json`, `server_token`, `upstream/`; secrets `/etc/jarvis.env` (600); upstream engine `/opt/jarvis-upstream`; repo checkout `~/Jarvis-Project`.
- **Deploy loop:** assistant commits and pushes to `main`; user runs `cd ~/Jarvis-Project && git pull && sudo bash deploy/vps-install-upstream.sh`. Every code change must bump `jarvis/__init__.py` so `/health` shows which code is live.

## 3. Stack

- **Python, standard library only** for the core (`urllib`, `http.server`, `subprocess`, `json`). No web framework, database server or JS build. `pyproject.toml` packages it as `jarvis-cli` (its version field is stale at 0.2.0; the real version is `jarvis/__init__.py` = **0.9.4**).
- **Extras:** `[stt]` = numpy + faster-whisper (server transcription); `[voice]` = SpeechRecognition; `[listen]` = numpy, sounddevice, openwakeword, faster-whisper. The VPS installs only `[stt]`.
- **Models (API, not local):** OpenAI-compatible `https://api.z.ai/api/paas/v4`; primary `glm-5.3`, fallback `glm-4.7-flashx`, vision `glm-4.6v-flash`. Env: `JARVIS_MODEL`, `JARVIS_BASE_URL`, `JARVIS_API_KEY`/`ZAI_API_KEY`/`OPENAI_API_KEY`, `JARVIS_FALLBACK_*`. Local Ollama (`qwen3:8b` on `:11434/v1`) remains the desktop default.
- **Search:** Exa API (`EXA_API_KEY`) first; else scraped DuckDuckGo HTML/lite and Bing, plus Wikipedia only for encyclopedic queries. No keyless engine is trusted from a datacenter IP.
- **Built on:** [isair/jarvis](https://github.com/isair/jarvis), an optional replacement brain (planner, tool loop, SQLite memory, MCP runtime) run headless in its own venv. This repo contributes the phone server, tools, search, UI and deployment.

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
| Screen-off recovery (`catching up...`) | In 0.9.4; server side tested, **unverified on the phone** |
| Upstream brain + MCP tools (21 tools) | Works; user confirmed tools respond |
| `POST /voice` (Whisper on VPS) | Implemented; unused since the mic was parked |
| Always-listening "Hey Jarvis" | Desktop-only (`--listen`); not on phone |
| Android app / background mic | Not started |

**Known issues**
- 0.9.4 is committed and pushed but possibly **not deployed**; `/health` is the only truth.
- A frozen Android tab cannot speak the answer until the screen wakes; the page only recovers it.
- Upstream mode: replies arrive whole (no token streaming), no images, and its tools run with **no approval prompt** — anyone with the token can use that shell.
- With `JARVIS_AUTO_APPROVE=0`, phone-initiated `write_file`/`run_command` are refused; the prompt tells the model to say "DENIED" rather than pretend.
- No-key search is slow: an engine with repeated junk/empty results is rested 10 minutes.
- `pyproject.toml` version (0.2.0) does not match the code version (0.9.4).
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

## 7. Dependencies, services, ports

- **apt:** python3, python3-venv, python3-pip, git, ufw, ca-certificates.
- **app venv:** the package + `[stt]` → numpy (<2.0), faster-whisper (pulls ctranslate2/tokenizers; `base.en` downloads on first use).
- **upstream venv:** `brain/requirements.txt` — python-dotenv, filelock, requests, curl_cffi, urllib3, beautifulsoup4, lxml, html2text, numpy<2, rapidfuzz, geoip2, mcp, pydantic. No PyQt6/torch/playwright/faiss.
- **Startup:** `jarvis-serve.service` (enabled), `ExecStart=/opt/jarvis/.venv/bin/jarvis --serve --host 0.0.0.0 --port 8787`, `EnvironmentFile=/etc/jarvis.env`. Optional `jarvis-listen.service` (user unit) for desktop wake word.
- **Ports:** 22 (open), 8787 (Tailscale only); UFW default deny.
- **Sudo:** `/etc/sudoers.d/jarvis-restart` allows only `systemctl restart|status jarvis-serve`.
- **Accounts/APIs:** Hetzner, Tailscale (free), z.ai (model), Exa (search), GitHub `AccursedFPV/Jarvis-Project`. Keys live in `/etc/jarvis.env`, never in the repo.

## 8. Next steps (ranked)

1. Confirm the VPS is on 0.9.4: pull, run `deploy/vps-install-upstream.sh`, check `/health` for `"version": "0.9.4"`.
2. Test screen-off recovery: long question → screen off ~30 s → wake → expect *catching up...* then exactly one answer, no duplicate turn.
3. Set Chrome/Jarvis shortcut and Tailscale to **Unrestricted** battery use on the Pixel.
4. Decide the approval posture: keep refusing risky tools, or set `JARVIS_AUTO_APPROVE=1` and accept the token equals a shell.
5. Fix the version mismatch between `pyproject.toml` and `__version__`.
6. Make Exa mandatory in docs/health so "search is down" is rare.
7. Only then: a small Android app with a foreground service for background "Hey Jarvis" against the existing `/chat` + `/voice` API.

## 9. Open questions

- What OS and spec is the VPS actually running, and is 0.9.4 deployed? (`/health` settles it.)
- Is `JARVIS_AUTO_APPROVE` currently 0 or 1?
- Is an Exa key set (`/health` says `"search": "exa"` or `"scrapers"`)?
- Which brain is live — `builtin` or `upstream`? The trade-offs differ (images/streaming vs upstream planner).
- Is the microphone permanently parked, or should `POST /voice` be revisited?
- Should the repo stay a generic public base, or is it now personal enough to separate public history/state?

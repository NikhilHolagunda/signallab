# SignalLab

> **Turn the tech videos you save into notes, and your notes into short video scripts.**

[![ci](https://github.com/NikhilHolagunda/signallab/actions/workflows/ci.yml/badge.svg)](https://github.com/NikhilHolagunda/signallab/actions/workflows/ci.yml)

**Video idea studio** (home screen, `/studio`): save a YouTube, TikTok or Instagram link, or paste your own notes. Tick 1-5 saved ideas, press **Make video script**, and the LLM writes a 60-90 second script in the format of the free offline video maker (`youtube-pipeline`: Kokoro voice + Manim slides). Edit it in the browser, download the `.txt`, run `.\make-video.ps1 scripts\<file>.txt`, get an MP4. With no LLM running you still get a starter script built from your notes.

| | |
|---|---|
| ![Studio](docs/studio.png) | ![Script editor](docs/script.png) |

![Video breakdown: type of video, animation style, pace, hook and scene by scene](docs/breakdown.png)

How it works: paste a link. The **Spring Boot** API runs a background job: the Python **media worker** downloads it with **yt-dlp**, transcribes it with **Whisper** and takes up to 8 pictures (one per stretch of the video, on scene changes); a **vision model** (Ollama `qwen3-vl`, or Claude / OpenAI) describes each picture, and the LLM writes a **video breakdown** (type of video, animation and editing style, look, pace, hook, scene by scene) next to the notes; a **local LLM** (Ollama, or Claude / OpenAI if you add a key) pulls out concepts, steps, links and code, and **MiniLM** embeds the notes. Everything is stored per user in **Postgres + pgvector**, linked to similar ideas, your **GitHub stars** and topic hubs, and a **Next.js + Three.js** 3D map shows the topics you keep coming back to.

| | |
|---|---|
| ![Landing](docs/landing.jpg) | ![Graph](docs/graph.jpg) |
| ![Node recap](docs/node-sheet.jpg) | ![Semantic search](docs/search.jpg) |

<!-- TODO: demo GIF: save link -> notes appear -> tick ideas -> script -> MP4 -->
> 🎬 _Demo GIF coming soon._ Screenshots above are from a real local run (the recap was produced by a 1.5B test model; the default `llama3.1:8b` writes much richer notes).

---

## Run it in 3 commands

**Windows, easiest:** open Docker Desktop, then double-click **`Start SignalLab.bat`**. The first time it
creates `.env` with a random `JWT_SECRET` for you. Stop everything with **`Stop SignalLab.bat`**.

Prereqs: **Docker** (Compose v2.24+). Optional: **[Ollama](https://ollama.com/download)** on the host for local LLM extraction.

```bash
cp .env.example .env           # then set JWT_SECRET (e.g. `openssl rand -base64 48`)
ollama pull llama3.1:8b        # optional — without it you get cloud keys (if set) or a heuristic fallback
ollama pull qwen3-vl:4b        # optional — lets SignalLab look at the pictures (animation style, on-screen text)
docker compose up -d --build
```

Open **http://localhost:3000**, create an account, and you land in the studio. Save a YouTube link to try it.

| | |
|---|---|
| App | http://localhost:3000 |
| API docs (Swagger) | http://localhost:8080/swagger-ui.html |

> **Instagram needs a session.** Most reels require login for yt-dlp. Export your browser's cookies to `infra/secrets/cookies.txt` and set `YTDLP_COOKIES_FILE=/secrets/cookies.txt` in `.env`. Otherwise reels fail with a clear "set cookies" message and a retry button.
>
> First ingest is slow: the worker downloads Whisper `small` (~460 MB) and MiniLM (~90 MB) once.

## Architecture

```mermaid
flowchart LR
    subgraph Browser
        UI["Next.js 15<br/>Studio + 3D map"]
    end

    subgraph API["Spring Boot 3.5 · Java 21"]
        AUTH["/api/auth<br/>JWT + rotating refresh cookie"]
        REELS["/api/reels"]
        JOB[["IngestPipeline<br/>(background job)"]]
        SCRIPTS["/api/scripts"]
        GRAPH["/api/graph · /api/search"]
        SWEEP[["timeout sweeper"]]
    end

    subgraph Worker["media worker (Python)"]
        TR["/transcribe<br/>yt-dlp + faster-whisper"]
        EMB["/embed<br/>all-MiniLM-L6-v2"]
    end

    LLM{{"Ollama · Anthropic · OpenAI<br/>(auto-detected)"}}
    PG[("Postgres 16<br/>+ pgvector")]

    UI -- "/api/* (same-origin rewrite)" --> API
    REELS -- "1 · start job" --> JOB
    JOB -- "2" --> TR
    JOB -- "3 · notes" --> LLM
    JOB -- "4" --> EMB
    JOB -- "5 · store" --> PG
    SCRIPTS -- "write script" --> LLM
    API --> PG
    GRAPH -- "query embedding" --> EMB
    SWEEP -. "fail stuck jobs" .-> PG
```

```mermaid
sequenceDiagram
    participant U as Browser
    participant S as Spring API
    participant J as Background job (in Spring)
    participant W as Worker
    participant L as LLM
    U->>S: POST /api/reels {url}  (Bearer JWT)
    S->>S: validate, dedupe, mint one-time job token (hash stored)
    S->>J: start
    S-->>U: 202 {id, status: processing}
    J->>W: /transcribe (yt-dlp → Whisper)
    J->>L: extract {title, summary, concepts, codeSnippets, steps, links, topics}
    J->>W: /embed → 384-d vector
    J->>S: complete(id, token, result)
    S->>S: store notes + pgvector embedding, link topics
    U->>S: GET /api/reels (poll) → tick ideas → POST /api/scripts
```

### Repo layout

```
backend/    Spring Boot API (Gradle, Java 21)      → backend/src/main/java/dev/signallab
frontend/   Next.js 15 app                         → frontend/README.md
worker/     Python media worker (yt-dlp, faster-whisper, MiniLM) behind HTTP
infra/      docker-compose.yml, Dockerfiles                → infra/README.md
```

## The pipeline

`IngestPipeline` (backend, `dev.signallab.ingest`) runs each job on a virtual thread:

`transcribe (worker) → notes (LLM) → embed (worker) → store`, with failures reported as `{code, message}` the UI shows next to a retry button.

- **Provider detection:** Ollama if reachable with the model pulled → Anthropic → OpenAI (only with API keys) → keyword notes, flagged *degraded* in the UI. The script writer uses the same order and falls back to a starter template.
- **Tolerant parsing:** model answers are read as the first JSON object, with code fences and trailing commas cleaned up.
- **Safe finish:** each job gets a one-time token (stored hashed) that's cleared when the job ends, so a job the timeout sweeper already failed can't be overwritten by a late result.
- **Why a worker sidecar:** yt-dlp/Whisper/MiniLM need Python and torch; the backend calls them over HTTP.

## API

All endpoints except auth need `Authorization: Bearer <access token>`. Errors are `application/problem+json` with a stable `code`.

| Method | Path | |
|---|---|---|
| `POST` | `/api/auth/register` · `/login` | → `{accessToken, expiresAt, user}` + httpOnly `sl_refresh` cookie |
| `POST` | `/api/auth/refresh` · `/logout` | rotate / revoke the refresh cookie |
| `GET` | `/api/auth/me` | current user |
| `POST` | `/api/reels` | `{url}` → `202 {id, status, duplicate}`; starts the background job |
| `GET` | `/api/reels` · `/api/reels/{id}` | list · detail (extraction, transcript, related nodes) |
| `POST` | `/api/reels/text` | `{title?, text}` → same pipeline for pasted notes (no download) |
| `POST` | `/api/scripts` | `{nodeIds[1-5], title?, angle?}` → `201` script (LLM; starter template without one) |
| `GET` · `PUT` · `DELETE` | `/api/scripts` · `/api/scripts/{id}` | list · get · edit `{title, body}` · delete |
| `GET` | `/api/scripts/{id}/download` | the script as a `.txt` file |
| `PATCH` · `DELETE` | `/api/reels/{id}` | rename · delete |
| `POST` | `/api/reels/{id}/retry` | re-run a failed/finished reel |
| `GET` | `/api/jobs` | in-flight reels + recent failures |
| `GET` | `/api/nodes/{id}` · `/recap.md` · `DELETE` | any node kind; one-page Markdown recap |
| `GET` | `/api/graph?threshold=&maxNeighbors=` | nodes, links (`similar` · `has_topic`), clusters |
| `GET` | `/api/search?q=&k=` | semantic search (pgvector cosine) |
| `POST` | `/api/import/github` | `{username}` → embed + upsert that user's public stars |
| `GET` · `PATCH` | `/api/settings/profile` | display name |
| `*` | `/api/settings/api-keys` | **501 Not Implemented** (reserved) |

### Auth design

- **Access token:** HS256 JWT, 15 min, returned in the body and kept **only in memory** by the SPA.
- **Refresh token:** 256-bit random, **sha-256 hashed at rest**, sent as an `httpOnly; SameSite=Lax` cookie through the same-origin `/api` rewrite, **rotated on every use**.
- **Reuse detection:** replaying a rotated token revokes every session for that user — except within a 15 s grace window, which is treated as a benign multi-tab race (`refresh_race`, retried by the client).
- **Isolation:** every query is scoped by the JWT subject; another user's IDs are indistinguishable from missing ones (`404`).

## Local development (without containers for the app)

```bash
docker compose up -d postgres worker            # infra only
cd backend && ./gradlew bootRun                 # :8080 (reads DATABASE_URL etc. from env; see .env.example)
cd frontend && npm install && npm run dev       # :3000, proxies /api to :8080
```

When the backend runs on the host it reaches Ollama at `http://localhost:11434` and the worker at `http://localhost:8001` (the defaults).

## Tests & CI

```bash
cd backend && ./gradlew build          # spotless + JUnit tests on a real pgvector container (Testcontainers)
cd frontend && npm run lint && npm run build
cd worker && pytest -q                 # worker unit tests (no models needed)
```

Backend tests cover: register/login/refresh rotation/reuse detection/logout, problem+json validation errors, 401s, the ingest flow (job → stored embedding → graph → recap), single-use job tokens, YouTube/TikTok/pasted-text input, the pipeline's LLM, no-LLM and failure paths, notes parsing, video scripts (LLM draft, template fallback, edit, download), cross-user isolation, and the 501 stub. GitHub Actions runs all three suites on every push and PR.

## What's live vs stubbed

**Live, verified end to end** (both host-run and fully containerized): auth with rotating refresh cookies → add reel → background job (yt-dlp → Whisper → Ollama → MiniLM) → pgvector → 3D graph → click → recap sheet; failure and no-LLM branches; GitHub star import; ⌘K semantic search; topic hubs + clusters; settings/profile; recap.md download.

**Stubbed / not yet:**

- [ ] `/api/settings/api-keys` → **501** (personal access tokens, per-user LLM keys)
- [ ] Running extracted code in a sandbox (snippets are shown with copy; no ▶ Run yet)
- [ ] Live progress per pipeline stage (the UI shows "processing" until the job ends)
- [ ] Reading-list import (dropped from the API in this rewrite)
- [ ] Email verification / password reset, rate limiting
- [ ] ANN index (HNSW) — exact per-user scans are fine at personal scale
- [ ] Clusters-over-time slider

## Configuration

Everything lives in [`.env.example`](.env.example) with comments. The ones you'll actually touch:

| Variable | Default | |
|---|---|---|
| `JWT_SECRET` | — | **required**, ≥ 32 bytes |
| `OLLAMA_URL` / `OLLAMA_MODEL` | `host.docker.internal:11434` / `llama3.1:8b` | native Ollama on the host |
| `ANTHROPIC_API_KEY` / `OPENAI_API_KEY` | — | cloud fallback when Ollama isn't reachable |
| `OLLAMA_VISION_MODEL` / `VISION_BUDGET` / `VISION_FRAMES` | `qwen3-vl:4b` / `8m` / `8` | the picture model, its time limit per video, and how many pictures are taken |
| `LLM_PROVIDER` | `auto` | force `ollama` · `anthropic` · `openai` (anything else = no LLM) |
| `YTDLP_COOKIES_FILE` | — | `/secrets/cookies.txt` for Instagram |
| `WHISPER_MODEL` | `small` | `tiny` → `large-v3` |
| `GITHUB_TOKEN` | — | lifts the 60 req/h GitHub limit |
| `POSTGRES_PORT` | `5433` | host port (avoids clashing with a native Postgres on 5432) |

## Troubleshooting

- **"The media worker could not be reached"** — the worker was still starting; hit retry. Check `docker compose logs worker`.
- **Reels fail with "logged-in session"** — set `YTDLP_COOKIES_FILE` (see above).
- **Recaps marked "degraded"** — no LLM was reachable from the backend container. With native Ollama, make sure it listens on all interfaces (`OLLAMA_HOST=0.0.0.0`).
- **Docker build fails with `invalid file request` on Windows** — the repo is in a OneDrive-synced folder and some files are cloud placeholders. Mark the folder "Always keep on this device" or clone outside OneDrive.

## Why I built this

I save a ridiculous number of tech reels, star repos I never open again, and keep a reading list that only grows. It all *feels* like learning, but mostly it's hoarding — and none of it talks to each other. SignalLab turns that pile into something I can use: every saved video becomes a searchable recap with the code pulled out, a few of them become my next video script, and the 3D map shows me, without flattery, which topics I keep coming back to. It's also a deliberate tour of the stack I work in — Spring Boot and Postgres doing the serious parts and running the pipeline, local LLMs and embeddings doing the thinking, and real-time 3D on the web making it worth opening.

## License

MIT

# AGENTS.md

Guidance for coding agents working in `ressit`.

## Project Overview

`ressit` is a Clojure/Leiningen RSS aggregator web application using:
- **Web / Routing:** Ring (`ring-defaults`, `ring-json`), Compojure, `lein-ring 0.12.5`
- **HTML / Frontend:** Hiccup 2, Pico CSS (CDN), Font Awesome (CDN), Datastar `v1.0.5` (CDN), local `/js/fingerprint.js`
- **RSS ingestion:** `prolefeed 0.1-SNAPSHOT` (ROME `HttpURLFeedFetcher`) + `clojure.core.async` hourly scheduler
- **Database:** PostgreSQL 15 (via `docker-compose.yml`), `pg2-core`, and `automigrate` for schema migrations
- **Clojure version:** `1.10.0` (defined in `project.clj`)

## Repository Map

| Path | Purpose |
| --- | --- |
| `project.clj` | Leiningen config, dependencies, `:ring` handler/init/destroy/nREPL settings, `:migrations` alias |
| `Makefile` | Dev workflow targets: `docker-start`, `create-migration`, `migrate`, `dev`, `repl` |
| `mise.toml` | Local env (`RESSIT_DB_PASSWORD = "password"`) |
| `docker-compose.yml` | Local Postgres 15 service (`ressit` DB on `localhost:5432`) |
| `src/ressit/handler.clj` | Ring app, Compojure `app-routes` (HTML/CSRF via `site-defaults`) and `/api/*` routes (`api-defaults`) |
| `src/ressit/views.clj` | Hiccup 2 templates for `/`, `/rss/:name`, `/admin/rss/new`, and feed preview |
| `src/ressit/crawler.clj` | Feed normalization (`fix-contents`), incremental entry saving (`store-newer-entries`, `start-consuming-feeds`), and `core.async` scheduler (`start-scheduler!`, `stop-scheduler!`) |
| `src/ressit/db.clj` | `pg2-core` queries against `feed`, `entry`, and `users` |
| `src/ressit/user.clj` | Fingerprint-based user lookup/creation |
| `resources/db/models.edn` | Schema source of truth for `automigrate` |
| `resources/db/migrations/` | Generated EDN migrations |
| `resources/db/function.sql` | Standalone PL/pgSQL helper (`numeric_to_bit`) |
| `resources/public/js/fingerprint.js` | Browser fingerprinting script |
| `test/ressit/crawler_test.clj` | Unit tests for crawler logic and `core.async` scheduler |
| `test/ressit/handler_test.clj` | Outdated Compojure template test (expects `"Hello World"` on `GET /`) |

## Environment & Database Setup

- `ressit.db/config` reads `(System/getenv "RESSIT_DB_PASSWORD")` **at namespace load time**. Always ensure `RESSIT_DB_PASSWORD` is exported (default local value: `password`, matching `Makefile`, `mise.toml`, and `docker-compose.yml`).
- Common commands:
  ```bash
  make docker-start       # Start Postgres 15 container
  make create-migration   # Generate migration from resources/db/models.edn
  make migrate            # Start DB, generate migration if changed, apply migrations
  ```

## Detecting & Starting an nREPL

### Important: How This Project Uses nREPL
- The user runs `make dev`, which executes `RESSIT_DB_PASSWORD=password lein ring server-headless`.
- `project.clj` sets:
  ```clojure
  :ring {:handler ressit.handler/app
         :init ressit.crawler/start-scheduler!
         :destroy ressit.crawler/stop-scheduler!
         :nrepl {:start? true}}
  ```
- `lein-ring 0.12.5` injects legacy `org.clojure/tools.nrepl "0.2.3"`, binds a random ephemeral port, writes the port to **both** `.nrepl-port` and `target/repl-port` (with `.deleteOnExit`), and invokes `:init`/`:destroy` automatically on startup/shutdown.
- **Gotcha:** Do **not** blindly trust `.nrepl-port`! It may be stale or belong to a **Babashka** nREPL (`bb nrepl-server`) started by an editor or tool in this repo, and other Java nREPL processes on the host may belong to different projects.

### 1. Detect a Live `ressit` JVM nREPL

Run this check before starting a new REPL:

```bash
for f in .nrepl-port target/repl-port; do
  [ -f "$f" ] || continue
  port=$(tr -d '[:space:]' < "$f")
  echo "=== $f -> port $port ==="
  line=$(ss -tlnp "sport = :$port" 2>/dev/null | tail -n +2)
  if [ -z "$line" ]; then
    echo "NOT LISTENING (stale port file)"
    continue
  fi
  echo "$line"
  pid=$(echo "$line" | sed -n 's/.*pid=\([0-9]*\).*/\1/p' | head -n1)
  if [ -n "$pid" ]; then
    ps -o pid,args -p "$pid"
  fi
done
```

What to look for:
- **`bb nrepl-server ...`** → Babashka REPL (cannot load `ressit` JVM deps like `pg2-core` or `prolefeed`). Ignore it.
- **`java ...`** with `ressit` in its classpath (or spawned by `lein ring server-headless` / `lein repl :headless` in this repo) → Valid `ressit` JVM nREPL!
- You can double-check by evaluating `(do (require 'ressit.handler) {:bb (System/getProperty "babashka.version") :clj (clojure-version)})` over nREPL — `:bb` must be `nil`.

### 2. Start One If None Is Running

Choose the mode that matches what you need:

- **Full server + nREPL + hourly crawler scheduler (same as `make dev`):**
  ```bash
  make dev
  # equivalent to: make docker-start && RESSIT_DB_PASSWORD=password lein ring server-headless
  ```
  Wait until stdout prints `Started nREPL server on port <PORT>` and `target/repl-port` / `.nrepl-port` are updated.

- **Lightweight headless nREPL only (no HTTP port, does NOT auto-run `:ring :init`):**
  ```bash
  make docker-start
  RESSIT_DB_PASSWORD=password lein repl :headless
  ```
  If an editor's `bb nrepl-server` is currently using `.nrepl-port` and you don't want to clobber it, pass an explicit port (`:port 0` still overwrites `.nrepl-port`, whereas you can inspect `target/repl-port` or track your spawned process's stdout port).

### 3. Evaluate Code Against the nREPL

External CLI wrappers (`clj-nrepl-eval`, `rep`) may not be installed. You can use `lein repl :connect <port>` interactively or this self-contained `python3` bencode client (works with both `tools.nrepl 0.2.3` and modern `nrepl`):

```bash
python3 - <PORT> '(ressit.crawler/start-consuming-feeds)' <<'EOF'
import socket, sys, uuid

def bencode(x):
    if isinstance(x, int): return f"i{x}e".encode()
    if isinstance(x, str): b = x.encode(); return f"{len(b)}:".encode() + b
    if isinstance(x, bytes): return f"{len(x)}:".encode() + x
    if isinstance(x, list): return b"l" + b"".join(bencode(i) for i in x) + b"e"
    if isinstance(x, dict):
        return b"d" + b"".join(bencode(k) + bencode(v) for k, v in sorted(x.items())) + b"e"

def bdecode(data, i=0):
    c = data[i:i+1]
    if c == b"i":
        j = data.index(b"e", i); return int(data[i+1:j]), j+1
    if c == b"l":
        out, i = [], i+1
        while data[i:i+1] != b"e":
            v, i = bdecode(data, i); out.append(v)
        return out, i+1
    if c == b"d":
        out, i = {}, i+1
        while data[i:i+1] != b"e":
            k, i = bdecode(data, i); v, i = bdecode(data, i)
            out[k.decode() if isinstance(k, bytes) else k] = v
        return out, i+1
    j = data.index(b":", i); n = int(data[i:j])
    return data[j+1:j+1+n], j+1+n

port, code = int(sys.argv[1]), sys.argv[2]
with socket.create_connection(("127.0.0.1", port), timeout=120) as s:
    s.sendall(bencode({"op": "eval", "code": code, "id": str(uuid.uuid4())}))
    buf = b""
    while True:
        chunk = s.recv(65536)
        if not chunk: break
        buf += chunk
        while buf:
            try: msg, idx = bdecode(buf)
            except (ValueError, IndexError): break
            buf = buf[idx:]
            for key in ("out", "err", "value", "ex"):
                if key in msg:
                    print(msg[key].decode(errors="replace"), end="" if key in ("out", "err") else "\n")
            if "status" in msg and b"done" in msg["status"]:
                sys.exit(0)
EOF
```

## Crawler & Scheduler

- `ressit.crawler/store-newer-entries` compares `(.toInstant (:publishedDate entry))` against `(.toInstant last_published)` (`java.time.Instant` — avoids mixing `Date/.getTime` milliseconds with `OffsetDateTime/.toEpochSecond` seconds), deduplicates repeated `:link` entries within a single feed fetch (observed in BBC News - Science), and skips entries with `nil` `:publishedDate`.
- `ressit.crawler/start-scheduler!` starts a `core.async` `go-loop` that runs `start-consuming-feeds` immediately inside `async/thread` (so HTTP/DB I/O never blocks the go-block thread pool), then waits on `(async/alts! [stop-ch (async/timeout interval-ms)])` (default 1 hour).
- Call `(ressit.crawler/stop-scheduler!)` to shut it down immediately. Calling `start-scheduler!` replaces any previously running loop cleanly.
- `start-scheduler!` / `stop-scheduler!` are wired to `:ring :init` / `:ring :destroy` in `project.clj`.
- Note: `entry` has no database-level unique constraint on `(feed_id, link)`; deduplication relies on the `published_at > last_published` check.

## Testing

```bash
RESSIT_DB_PASSWORD=password lein test ressit.crawler-test
```

- `test/ressit/crawler_test.clj` runs offline without Postgres.
- `test/ressit/handler_test.clj` is still the default Compojure template test (`"Hello World"`) and hits Postgres via `GET /`; it is currently expected to fail.

## Known Quirks & Gotchas

- `src/ressit/db.clj`:
  - Uses `pg/with-pool` per query (creates/destroys a pool on every DB call).
  - `insert-user` has a SQL syntax bug on conflict: missing `set` in `on conflict (fingerprint) do update fingerprint=EXCLUDED.fingerprint`.
  - `get-entries` filters `where published_at >= date_trunc('day', now())`, so `/` only shows entries published today (UTC).
  - `save-entry` initializes `viewmap` to `repeat('0', 1024)::varbit`, and `view-entry!` calls `set_bit(e.viewmap, userid.id, 1)`.
- `src/ressit/handler.clj`:
  - `POST /api/login` returns `(rresp/response {:status 400 ...})` on missing fingerprint (HTTP 200 wrapping a map).
  - `GET /go` returns `nil` when `fp` is blank.
  - Non-API `POST` routes enforce CSRF anti-forgery tokens via `ring.middleware.defaults/site-defaults`.
- `src/ressit/views.clj`:
  - Viewport meta tag has a typo: `iniital-scale=1`.
  - Datastar JS is loaded from CDN `v1.0.5`; `dev.data-star.clojure/*` dependencies in `project.clj` are currently unused.
- `prolefeed 0.1-SNAPSHOT`:
  - `convert-feed` returns `:entries` as a lazy sequence (so `(seq? (:entries feed))` is `true`).
  - `HttpURLFeedFetcher` uses an in-memory `HashMapFeedInfoCache` for HTTP conditional caching.

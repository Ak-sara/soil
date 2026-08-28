# Soil — Implementation Plan

**Status:** Phase 0 done · Phase 3a (httpd + WebDAV) done · Phase 1 partial
(pull-to-refresh + HTML Mission Control) · `Soil.fs` + SAF DocumentsProvider done ·
SSH deprioritised (see §11)
**Platform:** Android only (v1)
**Last updated:** 2026-08-28

Build: `JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home" ./gradlew :app:assembleDebug`
→ `app/build/outputs/apk/debug/app-debug.apk`. Toolchain: AGP 8.11.2, Gradle 8.13,
Kotlin 1.9.24, **compileSdk 35, targetSdk 35, minSdk 26** (Play-ready).
Debug app id: `com.aksara.soil.debug`.

Permissions (all normal/safe, Play-friendly): `INTERNET`, `FOREGROUND_SERVICE`,
`FOREGROUND_SERVICE_SPECIAL_USE`, `POST_NOTIFICATIONS`. No storage permissions —
file access is SAF + the app's own private webroot. FGS type is `specialUse`
(with a declared subtype string) because Android 15 caps `dataSync` at 6h/24h.

**Production file access (no dev mode / adb):** WebDAV or SFTP over the LAN ·
`DocumentsProvider` → "Soil" shows in the system file picker and SAF file
managers (browse/open/create/delete/rename the webroot, zero permissions) ·
the editor Plant via `Soil.fs` · in-app GitHub installer. `dev-sync.sh --adb`
is debug-only; its `<ip:port>` mode is not.

Verified: launcher lists Plants from `soil.json` + covers · `target="_blank"`
opens a Plant full-screen · `window.close()` returns to launcher ·
`origin: https://localhost`, `isSecureContext === true`, `crypto.subtle` and the
service-worker API both available · immersive full-screen (status + nav bars
hidden, transient-on-swipe) via `WindowInsetsControllerCompat`.

Phase 0 fixes worth remembering:
- Path guard must canonicalise the webroot up front and allow `file == webRoot`
  (the root request resolves to the webroot dir itself, which is not
  `startsWith(webRoot + "/")`).
- The `window.Soil` shim must be installed with
  `WebViewCompat.addDocumentStartJavaScript`, not `onPageStarted/Finished` —
  the latter runs after the page's own inline scripts.

See [readme.md](readme.md) for the vision. This document is the working architecture and build plan.

---

## 1. Concept recap

Soil is a local web host on Android. Users "install" apps — **Plants** — by adding a
directory under a webroot (`var/www/`-style). Each Plant is a web app (vanilla
HTML/JS/CSS, or any JS framework that builds to static files). Soil renders a
**launcher** (the root `index.html`) that lists every Plant subdirectory using its
`cover.png` and `readme.md`. Files are managed over SSH/SFTP and WebDAV. Native
device capabilities (serial, clipboard, camera, location) are bridged into Plants.

```
Soil  = Host / Emulation Station / hypervisor      -> the Android app + native services
Plant = App  / MAME ROM         / virtual machine  -> a directory under webroot/
```

---

## 2. Architecture decisions

### 2.1 No Capacitor — bare Kotlin shell

Capacitor is built around a single WebView plus its own JS bridge. Soil needs a
custom multi-window shell where each Plant is its own top-level WebView. Capacitor
fights that. Instead:

- Bare Kotlin Android app, single `Activity`.
- A `FrameLayout` container holding a stack of full-screen `WebView` instances.
- Android platform APIs (camera, geolocation, USB, clipboard) called directly.

Estimated shell core: ~600–900 lines Kotlin (window stack + request interceptor +
bridge class).

### 2.2 Plants are full-screen windows, not browser tabs

- **No chrome.** No tab strip, no address bar. A Plant fills the screen. An empty
  `<body>` shows a blank full-screen page — by design.
- Bottom of the stack is the **launcher** WebView, loading `https://localhost/`
  (→ `webroot/index.html`). It is never destroyed.
- Opening a Plant:
  `<a href="editor/index.html" target="_blank">` or `window.open(...)`
  → `WebChromeClient.onCreateWindow`
  → shell pushes a new full-screen WebView loading that href.
- Closing a Plant:
  `window.close()` → `WebChromeClient.onCloseWindow`
  → shell destroys the top WebView, revealing what is beneath.
- **Android back button = minimize**: hide the WebView but keep it attached and
  running behind the launcher. Re-tapping the Plant's icon reveals the same
  instance with its last state intact ("leave it minimized, click to continue").
- **3-finger swipe-up = Mission Control** (macOS-style): the shell's root
  `ViewGroup` overrides `onInterceptTouchEvent`; a 3-pointer upward swipe is
  stolen from the WebView and opens an overlay showing a card per live Plant
  (active + minimized). Tap a card to focus it; swipe a card away to close
  (destroy) it. Each WebView is snapshotted to a `Bitmap` on minimize for its
  card image.
  - Disable WebView built-in zoom (`setSupportZoom(false)`) so 3-finger
    multitouch does not conflict with pinch-zoom.
  - Minor risk: some OEM skins bind system 3-finger gestures. 3-finger *up* is
    usually free (screenshot is typically 3-finger *down*).

### 2.3 "Feels multi-threaded" — and the honest limit

Minimized Plants stay attached to the view hierarchy, so their JS timers keep
running behind the launcher. This gives a concurrent feel.

**Limit:** Android runs *one shared renderer process* for all of an app's
WebViews. It is cooperative concurrency, not parallelism — a Plant doing heavy
synchronous JS can jank another. Acceptable for v1. Escape hatch later: move
heavy Plants to a separate `:sandboxed` process WebView.

### 2.4 Request serving

- One shared `WebViewClient.shouldInterceptRequest`:
  `https://localhost/<path>` → `webroot/<path>`; a directory resolves to its
  `index.html`; MIME by file extension; HTTP Range requests honored for media.
- The `https` scheme makes every Plant a **secure context** → service workers,
  `crypto.subtle`, `getUserMedia` work with no certificate.
- **Single shared origin** for v1, so relative links (`href="editor/index.html"`)
  work exactly as written.
- **SPA fallback:** if a path under `/<plant>/` does not resolve to a file, serve
  `/<plant>/index.html` (or `200.html`). Required for client-side routers —
  SvelteKit SPA mode, React Router, Vue Router.
- Web Serial API is **not** available in Android WebView regardless — hardware
  access always goes through the native bridge.

### 2.6 What Plants can be built with

Anything that builds to static files and runs client-side.

| Stack | Works? | Notes |
|---|---|---|
| Vanilla HTML/JS/CSS | yes | The baseline. |
| Svelte (Vite SPA) | yes | `npm run build` → static folder → drop in `webroot/<name>/`. |
| SvelteKit + `adapter-static` | yes | Prerendered, or SPA mode (`ssr = false`). Needs the SPA fallback above. |
| React / Vue / Solid / etc. SPA | yes | Same as Svelte — static build + SPA fallback. |
| SvelteKit with SSR / `+server` / form actions | no | Needs a Node server that does not exist here. |
| **Hono** backend | yes, via service worker | Use the `hono/service-worker` adapter. The Plant registers a SW scoped to its own directory; the SW intercepts `fetch` and runs Hono routes in-page. Works because Soil serves over `https://localhost` (secure context). Each Plant gets its own scoped SW, so `/editor/api/*` and `/game/api/*` do not collide. The native `httpd` toggle is Kotlin, not a JS runtime, so it cannot host Hono directly — the SW is the path, and it keeps working when `httpd` is off. |

A Plant can be a full Svelte frontend + Hono backend, both shipped as static
files, both running client-side.

### 2.5 Storage isolation — known wrinkle

All Plants share `https://localhost`, so `localStorage` / IndexedDB / cookies are
shared between them. Deferred fix: serve each Plant from its own subdomain
(`editor.localhost`, `game.localhost`) via the interceptor, giving real
per-Plant origins. Not in v1; note it so nothing depends on shared storage.

---

## 3. `window.Soil` bridge API

Injected into every WebView via `WebViewCompat.addDocumentStartJavaScript` (runs
before page scripts) with an `onPageFinished` fallback shim.

### Shipped

| Namespace | Methods | Notes |
|---|---|---|
| `Soil` | `version()`, `close()`, `readText(path)` | `window.close()` is remapped onto the window stack. |
| `Soil` | `pullToRefresh(bool)`, `hotReload(bool)` | Per-Plant: games disable pull-to-refresh; the editor disables hot reload. |
| `Soil.fs` | `read`, `readBytes`, `write`, `writeBytes`, `list`, `mkdir`, `remove`, `rename`, `exists`, `stat` | Scoped to `webroot/`, path-traversal guarded. `write*` create parent dirs. Mutations return `{ok}` / `{error}`. |
| `Soil.mission` | `data()`, `select(id)`, `close(id)`, `dismiss()` | Drives `webroot/.mission/` (the Mission Control overlay). |
| `Soil.server` | `status()`, `start(kind)`, `stop(kind)`, `configure({port,user,password})` | `kind` = `"httpd"`. Used by the `settings` Plant. |
| `Soil` | `listPlants()` | Parsed `soil.json` + cover + `hasReadme` per non-dot subdir. |

Also: a **SAF `DocumentsProvider`** exposes `webroot/` as "Soil" in the system
file picker / SAF file managers — browse/open/create/delete/rename, no bridge,
no permissions. Verified on device.

### Planned

`Soil.serial` (USB, ESP32/Arduino) · `Soil.clipboard` · `Soil.camera` ·
`Soil.location` · `Soil.saveAs` / `Soil.openFile` (SAF export/import picker).

**Consent (TODO):** `Soil.fs` is currently open to every Plant. Gate writes on a
`soil.json` `"permissions": ["fs"]` declaration before wider release.

---

## 4. Plant format

A Plant is a directory under `webroot/`:

```
webroot/
  index.html            <- the launcher (itself a Plant)
  editor/
    index.html          <- entry point (required)
    cover.png           <- launcher tile (recommended, square)
    readme.md           <- description shown in launcher (recommended)
    soil.json           <- manifest (optional)
    ...assets
```

### `soil.json`

```json
{
  "name": "Code Editor",
  "id": "editor",
  "version": "1.0.0",
  "description": "Edit and create Plants on-device",
  "category": "tools",
  "entry": "index.html",
  "permissions": ["fs", "serial"],
  "author": "…",
  "source": "https://github.com/…"
}
```

Missing `soil.json` → shell infers `name` from directory, `entry` = `index.html`,
no permissions.

---

## 5. Bundled Plants

Shipped in the APK's initial `webroot/`, all removable by deleting the directory.

- **launcher** — root `index.html`. Grid of Plant tiles from `Soil.plants.list()`.
  Renders `cover.png`, `readme.md` as description. Opens Plants with
  `target="_blank"`.
- **editor** — CodeMirror 6 (lighter than Monaco on mobile). File tree over
  `Soil.fs`, create/edit/delete files, make a new Plant directory from a
  template. Phase 4: serial monitor panel via `Soil.serial`.
- **demo** — a small game or graphics demo proving the vanilla-JS + secure-context
  story.

---

## 6. Server toggles

Native Kotlin services, **all off by default**. Any one active → a foreground
service with a persistent notification (Android will kill background sockets
otherwise). Battery cost is real; that is the price of the servers being real.

| Toggle | Impl | Purpose |
|---|---|---|
| `httpd` | NanoHTTPD or Ktor embedded, binds `0.0.0.0:<port>` | LAN access: `http://<phone-ip>:<port>/`. Serves `webroot/`. Optional self-signed HTTPS — show the user the cert fingerprint. |
| `sshd` | Apache MINA SSHD | SSH shell + SFTP subsystem, rooted at `webroot/`. Password or public-key auth, configured in shell UI. |
| `webdav` | Handler on the `httpd` port (or a second port) | Mount `webroot/` from a PC file manager. |

Shell UI (plain HTML page in the shell, or a native settings screen): per-toggle
on/off, port, credentials, current LAN URL, QR code for the URL.

---

## 7. GitHub install

- Whole repo: download
  `https://api.github.com/repos/{owner}/{repo}/tarball/{ref}`, extract into
  `webroot/<repo-or-chosen-name>/`.
- Subdirectory: Git Trees API to list, fetch raw files, or "download whole repo,
  pick the subdir to keep."
- Uninstall: delete the directory (`Soil.plants.uninstall` / SFTP / file manager).
- Later: a curated `soil-registry` JSON of known-good Plants.

---

## 8. Desktop companion — deferred, and smaller than "a Rust app"

Mounting the webroot over WebDAV already covers desktop **file** editing
(Zed / VS Code / VSCodium open the OS-mounted volume as a plain folder). The
companion is now only about **clipboard snippets** — copy a token/URL/line on the
desktop, paste it into a Plant field on the phone. That does not need a Rust
binary: it is the beacon WebSocket (3c) + a `Soil.clipboard` bridge + a ~30-line
desktop script (menu-bar app, Raycast script, whatever). Build it only once the
editor Plant exists and the friction is real.

---

## 9. Roadmap

| Phase | Deliverable | Done when |
|---|---|---|
| **0 — Shell** ✅ built | Kotlin Activity + WebView stack; `shouldInterceptRequest` serving `webroot/`; launcher loads root `index.html`; a hardcoded `<a target="_blank">` opens a Plant full-screen; `window.close()` returns to launcher. | You can tap a link and land in a blank/real Plant, then close back to the launcher. |
| **1 — Windowing + bridge** | Minimize / resume; 3-finger Mission Control overlay with per-Plant snapshot cards; SPA fallback in the interceptor; `window.Soil` with `fs` and `plants.list()`; launcher renders its grid dynamically from `cover.png` / `readme.md`. | Launcher is data-driven; Plants suspend and resume with state; 3-finger up switches between them; a SvelteKit SPA Plant routes correctly. |
| &nbsp;&nbsp;1a ✅ | `ShellContainer` claims any 3-finger gesture before the WebView (no more pinch-zoom) and fires on a 3-finger swipe-up → `MissionControl` overlay: snapshot card per window, tap to switch, × to close. Each window wrapped in `SwipeRefreshLayout` → **pull-down reloads the Plant**. Snapshot taken when a window leaves the top (still on screen). | ✅ pull-to-refresh resets a Plant's JS (verified). 3-finger gesture needs on-device testing (can't inject multitouch via adb). |
| &nbsp;&nbsp;1b — remaining | A real "minimize" path (today: back = close; use Mission Control → tap launcher card to keep a Plant alive). `Soil.fs` write methods. Auto-reload via a native `FileObserver` on the webroot. | |
| **2 — Author on-device** | Bundled CodeMirror 6 editor Plant (create/edit Plants); GitHub tarball installer; delete-to-uninstall. | You can install a Plant from GitHub and hand-write another on the phone. |
| **3 — Servers** | `httpd` + `sshd`/SFTP + `webdav` toggles with foreground service; shell settings UI. | A PC on the same Wi-Fi opens a Plant in a browser and edits files over SFTP. |
| &nbsp;&nbsp;3a — httpd + WebDAV ✅ | NanoHTTPD on `0.0.0.0:<port>` serving webroot + WebDAV (PROPFIND/PUT/DELETE/MKCOL/MOVE/COPY/LOCK) + optional Basic auth · `SoilService` foreground service (`dataSync`) · `Soil.server.{status,start,stop,configure}` bridge · `settings` Plant UI showing the live LAN URL. | ✅ From the Mac: GET launcher + Plants, `OPTIONS`→`DAV: 1, 2`, `PUT`→201 (lands in webroot), `MKCOL`/`MOVE`/`DELETE` pass. |
| &nbsp;&nbsp;3b — SSH / SFTP | Apache MINA SSHD rooted at webroot, password + public-key auth; wire into the `settings` Plant. | VS Code Remote-SSH / `sshfs` / Cyberduck edits Plants. |
| &nbsp;&nbsp;3c — Beacon | WebSocket endpoint on the httpd port for the Rust companion. | Companion pairs and round-trips a message. |
| **4 — Capabilities** | `Soil.serial` + serial monitor in the editor; then `clipboard`, `camera`, `location`; `soil.json` consent flow. | A Plant reads/writes an ESP32 over USB with a consent prompt. |
| **5 — Companion + release** | Rust desktop clipboard-sync app; APK packaging; F-Droid listing. | Clipboard syncs phone↔PC; installable build published. |

---

## 10. SSR / server-side Plants (post-v1)

v1 supports static + client-side only (see §2.6). Supporting Plants that run
server code per request (SvelteKit SSR, `+server.js`, `load` server functions,
form actions) needs the following. **Not in v1.**

Why it is not free today:

- No JS server runtime in the shell.
- `WebResourceRequest` in `shouldInterceptRequest` **cannot read POST/PUT
  bodies**, so form actions and API POSTs cannot go through the static
  interceptor.

### Requirements

1. **A JS server runtime**, chosen per Plant:

   | Engine | Size | Model | Gets you |
   |---|---|---|---|
   | Service Worker (already in WebView) | 0 MB | web-standard `fetch` handler | SvelteKit via `adapter-cloudflare` (edge). No Node APIs, no `fs`, evicted aggressively, one bundled file, cannot reliably serve its own first load. |
   | QuickJS embedded | ~1–2 MB native | edge `fetch` model, Soil-supervised | As above but Soil controls lifecycle and serves the first request. Needs polyfills: `fetch`, `URL`, streams, WebCrypto. |
   | nodejs-mobile | ~30–40 MB per ABI | real Node | `adapter-node`, `fs`, `http`, pure-JS npm packages. No native addons unless cross-compiled. ~20–50 MB RAM per running Plant. |

2. **A loopback HTTP server in front of the runtime.** Bind the `httpd` service
   to `127.0.0.1`, point the Plant's WebView at `http://<plant>.localhost:<port>/`,
   proxy each request to the runtime. Restores full request/response fidelity
   including bodies. **⇒ SSR Plants require the local HTTP server running**
   (loopback is enough; LAN exposure stays a separate toggle).

3. **Per-Plant runtime supervision** — spawn on first request, idle-timeout
   shutdown, cap on concurrent runtimes, per-Plant memory budget.

4. **Sandbox** — runtime `fs` scoped to the Plant directory; no ambient network
   without a permission; explicit env-var whitelist.

5. **Build contract** — `soil.json` gains `"runtime": "static" | "edge" | "node"`
   and `"server": "<entry>"`. A thin `adapter-soil` (wrapping adapter-cloudflare
   or adapter-node) so `npm run build` emits a Soil-ready bundle. Until it
   exists: `adapter-cloudflare` for edge, `adapter-node` for node.

6. **Env / secrets delivery** — settings UI, or a non-served `.env` in the Plant
   directory.

7. **Persistence (optional)** — Soil-provided SQLite over a `Soil.sql` bridge, or
   `sql.js` (WASM) inside the runtime. `better-sqlite3` will not load under
   nodejs-mobile without cross-compiling.

### Recommendation

Support the **edge `fetch`-handler model** (Service Worker, or QuickJS for
first-paint) as the real path — it already covers SvelteKit SSR, `+server`,
`load`, and form actions. Make full **Node** an optional downloadable module, not
part of the base APK.

---

## 11. Open questions

- **Min Android version?** USB host, foreground-service rules, and WebView
  features vary. Proposal: API 26 (Android 8) floor.
- **3-finger Mission Control** — built (`ShellContainer` intercepts before the
  WebView). Confirm the gesture feels right on device and doesn't fight OEM
  system gestures; if it does, add an edge-swipe or on-screen fallback.
- **Mission Control cards** — using a `Bitmap` snapshot captured when a window
  leaves the top. Windows that never left the top show a placeholder — good
  enough, revisit if it looks bad.
- **Minimize vs close** — back currently *closes* the top Plant. Real minimize
  path today is Mission Control → tap the launcher card. Decide whether back
  should minimize instead, and whether the launcher's back exits or no-ops.
- **SSH / SFTP (3b)** — deprioritised. WebDAV covers desktop file editing; SSH
  is only worth it for a device shell / `git` in the webroot / VS Code
  Remote-SSH. Add on demand.
- **Live reload** ✅ — pull-to-refresh + a recursive `FileObserver` on the
  internal webroot that reloads the visible Plant on any file change (verified:
  a WebDAV PUT hot-reloads the launcher, no pull, no restart). Webroot stays on
  `filesDir` because inotify is reliable there and flaky on external storage.
  Desktop client: `dev-sync.sh` / Cyberduck / rclone — **not** Finder's WebDAV
  mount, which buffers writes and shows stale mtimes.
- **Server persistence** — force-stop / OS-kill stops httpd; it does not resume on
  next launch. Add: remember the running toggle and auto-start in `onCreate`.
- **Editing bundled Plants** — a `seed.version` bump overlay-copies the bundled
  `index.html` / `settings/` etc. and overwrites on-device edits to *those* files
  (user-added Plant dirs are never touched). Keep `seed.version` pinned while the
  launcher is being customised; longer term the launcher should be a normal
  replaceable Plant, not overlaid.
- **HTTPS on the LAN**: on-device self-signed cert + fingerprint display is the
  plan; is that acceptable UX, or skip HTTPS for LAN in v1?
- **Renderer process split** for heavy Plants — defer until something actually
  janks?
- **soil.json** — required eventually, or always optional?

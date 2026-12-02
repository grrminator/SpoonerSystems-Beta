# Spooner Systems for Android - port plan

Spooner Systems is by **CitizenSpooner** (https://github.com/citizenspooner/SpoonerSystems-Beta). This Android port is made with his permission (given on his stream, 2 Dec 2026). It is free and non-commercial, and it leaves his dashboard design unchanged.
Star Citizen®, its ship models, names and all other game content belong to Cloud Imperium Rights LLC and Ltd. Not affiliated with or endorsed by Cloud Imperium.

**Rule for this folder:** all Android work lives in `android/`. Nothing outside it is edited, so his files stay exactly as he publishes them and updates can be merged straight in.

---

## 1. How Spooner is built (Windows, v0.1.36)

| Part | File | What it is |
|---|---|---|
| Dashboard | `app/` (HTML, JS, CSS) + `models/`, `app/pilot/` (3D models) | The whole UI. A web page. |
| Service | `server/dash_server.pyc` (+ `telemetry_schema.bin`, `kit_map.json`, `weapon_names.json`, `pressable.json`) | Python 3.13, ~3,700 lines, 156 functions. Serves the page and the data on `http://127.0.0.1:7820`. Only the compiled file is published. |
| Windows shell | `src/SpoonerSystems.cs` -> `bin/SpoonerSystems.exe` | A WebView2 window that shows the page and handles a few "host" messages (key presses, window, clipboard, overlay). |
| Python runtime | `runtime/python/` | Embedded CPython 3.13 + grpcio 1.85.3 + protobuf 6.31.1 (Windows builds). |

### How the page talks to the service (HTTP, same origin)
- **Live data:** `GET api/stream` - Server-Sent Events. Each message is the full state snapshot as JSON.
- **GET:** `api/state`, `api/config`, `api/paths` (`?find=1`, `?check=`), `api/binds`, `api/actions`, `api/models`, `api/appver`, `api/update`, `api/report/pending`, `api/report/gamecrash`, `api/stream/health`, `api/mirror/live`, `api/mirror/watching`.
- **PUT/POST:** `api/config`, `api/telemetry/enable`, `api/binds/assign`, `api/report`, `api/report/send`, `api/report/sendgame`, `api/report/dismiss`, `api/update/check`, `api/update/install`, `api/mirror`, `api/mirror/frame`, `api/clientlog`, `api/debug/shot`.
- Online services the page calls directly: the party/friends server (`party.citizenspooner.com`) via `EventSource` and `fetch`. These work on Android unchanged.

### How the page talks to the Windows shell
`window.chrome.webview.postMessage(...)`, received in `SpoonerSystems.cs` (`WebMessageReceived`, ~line 1384). Message types:

| Type | Windows does | Android plan |
|---|---|---|
| `press` | Presses the action's keybind if Star Citizen is in front (`OnPress`) | **Send the key to the game PC through the relay** (`keys` channel). No stand-in needed. |
| `copy` | Clipboard | Android clipboard |
| `openurl` | Opens browser | Android browser intent |
| `quit`, `byedone` | Closes app | Finish activity |
| `cfg` | Saves window settings | Save to app storage |
| `lock` | Cockpit lock (cursor fence) | Ignore (no cursor) |
| `pin`, `drag`, `fill`, `popout` | Window management | Ignore / full screen |
| `keys` | Lets a text box take the keyboard | Show soft keyboard |
| `browse` | Folder picker for game folder | Not needed (game folder is the relay mirror) |
| `overlay`, `overlay-set`, `overlay-test`, `overlay-done` | Banner over the game window | Ignore (no game on this device) - optionally an Android notification |
| `update-apply` | Self-update | Disabled; updates come with new APK builds |
| `debug` | Log line | Log |
| `mirror:...` (prefix) | Pop-out mirroring | Ignore at first |

The shell also posts to the page: `host`, `popped`, `browsed`, `overlay-blocked`, and the reply to `press` (`{"type":"pressed",...}`).

### Windows-only parts of the service (8 of 156 functions)
`game_running`, `running_game_exe` (process list / process path), `process_memory`, `mem_counts`, `page_file` (memory), `fps_loop` (PresentMon), `make_report` (zips logs with a subprocess), plus `%LOCALAPPDATA%` / `%APPDATA%` paths for game crash files and EasyAntiCheat logs. Everything else is portable Python.

---

## 2. Android design

```
 Android device                                                     Game PC
 ┌───────────────────────────────────────────────────┐             ┌─────────────────────────┐
 │ WebView: his app/ page, unchanged                  │             │ SpoonerRelay (source)   │
 │   + bridge.js: window.chrome.webview -> Android    │             │  Game.log, USER.cfg,    │
 │        │ http://127.0.0.1:7820                     │             │  actionmaps.xml, state, │
 │ Python 3.13 (Chaquopy): his dash_server.pyc,      ◄├── relay ───►│  keys, gRPC 50051       │
 │   unchanged, started by android_main.py which      │   protocol  │        │                │
 │   swaps in the 8 Windows-only functions            │   (LAN)     │   Star Citizen          │
 │        │ 127.0.0.1:50051 (gRPC)   mirror folder    │             └─────────────────────────┘
 │ Relay client (Kotlin): same protocol as the        │
 │   Spooner-PC side of SpoonerRelay                  │
 └───────────────────────────────────────────────────┘
```

1. **Run his service unchanged.** Ship `dash_server.pyc` as he publishes it and run it in Chaquopy's Python 3.13. Python only loads a `.pyc` built for the same minor version, so the APK's Python must stay on **3.13** while his builds are 3.13.
2. **Adapter, not edits.** `android/python/android_main.py` imports `dash_server` and replaces the 8 Windows-only functions with Android versions before calling `main()`. These are module globals, so swapping them changes behaviour without touching his file:
   - `game_running()` -> the relay's `state` channel (game PC says whether Star Citizen runs)
   - `running_game_exe()` -> the mirror's `LIVE\Bin64\StarCitizen.exe` path while the game runs, else `None`
   - `process_memory`, `mem_counts`, `page_file` -> "not available"
   - `fps_loop` -> no-op
   - `make_report` -> zip with `zipfile` instead of a subprocess
   - environment: `SC_GAME_ROOT` = mirror folder, `SC_TELEMETRY_ADDR` = `127.0.0.1:50051`, `SPOONER_BIND` = `127.0.0.1`
3. **Relay client in Kotlin** (port of `SpoonerRelay/Sink.cs` + `FileSync.cs` + `KeyPipe`): connects to the game PC's relay with the shared token; keeps the mirror (`Game.log`, `USER.cfg`, `actionmaps.xml`, game-PC-is-master rules unchanged); listens on `127.0.0.1:50051` and tunnels gRPC; carries `state` and `keys`.
4. **WebView host bridge** (`bridge.js`, injected before the page loads): defines `window.chrome.webview.postMessage/addEventListener` and forwards to Kotlin through a `@JavascriptInterface`. Kotlin handles the message table above and posts replies back with `evaluateJavascript`.
5. **Key presses:** on `press`, Kotlin reads the key the page sends for the build (`binds.LIVE`, e.g. `lalt+f5`), maps it to scan codes (same table as `Keys.Build()` in `SpoonerSystems.cs`), checks it against `server/pressable.json`, and sends down/up `K` frames with the requested hold. The game PC's relay presses it **only while Star Citizen is in front there** (existing rule). Then it replies `{"type":"pressed","ok":...}` to the page.
6. **Assets:** `app/`, `models/`, `server/*.json|.bin`, `keybinds/` are copied into the APK at build time from his folders, not duplicated in git.

---

## 3. Risks and how to handle them

| Risk | Plan |
|---|---|
| No Android build of **grpcio** for Python 3.13 | Spooner uses only `insecure_channel`, `channel_ready_future`, `unary_stream`, `unary_unary`. Fallback: a small pure-Python `grpc` module with just those, over HTTP/2 using the pure-Python `h2` package. `protobuf` runs in pure-Python mode (`PROTOCOL_BUFFERS_PYTHON_IMPLEMENTATION=python`). |
| He moves to Python 3.14 | Bump Chaquopy's Python version to match. |
| He renames or changes one of the 8 swapped functions | `android_main.py` checks each one exists before swapping and logs loudly if not; the check list is short. |
| Self-update code (`update_loop`, ed25519 package verify) downloads Windows packages | Swap `update_loop` for a no-op on Android. |
| Page assumes a mouse | Test touch on the main screens; fixes go in `bridge.js`/CSS overrides only if needed, not in his files. |

---

## 4. Milestones

1. **Spike:** Chaquopy + Python 3.13 runs `dash_server.pyc`; the page loads in a WebView from `127.0.0.1:7820`. grpcio has no Android builds, so this uses the pure-Python `grpc` stand-in. *Built; tested off-device.*
2. **Relay client:** mirror + gRPC tunnel + state from the game PC; badge shows LIVE with real telemetry. *Built; tested off-device against a stand-in game PC relay.*
3. **Bridge:** host messages; key presses reach the game through the relay. *Built (copy, openurl, quit, press, host); the rest are ignored on Android.*
4. **Polish:** settings screen (game PC address, token), background/keep-awake, landscape/full screen, icon, credits screen.
5. **Release:** signed APK on the fork's Releases page, with credits to CitizenSpooner and CIG.

## 5. Not possible on Android (same as on a second PC)
FPS and game memory (read from the game process), the in-game overlay banner, the cockpit lock, Star Citizen crash reports (they live on the game PC).

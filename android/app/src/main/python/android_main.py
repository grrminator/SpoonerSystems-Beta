"""
Starts Spooner Systems' own service (server/dash_server.pyc, by CitizenSpooner, unchanged) on Android.

His service is written for Windows. Only a handful of its functions use Windows-only APIs, so this
adapter imports his module and swaps just those functions for Android versions before starting it.
His file is never edited.

Called from MainActivity:  android_main.run(root, mirror_root)
    root         folder holding his app/, server/, keybinds/, models/ (copied from the APK)
    mirror_root  folder holding the relay mirror: <mirror_root>/LIVE/Game.log, USER.cfg, ...
"""
import importlib.machinery
import importlib.util
import os
import sys
import threading
import time

PORT = 7820
_dash = None                    # his module, once loaded
_state = {"game_running": False, "build": "LIVE"}   # set by the relay client (Java) via set_game_running()

# Functions in dash_server.pyc this adapter replaces. If he renames one, we log it instead of crashing.
SWAPPED = ("game_running", "running_game_exe", "process_memory", "mem_counts", "page_file", "fps_loop", "update_loop")


def log(msg):
    print("[android] " + msg, flush=True)


# ---------------------------------------------------------------- Android versions of the Windows-only parts

def a_game_running():
    """Is Star Citizen running? On Android: what the game PC's relay says."""
    return bool(_state["game_running"])


def a_running_game_exe():
    """Path of the running game exe. His code reads the build (LIVE/PTU) from it."""
    if not _state["game_running"]:
        return None
    return os.path.join(_state["mirror_root"], _state["build"], "Bin64", "StarCitizen.exe")


def a_process_memory():
    return []          # the game's memory lives on the game PC


def a_mem_counts():
    return None        # his mem_state() treats None as "no memory info"


def a_page_file():
    return (None, None)


def a_fps_loop():
    return             # FPS is measured with PresentMon on the game PC; not available here


def a_update_loop():
    return             # his self-updater downloads Windows packages; Android updates come as new APKs


REPLACEMENTS = {
    "game_running": a_game_running,
    "running_game_exe": a_running_game_exe,
    "process_memory": a_process_memory,
    "mem_counts": a_mem_counts,
    "page_file": a_page_file,
    "fps_loop": a_fps_loop,
    "update_loop": a_update_loop,
}


# ---------------------------------------------------------------- called from Java

def set_game_running(running, build="LIVE"):
    _state["game_running"] = bool(running)
    _state["build"] = build or "LIVE"


def is_up():
    return _dash is not None and getattr(_dash, "_android_up", False)


def run(root, mirror_root):
    """Loads his service, swaps the Windows-only functions, then serves on 127.0.0.1:7820. Blocks."""
    global _dash
    _state["mirror_root"] = mirror_root
    for build in ("LIVE",):
        bin64 = os.path.join(mirror_root, build, "Bin64")
        os.makedirs(bin64, exist_ok=True)
        exe = os.path.join(bin64, "StarCitizen.exe")
        if not os.path.exists(exe):
            open(exe, "wb").close()   # empty placeholder: his folder check wants Bin64\StarCitizen.exe

    os.makedirs(os.path.join(root, "models"), exist_ok=True)   # the hologram models are optional in test builds
    os.environ.setdefault("PROTOCOL_BUFFERS_PYTHON_IMPLEMENTATION", "python")
    os.environ["SPOONER_PORT"] = str(PORT)
    os.environ["SPOONER_BIND"] = "127.0.0.1"
    os.environ["SC_GAME_ROOT"] = mirror_root
    os.environ["SC_TELEMETRY_ADDR"] = "127.0.0.1:50051"      # the relay client's gRPC tunnel
    os.environ["SC_KEYBIND_DATA"] = os.path.join(root, "keybinds")
    for k in ("LOCALAPPDATA", "APPDATA"):                     # his crash-file lookups: harmless empty folders
        os.environ.setdefault(k, os.path.join(root, "data", "_" + k.lower()))

    pyc = os.path.join(root, "server", "dash_server.pyc")
    loader = importlib.machinery.SourcelessFileLoader("dash_server", pyc)
    spec = importlib.util.spec_from_file_location("dash_server", pyc, loader=loader)
    mod = importlib.util.module_from_spec(spec)
    sys.modules["dash_server"] = mod
    t0 = time.time()
    spec.loader.exec_module(mod)          # runs his module code; does NOT start the server (that's main())
    log("loaded his service %s in %.1fs" % (getattr(mod, "__file__", "?"), time.time() - t0))

    for name in SWAPPED:
        if hasattr(mod, name):
            setattr(mod, name, REPLACEMENTS[name])
        else:
            log("WARNING: %s() not found in dash_server - his code changed; check the Android adapter" % name)
    log("swapped: " + ", ".join(n for n in SWAPPED if getattr(mod, n, None) is REPLACEMENTS[n]))

    _dash = mod
    mod._android_up = True
    mod.main()                            # his ThreadingHTTPServer.serve_forever(); blocks


def run_in_thread(root, mirror_root):
    t = threading.Thread(target=run, args=(root, mirror_root), name="spooner-service", daemon=True)
    t.start()
    return t

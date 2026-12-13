"""Write-only FlipDeX report endpoint. Terminate TLS at the reverse proxy."""
import json
import os
import re
import sqlite3
import time
from contextlib import closing

DB = os.environ.get("REPORT_DB", "reports.sqlite3")
FIELDS = {"id", "time", "kind", "version", "sdk", "exception", "frames"}
KINDS = ("CRASH", "OVERLAY", "SHIZUKU_BIND", "VIRTUAL_DISPLAY", "COVER_WIDGET", "DISPLAY_CHECK", "MANUAL", "DESKTOP_HOME", "HELPER_LOST")


SWITCHES = {"routeKeyboard", "autoStart", "forceDesktop", "matchInnerDpi", "showTaskbar",
            "threeScreen", "naturalScroll", "hotCorners", "menuBar", "nativeShell", "caption"}
STATES = {"overlayAllowed", "accessibility", "shizukuRunning", "shizukuAllowed",
          "surfaceValid", "helper", "running", "nativeRunning", "threeScreenActive"}
ROUTE = {"selected", "monitor", "virtual", "window", "surfaceWidth", "surfaceHeight",
         "width", "height", "dpi"}
DISPLAY = {"id", "width", "height", "state", "flags", "rotation", "hz", "density"}
EVENTS = {"START", "AUTO", "NO_DISPLAY", "NO_PERMISSION", "ADDED", "REMOVED", "CHANGED",
          "SELECTED", "ATTACHED", "SURFACE", "RESIZED", "DESTROYED", "BOUND", "DISCONNECTED",
          "VIRTUAL", "HOME_REQUEST", "HOME_RESUMED", "STOP", "MANUAL", "CHECK", "STOP_AUTO"}


def number(value):
    return type(value) is int and -(2**31) <= value < 2**31


def valid_diagnostics(d):
    if not isinstance(d, dict) or d.keys() != {"model", "settings", "route", "displays", "events"}:
        return False
    s, r = d["settings"], d["route"]
    return (
        isinstance(d["model"], str) and re.fullmatch(r"[a-zA-Z0-9_. +()-]{1,64}", d["model"])
        and isinstance(s, dict) and s.keys() == SWITCHES | {"resolution", "dpi", "cover", "os", "sensitivity"}
        and all(type(s[k]) is bool for k in SWITCHES)
        and s["resolution"] in ("NATIVE", "FHD", "QHD", "HD_PLUS", "HD")
        and s["cover"] in ("OFF", "FLOATING", "LAUNCHER", "CLOCK")
        and s["os"] in ("DEFAULT", "WINDOWS_11", "MACOS")
        and number(s["dpi"]) and number(s["sensitivity"])
        and isinstance(r, dict) and r.keys() == ROUTE | STATES
        and all(number(r[k]) for k in ROUTE) and all(type(r[k]) is bool for k in STATES)
        and isinstance(d["displays"], list) and len(d["displays"]) <= 12
        and all(isinstance(m, dict) and m.keys() == DISPLAY | {"presentation", "own"}
                and all(number(m[k]) for k in DISPLAY)
                and type(m["presentation"]) is bool and type(m["own"]) is bool for m in d["displays"])
        and isinstance(d["events"], list) and len(d["events"]) <= 32
        and all(isinstance(e, list) and len(e) == 4 and isinstance(e[0], str) and e[0] in EVENTS
                and all(number(n) for n in e[1:]) for e in d["events"])
    )


# Limit requests at the loopback origin too, including deployments without Nginx.
from collections import OrderedDict
from threading import Lock

_clients = OrderedDict()
_lock = Lock()


def limited(env):
    key = env.get("HTTP_CF_CONNECTING_IP", env.get("REMOTE_ADDR", ""))[:64]
    with _lock:
        now = time.monotonic()
        start, count = _clients.pop(key, (now, 0))
        if now - start >= 60:
            start, count = now, 0
        _clients[key] = start, count + 1
        if len(_clients) > 4096:
            _clients.popitem(last=False)
        return count >= 60


def valid(r):
    return (
        isinstance(r, dict) and r.keys() in (FIELDS, FIELDS | {"diagnostics"})
        and ("diagnostics" not in r or valid_diagnostics(r["diagnostics"]))
        and isinstance(r["id"], str)
        and re.fullmatch(r"[a-f0-9]{8}-(?:[a-f0-9]{4}-){3}[a-f0-9]{12}", r["id"])
        and r["kind"] in KINDS
        and type(r["time"]) is int and 0 <= r["time"] < 10**14
        and type(r["version"]) is int and 0 < r["version"] < 2**31
        and type(r["sdk"]) is int and 34 <= r["sdk"] < 1000
        and isinstance(r["exception"], str)
        and re.fullmatch(r"[a-zA-Z0-9_.$]{1,180}", r["exception"])
        and isinstance(r["frames"], list) and len(r["frames"]) <= 16
        and all(isinstance(f, str) and len(f) <= 240
                and re.fullmatch(r"dev\.flipdex\.[a-zA-Z0-9_.$<>-]+:-?[0-9]+", f)
                for f in r["frames"])
    )


def store(report):
    now = int(time.time())
    with closing(sqlite3.connect(DB)) as db, db:
        db.execute("""CREATE TABLE IF NOT EXISTS reports (
            id TEXT PRIMARY KEY, received INTEGER NOT NULL, payload TEXT NOT NULL)""")
        db.execute("CREATE INDEX IF NOT EXISTS arrival ON reports(received)")
        db.execute("DELETE FROM reports WHERE received < ?", (now - 30 * 86400,))
        db.execute("INSERT OR IGNORE INTO reports VALUES (?, ?, ?)",
                   (report["id"], now, json.dumps(report, separators=(",", ":"))))
        db.execute("""DELETE FROM reports WHERE rowid IN (
            SELECT rowid FROM reports ORDER BY received DESC, rowid DESC LIMIT -1 OFFSET 10000)""")


def receive(env):
    if env["PATH_INFO"] != "/v1/reports":
        return "404 Not Found"
    if env["REQUEST_METHOD"] != "POST":
        return "405 Method Not Allowed"
    if limited(env):
        return "429 Too Many Requests"
    if env.get("CONTENT_TYPE", "").split(";")[0].strip().lower() != "application/json":
        return "415 Unsupported Media Type"
    try:
        size = int(env.get("CONTENT_LENGTH") or "0")
        if not 0 < size <= 16384:
            return "413 Content Too Large"
        report = json.loads(env["wsgi.input"].read(size).decode("utf-8"))
        if not valid(report):
            return "400 Bad Request"
    except (ValueError, RecursionError):
        return "400 Bad Request"
    try:
        store(report)
    except sqlite3.Error:
        return "503 Service Unavailable"
    return "204 No Content"


def app(env, start_response):
    status = receive(env)
    start_response(status, [("Allow", "POST")] if status.startswith("405") else [])
    return []


if __name__ == "__main__":
    from waitress import serve
    serve(app, host="127.0.0.1", port=18787, max_request_body_size=16385)

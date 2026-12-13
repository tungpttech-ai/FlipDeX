"""Write-only FlipDeX report endpoint. Terminate TLS at the reverse proxy."""
import json
import os
import re
import sqlite3
import time
from contextlib import closing

DB = os.environ.get("REPORT_DB", "reports.sqlite3")
FIELDS = {"id", "time", "kind", "version", "sdk", "exception", "frames"}
KINDS = ("CRASH", "OVERLAY", "SHIZUKU_BIND", "VIRTUAL_DISPLAY", "COVER_WIDGET")


def valid(r):
    return (
        isinstance(r, dict) and r.keys() == FIELDS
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
    if env.get("CONTENT_TYPE", "").split(";")[0].strip().lower() != "application/json":
        return "415 Unsupported Media Type"
    try:
        size = int(env.get("CONTENT_LENGTH") or "0")
        if not 0 < size <= 8192:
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
    serve(app, host="127.0.0.1", port=18787, max_request_body_size=8193)

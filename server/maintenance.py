"""Local maintenance CLI for the FlipDeX error report SQLite database.

Supports dry-run/apply retention pruning, consistent private SQLite backups
with integrity verification, and read-only database verification. Never creates
the source database and never prints report payloads.
"""

from __future__ import annotations

import argparse
import json
import os
import secrets
import sqlite3
import stat
import sys
import time
from contextlib import closing
from pathlib import Path
from typing import Any

JSON_VERSION = 1
DEFAULT_MAX_AGE_DAYS = 30
DEFAULT_MAX_ROWS = 10_000
DEFAULT_BATCH_SIZE = 500
DEFAULT_BUSY_TIMEOUT_MS = 5_000
DEFAULT_BACKUP_PAGES = 256
EXPECTED_COLUMNS = ("id", "received", "payload")


def _sqlite_uri(path: str, mode: str) -> str:
    if mode not in ("ro", "rw"):
        raise ValueError(f"Unsupported SQLite URI mode: {mode}")
    abs_path = os.path.abspath(path)
    return f"{Path(abs_path).as_uri()}?mode={mode}"


def _require_existing_file(path: str) -> str:
    if not path:
        raise ValueError("Database path is required")
    abs_path = os.path.abspath(path)
    if not os.path.exists(abs_path):
        raise FileNotFoundError(f"Database file does not exist: {abs_path}")
    if not os.path.isfile(abs_path):
        raise ValueError(f"Database path is not a regular file: {abs_path}")
    return abs_path


def _connect_uri(path: str, mode: str, busy_timeout_ms: int) -> sqlite3.Connection:
    if busy_timeout_ms < 0:
        raise ValueError("busy_timeout_ms must be >= 0")
    conn = sqlite3.connect(_sqlite_uri(path, mode), uri=True, isolation_level=None)
    try:
        conn.execute(f"PRAGMA busy_timeout = {int(busy_timeout_ms)}")
    except Exception:
        conn.close()
        raise
    return conn


def _validate_schema(conn: sqlite3.Connection) -> None:
    rows = conn.execute("PRAGMA table_info(reports)").fetchall()
    if not rows:
        raise ValueError("Missing 'reports' table in database")
    columns = tuple(row[1] for row in rows)
    if columns != EXPECTED_COLUMNS:
        raise ValueError(f"Unexpected 'reports' schema: {columns!r}")


def _create_private_staging_file(directory: str, target_name: str) -> str:
    for _ in range(16):
        candidate = os.path.join(
            directory,
            f".{target_name}.tmp.{os.getpid()}.{secrets.token_hex(8)}",
        )
        try:
            fd = os.open(candidate, os.O_CREAT | os.O_EXCL | os.O_RDWR, 0o600)
        except FileExistsError:
            continue
        try:
            os.fchmod(fd, 0o600)
        finally:
            os.close(fd)
        return candidate
    raise OSError("Failed to allocate unique temporary backup file")


def verify(
    db_path: str,
    *,
    busy_timeout_ms: int = DEFAULT_BUSY_TIMEOUT_MS,
) -> dict[str, Any]:
    """Verify SQLite integrity and FlipDeX reports schema in read-only mode."""
    abs_db = _require_existing_file(db_path)
    with closing(_connect_uri(abs_db, "ro", busy_timeout_ms)) as conn:
        checks = [row[0] for row in conn.execute("PRAGMA integrity_check").fetchall()]
        if checks != ["ok"]:
            raise ValueError(f"SQLite integrity check failed ({len(checks)} issue(s))")
        _validate_schema(conn)
        row_count, oldest_utc, newest_utc = conn.execute(
            "SELECT COUNT(*), MIN(received), MAX(received) FROM reports"
        ).fetchone()
    return {
        "version": JSON_VERSION,
        "action": "verify",
        "db": abs_db,
        "integrity": "ok",
        "row_count": int(row_count),
        "oldest_received_utc": oldest_utc,
        "newest_received_utc": newest_utc,
        "size_bytes": os.path.getsize(abs_db),
    }


def prune(
    db_path: str,
    *,
    apply: bool = False,
    max_age_days: int = DEFAULT_MAX_AGE_DAYS,
    max_rows: int = DEFAULT_MAX_ROWS,
    batch_size: int = DEFAULT_BATCH_SIZE,
    busy_timeout_ms: int = DEFAULT_BUSY_TIMEOUT_MS,
    now: int | None = None,
) -> dict[str, Any]:
    """Prune expired (>max_age_days UTC) and over-cap (>max_rows) reports.

    Defaults to dry-run (read-only URI). When apply=True, opens the existing DB
    with mode=rw and deletes in short transactions of at most batch_size rows.
    """
    abs_db = _require_existing_file(db_path)
    if max_age_days < 0:
        raise ValueError("max_age_days must be >= 0")
    if max_rows < 0:
        raise ValueError("max_rows must be >= 0")
    if batch_size <= 0:
        raise ValueError("batch_size must be > 0")
    now_ts = int(time.time()) if now is None else int(now)
    if now_ts < 0:
        raise ValueError("now must be >= 0")
    cutoff = now_ts - max_age_days * 86400

    mode = "rw" if apply else "ro"
    with closing(_connect_uri(abs_db, mode, busy_timeout_ms)) as conn:
        _validate_schema(conn)
        total_before = int(conn.execute("SELECT COUNT(*) FROM reports").fetchone()[0])

        if not apply:
            expired_candidates = int(
                conn.execute(
                    "SELECT COUNT(*) FROM reports WHERE received < ?",
                    (cutoff,),
                ).fetchone()[0]
            )
            after_expiry = total_before - expired_candidates
            over_cap_candidates = max(0, after_expiry - max_rows)
            would_delete = expired_candidates + over_cap_candidates
            return {
                "version": JSON_VERSION,
                "action": "prune",
                "mode": "dry-run",
                "db": abs_db,
                "now_utc": now_ts,
                "cutoff_utc": cutoff,
                "max_age_days": max_age_days,
                "max_rows": max_rows,
                "batch_size": batch_size,
                "total_before": total_before,
                "expired_candidates": expired_candidates,
                "over_cap_candidates": over_cap_candidates,
                "deleted_expired": 0,
                "deleted_over_cap": 0,
                "deleted_total": 0,
                "would_delete_total": would_delete,
                "remaining": total_before - would_delete,
                "batches": 0,
            }

        deleted_expired = 0
        deleted_over_cap = 0
        batches = 0

        while True:
            conn.execute("BEGIN IMMEDIATE")
            try:
                cur = conn.execute(
                    "DELETE FROM reports WHERE rowid IN ("
                    "SELECT rowid FROM reports WHERE received < ? "
                    "ORDER BY received ASC, rowid ASC LIMIT ?)",
                    (cutoff, batch_size),
                )
                removed = cur.rowcount
                conn.execute("COMMIT")
            except Exception:
                if conn.in_transaction:
                    conn.execute("ROLLBACK")
                raise
            if removed <= 0:
                break
            deleted_expired += removed
            batches += 1

        while True:
            conn.execute("BEGIN IMMEDIATE")
            try:
                cur = conn.execute(
                    "DELETE FROM reports WHERE rowid IN ("
                    "SELECT rowid FROM reports "
                    "ORDER BY received DESC, rowid DESC LIMIT ? OFFSET ?)",
                    (batch_size, max_rows),
                )
                removed = cur.rowcount
                conn.execute("COMMIT")
            except Exception:
                if conn.in_transaction:
                    conn.execute("ROLLBACK")
                raise
            if removed <= 0:
                break
            deleted_over_cap += removed
            batches += 1

        remaining = int(conn.execute("SELECT COUNT(*) FROM reports").fetchone()[0])

    deleted_total = deleted_expired + deleted_over_cap
    return {
        "version": JSON_VERSION,
        "action": "prune",
        "mode": "apply",
        "db": abs_db,
        "now_utc": now_ts,
        "cutoff_utc": cutoff,
        "max_age_days": max_age_days,
        "max_rows": max_rows,
        "batch_size": batch_size,
        "total_before": total_before,
        "expired_candidates": deleted_expired,
        "over_cap_candidates": deleted_over_cap,
        "deleted_expired": deleted_expired,
        "deleted_over_cap": deleted_over_cap,
        "deleted_total": deleted_total,
        "would_delete_total": deleted_total,
        "remaining": remaining,
        "batches": batches,
    }


def backup(
    db_path: str,
    out_path: str,
    *,
    busy_timeout_ms: int = DEFAULT_BUSY_TIMEOUT_MS,
    pages: int = DEFAULT_BACKUP_PAGES,
) -> dict[str, Any]:
    """Create a consistent 0600 SQLite backup without overwriting existing files."""
    abs_db = _require_existing_file(db_path)
    if not out_path:
        raise ValueError("Backup output path is required")
    if pages <= 0:
        raise ValueError("pages must be > 0")
    abs_out = os.path.abspath(out_path)
    if os.path.lexists(abs_out):
        raise FileExistsError(f"Backup destination already exists: {abs_out}")
    out_dir = os.path.dirname(abs_out) or "."
    if not os.path.isdir(out_dir):
        raise FileNotFoundError(f"Backup output directory does not exist: {out_dir}")

    tmp_path = _create_private_staging_file(out_dir, os.path.basename(abs_out))
    try:
        with closing(_connect_uri(abs_db, "ro", busy_timeout_ms)) as src:
            _validate_schema(src)
            with closing(_connect_uri(tmp_path, "rw", busy_timeout_ms)) as dst:
                src.backup(dst, pages=pages, sleep=0.05)

        verified = verify(tmp_path, busy_timeout_ms=busy_timeout_ms)
        os.chmod(tmp_path, 0o600)
        os.link(tmp_path, abs_out)
        os.unlink(tmp_path)
    except Exception:
        try:
            if os.path.lexists(tmp_path):
                os.unlink(tmp_path)
        except OSError:
            pass
        raise

    st = os.stat(abs_out)
    return {
        "version": JSON_VERSION,
        "action": "backup",
        "db": abs_db,
        "backup": abs_out,
        "integrity": verified["integrity"],
        "row_count": verified["row_count"],
        "size_bytes": st.st_size,
        "file_mode": oct(stat.S_IMODE(st.st_mode)),
        "created_utc": int(time.time()),
    }


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        prog="maintenance.py",
        description="Local maintenance CLI for FlipDeX SQLite report databases.",
    )
    subparsers = parser.add_subparsers(dest="command", required=True)

    p_prune = subparsers.add_parser(
        "prune",
        help="Prune expired (>30d UTC) and over-cap (>10000) reports (dry-run by default).",
    )
    p_prune.add_argument("--db", required=True, help="Explicit path to existing SQLite DB.")
    p_prune.add_argument(
        "--apply",
        action="store_true",
        default=False,
        help="Apply deletions in short transactions (default is read-only dry-run).",
    )
    p_prune.add_argument("--max-age-days", type=int, default=DEFAULT_MAX_AGE_DAYS)
    p_prune.add_argument("--max-rows", type=int, default=DEFAULT_MAX_ROWS)
    p_prune.add_argument("--batch-size", type=int, default=DEFAULT_BATCH_SIZE)
    p_prune.add_argument("--busy-timeout-ms", type=int, default=DEFAULT_BUSY_TIMEOUT_MS)
    p_prune.add_argument(
        "--now",
        type=int,
        default=None,
        help="Override current UTC Unix timestamp (seconds).",
    )

    p_backup = subparsers.add_parser(
        "backup",
        help="Create a consistent 0600 SQLite backup without overwriting existing files.",
    )
    p_backup.add_argument("--db", required=True, help="Explicit path to existing SQLite DB.")
    p_backup.add_argument("--out", required=True, help="New destination path for backup file.")
    p_backup.add_argument("--busy-timeout-ms", type=int, default=DEFAULT_BUSY_TIMEOUT_MS)

    p_verify = subparsers.add_parser(
        "verify",
        help="Verify SQLite integrity and reports schema in read-only mode.",
    )
    p_verify.add_argument("--db", required=True, help="Explicit path to existing SQLite DB.")
    p_verify.add_argument("--busy-timeout-ms", type=int, default=DEFAULT_BUSY_TIMEOUT_MS)

    return parser


def main(argv: list[str] | None = None) -> int:
    parser = build_parser()
    args = parser.parse_args(argv)
    try:
        if args.command == "prune":
            result = prune(
                args.db,
                apply=args.apply,
                max_age_days=args.max_age_days,
                max_rows=args.max_rows,
                batch_size=args.batch_size,
                busy_timeout_ms=args.busy_timeout_ms,
                now=args.now,
            )
        elif args.command == "backup":
            result = backup(
                args.db,
                args.out,
                busy_timeout_ms=args.busy_timeout_ms,
            )
        elif args.command == "verify":
            result = verify(
                args.db,
                busy_timeout_ms=args.busy_timeout_ms,
            )
        else:
            raise ValueError(f"Unknown command: {args.command}")
    except (FileNotFoundError, FileExistsError, ValueError, sqlite3.Error, OSError) as exc:
        err = {
            "version": JSON_VERSION,
            "error": type(exc).__name__,
            "message": str(exc),
        }
        print(json.dumps(err, sort_keys=True), file=sys.stderr)
        return 1

    print(json.dumps(result, sort_keys=True))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

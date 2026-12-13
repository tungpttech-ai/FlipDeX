"""Offline local-operator internal management module backed by SQLite (stdlib only)."""
from __future__ import annotations

import argparse
import hashlib
import json
import os
import re
import sqlite3
import sys
import uuid
from contextlib import closing, contextmanager
from datetime import datetime, timezone
from pathlib import Path
from typing import Any

ROLES = ("Owner", "Developer", "Support", "Finance", "User")
STAFF_ROLES = frozenset({"Owner", "Developer", "Support", "Finance"})
ASSIGNABLE_ROLES = frozenset({"Support"})
INSTALL_CHANNELS = ("stable", "beta", "internal")
INSTALL_STATUSES = ("active", "suspended", "revoked")
TICKET_STATUSES = ("open", "in_progress", "resolved", "closed")
TICKET_PRIORITIES = ("low", "normal", "high", "urgent")
OWNER_SEED_ID = "owner"
_ID_RE = re.compile(r"^[a-zA-Z0-9._:@-]{1,64}$")

SCHEMA_SQL = """
CREATE TABLE IF NOT EXISTS users (
    user_id TEXT PRIMARY KEY,
    role TEXT NOT NULL CHECK (role IN ('Owner', 'Developer', 'Support', 'Finance', 'User')),
    active INTEGER NOT NULL DEFAULT 1 CHECK (active IN (0, 1)),
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL
);
CREATE TABLE IF NOT EXISTS installations (
    installation_id TEXT PRIMARY KEY,
    owner_user_id TEXT NOT NULL REFERENCES users(user_id),
    device_label TEXT NOT NULL DEFAULT '',
    app_version TEXT NOT NULL DEFAULT '',
    channel TEXT NOT NULL DEFAULT 'stable' CHECK (channel IN ('stable', 'beta', 'internal')),
    status TEXT NOT NULL DEFAULT 'active' CHECK (status IN ('active', 'suspended', 'revoked')),
    metadata_json TEXT NOT NULL DEFAULT '{}',
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_installations_owner ON installations(owner_user_id);
CREATE TABLE IF NOT EXISTS tickets (
    ticket_id TEXT PRIMARY KEY,
    owner_user_id TEXT NOT NULL REFERENCES users(user_id),
    installation_id TEXT REFERENCES installations(installation_id),
    assignee_user_id TEXT REFERENCES users(user_id),
    subject TEXT NOT NULL,
    status TEXT NOT NULL DEFAULT 'open' CHECK (status IN ('open', 'in_progress', 'resolved', 'closed')),
    priority TEXT NOT NULL DEFAULT 'normal' CHECK (priority IN ('low', 'normal', 'high', 'urgent')),
    metadata_json TEXT NOT NULL DEFAULT '{}',
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_tickets_owner ON tickets(owner_user_id);
CREATE INDEX IF NOT EXISTS idx_tickets_assignee ON tickets(assignee_user_id);
CREATE TABLE IF NOT EXISTS rr_state (
    queue_name TEXT PRIMARY KEY,
    last_assignee_user_id TEXT,
    updated_at TEXT NOT NULL
);
CREATE TABLE IF NOT EXISTS audit_events (
    event_id INTEGER PRIMARY KEY AUTOINCREMENT,
    occurred_at TEXT NOT NULL,
    actor_user_id TEXT NOT NULL,
    action TEXT NOT NULL,
    target_type TEXT NOT NULL,
    target_id TEXT NOT NULL,
    details_json TEXT NOT NULL DEFAULT '{}'
);
CREATE INDEX IF NOT EXISTS idx_audit_actor ON audit_events(actor_user_id);
CREATE INDEX IF NOT EXISTS idx_audit_action ON audit_events(action);
CREATE TRIGGER IF NOT EXISTS audit_events_no_update
BEFORE UPDATE ON audit_events
BEGIN
    SELECT RAISE(ABORT, 'audit_events is append-only');
END;
CREATE TRIGGER IF NOT EXISTS audit_events_no_delete
BEFORE DELETE ON audit_events
BEGIN
    SELECT RAISE(ABORT, 'audit_events is append-only');
END;
CREATE TABLE IF NOT EXISTS idempotency_keys (
    idempotency_key TEXT PRIMARY KEY,
    actor_user_id TEXT NOT NULL,
    action TEXT NOT NULL,
    request_hash TEXT NOT NULL,
    response_json TEXT NOT NULL,
    created_at TEXT NOT NULL
);
CREATE TRIGGER IF NOT EXISTS users_no_delete_last_active_owner
BEFORE DELETE ON users
WHEN OLD.role = 'Owner' AND OLD.active = 1
AND (SELECT COUNT(*) FROM users WHERE role = 'Owner' AND active = 1) <= 1
BEGIN
    SELECT RAISE(ABORT, 'cannot remove the last active Owner');
END;
CREATE TRIGGER IF NOT EXISTS users_no_disable_last_active_owner
BEFORE UPDATE ON users
WHEN OLD.role = 'Owner' AND OLD.active = 1
AND (NEW.role != 'Owner' OR NEW.active != 1)
AND (SELECT COUNT(*) FROM users WHERE role = 'Owner' AND active = 1) <= 1
BEGIN
    SELECT RAISE(ABORT, 'cannot demote or disable the last active Owner');
END;
"""


class ManagementError(Exception):
    """Base error for internal management operations."""


class ValidationError(ManagementError, ValueError):
    """Raised when input arguments or state transitions are invalid."""


class AuthorizationError(ManagementError, PermissionError):
    """Raised when an actor lacks permission or violates RBAC isolation."""


class NotFoundError(ManagementError, LookupError):
    """Raised when a requested record does not exist."""


def _now() -> str:
    return datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%S.%fZ")


def _canon(obj: Any) -> str:
    return json.dumps(obj, sort_keys=True, separators=(",", ":"))


def _validate_id(value: str, label: str) -> str:
    if not isinstance(value, str) or not _ID_RE.fullmatch(value):
        raise ValidationError(f"Invalid {label}: {value!r}")
    return value


def _validate_metadata(metadata: dict[str, Any] | None) -> dict[str, Any]:
    if metadata is None:
        return {}
    if not isinstance(metadata, dict):
        raise ValidationError("metadata must be a dict")
    try:
        json.dumps(metadata)
    except (TypeError, ValueError) as exc:
        raise ValidationError("metadata must be JSON-serializable") from exc
    return dict(metadata)


def _connect(db_path: str | Path) -> sqlite3.Connection:
    path_str = str(db_path)
    if path_str != ":memory:":
        parent = Path(path_str).expanduser().parent
        parent.mkdir(parents=True, exist_ok=True)
    conn = sqlite3.connect(path_str, timeout=30.0, isolation_level=None)
    conn.row_factory = sqlite3.Row
    conn.execute("PRAGMA foreign_keys = ON")
    conn.execute("PRAGMA busy_timeout = 30000")
    if path_str != ":memory:":
        conn.execute("PRAGMA journal_mode = WAL")
    return conn


@contextmanager
def _tx(db_path: str | Path, *, write: bool = False):
    with closing(_connect(db_path)) as conn:
        conn.execute("BEGIN IMMEDIATE" if write else "BEGIN")
        try:
            yield conn
        except BaseException:
            if conn.in_transaction:
                conn.execute("ROLLBACK")
            raise
        else:
            if conn.in_transaction:
                conn.execute("COMMIT")


def _audit(conn: sqlite3.Connection, actor: str, action: str, target_type: str, target_id: str, details: dict[str, Any] | None = None) -> None:
    conn.execute(
        "INSERT INTO audit_events (occurred_at, actor_user_id, action, target_type, target_id, details_json) VALUES (?, ?, ?, ?, ?, ?)",
        (_now(), actor, action, target_type, target_id, _canon(details or {})),
    )


def _require_actor(conn: sqlite3.Connection, actor: str, allowed_roles: set[str] | frozenset[str] | None = None) -> sqlite3.Row:
    if not isinstance(actor, str) or not actor:
        raise AuthorizationError("Actor user_id must be a non-empty string")
    row = conn.execute("SELECT user_id, role, active FROM users WHERE user_id = ?", (actor,)).fetchone()
    if row is None or not row["active"]:
        raise AuthorizationError(f"Unknown or inactive actor: {actor!r}")
    if allowed_roles is not None and row["role"] not in allowed_roles:
        raise AuthorizationError(f"Role {row['role']!r} is not permitted for this action")
    return row


def _idem_lookup(conn: sqlite3.Connection, key: str | None, actor: str, action: str, payload: dict[str, Any]) -> tuple[dict[str, Any] | None, str | None]:
    if key is None:
        return None, None
    _validate_id(key, "idempotency_key")
    req_hash = hashlib.sha256(_canon(payload).encode("utf-8")).hexdigest()
    row = conn.execute(
        "SELECT actor_user_id, action, request_hash, response_json FROM idempotency_keys WHERE idempotency_key = ?",
        (key,),
    ).fetchone()
    if row is None:
        return None, req_hash
    if row["actor_user_id"] != actor or row["action"] != action or row["request_hash"] != req_hash:
        raise ValidationError(f"Idempotency key {key!r} reused with conflicting request")
    return json.loads(row["response_json"]), req_hash


def _idem_store(conn: sqlite3.Connection, key: str | None, actor: str, action: str, req_hash: str | None, response: dict[str, Any]) -> None:
    if key is not None and req_hash is not None:
        conn.execute(
            "INSERT INTO idempotency_keys (idempotency_key, actor_user_id, action, request_hash, response_json, created_at) VALUES (?, ?, ?, ?, ?, ?)",
            (key, actor, action, req_hash, _canon(response), _now()),
        )


def _user_dict(row: sqlite3.Row, *, created: bool | None = None) -> dict[str, Any]:
    out = {"user_id": row["user_id"], "role": row["role"], "active": bool(row["active"]), "created_at": row["created_at"], "updated_at": row["updated_at"]}
    if created is not None:
        out["created"] = created
    return out


def _install_dict(row: sqlite3.Row, *, created: bool | None = None) -> dict[str, Any]:
    out = {
        "installation_id": row["installation_id"], "owner_user_id": row["owner_user_id"],
        "device_label": row["device_label"], "app_version": row["app_version"],
        "channel": row["channel"], "status": row["status"],
        "metadata": json.loads(row["metadata_json"]),
        "created_at": row["created_at"], "updated_at": row["updated_at"],
    }
    if created is not None:
        out["created"] = created
    return out


def _ticket_dict(row: sqlite3.Row, *, created: bool | None = None) -> dict[str, Any]:
    out = {
        "ticket_id": row["ticket_id"], "owner_user_id": row["owner_user_id"],
        "installation_id": row["installation_id"], "assignee_user_id": row["assignee_user_id"],
        "subject": row["subject"], "status": row["status"], "priority": row["priority"],
        "metadata": json.loads(row["metadata_json"]),
        "created_at": row["created_at"], "updated_at": row["updated_at"],
    }
    if created is not None:
        out["created"] = created
    return out


def _ticket_owner_dict(row: sqlite3.Row) -> dict[str, Any]:
    """Metadata-only ticket view for Owner (never exposes subject or arbitrary metadata/messages)."""
    return {
        "ticket_id": row["ticket_id"],
        "owner_user_id": row["owner_user_id"],
        "installation_id": row["installation_id"],
        "assignee_user_id": row["assignee_user_id"],
        "status": row["status"],
        "priority": row["priority"],
        "created_at": row["created_at"],
        "updated_at": row["updated_at"],
    }


def initialize(db_path: str | Path) -> dict[str, Any]:
    """Initialize SQLite schema, append-only triggers, and seed local Owner user once."""
    with closing(_connect(db_path)) as conn:
        conn.executescript(SCHEMA_SQL)
        conn.execute("BEGIN IMMEDIATE")
        try:
            any_user = conn.execute("SELECT 1 FROM users LIMIT 1").fetchone()
            seeded = any_user is None
            if seeded:
                now = _now()
                conn.execute(
                    "INSERT INTO users (user_id, role, active, created_at, updated_at) VALUES (?, 'Owner', 1, ?, ?)",
                    (OWNER_SEED_ID, now, now),
                )
                _audit(conn, OWNER_SEED_ID, "system.initialize", "user", OWNER_SEED_ID, {"role": "Owner"})
            conn.execute("COMMIT")
        except BaseException:
            if conn.in_transaction:
                conn.execute("ROLLBACK")
            raise
    return {"db_path": str(db_path), "seeded_owner": OWNER_SEED_ID, "created": seeded}


def create_user(db_path: str | Path, actor: str, user_id: str, role: str, *, idempotency_key: str | None = None) -> dict[str, Any]:
    """Create a user with RBAC enforcement and idempotency."""
    _validate_id(user_id, "user_id")
    if role not in ROLES:
        raise ValidationError(f"Invalid role: {role!r}")
    payload = {"user_id": user_id, "role": role}
    with _tx(db_path, write=True) as conn:
        _require_actor(conn, actor, {"Owner"})
        cached, req_hash = _idem_lookup(conn, idempotency_key, actor, "user.create", payload)
        if cached is not None:
            return cached
        existing = conn.execute("SELECT * FROM users WHERE user_id = ?", (user_id,)).fetchone()
        if existing is not None:
            if existing["role"] == role and existing["active"] == 1:
                res = _user_dict(existing, created=False)
                _idem_store(conn, idempotency_key, actor, "user.create", req_hash, res)
                return res
            raise ValidationError(f"User {user_id!r} already exists with role {existing['role']!r}")
        now = _now()
        conn.execute("INSERT INTO users (user_id, role, active, created_at, updated_at) VALUES (?, ?, 1, ?, ?)", (user_id, role, now, now))
        _audit(conn, actor, "user.create", "user", user_id, {"role": role})
        row = conn.execute("SELECT * FROM users WHERE user_id = ?", (user_id,)).fetchone()
        res = _user_dict(row, created=True)
        _idem_store(conn, idempotency_key, actor, "user.create", req_hash, res)
        return res


def update_user_role(db_path: str | Path, actor: str, user_id: str, role: str, *, idempotency_key: str | None = None) -> dict[str, Any]:
    """Change a user's role (Owner only; cannot demote the last active Owner)."""
    _validate_id(user_id, "user_id")
    if role not in ROLES:
        raise ValidationError(f"Invalid role: {role!r}")
    with _tx(db_path, write=True) as conn:
        _require_actor(conn, actor, {"Owner"})
        cached, req_hash = _idem_lookup(conn, idempotency_key, actor, "user.role", {"user_id": user_id, "role": role})
        if cached is not None:
            return cached
        row = conn.execute("SELECT * FROM users WHERE user_id = ?", (user_id,)).fetchone()
        if row is None:
            raise NotFoundError(f"User not found: {user_id!r}")
        if row["role"] == role:
            res = _user_dict(row)
            _idem_store(conn, idempotency_key, actor, "user.role", req_hash, res)
            return res
        if row["role"] == "Owner" and row["active"] == 1:
            owners = conn.execute("SELECT COUNT(*) FROM users WHERE role = 'Owner' AND active = 1").fetchone()[0]
            if owners <= 1:
                raise ValidationError("Cannot demote the last active Owner")
        conn.execute("UPDATE users SET role = ?, updated_at = ? WHERE user_id = ?", (role, _now(), user_id))
        _audit(conn, actor, "user.role_update", "user", user_id, {"from": row["role"], "to": role})
        res = _user_dict(conn.execute("SELECT * FROM users WHERE user_id = ?", (user_id,)).fetchone())
        _idem_store(conn, idempotency_key, actor, "user.role", req_hash, res)
        return res


def set_user_status(db_path: str | Path, actor: str, user_id: str, active: bool, *, idempotency_key: str | None = None) -> dict[str, Any]:
    """Enable or disable a user (Owner only; cannot disable the last active Owner)."""
    _validate_id(user_id, "user_id")
    if not isinstance(active, bool):
        raise ValidationError("active must be a bool")
    with _tx(db_path, write=True) as conn:
        _require_actor(conn, actor, {"Owner"})
        cached, req_hash = _idem_lookup(conn, idempotency_key, actor, "user.status", {"user_id": user_id, "active": active})
        if cached is not None:
            return cached
        row = conn.execute("SELECT * FROM users WHERE user_id = ?", (user_id,)).fetchone()
        if row is None:
            raise NotFoundError(f"User not found: {user_id!r}")
        if bool(row["active"]) is active:
            res = _user_dict(row)
            _idem_store(conn, idempotency_key, actor, "user.status", req_hash, res)
            return res
        if not active and row["role"] == "Owner":
            owners = conn.execute("SELECT COUNT(*) FROM users WHERE role = 'Owner' AND active = 1").fetchone()[0]
            if owners <= 1:
                raise ValidationError("Cannot disable the last active Owner")
        conn.execute("UPDATE users SET active = ?, updated_at = ? WHERE user_id = ?", (int(active), _now(), user_id))
        _audit(conn, actor, "user.status_update", "user", user_id, {"active": active})
        res = _user_dict(conn.execute("SELECT * FROM users WHERE user_id = ?", (user_id,)).fetchone())
        _idem_store(conn, idempotency_key, actor, "user.status", req_hash, res)
        return res


def list_users(db_path: str | Path, actor: str) -> list[dict[str, Any]]:
    """List users (Owner sees all; other roles are isolated to self)."""
    with _tx(db_path) as conn:
        actor_row = _require_actor(conn, actor)
        if actor_row["role"] == "Owner":
            rows = conn.execute("SELECT * FROM users ORDER BY user_id ASC").fetchall()
        else:
            rows = conn.execute("SELECT * FROM users WHERE user_id = ?", (actor,)).fetchall()
        return [_user_dict(r) for r in rows]


def register_installation(
    db_path: str | Path, actor: str, installation_id: str, owner_user_id: str | None = None, *,
    device_label: str = "", app_version: str = "", channel: str = "stable",
    metadata: dict[str, Any] | None = None, idempotency_key: str | None = None,
) -> dict[str, Any]:
    """Register a device installation with strict RBAC (Owner or owning User) and idempotency."""
    _validate_id(installation_id, "installation_id")
    target_owner = owner_user_id or actor
    _validate_id(target_owner, "owner_user_id")
    if channel not in INSTALL_CHANNELS:
        raise ValidationError(f"Invalid channel: {channel!r}")
    meta = _validate_metadata(metadata)
    payload = {"installation_id": installation_id, "owner_user_id": target_owner, "device_label": device_label, "app_version": app_version, "channel": channel, "metadata": meta}
    with _tx(db_path, write=True) as conn:
        actor_row = _require_actor(conn, actor, {"Owner", "User"})
        if actor_row["role"] == "User":
            if target_owner != actor:
                raise AuthorizationError("Users can only register installations for themselves")
            if channel == "internal":
                raise AuthorizationError("Users cannot register installations on the internal channel")
        cached, req_hash = _idem_lookup(conn, idempotency_key, actor, "installation.register", payload)
        if cached is not None:
            return cached
        if conn.execute("SELECT 1 FROM users WHERE user_id = ?", (target_owner,)).fetchone() is None:
            raise NotFoundError(f"Owner user not found: {target_owner!r}")
        existing = conn.execute("SELECT * FROM installations WHERE installation_id = ?", (installation_id,)).fetchone()
        if existing is not None:
            if actor_row["role"] == "User" and existing["owner_user_id"] != actor:
                raise AuthorizationError("Users cannot access another user's installation")
            if (existing["owner_user_id"] == target_owner and existing["device_label"] == device_label
                    and existing["app_version"] == app_version and existing["channel"] == channel
                    and json.loads(existing["metadata_json"]) == meta):
                res = _install_dict(existing, created=False)
                _idem_store(conn, idempotency_key, actor, "installation.register", req_hash, res)
                return res
            raise ValidationError(f"Installation {installation_id!r} already exists with different attributes")
        now = _now()
        conn.execute(
            "INSERT INTO installations (installation_id, owner_user_id, device_label, app_version, channel, status, metadata_json, created_at, updated_at) VALUES (?, ?, ?, ?, ?, 'active', ?, ?, ?)",
            (installation_id, target_owner, device_label, app_version, channel, _canon(meta), now, now),
        )
        _audit(conn, actor, "installation.register", "installation", installation_id, {"owner_user_id": target_owner, "channel": channel})
        res = _install_dict(conn.execute("SELECT * FROM installations WHERE installation_id = ?", (installation_id,)).fetchone(), created=True)
        _idem_store(conn, idempotency_key, actor, "installation.register", req_hash, res)
        return res


def update_installation(
    db_path: str | Path, actor: str, installation_id: str, *, status: str | None = None,
    app_version: str | None = None, channel: str | None = None, device_label: str | None = None,
    metadata: dict[str, Any] | None = None, idempotency_key: str | None = None,
) -> dict[str, Any]:
    """Update an existing installation (Owner or owning User for non-admin fields)."""
    _validate_id(installation_id, "installation_id")
    if status is not None and status not in INSTALL_STATUSES:
        raise ValidationError(f"Invalid status: {status!r}")
    if channel is not None and channel not in INSTALL_CHANNELS:
        raise ValidationError(f"Invalid channel: {channel!r}")
    meta_patch = _validate_metadata(metadata) if metadata is not None else None
    payload = {"installation_id": installation_id, "status": status, "app_version": app_version, "channel": channel, "device_label": device_label, "metadata": meta_patch}
    with _tx(db_path, write=True) as conn:
        actor_row = _require_actor(conn, actor, {"Owner", "User"})
        cached, req_hash = _idem_lookup(conn, idempotency_key, actor, "installation.update", payload)
        if cached is not None:
            return cached
        row = conn.execute("SELECT * FROM installations WHERE installation_id = ?", (installation_id,)).fetchone()
        if row is None:
            raise NotFoundError(f"Installation not found: {installation_id!r}")
        if actor_row["role"] == "User":
            if row["owner_user_id"] != actor:
                raise AuthorizationError("Users can only update their own installations")
            if status is not None and status != row["status"]:
                raise AuthorizationError("Only Owner can change installation status")
            if channel is not None and channel != row["channel"]:
                raise AuthorizationError("Only Owner can change installation channel")
            if row["status"] != "active":
                raise AuthorizationError("Users cannot update a non-active installation")
        merged_meta = json.loads(row["metadata_json"])
        if meta_patch is not None:
            merged_meta.update(meta_patch)
        new_vals = (
            device_label if device_label is not None else row["device_label"],
            app_version if app_version is not None else row["app_version"],
            channel if channel is not None else row["channel"],
            status if status is not None else row["status"],
            _canon(merged_meta),
        )
        old_vals = (row["device_label"], row["app_version"], row["channel"], row["status"], _canon(json.loads(row["metadata_json"])))
        if new_vals != old_vals:
            conn.execute(
                "UPDATE installations SET device_label = ?, app_version = ?, channel = ?, status = ?, metadata_json = ?, updated_at = ? WHERE installation_id = ?",
                (*new_vals, _now(), installation_id),
            )
            _audit(conn, actor, "installation.update", "installation", installation_id, {"status": new_vals[3], "channel": new_vals[2]})
        res = _install_dict(conn.execute("SELECT * FROM installations WHERE installation_id = ?", (installation_id,)).fetchone())
        _idem_store(conn, idempotency_key, actor, "installation.update", req_hash, res)
        return res


def list_installations(db_path: str | Path, actor: str, *, owner_user_id: str | None = None) -> list[dict[str, Any]]:
    """List installations (Owner sees all; Support sees assigned-ticket installations; User sees own)."""
    with _tx(db_path) as conn:
        actor_row = _require_actor(conn, actor, {"Owner", "Support", "User"})
        role = actor_row["role"]
        if role == "User":
            if owner_user_id is not None and owner_user_id != actor:
                raise AuthorizationError("Users can only list their own installations")
            rows = conn.execute("SELECT * FROM installations WHERE owner_user_id = ? ORDER BY installation_id ASC", (actor,)).fetchall()
        elif role == "Support":
            clauses = ["t.assignee_user_id = ?"]
            params: list[Any] = [actor]
            if owner_user_id is not None:
                clauses.append("i.owner_user_id = ?")
                params.append(owner_user_id)
            where = " AND ".join(clauses)
            rows = conn.execute(
                f"SELECT DISTINCT i.* FROM installations i JOIN tickets t ON t.installation_id = i.installation_id WHERE {where} ORDER BY i.installation_id ASC",
                params,
            ).fetchall()
        elif owner_user_id is not None:
            rows = conn.execute("SELECT * FROM installations WHERE owner_user_id = ? ORDER BY installation_id ASC", (owner_user_id,)).fetchall()
        else:
            rows = conn.execute("SELECT * FROM installations ORDER BY installation_id ASC").fetchall()
        return [_install_dict(r) for r in rows]


def _pick_round_robin_assignee(conn: sqlite3.Connection) -> str | None:
    pool = [r[0] for r in conn.execute("SELECT user_id FROM users WHERE role = 'Support' AND active = 1 ORDER BY user_id ASC").fetchall()]
    if not pool:
        return None
    state = conn.execute("SELECT last_assignee_user_id FROM rr_state WHERE queue_name = 'tickets'").fetchone()
    last = state[0] if state is not None else None
    chosen = pool[0] if last is None else next((u for u in pool if u > last), pool[0])
    conn.execute(
        "INSERT INTO rr_state (queue_name, last_assignee_user_id, updated_at) VALUES ('tickets', ?, ?) "
        "ON CONFLICT(queue_name) DO UPDATE SET last_assignee_user_id = excluded.last_assignee_user_id, updated_at = excluded.updated_at",
        (chosen, _now()),
    )
    return chosen


def create_ticket(
    db_path: str | Path, actor: str, subject: str, *, owner_user_id: str | None = None,
    installation_id: str | None = None, priority: str = "normal",
    metadata: dict[str, Any] | None = None, ticket_id: str | None = None, idempotency_key: str | None = None,
) -> dict[str, Any]:
    """Create a support ticket (User on own behalf only; round-robin active Support or unassigned NULL)."""
    if not isinstance(subject, str) or not subject.strip() or len(subject) > 200:
        raise ValidationError("subject must be a non-empty string up to 200 chars")
    if priority not in TICKET_PRIORITIES:
        raise ValidationError(f"Invalid priority: {priority!r}")
    target_owner = owner_user_id or actor
    _validate_id(target_owner, "owner_user_id")
    if installation_id is not None:
        _validate_id(installation_id, "installation_id")
    if ticket_id is not None:
        _validate_id(ticket_id, "ticket_id")
    extra_meta = _validate_metadata(metadata)
    payload = {"subject": subject.strip(), "owner_user_id": target_owner, "installation_id": installation_id, "priority": priority, "metadata": extra_meta, "ticket_id": ticket_id}
    with _tx(db_path, write=True) as conn:
        _require_actor(conn, actor, {"User"})
        if target_owner != actor:
            raise AuthorizationError("Users can only create tickets on their own behalf")
        cached, req_hash = _idem_lookup(conn, idempotency_key, actor, "ticket.create", payload)
        if cached is not None:
            return cached
        if installation_id is not None:
            inst = conn.execute("SELECT owner_user_id FROM installations WHERE installation_id = ?", (installation_id,)).fetchone()
            if inst is None:
                raise NotFoundError(f"Installation not found: {installation_id!r}")
            if inst["owner_user_id"] != actor:
                raise AuthorizationError("Users can only attach their own installations to tickets")
        if ticket_id is not None:
            existing = conn.execute("SELECT * FROM tickets WHERE ticket_id = ?", (ticket_id,)).fetchone()
            if existing is not None:
                if existing["owner_user_id"] != actor:
                    raise AuthorizationError("Users cannot access another user's ticket")
                if existing["subject"] == subject.strip() and existing["installation_id"] == installation_id and existing["priority"] == priority:
                    res = _ticket_dict(existing, created=False)
                    _idem_store(conn, idempotency_key, actor, "ticket.create", req_hash, res)
                    return res
                raise ValidationError(f"Ticket {ticket_id!r} already exists with different attributes")
        tid = ticket_id or f"tkt-{uuid.uuid4().hex[:12]}"
        assignee = _pick_round_robin_assignee(conn)
        now = _now()
        assignment_mode = "round_robin" if assignee is not None else "unassigned"
        full_meta = {**extra_meta, "owner_user_id": target_owner, "assignment_mode": assignment_mode, "reassignment_count": 0}
        conn.execute(
            "INSERT INTO tickets (ticket_id, owner_user_id, installation_id, assignee_user_id, subject, status, priority, metadata_json, created_at, updated_at) VALUES (?, ?, ?, ?, ?, 'open', ?, ?, ?, ?)",
            (tid, target_owner, installation_id, assignee, subject.strip(), priority, _canon(full_meta), now, now),
        )
        _audit(conn, actor, "ticket.create", "ticket", tid, {"owner_user_id": target_owner, "assignee_user_id": assignee, "priority": priority})
        res = _ticket_dict(conn.execute("SELECT * FROM tickets WHERE ticket_id = ?", (tid,)).fetchone(), created=True)
        _idem_store(conn, idempotency_key, actor, "ticket.create", req_hash, res)
        return res


def reassign_ticket(
    db_path: str | Path, actor: str, ticket_id: str, assignee_user_id: str, *,
    reason: str = "", metadata_patch: dict[str, Any] | None = None, idempotency_key: str | None = None,
) -> dict[str, Any]:
    """Reassign a ticket (Owner only, to active Support only; returns metadata-only view, no reason in audit)."""
    _validate_id(ticket_id, "ticket_id")
    _validate_id(assignee_user_id, "assignee_user_id")
    patch = _validate_metadata(metadata_patch)
    payload = {"ticket_id": ticket_id, "assignee_user_id": assignee_user_id, "metadata_patch": patch}
    with _tx(db_path, write=True) as conn:
        _require_actor(conn, actor, {"Owner"})
        cached, req_hash = _idem_lookup(conn, idempotency_key, actor, "ticket.reassign", payload)
        if cached is not None:
            return cached
        row = conn.execute("SELECT * FROM tickets WHERE ticket_id = ?", (ticket_id,)).fetchone()
        if row is None:
            raise NotFoundError(f"Ticket not found: {ticket_id!r}")
        target = conn.execute("SELECT user_id, role, active FROM users WHERE user_id = ?", (assignee_user_id,)).fetchone()
        if target is None or not target["active"] or target["role"] not in ASSIGNABLE_ROLES:
            raise ValidationError(f"Assignee {assignee_user_id!r} must be an active Support user")
        meta = json.loads(row["metadata_json"])
        if row["assignee_user_id"] == assignee_user_id and not patch:
            res = _ticket_owner_dict(row)
            _idem_store(conn, idempotency_key, actor, "ticket.reassign", req_hash, res)
            return res
        prev = row["assignee_user_id"]
        meta.update(patch)
        meta["owner_user_id"] = row["owner_user_id"]
        meta["assignment_mode"] = "manual_reassign"
        meta["reassigned_by"] = actor
        meta["reassigned_from"] = prev
        meta["reassignment_count"] = int(meta.get("reassignment_count", 0)) + 1
        conn.execute("UPDATE tickets SET assignee_user_id = ?, metadata_json = ?, updated_at = ? WHERE ticket_id = ?", (assignee_user_id, _canon(meta), _now(), ticket_id))
        _audit(conn, actor, "ticket.reassign", "ticket", ticket_id, {"from": prev, "to": assignee_user_id})
        res = _ticket_owner_dict(conn.execute("SELECT * FROM tickets WHERE ticket_id = ?", (ticket_id,)).fetchone())
        _idem_store(conn, idempotency_key, actor, "ticket.reassign", req_hash, res)
        return res


def update_ticket_status(db_path: str | Path, actor: str, ticket_id: str, status: str, *, idempotency_key: str | None = None) -> dict[str, Any]:
    """Update ticket status (assigned Support only; User may only close own ticket)."""
    _validate_id(ticket_id, "ticket_id")
    if status not in TICKET_STATUSES:
        raise ValidationError(f"Invalid status: {status!r}")
    with _tx(db_path, write=True) as conn:
        actor_row = _require_actor(conn, actor, {"Support", "User"})
        cached, req_hash = _idem_lookup(conn, idempotency_key, actor, "ticket.status", {"ticket_id": ticket_id, "status": status})
        if cached is not None:
            return cached
        row = conn.execute("SELECT * FROM tickets WHERE ticket_id = ?", (ticket_id,)).fetchone()
        if row is None:
            raise NotFoundError(f"Ticket not found: {ticket_id!r}")
        if actor_row["role"] == "Support":
            if row["assignee_user_id"] != actor:
                raise AuthorizationError("Support can only update tickets assigned to them")
        elif actor_row["role"] == "User":
            if row["owner_user_id"] != actor:
                raise AuthorizationError("Users can only update their own tickets")
            if status != "closed":
                raise AuthorizationError("Users can only close their own tickets")
        if row["status"] != status:
            conn.execute("UPDATE tickets SET status = ?, updated_at = ? WHERE ticket_id = ?", (status, _now(), ticket_id))
            _audit(conn, actor, "ticket.status_update", "ticket", ticket_id, {"from": row["status"], "to": status})
        res = _ticket_dict(conn.execute("SELECT * FROM tickets WHERE ticket_id = ?", (ticket_id,)).fetchone())
        _idem_store(conn, idempotency_key, actor, "ticket.status", req_hash, res)
        return res


def get_ticket(db_path: str | Path, actor: str, ticket_id: str) -> dict[str, Any]:
    """Fetch a single ticket with strict RBAC isolation (Owner metadata-only; Support assigned; User own)."""
    _validate_id(ticket_id, "ticket_id")
    with _tx(db_path) as conn:
        actor_row = _require_actor(conn, actor, {"Owner", "Support", "User"})
        row = conn.execute("SELECT * FROM tickets WHERE ticket_id = ?", (ticket_id,)).fetchone()
        if row is None:
            raise NotFoundError(f"Ticket not found: {ticket_id!r}")
        role = actor_row["role"]
        if role == "Owner":
            return _ticket_owner_dict(row)
        if role == "Support":
            if row["assignee_user_id"] != actor:
                raise AuthorizationError("Support can only view tickets assigned to them")
            return _ticket_dict(row)
        if row["owner_user_id"] != actor:
            raise AuthorizationError("Users can only view their own tickets")
        return _ticket_dict(row)


def list_tickets(db_path: str | Path, actor: str, *, status: str | None = None, assignee_user_id: str | None = None, owner_user_id: str | None = None) -> list[dict[str, Any]]:
    """List tickets with strict RBAC isolation (Owner metadata-only; Support assigned; User own)."""
    with _tx(db_path) as conn:
        actor_row = _require_actor(conn, actor, {"Owner", "Support", "User"})
        role = actor_row["role"]
        clauses, params = [], []
        if role == "User":
            if owner_user_id is not None and owner_user_id != actor:
                raise AuthorizationError("Users can only list their own tickets")
            clauses.append("owner_user_id = ?")
            params.append(actor)
            if assignee_user_id is not None:
                clauses.append("assignee_user_id = ?")
                params.append(assignee_user_id)
        elif role == "Support":
            if assignee_user_id is not None and assignee_user_id != actor:
                raise AuthorizationError("Support can only list tickets assigned to them")
            clauses.append("assignee_user_id = ?")
            params.append(actor)
            if owner_user_id is not None:
                clauses.append("owner_user_id = ?")
                params.append(owner_user_id)
        else:
            if owner_user_id is not None:
                clauses.append("owner_user_id = ?")
                params.append(owner_user_id)
            if assignee_user_id is not None:
                clauses.append("assignee_user_id = ?")
                params.append(assignee_user_id)
        if status is not None:
            clauses.append("status = ?")
            params.append(status)
        where = f" WHERE {' AND '.join(clauses)}" if clauses else ""
        rows = conn.execute(f"SELECT * FROM tickets{where} ORDER BY created_at ASC, ticket_id ASC", params).fetchall()
        if role == "Owner":
            return [_ticket_owner_dict(r) for r in rows]
        return [_ticket_dict(r) for r in rows]


def list_audit_events(db_path: str | Path, actor: str, *, action: str | None = None, limit: int = 100) -> list[dict[str, Any]]:
    """List append-only audit events (Owner sees all; other roles are isolated to own actor events)."""
    if not isinstance(limit, int) or not 1 <= limit <= 1000:
        raise ValidationError("limit must be an integer between 1 and 1000")
    with _tx(db_path) as conn:
        actor_row = _require_actor(conn, actor)
        role = actor_row["role"]
        clauses, params = [], []
        if role != "Owner":
            clauses.append("actor_user_id = ?")
            params.append(actor)
            if role in {"Developer", "Finance"}:
                clauses.append("target_type != 'ticket'")
        if action is not None:
            clauses.append("action = ?")
            params.append(action)
        where = f" WHERE {' AND '.join(clauses)}" if clauses else ""
        rows = conn.execute(f"SELECT * FROM audit_events{where} ORDER BY event_id ASC LIMIT ?", (*params, limit)).fetchall()
        return [
            {"event_id": r["event_id"], "occurred_at": r["occurred_at"], "actor_user_id": r["actor_user_id"],
             "action": r["action"], "target_type": r["target_type"], "target_id": r["target_id"], "details": json.loads(r["details_json"])}
            for r in rows
        ]


def summary(db_path: str | Path, actor: str) -> dict[str, Any]:
    """Return JSON-serializable aggregate counts respecting strict RBAC isolation."""
    with _tx(db_path) as conn:
        actor_row = _require_actor(conn, actor)
        role = actor_row["role"]
        if role == "Owner":
            scope = "global"
            by_role = {r: 0 for r in ROLES}
            for role_name, cnt in conn.execute("SELECT role, COUNT(*) FROM users GROUP BY role"):
                by_role[role_name] = cnt
            active_users = conn.execute("SELECT COUNT(*) FROM users WHERE active = 1").fetchone()[0]
            users_agg = {"total": sum(by_role.values()), "active": active_users, "by_role": by_role}
            inst_status = {r[0]: r[1] for r in conn.execute("SELECT status, COUNT(*) FROM installations GROUP BY status")}
            inst_chan = {r[0]: r[1] for r in conn.execute("SELECT channel, COUNT(*) FROM installations GROUP BY channel")}
            tkt_status = {r[0]: r[1] for r in conn.execute("SELECT status, COUNT(*) FROM tickets GROUP BY status")}
            tkt_assignee = {r[0]: r[1] for r in conn.execute("SELECT COALESCE(assignee_user_id, 'unassigned'), COUNT(*) FROM tickets GROUP BY assignee_user_id")}
            audit_act = {r[0]: r[1] for r in conn.execute("SELECT action, COUNT(*) FROM audit_events GROUP BY action")}
        elif role == "User":
            scope = "self"
            inst_status = {r[0]: r[1] for r in conn.execute("SELECT status, COUNT(*) FROM installations WHERE owner_user_id = ? GROUP BY status", (actor,))}
            inst_chan = {r[0]: r[1] for r in conn.execute("SELECT channel, COUNT(*) FROM installations WHERE owner_user_id = ? GROUP BY channel", (actor,))}
            tkt_status = {r[0]: r[1] for r in conn.execute("SELECT status, COUNT(*) FROM tickets WHERE owner_user_id = ? GROUP BY status", (actor,))}
            tkt_assignee = {r[0]: r[1] for r in conn.execute("SELECT COALESCE(assignee_user_id, 'unassigned'), COUNT(*) FROM tickets WHERE owner_user_id = ? GROUP BY assignee_user_id", (actor,))}
            audit_act = {r[0]: r[1] for r in conn.execute("SELECT action, COUNT(*) FROM audit_events WHERE actor_user_id = ? GROUP BY action", (actor,))}
            users_agg = {"total": 1, "active": 1, "by_role": {"User": 1}}
        elif role == "Support":
            scope = "assigned"
            inst_status = {
                r[0]: r[1]
                for r in conn.execute(
                    "SELECT status, COUNT(*) FROM installations WHERE installation_id IN "
                    "(SELECT DISTINCT installation_id FROM tickets WHERE assignee_user_id = ? AND installation_id IS NOT NULL) GROUP BY status",
                    (actor,),
                )
            }
            inst_chan = {
                r[0]: r[1]
                for r in conn.execute(
                    "SELECT channel, COUNT(*) FROM installations WHERE installation_id IN "
                    "(SELECT DISTINCT installation_id FROM tickets WHERE assignee_user_id = ? AND installation_id IS NOT NULL) GROUP BY channel",
                    (actor,),
                )
            }
            tkt_status = {r[0]: r[1] for r in conn.execute("SELECT status, COUNT(*) FROM tickets WHERE assignee_user_id = ? GROUP BY status", (actor,))}
            tkt_assignee = {r[0]: r[1] for r in conn.execute("SELECT COALESCE(assignee_user_id, 'unassigned'), COUNT(*) FROM tickets WHERE assignee_user_id = ? GROUP BY assignee_user_id", (actor,))}
            audit_act = {r[0]: r[1] for r in conn.execute("SELECT action, COUNT(*) FROM audit_events WHERE actor_user_id = ? GROUP BY action", (actor,))}
            users_agg = {"total": 1, "active": 1, "by_role": {"Support": 1}}
        else:
            scope = "self"
            inst_status = {}
            inst_chan = {}
            tkt_status = {}
            tkt_assignee = {}
            audit_act = {
                r[0]: r[1]
                for r in conn.execute(
                    "SELECT action, COUNT(*) FROM audit_events WHERE actor_user_id = ? AND target_type != 'ticket' GROUP BY action",
                    (actor,),
                )
            }
            users_agg = {"total": 1, "active": 1, "by_role": {role: 1}}
        return {
            "scope": scope,
            "actor": actor,
            "actor_role": role,
            "users": users_agg,
            "installations": {"total": sum(inst_status.values()), "by_status": inst_status, "by_channel": inst_chan},
            "tickets": {"total": sum(tkt_status.values()), "by_status": tkt_status, "by_assignee": tkt_assignee},
            "audit_events": {"total": sum(audit_act.values()), "by_action": audit_act},
        }


def _parse_json_arg(raw: str | None) -> dict[str, Any] | None:
    if raw is None:
        return None
    try:
        val = json.loads(raw)
    except ValueError as exc:
        raise ValidationError(f"Invalid JSON argument: {raw!r}") from exc
    if not isinstance(val, dict):
        raise ValidationError("JSON argument must be an object")
    return val


def main(argv: list[str] | None = None) -> int:
    """CLI entrypoint for offline local-operator management operations."""
    p = argparse.ArgumentParser(prog="management", description="FlipDeX offline internal management CLI")
    p.add_argument("--db", default=os.environ.get("FLIPDEX_MGMT_DB", "management.sqlite3"), help="SQLite database path")
    p.add_argument("--actor", default=OWNER_SEED_ID, help="Acting user_id (default: owner)")
    sub = p.add_subparsers(dest="cmd", required=True)
    sub.add_parser("init")
    uc = sub.add_parser("user-create")
    uc.add_argument("user_id")
    uc.add_argument("role", choices=ROLES)
    uc.add_argument("--idempotency-key")
    ur = sub.add_parser("user-role")
    ur.add_argument("user_id")
    ur.add_argument("role", choices=ROLES)
    ur.add_argument("--idempotency-key")
    us = sub.add_parser("user-status")
    us.add_argument("user_id")
    us.add_argument("state", choices=("active", "inactive"))
    us.add_argument("--idempotency-key")
    sub.add_parser("user-list")
    ir = sub.add_parser("install-register")
    ir.add_argument("installation_id")
    ir.add_argument("--owner")
    ir.add_argument("--label", default="")
    ir.add_argument("--version", default="")
    ir.add_argument("--channel", default="stable", choices=INSTALL_CHANNELS)
    ir.add_argument("--metadata")
    ir.add_argument("--idempotency-key")
    iu = sub.add_parser("install-update")
    iu.add_argument("installation_id")
    iu.add_argument("--status", choices=INSTALL_STATUSES)
    iu.add_argument("--version")
    iu.add_argument("--channel", choices=INSTALL_CHANNELS)
    iu.add_argument("--label")
    iu.add_argument("--metadata")
    iu.add_argument("--idempotency-key")
    il = sub.add_parser("install-list")
    il.add_argument("--owner")
    tc = sub.add_parser("ticket-create")
    tc.add_argument("subject")
    tc.add_argument("--owner")
    tc.add_argument("--installation")
    tc.add_argument("--priority", default="normal", choices=TICKET_PRIORITIES)
    tc.add_argument("--ticket-id")
    tc.add_argument("--metadata")
    tc.add_argument("--idempotency-key")
    tr = sub.add_parser("ticket-reassign")
    tr.add_argument("ticket_id")
    tr.add_argument("assignee_user_id")
    tr.add_argument("--reason", default="")
    tr.add_argument("--metadata")
    tr.add_argument("--idempotency-key")
    ts = sub.add_parser("ticket-status")
    ts.add_argument("ticket_id")
    ts.add_argument("status", choices=TICKET_STATUSES)
    ts.add_argument("--idempotency-key")
    tg = sub.add_parser("ticket-get")
    tg.add_argument("ticket_id")
    tl = sub.add_parser("ticket-list")
    tl.add_argument("--status", choices=TICKET_STATUSES)
    tl.add_argument("--assignee")
    tl.add_argument("--owner")
    al = sub.add_parser("audit-list")
    al.add_argument("--action")
    al.add_argument("--limit", type=int, default=100)
    sub.add_parser("summary")

    args = p.parse_args(argv)
    try:
        dispatch = {
            "init": lambda: initialize(args.db),
            "user-create": lambda: create_user(args.db, args.actor, args.user_id, args.role, idempotency_key=args.idempotency_key),
            "user-role": lambda: update_user_role(args.db, args.actor, args.user_id, args.role, idempotency_key=args.idempotency_key),
            "user-status": lambda: set_user_status(args.db, args.actor, args.user_id, args.state == "active", idempotency_key=args.idempotency_key),
            "user-list": lambda: list_users(args.db, args.actor),
            "install-register": lambda: register_installation(args.db, args.actor, args.installation_id, args.owner, device_label=args.label, app_version=args.version, channel=args.channel, metadata=_parse_json_arg(args.metadata), idempotency_key=args.idempotency_key),
            "install-update": lambda: update_installation(args.db, args.actor, args.installation_id, status=args.status, app_version=args.version, channel=args.channel, device_label=args.label, metadata=_parse_json_arg(args.metadata), idempotency_key=args.idempotency_key),
            "install-list": lambda: list_installations(args.db, args.actor, owner_user_id=args.owner),
            "ticket-create": lambda: create_ticket(args.db, args.actor, args.subject, owner_user_id=args.owner, installation_id=args.installation, priority=args.priority, metadata=_parse_json_arg(args.metadata), ticket_id=args.ticket_id, idempotency_key=args.idempotency_key),
            "ticket-reassign": lambda: reassign_ticket(args.db, args.actor, args.ticket_id, args.assignee_user_id, reason=args.reason, metadata_patch=_parse_json_arg(args.metadata), idempotency_key=args.idempotency_key),
            "ticket-status": lambda: update_ticket_status(args.db, args.actor, args.ticket_id, args.status, idempotency_key=args.idempotency_key),
            "ticket-get": lambda: get_ticket(args.db, args.actor, args.ticket_id),
            "ticket-list": lambda: list_tickets(args.db, args.actor, status=args.status, assignee_user_id=args.assignee, owner_user_id=args.owner),
            "audit-list": lambda: list_audit_events(args.db, args.actor, action=args.action, limit=args.limit),
            "summary": lambda: summary(args.db, args.actor),
        }
        print(json.dumps(dispatch[args.cmd](), indent=2, sort_keys=True))
        return 0
    except ManagementError as exc:
        print(json.dumps({"error": type(exc).__name__, "message": str(exc)}), file=sys.stderr)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())

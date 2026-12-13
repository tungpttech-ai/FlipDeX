"""Local sandbox billing provider and entitlement service for FlipDeX.

Simulated billing only: no HTTP server, no network calls, and no real payment
transactions. Uses SQLite for state persistence, HMAC-SHA256 over raw webhook
body + timestamp for webhook authentication, and Ed25519 for time-limited
offline license verification.
"""

from __future__ import annotations

import argparse
import base64
import hashlib
import hmac
import json
import os
import secrets
import sqlite3
import sys
import time
from contextlib import closing
from dataclasses import asdict, dataclass
from typing import Any

from cryptography.exceptions import InvalidSignature
from cryptography.hazmat.primitives import serialization
from cryptography.hazmat.primitives.asymmetric.ed25519 import (
    Ed25519PrivateKey,
    Ed25519PublicKey,
)

SANDBOX_PROVIDER = "local_sandbox"
DEFAULT_MAX_DEVICES = 3
DEFAULT_WEBHOOK_TOLERANCE_SECONDS = 300
DEFAULT_LICENSE_TTL_SECONDS = 7 * 86400
DEFAULT_LICENSE_GRACE_SECONDS = 3 * 86400
DEFAULT_CLOCK_ROLLBACK_TOLERANCE_SECONDS = 300

VALID_EVENT_TYPES = frozenset(
    {
        "purchase.completed",
        "purchase.renewed",
        "purchase.refunded",
        "entitlement.revoked",
    }
)


class BillingError(Exception):
    """Base error for the local sandbox billing service."""


class WebhookSignatureError(BillingError):
    """Raised when a webhook HMAC signature or timestamp is invalid."""


class WebhookPayloadError(BillingError):
    """Raised when a webhook payload is malformed or fails validation."""


class WebhookConflictError(BillingError):
    """Raised when an event_id is reused with a different payload."""


class EntitlementNotFoundError(BillingError):
    """Raised when an entitlement cannot be found."""


class EntitlementInactiveError(BillingError):
    """Raised when an operation requires an active, non-expired entitlement."""


class DeviceLimitExceededError(BillingError):
    """Raised when registering a device exceeds the entitlement's device limit."""


class DeviceNotFoundError(BillingError):
    """Raised when a device is not registered for an entitlement."""


class DeviceNotActiveError(BillingError):
    """Raised when a device is missing or revoked for license issuance."""


@dataclass(frozen=True)
class SignedWebhook:
    """Simulated signed webhook delivery (raw body bytes + timestamp + HMAC)."""

    raw_body: bytes
    timestamp: int
    signature: str


@dataclass(frozen=True)
class WebhookResult:
    """Outcome of processing a signed webhook event."""

    event_id: str
    event_type: str
    purchase_id: str
    accepted: bool
    applied: bool
    duplicate: bool
    reason: str
    entitlement_status: str


@dataclass(frozen=True)
class LicenseCheckResult:
    """Outcome of an offline Ed25519 license check."""

    valid: bool
    status: str
    in_grace: bool
    payload: dict[str, Any] | None = None
    recommended_last_seen_ts: int | None = None


def _is_int(value: Any) -> bool:
    return type(value) is int


def _now(now: int | None) -> int:
    if now is None:
        return int(time.time())
    if not _is_int(now) or now < 0:
        raise ValueError("now must be a non-negative integer timestamp")
    return now


def _secret_bytes(secret: str | bytes) -> bytes:
    if isinstance(secret, str):
        raw = secret.encode("utf-8")
    elif isinstance(secret, (bytes, bytearray)):
        raw = bytes(secret)
    else:
        raise WebhookSignatureError("Webhook secret must be str or bytes")
    if not raw:
        raise WebhookSignatureError("Webhook secret must not be empty")
    return raw


def _b64url_encode(data: bytes) -> str:
    return base64.urlsafe_b64encode(data).rstrip(b"=").decode("ascii")


def _b64url_decode(data: str) -> bytes:
    padding = "=" * (-len(data) % 4)
    return base64.urlsafe_b64decode((data + padding).encode("ascii"))


def _connect(db_path: str | os.PathLike[str]) -> sqlite3.Connection:
    path_str = os.fspath(db_path)
    if path_str != ":memory:":
        parent = os.path.dirname(os.path.abspath(path_str))
        if parent:
            os.makedirs(parent, exist_ok=True)
    conn = sqlite3.connect(path_str)
    conn.row_factory = sqlite3.Row
    conn.execute("PRAGMA foreign_keys = ON")
    return conn


def initialize(db_path: str | os.PathLike[str]) -> None:
    """Initialize the SQLite database schema for billing and entitlements."""
    with closing(_connect(db_path)) as conn, conn:
        conn.executescript(
            """
            CREATE TABLE IF NOT EXISTS entitlements (
                purchase_id TEXT PRIMARY KEY,
                account_id TEXT NOT NULL,
                sku TEXT NOT NULL,
                status TEXT NOT NULL CHECK (
                    status IN ('active', 'expired', 'refunded', 'revoked')
                ),
                max_devices INTEGER NOT NULL CHECK (max_devices >= 1),
                purchased_at INTEGER NOT NULL,
                expires_at INTEGER,
                refunded_at INTEGER,
                last_event_ts INTEGER NOT NULL,
                last_event_id TEXT NOT NULL,
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL
            );

            CREATE INDEX IF NOT EXISTS idx_entitlements_account_sku
                ON entitlements(account_id, sku);
            CREATE INDEX IF NOT EXISTS idx_entitlements_status
                ON entitlements(status);

            CREATE TABLE IF NOT EXISTS webhook_events (
                event_id TEXT PRIMARY KEY,
                event_type TEXT NOT NULL,
                purchase_id TEXT NOT NULL,
                event_ts INTEGER NOT NULL,
                payload_sha256 TEXT NOT NULL,
                status TEXT NOT NULL CHECK (
                    status IN ('applied', 'ignored_stale', 'ignored_terminal')
                ),
                received_at INTEGER NOT NULL
            );

            CREATE INDEX IF NOT EXISTS idx_webhook_events_purchase
                ON webhook_events(purchase_id, event_ts);

            CREATE TABLE IF NOT EXISTS devices (
                purchase_id TEXT NOT NULL
                    REFERENCES entitlements(purchase_id) ON DELETE CASCADE,
                device_id TEXT NOT NULL,
                device_name TEXT NOT NULL DEFAULT '',
                status TEXT NOT NULL CHECK (status IN ('active', 'revoked')),
                activated_at INTEGER NOT NULL,
                revoked_at INTEGER,
                PRIMARY KEY (purchase_id, device_id)
            );

            CREATE INDEX IF NOT EXISTS idx_devices_status
                ON devices(purchase_id, status);

            CREATE TABLE IF NOT EXISTS licenses (
                license_id TEXT PRIMARY KEY,
                purchase_id TEXT NOT NULL
                    REFERENCES entitlements(purchase_id) ON DELETE CASCADE,
                device_id TEXT NOT NULL,
                issued_at INTEGER NOT NULL,
                expires_at INTEGER NOT NULL,
                grace_until INTEGER NOT NULL,
                revoked INTEGER NOT NULL DEFAULT 0 CHECK (revoked IN (0, 1))
            );

            CREATE INDEX IF NOT EXISTS idx_licenses_purchase_device
                ON licenses(purchase_id, device_id);
            """
        )


def summary(db_path: str | os.PathLike[str]) -> dict[str, int]:
    """Return aggregate integer counts only (no PII, IDs, or secrets)."""
    initialize(db_path)
    with closing(_connect(db_path)) as conn:
        ent_counts = {
            row["status"]: int(row["cnt"])
            for row in conn.execute(
                "SELECT status, COUNT(*) AS cnt FROM entitlements GROUP BY status"
            )
        }
        dev_counts = {
            row["status"]: int(row["cnt"])
            for row in conn.execute(
                "SELECT status, COUNT(*) AS cnt FROM devices GROUP BY status"
            )
        }
        webhook_events = int(
            conn.execute("SELECT COUNT(*) FROM webhook_events").fetchone()[0]
        )
        licenses_issued = int(
            conn.execute("SELECT COUNT(*) FROM licenses").fetchone()[0]
        )

    active_ent = ent_counts.get("active", 0)
    refunded_ent = ent_counts.get("refunded", 0)
    revoked_ent = ent_counts.get("revoked", 0)
    expired_ent = ent_counts.get("expired", 0)
    active_dev = dev_counts.get("active", 0)
    revoked_dev = dev_counts.get("revoked", 0)

    return {
        "entitlements": active_ent + refunded_ent + revoked_ent + expired_ent,
        "active_entitlements": active_ent,
        "refunded_entitlements": refunded_ent,
        "revoked_entitlements": revoked_ent,
        "expired_entitlements": expired_ent,
        "devices": active_dev + revoked_dev,
        "active_devices": active_dev,
        "revoked_devices": revoked_dev,
        "webhook_events": webhook_events,
        "licenses_issued": licenses_issued,
    }


def sign_webhook(raw_body: bytes, secret: str | bytes, timestamp: int) -> str:
    """Compute an HMAC-SHA256 signature over '<timestamp>.<raw_body>'."""
    if not isinstance(raw_body, (bytes, bytearray)):
        raise WebhookSignatureError("raw_body must be bytes")
    if not _is_int(timestamp) or timestamp < 0:
        raise WebhookSignatureError("timestamp must be a non-negative integer")
    key = _secret_bytes(secret)
    signed_payload = f"{timestamp}.".encode("utf-8") + bytes(raw_body)
    digest = hmac.new(key, signed_payload, hashlib.sha256).hexdigest()
    return f"v1={digest}"


def verify_webhook_signature(
    raw_body: bytes,
    signature: str,
    secret: str | bytes,
    timestamp: int,
    *,
    now: int | None = None,
    max_skew_seconds: int = DEFAULT_WEBHOOK_TOLERANCE_SECONDS,
) -> None:
    """Verify HMAC-SHA256 signature over raw body + timestamp within skew window."""
    if not isinstance(raw_body, (bytes, bytearray)):
        raise WebhookSignatureError("raw_body must be bytes")
    if not isinstance(signature, str) or not signature:
        raise WebhookSignatureError("signature must be a non-empty string")
    if not _is_int(timestamp) or timestamp < 0:
        raise WebhookSignatureError("timestamp must be a non-negative integer")
    if not _is_int(max_skew_seconds) or max_skew_seconds < 0:
        raise WebhookSignatureError("max_skew_seconds must be a non-negative integer")

    current_ts = _now(now)
    if abs(current_ts - timestamp) > max_skew_seconds:
        raise WebhookSignatureError("Webhook timestamp outside allowed tolerance")

    expected = sign_webhook(bytes(raw_body), secret, timestamp)
    expected_hex = expected.removeprefix("v1=")
    provided = signature.strip()
    if provided.startswith("v1="):
        valid = hmac.compare_digest(expected, provided)
    else:
        valid = hmac.compare_digest(expected_hex, provided)
    if not valid:
        raise WebhookSignatureError("Invalid webhook HMAC signature")


def build_sandbox_webhook(
    *,
    event_type: str,
    purchase_id: str,
    account_id: str,
    sku: str,
    secret: str | bytes,
    event_id: str | None = None,
    occurred_at: int | None = None,
    timestamp: int | None = None,
    expires_at: int | None = None,
    max_devices: int = DEFAULT_MAX_DEVICES,
) -> SignedWebhook:
    """Create a simulated signed webhook payload from the local sandbox provider."""
    if event_type not in VALID_EVENT_TYPES:
        raise WebhookPayloadError(f"Unsupported event_type: {event_type}")
    event_ts = _now(occurred_at)
    delivery_ts = event_ts if timestamp is None else _now(timestamp)
    payload: dict[str, Any] = {
        "provider": SANDBOX_PROVIDER,
        "sandbox": True,
        "event_id": event_id or f"evt_{secrets.token_hex(12)}",
        "event_type": event_type,
        "occurred_at": event_ts,
        "purchase_id": purchase_id,
        "account_id": account_id,
        "sku": sku,
        "max_devices": max_devices,
    }
    if expires_at is not None:
        payload["expires_at"] = expires_at
    raw_body = json.dumps(payload, sort_keys=True, separators=(",", ":")).encode(
        "utf-8"
    )
    signature = sign_webhook(raw_body, secret, delivery_ts)
    return SignedWebhook(
        raw_body=raw_body, timestamp=delivery_ts, signature=signature
    )


def _validate_webhook_payload(payload: Any) -> dict[str, Any]:
    if not isinstance(payload, dict):
        raise WebhookPayloadError("Webhook payload must be a JSON object")

    provider = payload.get("provider", SANDBOX_PROVIDER)
    if provider != SANDBOX_PROVIDER:
        raise WebhookPayloadError(
            f"Only {SANDBOX_PROVIDER} provider is supported (got {provider!r})"
        )
    if payload.get("sandbox", True) is not True:
        raise WebhookPayloadError("Real non-sandbox transactions are not permitted")

    for field in ("event_id", "event_type", "purchase_id", "account_id", "sku"):
        val = payload.get(field)
        if not isinstance(val, str) or not val.strip():
            raise WebhookPayloadError(f"Missing or invalid string field: {field}")

    if payload["event_type"] not in VALID_EVENT_TYPES:
        raise WebhookPayloadError(f"Unsupported event_type: {payload['event_type']}")

    occurred_at = payload.get("occurred_at")
    if not _is_int(occurred_at) or occurred_at < 0:
        raise WebhookPayloadError("occurred_at must be a non-negative integer")

    expires_at = payload.get("expires_at")
    if expires_at is not None and (not _is_int(expires_at) or expires_at < 0):
        raise WebhookPayloadError("expires_at must be a non-negative integer or null")

    max_devices = payload.get("max_devices", DEFAULT_MAX_DEVICES)
    if not _is_int(max_devices) or max_devices < 1:
        raise WebhookPayloadError("max_devices must be an integer >= 1")

    return {
        "event_id": payload["event_id"],
        "event_type": payload["event_type"],
        "occurred_at": occurred_at,
        "purchase_id": payload["purchase_id"],
        "account_id": payload["account_id"],
        "sku": payload["sku"],
        "expires_at": expires_at,
        "max_devices": max_devices,
    }


def process_webhook(
    db_path: str | os.PathLike[str],
    raw_body: bytes,
    signature: str,
    timestamp: int,
    secret: str | bytes,
    *,
    now: int | None = None,
    max_skew_seconds: int = DEFAULT_WEBHOOK_TOLERANCE_SECONDS,
) -> WebhookResult:
    """Verify and process a signed local sandbox webhook idempotently."""
    current_ts = _now(now)
    verify_webhook_signature(
        raw_body=raw_body,
        signature=signature,
        secret=secret,
        timestamp=timestamp,
        now=current_ts,
        max_skew_seconds=max_skew_seconds,
    )

    try:
        parsed = json.loads(bytes(raw_body).decode("utf-8"))
    except (UnicodeDecodeError, json.JSONDecodeError) as exc:
        raise WebhookPayloadError("Webhook raw body is not valid UTF-8 JSON") from exc

    data = _validate_webhook_payload(parsed)
    payload_hash = hashlib.sha256(bytes(raw_body)).hexdigest()

    initialize(db_path)
    with closing(_connect(db_path)) as conn, conn:
        existing_event = conn.execute(
            """
            SELECT event_id, event_type, purchase_id, payload_sha256, status
            FROM webhook_events
            WHERE event_id = ?
            """,
            (data["event_id"],),
        ).fetchone()

        if existing_event is not None:
            if existing_event["payload_sha256"] != payload_hash:
                raise WebhookConflictError(
                    f"event_id {data['event_id']!r} already exists with a different payload"
                )
            ent_row = conn.execute(
                "SELECT status FROM entitlements WHERE purchase_id = ?",
                (data["purchase_id"],),
            ).fetchone()
            ent_status = ent_row["status"] if ent_row is not None else "unknown"
            return WebhookResult(
                event_id=data["event_id"],
                event_type=data["event_type"],
                purchase_id=data["purchase_id"],
                accepted=True,
                applied=False,
                duplicate=True,
                reason="duplicate_event",
                entitlement_status=ent_status,
            )

        ent = conn.execute(
            "SELECT * FROM entitlements WHERE purchase_id = ?",
            (data["purchase_id"],),
        ).fetchone()

        # Rule 1: Refund is strictly terminal.
        if ent is not None and ent["status"] == "refunded":
            conn.execute(
                """
                INSERT INTO webhook_events (
                    event_id, event_type, purchase_id, event_ts,
                    payload_sha256, status, received_at
                ) VALUES (?, ?, ?, ?, ?, 'ignored_terminal', ?)
                """,
                (
                    data["event_id"],
                    data["event_type"],
                    data["purchase_id"],
                    data["occurred_at"],
                    payload_hash,
                    current_ts,
                ),
            )
            return WebhookResult(
                event_id=data["event_id"],
                event_type=data["event_type"],
                purchase_id=data["purchase_id"],
                accepted=True,
                applied=False,
                duplicate=False,
                reason="refund_terminal",
                entitlement_status="refunded",
            )

        # Rule 2: Stale events (older than last applied event) are ignored.
        if ent is not None and data["occurred_at"] < ent["last_event_ts"]:
            conn.execute(
                """
                INSERT INTO webhook_events (
                    event_id, event_type, purchase_id, event_ts,
                    payload_sha256, status, received_at
                ) VALUES (?, ?, ?, ?, ?, 'ignored_stale', ?)
                """,
                (
                    data["event_id"],
                    data["event_type"],
                    data["purchase_id"],
                    data["occurred_at"],
                    payload_hash,
                    current_ts,
                ),
            )
            return WebhookResult(
                event_id=data["event_id"],
                event_type=data["event_type"],
                purchase_id=data["purchase_id"],
                accepted=True,
                applied=False,
                duplicate=False,
                reason="stale_event",
                entitlement_status=ent["status"],
            )

        event_type = data["event_type"]
        if event_type in ("purchase.completed", "purchase.renewed"):
            new_status = "active"
            refunded_at = None
        elif event_type == "purchase.refunded":
            new_status = "refunded"
            refunded_at = data["occurred_at"]
        elif event_type == "entitlement.revoked":
            new_status = "revoked"
            refunded_at = None
        else:
            raise WebhookPayloadError(f"Unsupported event_type: {event_type}")

        if ent is None:
            conn.execute(
                """
                INSERT INTO entitlements (
                    purchase_id, account_id, sku, status, max_devices,
                    purchased_at, expires_at, refunded_at,
                    last_event_ts, last_event_id, created_at, updated_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                (
                    data["purchase_id"],
                    data["account_id"],
                    data["sku"],
                    new_status,
                    data["max_devices"],
                    data["occurred_at"],
                    data["expires_at"],
                    refunded_at,
                    data["occurred_at"],
                    data["event_id"],
                    current_ts,
                    current_ts,
                ),
            )
        else:
            new_expires_at = (
                data["expires_at"]
                if data["expires_at"] is not None
                else ent["expires_at"]
            )
            new_max_devices = (
                data["max_devices"]
                if event_type in ("purchase.completed", "purchase.renewed")
                else ent["max_devices"]
            )
            conn.execute(
                """
                UPDATE entitlements
                SET status = ?,
                    expires_at = ?,
                    refunded_at = COALESCE(?, refunded_at),
                    max_devices = ?,
                    last_event_ts = ?,
                    last_event_id = ?,
                    updated_at = ?
                WHERE purchase_id = ?
                """,
                (
                    new_status,
                    new_expires_at,
                    refunded_at,
                    new_max_devices,
                    data["occurred_at"],
                    data["event_id"],
                    current_ts,
                    data["purchase_id"],
                ),
            )

        if new_status in ("refunded", "revoked"):
            conn.execute(
                """
                UPDATE devices
                SET status = 'revoked', revoked_at = COALESCE(revoked_at, ?)
                WHERE purchase_id = ? AND status = 'active'
                """,
                (current_ts, data["purchase_id"]),
            )
            conn.execute(
                "UPDATE licenses SET revoked = 1 WHERE purchase_id = ?",
                (data["purchase_id"],),
            )

        conn.execute(
            """
            INSERT INTO webhook_events (
                event_id, event_type, purchase_id, event_ts,
                payload_sha256, status, received_at
            ) VALUES (?, ?, ?, ?, ?, 'applied', ?)
            """,
            (
                data["event_id"],
                data["event_type"],
                data["purchase_id"],
                data["occurred_at"],
                payload_hash,
                current_ts,
            ),
        )

        return WebhookResult(
            event_id=data["event_id"],
            event_type=data["event_type"],
            purchase_id=data["purchase_id"],
            accepted=True,
            applied=True,
            duplicate=False,
            reason="applied",
            entitlement_status=new_status,
        )


def _is_entitlement_active(row: sqlite3.Row, current_ts: int) -> bool:
    if row["status"] != "active":
        return False
    if row["expires_at"] is not None and row["expires_at"] <= current_ts:
        return False
    return True


def _effective_status(row: sqlite3.Row, current_ts: int) -> str:
    if row["status"] == "active" and row["expires_at"] is not None:
        if row["expires_at"] <= current_ts:
            return "expired"
    return str(row["status"])


def get_entitlement(
    db_path: str | os.PathLike[str],
    purchase_id: str,
    *,
    now: int | None = None,
) -> dict[str, Any] | None:
    """Return entitlement details and its devices, or None if not found."""
    current_ts = _now(now)
    initialize(db_path)
    with closing(_connect(db_path)) as conn:
        row = conn.execute(
            "SELECT * FROM entitlements WHERE purchase_id = ?", (purchase_id,)
        ).fetchone()
        if row is None:
            return None
        devices = [
            dict(d)
            for d in conn.execute(
                """
                SELECT device_id, device_name, status, activated_at, revoked_at
                FROM devices
                WHERE purchase_id = ?
                ORDER BY activated_at ASC, device_id ASC
                """,
                (purchase_id,),
            )
        ]
    result = dict(row)
    result["effective_status"] = _effective_status(row, current_ts)
    result["devices"] = devices
    return result


def register_device(
    db_path: str | os.PathLike[str],
    purchase_id: str,
    device_id: str,
    device_name: str = "",
    *,
    now: int | None = None,
) -> dict[str, Any]:
    """Activate a device on an active entitlement while enforcing max_devices."""
    if not isinstance(device_id, str) or not device_id.strip():
        raise ValueError("device_id must be a non-empty string")
    current_ts = _now(now)
    initialize(db_path)
    with closing(_connect(db_path)) as conn, conn:
        ent = conn.execute(
            "SELECT * FROM entitlements WHERE purchase_id = ?", (purchase_id,)
        ).fetchone()
        if ent is None:
            raise EntitlementNotFoundError(f"Unknown purchase_id: {purchase_id}")
        if not _is_entitlement_active(ent, current_ts):
            raise EntitlementInactiveError(
                f"Entitlement {purchase_id!r} is {_effective_status(ent, current_ts)}"
            )

        existing = conn.execute(
            "SELECT * FROM devices WHERE purchase_id = ? AND device_id = ?",
            (purchase_id, device_id),
        ).fetchone()
        if existing is not None and existing["status"] == "active":
            return dict(existing)

        active_count = int(
            conn.execute(
                """
                SELECT COUNT(*) FROM devices
                WHERE purchase_id = ? AND status = 'active'
                """,
                (purchase_id,),
            ).fetchone()[0]
        )
        if active_count >= ent["max_devices"]:
            raise DeviceLimitExceededError(
                f"Device limit ({ent['max_devices']}) reached for {purchase_id!r}"
            )

        if existing is None:
            conn.execute(
                """
                INSERT INTO devices (
                    purchase_id, device_id, device_name, status, activated_at, revoked_at
                ) VALUES (?, ?, ?, 'active', ?, NULL)
                """,
                (purchase_id, device_id, device_name, current_ts),
            )
        else:
            conn.execute(
                """
                UPDATE devices
                SET status = 'active',
                    device_name = ?,
                    activated_at = ?,
                    revoked_at = NULL
                WHERE purchase_id = ? AND device_id = ?
                """,
                (
                    device_name or existing["device_name"],
                    current_ts,
                    purchase_id,
                    device_id,
                ),
            )

        row = conn.execute(
            "SELECT * FROM devices WHERE purchase_id = ? AND device_id = ?",
            (purchase_id, device_id),
        ).fetchone()
        return dict(row)


def revoke_device(
    db_path: str | os.PathLike[str],
    purchase_id: str,
    device_id: str,
    *,
    now: int | None = None,
) -> dict[str, Any]:
    """Revoke a registered device and its issued licenses, freeing a device slot."""
    current_ts = _now(now)
    initialize(db_path)
    with closing(_connect(db_path)) as conn, conn:
        existing = conn.execute(
            "SELECT * FROM devices WHERE purchase_id = ? AND device_id = ?",
            (purchase_id, device_id),
        ).fetchone()
        if existing is None:
            raise DeviceNotFoundError(
                f"Device {device_id!r} not found for purchase {purchase_id!r}"
            )
        if existing["status"] != "revoked":
            conn.execute(
                """
                UPDATE devices
                SET status = 'revoked', revoked_at = ?
                WHERE purchase_id = ? AND device_id = ?
                """,
                (current_ts, purchase_id, device_id),
            )
        conn.execute(
            """
            UPDATE licenses
            SET revoked = 1
            WHERE purchase_id = ? AND device_id = ?
            """,
            (purchase_id, device_id),
        )
        row = conn.execute(
            "SELECT * FROM devices WHERE purchase_id = ? AND device_id = ?",
            (purchase_id, device_id),
        ).fetchone()
        return dict(row)


def list_devices(
    db_path: str | os.PathLike[str], purchase_id: str
) -> list[dict[str, Any]]:
    """List all devices (active and revoked) for a purchase."""
    initialize(db_path)
    with closing(_connect(db_path)) as conn:
        return [
            dict(row)
            for row in conn.execute(
                """
                SELECT purchase_id, device_id, device_name, status, activated_at, revoked_at
                FROM devices
                WHERE purchase_id = ?
                ORDER BY activated_at ASC, device_id ASC
                """,
                (purchase_id,),
            )
        ]


def restore_purchase(
    db_path: str | os.PathLike[str],
    account_id: str,
    *,
    sku: str | None = None,
    device_id: str | None = None,
    device_name: str = "",
    now: int | None = None,
) -> dict[str, Any]:
    """Restore active, non-expired entitlements for an account (and optional SKU).

    If device_id is supplied, activates the device on each restored entitlement
    (enforcing device limits). Refunded, revoked, and expired entitlements are
    never restored.
    """
    if not isinstance(account_id, str) or not account_id.strip():
        raise ValueError("account_id must be a non-empty string")
    current_ts = _now(now)
    initialize(db_path)
    with closing(_connect(db_path)) as conn:
        if sku is None:
            rows = conn.execute(
                """
                SELECT * FROM entitlements
                WHERE account_id = ?
                ORDER BY purchased_at DESC, purchase_id ASC
                """,
                (account_id,),
            ).fetchall()
        else:
            rows = conn.execute(
                """
                SELECT * FROM entitlements
                WHERE account_id = ? AND sku = ?
                ORDER BY purchased_at DESC, purchase_id ASC
                """,
                (account_id, sku),
            ).fetchall()

    active_rows = [r for r in rows if _is_entitlement_active(r, current_ts)]
    restored_list: list[dict[str, Any]] = []
    activated_devices: list[dict[str, Any]] = []

    for row in active_rows:
        ent_dict = dict(row)
        ent_dict["effective_status"] = "active"
        if device_id is not None:
            dev = register_device(
                db_path,
                row["purchase_id"],
                device_id,
                device_name=device_name,
                now=current_ts,
            )
            activated_devices.append(dev)
        restored_list.append(ent_dict)

    return {
        "restored": len(restored_list) > 0,
        "account_id": account_id,
        "entitlements": restored_list,
        "activated_devices": activated_devices,
    }


def generate_ed25519_keypair() -> tuple[bytes, bytes]:
    """Generate a fresh Ed25519 (private_pem, public_pem) keypair."""
    private_key = Ed25519PrivateKey.generate()
    private_pem = private_key.private_bytes(
        encoding=serialization.Encoding.PEM,
        format=serialization.PrivateFormat.PKCS8,
        encryption_algorithm=serialization.NoEncryption(),
    )
    public_pem = private_key.public_key().public_bytes(
        encoding=serialization.Encoding.PEM,
        format=serialization.PublicFormat.SubjectPublicKeyInfo,
    )
    return private_pem, public_pem


def _load_private_key(key: bytes | Ed25519PrivateKey) -> Ed25519PrivateKey:
    if isinstance(key, Ed25519PrivateKey):
        return key
    loaded = serialization.load_pem_private_key(key, password=None)
    if not isinstance(loaded, Ed25519PrivateKey):
        raise ValueError("Provided key is not an Ed25519 private key")
    return loaded


def _load_public_key(key: bytes | Ed25519PublicKey) -> Ed25519PublicKey:
    if isinstance(key, Ed25519PublicKey):
        return key
    loaded = serialization.load_pem_public_key(key)
    if not isinstance(loaded, Ed25519PublicKey):
        raise ValueError("Provided key is not an Ed25519 public key")
    return loaded


def issue_offline_license(
    db_path: str | os.PathLike[str],
    purchase_id: str,
    device_id: str,
    private_key: bytes | Ed25519PrivateKey,
    *,
    ttl_seconds: int = DEFAULT_LICENSE_TTL_SECONDS,
    grace_seconds: int = DEFAULT_LICENSE_GRACE_SECONDS,
    now: int | None = None,
) -> str:
    """Issue a time-limited, Ed25519-signed offline license token for a device."""
    if not _is_int(ttl_seconds) or ttl_seconds <= 0:
        raise ValueError("ttl_seconds must be a positive integer")
    if not _is_int(grace_seconds) or grace_seconds < 0:
        raise ValueError("grace_seconds must be a non-negative integer")

    current_ts = _now(now)
    signer = _load_private_key(private_key)
    initialize(db_path)

    with closing(_connect(db_path)) as conn, conn:
        ent = conn.execute(
            "SELECT * FROM entitlements WHERE purchase_id = ?", (purchase_id,)
        ).fetchone()
        if ent is None:
            raise EntitlementNotFoundError(f"Unknown purchase_id: {purchase_id}")
        if not _is_entitlement_active(ent, current_ts):
            raise EntitlementInactiveError(
                f"Entitlement {purchase_id!r} is {_effective_status(ent, current_ts)}"
            )

        dev = conn.execute(
            "SELECT * FROM devices WHERE purchase_id = ? AND device_id = ?",
            (purchase_id, device_id),
        ).fetchone()
        if dev is None or dev["status"] != "active":
            raise DeviceNotActiveError(
                f"Device {device_id!r} is not active on purchase {purchase_id!r}"
            )

        expires_at = current_ts + ttl_seconds
        if ent["expires_at"] is not None:
            expires_at = min(expires_at, int(ent["expires_at"]))
        if expires_at <= current_ts:
            raise EntitlementInactiveError(
                f"Entitlement {purchase_id!r} has already expired"
            )
        grace_until = expires_at + grace_seconds
        license_id = f"lic_{secrets.token_hex(12)}"

        conn.execute(
            """
            INSERT INTO licenses (
                license_id, purchase_id, device_id,
                issued_at, expires_at, grace_until, revoked
            ) VALUES (?, ?, ?, ?, ?, ?, 0)
            """,
            (
                license_id,
                purchase_id,
                device_id,
                current_ts,
                expires_at,
                grace_until,
            ),
        )

        payload = {
            "version": 1,
            "sandbox": True,
            "license_id": license_id,
            "purchase_id": ent["purchase_id"],
            "account_id": ent["account_id"],
            "sku": ent["sku"],
            "device_id": device_id,
            "issued_at": current_ts,
            "not_before": current_ts,
            "expires_at": expires_at,
            "grace_until": grace_until,
        }

    payload_bytes = json.dumps(payload, sort_keys=True, separators=(",", ":")).encode(
        "utf-8"
    )
    signature = signer.sign(payload_bytes)
    return f"{_b64url_encode(payload_bytes)}.{_b64url_encode(signature)}"


def verify_offline_license(
    token: str,
    public_key: bytes | Ed25519PublicKey,
    *,
    device_id: str,
    now: int | None = None,
    last_seen_ts: int | None = None,
    max_clock_rollback_seconds: int = DEFAULT_CLOCK_ROLLBACK_TOLERANCE_SECONDS,
    expected_sku: str | None = None,
) -> LicenseCheckResult:
    """Verify an Ed25519-signed offline license token without network or DB.

    Checks cryptographic signature, payload schema, device binding, optional SKU,
    clock rollback (against last_seen_ts and token not_before/issued_at), and
    time-limited expiration + grace period.
    """
    current_ts = _now(now)
    if last_seen_ts is not None and (not _is_int(last_seen_ts) or last_seen_ts < 0):
        raise ValueError("last_seen_ts must be a non-negative integer or None")
    if not _is_int(max_clock_rollback_seconds) or max_clock_rollback_seconds < 0:
        raise ValueError("max_clock_rollback_seconds must be a non-negative integer")

    verifier = _load_public_key(public_key)

    if not isinstance(token, str) or token.count(".") != 1:
        return LicenseCheckResult(valid=False, status="malformed_token", in_grace=False)

    payload_part, sig_part = token.split(".", 1)
    try:
        payload_bytes = _b64url_decode(payload_part)
        sig_bytes = _b64url_decode(sig_part)
    except (ValueError, UnicodeEncodeError):
        return LicenseCheckResult(valid=False, status="malformed_token", in_grace=False)

    try:
        verifier.verify(sig_bytes, payload_bytes)
    except InvalidSignature:
        return LicenseCheckResult(
            valid=False, status="invalid_signature", in_grace=False
        )

    try:
        payload = json.loads(payload_bytes.decode("utf-8"))
    except (UnicodeDecodeError, json.JSONDecodeError):
        return LicenseCheckResult(valid=False, status="malformed_token", in_grace=False)

    if not isinstance(payload, dict):
        return LicenseCheckResult(valid=False, status="malformed_token", in_grace=False)

    str_fields = ("license_id", "purchase_id", "account_id", "sku", "device_id")
    int_fields = ("issued_at", "not_before", "expires_at", "grace_until")
    if any(not isinstance(payload.get(f), str) or not payload[f] for f in str_fields):
        return LicenseCheckResult(valid=False, status="malformed_token", in_grace=False)
    if any(not _is_int(payload.get(f)) or payload[f] < 0 for f in int_fields):
        return LicenseCheckResult(valid=False, status="malformed_token", in_grace=False)
    if payload["grace_until"] < payload["expires_at"]:
        return LicenseCheckResult(valid=False, status="malformed_token", in_grace=False)

    if payload["device_id"] != device_id:
        return LicenseCheckResult(
            valid=False, status="device_mismatch", in_grace=False, payload=payload
        )

    if expected_sku is not None and payload["sku"] != expected_sku:
        return LicenseCheckResult(
            valid=False, status="sku_mismatch", in_grace=False, payload=payload
        )

    # Clock rollback detection:
    # 1. Local monotonic high-water mark regressed beyond tolerance.
    # 2. Device clock is earlier than license issuance/not_before beyond tolerance.
    if (
        last_seen_ts is not None
        and current_ts < last_seen_ts - max_clock_rollback_seconds
    ):
        return LicenseCheckResult(
            valid=False,
            status="clock_rollback",
            in_grace=False,
            payload=payload,
            recommended_last_seen_ts=last_seen_ts,
        )

    earliest_valid = max(payload["issued_at"], payload["not_before"])
    if current_ts < earliest_valid - max_clock_rollback_seconds:
        return LicenseCheckResult(
            valid=False,
            status="clock_rollback",
            in_grace=False,
            payload=payload,
            recommended_last_seen_ts=max(last_seen_ts or 0, earliest_valid),
        )

    next_last_seen = max(current_ts, last_seen_ts or 0)

    if current_ts <= payload["expires_at"]:
        return LicenseCheckResult(
            valid=True,
            status="valid",
            in_grace=False,
            payload=payload,
            recommended_last_seen_ts=next_last_seen,
        )

    if current_ts <= payload["grace_until"]:
        return LicenseCheckResult(
            valid=True,
            status="grace",
            in_grace=True,
            payload=payload,
            recommended_last_seen_ts=next_last_seen,
        )

    return LicenseCheckResult(
        valid=False,
        status="expired",
        in_grace=False,
        payload=payload,
        recommended_last_seen_ts=next_last_seen,
    )


def _resolve_cli_secret(cli_secret: str | None) -> str:
    if cli_secret:
        return cli_secret
    env_secret = os.environ.get("BILLING_WEBHOOK_SECRET")
    if env_secret:
        return env_secret
    return secrets.token_hex(32)


def _build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        prog="billing.py",
        description="Local sandbox billing provider and entitlement CLI (no real transactions).",
    )
    parser.add_argument(
        "--db",
        default=os.environ.get("BILLING_DB", "billing_sandbox.sqlite3"),
        help="Path to SQLite database (default: $BILLING_DB or billing_sandbox.sqlite3)",
    )
    parser.add_argument(
        "--secret",
        default=None,
        help="HMAC webhook secret (default: $BILLING_WEBHOOK_SECRET or ephemeral per command)",
    )

    sub = parser.add_subparsers(dest="command", required=True)

    sub.add_parser("init", help="Initialize the SQLite database schema")

    p_buy = sub.add_parser("purchase", help="Simulate a signed sandbox purchase webhook")
    p_buy.add_argument("--account-id", required=True, help="Account identifier")
    p_buy.add_argument("--sku", default="flipdex_pro", help="Product SKU")
    p_buy.add_argument("--purchase-id", default=None, help="Purchase ID (auto if omitted)")
    p_buy.add_argument("--event-id", default=None, help="Webhook event ID (auto if omitted)")
    p_buy.add_argument(
        "--max-devices",
        type=int,
        default=DEFAULT_MAX_DEVICES,
        help="Maximum active devices allowed",
    )
    p_buy.add_argument(
        "--expires-in",
        type=int,
        default=None,
        help="Optional entitlement duration in seconds from now",
    )
    p_buy.add_argument(
        "--device-id",
        default=None,
        help="Optional device ID to register immediately after purchase",
    )
    p_buy.add_argument("--device-name", default="", help="Optional device label")

    p_ref = sub.add_parser("refund", help="Simulate a signed sandbox refund webhook")
    p_ref.add_argument("--purchase-id", required=True, help="Purchase ID to refund")
    p_ref.add_argument("--account-id", default=None, help="Account ID (inferred if omitted)")
    p_ref.add_argument("--sku", default=None, help="SKU (inferred if omitted)")
    p_ref.add_argument("--event-id", default=None, help="Webhook event ID (auto if omitted)")

    p_status = sub.add_parser("status", help="Inspect summary counts and optional purchase status")
    p_status.add_argument("--purchase-id", default=None, help="Specific purchase ID to inspect")
    p_status.add_argument("--account-id", default=None, help="Specific account ID to inspect")

    p_restore = sub.add_parser("restore", help="Restore active purchases for an account")
    p_restore.add_argument("--account-id", required=True, help="Account identifier")
    p_restore.add_argument("--sku", default=None, help="Optional SKU filter")
    p_restore.add_argument("--device-id", default=None, help="Optional device to activate")
    p_restore.add_argument("--device-name", default="", help="Optional device label")

    p_rev = sub.add_parser("revoke-device", help="Revoke a device on an entitlement")
    p_rev.add_argument("--purchase-id", required=True, help="Purchase ID")
    p_rev.add_argument("--device-id", required=True, help="Device ID to revoke")

    return parser


def main(argv: list[str] | None = None) -> int:
    """Entry point for the local sandbox billing CLI."""
    parser = _build_parser()
    args = parser.parse_args(argv)
    now_ts = int(time.time())

    try:
        if args.command == "init":
            initialize(args.db)
            print(json.dumps({"initialized": True, "summary": summary(args.db)}, indent=2))
            return 0

        if args.command == "purchase":
            secret = _resolve_cli_secret(args.secret)
            purchase_id = args.purchase_id or f"sandbox_{secrets.token_hex(8)}"
            expires_at = (
                now_ts + args.expires_in if args.expires_in is not None else None
            )
            signed = build_sandbox_webhook(
                event_type="purchase.completed",
                purchase_id=purchase_id,
                account_id=args.account_id,
                sku=args.sku,
                secret=secret,
                event_id=args.event_id,
                occurred_at=now_ts,
                timestamp=now_ts,
                expires_at=expires_at,
                max_devices=args.max_devices,
            )
            res = process_webhook(
                args.db,
                signed.raw_body,
                signed.signature,
                signed.timestamp,
                secret,
                now=now_ts,
            )
            out: dict[str, Any] = {"webhook": asdict(res)}
            if args.device_id and res.entitlement_status == "active":
                out["device"] = register_device(
                    args.db,
                    purchase_id,
                    args.device_id,
                    device_name=args.device_name,
                    now=now_ts,
                )
            out["summary"] = summary(args.db)
            print(json.dumps(out, indent=2))
            return 0

        if args.command == "refund":
            secret = _resolve_cli_secret(args.secret)
            existing = get_entitlement(args.db, args.purchase_id, now=now_ts)
            account_id = args.account_id or (
                existing["account_id"] if existing is not None else "unknown_account"
            )
            sku = args.sku or (
                existing["sku"] if existing is not None else "flipdex_pro"
            )
            signed = build_sandbox_webhook(
                event_type="purchase.refunded",
                purchase_id=args.purchase_id,
                account_id=account_id,
                sku=sku,
                secret=secret,
                event_id=args.event_id,
                occurred_at=now_ts,
                timestamp=now_ts,
            )
            res = process_webhook(
                args.db,
                signed.raw_body,
                signed.signature,
                signed.timestamp,
                secret,
                now=now_ts,
            )
            print(
                json.dumps(
                    {"webhook": asdict(res), "summary": summary(args.db)}, indent=2
                )
            )
            return 0

        if args.command == "status":
            out = {"summary": summary(args.db)}
            if args.purchase_id:
                out["entitlement"] = get_entitlement(
                    args.db, args.purchase_id, now=now_ts
                )
            if args.account_id:
                out["account_restore"] = restore_purchase(
                    args.db, args.account_id, now=now_ts
                )
            print(json.dumps(out, indent=2))
            return 0

        if args.command == "restore":
            res = restore_purchase(
                args.db,
                args.account_id,
                sku=args.sku,
                device_id=args.device_id,
                device_name=args.device_name,
                now=now_ts,
            )
            print(json.dumps(res, indent=2))
            return 0

        if args.command == "revoke-device":
            dev = revoke_device(
                args.db, args.purchase_id, args.device_id, now=now_ts
            )
            print(json.dumps({"device": dev, "summary": summary(args.db)}, indent=2))
            return 0
    except BillingError as exc:
        print(json.dumps({"error": type(exc).__name__, "message": str(exc)}), file=sys.stderr)
        return 1

    return 1


if __name__ == "__main__":
    raise SystemExit(main())

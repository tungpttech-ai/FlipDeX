"""Local release manifest management for FlipDeX.

Provides offline-only Ed25519 manifest signing and verification using external
PEM key paths, monotonic version rollback prevention, deterministic staged
rollout evaluation, and an allowlisted feature-flag resolver with offline-safe
defaults. Performs no network access and publishes no artifacts.
"""

from __future__ import annotations

import argparse
import base64
from dataclasses import asdict, dataclass
from datetime import datetime, timedelta, timezone
import hashlib
import json
import os
from pathlib import Path
import re
import sys
from typing import Any, Callable, Mapping, Sequence

from cryptography.exceptions import InvalidSignature
from cryptography.hazmat.primitives import serialization
from cryptography.hazmat.primitives.asymmetric.ed25519 import (
    Ed25519PrivateKey,
    Ed25519PublicKey,
)

MANIFEST_VERSION = 1
SIGNATURE_ALGORITHM = "ed25519"
DEFAULT_APP_ID = "dev.flipdex"
DEFAULT_CHANNEL = "internal"
DEFAULT_MIN_SDK = 34
DEFAULT_EXPIRY_DAYS = 30

ALLOWED_CHANNELS: frozenset[str] = frozenset({"internal", "alpha", "beta", "stable"})

OFFLINE_FEATURE_DEFAULTS: dict[str, bool] = {
    "dex_virtual_display": True,
    "cover_launcher": True,
    "three_screen_mode": True,
    "touchpad_deck": True,
    "hdmi_play_billing_handoff": False,
    "crash_reporting": False,
    "staged_rollout_beta_ui": False,
}

FEATURE_ALLOWLIST: frozenset[str] = frozenset(OFFLINE_FEATURE_DEFAULTS.keys())

_SHA256_RE = re.compile(r"^[0-9a-f]{64}$")
_APP_ID_RE = re.compile(r"^[a-zA-Z][a-zA-Z0-9_]*(\.[a-zA-Z][a-zA-Z0-9_]*)+$")


class ReleaseError(Exception):
    """Base error for local release management."""


class ManifestValidationError(ReleaseError):
    """Raised when a manifest payload or envelope fails schema validation."""


class SignatureVerificationError(ReleaseError):
    """Raised when an Ed25519 manifest signature is invalid or key ID mismatches."""


class RollbackError(ReleaseError):
    """Raised when a release attempts to downgrade or replay a disallowed version."""


class ArtifactMismatchError(ReleaseError):
    """Raised when a local artifact file does not match manifest hash or size."""


class ManifestExpiredError(ReleaseError):
    """Raised when a manifest's expires_at timestamp has passed."""


@dataclass(frozen=True)
class RolloutDecision:
    eligible: bool
    bucket: int
    percentage: int
    reason: str


def _is_strict_int(value: Any) -> bool:
    return isinstance(value, int) and not isinstance(value, bool)


def _utc_now_iso() -> str:
    return datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


def _parse_iso_utc(value: Any, *, field_name: str = "released_at") -> datetime:
    if not isinstance(value, str) or not value.strip():
        raise ManifestValidationError(f"{field_name} must be a non-empty ISO-8601 UTC string")
    try:
        parsed = datetime.fromisoformat(value.replace("Z", "+00:00"))
    except ValueError as exc:
        raise ManifestValidationError(f"invalid {field_name} timestamp: {value!r}") from exc
    if parsed.tzinfo is None:
        raise ManifestValidationError(f"{field_name} must include timezone information")
    return parsed.astimezone(timezone.utc)


def _validate_iso_utc(value: Any, *, field_name: str = "released_at") -> str:
    _parse_iso_utc(value, field_name=field_name)
    return value


def _resolve_now(now: datetime | str | Callable[[], datetime] | None) -> datetime:
    if now is None:
        return datetime.now(timezone.utc)
    if callable(now):
        now = now()
    if isinstance(now, str):
        return _parse_iso_utc(now, field_name="now")
    if isinstance(now, datetime):
        if now.tzinfo is None:
            raise ValueError("now must include timezone information")
        return now.astimezone(timezone.utc)
    raise TypeError("now must be a timezone-aware datetime, ISO-8601 string, callable, or None")


def canonical_json_bytes(data: Mapping[str, Any]) -> bytes:
    """Serialize a JSON mapping deterministically for Ed25519 signing/verification."""
    return json.dumps(
        data,
        sort_keys=True,
        separators=(",", ":"),
        ensure_ascii=False,
    ).encode("utf-8")


def public_key_id(public_key: Ed25519PublicKey) -> str:
    """Return a deterministic 16-hex-char fingerprint for an Ed25519 public key."""
    raw = public_key.public_bytes(
        encoding=serialization.Encoding.Raw,
        format=serialization.PublicFormat.Raw,
    )
    return hashlib.sha256(raw).hexdigest()[:16]


def generate_keypair(
    private_key_path: str | os.PathLike[str],
    public_key_path: str | os.PathLike[str],
    *,
    force: bool = False,
) -> dict[str, str]:
    """Generate an Ed25519 PEM keypair at external file paths.

    The private key is written with mode 0600. Existing files are never
    overwritten unless force=True.
    """
    priv_path = Path(private_key_path)
    pub_path = Path(public_key_path)

    if not force:
        if priv_path.exists():
            raise FileExistsError(f"private key already exists: {priv_path}")
        if pub_path.exists():
            raise FileExistsError(f"public key already exists: {pub_path}")

    private_key = Ed25519PrivateKey.generate()
    public_key = private_key.public_key()

    priv_pem = private_key.private_bytes(
        encoding=serialization.Encoding.PEM,
        format=serialization.PrivateFormat.PKCS8,
        encryption_algorithm=serialization.NoEncryption(),
    )
    pub_pem = public_key.public_bytes(
        encoding=serialization.Encoding.PEM,
        format=serialization.PublicFormat.SubjectPublicKeyInfo,
    )

    priv_path.parent.mkdir(parents=True, exist_ok=True)
    pub_path.parent.mkdir(parents=True, exist_ok=True)

    flags = os.O_WRONLY | os.O_CREAT | (os.O_TRUNC if force else os.O_EXCL)
    fd = os.open(priv_path, flags, 0o600)
    with os.fdopen(fd, "wb") as fh:
        fh.write(priv_pem)
    os.chmod(priv_path, 0o600)

    pub_path.write_bytes(pub_pem)
    os.chmod(pub_path, 0o644)

    return {
        "key_id": public_key_id(public_key),
        "private_key": str(priv_path),
        "public_key": str(pub_path),
    }


def load_private_key(
    private_key_path: str | os.PathLike[str],
    *,
    password: bytes | None = None,
) -> Ed25519PrivateKey:
    """Load an Ed25519 private key from an external PEM path."""
    data = Path(private_key_path).read_bytes()
    key = serialization.load_pem_private_key(data, password=password)
    if not isinstance(key, Ed25519PrivateKey):
        raise ReleaseError("key file does not contain an Ed25519 private key")
    return key


def load_public_key(public_key_path: str | os.PathLike[str]) -> Ed25519PublicKey:
    """Load an Ed25519 public key from an external PEM path."""
    data = Path(public_key_path).read_bytes()
    key = serialization.load_pem_public_key(data)
    if not isinstance(key, Ed25519PublicKey):
        raise ReleaseError("key file does not contain an Ed25519 public key")
    return key


def compute_artifact_metadata(artifact_path: str | os.PathLike[str]) -> dict[str, Any]:
    """Hash a local artifact file with SHA-256 and return manifest artifact metadata."""
    path = Path(artifact_path)
    if not path.is_file():
        raise ReleaseError(f"artifact file not found: {path}")
    digest = hashlib.sha256()
    size = 0
    with path.open("rb") as fh:
        while chunk := fh.read(65536):
            digest.update(chunk)
            size += len(chunk)
    return {
        "filename": path.name,
        "sha256": digest.hexdigest(),
        "size_bytes": size,
    }


def validate_features(features: Mapping[str, Any]) -> dict[str, bool]:
    """Validate feature overrides against FEATURE_ALLOWLIST and strict booleans."""
    if not isinstance(features, Mapping):
        raise ManifestValidationError("features must be a mapping")
    validated: dict[str, bool] = {}
    for key, value in features.items():
        if not isinstance(key, str) or key not in FEATURE_ALLOWLIST:
            raise ManifestValidationError(f"feature not in allowlist: {key!r}")
        if not isinstance(value, bool):
            raise ManifestValidationError(f"feature {key!r} must be a boolean")
        validated[key] = value
    return validated


def validate_payload(payload: Any) -> dict[str, Any]:
    """Validate and normalize a release manifest payload."""
    if not isinstance(payload, Mapping):
        raise ManifestValidationError("payload must be an object")

    app_id = payload.get("app_id")
    if not isinstance(app_id, str) or not _APP_ID_RE.match(app_id):
        raise ManifestValidationError(f"invalid app_id: {app_id!r}")

    channel = payload.get("channel")
    if not isinstance(channel, str) or channel not in ALLOWED_CHANNELS:
        raise ManifestValidationError(f"channel must be one of {sorted(ALLOWED_CHANNELS)}")

    version_code = payload.get("version_code")
    if not _is_strict_int(version_code) or version_code < 1:
        raise ManifestValidationError("version_code must be an integer >= 1")

    revision = payload.get("revision")
    if not _is_strict_int(revision) or revision < 1:
        raise ManifestValidationError("revision must be an integer >= 1")

    version_name = payload.get("version_name")
    if not isinstance(version_name, str) or not version_name.strip():
        raise ManifestValidationError("version_name must be a non-empty string")

    min_sdk = payload.get("min_sdk")
    if not _is_strict_int(min_sdk) or min_sdk < 1:
        raise ManifestValidationError("min_sdk must be an integer >= 1")

    released_at = _validate_iso_utc(payload.get("released_at"), field_name="released_at")
    released_dt = _parse_iso_utc(released_at, field_name="released_at")
    expires_at = _validate_iso_utc(payload.get("expires_at"), field_name="expires_at")
    expires_dt = _parse_iso_utc(expires_at, field_name="expires_at")
    if expires_dt <= released_dt:
        raise ManifestValidationError("expires_at must be after released_at")

    artifact = payload.get("artifact")
    if not isinstance(artifact, Mapping):
        raise ManifestValidationError("artifact must be an object")
    filename = artifact.get("filename")
    if not isinstance(filename, str) or not filename.strip() or "/" in filename or "\\" in filename:
        raise ManifestValidationError("artifact.filename must be a clean basename")
    sha256_hex = artifact.get("sha256")
    if not isinstance(sha256_hex, str) or not _SHA256_RE.match(sha256_hex):
        raise ManifestValidationError("artifact.sha256 must be 64 lowercase hex characters")
    size_bytes = artifact.get("size_bytes")
    if not _is_strict_int(size_bytes) or size_bytes < 0:
        raise ManifestValidationError("artifact.size_bytes must be an integer >= 0")

    rollout = payload.get("rollout")
    if not isinstance(rollout, Mapping):
        raise ManifestValidationError("rollout must be an object")
    percentage = rollout.get("percentage")
    if not _is_strict_int(percentage) or not (0 <= percentage <= 100):
        raise ManifestValidationError("rollout.percentage must be an integer between 0 and 100")
    salt = rollout.get("salt")
    if not isinstance(salt, str) or not salt.strip():
        raise ManifestValidationError("rollout.salt must be a non-empty string")
    allowlisted = rollout.get("allowlisted_install_ids", [])
    if not isinstance(allowlisted, list) or not all(
        isinstance(item, str) and item.strip() for item in allowlisted
    ):
        raise ManifestValidationError(
            "rollout.allowlisted_install_ids must be a list of non-empty strings"
        )

    features = validate_features(payload.get("features", {}))

    notes = payload.get("notes", "")
    if not isinstance(notes, str):
        raise ManifestValidationError("notes must be a string")

    return {
        "app_id": app_id,
        "channel": channel,
        "version_code": version_code,
        "revision": revision,
        "version_name": version_name,
        "min_sdk": min_sdk,
        "released_at": released_at,
        "expires_at": expires_at,
        "artifact": {
            "filename": filename,
            "sha256": sha256_hex,
            "size_bytes": size_bytes,
        },
        "rollout": {
            "percentage": percentage,
            "salt": salt,
            "allowlisted_install_ids": list(allowlisted),
        },
        "features": features,
        "notes": notes,
    }


def build_payload(
    *,
    version_code: int,
    version_name: str,
    artifact: Mapping[str, Any],
    revision: int | None = None,
    app_id: str = DEFAULT_APP_ID,
    channel: str = DEFAULT_CHANNEL,
    min_sdk: int = DEFAULT_MIN_SDK,
    released_at: str | None = None,
    expires_at: str | None = None,
    rollout_percentage: int = 100,
    rollout_salt: str | None = None,
    allowlisted_install_ids: Sequence[str] = (),
    features: Mapping[str, bool] | None = None,
    notes: str = "",
) -> dict[str, Any]:
    """Construct and validate a release manifest payload."""
    released_at_value = released_at or _utc_now_iso()
    if expires_at is None:
        released_dt = _parse_iso_utc(released_at_value, field_name="released_at")
        expires_at_value = (released_dt + timedelta(days=DEFAULT_EXPIRY_DAYS)).strftime("%Y-%m-%dT%H:%M:%SZ")
    else:
        expires_at_value = expires_at
    raw_payload: dict[str, Any] = {
        "app_id": app_id,
        "channel": channel,
        "version_code": version_code,
        "revision": version_code if revision is None else revision,
        "version_name": version_name,
        "min_sdk": min_sdk,
        "released_at": released_at_value,
        "expires_at": expires_at_value,
        "artifact": dict(artifact),
        "rollout": {
            "percentage": rollout_percentage,
            "salt": rollout_salt or f"{channel}-v{version_code}",
            "allowlisted_install_ids": list(allowlisted_install_ids),
        },
        "features": dict(features or {}),
        "notes": notes,
    }
    return validate_payload(raw_payload)


def sign_manifest(
    payload: Mapping[str, Any],
    private_key: Ed25519PrivateKey,
) -> dict[str, Any]:
    """Validate a payload and return a signed release manifest envelope."""
    normalized = validate_payload(payload)
    message = canonical_json_bytes(normalized)
    sig_bytes = private_key.sign(message)
    return {
        "manifest_version": MANIFEST_VERSION,
        "payload": normalized,
        "signature": {
            "algorithm": SIGNATURE_ALGORITHM,
            "key_id": public_key_id(private_key.public_key()),
            "value": base64.b64encode(sig_bytes).decode("ascii"),
        },
    }


def verify_manifest(
    manifest: Any,
    public_key: Ed25519PublicKey,
    *,
    artifact_path: str | os.PathLike[str] | None = None,
    now: datetime | str | Callable[[], datetime] | None = None,
) -> dict[str, Any]:
    """Verify manifest schema, Ed25519 signature, expiry, and optional local artifact.

    Returns the validated payload dict on success.
    """
    if not isinstance(manifest, Mapping):
        raise ManifestValidationError("manifest must be an object")
    if not _is_strict_int(manifest.get("manifest_version")) or manifest.get("manifest_version") != MANIFEST_VERSION:
        raise ManifestValidationError(f"unsupported manifest_version: {manifest.get('manifest_version')!r}")

    payload = manifest.get("payload")
    validate_payload(payload)

    signature = manifest.get("signature")
    if not isinstance(signature, Mapping):
        raise ManifestValidationError("signature must be an object")
    if signature.get("algorithm") != SIGNATURE_ALGORITHM:
        raise ManifestValidationError(f"unsupported signature algorithm: {signature.get('algorithm')!r}")

    expected_key_id = public_key_id(public_key)
    actual_key_id = signature.get("key_id")
    if actual_key_id != expected_key_id:
        raise SignatureVerificationError(
            f"key_id mismatch: manifest has {actual_key_id!r}, expected {expected_key_id!r}"
        )

    sig_b64 = signature.get("value")
    if not isinstance(sig_b64, str):
        raise SignatureVerificationError("signature.value must be a base64 string")
    try:
        sig_bytes = base64.b64decode(sig_b64.encode("ascii"), validate=True)
    except Exception as exc:
        raise SignatureVerificationError("signature.value is not valid base64") from exc
    if len(sig_bytes) != 64:
        raise SignatureVerificationError("Ed25519 signature must be 64 bytes")

    # Sign/verify over the exact payload object present in the manifest.
    message = canonical_json_bytes(payload)
    try:
        public_key.verify(sig_bytes, message)
    except InvalidSignature as exc:
        raise SignatureVerificationError("Ed25519 signature verification failed") from exc

    current_time = _resolve_now(now)
    expires_dt = _parse_iso_utc(payload["expires_at"], field_name="expires_at")
    if current_time >= expires_dt:
        raise ManifestExpiredError(
            f"manifest expired at {payload['expires_at']} "
            f"(now={current_time.strftime('%Y-%m-%dT%H:%M:%SZ')})"
        )

    if artifact_path is not None:
        actual = compute_artifact_metadata(artifact_path)
        expected = payload["artifact"]
        if actual["size_bytes"] != expected["size_bytes"] or actual["sha256"] != expected["sha256"]:
            raise ArtifactMismatchError(
                f"artifact mismatch: expected sha256={expected['sha256']} size={expected['size_bytes']}, "
                f"got sha256={actual['sha256']} size={actual['size_bytes']}"
            )

    return dict(payload)


def _extract_payload(manifest_or_payload: Mapping[str, Any]) -> Mapping[str, Any]:
    if "payload" in manifest_or_payload and isinstance(manifest_or_payload["payload"], Mapping):
        return manifest_or_payload["payload"]
    return manifest_or_payload


def payload_sha256(manifest_or_payload: Mapping[str, Any]) -> str:
    """Return the canonical SHA-256 hex digest of a validated manifest payload."""
    normalized = validate_payload(_extract_payload(manifest_or_payload))
    return hashlib.sha256(canonical_json_bytes(normalized)).hexdigest()


def check_rollback(
    manifest_or_payload: Mapping[str, Any],
    current_version_code: int,
    *,
    allow_same: bool = False,
    current_revision: int | None = None,
    current_payload_sha256: str | None = None,
) -> None:
    """Prevent version downgrade, stale revision, and same-revision payload mutation.

    Same-version staged rollout updates are permitted when ``revision`` strictly
    increases over ``current_revision``. Replaying the same ``revision`` with a
    different payload digest is always rejected, even when ``allow_same=True``.
    """
    if not _is_strict_int(current_version_code) or current_version_code < 0:
        raise ValueError("current_version_code must be an integer >= 0")
    if current_revision is not None and (not _is_strict_int(current_revision) or current_revision < 0):
        raise ValueError("current_revision must be an integer >= 0")

    payload = _extract_payload(manifest_or_payload)
    incoming = payload.get("version_code")
    if not _is_strict_int(incoming) or incoming < 1:
        raise ManifestValidationError("payload.version_code must be an integer >= 1")
    incoming_revision = payload.get("revision")
    if not _is_strict_int(incoming_revision) or incoming_revision < 1:
        raise ManifestValidationError("payload.revision must be an integer >= 1")

    if incoming < current_version_code:
        raise RollbackError(
            f"rollback rejected: incoming version_code {incoming} < current {current_version_code}"
        )

    if current_revision is not None:
        if incoming_revision < current_revision:
            raise RollbackError(
                f"stale revision rejected: incoming revision {incoming_revision} < current {current_revision}"
            )
        if incoming_revision == current_revision:
            if current_payload_sha256 is not None:
                incoming_digest = payload_sha256(payload)
                if incoming_digest != current_payload_sha256:
                    raise RollbackError(
                        f"conflicting payload rejected: revision {incoming_revision} has a different payload"
                    )
            if incoming != current_version_code and current_revision > 0:
                raise RollbackError(
                    f"conflicting revision rejected: version_code {incoming} reused revision {incoming_revision}"
                )
            if not allow_same and incoming == current_version_code:
                raise RollbackError(
                    f"replay rejected: incoming version_code {incoming} (revision {incoming_revision}) "
                    f"== current {current_version_code} (revision {current_revision})"
                )
            return
        # incoming_revision > current_revision and incoming >= current_version_code:
        # allowed, including same-version staged rollout updates.
        return

    if not allow_same and incoming == current_version_code:
        raise RollbackError(
            f"replay rejected: incoming version_code {incoming} == current {current_version_code}"
        )


def _state_key(payload: Mapping[str, Any]) -> str:
    return f"{payload['app_id']}:{payload['channel']}"


def load_rollback_state(state_path: str | os.PathLike[str]) -> dict[str, dict[str, Any]]:
    """Load per-(app_id:channel) highest accepted version/revision state from a local JSON file."""
    path = Path(state_path)
    if not path.exists():
        return {}
    raw = json.loads(path.read_text(encoding="utf-8"))
    if not isinstance(raw, Mapping) or not isinstance(raw.get("versions"), Mapping):
        raise ReleaseError("invalid rollback state file format")
    entries: dict[str, dict[str, Any]] = {}
    for key, val in raw["versions"].items():
        if not isinstance(key, str):
            raise ReleaseError(f"invalid rollback state entry for {key!r}")
        if _is_strict_int(val) and val >= 0:
            # Backwards-compatible legacy state entry storing only version_code.
            entries[key] = {
                "version_code": val,
                "revision": val,
                "payload_sha256": None,
            }
        elif isinstance(val, Mapping):
            v_code = val.get("version_code")
            rev = val.get("revision")
            digest = val.get("payload_sha256")
            if not _is_strict_int(v_code) or v_code < 0:
                raise ReleaseError(f"invalid rollback state version_code for {key!r}")
            if not _is_strict_int(rev) or rev < 0:
                raise ReleaseError(f"invalid rollback state revision for {key!r}")
            if digest is not None and (not isinstance(digest, str) or not _SHA256_RE.match(digest)):
                raise ReleaseError(f"invalid rollback state payload_sha256 for {key!r}")
            entries[key] = {
                "version_code": v_code,
                "revision": rev,
                "payload_sha256": digest,
            }
        else:
            raise ReleaseError(f"invalid rollback state entry for {key!r}")
    return entries


def check_and_update_rollback_state(
    manifest_or_payload: Mapping[str, Any],
    state_path: str | os.PathLike[str],
    *,
    allow_same: bool = False,
    update: bool = False,
) -> int:
    """Validate monotonic version/revision against a local state file and optionally persist it."""
    payload = validate_payload(_extract_payload(manifest_or_payload))
    entries = load_rollback_state(state_path)
    key = _state_key(payload)
    current_entry = entries.get(key)
    current_version = current_entry["version_code"] if current_entry else 0
    current_revision = current_entry["revision"] if current_entry else 0
    current_digest = current_entry["payload_sha256"] if current_entry else None

    check_rollback(
        payload,
        current_version,
        allow_same=allow_same,
        current_revision=current_revision,
        current_payload_sha256=current_digest,
    )

    incoming = int(payload["version_code"])
    incoming_revision = int(payload["revision"])
    incoming_digest = payload_sha256(payload)
    if update and incoming >= current_version and incoming_revision >= current_revision:
        entries[key] = {
            "version_code": incoming,
            "revision": incoming_revision,
            "payload_sha256": incoming_digest,
        }
        path = Path(state_path)
        path.parent.mkdir(parents=True, exist_ok=True)
        tmp_path = path.with_suffix(path.suffix + ".tmp")
        tmp_path.write_text(
            json.dumps({"versions": entries}, sort_keys=True, indent=2) + "\n",
            encoding="utf-8",
        )
        os.replace(tmp_path, path)
    return incoming


def compute_rollout_bucket(
    *,
    salt: str,
    app_id: str,
    channel: str,
    version_code: int,
    install_id: str,
) -> int:
    """Compute a deterministic rollout bucket in [0, 99] for an install ID."""
    if not isinstance(install_id, str) or not install_id.strip():
        raise ValueError("install_id must be a non-empty string")
    seed = f"{salt}:{app_id}:{channel}:{version_code}:{install_id}".encode("utf-8")
    digest = hashlib.sha256(seed).digest()
    return int.from_bytes(digest[:8], "big") % 100


def evaluate_rollout(
    manifest_or_payload: Mapping[str, Any],
    install_id: str,
) -> RolloutDecision:
    """Evaluate whether an install_id is eligible for a manifest's staged rollout."""
    payload = validate_payload(_extract_payload(manifest_or_payload))
    rollout = payload["rollout"]
    percentage = rollout["percentage"]
    bucket = compute_rollout_bucket(
        salt=rollout["salt"],
        app_id=payload["app_id"],
        channel=payload["channel"],
        version_code=payload["version_code"],
        install_id=install_id,
    )
    if percentage == 0:
        return RolloutDecision(False, bucket, percentage, "halted")
    if install_id in rollout["allowlisted_install_ids"]:
        return RolloutDecision(True, bucket, percentage, "allowlisted")
    if percentage == 100:
        return RolloutDecision(True, bucket, percentage, "full_rollout")
    if bucket < percentage:
        return RolloutDecision(True, bucket, percentage, "in_cohort")
    return RolloutDecision(False, bucket, percentage, "outside_cohort")


def resolve_features(
    manifest_or_payload: Mapping[str, Any] | None = None,
    *,
    eligible: bool = True,
) -> dict[str, bool]:
    """Resolve effective allowlisted feature flags with offline-safe defaults.

    When offline (manifest_or_payload is None) or when the device is not
    eligible for the staged rollout, returns OFFLINE_FEATURE_DEFAULTS unchanged.
    """
    resolved = dict(OFFLINE_FEATURE_DEFAULTS)
    if manifest_or_payload is None or not eligible:
        return resolved
    payload = _extract_payload(manifest_or_payload)
    overrides = validate_features(payload.get("features", {}))
    resolved.update(overrides)
    return resolved


def _parse_feature_arg(raw: str) -> tuple[str, bool]:
    if "=" not in raw:
        raise ValueError(f"feature must be KEY=true|false, got {raw!r}")
    key, value = raw.split("=", 1)
    key = key.strip()
    lowered = value.strip().lower()
    if lowered == "true":
        return key, True
    if lowered == "false":
        return key, False
    raise ValueError(f"feature value must be 'true' or 'false', got {value!r}")


def _build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        prog="releases.py",
        description="FlipDeX local release manifest signer, verifier, and rollout evaluator.",
    )
    sub = parser.add_subparsers(dest="command", required=True)

    p_keygen = sub.add_parser("keygen", help="Generate an Ed25519 keypair at external paths.")
    p_keygen.add_argument("--private-key", required=True, help="External output path for PEM private key.")
    p_keygen.add_argument("--public-key", required=True, help="External output path for PEM public key.")
    p_keygen.add_argument("--force", action="store_true", help="Overwrite existing key files.")

    p_sign = sub.add_parser("sign", help="Create and sign a local release manifest JSON.")
    p_sign.add_argument("--private-key", required=True, help="External PEM private key path.")
    p_sign.add_argument("--output", required=True, help="Output manifest JSON path.")
    p_sign.add_argument("--app-id", default=DEFAULT_APP_ID)
    p_sign.add_argument("--channel", default=DEFAULT_CHANNEL, choices=sorted(ALLOWED_CHANNELS))
    p_sign.add_argument("--version-code", type=int, required=True)
    p_sign.add_argument("--revision", type=int, default=None, help="Positive manifest revision (default: version_code).")
    p_sign.add_argument("--version-name", required=True)
    p_sign.add_argument("--min-sdk", type=int, default=DEFAULT_MIN_SDK)
    p_sign.add_argument("--released-at", default=None, help="ISO-8601 UTC timestamp (default: now).")
    p_sign.add_argument("--expires-at", default=None, help="ISO-8601 UTC expiry timestamp (default: 30 days after released_at).")
    p_sign.add_argument("--artifact", default=None, help="Local artifact path to hash (SHA-256 + size).")
    p_sign.add_argument("--filename", default=None, help="Artifact filename (when --artifact is omitted).")
    p_sign.add_argument("--sha256", default=None, help="Artifact SHA-256 hex (when --artifact is omitted).")
    p_sign.add_argument("--size-bytes", type=int, default=None, help="Artifact size (when --artifact is omitted).")
    p_sign.add_argument("--rollout-percent", type=int, default=100)
    p_sign.add_argument("--rollout-salt", default=None)
    p_sign.add_argument("--allow-install", action="append", default=[], help="Allowlisted install ID.")
    p_sign.add_argument("--feature", action="append", default=[], help="Feature override KEY=true|false.")
    p_sign.add_argument("--notes", default="")

    p_verify = sub.add_parser("verify", help="Verify a signed manifest and optional rollback/artifact.")
    p_verify.add_argument("--public-key", required=True, help="External PEM public key path.")
    p_verify.add_argument("--manifest", required=True, help="Signed manifest JSON path.")
    p_verify.add_argument("--artifact", default=None, help="Optional local artifact path to verify.")
    p_verify.add_argument("--now", default=None, help="Optional ISO-8601 UTC clock override for expiry check.")
    p_verify.add_argument("--current-version-code", type=int, default=None)
    p_verify.add_argument("--current-revision", type=int, default=None)
    p_verify.add_argument("--allow-same-version", action="store_true")
    p_verify.add_argument("--state", default=None, help="Optional local rollback state JSON path.")
    p_verify.add_argument("--update-state", action="store_true", help="Record accepted version into --state.")

    p_eval = sub.add_parser("evaluate", help="Verify manifest, evaluate rollout, and resolve features.")
    p_eval.add_argument("--public-key", default=None, help="External PEM public key path.")
    p_eval.add_argument("--manifest", default=None, help="Signed manifest JSON path.")
    p_eval.add_argument("--install-id", default=None, help="Device/install ID for staged rollout.")
    p_eval.add_argument("--now", default=None, help="Optional ISO-8601 UTC clock override for expiry check.")
    p_eval.add_argument("--current-version-code", type=int, default=None)
    p_eval.add_argument("--current-revision", type=int, default=None)
    p_eval.add_argument("--allow-same-version", action="store_true")
    p_eval.add_argument("--offline", action="store_true", help="Return offline defaults without a manifest.")

    sub.add_parser("offline-defaults", help="Print allowlisted offline feature defaults as JSON.")
    return parser


def main(argv: Sequence[str] | None = None) -> int:
    parser = _build_parser()
    args = parser.parse_args(argv)

    try:
        if args.command == "keygen":
            result = generate_keypair(args.private_key, args.public_key, force=args.force)
            print(json.dumps(result, indent=2, sort_keys=True))
            return 0

        if args.command == "offline-defaults":
            print(json.dumps(resolve_features(None), indent=2, sort_keys=True))
            return 0

        if args.command == "sign":
            if args.artifact:
                artifact = compute_artifact_metadata(args.artifact)
            else:
                if not args.filename or not args.sha256 or args.size_bytes is None:
                    raise ReleaseError(
                        "provide --artifact PATH, or all of --filename, --sha256, and --size-bytes"
                    )
                artifact = {
                    "filename": args.filename,
                    "sha256": args.sha256,
                    "size_bytes": args.size_bytes,
                }
            features = dict(_parse_feature_arg(item) for item in args.feature)
            payload = build_payload(
                app_id=args.app_id,
                channel=args.channel,
                version_code=args.version_code,
                revision=args.revision,
                version_name=args.version_name,
                min_sdk=args.min_sdk,
                released_at=args.released_at,
                expires_at=args.expires_at,
                artifact=artifact,
                rollout_percentage=args.rollout_percent,
                rollout_salt=args.rollout_salt,
                allowlisted_install_ids=args.allow_install,
                features=features,
                notes=args.notes,
            )
            private_key = load_private_key(args.private_key)
            manifest = sign_manifest(payload, private_key)
            out_path = Path(args.output)
            out_path.parent.mkdir(parents=True, exist_ok=True)
            out_path.write_text(json.dumps(manifest, indent=2, sort_keys=True) + "\n", encoding="utf-8")
            print(json.dumps({"output": str(out_path), "key_id": manifest["signature"]["key_id"]}, sort_keys=True))
            return 0

        if args.command == "verify":
            public_key = load_public_key(args.public_key)
            manifest = json.loads(Path(args.manifest).read_text(encoding="utf-8"))
            payload = verify_manifest(manifest, public_key, artifact_path=args.artifact, now=args.now)
            if args.current_version_code is not None:
                check_rollback(
                    payload,
                    args.current_version_code,
                    allow_same=args.allow_same_version,
                    current_revision=args.current_revision,
                )
            if args.state is not None:
                check_and_update_rollback_state(
                    payload,
                    args.state,
                    allow_same=args.allow_same_version,
                    update=args.update_state,
                )
            print(
                json.dumps(
                    {
                        "verified": True,
                        "app_id": payload["app_id"],
                        "channel": payload["channel"],
                        "version_code": payload["version_code"],
                        "revision": payload["revision"],
                        "version_name": payload["version_name"],
                        "expires_at": payload["expires_at"],
                    },
                    sort_keys=True,
                )
            )
            return 0

        if args.command == "evaluate":
            if args.offline:
                print(
                    json.dumps(
                        {
                            "mode": "offline",
                            "eligible": False,
                            "features": resolve_features(None),
                        },
                        indent=2,
                        sort_keys=True,
                    )
                )
                return 0
            if not args.public_key or not args.manifest or not args.install_id:
                raise ReleaseError("evaluate requires --public-key, --manifest, and --install-id (or --offline)")
            public_key = load_public_key(args.public_key)
            manifest = json.loads(Path(args.manifest).read_text(encoding="utf-8"))
            payload = verify_manifest(manifest, public_key, now=args.now)
            if args.current_version_code is not None:
                check_rollback(
                    payload,
                    args.current_version_code,
                    allow_same=args.allow_same_version,
                    current_revision=args.current_revision,
                )
            decision = evaluate_rollout(payload, args.install_id)
            features = resolve_features(payload, eligible=decision.eligible)
            print(
                json.dumps(
                    {
                        "mode": "verified",
                        "version_code": payload["version_code"],
                        "revision": payload["revision"],
                        "version_name": payload["version_name"],
                        "expires_at": payload["expires_at"],
                        "rollout": asdict(decision),
                        "features": features,
                    },
                    indent=2,
                    sort_keys=True,
                )
            )
            return 0

        raise ReleaseError(f"unknown command: {args.command}")
    except (ReleaseError, OSError, ValueError, json.JSONDecodeError) as exc:
        print(f"error: {exc}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())

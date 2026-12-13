"""Offline CLI for importing user-provided Android support JSON into ticket management."""
from __future__ import annotations

import argparse
import importlib
import json
import re
import sys
import unicodedata
from contextlib import redirect_stderr
from pathlib import Path
from typing import Any, BinaryIO, Callable, Sequence, TextIO

MAX_BYTES = 8192
SCHEMA_VERSION = 1
CATEGORIES = frozenset({"DISPLAY", "INPUT", "COVER", "SETUP", "OTHER"})
REQUIRED_KEYS = frozenset({"schema", "id", "category", "message", "version", "sdk"})
MAX_MESSAGE_LEN = 500
MIN_SDK = 34
MAX_SDK = 999
MAX_VERSION = (1 << 63) - 1
MAX_ACTOR_LEN = 128

# Canonical lowercase RFC 4122 / 9562 random UUID (version 4, variant 8/9/a/b).
UUID_V4_RE = re.compile(
    r"^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$"
)

SubmitFn = Callable[[str, str, str, str, str], Any]


class SupportImportError(ValueError):
    """Raised when input, actor, or CLI arguments fail validation."""


def _has_disallowed_control_chars(text: str, *, allow_newline: bool) -> bool:
    for ch in text:
        if unicodedata.category(ch) == "Cc":
            if allow_newline and ch == "\n":
                continue
            return True
    return False


def _reject_duplicate_keys(pairs: list[tuple[str, Any]]) -> dict[str, Any]:
    obj: dict[str, Any] = {}
    for key, value in pairs:
        if key in obj:
            raise SupportImportError("Duplicate JSON key.")
        obj[key] = value
    return obj


def _reject_constant(_value: str) -> Any:
    raise SupportImportError("Malformed JSON constant.")


def validate_actor(actor: str) -> str:
    """Validate the trusted operator user_id provided via CLI."""
    if not isinstance(actor, str):
        raise SupportImportError("Actor user_id must be a string.")
    if not actor or actor != actor.strip():
        raise SupportImportError(
            "Actor user_id must be non-empty without leading or trailing whitespace."
        )
    if len(actor) > MAX_ACTOR_LEN:
        raise SupportImportError(f"Actor user_id exceeds {MAX_ACTOR_LEN} characters.")
    if _has_disallowed_control_chars(actor, allow_newline=False):
        raise SupportImportError("Actor user_id must not contain control characters.")
    return actor


def parse_and_validate_bytes(raw: bytes) -> dict[str, Any]:
    """Parse raw UTF-8 JSON bytes and validate all support payload constraints."""
    if not isinstance(raw, (bytes, bytearray)):
        raise SupportImportError("Input must be bytes.")
    if len(raw) == 0:
        raise SupportImportError("Input is empty.")
    if len(raw) > MAX_BYTES:
        raise SupportImportError(f"Input exceeds {MAX_BYTES} bytes.")

    try:
        text = bytes(raw).decode("utf-8")
    except UnicodeDecodeError as exc:
        raise SupportImportError("Input is not valid UTF-8.") from exc

    if _has_disallowed_control_chars(text, allow_newline=True):
        raise SupportImportError(
            "Input contains disallowed control characters (only newline is permitted)."
        )

    try:
        data = json.loads(
            text,
            object_pairs_hook=_reject_duplicate_keys,
            parse_constant=_reject_constant,
        )
    except SupportImportError:
        raise
    except (ValueError, RecursionError) as exc:
        raise SupportImportError("Malformed JSON input.") from exc

    if not isinstance(data, dict):
        raise SupportImportError("JSON root must be an object.")

    keys = set(data.keys())
    if keys != REQUIRED_KEYS:
        extra = keys - REQUIRED_KEYS
        missing = REQUIRED_KEYS - keys
        if extra and missing:
            raise SupportImportError("JSON object has missing and unexpected keys.")
        if extra:
            raise SupportImportError("JSON object contains unexpected keys.")
        raise SupportImportError("JSON object is missing required keys.")

    schema = data["schema"]
    if type(schema) is not int or schema != SCHEMA_VERSION:
        raise SupportImportError("Field 'schema' must be integer 1.")

    request_id = data["id"]
    if not isinstance(request_id, str) or not UUID_V4_RE.fullmatch(request_id):
        raise SupportImportError("Field 'id' must be a canonical lowercase UUIDv4.")

    category = data["category"]
    if not isinstance(category, str) or category not in CATEGORIES:
        raise SupportImportError(
            "Field 'category' must be one of DISPLAY, INPUT, COVER, SETUP, OTHER."
        )

    message = data["message"]
    if not isinstance(message, str):
        raise SupportImportError("Field 'message' must be a string.")
    if len(message) > MAX_MESSAGE_LEN:
        raise SupportImportError(
            f"Field 'message' must be at most {MAX_MESSAGE_LEN} characters."
        )
    if _has_disallowed_control_chars(message, allow_newline=True):
        raise SupportImportError(
            "Field 'message' contains disallowed control characters."
        )
    if not message.strip():
        raise SupportImportError("Field 'message' must be non-empty.")

    version = data["version"]
    if type(version) is not int or not (1 <= version <= MAX_VERSION):
        raise SupportImportError("Field 'version' must be a positive integer.")

    sdk = data["sdk"]
    if type(sdk) is not int or not (MIN_SDK <= sdk <= MAX_SDK):
        raise SupportImportError(f"Field 'sdk' must be an integer >= {MIN_SDK}.")

    return {
        "schema": schema,
        "id": request_id,
        "category": category,
        "message": message,
        "version": version,
        "sdk": sdk,
    }


def read_limited_bytes(stream: BinaryIO, limit: int = MAX_BYTES) -> bytes:
    """Read at most limit + 1 bytes from stream and reject payloads exceeding limit."""
    raw = stream.read(limit + 1)
    if len(raw) > limit:
        raise SupportImportError(f"Input exceeds {limit} bytes.")
    return raw


def load_payload_from_source(
    source: str,
    *,
    stdin_buffer: BinaryIO | None = None,
) -> dict[str, Any]:
    """Load and validate a support payload from a file path or '-' (stdin)."""
    if source == "-":
        stream = stdin_buffer if stdin_buffer is not None else sys.stdin.buffer
        raw = read_limited_bytes(stream, MAX_BYTES)
        return parse_and_validate_bytes(raw)

    path = Path(source)
    try:
        with path.open("rb") as handle:
            raw = read_limited_bytes(handle, MAX_BYTES)
    except OSError as exc:
        raise SupportImportError("Unable to read input file.") from exc
    return parse_and_validate_bytes(raw)


def preview_fields(payload: dict[str, Any]) -> dict[str, Any]:
    """Return safe preview metadata excluding the user message."""
    return {
        "schema": payload["schema"],
        "id": payload["id"],
        "category": payload["category"],
        "version": payload["version"],
        "sdk": payload["sdk"],
    }


def _load_submit() -> SubmitFn:
    """Import submit() from sibling module ticket_bridge at runtime."""
    try:
        if __package__:
            module = importlib.import_module(".ticket_bridge", package=__package__)
        else:
            module = importlib.import_module("ticket_bridge")
    except ImportError as exc:
        raise RuntimeError(
            "Unable to import sibling module 'ticket_bridge' for --apply."
        ) from exc

    submit_fn = getattr(module, "submit", None)
    if not callable(submit_fn):
        raise RuntimeError("Sibling module 'ticket_bridge' does not expose callable 'submit'.")
    return submit_fn


def import_support_request(
    payload: dict[str, Any],
    *,
    actor: str,
    apply: bool = False,
    db_path: str | Path | None = None,
    submit: SubmitFn | None = None,
) -> dict[str, Any]:
    """Preview (default) or apply a validated support request using a trusted actor."""
    trusted_actor = validate_actor(actor)
    safe_request = preview_fields(payload)

    if not apply:
        return {
            "mode": "preview",
            "actor": trusted_actor,
            "request": safe_request,
        }

    if db_path is None or not str(db_path).strip():
        raise SupportImportError("--db is required when using --apply.")

    submit_fn = submit if submit is not None else _load_submit()
    submit_fn(
        str(db_path),
        trusted_actor,
        payload["id"],
        payload["category"],
        payload["message"],
    )
    return {
        "mode": "apply",
        "applied": True,
        "actor": trusted_actor,
        "request": safe_request,
    }


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        description=(
            "Offline operator tool to validate and import user-provided FlipDeX "
            "support JSON from a file or stdin. Defaults to safe preview mode."
        )
    )
    parser.add_argument(
        "--actor",
        required=True,
        help="Explicit trusted operator user_id (never read from payload).",
    )
    parser.add_argument(
        "--apply",
        action="store_true",
        help="Submit the validated request via ticket_bridge.submit (idempotent by id).",
    )
    parser.add_argument(
        "--db",
        default=None,
        help="Target management database path (required with --apply).",
    )
    parser.add_argument(
        "source",
        nargs="?",
        default="-",
        help="Input JSON file path, or '-' to read from stdin (default: '-').",
    )
    return parser


def main(
    argv: Sequence[str] | None = None,
    *,
    stdin_buffer: BinaryIO | None = None,
    stdout: TextIO | None = None,
    stderr: TextIO | None = None,
    submit: SubmitFn | None = None,
) -> int:
    out = stdout if stdout is not None else sys.stdout
    err = stderr if stderr is not None else sys.stderr
    parser = build_parser()

    try:
        with redirect_stderr(err):
            args = parser.parse_args(argv)
    except SystemExit as exc:
        return exc.code if isinstance(exc.code, int) else 2

    try:
        validate_actor(args.actor)
        if args.apply and (args.db is None or not str(args.db).strip()):
            raise SupportImportError("--db is required when using --apply.")
        payload = load_payload_from_source(args.source, stdin_buffer=stdin_buffer)
        result = import_support_request(
            payload,
            actor=args.actor,
            apply=args.apply,
            db_path=args.db,
            submit=submit,
        )
    except (SupportImportError, RuntimeError) as exc:
        print(f"Error: {exc}", file=err)
        return 1

    print(json.dumps(result, indent=2, sort_keys=False), file=out)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

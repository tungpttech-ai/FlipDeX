"""Minimal local ticket submission bridge over server/management.py."""
from __future__ import annotations

from pathlib import Path

if __package__:
    from . import management
else:
    import management


def submit(
    db_path: str | Path,
    actor: str,
    request_id: str,
    category: str,
    message: str,
) -> dict[str, str]:
    """Submit a support ticket for an existing trusted local User."""
    if not isinstance(request_id, str) or not request_id:
        raise management.ValidationError("request_id must be a non-empty string")
    if not isinstance(message, str) or not message.strip():
        raise management.ValidationError("message must be a non-empty string")

    ticket = management.create_ticket(
        db_path,
        actor,
        subject=category,
        metadata={"message": message},
        ticket_id=request_id,
        idempotency_key=request_id,
    )
    return {"ticket_id": ticket["ticket_id"]}

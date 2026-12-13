"""Tests for server/ticket_bridge.py."""
from __future__ import annotations

import tempfile
import unittest
import uuid
from pathlib import Path

if __package__:
    from . import management, ticket_bridge
else:
    import management
    import ticket_bridge


class TicketBridgeTests(unittest.TestCase):
    def setUp(self) -> None:
        self._tmpdir = tempfile.TemporaryDirectory()
        self.db_path = Path(self._tmpdir.name) / "management.sqlite3"
        management.initialize(self.db_path)
        management.create_user(self.db_path, management.OWNER_SEED_ID, "support-1", "Support")
        management.create_user(self.db_path, management.OWNER_SEED_ID, "user-a", "User")
        management.create_user(self.db_path, management.OWNER_SEED_ID, "user-b", "User")

    def tearDown(self) -> None:
        self._tmpdir.cleanup()

    def test_submit_creates_ticket_and_returns_ticket_id_only(self) -> None:
        request_id = str(uuid.uuid4())
        result = ticket_bridge.submit(
            self.db_path,
            "user-a",
            request_id,
            "bug",
            "App crashes on launch",
        )
        self.assertEqual(result, {"ticket_id": request_id})
        self.assertEqual(list(result.keys()), ["ticket_id"])

        ticket = management.get_ticket(self.db_path, "user-a", request_id)
        self.assertEqual(ticket["ticket_id"], request_id)
        self.assertEqual(ticket["owner_user_id"], "user-a")
        self.assertEqual(ticket["assignee_user_id"], "support-1")
        self.assertEqual(ticket["subject"], "bug")
        self.assertEqual(ticket["metadata"]["message"], "App crashes on launch")

    def test_repeat_same_payload_is_idempotent(self) -> None:
        request_id = str(uuid.uuid4())
        first = ticket_bridge.submit(
            self.db_path,
            "user-a",
            request_id,
            "billing",
            "Duplicate invoice",
        )
        second = ticket_bridge.submit(
            self.db_path,
            "user-a",
            request_id,
            "billing",
            "Duplicate invoice",
        )
        self.assertEqual(first, {"ticket_id": request_id})
        self.assertEqual(second, {"ticket_id": request_id})
        tickets = management.list_tickets(self.db_path, "user-a")
        self.assertEqual(len(tickets), 1)
        self.assertEqual(tickets[0]["ticket_id"], request_id)

    def test_repeat_changed_payload_raises_validation_error(self) -> None:
        request_id = str(uuid.uuid4())
        ticket_bridge.submit(
            self.db_path,
            "user-a",
            request_id,
            "billing",
            "Original message",
        )

        with self.assertRaises(management.ValidationError):
            ticket_bridge.submit(
                self.db_path,
                "user-a",
                request_id,
                "billing",
                "Changed message",
            )

        with self.assertRaises(management.ValidationError):
            ticket_bridge.submit(
                self.db_path,
                "user-a",
                request_id,
                "support",
                "Original message",
            )

        with self.assertRaises(management.ValidationError):
            ticket_bridge.submit(
                self.db_path,
                "user-b",
                request_id,
                "billing",
                "Original message",
            )

        ticket = management.get_ticket(self.db_path, "user-a", request_id)
        self.assertEqual(ticket["subject"], "billing")
        self.assertEqual(ticket["metadata"]["message"], "Original message")

    def test_different_user_cannot_read_ticket(self) -> None:
        request_id = str(uuid.uuid4())
        ticket_bridge.submit(
            self.db_path,
            "user-a",
            request_id,
            "account",
            "Private ticket details",
        )

        self.assertEqual(management.get_ticket(self.db_path, "user-a", request_id)["ticket_id"], request_id)
        self.assertEqual(management.get_ticket(self.db_path, "support-1", request_id)["ticket_id"], request_id)

        with self.assertRaises(management.AuthorizationError):
            management.get_ticket(self.db_path, "user-b", request_id)
        self.assertEqual(management.list_tickets(self.db_path, "user-b"), [])

    def test_unknown_actor_and_invalid_inputs_rejected(self) -> None:
        with self.assertRaises(management.AuthorizationError):
            ticket_bridge.submit(
                self.db_path,
                "missing-user",
                str(uuid.uuid4()),
                "general",
                "Hello",
            )

        with self.assertRaises(management.ValidationError):
            ticket_bridge.submit(self.db_path, "user-a", "", "general", "Hello")

        with self.assertRaises(management.ValidationError):
            ticket_bridge.submit(self.db_path, "user-a", str(uuid.uuid4()), "general", "   ")


if __name__ == "__main__":
    unittest.main()

"""End-to-end flow tests for server/management.py using tempfile SQLite."""
from __future__ import annotations

import contextlib
import io
import json
import sqlite3
import sys
import tempfile
import unittest
from pathlib import Path

_SERVER_DIR = str(Path(__file__).resolve().parent)
if _SERVER_DIR not in sys.path:
    sys.path.insert(0, _SERVER_DIR)

import management  # noqa: E402


class ManagementFlowsTest(unittest.TestCase):
    def setUp(self) -> None:
        self._tmp = tempfile.TemporaryDirectory()
        self.db = Path(self._tmp.name) / "mgmt.sqlite3"
        init_res = management.initialize(self.db)
        self.assertTrue(init_res["created"])
        self.assertEqual(init_res["seeded_owner"], "owner")

    def tearDown(self) -> None:
        self._tmp.cleanup()

    def _run_cli(self, *argv: str) -> tuple[int, str, str]:
        out, err = io.StringIO(), io.StringIO()
        with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
            code = management.main(["--db", str(self.db), *argv])
        return code, out.getvalue(), err.getvalue()

    def test_installations_register_and_update_flows(self) -> None:
        management.create_user(self.db, "owner", "u1", "User")
        reg = management.register_installation(
            self.db, "u1", "inst-1", device_label="Mac", app_version="1.0",
            channel="stable", metadata={"os": "macos"}, idempotency_key="ik-1",
        )
        self.assertTrue(reg["created"])
        replay = management.register_installation(
            self.db, "u1", "inst-1", device_label="Mac", app_version="1.0",
            channel="stable", metadata={"os": "macos"}, idempotency_key="ik-1",
        )
        self.assertTrue(replay["created"])
        dup_same = management.register_installation(
            self.db, "u1", "inst-1", device_label="Mac", app_version="1.0",
            channel="stable", metadata={"os": "macos"},
        )
        self.assertFalse(dup_same["created"])
        with self.assertRaises(management.ValidationError):
            management.register_installation(self.db, "u1", "inst-1", app_version="2.0")
        with self.assertRaises(management.AuthorizationError):
            management.register_installation(self.db, "u1", "inst-int", channel="internal")

        upd = management.update_installation(
            self.db, "u1", "inst-1", app_version="1.1", device_label="Mac2", metadata={"arch": "arm64"}
        )
        self.assertEqual(upd["app_version"], "1.1")
        self.assertEqual(upd["metadata"], {"os": "macos", "arch": "arm64"})
        with self.assertRaises(management.AuthorizationError):
            management.update_installation(self.db, "u1", "inst-1", status="suspended")
        with self.assertRaises(management.AuthorizationError):
            management.update_installation(self.db, "u1", "inst-1", channel="beta")

        own_upd = management.update_installation(
            self.db, "owner", "inst-1", status="suspended", channel="internal"
        )
        self.assertEqual(own_upd["status"], "suspended")
        self.assertEqual(own_upd["channel"], "internal")
        with self.assertRaises(management.AuthorizationError):
            management.update_installation(self.db, "u1", "inst-1", app_version="1.2")

    def test_audit_is_append_only_and_scoped(self) -> None:
        management.create_user(self.db, "owner", "u1", "User")
        management.create_user(self.db, "owner", "dev1", "Developer")
        management.register_installation(self.db, "u1", "inst-a")
        all_events = management.list_audit_events(self.db, "owner")
        self.assertGreaterEqual(len(all_events), 4)
        u1_events = management.list_audit_events(self.db, "u1")
        self.assertEqual([e["action"] for e in u1_events], ["installation.register"])
        self.assertEqual(management.list_audit_events(self.db, "dev1"), [])

        with contextlib.closing(sqlite3.connect(self.db)) as conn:
            with self.assertRaises(sqlite3.IntegrityError):
                conn.execute("UPDATE audit_events SET action = 'tampered' WHERE event_id = 1")
            with self.assertRaises(sqlite3.IntegrityError):
                conn.execute("DELETE FROM audit_events WHERE event_id = 1")

    def test_cross_user_and_role_isolation(self) -> None:
        for uid, role in (("u1", "User"), ("u2", "User"), ("sup1", "Support"), ("sup2", "Support"), ("dev1", "Developer")):
            management.create_user(self.db, "owner", uid, role)
        management.register_installation(self.db, "u1", "inst-u1")
        t1 = management.create_ticket(self.db, "u1", "Private issue", installation_id="inst-u1", ticket_id="tkt-1")
        self.assertEqual(t1["assignee_user_id"], "sup1")

        with self.assertRaises(management.AuthorizationError):
            management.register_installation(self.db, "u2", "inst-u1")
        with self.assertRaises(management.AuthorizationError):
            management.update_installation(self.db, "u2", "inst-u1", app_version="9.9")
        with self.assertRaises(management.AuthorizationError):
            management.list_installations(self.db, "u2", owner_user_id="u1")
        with self.assertRaises(management.AuthorizationError):
            management.create_ticket(self.db, "u2", "Hijack", installation_id="inst-u1")
        with self.assertRaises(management.AuthorizationError):
            management.get_ticket(self.db, "u2", "tkt-1")
        with self.assertRaises(management.AuthorizationError):
            management.update_ticket_status(self.db, "u2", "tkt-1", "closed")
        with self.assertRaises(management.AuthorizationError):
            management.get_ticket(self.db, "sup2", "tkt-1")
        with self.assertRaises(management.AuthorizationError):
            management.update_ticket_status(self.db, "sup2", "tkt-1", "in_progress")
        with self.assertRaises(management.AuthorizationError):
            management.list_tickets(self.db, "dev1")
        self.assertEqual([u["user_id"] for u in management.list_users(self.db, "dev1")], ["dev1"])

        owner_view = management.get_ticket(self.db, "owner", "tkt-1")
        self.assertNotIn("subject", owner_view)
        self.assertNotIn("metadata", owner_view)

    def test_ticket_unassigned_round_robin_and_reassignment(self) -> None:
        management.create_user(self.db, "owner", "u1", "User")
        t_unassigned = management.create_ticket(self.db, "u1", "No support yet", ticket_id="tkt-0")
        self.assertIsNone(t_unassigned["assignee_user_id"])
        self.assertEqual(t_unassigned["metadata"]["assignment_mode"], "unassigned")

        management.create_user(self.db, "owner", "sup1", "Support")
        management.create_user(self.db, "owner", "sup2", "Support")
        management.create_user(self.db, "owner", "sup3", "Support")
        management.set_user_status(self.db, "owner", "sup3", False)

        t1 = management.create_ticket(self.db, "u1", "First", ticket_id="tkt-a")
        t2 = management.create_ticket(self.db, "u1", "Second", ticket_id="tkt-b")
        t3 = management.create_ticket(self.db, "u1", "Third", ticket_id="tkt-c")
        self.assertEqual([t1["assignee_user_id"], t2["assignee_user_id"], t3["assignee_user_id"]], ["sup1", "sup2", "sup1"])

        with self.assertRaises(management.ValidationError):
            management.reassign_ticket(self.db, "owner", "tkt-0", "sup3")
        reassigned = management.reassign_ticket(self.db, "owner", "tkt-0", "sup2", reason="triage")
        self.assertEqual(reassigned["assignee_user_id"], "sup2")
        self.assertNotIn("subject", reassigned)

        self.assertEqual(management.update_ticket_status(self.db, "sup2", "tkt-0", "in_progress")["status"], "in_progress")
        with self.assertRaises(management.AuthorizationError):
            management.update_ticket_status(self.db, "u1", "tkt-0", "resolved")
        self.assertEqual(management.update_ticket_status(self.db, "u1", "tkt-0", "closed")["status"], "closed")

    def test_last_active_owner_protection(self) -> None:
        with self.assertRaises(management.ValidationError):
            management.update_user_role(self.db, "owner", "owner", "Developer")
        with self.assertRaises(management.ValidationError):
            management.set_user_status(self.db, "owner", "owner", False)
        with contextlib.closing(sqlite3.connect(self.db)) as conn:
            with self.assertRaises(sqlite3.IntegrityError):
                conn.execute("DELETE FROM users WHERE user_id = 'owner'")
            with self.assertRaises(sqlite3.IntegrityError):
                conn.execute("UPDATE users SET active = 0 WHERE user_id = 'owner'")

        management.create_user(self.db, "owner", "owner2", "Owner")
        demoted = management.set_user_status(self.db, "owner2", "owner", False)
        self.assertFalse(demoted["active"])
        with self.assertRaises(management.ValidationError):
            management.update_user_role(self.db, "owner2", "owner2", "Support")

    def test_cli_parsing_and_error_handling(self) -> None:
        code, out, err = self._run_cli("--actor", "owner", "user-create", "u1", "User")
        self.assertEqual((code, err), (0, ""))
        self.assertEqual(json.loads(out)["user_id"], "u1")

        code, out, err = self._run_cli(
            "--actor", "u1", "install-register", "inst-cli", "--channel", "beta", "--metadata", '{"env":"qa"}'
        )
        self.assertEqual((code, err), (0, ""))
        self.assertEqual(json.loads(out)["metadata"], {"env": "qa"})

        code, _, err = self._run_cli("--actor", "u1", "install-register", "inst-bad", "--metadata", "[1,2]")
        self.assertEqual(code, 1)
        self.assertEqual(json.loads(err)["error"], "ValidationError")

        code, out, err = self._run_cli("--actor", "owner", "summary")
        self.assertEqual((code, err), (0, ""))
        self.assertEqual(json.loads(out)["scope"], "global")

        with contextlib.redirect_stderr(io.StringIO()), self.assertRaises(SystemExit) as cm:
            management.main(["--db", str(self.db), "user-create", "u2", "InvalidRole"])
        self.assertNotEqual(cm.exception.code, 0)


if __name__ == "__main__":
    unittest.main()

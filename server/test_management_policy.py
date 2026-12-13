"""Focused policy and RBAC tests for server/management.py."""
from __future__ import annotations

import io
import json
import sqlite3
import tempfile
import unittest
from contextlib import redirect_stdout
from pathlib import Path

try:
    from server import management as mgmt
except ImportError:  # pragma: no cover
    import management as mgmt


class ManagementPolicyTest(unittest.TestCase):
    def setUp(self) -> None:
        self._tmp = tempfile.TemporaryDirectory()
        self.db = Path(self._tmp.name) / "mgmt.sqlite3"
        mgmt.initialize(self.db)
        mgmt.create_user(self.db, "owner", "dev1", "Developer")
        mgmt.create_user(self.db, "owner", "fin1", "Finance")
        mgmt.create_user(self.db, "owner", "alice", "User")
        mgmt.create_user(self.db, "owner", "bob", "User")

    def tearDown(self) -> None:
        self._tmp.cleanup()

    def test_create_ticket_only_user_on_own_behalf_and_unassigned_queue(self) -> None:
        for actor in ("owner", "dev1", "fin1"):
            with self.assertRaises(mgmt.AuthorizationError):
                mgmt.create_ticket(self.db, actor, "Not allowed", owner_user_id="alice")

        mgmt.create_user(self.db, "owner", "sup1", "Support")
        with self.assertRaises(mgmt.AuthorizationError):
            mgmt.create_ticket(self.db, "sup1", "Support cannot create", owner_user_id="alice")

        # User cannot create on another user's behalf
        with self.assertRaises(mgmt.AuthorizationError):
            mgmt.create_ticket(self.db, "alice", "Spoofed owner", owner_user_id="bob")

        # Disable sup1 so no active Support exists -> unassigned NULL queue
        mgmt.set_user_status(self.db, "owner", "sup1", False)
        tkt = mgmt.create_ticket(
            self.db,
            "alice",
            "Private subject line",
            metadata={"message": "Secret user message"},
        )
        self.assertIsNone(tkt["assignee_user_id"])
        self.assertEqual(tkt["owner_user_id"], "alice")

        with sqlite3.connect(self.db) as conn:
            assignee = conn.execute(
                "SELECT assignee_user_id FROM tickets WHERE ticket_id = ?",
                (tkt["ticket_id"],),
            ).fetchone()[0]
        self.assertIsNone(assignee)

    def test_round_robin_rotates_active_support_only(self) -> None:
        mgmt.create_user(self.db, "owner", "sup1", "Support")
        mgmt.create_user(self.db, "owner", "sup2", "Support")
        mgmt.create_user(self.db, "owner", "sup3", "Support")
        mgmt.set_user_status(self.db, "owner", "sup2", False)

        t1 = mgmt.create_ticket(self.db, "alice", "Issue 1")
        t2 = mgmt.create_ticket(self.db, "alice", "Issue 2")
        t3 = mgmt.create_ticket(self.db, "alice", "Issue 3")
        self.assertEqual(
            [t1["assignee_user_id"], t2["assignee_user_id"], t3["assignee_user_id"]],
            ["sup1", "sup3", "sup1"],
        )

        # Disable all remaining active Support -> queues as NULL (never Owner/Developer)
        mgmt.set_user_status(self.db, "owner", "sup1", False)
        mgmt.set_user_status(self.db, "owner", "sup3", False)
        t4 = mgmt.create_ticket(self.db, "alice", "Issue 4")
        self.assertIsNone(t4["assignee_user_id"])

    def test_strict_ticket_rbac_for_all_roles(self) -> None:
        mgmt.create_user(self.db, "owner", "sup1", "Support")
        mgmt.create_user(self.db, "owner", "sup2", "Support")

        t1 = mgmt.create_ticket(
            self.db,
            "alice",
            "Top-secret subject A",
            metadata={"message": "Confidential user body A", "extra": "leak-check"},
        )
        t2 = mgmt.create_ticket(
            self.db,
            "bob",
            "Top-secret subject B",
            metadata={"message": "Confidential user body B"},
        )
        self.assertEqual(t1["assignee_user_id"], "sup1")
        self.assertEqual(t2["assignee_user_id"], "sup2")

        # Developer and Finance cannot read or change any ticket
        for role_actor in ("dev1", "fin1"):
            with self.assertRaises(mgmt.AuthorizationError):
                mgmt.get_ticket(self.db, role_actor, t1["ticket_id"])
            with self.assertRaises(mgmt.AuthorizationError):
                mgmt.list_tickets(self.db, role_actor)
            with self.assertRaises(mgmt.AuthorizationError):
                mgmt.update_ticket_status(self.db, role_actor, t1["ticket_id"], "in_progress")
            with self.assertRaises(mgmt.AuthorizationError):
                mgmt.reassign_ticket(self.db, role_actor, t1["ticket_id"], "sup2")
            s = mgmt.summary(self.db, role_actor)
            self.assertEqual(s["tickets"]["total"], 0)

        # Support can only read/update assigned tickets and cannot reassign
        self.assertEqual(mgmt.get_ticket(self.db, "sup1", t1["ticket_id"])["subject"], "Top-secret subject A")
        self.assertEqual([t["ticket_id"] for t in mgmt.list_tickets(self.db, "sup1")], [t1["ticket_id"]])
        with self.assertRaises(mgmt.AuthorizationError):
            mgmt.get_ticket(self.db, "sup1", t2["ticket_id"])
        with self.assertRaises(mgmt.AuthorizationError):
            mgmt.list_tickets(self.db, "sup1", assignee_user_id="sup2")
        with self.assertRaises(mgmt.AuthorizationError):
            mgmt.update_ticket_status(self.db, "sup1", t2["ticket_id"], "in_progress")
        with self.assertRaises(mgmt.AuthorizationError):
            mgmt.reassign_ticket(self.db, "sup1", t1["ticket_id"], "sup2")

        updated = mgmt.update_ticket_status(self.db, "sup1", t1["ticket_id"], "in_progress")
        self.assertEqual(updated["status"], "in_progress")

        # User can only read/close own tickets
        self.assertEqual([t["ticket_id"] for t in mgmt.list_tickets(self.db, "alice")], [t1["ticket_id"]])
        with self.assertRaises(mgmt.AuthorizationError):
            mgmt.get_ticket(self.db, "alice", t2["ticket_id"])
        with self.assertRaises(mgmt.AuthorizationError):
            mgmt.list_tickets(self.db, "alice", owner_user_id="bob")
        with self.assertRaises(mgmt.AuthorizationError):
            mgmt.update_ticket_status(self.db, "alice", t1["ticket_id"], "resolved")
        with self.assertRaises(mgmt.AuthorizationError):
            mgmt.update_ticket_status(self.db, "alice", t2["ticket_id"], "closed")
        closed = mgmt.update_ticket_status(self.db, "alice", t1["ticket_id"], "closed")
        self.assertEqual(closed["status"], "closed")

        # Owner sees metadata only (NEVER subject or arbitrary metadata/message) and cannot change status
        with self.assertRaises(mgmt.AuthorizationError):
            mgmt.update_ticket_status(self.db, "owner", t2["ticket_id"], "resolved")

        owner_get = mgmt.get_ticket(self.db, "owner", t1["ticket_id"])
        self.assertNotIn("subject", owner_get)
        self.assertNotIn("metadata", owner_get)
        self.assertNotIn("Top-secret subject A", json.dumps(owner_get))
        self.assertNotIn("Confidential user body A", json.dumps(owner_get))
        self.assertNotIn("leak-check", json.dumps(owner_get))

        owner_list = mgmt.list_tickets(self.db, "owner")
        self.assertEqual(len(owner_list), 2)
        for item in owner_list:
            self.assertNotIn("subject", item)
            self.assertNotIn("metadata", item)
        self.assertNotIn("Top-secret subject", json.dumps(owner_list))
        self.assertNotIn("Confidential user body", json.dumps(owner_list))

    def test_owner_reassign_active_support_only_and_audit_has_no_reason_or_messages(self) -> None:
        mgmt.create_user(self.db, "owner", "sup1", "Support")
        mgmt.create_user(self.db, "owner", "sup2", "Support")
        mgmt.create_user(self.db, "owner", "sup_off", "Support")
        mgmt.set_user_status(self.db, "owner", "sup_off", False)

        tkt = mgmt.create_ticket(
            self.db,
            "alice",
            "Sensitive subject text",
            metadata={"message": "Sensitive ticket message"},
        )
        self.assertEqual(tkt["assignee_user_id"], "sup1")

        # Cannot reassign to non-Support or inactive Support
        for bad_target in ("owner", "dev1", "fin1", "alice", "sup_off"):
            with self.assertRaises(mgmt.ValidationError):
                mgmt.reassign_ticket(self.db, "owner", tkt["ticket_id"], bad_target)

        # Owner reassign to active Support returns metadata-only view and strips reason from audit
        reassigned = mgmt.reassign_ticket(
            self.db,
            "owner",
            tkt["ticket_id"],
            "sup2",
            reason="Private escalation reason text",
        )
        self.assertEqual(reassigned["assignee_user_id"], "sup2")
        self.assertNotIn("subject", reassigned)
        self.assertNotIn("metadata", reassigned)
        self.assertNotIn("Sensitive subject text", json.dumps(reassigned))
        self.assertNotIn("Sensitive ticket message", json.dumps(reassigned))

        events = mgmt.list_audit_events(self.db, "owner")
        reassign_events = [e for e in events if e["action"] == "ticket.reassign"]
        self.assertEqual(len(reassign_events), 1)
        self.assertEqual(reassign_events[0]["details"], {"from": "sup1", "to": "sup2"})
        self.assertNotIn("reason", reassign_events[0]["details"])

        serialized_audit = json.dumps(events)
        self.assertNotIn("Private escalation reason text", serialized_audit)
        self.assertNotIn("Sensitive subject text", serialized_audit)
        self.assertNotIn("Sensitive ticket message", serialized_audit)

    def test_prevent_removing_or_disabling_last_active_owner_and_reinit_reactivation(self) -> None:
        # Cannot disable or demote sole active Owner
        with self.assertRaises(mgmt.ValidationError):
            mgmt.set_user_status(self.db, "owner", "owner", False)
        with self.assertRaises(mgmt.ValidationError):
            mgmt.update_user_role(self.db, "owner", "owner", "Developer")

        # DB triggers also prevent deleting/disabling last active Owner
        with sqlite3.connect(self.db) as conn:
            with self.assertRaises(sqlite3.IntegrityError):
                conn.execute("DELETE FROM users WHERE user_id = 'owner'")
            with self.assertRaises(sqlite3.IntegrityError):
                conn.execute("UPDATE users SET active = 0 WHERE user_id = 'owner'")

        # Create second owner, disable original owner, then re-initialize
        mgmt.create_user(self.db, "owner", "owner2", "Owner")
        mgmt.set_user_status(self.db, "owner2", "owner", False)

        init_res = mgmt.initialize(self.db)
        self.assertFalse(init_res["created"])

        # Disabled owner must stay inactive after re-initialize
        with self.assertRaises(mgmt.AuthorizationError):
            mgmt.list_users(self.db, "owner")

        # Now owner2 is the last active Owner and cannot be disabled or demoted
        with self.assertRaises(mgmt.ValidationError):
            mgmt.set_user_status(self.db, "owner2", "owner2", False)
        with self.assertRaises(mgmt.ValidationError):
            mgmt.update_user_role(self.db, "owner2", "owner2", "Support")

    def test_scope_access_to_installation_and_role_writes(self) -> None:
        mgmt.create_user(self.db, "owner", "sup1", "Support")

        # Only Owner can perform user/role writes
        for non_owner in ("dev1", "fin1", "sup1", "alice"):
            with self.assertRaises(mgmt.AuthorizationError):
                mgmt.create_user(self.db, non_owner, "newu", "User")
            with self.assertRaises(mgmt.AuthorizationError):
                mgmt.update_user_role(self.db, non_owner, "alice", "Support")
            with self.assertRaises(mgmt.AuthorizationError):
                mgmt.set_user_status(self.db, non_owner, "alice", False)
            self.assertEqual([u["user_id"] for u in mgmt.list_users(self.db, non_owner)], [non_owner])

        # Developer, Finance, Support cannot register or update installations
        for actor in ("dev1", "fin1", "sup1"):
            with self.assertRaises(mgmt.AuthorizationError):
                mgmt.register_installation(self.db, actor, f"inst-{actor}", "alice")

        # User can register own installation on non-internal channel, not for others
        with self.assertRaises(mgmt.AuthorizationError):
            mgmt.register_installation(self.db, "alice", "inst-bad-owner", "bob")
        with self.assertRaises(mgmt.AuthorizationError):
            mgmt.register_installation(self.db, "alice", "inst-internal", "alice", channel="internal")

        inst_a = mgmt.register_installation(self.db, "alice", "inst-alice", device_label="Laptop")
        inst_b = mgmt.register_installation(self.db, "bob", "inst-bob", device_label="Desktop")
        self.assertEqual(inst_a["owner_user_id"], "alice")
        self.assertEqual(inst_b["owner_user_id"], "bob")

        # User cannot update another user's installation or escalate status/channel
        with self.assertRaises(mgmt.AuthorizationError):
            mgmt.update_installation(self.db, "alice", "inst-bob", device_label="Hijacked")
        with self.assertRaises(mgmt.AuthorizationError):
            mgmt.update_installation(self.db, "alice", "inst-alice", channel="internal")
        with self.assertRaises(mgmt.AuthorizationError):
            mgmt.update_installation(self.db, "alice", "inst-alice", status="revoked")

        # Developer/Support/Finance cannot update installations
        for actor in ("dev1", "fin1", "sup1"):
            with self.assertRaises(mgmt.AuthorizationError):
                mgmt.update_installation(self.db, actor, "inst-alice", app_version="2.0.0")

        # Owner suspends inst-alice; User cannot reactivate or modify it
        mgmt.update_installation(self.db, "owner", "inst-alice", status="suspended")
        with self.assertRaises(mgmt.AuthorizationError):
            mgmt.update_installation(self.db, "alice", "inst-alice", status="active")
        with self.assertRaises(mgmt.AuthorizationError):
            mgmt.update_installation(self.db, "alice", "inst-alice", device_label="Renamed")

        # Installation list scoping: Developer/Finance denied; Support only assigned-ticket installations
        for actor in ("dev1", "fin1"):
            with self.assertRaises(mgmt.AuthorizationError):
                mgmt.list_installations(self.db, actor)

        self.assertEqual(mgmt.list_installations(self.db, "sup1"), [])
        mgmt.create_ticket(self.db, "alice", "Install issue", installation_id="inst-alice")
        self.assertEqual(
            [i["installation_id"] for i in mgmt.list_installations(self.db, "sup1")],
            ["inst-alice"],
        )
        self.assertEqual(
            [i["installation_id"] for i in mgmt.list_installations(self.db, "alice")],
            ["inst-alice"],
        )
        self.assertEqual(
            [i["installation_id"] for i in mgmt.list_installations(self.db, "owner")],
            ["inst-alice", "inst-bob"],
        )

    def test_cli_trusted_local_interface_preserves_policy(self) -> None:
        mgmt.create_user(self.db, "owner", "sup1", "Support")
        mgmt.create_user(self.db, "owner", "sup2", "Support")
        tkt = mgmt.create_ticket(self.db, "alice", "CLI subject secret", metadata={"message": "CLI body"})

        buf = io.StringIO()
        with redirect_stdout(buf):
            rc = mgmt.main([
                "--db", str(self.db),
                "--actor", "owner",
                "ticket-reassign", tkt["ticket_id"], "sup2",
                "--reason", "CLI private reason",
            ])
        self.assertEqual(rc, 0)
        out = json.loads(buf.getvalue())
        self.assertEqual(out["assignee_user_id"], "sup2")
        self.assertNotIn("subject", out)
        self.assertNotIn("metadata", out)


if __name__ == "__main__":
    unittest.main()

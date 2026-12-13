import io
import json
import sys
import tempfile
import types
import unittest
from pathlib import Path
from unittest.mock import patch

try:
    import support_import
except ImportError:  # pragma: no cover
    from server import support_import


VALID_UUID = "20c199a6-eaa3-4a3d-87a2-bb4499fc70aa"
SECRET_MESSAGE = "Man hinh ngoai bi den\nDa thu rut cap HDMI — canary-do-not-print"

VALID_PAYLOAD = {
    "schema": 1,
    "id": VALID_UUID,
    "category": "DISPLAY",
    "message": SECRET_MESSAGE,
    "version": 12,
    "sdk": 35,
}


def encode_payload(payload: dict) -> bytes:
    return json.dumps(payload, ensure_ascii=False).encode("utf-8")


class FakeTicketStore:
    """In-memory idempotent fake for ticket_bridge.submit."""

    def __init__(self) -> None:
        self.calls: list[tuple[str, str, str, str, str]] = []
        self.tickets: dict[str, dict[str, str]] = {}

    def submit(
        self,
        db_path: str,
        actor: str,
        request_id: str,
        category: str,
        message: str,
    ) -> bool:
        self.calls.append((db_path, actor, request_id, category, message))
        if request_id in self.tickets:
            return False
        self.tickets[request_id] = {
            "db_path": db_path,
            "actor": actor,
            "category": category,
            "message": message,
        }
        return True


class SupportImportValidationTest(unittest.TestCase):
    def test_valid_all_categories_and_boundaries(self):
        for category in ("DISPLAY", "INPUT", "COVER", "SETUP", "OTHER"):
            payload = dict(
                VALID_PAYLOAD,
                category=category,
                message="a" * 500,
                version=1,
                sdk=34,
            )
            parsed = support_import.parse_and_validate_bytes(encode_payload(payload))
            self.assertEqual(parsed, payload)

    def test_valid_exact_8192_bytes_and_reject_8193_bytes(self):
        base = encode_payload(VALID_PAYLOAD)
        self.assertLess(len(base), 8192)
        exact = base + (b" " * (8192 - len(base)))
        self.assertEqual(len(exact), 8192)
        parsed = support_import.parse_and_validate_bytes(exact)
        self.assertEqual(parsed["id"], VALID_UUID)

        too_large = exact + b" "
        self.assertEqual(len(too_large), 8193)
        with self.assertRaises(support_import.SupportImportError):
            support_import.parse_and_validate_bytes(too_large)

    def test_reject_malformed_json_and_non_object(self):
        bad_inputs = [
            b"",
            b"   \n  ",
            b"\xff\xfe",
            b"{not json",
            b'{"schema":1} trailing',
            b"[]",
            b'"hello"',
            b"123",
            b"null",
            b"true",
            (
                '{"schema":1,"id":"20c199a6-eaa3-4a3d-87a2-bb4499fc70aa",'
                '"category":"OTHER","message":"hi","version":1,"sdk":NaN}'
            ).encode("utf-8"),
        ]
        for raw in bad_inputs:
            with self.subTest(raw=raw[:32]):
                with self.assertRaises(support_import.SupportImportError):
                    support_import.parse_and_validate_bytes(raw)

    def test_reject_duplicate_keys(self):
        dup_json = (
            '{"schema":1,"schema":1,'
            f'"id":"{VALID_UUID}","category":"DISPLAY",'
            '"message":"ok","version":1,"sdk":34}'
        ).encode("utf-8")
        with self.assertRaises(support_import.SupportImportError):
            support_import.parse_and_validate_bytes(dup_json)

        dup_category = (
            '{"schema":1,'
            f'"id":"{VALID_UUID}","category":"OTHER","category":"DISPLAY",'
            '"message":"ok","version":1,"sdk":34}'
        ).encode("utf-8")
        with self.assertRaises(support_import.SupportImportError):
            support_import.parse_and_validate_bytes(dup_category)

    def test_reject_extra_and_missing_keys_and_identifiers(self):
        for extra_key in ("actor", "user_id", "email", "device_id", "android_id", "extra"):
            with self.subTest(extra_key=extra_key):
                bad = dict(VALID_PAYLOAD)
                bad[extra_key] = "untrusted"
                with self.assertRaises(support_import.SupportImportError):
                    support_import.parse_and_validate_bytes(encode_payload(bad))

        for missing_key in VALID_PAYLOAD:
            with self.subTest(missing_key=missing_key):
                bad = dict(VALID_PAYLOAD)
                del bad[missing_key]
                with self.assertRaises(support_import.SupportImportError):
                    support_import.parse_and_validate_bytes(encode_payload(bad))

    def test_reject_control_chars_except_newline(self):
        # Raw control chars in JSON text
        for ctrl in (b"\x00", b"\r", b"\t", b"\x1b", b"\x7f", "\u0085".encode("utf-8")):
            with self.subTest(raw_ctrl=ctrl):
                raw = encode_payload(VALID_PAYLOAD) + ctrl
                with self.assertRaises(support_import.SupportImportError):
                    support_import.parse_and_validate_bytes(raw)

        # Escaped control chars inside message string
        for ctrl_char in ("\x00", "\r", "\t", "\x07", "\x1b", "\x7f", "\u0085", "\u009b"):
            with self.subTest(msg_ctrl=repr(ctrl_char)):
                bad = dict(VALID_PAYLOAD, message=f"line1{ctrl_char}line2")
                with self.assertRaises(support_import.SupportImportError):
                    support_import.parse_and_validate_bytes(encode_payload(bad))

        # Newline is permitted both in JSON formatting and in message
        pretty = json.dumps(VALID_PAYLOAD, indent=2, ensure_ascii=False).encode("utf-8")
        parsed = support_import.parse_and_validate_bytes(pretty)
        self.assertEqual(parsed["message"], SECRET_MESSAGE)

    def test_field_constraints(self):
        invalid_cases = [
            # schema
            {"schema": 0},
            {"schema": 2},
            {"schema": True},
            {"schema": 1.0},
            {"schema": "1"},
            # id (must be canonical lowercase UUIDv4)
            {"id": VALID_UUID.upper()},
            {"id": "00000000-0000-0000-0000-000000000000"},
            {"id": "550e8400-e29b-11d4-a716-446655440000"},  # v1
            {"id": "20c199a6-eaa3-4a3d-07a2-bb4499fc70aa"},  # bad variant
            {"id": VALID_UUID.replace("-", "")},
            {"id": 123},
            # category
            {"category": "display"},
            {"category": "AUDIO"},
            {"category": ""},
            {"category": None},
            # message
            {"message": ""},
            {"message": "   \n  "},
            {"message": "x" * 501},
            {"message": 42},
            # version
            {"version": 0},
            {"version": -1},
            {"version": True},
            {"version": 1.5},
            {"version": "1"},
            # sdk
            {"sdk": 33},
            {"sdk": 0},
            {"sdk": -34},
            {"sdk": True},
            {"sdk": 34.0},
            {"sdk": "34"},
            {"sdk": 1000},
        ]
        for overrides in invalid_cases:
            with self.subTest(overrides=overrides):
                bad = dict(VALID_PAYLOAD, **overrides)
                with self.assertRaises(support_import.SupportImportError):
                    support_import.parse_and_validate_bytes(encode_payload(bad))


class SupportImportCliTest(unittest.TestCase):
    def test_requires_explicit_actor(self):
        out = io.StringIO()
        err = io.StringIO()
        code = support_import.main(
            [],
            stdin_buffer=io.BytesIO(encode_payload(VALID_PAYLOAD)),
            stdout=out,
            stderr=err,
        )
        self.assertEqual(code, 2)
        self.assertEqual(out.getvalue(), "")

        for bad_actor in ("", "   ", " op1", "op1 ", "op\n1", "op\t1", "a" * 129):
            with self.subTest(bad_actor=repr(bad_actor)):
                out = io.StringIO()
                err = io.StringIO()
                code = support_import.main(
                    ["--actor", bad_actor],
                    stdin_buffer=io.BytesIO(encode_payload(VALID_PAYLOAD)),
                    stdout=out,
                    stderr=err,
                )
                self.assertEqual(code, 1)
                self.assertEqual(out.getvalue(), "")

    def test_safe_preview_from_stdin_excludes_message_and_does_not_submit(self):
        store = FakeTicketStore()
        out = io.StringIO()
        err = io.StringIO()

        code = support_import.main(
            ["--actor", "op_alice"],
            stdin_buffer=io.BytesIO(encode_payload(VALID_PAYLOAD)),
            stdout=out,
            stderr=err,
            submit=store.submit,
        )

        self.assertEqual(code, 0)
        self.assertEqual(err.getvalue(), "")
        self.assertEqual(store.calls, [])

        rendered = out.getvalue()
        self.assertNotIn("canary-do-not-print", rendered)
        self.assertNotIn("Man hinh ngoai", rendered)

        data = json.loads(rendered)
        self.assertEqual(
            data,
            {
                "mode": "preview",
                "actor": "op_alice",
                "request": {
                    "schema": 1,
                    "id": VALID_UUID,
                    "category": "DISPLAY",
                    "version": 12,
                    "sdk": 35,
                },
            },
        )
        self.assertNotIn("message", data["request"])

    def test_safe_preview_from_file(self):
        with tempfile.TemporaryDirectory() as folder:
            payload_file = Path(folder) / "support.json"
            payload_file.write_bytes(encode_payload(VALID_PAYLOAD))

            out = io.StringIO()
            err = io.StringIO()
            code = support_import.main(
                ["--actor", "op_bob", str(payload_file)],
                stdout=out,
                stderr=err,
            )

        self.assertEqual(code, 0)
        self.assertEqual(err.getvalue(), "")
        self.assertNotIn("canary-do-not-print", out.getvalue())
        data = json.loads(out.getvalue())
        self.assertEqual(data["mode"], "preview")
        self.assertEqual(data["request"]["id"], VALID_UUID)

    def test_apply_requires_db_path(self):
        store = FakeTicketStore()
        for argv in (
            ["--actor", "op_alice", "--apply"],
            ["--actor", "op_alice", "--apply", "--db", ""],
        ):
            with self.subTest(argv=argv):
                out = io.StringIO()
                err = io.StringIO()
                code = support_import.main(
                    argv,
                    stdin_buffer=io.BytesIO(encode_payload(VALID_PAYLOAD)),
                    stdout=out,
                    stderr=err,
                    submit=store.submit,
                )
                self.assertEqual(code, 1)
                self.assertEqual(store.calls, [])
                self.assertNotIn("canary-do-not-print", err.getvalue())

    def test_apply_calls_injected_submit_idempotently_without_leaking_message(self):
        store = FakeTicketStore()
        for _ in range(2):
            out = io.StringIO()
            err = io.StringIO()
            code = support_import.main(
                ["--actor", "op_alice", "--apply", "--db", "/tmp/tickets.sqlite3"],
                stdin_buffer=io.BytesIO(encode_payload(VALID_PAYLOAD)),
                stdout=out,
                stderr=err,
                submit=store.submit,
            )
            self.assertEqual(code, 0)
            self.assertEqual(err.getvalue(), "")
            self.assertNotIn("canary-do-not-print", out.getvalue())
            data = json.loads(out.getvalue())
            self.assertEqual(data["mode"], "apply")
            self.assertTrue(data["applied"])
            self.assertNotIn("message", data["request"])

        self.assertEqual(len(store.calls), 2)
        self.assertEqual(
            store.calls[0],
            ("/tmp/tickets.sqlite3", "op_alice", VALID_UUID, "DISPLAY", SECRET_MESSAGE),
        )
        self.assertEqual(store.calls[0], store.calls[1])
        self.assertEqual(len(store.tickets), 1)
        self.assertIn(VALID_UUID, store.tickets)

    def test_apply_imports_sibling_ticket_bridge_at_runtime(self):
        store = FakeTicketStore()
        fake_bridge = types.ModuleType("ticket_bridge")
        fake_bridge.submit = store.submit

        module_name = (
            f"{support_import.__package__}.ticket_bridge"
            if support_import.__package__
            else "ticket_bridge"
        )
        out = io.StringIO()
        err = io.StringIO()
        with patch.dict(sys.modules, {module_name: fake_bridge}):
            code = support_import.main(
                ["--actor", "op_runtime", "--apply", "--db", "/tmp/mgmt.db"],
                stdin_buffer=io.BytesIO(encode_payload(VALID_PAYLOAD)),
                stdout=out,
                stderr=err,
            )

        self.assertEqual(code, 0)
        self.assertEqual(err.getvalue(), "")
        self.assertEqual(
            store.calls,
            [("/tmp/mgmt.db", "op_runtime", VALID_UUID, "DISPLAY", SECRET_MESSAGE)],
        )

    def test_error_output_never_leaks_message(self):
        bad = dict(VALID_PAYLOAD, message="secret-text-" + ("x" * 500))
        out = io.StringIO()
        err = io.StringIO()
        code = support_import.main(
            ["--actor", "op_alice"],
            stdin_buffer=io.BytesIO(encode_payload(bad)),
            stdout=out,
            stderr=err,
        )
        self.assertEqual(code, 1)
        self.assertEqual(out.getvalue(), "")
        self.assertNotIn("secret-text-", err.getvalue())


if __name__ == "__main__":
    unittest.main()

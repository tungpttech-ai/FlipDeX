import copy
import importlib
import json
import os
import sqlite3
import stat
import sys
import tempfile
import unittest
import uuid
from contextlib import closing
from pathlib import Path

SERVER_DIR = str(Path(__file__).resolve().parent)
if SERVER_DIR not in sys.path:
    sys.path.insert(0, SERVER_DIR)

import dashboard
import receiver
from test_diagnostics import DiagnosticsTest
from test_receiver import REPORT

NOW = 1_800_000_000


def _diagnostic_fixture():
    case = DiagnosticsTest("test_route")
    case.setUp()
    return copy.deepcopy(case.report), copy.deepcopy(case.details)


def _write_rows(db_path: str, rows: list[tuple[object, object, object]]) -> None:
    with closing(sqlite3.connect(db_path)) as db, db:
        db.execute(
            "CREATE TABLE IF NOT EXISTS reports ("
            "id TEXT PRIMARY KEY, received INTEGER NOT NULL, payload TEXT NOT NULL)"
        )
        db.execute("CREATE INDEX IF NOT EXISTS arrival ON reports(received)")
        db.executemany("INSERT INTO reports VALUES (?, ?, ?)", rows)


def _pad_json(report: dict, target_bytes: int) -> str:
    compact = json.dumps(report, separators=(",", ":"))
    assert compact.endswith("}")
    pad = target_bytes - len(compact.encode("utf-8"))
    assert pad >= 0
    return compact[:-1] + (" " * pad) + "}"


class DashboardCompatTest(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.db_path = os.path.join(folder.name, "reports.sqlite3")
        self.out_path = os.path.join(folder.name, "dashboard.html")

    def test_accepts_old_and_new_rows_and_kinds(self):
        old_report = copy.deepcopy(REPORT)
        diag_report, _ = _diagnostic_fixture()
        diag_report["id"] = str(uuid.uuid4())

        new_kinds = ("DISPLAY_CHECK", "DESKTOP_HOME", "HELPER_LOST")
        rows = [
            (old_report["id"], NOW - 60, json.dumps(old_report, separators=(",", ":"))),
            (diag_report["id"], NOW - 120, json.dumps(diag_report, separators=(",", ":"))),
        ]
        for idx, kind in enumerate(new_kinds, start=1):
            report = copy.deepcopy(diag_report)
            report["id"] = str(uuid.uuid4())
            report["kind"] = kind
            rows.append(
                (report["id"], NOW - 180 - idx, json.dumps(report, separators=(",", ":")))
            )

        _write_rows(self.db_path, rows)
        summary = dashboard.export_dashboard(self.db_path, self.out_path, now=NOW)

        self.assertEqual(summary.total_rows, 5)
        self.assertEqual(summary.total_valid, 5)
        self.assertEqual(summary.corrupt_count, 0)
        self.assertEqual(summary.count_30d, 5)
        self.assertEqual(
            dict(summary.by_kind),
            {
                "CRASH": 1,
                "MANUAL": 1,
                "DISPLAY_CHECK": 1,
                "DESKTOP_HOME": 1,
                "HELPER_LOST": 1,
            },
        )
        mode = stat.S_IMODE(os.stat(self.out_path).st_mode)
        self.assertEqual(mode, 0o600)
        html_text = Path(self.out_path).read_text(encoding="utf-8")
        for kind in ("CRASH", "MANUAL", "DISPLAY_CHECK", "DESKTOP_HOME", "HELPER_LOST"):
            self.assertIn(kind, html_text)

    def test_payload_size_limit_16384(self):
        self.assertEqual(dashboard.MAX_PAYLOAD_BYTES, 16384)
        self.assertGreaterEqual(dashboard.MAX_DB_BYTES, 10_000 * 16384)

        diag_report, _ = _diagnostic_fixture()
        exact_report = copy.deepcopy(diag_report)
        exact_report["id"] = str(uuid.uuid4())
        exact_payload = _pad_json(exact_report, 16384)
        self.assertEqual(len(exact_payload.encode("utf-8")), 16384)

        mid_report = copy.deepcopy(diag_report)
        mid_report["id"] = str(uuid.uuid4())
        mid_payload = _pad_json(mid_report, 12000)

        oversized_report = copy.deepcopy(diag_report)
        oversized_report["id"] = str(uuid.uuid4())
        oversized_payload = _pad_json(oversized_report, 16385)

        _write_rows(
            self.db_path,
            [
                (mid_report["id"], NOW - 10, mid_payload),
                (exact_report["id"], NOW - 20, exact_payload),
                (oversized_report["id"], NOW - 30, oversized_payload),
            ],
        )

        summary = dashboard.load_summary(self.db_path, now=NOW)
        self.assertEqual(summary.total_rows, 3)
        self.assertEqual(summary.total_valid, 2)
        self.assertEqual(summary.corrupt_count, 1)

    def test_privacy_never_exposes_diagnostics_or_id(self):
        diag_report, details = _diagnostic_fixture()
        self.assertTrue(receiver.valid(diag_report))
        _write_rows(
            self.db_path,
            [(diag_report["id"], NOW - 60, json.dumps(diag_report, separators=(",", ":")))],
        )

        summary = dashboard.export_dashboard(self.db_path, self.out_path, now=NOW)
        self.assertEqual(summary.total_valid, 1)

        summary_json = json.dumps(summary.to_dict())
        html_text = Path(self.out_path).read_text(encoding="utf-8")

        sensitive_tokens = (
            "diagnostics",
            details["model"],
            "WINDOWS_11",
            "FLOATING",
            "HOME_RESUMED",
            "routeKeyboard",
            "shizukuRunning",
            "presentation",
            diag_report["id"],
        )
        for token in sensitive_tokens:
            self.assertNotIn(token, summary_json)
            self.assertNotIn(token, html_text)

    def test_corrupted_rows_rejected(self):
        valid_report, _ = _diagnostic_fixture()
        valid_report["id"] = str(uuid.uuid4())

        # Mismatched row ID vs payload ID
        mismatch_report = copy.deepcopy(valid_report)
        mismatch_report["id"] = str(uuid.uuid4())
        mismatched_row_id = str(uuid.uuid4())

        # Extra private field inside diagnostics.settings
        private_settings = copy.deepcopy(valid_report)
        private_settings["id"] = str(uuid.uuid4())
        private_settings["diagnostics"]["settings"]["private"] = "sensitive-secret"

        # Invalid event name inside diagnostics.events
        bad_event = copy.deepcopy(valid_report)
        bad_event["id"] = str(uuid.uuid4())
        bad_event["diagnostics"]["events"].append(["INPUT", 1, 2, 3])

        # Exceeding diagnostics.events boundary (> 32)
        too_many_events = copy.deepcopy(valid_report)
        too_many_events["id"] = str(uuid.uuid4())
        too_many_events["diagnostics"]["events"] *= 33

        # Exceeding diagnostics.displays boundary (> 12)
        too_many_displays = copy.deepcopy(valid_report)
        too_many_displays["id"] = str(uuid.uuid4())
        too_many_displays["diagnostics"]["displays"] *= 13

        # Unknown kind
        bad_kind = copy.deepcopy(REPORT)
        bad_kind["id"] = str(uuid.uuid4())
        bad_kind["kind"] = "UNKNOWN_KIND"

        # Extra top-level private field
        extra_top = copy.deepcopy(REPORT)
        extra_top["id"] = str(uuid.uuid4())
        extra_top["message"] = "top-level-secret"

        rows = [
            (valid_report["id"], NOW - 10, json.dumps(valid_report, separators=(",", ":"))),
            (mismatched_row_id, NOW - 20, json.dumps(mismatch_report, separators=(",", ":"))),
            ("not-a-uuid", NOW - 30, json.dumps(REPORT, separators=(",", ":"))),
            (private_settings["id"], NOW - 40, json.dumps(private_settings, separators=(",", ":"))),
            (bad_event["id"], NOW - 50, json.dumps(bad_event, separators=(",", ":"))),
            (too_many_events["id"], NOW - 60, json.dumps(too_many_events, separators=(",", ":"))),
            (too_many_displays["id"], NOW - 70, json.dumps(too_many_displays, separators=(",", ":"))),
            (bad_kind["id"], NOW - 80, json.dumps(bad_kind, separators=(",", ":"))),
            (extra_top["id"], NOW - 90, json.dumps(extra_top, separators=(",", ":"))),
            (str(uuid.uuid4()), NOW - 100, "{not valid json"),
        ]
        _write_rows(self.db_path, rows)

        summary = dashboard.export_dashboard(self.db_path, self.out_path, now=NOW)
        self.assertEqual(summary.total_rows, len(rows))
        self.assertEqual(summary.total_valid, 1)
        self.assertEqual(summary.corrupt_count, len(rows) - 1)

        html_text = Path(self.out_path).read_text(encoding="utf-8")
        for leaked in ("sensitive-secret", "top-level-secret", "UNKNOWN_KIND", "not-a-uuid"):
            self.assertNotIn(leaked, html_text)

    def test_html_bounded_for_many_distinct_versions(self):
        extra = 50
        total_versions = dashboard.MAX_DISTRIBUTION_ROWS + extra
        rows = []
        for version in range(1, total_versions + 1):
            report = copy.deepcopy(REPORT)
            report["id"] = str(uuid.uuid4())
            report["version"] = version
            rows.append((report["id"], NOW - 60, json.dumps(report, separators=(",", ":"))))
        _write_rows(self.db_path, rows)

        summary = dashboard.export_dashboard(self.db_path, self.out_path, now=NOW)
        self.assertEqual(summary.total_valid, total_versions)
        self.assertEqual(len(summary.by_version), total_versions)

        html_text = Path(self.out_path).read_text(encoding="utf-8")
        self.assertLessEqual(len(html_text.encode("utf-8")), dashboard.MAX_OUTPUT_BYTES)
        self.assertIn(f"Khác ({extra} giá trị)", html_text)

        # Also verify worst-case 10,000 distinct versions stays well under MAX_OUTPUT_BYTES
        large_summary = dashboard.DashboardSummary(
            schema_version=dashboard.SCHEMA_VERSION,
            generated_at=NOW,
            total_rows=10_000,
            total_valid=10_000,
            corrupt_count=0,
            count_24h=10_000,
            count_7d=10_000,
            count_30d=10_000,
            older_than_30d=0,
            future_count=0,
            no_frame_30d=0,
            top_limit=dashboard.DEFAULT_TOP,
            by_version=tuple((v, 1) for v in range(1, 10_001)),
            by_sdk=((35, 10_000),),
            by_kind=(("CRASH", 10_000),),
            top_origins=(),
        )
        large_html = dashboard.render_html(large_summary)
        self.assertLessEqual(len(large_html.encode("utf-8")), dashboard.MAX_OUTPUT_BYTES)
        self.assertIn(
            f"Khác ({10_000 - dashboard.MAX_DISTRIBUTION_ROWS} giá trị)", large_html
        )

    def test_package_and_direct_imports(self):
        repo_root = str(Path(__file__).resolve().parent.parent)
        added = False
        if repo_root not in sys.path:
            sys.path.insert(0, repo_root)
            added = True
        try:
            pkg_dashboard = importlib.import_module("server.dashboard")
        finally:
            if added and repo_root in sys.path:
                sys.path.remove(repo_root)

        diag_report, _ = _diagnostic_fixture()
        payload = json.dumps(diag_report, separators=(",", ":"))
        self.assertIsNotNone(
            dashboard._parse_valid_record(diag_report["id"], NOW, payload)
        )
        self.assertIsNotNone(
            pkg_dashboard._parse_valid_record(diag_report["id"], NOW, payload)
        )


if __name__ == "__main__":
    unittest.main()

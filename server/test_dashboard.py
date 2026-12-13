import hashlib
import io
import json
import os
import sqlite3
import stat
import tempfile
import unittest
from contextlib import closing, redirect_stderr, redirect_stdout
from unittest.mock import patch

try:
    import dashboard
except ImportError:
    from server import dashboard


NOW = 1_800_000_000


def make_uuid(index: int) -> str:
    return f"20c199a6-eaa3-4a3d-87a2-{index:012x}"


def make_report(
    index: int,
    *,
    kind: str = "CRASH",
    version: int = 10,
    sdk: int = 35,
    exception: str = "java.lang.IllegalStateException",
    frames: list[str] | None = None,
    client_time: int = 1_799_999_000_000,
) -> dict:
    if frames is None:
        frames = ["dev.flipdex.App.start:42"]
    return {
        "id": make_uuid(index),
        "time": client_time,
        "kind": kind,
        "version": version,
        "sdk": sdk,
        "exception": exception,
        "frames": frames,
    }


def create_db(path: str, rows: list[tuple] | None = None) -> None:
    with closing(sqlite3.connect(path)) as db, db:
        db.execute(
            """CREATE TABLE reports (
                id TEXT PRIMARY KEY,
                received INTEGER NOT NULL,
                payload TEXT NOT NULL
            )"""
        )
        db.execute("CREATE INDEX arrival ON reports(received)")
        if rows:
            db.executemany("INSERT INTO reports VALUES (?, ?, ?)", rows)


def row_from_report(report: dict, received: int) -> tuple[str, int, str]:
    return (report["id"], received, json.dumps(report, separators=(",", ":")))


class DashboardTest(unittest.TestCase):
    def setUp(self) -> None:
        self.tmpdir = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmpdir.cleanup)

    def _path(self, name: str) -> str:
        return os.path.join(self.tmpdir.name, name)

    def test_time_window_boundaries(self) -> None:
        db_path = self._path("boundaries.sqlite3")
        out_path = self._path("boundaries.html")
        rows = [
            row_from_report(make_report(1), NOW),
            row_from_report(make_report(2), NOW - dashboard.DAY_SECONDS),
            row_from_report(make_report(3), NOW - dashboard.DAY_SECONDS - 1),
            row_from_report(make_report(4), NOW - 7 * dashboard.DAY_SECONDS),
            row_from_report(make_report(5), NOW - 7 * dashboard.DAY_SECONDS - 1),
            row_from_report(make_report(6), NOW - 30 * dashboard.DAY_SECONDS),
            row_from_report(make_report(7), NOW - 30 * dashboard.DAY_SECONDS - 1),
            row_from_report(make_report(8), NOW + 1),
        ]
        create_db(db_path, rows)

        summary = dashboard.export_dashboard(db_path, out_path, now=NOW)
        self.assertEqual(summary.count_24h, 2)
        self.assertEqual(summary.count_7d, 4)
        self.assertEqual(summary.count_30d, 6)
        self.assertEqual(summary.older_than_30d, 1)
        self.assertEqual(summary.future_count, 1)
        self.assertEqual(summary.total_valid, 8)
        self.assertEqual(summary.corrupt_count, 0)

        with open(out_path, "r", encoding="utf-8") as handle:
            content = handle.read()
        self.assertIn(dashboard.format_utc(NOW), content)
        self.assertIn("UTC", content)

    def test_aggregations_stable_order_empty_frames_and_offline_constraints(self) -> None:
        db_path = self._path("agg.sqlite3")
        out_path = self._path("agg.html")
        r1 = make_report(
            1,
            kind="CRASH",
            version=10,
            sdk=34,
            exception="java.lang.RuntimeException",
            frames=["dev.flipdex.Beta.run:20", "dev.flipdex.Ignored.sub:1"],
        )
        r2 = make_report(
            2,
            kind="OVERLAY",
            version=12,
            sdk=35,
            exception="java.lang.IllegalStateException",
            frames=["dev.flipdex.Alpha.open:10"],
        )
        r3 = make_report(
            3,
            kind="COVER_WIDGET",
            version=12,
            sdk=35,
            exception="java.lang.NullPointerException",
            frames=[],
        )
        r4 = make_report(
            4,
            kind="OVERLAY",
            version=10,
            sdk=34,
            exception="java.lang.IllegalStateException",
            frames=["dev.flipdex.Alpha.open:10"],
        )
        create_db(
            db_path,
            [
                row_from_report(r1, NOW - 100),
                row_from_report(r2, NOW - 200),
                row_from_report(r3, NOW - 300),
                row_from_report(r4, NOW - 400),
            ],
        )

        summary = dashboard.export_dashboard(db_path, out_path, now=NOW)
        # Tied counts: version 12 and 10 both have 2 -> newer version (12) first.
        self.assertEqual(summary.by_version, ((12, 2), (10, 2)))
        # Tied counts: SDK 35 and 34 both have 2 -> newer SDK (35) first.
        self.assertEqual(summary.by_sdk, ((35, 2), (34, 2)))
        # Kind: OVERLAY=2, then COVER_WIDGET=1 before CRASH=1 alphabetically.
        self.assertEqual(
            summary.by_kind,
            (("OVERLAY", 2), ("COVER_WIDGET", 1), ("CRASH", 1)),
        )
        # Top origins: Alpha.open:10 has 2; then ties sorted by (first_frame, kind, exception).
        self.assertEqual(summary.no_frame_30d, 1)
        self.assertEqual(
            summary.top_origins,
            (
                dashboard.OriginStat(
                    first_frame="dev.flipdex.Alpha.open:10",
                    kind="OVERLAY",
                    exception="java.lang.IllegalStateException",
                    count=2,
                ),
                dashboard.OriginStat(
                    first_frame=dashboard.NO_FRAME_LABEL,
                    kind="COVER_WIDGET",
                    exception="java.lang.NullPointerException",
                    count=1,
                ),
                dashboard.OriginStat(
                    first_frame="dev.flipdex.Beta.run:20",
                    kind="CRASH",
                    exception="java.lang.RuntimeException",
                    count=1,
                ),
            ),
        )
        self.assertEqual(summary.to_dict()["schema_version"], dashboard.SCHEMA_VERSION)

        with open(out_path, "r", encoding="utf-8") as handle:
            html_out = handle.read()

        # No raw UUIDs or non-first frames or raw JSON payloads leaked.
        for report in (r1, r2, r3, r4):
            self.assertNotIn(report["id"], html_out)
        self.assertNotIn("dev.flipdex.Ignored.sub:1", html_out)
        self.assertIn(dashboard.NO_FRAME_LABEL, html_out)

        # Disclaimers and local revocation notice present.
        self.assertIn("giả mạo hoặc trùng lặp", html_out)
        self.assertIn("số người dùng thực", html_out)
        self.assertIn("crash-free", html_out)
        self.assertIn("xóa tệp HTML này", html_out)

        # Strictly static offline: no scripts, no external URLs, strict CSP.
        lower = html_out.lower()
        self.assertNotIn("<script", lower)
        self.assertNotIn("http://", lower)
        self.assertNotIn("https://", lower)
        self.assertIn("content-security-policy", lower)
        self.assertIn("script-src 'none'", lower)

    def test_dangerous_html_escaped(self) -> None:
        db_path = self._path("xss.sqlite3")
        out_path = self._path("xss.html")

        # Valid per receiver.py frame regex (< and > are allowed for <init>/<clinit>).
        valid_angle_report = make_report(
            1,
            frames=["dev.flipdex.<script>x<img-src>:1"],
        )
        # Corrupt row attempting HTML injection in exception and extra field.
        corrupt_xss = {
            "id": make_uuid(2),
            "time": 1_799_999_000_000,
            "kind": "CRASH",
            "version": 10,
            "sdk": 35,
            "exception": "<img src=x onerror=alert(1)>",
            "frames": ["dev.flipdex.App.start:1"],
            "note": "<svg onload=alert(2)>",
        }
        create_db(
            db_path,
            [
                row_from_report(valid_angle_report, NOW - 10),
                row_from_report(corrupt_xss, NOW - 10),
            ],
        )

        summary = dashboard.export_dashboard(db_path, out_path, now=NOW)
        self.assertEqual(summary.total_valid, 1)
        self.assertEqual(summary.corrupt_count, 1)

        with open(out_path, "r", encoding="utf-8") as handle:
            html_out = handle.read()

        self.assertNotIn("<script>", html_out.lower())
        self.assertIn("dev.flipdex.&lt;script&gt;x&lt;img-src&gt;:1", html_out)
        self.assertNotIn("onerror=alert", html_out)
        self.assertNotIn("onload=alert", html_out)

        # Direct render_html check with arbitrary dangerous strings.
        synthetic = dashboard.DashboardSummary(
            schema_version=1,
            generated_at=NOW,
            total_rows=1,
            total_valid=1,
            corrupt_count=0,
            count_24h=1,
            count_7d=1,
            count_30d=1,
            older_than_30d=0,
            future_count=0,
            no_frame_30d=0,
            top_limit=20,
            by_version=((1, 1),),
            by_sdk=((35, 1),),
            by_kind=(('<script>alert("x")</script>', 1),),
            top_origins=(
                dashboard.OriginStat(
                    first_frame='dev.flipdex.<a href="x">&\'</a>:1',
                    kind="CRASH",
                    exception='<b>"bad"&\'</b>',
                    count=1,
                ),
            ),
        )
        rendered = dashboard.render_html(synthetic)
        self.assertNotIn("<script>", rendered.lower())
        self.assertIn('&lt;script&gt;alert(&quot;x&quot;)&lt;/script&gt;', rendered)
        self.assertIn("&amp;&#x27;", rendered)

    def test_missing_db_and_invalid_schema(self) -> None:
        missing_db = self._path("does-not-exist.sqlite3")
        out_path = self._path("out.html")

        stderr_buf = io.StringIO()
        with redirect_stderr(stderr_buf):
            code = dashboard.main(["--db", missing_db, "--out", out_path, "--now", str(NOW)])
        self.assertNotEqual(code, 0)
        self.assertFalse(os.path.exists(missing_db))
        self.assertFalse(os.path.exists(out_path))

        # Directory instead of DB file.
        with self.assertRaises(dashboard.DashboardError):
            dashboard.load_summary(self.tmpdir.name, now=NOW)

        # DB without reports table.
        empty_schema_db = self._path("no-table.sqlite3")
        with closing(sqlite3.connect(empty_schema_db)) as db, db:
            db.execute("CREATE TABLE other (x INTEGER)")
        with self.assertRaises(dashboard.DashboardError):
            dashboard.load_summary(empty_schema_db, now=NOW)

        # DB with wrong columns in reports table.
        wrong_cols_db = self._path("wrong-cols.sqlite3")
        with closing(sqlite3.connect(wrong_cols_db)) as db, db:
            db.execute("CREATE TABLE reports (id TEXT, received INTEGER, body TEXT)")
        with self.assertRaises(dashboard.DashboardError):
            dashboard.load_summary(wrong_cols_db, now=NOW)

    def test_corrupt_records_counted_and_excluded(self) -> None:
        db_path = self._path("corrupt.sqlite3")
        out_path = self._path("corrupt.html")
        valid = make_report(1)
        rows = [
            row_from_report(valid, NOW - 60),
            (make_uuid(2), NOW - 60, "{not-valid-json"),
            (make_uuid(3), NOW - 60, "[]"),
            (make_uuid(4), NOW - 60, json.dumps(dict(make_report(4), secret="PRIVATE_LEAK"))),
            (make_uuid(5), NOW - 60, json.dumps(dict(make_report(5), version=True))),
            (make_uuid(6), NOW - 60, json.dumps(dict(make_report(6), sdk=True))),
            (make_uuid(7), NOW - 60, json.dumps(dict(make_report(7), version=0))),
            (make_uuid(8), NOW - 60, json.dumps(dict(make_report(8), sdk=33))),
            (make_uuid(9), NOW - 60, json.dumps(dict(make_report(9), kind="UNKNOWN"))),
            (make_uuid(10), NOW - 60, json.dumps(dict(make_report(10), exception="bad exc!"))),
            (
                make_uuid(11),
                NOW - 60,
                json.dumps(dict(make_report(11), frames=["other.pkg.Cls.fn:1"])),
            ),
            (
                make_uuid(12),
                NOW - 60,
                json.dumps(
                    dict(
                        make_report(12),
                        frames=[f"dev.flipdex.A.f:{i}" for i in range(17)],
                    )
                ),
            ),
            # Mismatched id between column and JSON payload.
            (make_uuid(13), NOW - 60, json.dumps(make_report(99))),
            # Invalid received type (TEXT stored in SQLite).
            (make_uuid(14), "not-an-int", json.dumps(make_report(14))),
            # Oversized payload.
            (make_uuid(15), NOW - 60, "{" + (" " * (dashboard.MAX_PAYLOAD_BYTES + 100)) + "}"),
        ]
        create_db(db_path, rows)

        summary = dashboard.export_dashboard(db_path, out_path, now=NOW)
        self.assertEqual(summary.total_rows, 15)
        self.assertEqual(summary.total_valid, 1)
        self.assertEqual(summary.corrupt_count, 14)
        self.assertEqual(summary.count_30d, 1)

        with open(out_path, "r", encoding="utf-8") as handle:
            html_out = handle.read()
        self.assertNotIn("PRIVATE_LEAK", html_out)
        self.assertNotIn("other.pkg.Cls.fn:1", html_out)

    def test_existing_output_file_not_overwritten_and_private_mode(self) -> None:
        db_path = self._path("reports.sqlite3")
        existing_out = self._path("existing.html")
        fresh_out = self._path("fresh.html")
        create_db(db_path, [row_from_report(make_report(1), NOW - 5)])

        with open(existing_out, "w", encoding="utf-8") as handle:
            handle.write("sentinel-existing-content")

        stderr_buf = io.StringIO()
        with redirect_stderr(stderr_buf):
            code = dashboard.main(
                ["--db", db_path, "--out", existing_out, "--now", str(NOW)]
            )
        self.assertNotEqual(code, 0)
        with open(existing_out, "r", encoding="utf-8") as handle:
            self.assertEqual(handle.read(), "sentinel-existing-content")

        stdout_buf = io.StringIO()
        with redirect_stdout(stdout_buf):
            code = dashboard.main(
                ["--db", db_path, "--out", fresh_out, "--now", str(NOW)]
            )
        self.assertEqual(code, 0)
        self.assertTrue(os.path.isfile(fresh_out))
        mode = stat.S_IMODE(os.stat(fresh_out).st_mode)
        self.assertEqual(mode, 0o600)

    def test_db_unchanged_and_readonly(self) -> None:
        db_dir = tempfile.TemporaryDirectory()
        self.addCleanup(db_dir.cleanup)
        db_path = os.path.join(db_dir.name, "readonly.sqlite3")
        out_path = self._path("readonly.html")
        create_db(db_path, [row_from_report(make_report(1), NOW - 10)])

        with open(db_path, "rb") as handle:
            before_bytes = handle.read()
        before_hash = hashlib.sha256(before_bytes).hexdigest()
        before_stat = os.stat(db_path)
        before_entries = sorted(os.listdir(db_dir.name))

        # Make the database file read-only on disk to prove no writes occur.
        os.chmod(db_path, 0o444)
        self.addCleanup(os.chmod, db_path, 0o600)

        summary = dashboard.export_dashboard(db_path, out_path, now=NOW)
        self.assertEqual(summary.count_30d, 1)

        with open(db_path, "rb") as handle:
            after_bytes = handle.read()
        after_hash = hashlib.sha256(after_bytes).hexdigest()
        after_stat = os.stat(db_path)
        after_entries = sorted(os.listdir(db_dir.name))

        self.assertEqual(before_hash, after_hash)
        self.assertEqual(before_stat.st_size, after_stat.st_size)
        self.assertEqual(before_stat.st_mtime_ns, after_stat.st_mtime_ns)
        self.assertEqual(before_entries, after_entries)

    def test_size_limits(self) -> None:
        db_path = self._path("limits.sqlite3")
        out_path = self._path("limits.html")
        create_db(
            db_path,
            [
                row_from_report(make_report(1), NOW - 10),
                row_from_report(make_report(2), NOW - 20),
            ],
        )

        with patch.object(dashboard, "MAX_DB_BYTES", 10):
            with self.assertRaises(dashboard.DashboardError):
                dashboard.load_summary(db_path, now=NOW)

        with patch.object(dashboard, "MAX_ROWS", 1):
            with self.assertRaises(dashboard.DashboardError):
                dashboard.load_summary(db_path, now=NOW)

        with patch.object(dashboard, "MAX_OUTPUT_BYTES", 100):
            with self.assertRaises(dashboard.DashboardError):
                dashboard.export_dashboard(db_path, out_path, now=NOW)
        self.assertFalse(os.path.exists(out_path))

    def test_empty_db_renders_cleanly(self) -> None:
        db_path = self._path("empty.sqlite3")
        out_path = self._path("empty.html")
        create_db(db_path, [])

        summary = dashboard.export_dashboard(db_path, out_path, now=NOW)
        self.assertEqual(summary.total_rows, 0)
        self.assertEqual(summary.count_30d, 0)
        with open(out_path, "r", encoding="utf-8") as handle:
            html_out = handle.read()
        self.assertIn("Chưa có báo cáo hợp lệ trong 30 ngày qua.", html_out)


if __name__ == "__main__":
    unittest.main()

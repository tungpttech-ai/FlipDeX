import contextlib
import io
import json
import os
import shutil
import sqlite3
import stat
import tempfile
import unittest
from contextlib import closing

try:
    import maintenance
except ImportError:
    from server import maintenance

SCHEMA_SQL = """
CREATE TABLE IF NOT EXISTS reports (
    id TEXT PRIMARY KEY,
    received INTEGER NOT NULL,
    payload TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS arrival ON reports(received);
"""

BASE_NOW = 1_800_000_000
DAY = 86_400
SENTINEL_FRAME = "dev.flipdex.SentinelLeakCheck.neverPrint:777"


def _make_payload(report_id: str, frame: str = SENTINEL_FRAME) -> str:
    return json.dumps(
        {
            "id": report_id,
            "time": BASE_NOW * 1000,
            "kind": "CRASH",
            "version": 1,
            "sdk": 35,
            "exception": "java.lang.IllegalStateException",
            "frames": [frame],
        },
        separators=(",", ":"),
    )


def _create_db(path: str, rows: list[tuple[str, int, str]]) -> None:
    with closing(sqlite3.connect(path)) as conn, conn:
        conn.executescript(SCHEMA_SQL)
        conn.executemany("INSERT INTO reports (id, received, payload) VALUES (?, ?, ?)", rows)


def _fetch_ids(path: str) -> list[str]:
    with closing(sqlite3.connect(path)) as conn:
        return [
            row[0]
            for row in conn.execute(
                "SELECT id FROM reports ORDER BY received DESC, rowid DESC"
            ).fetchall()
        ]


def _run_cli(argv: list[str]) -> tuple[int, str, str]:
    stdout = io.StringIO()
    stderr = io.StringIO()
    with contextlib.redirect_stdout(stdout), contextlib.redirect_stderr(stderr):
        code = maintenance.main(argv)
    return code, stdout.getvalue(), stderr.getvalue()


class MaintenanceTest(unittest.TestCase):
    def setUp(self):
        self.tmpdir = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmpdir.cleanup)

    def _path(self, name: str) -> str:
        return os.path.join(self.tmpdir.name, name)

    def test_utc_30_day_boundary_dry_run_and_apply(self):
        db = self._path("reports.sqlite3")
        cutoff = BASE_NOW - 30 * DAY
        rows = [
            ("too-old-1", cutoff - 3600, _make_payload("too-old-1")),
            ("exact-minus-1", cutoff - 1, _make_payload("exact-minus-1")),
            ("exact-boundary", cutoff, _make_payload("exact-boundary")),
            ("exact-plus-1", cutoff + 1, _make_payload("exact-plus-1")),
            ("fresh-now", BASE_NOW, _make_payload("fresh-now")),
        ]
        _create_db(db, rows)

        # Default mode is dry-run (read-only): reports candidates without mutating DB.
        code, out, err = _run_cli(["prune", "--db", db, "--now", str(BASE_NOW)])
        self.assertEqual(code, 0, err)
        self.assertEqual(err, "")
        self.assertNotIn(SENTINEL_FRAME, out)
        data = json.loads(out)
        self.assertEqual(data["version"], maintenance.JSON_VERSION)
        self.assertEqual(data["mode"], "dry-run")
        self.assertEqual(data["total_before"], 5)
        self.assertEqual(data["expired_candidates"], 2)
        self.assertEqual(data["over_cap_candidates"], 0)
        self.assertEqual(data["deleted_total"], 0)
        self.assertEqual(data["would_delete_total"], 2)
        self.assertEqual(data["remaining"], 3)
        self.assertEqual(len(_fetch_ids(db)), 5)

        # Apply deletes strictly received < cutoff and preserves exact boundary.
        code, out, err = _run_cli(
            ["prune", "--db", db, "--apply", "--batch-size", "1", "--now", str(BASE_NOW)]
        )
        self.assertEqual(code, 0, err)
        self.assertNotIn(SENTINEL_FRAME, out)
        data = json.loads(out)
        self.assertEqual(data["version"], maintenance.JSON_VERSION)
        self.assertEqual(data["mode"], "apply")
        self.assertEqual(data["deleted_expired"], 2)
        self.assertEqual(data["deleted_over_cap"], 0)
        self.assertEqual(data["deleted_total"], 2)
        self.assertEqual(data["remaining"], 3)
        self.assertEqual(data["batches"], 2)
        self.assertEqual(
            _fetch_ids(db),
            ["fresh-now", "exact-plus-1", "exact-boundary"],
        )

    def test_cap_10000_and_tie_break_and_idempotent_rerun(self):
        db = self._path("cap.sqlite3")
        total = 10_005
        # Insert 10,005 fresh rows with timestamps rising every second, plus ties at the top.
        rows = []
        for i in range(total):
            rec = BASE_NOW - (total - i)
            rows.append((f"id-{i:05d}", rec, _make_payload(f"id-{i:05d}")))
        _create_db(db, rows)

        # Dry-run predicts 5 over-cap rows.
        dry = maintenance.prune(db, apply=False, now=BASE_NOW)
        self.assertEqual(dry["version"], maintenance.JSON_VERSION)
        self.assertEqual(dry["expired_candidates"], 0)
        self.assertEqual(dry["over_cap_candidates"], 5)
        self.assertEqual(dry["remaining"], 10_000)
        self.assertEqual(len(_fetch_ids(db)), total)

        # Apply with small batch size deletes in multiple short transactions.
        applied = maintenance.prune(db, apply=True, batch_size=2, now=BASE_NOW)
        self.assertEqual(applied["deleted_expired"], 0)
        self.assertEqual(applied["deleted_over_cap"], 5)
        self.assertEqual(applied["deleted_total"], 5)
        self.assertEqual(applied["remaining"], 10_000)
        self.assertEqual(applied["batches"], 3)

        remaining_ids = _fetch_ids(db)
        self.assertEqual(len(remaining_ids), 10_000)
        self.assertEqual(remaining_ids[0], f"id-{total - 1:05d}")
        self.assertEqual(remaining_ids[-1], "id-00005")

        # Re-running apply at the same timestamp is idempotent.
        rerun = maintenance.prune(db, apply=True, batch_size=2, now=BASE_NOW)
        self.assertEqual(rerun["deleted_total"], 0)
        self.assertEqual(rerun["batches"], 0)
        self.assertEqual(rerun["remaining"], 10_000)
        self.assertEqual(_fetch_ids(db), remaining_ids)

    def test_cap_tie_break_keeps_latest_rowid_and_combines_expiry(self):
        db = self._path("combined.sqlite3")
        cutoff = BASE_NOW - 30 * DAY
        rows = [
            ("expired-1", cutoff - 10, _make_payload("expired-1")),
            ("tie-1", BASE_NOW - 5, _make_payload("tie-1")),
            ("tie-2", BASE_NOW - 5, _make_payload("tie-2")),
            ("tie-3", BASE_NOW - 5, _make_payload("tie-3")),
            ("newest", BASE_NOW, _make_payload("newest")),
        ]
        _create_db(db, rows)

        res = maintenance.prune(db, apply=True, max_rows=3, batch_size=1, now=BASE_NOW)
        self.assertEqual(res["deleted_expired"], 1)
        self.assertEqual(res["deleted_over_cap"], 1)
        self.assertEqual(res["remaining"], 3)
        self.assertEqual(_fetch_ids(db), ["newest", "tie-3", "tie-2"])

    def test_missing_db_not_created_and_requires_explicit_db_arg(self):
        missing = self._path("does-not-exist.sqlite3")
        out_backup = self._path("backup.sqlite3")

        for argv in (
            ["prune", "--db", missing],
            ["prune", "--db", missing, "--apply"],
            ["backup", "--db", missing, "--out", out_backup],
            ["verify", "--db", missing],
        ):
            code, out, err = _run_cli(argv)
            self.assertEqual(code, 1)
            self.assertEqual(out, "")
            err_data = json.loads(err)
            self.assertEqual(err_data["version"], maintenance.JSON_VERSION)
            self.assertEqual(err_data["error"], "FileNotFoundError")
            self.assertFalse(os.path.exists(missing))
            self.assertFalse(os.path.exists(out_backup))

        # CLI must reject missing --db argument.
        stderr = io.StringIO()
        with contextlib.redirect_stderr(stderr):
            with self.assertRaises(SystemExit) as cm:
                maintenance.main(["prune"])
        self.assertEqual(cm.exception.code, 2)

    def test_invalid_schema_and_corrupt_db_rejected(self):
        empty_db = self._path("empty.sqlite3")
        with closing(sqlite3.connect(empty_db)) as conn:
            conn.execute("CREATE TABLE other (x INTEGER)")
            conn.commit()

        code, out, err = _run_cli(["verify", "--db", empty_db])
        self.assertEqual(code, 1)
        self.assertEqual(out, "")
        self.assertEqual(json.loads(err)["error"], "ValueError")

        corrupt_db = self._path("corrupt.sqlite3")
        with open(corrupt_db, "wb") as f:
            f.write(b"this is definitely not a valid sqlite3 file")

        code, out, err = _run_cli(["verify", "--db", corrupt_db])
        self.assertEqual(code, 1)
        self.assertEqual(out, "")
        self.assertIn(json.loads(err)["error"], ("DatabaseError", "ValueError"))

    def test_backup_private_permissions_no_overwrite_and_no_payload_leak(self):
        db = self._path("live.sqlite3")
        rows = [
            ("r1", BASE_NOW - 100, _make_payload("r1")),
            ("r2", BASE_NOW - 50, _make_payload("r2")),
        ]
        _create_db(db, rows)
        dest = self._path("backup-20261213.sqlite3")

        code, out, err = _run_cli(["backup", "--db", db, "--out", dest])
        self.assertEqual(code, 0, err)
        self.assertEqual(err, "")
        self.assertNotIn(SENTINEL_FRAME, out)
        self.assertNotIn(SENTINEL_FRAME, err)
        data = json.loads(out)
        self.assertEqual(data["version"], maintenance.JSON_VERSION)
        self.assertEqual(data["action"], "backup")
        self.assertEqual(data["integrity"], "ok")
        self.assertEqual(data["row_count"], 2)
        self.assertEqual(stat.S_IMODE(os.stat(dest).st_mode), 0o600)

        with open(dest, "rb") as f:
            original_bytes = f.read()

        # Refuses to overwrite existing backup file and keeps original intact.
        code2, out2, err2 = _run_cli(["backup", "--db", db, "--out", dest])
        self.assertEqual(code2, 1)
        self.assertEqual(out2, "")
        err_data = json.loads(err2)
        self.assertEqual(err_data["version"], maintenance.JSON_VERSION)
        self.assertEqual(err_data["error"], "FileExistsError")
        with open(dest, "rb") as f:
            self.assertEqual(f.read(), original_bytes)

        # Verify CLI also outputs versioned JSON without leaking payloads.
        v_code, v_out, v_err = _run_cli(["verify", "--db", dest])
        self.assertEqual(v_code, 0, v_err)
        self.assertNotIn(SENTINEL_FRAME, v_out)
        v_data = json.loads(v_out)
        self.assertEqual(v_data["version"], maintenance.JSON_VERSION)
        self.assertEqual(v_data["integrity"], "ok")
        self.assertEqual(v_data["row_count"], 2)

    def test_restore_and_rollback_on_temp_db(self):
        live_db = self._path("live.sqlite3")
        backup_db = self._path("backup-good.sqlite3")
        pre_restore_db = self._path("live.pre-restore.sqlite3")

        original_rows = [
            ("orig-1", BASE_NOW - 200, _make_payload("orig-1")),
            ("orig-2", BASE_NOW - 100, _make_payload("orig-2")),
            ("orig-3", BASE_NOW - 10, _make_payload("orig-3")),
        ]
        _create_db(live_db, original_rows)

        # 1. Create verified backup before incident.
        b_res = maintenance.backup(live_db, backup_db)
        self.assertEqual(b_res["row_count"], 3)
        self.assertEqual(b_res["integrity"], "ok")

        # 2. Simulate accidental data loss / mutation on live DB while stopped.
        with closing(sqlite3.connect(live_db)) as conn, conn:
            conn.execute("DELETE FROM reports WHERE id IN ('orig-1', 'orig-2')")
            conn.execute(
                "INSERT INTO reports VALUES (?, ?, ?)",
                ("after-incident", BASE_NOW, _make_payload("after-incident")),
            )
        self.assertEqual(_fetch_ids(live_db), ["after-incident", "orig-3"])

        # 3. Pre-restore safety check: verify backup, save current live DB for rollback.
        self.assertEqual(maintenance.verify(backup_db)["row_count"], 3)
        shutil.copy2(live_db, pre_restore_db)
        os.chmod(pre_restore_db, 0o600)

        # 4. Restore backup into live path with 0600 permissions and verify.
        restore_tmp = self._path("live.restore.tmp")
        shutil.copy2(backup_db, restore_tmp)
        os.chmod(restore_tmp, 0o600)
        os.replace(restore_tmp, live_db)

        restored = maintenance.verify(live_db)
        self.assertEqual(restored["integrity"], "ok")
        self.assertEqual(restored["row_count"], 3)
        self.assertEqual(stat.S_IMODE(os.stat(live_db).st_mode), 0o600)
        self.assertEqual(_fetch_ids(live_db), ["orig-3", "orig-2", "orig-1"])

        # 5. Rollback to pre-restore snapshot and verify.
        rollback_tmp = self._path("live.rollback.tmp")
        shutil.copy2(pre_restore_db, rollback_tmp)
        os.chmod(rollback_tmp, 0o600)
        os.replace(rollback_tmp, live_db)

        rolled_back = maintenance.verify(live_db)
        self.assertEqual(rolled_back["integrity"], "ok")
        self.assertEqual(_fetch_ids(live_db), ["after-incident", "orig-3"])


if __name__ == "__main__":
    unittest.main()

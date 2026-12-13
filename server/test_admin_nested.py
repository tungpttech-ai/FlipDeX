import io
import json
import os
import sqlite3
import tempfile
import time
import types
import unittest
from contextlib import closing
from http.cookies import SimpleCookie
from urllib.parse import urlencode

try:
    import admin
    import dashboard
except ImportError:
    from server import admin, dashboard


TEST_PASSWORD = "flipdex-admin-test-password-1234567890"


def _call_wsgi(
    app: admin.AdminApp,
    method: str,
    path: str,
    *,
    query: str = "",
    body: bytes = b"",
    cookie: str = "",
    content_type: str = "",
    origin: str = "",
) -> tuple[str, list[tuple[str, str]], str]:
    environ: dict[str, object] = {
        "REQUEST_METHOD": method,
        "PATH_INFO": path,
        "QUERY_STRING": query,
        "REMOTE_ADDR": "127.0.0.1",
        "HTTP_HOST": f"{admin.HOST}:{admin.PORT}",
        "wsgi.url_scheme": "http",
        "wsgi.input": io.BytesIO(body),
        "CONTENT_LENGTH": str(len(body)),
    }
    if content_type:
        environ["CONTENT_TYPE"] = content_type
    if cookie:
        environ["HTTP_COOKIE"] = cookie
    if origin:
        environ["HTTP_ORIGIN"] = origin

    captured: dict[str, object] = {}

    def start_response(status: str, headers: list[tuple[str, str]], exc_info=None) -> None:
        captured["status"] = status
        captured["headers"] = headers

    chunks = app(environ, start_response)
    body_text = b"".join(chunks).decode("utf-8")
    return str(captured["status"]), list(captured["headers"]), body_text


def _extract_cookie(headers: list[tuple[str, str]], name: str) -> str:
    for header_name, header_val in headers:
        if header_name.lower() == "set-cookie":
            jar = SimpleCookie()
            jar.load(header_val)
            if name in jar and jar[name].value:
                return jar[name].value
    return ""


def _login(app: admin.AdminApp) -> str:
    status, headers, _ = _call_wsgi(app, "GET", "/login")
    if not status.startswith("200"):
        raise AssertionError(f"Expected 200 on GET /login, got {status}")
    csrf_token = _extract_cookie(headers, admin.PRELOGIN_CSRF_COOKIE_NAME)
    if not csrf_token:
        raise AssertionError("Missing pre-login CSRF cookie")

    form_body = urlencode(
        {"password": TEST_PASSWORD, "csrf_token": csrf_token}
    ).encode("utf-8")
    status, headers, _ = _call_wsgi(
        app,
        "POST",
        "/login",
        body=form_body,
        cookie=f"{admin.PRELOGIN_CSRF_COOKIE_NAME}={csrf_token}",
        content_type="application/x-www-form-urlencoded",
        origin=f"http://{admin.HOST}:{admin.PORT}",
    )
    if not status.startswith("303"):
        raise AssertionError(f"Expected 303 on POST /login, got {status}")
    session_id = _extract_cookie(headers, admin.SESSION_COOKIE_NAME)
    if not session_id:
        raise AssertionError("Missing session cookie after login")
    return f"{admin.SESSION_COOKIE_NAME}={session_id}"


def _create_touch_file(path: str) -> str:
    with open(path, "wb") as handle:
        handle.write(b"")
    return path


def _create_report_db(path: str) -> str:
    now = int(time.time())
    report_1 = {
        "id": "20c199a6-eaa3-4a3d-87a2-000000000001",
        "time": now * 1000,
        "kind": "CRASH",
        "version": 12,
        "sdk": 35,
        "exception": "java.lang.IllegalStateException",
        "frames": ["dev.flipdex.App.start:42"],
    }
    report_2 = {
        "id": "20c199a6-eaa3-4a3d-87a2-000000000002",
        "time": (now - 120) * 1000,
        "kind": "ANR",
        "version": 12,
        "sdk": 34,
        "exception": "java.lang.RuntimeException",
        "frames": ["dev.flipdex.Worker.run:88"],
    }
    with closing(sqlite3.connect(path)) as db, db:
        db.execute(
            """CREATE TABLE reports (
                id TEXT PRIMARY KEY,
                received INTEGER NOT NULL,
                payload TEXT NOT NULL
            )"""
        )
        db.execute("CREATE INDEX arrival ON reports(received)")
        db.executemany(
            "INSERT INTO reports VALUES (?, ?, ?)",
            [
                (report_1["id"], now - 60, json.dumps(report_1, separators=(",", ":"))),
                (report_2["id"], now - 120, json.dumps(report_2, separators=(",", ":"))),
            ],
        )
    return path


class AdminNestedSummaryTest(unittest.TestCase):
    def setUp(self) -> None:
        self.tmpdir = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmpdir.cleanup)

    def _path(self, name: str) -> str:
        return os.path.join(self.tmpdir.name, name)

    def test_management_nested_summary_actual_shape(self) -> None:
        mgmt_db = _create_touch_file(self._path("management.sqlite3"))
        calls: list[tuple[str, str]] = []

        def fake_summary(db_path: str, operator: str) -> dict:
            calls.append((db_path, operator))
            return {
                "scope": "global",
                "actor": "owner",
                "actor_role": "Owner",
                "users": {"total": 1, "active": 1, "by_role": {"Owner": 1}},
                "installations": {"total": 0, "by_status": {}, "by_channel": {}},
                "tickets": {"total": 0, "by_status": {}, "by_assignee": {}},
                "audit_events": {"total": 0, "by_action": {}},
            }

        fake_management = types.SimpleNamespace(summary=fake_summary)
        app = admin.create_app(
            {
                "FLIPDEX_ADMIN_PASSWORD": TEST_PASSWORD,
                "MANAGEMENT_DB": mgmt_db,
            },
            module_loader=lambda name: fake_management if name == "management" else None,
        )
        cookie = _login(app)

        status, _, html_body = _call_wsgi(
            app, "GET", "/", query="tab=accounts", cookie=cookie
        )
        self.assertTrue(status.startswith("200"))
        self.assertEqual(calls, [(mgmt_db, "owner")])

        self.assertIn("Tổng người dùng", html_body)
        self.assertIn("Người dùng đang hoạt động", html_body)
        self.assertIn("Tổng cài đặt", html_body)
        self.assertIn("Tổng phiếu hỗ trợ", html_body)
        self.assertIn("Tổng sự kiện kiểm toán", html_body)

        self.assertIn("Người dùng theo vai trò", html_body)
        self.assertIn("Chủ sở hữu (Owner)", html_body)
        self.assertIn("Phiếu hỗ trợ theo trạng thái", html_body)
        self.assertIn("Chưa có dữ liệu phiếu hỗ trợ theo trạng thái.", html_body)

        self.assertNotIn("global", html_body)
        self.assertNotIn("actor_role", html_body)
        self.assertNotIn("by_assignee", html_body)
        self.assertNotIn("by_channel", html_body)
        self.assertNotIn("by_action", html_body)

    def test_management_nested_summary_hides_actor_assignee_and_arbitrary_strings(self) -> None:
        mgmt_db = _create_touch_file(self._path("management_rich.sqlite3"))

        def fake_summary(db_path: str, operator: str) -> dict:
            return {
                "scope": "secret-scope-value",
                "actor": "alice-secret-actor",
                "actor_role": "SecretActorRole",
                "arbitrary_note": "do-not-render-this-string",
                "users": {
                    "total": 4,
                    "active": 3,
                    "by_role": {
                        "Owner": 1,
                        "Support": 2,
                        "Admin": 1,
                        "bad_role": "leak-role-string",
                    },
                },
                "installations": {
                    "total": 9,
                    "by_status": {"active": 9},
                    "by_channel": {"secret-channel-name": 9},
                },
                "tickets": {
                    "total": 6,
                    "by_status": {
                        "open": 3,
                        "in_progress": 2,
                        "resolved": 1,
                        "bad_status": "leak-status-string",
                    },
                    "by_assignee": {
                        "bob-secret-assignee": 4,
                        "carol-secret-assignee": 2,
                    },
                },
                "audit_events": {
                    "total": 15,
                    "by_action": {"secret_audit_action": 15},
                },
            }

        fake_management = types.SimpleNamespace(summary=fake_summary)
        app = admin.create_app(
            {
                "FLIPDEX_ADMIN_PASSWORD": TEST_PASSWORD,
                "MANAGEMENT_DB": mgmt_db,
            },
            module_loader=lambda name: fake_management if name == "management" else None,
        )
        cookie = _login(app)

        status, _, html_body = _call_wsgi(
            app, "GET", "/", query="tab=accounts", cookie=cookie
        )
        self.assertTrue(status.startswith("200"))

        self.assertIn("Chủ sở hữu (Owner)", html_body)
        self.assertIn("Hỗ trợ (Support)", html_body)
        self.assertIn("Quản trị viên (Admin)", html_body)
        self.assertIn("Đang mở", html_body)
        self.assertIn("Đang xử lý", html_body)
        self.assertIn("Đã giải quyết", html_body)

        for forbidden in (
            "secret-scope-value",
            "alice-secret-actor",
            "SecretActorRole",
            "do-not-render-this-string",
            "leak-role-string",
            "leak-status-string",
            "secret-channel-name",
            "bob-secret-assignee",
            "carol-secret-assignee",
            "secret_audit_action",
            "by_assignee",
        ):
            self.assertNotIn(forbidden, html_body)

    def test_flat_numeric_summary_compatibility_and_billing_sandbox_label(self) -> None:
        mgmt_db = _create_touch_file(self._path("management_flat.sqlite3"))
        billing_db = _create_touch_file(self._path("billing.sqlite3"))
        billing_calls: list[str] = []

        fake_management = types.SimpleNamespace(
            summary=lambda db_path, operator: {
                "total_accounts": 12,
                "open_tickets": 4,
                "actor": "flat-actor-leak",
                "assignee": "flat-assignee-leak",
                "note": "flat-string-leak",
                "debug_enabled": True,
            }
        )

        def fake_billing_summary(db_path: str) -> dict:
            billing_calls.append(db_path)
            return {
                "subscriptions": 10,
                "active_subscriptions": 8,
                "invoices": 25,
                "paid_invoices": 20,
                "note": "billing-arbitrary-string",
            }

        fake_billing = types.SimpleNamespace(summary=fake_billing_summary)
        modules = {"management": fake_management, "billing": fake_billing}

        app = admin.create_app(
            {
                "FLIPDEX_ADMIN_PASSWORD": TEST_PASSWORD,
                "MANAGEMENT_DB": mgmt_db,
                "BILLING_DB": billing_db,
            },
            module_loader=lambda name: modules.get(name),
        )
        cookie = _login(app)

        status_acc, _, html_acc = _call_wsgi(
            app, "GET", "/", query="tab=accounts", cookie=cookie
        )
        self.assertTrue(status_acc.startswith("200"))
        self.assertIn("Tổng tài khoản", html_acc)
        self.assertIn("Phiếu đang mở", html_acc)
        self.assertNotIn("flat-actor-leak", html_acc)
        self.assertNotIn("flat-assignee-leak", html_acc)
        self.assertNotIn("flat-string-leak", html_acc)
        self.assertNotIn("debug_enabled", html_acc)

        status_bill, _, html_bill = _call_wsgi(
            app, "GET", "/", query="tab=billing", cookie=cookie
        )
        self.assertTrue(status_bill.startswith("200"))
        self.assertEqual(billing_calls, [billing_db])
        self.assertIn("Thanh toán thử nghiệm (Sandbox)", html_bill)
        self.assertIn("Sandbox · Thử nghiệm", html_bill)
        self.assertIn("Môi trường thử nghiệm (Sandbox):", html_bill)
        self.assertIn("Gói đăng ký", html_bill)
        self.assertIn("Gói đang hiệu lực", html_bill)
        self.assertIn("Tổng hóa đơn", html_bill)
        self.assertIn("Hóa đơn đã thanh toán", html_bill)
        self.assertNotIn("billing-arbitrary-string", html_bill)

    def test_crashes_tab_integrates_real_dashboard_render_html(self) -> None:
        report_db = _create_report_db(self._path("reports.sqlite3"))
        app = admin.create_app(
            {
                "FLIPDEX_ADMIN_PASSWORD": TEST_PASSWORD,
                "REPORT_DB": report_db,
            },
            module_loader=lambda name: dashboard if name == "dashboard" else None,
        )
        cookie = _login(app)

        status, _, html_body = _call_wsgi(
            app, "GET", "/", query="tab=crashes", cookie=cookie
        )
        self.assertTrue(status.startswith("200"))
        self.assertEqual(html_body.count("<!DOCTYPE html>"), 1)
        self.assertIn('<div class="dashboard-embed">', html_body)
        self.assertIn("Bảng tổng hợp báo cáo lỗi nội bộ FlipDeX", html_body)
        self.assertIn("Phân bố theo versionCode (30 ngày qua)", html_body)
        self.assertIn("Phân bố theo Android SDK (30 ngày qua)", html_body)
        self.assertIn("Top 20 điểm phát sinh từ frame đầu (30 ngày qua)", html_body)
        self.assertIn("<table>", html_body)
        self.assertIn("<thead>", html_body)
        self.assertIn("<tbody>", html_body)
        self.assertIn("dev.flipdex.App.start:42", html_body)
        self.assertIn("java.lang.IllegalStateException", html_body)
        self.assertIn("thead th {", html_body)
        self.assertIn("overflow-wrap: anywhere;", html_body)


if __name__ == "__main__":
    unittest.main()

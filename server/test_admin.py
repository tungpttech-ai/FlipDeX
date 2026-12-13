import io
import json
import os
import re
import sqlite3
import sys
import tempfile
import time
import types
import unittest
from contextlib import closing
from unittest.mock import MagicMock, patch
from urllib.parse import urlencode

try:
    import admin
    import dashboard
except ImportError:
    from server import admin, dashboard


VALID_PASSWORD = "FlipDeX-Local-Admin-Test-Password-0123456789!"


class FakeClock:
    def __init__(self, start: float = 1000.0) -> None:
        self.now = start

    def __call__(self) -> float:
        return self.now

    def advance(self, seconds: float) -> None:
        self.now += seconds


def create_reports_db(path: str, rows: list[tuple[str, int, str]]) -> None:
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


def create_empty_sqlite(path: str) -> None:
    with closing(sqlite3.connect(path)) as db, db:
        db.execute("CREATE TABLE meta (k TEXT PRIMARY KEY, v TEXT)")


def extract_csrf(html_text: str) -> str:
    match = re.search(r'name="csrf_token"\s+value="([^"]+)"', html_text)
    if not match:
        raise AssertionError("Không tìm thấy trường csrf_token trong HTML.")
    return match.group(1)


def extract_set_cookies(headers: list[tuple[str, str]]) -> dict[str, tuple[str, str]]:
    cookies: dict[str, tuple[str, str]] = {}
    for name, value in headers:
        if name.lower() == "set-cookie":
            pair = value.split(";", 1)[0]
            if "=" in pair:
                ck_name, ck_val = pair.split("=", 1)
                cookies[ck_name.strip()] = (ck_val.strip(), value)
    return cookies


def header_map(headers: list[tuple[str, str]]) -> dict[str, str]:
    return {k.lower(): v for k, v in headers}


def call_wsgi(
    wsgi_app,
    *,
    method: str = "GET",
    path: str = "/",
    query: str = "",
    host: str | None = f"{admin.HOST}:{admin.PORT}",
    remote_addr: str = "127.0.0.1",
    cookies: dict[str, str] | None = None,
    form: dict[str, str] | None = None,
    raw_body: bytes | None = None,
    content_type: str | None = None,
    extra_env: dict[str, str] | None = None,
) -> tuple[str, list[tuple[str, str]], dict[str, str], str]:
    body_bytes = b""
    if raw_body is not None:
        body_bytes = raw_body
    elif form is not None:
        body_bytes = urlencode(form).encode("utf-8")
        if content_type is None:
            content_type = "application/x-www-form-urlencoded"

    env: dict[str, object] = {
        "REQUEST_METHOD": method,
        "PATH_INFO": path,
        "QUERY_STRING": query,
        "REMOTE_ADDR": remote_addr,
        "wsgi.url_scheme": "http",
        "wsgi.input": io.BytesIO(body_bytes),
    }
    if host is not None:
        env["HTTP_HOST"] = host
    if cookies:
        env["HTTP_COOKIE"] = "; ".join(f"{k}={v}" for k, v in cookies.items())
    if content_type is not None:
        env["CONTENT_TYPE"] = content_type
    if form is not None or raw_body is not None:
        env["CONTENT_LENGTH"] = str(len(body_bytes))
    if extra_env:
        env.update(extra_env)

    captured: dict[str, object] = {}

    def start_response(status: str, headers: list[tuple[str, str]]) -> None:
        captured["status"] = status
        captured["headers"] = headers

    chunks = list(wsgi_app(env, start_response))
    status = str(captured["status"])
    headers = list(captured["headers"])  # type: ignore[arg-type]
    body_text = b"".join(chunks).decode("utf-8", errors="replace")
    return status, headers, header_map(headers), body_text


class AdminDashboardTest(unittest.TestCase):
    def setUp(self) -> None:
        self.tmpdir = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmpdir.cleanup)
        self.clock = FakeClock()

        self.report_db = os.path.join(self.tmpdir.name, "reports.sqlite3")
        self.management_db = os.path.join(self.tmpdir.name, "management.sqlite3")
        self.billing_db = os.path.join(self.tmpdir.name, "billing.sqlite3")

        now_epoch = int(time.time())
        self.sample_uuid = "20c199a6-eaa3-4a3d-87a2-000000000042"
        sample_report = {
            "id": self.sample_uuid,
            "time": now_epoch * 1000,
            "kind": "CRASH",
            "version": 15,
            "sdk": 35,
            "exception": "java.lang.IllegalStateException",
            "frames": ["dev.flipdex.AdminSample.run:77"],
        }
        create_reports_db(
            self.report_db,
            [
                (self.sample_uuid, now_epoch - 60, json.dumps(sample_report, separators=(",", ":"))),
                ("bad-row", now_epoch - 30, "{not-valid-json"),
            ],
        )
        create_empty_sqlite(self.management_db)
        create_empty_sqlite(self.billing_db)

    def _base_env(self, **overrides: str) -> dict[str, str]:
        env = {
            "FLIPDEX_ADMIN_PASSWORD": VALID_PASSWORD,
            "REPORT_DB": self.report_db,
            "MANAGEMENT_DB": self.management_db,
            "BILLING_DB": self.billing_db,
        }
        env.update(overrides)
        return env

    def _login(self, wsgi_app, password: str = VALID_PASSWORD) -> tuple[dict[str, str], str]:
        status, headers, _, body = call_wsgi(wsgi_app, method="GET", path="/login")
        self.assertEqual(status, "200 OK")
        csrf_token = extract_csrf(body)
        set_cookies = extract_set_cookies(headers)
        self.assertIn(admin.PRELOGIN_CSRF_COOKIE_NAME, set_cookies)
        csrf_cookie_val, csrf_cookie_raw = set_cookies[admin.PRELOGIN_CSRF_COOKIE_NAME]
        self.assertIn("HttpOnly", csrf_cookie_raw)
        self.assertIn("SameSite=Strict", csrf_cookie_raw)

        status, headers, hmap, _ = call_wsgi(
            wsgi_app,
            method="POST",
            path="/login",
            cookies={admin.PRELOGIN_CSRF_COOKIE_NAME: csrf_cookie_val},
            form={"csrf_token": csrf_token, "password": password},
        )
        self.assertEqual(status, "303 See Other")
        self.assertEqual(hmap.get("location"), "/")
        login_cookies = extract_set_cookies(headers)
        self.assertIn(admin.SESSION_COOKIE_NAME, login_cookies)
        sid, sid_raw = login_cookies[admin.SESSION_COOKIE_NAME]
        self.assertIn("HttpOnly", sid_raw)
        self.assertIn("SameSite=Strict", sid_raw)
        self.assertIn(f"Max-Age={admin.SESSION_TTL_SECONDS}", sid_raw)
        return {admin.SESSION_COOKIE_NAME: sid}, sid_raw

    def _assert_security_headers(self, hmap: dict[str, str]) -> None:
        self.assertIn("no-store", hmap.get("cache-control", ""))
        self.assertIn("no-cache", hmap.get("cache-control", ""))
        self.assertEqual(hmap.get("pragma"), "no-cache")
        self.assertEqual(hmap.get("expires"), "0")
        self.assertEqual(hmap.get("x-content-type-options"), "nosniff")
        self.assertEqual(hmap.get("x-frame-options"), "DENY")
        self.assertEqual(hmap.get("referrer-policy"), "no-referrer")
        self.assertIn("script-src 'none'", hmap.get("content-security-policy", ""))
        self.assertIn("frame-ancestors 'none'", hmap.get("content-security-policy", ""))

    def test_password_policy_enforced(self) -> None:
        with self.assertRaises(admin.AdminConfigError):
            admin.create_app({})
        with self.assertRaises(admin.AdminConfigError):
            admin.create_app({"FLIPDEX_ADMIN_PASSWORD": "too-short-password"})
        with self.assertRaises(admin.AdminConfigError):
            admin.create_app({"FLIPDEX_ADMIN_PASSWORD": " " * 40})
        with self.assertRaises(admin.AdminConfigError):
            admin.create_app({"FLIPDEX_ADMIN_PASSWORD": ("a" * 31) + "\n"})

        app = admin.create_app(self._base_env(), clock=self.clock)
        self.assertEqual(app.config.report_db, self.report_db)

    def test_host_allowlist_and_loopback_only(self) -> None:
        app = admin.create_app(self._base_env(), clock=self.clock)

        for bad_host in [None, "", "evil.example.com", "127.0.0.1:80", "127.0.0.1:18787"]:
            status, _, hmap, _ = call_wsgi(app, path="/login", host=bad_host)
            self.assertEqual(status, "403 Forbidden")
            self._assert_security_headers(hmap)

        status, _, _, _ = call_wsgi(app, path="/login", remote_addr="192.168.1.55")
        self.assertEqual(status, "403 Forbidden")

        for good_host in [f"{admin.HOST}:{admin.PORT}", f"localhost:{admin.PORT}", f"[::1]:{admin.PORT}"]:
            status, _, _, _ = call_wsgi(app, path="/login", host=good_host)
            self.assertEqual(status, "200 OK")

    def test_unauthenticated_redirect_and_headers(self) -> None:
        app = admin.create_app(self._base_env(), clock=self.clock)
        status, _, hmap, _ = call_wsgi(app, path="/")
        self.assertEqual(status, "303 See Other")
        self.assertEqual(hmap.get("location"), "/login")
        self._assert_security_headers(hmap)

    def test_login_csrf_wrong_password_and_antibruteforce(self) -> None:
        app = admin.create_app(self._base_env(), clock=self.clock)

        # Missing CSRF token/cookie -> 403
        status, _, _, _ = call_wsgi(
            app,
            method="POST",
            path="/login",
            form={"password": VALID_PASSWORD},
        )
        self.assertEqual(status, "403 Forbidden")

        # Bad Origin -> 403
        status, _, _, _ = call_wsgi(
            app,
            method="POST",
            path="/login",
            form={"password": VALID_PASSWORD, "csrf_token": "x"},
            cookies={admin.PRELOGIN_CSRF_COOKIE_NAME: "x"},
            extra_env={"HTTP_ORIGIN": "https://attacker.example"},
        )
        self.assertEqual(status, "403 Forbidden")

        # Repeated wrong passwords trigger lockout (429 with Retry-After)
        for attempt in range(admin.MAX_LOGIN_FAILURES):
            _, headers, _, body = call_wsgi(app, method="GET", path="/login")
            csrf = extract_csrf(body)
            csrf_cookie = extract_set_cookies(headers)[admin.PRELOGIN_CSRF_COOKIE_NAME][0]
            status, _, hmap, _ = call_wsgi(
                app,
                method="POST",
                path="/login",
                cookies={admin.PRELOGIN_CSRF_COOKIE_NAME: csrf_cookie},
                form={"csrf_token": csrf, "password": "wrong-password-attempt"},
            )
            if attempt < admin.MAX_LOGIN_FAILURES - 1:
                self.assertEqual(status, "401 Unauthorized")
            else:
                self.assertEqual(status, "429 Too Many Requests")
                self.assertIn("retry-after", hmap)

        # Even valid password is blocked during lockout
        _, headers, _, body = call_wsgi(app, method="GET", path="/login")
        csrf = extract_csrf(body)
        csrf_cookie = extract_set_cookies(headers)[admin.PRELOGIN_CSRF_COOKIE_NAME][0]
        status, _, hmap, _ = call_wsgi(
            app,
            method="POST",
            path="/login",
            cookies={admin.PRELOGIN_CSRF_COOKIE_NAME: csrf_cookie},
            form={"csrf_token": csrf, "password": VALID_PASSWORD},
        )
        self.assertEqual(status, "429 Too Many Requests")
        self.assertIn("retry-after", hmap)

        # After lockout expires, valid login succeeds
        self.clock.advance(admin.LOCKOUT_SECONDS + 1)
        cookies, _ = self._login(app)
        status, _, _, _ = call_wsgi(app, path="/", cookies=cookies)
        self.assertEqual(status, "200 OK")

    def test_session_ttl_and_logout_with_csrf(self) -> None:
        app = admin.create_app(self._base_env(), clock=self.clock)
        cookies, _ = self._login(app)

        status, _, hmap, body = call_wsgi(app, path="/", cookies=cookies)
        self.assertEqual(status, "200 OK")
        self._assert_security_headers(hmap)
        logout_csrf = extract_csrf(body)

        # Logout without CSRF -> 403
        status, _, _, _ = call_wsgi(
            app,
            method="POST",
            path="/logout",
            cookies=cookies,
            form={"csrf_token": "invalid-token"},
        )
        self.assertEqual(status, "403 Forbidden")

        # Valid logout -> 303 + clears cookie + invalidates session
        status, headers, hmap, _ = call_wsgi(
            app,
            method="POST",
            path="/logout",
            cookies=cookies,
            form={"csrf_token": logout_csrf},
        )
        self.assertEqual(status, "303 See Other")
        self.assertEqual(hmap.get("location"), "/login")
        cleared = extract_set_cookies(headers)[admin.SESSION_COOKIE_NAME][1]
        self.assertIn("Max-Age=0", cleared)

        # Reusing old session cookie redirects to /login
        status, _, hmap, _ = call_wsgi(app, path="/", cookies=cookies)
        self.assertEqual(status, "303 See Other")
        self.assertEqual(hmap.get("location"), "/login")

        # Session expires after TTL
        cookies2, _ = self._login(app)
        self.clock.advance(admin.SESSION_TTL_SECONDS + 1)
        status, _, hmap, _ = call_wsgi(app, path="/", cookies=cookies2)
        self.assertEqual(status, "303 See Other")
        self.assertEqual(hmap.get("location"), "/login")

    def test_crashes_tab_uses_dashboard_load_summary_and_render_html(self) -> None:
        load_spy = MagicMock(wraps=dashboard.load_summary)
        render_spy = MagicMock(wraps=dashboard.render_html)
        fake_dashboard = types.SimpleNamespace(load_summary=load_spy, render_html=render_spy)

        def loader(name: str):
            if name == "dashboard":
                return fake_dashboard
            return None

        app = admin.create_app(self._base_env(), clock=self.clock, module_loader=loader)
        cookies, _ = self._login(app)

        status, _, hmap, body = call_wsgi(app, path="/", query="tab=crashes", cookies=cookies)
        self.assertEqual(status, "200 OK")
        self._assert_security_headers(hmap)
        load_spy.assert_called_once_with(self.report_db)
        render_spy.assert_called_once()
        self.assertIn("dev.flipdex.AdminSample.run:77", body)
        self.assertIn("Báo cáo lỗi", body)
        # Never expose raw report UUID or raw corrupt payload
        self.assertNotIn(self.sample_uuid, body)
        self.assertNotIn("{not-valid-json", body)

    def test_accounts_and_billing_tabs_render_flat_counts_and_escape_html(self) -> None:
        mgmt_summary = MagicMock(
            return_value={
                "total_accounts": 12,
                "open_tickets": 3,
                "custom_<script>": 7,
            }
        )
        billing_summary = MagicMock(
            return_value={
                "invoices": 9,
                "sandbox_events": 42,
            }
        )
        modules = {
            "dashboard": dashboard,
            "management": types.SimpleNamespace(summary=mgmt_summary),
            "billing": types.SimpleNamespace(summary=billing_summary),
        }

        app = admin.create_app(
            self._base_env(),
            clock=self.clock,
            module_loader=lambda name: modules.get(name),
        )
        cookies, _ = self._login(app)

        status, _, _, body = call_wsgi(app, path="/", query="tab=accounts", cookies=cookies)
        self.assertEqual(status, "200 OK")
        mgmt_summary.assert_called_once_with(self.management_db, "owner")
        self.assertIn("Tổng tài khoản", body)
        self.assertIn("12", body)
        self.assertIn("Phiếu đang mở", body)
        self.assertNotIn("<script>", body)
        self.assertIn("&lt;script&gt;", body)

        status, _, _, body = call_wsgi(app, path="/", query="tab=billing", cookies=cookies)
        self.assertEqual(status, "200 OK")
        billing_summary.assert_called_once_with(self.billing_db)
        self.assertIn("Tổng hóa đơn", body)
        self.assertIn("42", body)

    def test_graceful_unavailable_modules_and_missing_dbs(self) -> None:
        app = admin.create_app(
            self._base_env(REPORT_DB="", MANAGEMENT_DB="", BILLING_DB=""),
            clock=self.clock,
            module_loader=lambda _name: None,
        )
        cookies, _ = self._login(app)

        for tab in ("crashes", "accounts", "billing"):
            status, _, _, body = call_wsgi(app, path="/", query=f"tab={tab}", cookies=cookies)
            self.assertEqual(status, "200 OK")
            self.assertIn("Mô-đun chưa khả dụng", body)

        # Modules exist, but DB paths unset
        modules = {
            "dashboard": dashboard,
            "management": types.SimpleNamespace(summary=lambda _db, _role: {}),
            "billing": types.SimpleNamespace(summary=lambda _db: {}),
        }
        app2 = admin.create_app(
            self._base_env(REPORT_DB="", MANAGEMENT_DB="", BILLING_DB=""),
            clock=self.clock,
            module_loader=lambda name: modules.get(name),
        )
        cookies2, _ = self._login(app2)
        for tab in ("crashes", "accounts", "billing"):
            status, _, _, body = call_wsgi(app2, path="/", query=f"tab={tab}", cookies=cookies2)
            self.assertEqual(status, "200 OK")
            self.assertIn("Chưa cấu hình", body)

    def test_never_accepts_db_paths_or_commands_from_http(self) -> None:
        load_spy = MagicMock(wraps=dashboard.load_summary)
        mgmt_spy = MagicMock(return_value={"accounts": 1})
        billing_spy = MagicMock(return_value={"invoices": 2})
        modules = {
            "dashboard": types.SimpleNamespace(
                load_summary=load_spy,
                render_html=dashboard.render_html,
            ),
            "management": types.SimpleNamespace(summary=mgmt_spy),
            "billing": types.SimpleNamespace(summary=billing_spy),
        }
        app = admin.create_app(
            self._base_env(),
            clock=self.clock,
            module_loader=lambda name: modules.get(name),
        )
        cookies, _ = self._login(app)

        status, _, _, _ = call_wsgi(
            app,
            path="/",
            query="tab=crashes&db=/etc/passwd&report_db=/tmp/evil.db&cmd=id",
            cookies=cookies,
        )
        self.assertEqual(status, "200 OK")
        load_spy.assert_called_once_with(self.report_db)

        status, _, _, _ = call_wsgi(
            app,
            path="/",
            query="tab=accounts&db=/etc/passwd&management_db=/tmp/evil.db&role=admin",
            cookies=cookies,
        )
        self.assertEqual(status, "200 OK")
        mgmt_spy.assert_called_once_with(self.management_db, "owner")

        status, _, _, _ = call_wsgi(
            app,
            path="/",
            query="tab=billing&db=/etc/passwd&billing_db=/tmp/evil.db&cmd=rm",
            cookies=cookies,
        )
        self.assertEqual(status, "200 OK")
        billing_spy.assert_called_once_with(self.billing_db)

        # Invalid tab / unknown route / disallowed methods
        status, _, _, _ = call_wsgi(app, path="/", query="tab=exec", cookies=cookies)
        self.assertEqual(status, "400 Bad Request")

        status, _, _, _ = call_wsgi(app, path="/api/raw", cookies=cookies)
        self.assertEqual(status, "404 Not Found")

        status, _, _, _ = call_wsgi(app, method="DELETE", path="/", cookies=cookies)
        self.assertEqual(status, "405 Method Not Allowed")

        status, _, _, _ = call_wsgi(app, method="GET", path="/logout", cookies=cookies)
        self.assertEqual(status, "405 Method Not Allowed")

    def test_waitress_binds_loopback_18788_only(self) -> None:
        fake_serve = MagicMock()
        fake_waitress = types.SimpleNamespace(serve=fake_serve)
        with patch.dict(sys.modules, {"waitress": fake_waitress}):
            admin.serve_app(self._base_env())

        fake_serve.assert_called_once()
        _, kwargs = fake_serve.call_args
        self.assertEqual(kwargs["host"], "127.0.0.1")
        self.assertEqual(kwargs["port"], 18788)


if __name__ == "__main__":
    unittest.main()

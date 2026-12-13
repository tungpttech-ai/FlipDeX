"""Local read-only Vietnamese admin dashboard for FlipDeX.

Serves a WSGI web interface strictly on loopback 127.0.0.1:18788 via Waitress.
No public access, no JavaScript, no external assets, no caching, and no
database paths or commands accepted from HTTP.
"""

from __future__ import annotations

from collections import OrderedDict
from collections.abc import Callable, Mapping
from dataclasses import dataclass
import hashlib
import hmac
import html
from http.cookies import CookieError, SimpleCookie
import importlib
import math
import os
import secrets
import sys
from threading import Lock
import time
from typing import Any
from urllib.parse import parse_qs, urlsplit

HOST = "127.0.0.1"
PORT = 18788
OPERATOR_ROLE = "owner"

MIN_PASSWORD_LENGTH = 32
SESSION_COOKIE_NAME = "flipdex_admin_session"
PRELOGIN_CSRF_COOKIE_NAME = "flipdex_admin_csrf"

SESSION_TTL_SECONDS = 1800
PRELOGIN_CSRF_TTL_SECONDS = 600
MAX_ACTIVE_SESSIONS = 16

MAX_LOGIN_FAILURES = 5
FAILURE_WINDOW_SECONDS = 900
LOCKOUT_SECONDS = 900

MAX_BODY_BYTES = 4096
MAX_COOKIE_HEADER_BYTES = 4096

ALLOWED_HOSTS = frozenset({
    f"{HOST}:{PORT}",
    f"localhost:{PORT}",
    f"[::1]:{PORT}",
})
ALLOWED_REMOTE_ADDRS = frozenset({"127.0.0.1", "::1"})

TABS: tuple[tuple[str, str], ...] = (
    ("crashes", "Báo cáo lỗi"),
    ("accounts", "Tài khoản & Phiếu hỗ trợ"),
    ("billing", "Thanh toán thử nghiệm (Sandbox)"),
)
VALID_TAB_KEYS = frozenset(key for key, _ in TABS)

DISALLOWED_SUMMARY_KEYS: frozenset[str] = frozenset({
    "actor",
    "actor_role",
    "assignee",
    "by_assignee",
    "scope",
})

NESTED_TOTAL_LABELS: dict[tuple[str, str], str] = {
    ("users", "total"): "Tổng người dùng",
    ("users", "active"): "Người dùng đang hoạt động",
    ("installations", "total"): "Tổng cài đặt",
    ("installations", "active"): "Cài đặt đang hoạt động",
    ("tickets", "total"): "Tổng phiếu hỗ trợ",
    ("audit_events", "total"): "Tổng sự kiện kiểm toán",
}

ROLE_LABELS: dict[str, str] = {
    "owner": "Chủ sở hữu (Owner)",
    "admin": "Quản trị viên (Admin)",
    "support": "Hỗ trợ (Support)",
    "operator": "Vận hành (Operator)",
    "billing": "Thanh toán (Billing)",
    "auditor": "Kiểm toán (Auditor)",
    "viewer": "Chỉ xem (Viewer)",
    "staff": "Nhân viên (Staff)",
    "member": "Thành viên (Member)",
    "user": "Người dùng (User)",
}

TICKET_STATUS_LABELS: dict[str, str] = {
    "open": "Đang mở",
    "new": "Mới tạo",
    "pending": "Chờ xử lý",
    "in_progress": "Đang xử lý",
    "waiting": "Đang chờ phản hồi",
    "triaged": "Đã phân loại",
    "resolved": "Đã giải quyết",
    "closed": "Đã đóng",
    "canceled": "Đã hủy",
    "cancelled": "Đã hủy",
    "reopened": "Mở lại",
}

COMMON_METRIC_LABELS: dict[str, str] = {
    "accounts": "Tổng tài khoản",
    "total_accounts": "Tổng tài khoản",
    "active_accounts": "Tài khoản đang hoạt động",
    "suspended_accounts": "Tài khoản bị tạm khóa",
    "disabled_accounts": "Tài khoản đã vô hiệu hóa",
    "users": "Tổng người dùng",
    "total_users": "Tổng người dùng",
    "active_users": "Người dùng đang hoạt động",
    "installations": "Tổng cài đặt",
    "total_installations": "Tổng cài đặt",
    "active_installations": "Cài đặt đang hoạt động",
    "owners": "Quản trị viên (owner)",
    "admins": "Quản trị viên",
    "tickets": "Tổng phiếu hỗ trợ",
    "total_tickets": "Tổng phiếu hỗ trợ",
    "open_tickets": "Phiếu đang mở",
    "pending_tickets": "Phiếu chờ xử lý",
    "in_progress_tickets": "Phiếu đang xử lý",
    "closed_tickets": "Phiếu đã đóng",
    "resolved_tickets": "Phiếu đã giải quyết",
    "audit_events": "Tổng sự kiện kiểm toán",
    "total_audit_events": "Tổng sự kiện kiểm toán",
    "sessions": "Phiên hoạt động",
    "subscriptions": "Gói đăng ký",
    "total_subscriptions": "Tổng gói đăng ký",
    "active_subscriptions": "Gói đang hiệu lực",
    "canceled_subscriptions": "Gói đã hủy",
    "expired_subscriptions": "Gói đã hết hạn",
    "invoices": "Tổng hóa đơn",
    "total_invoices": "Tổng hóa đơn",
    "paid_invoices": "Hóa đơn đã thanh toán",
    "unpaid_invoices": "Hóa đơn chưa thanh toán",
    "pending_invoices": "Hóa đơn chờ xử lý",
    "failed_invoices": "Hóa đơn thất bại",
    "refunded_invoices": "Hóa đơn đã hoàn tiền",
    "transactions": "Tổng giao dịch",
    "total_transactions": "Tổng giao dịch",
    "succeeded_transactions": "Giao dịch thành công",
    "failed_transactions": "Giao dịch thất bại",
    "refunds": "Lượt hoàn tiền",
    "customers": "Khách hàng thử nghiệm",
    "webhook_events": "Sự kiện webhook",
    "sandbox_events": "Sự kiện thử nghiệm",
}


class AdminConfigError(ValueError):
    """Raised when required admin dashboard configuration is invalid."""


@dataclass(frozen=True)
class AdminConfig:
    password_digest: bytes
    report_db: str
    management_db: str
    billing_db: str
    session_ttl: int = SESSION_TTL_SECONDS
    max_login_failures: int = MAX_LOGIN_FAILURES
    failure_window: int = FAILURE_WINDOW_SECONDS
    lockout_seconds: int = LOCKOUT_SECONDS

    @classmethod
    def from_env(cls, environ: Mapping[str, str] | None = None) -> AdminConfig:
        env = os.environ if environ is None else environ
        password = env.get("FLIPDEX_ADMIN_PASSWORD", "")
        validate_password(password)

        if "REPORT_DB" in env:
            report_db = env["REPORT_DB"].strip()
        else:
            report_db = "reports.sqlite3"
        management_db = env.get("MANAGEMENT_DB", "").strip()
        billing_db = env.get("BILLING_DB", "").strip()

        return cls(
            password_digest=hashlib.sha256(password.encode("utf-8")).digest(),
            report_db=report_db,
            management_db=management_db,
            billing_db=billing_db,
        )


def validate_password(password: str) -> None:
    if not isinstance(password, str) or len(password) < MIN_PASSWORD_LENGTH:
        raise AdminConfigError(
            f"FLIPDEX_ADMIN_PASSWORD bắt buộc phải có ít nhất {MIN_PASSWORD_LENGTH} ký tự."
        )
    if not password.strip():
        raise AdminConfigError("FLIPDEX_ADMIN_PASSWORD không được chỉ chứa khoảng trắng.")
    if any(ord(ch) < 32 or ord(ch) == 127 for ch in password):
        raise AdminConfigError("FLIPDEX_ADMIN_PASSWORD không được chứa ký tự điều khiển.")


@dataclass
class SessionRecord:
    session_id: str
    csrf_token: str
    operator: str
    created_at: float
    expires_at: float


def _load_sibling_module(name: str) -> Any | None:
    candidates: list[str] = []
    if __package__:
        candidates.append(f"{__package__}.{name}")
    candidates.append(name)
    for mod_name in candidates:
        try:
            return importlib.import_module(mod_name)
        except ModuleNotFoundError as exc:
            if exc.name in (mod_name, name, __package__):
                continue
            return None
        except ImportError:
            return None
    return None


def _esc(value: Any) -> str:
    return html.escape(str(value), quote=True)


def _is_numeric_count(value: Any) -> bool:
    if isinstance(value, bool):
        return False
    if isinstance(value, int):
        return True
    if isinstance(value, float):
        return math.isfinite(value)
    return False


def _format_count(value: Any) -> str:
    if isinstance(value, bool):
        return "Có" if value else "Không"
    if isinstance(value, int):
        return f"{value:,}".replace(",", ".")
    if isinstance(value, float):
        return f"{value:,.2f}".replace(",", "_").replace(".", ",").replace("_", ".")
    return str(value)


def _metric_label(key: str) -> str:
    normalized = key.strip().lower()
    if normalized in COMMON_METRIC_LABELS:
        return COMMON_METRIC_LABELS[normalized]
    return key.replace("_", " ").strip().capitalize() or key


def _role_label(key: str) -> str:
    normalized = key.strip().lower().replace("-", "_").replace(" ", "_")
    if normalized in ROLE_LABELS:
        return ROLE_LABELS[normalized]
    return key.strip() or "Không xác định"


def _ticket_status_label(key: str) -> str:
    normalized = key.strip().lower().replace("-", "_").replace(" ", "_")
    if normalized in TICKET_STATUS_LABELS:
        return TICKET_STATUS_LABELS[normalized]
    return key.strip() or "Không xác định"


@dataclass(frozen=True)
class SummaryMetric:
    key: str
    label: str
    value: int | float


@dataclass(frozen=True)
class SummaryBreakdown:
    title: str
    key_header: str
    empty_message: str
    rows: tuple[tuple[str, int | float], ...]


@dataclass(frozen=True)
class SummaryView:
    totals: tuple[SummaryMetric, ...]
    breakdowns: tuple[SummaryBreakdown, ...]


def _extract_summary_view(data: Mapping[str, Any]) -> SummaryView:
    totals: list[SummaryMetric] = []
    breakdowns: list[SummaryBreakdown] = []
    handled_sections: set[str] = set()

    nested_specs: tuple[tuple[str, tuple[str, ...]], ...] = (
        ("users", ("total", "active")),
        ("installations", ("total", "active")),
        ("tickets", ("total",)),
        ("audit_events", ("total",)),
    )
    for section_name, fields in nested_specs:
        section = data.get(section_name)
        if isinstance(section, Mapping):
            handled_sections.add(section_name)
            for field in fields:
                val = section.get(field)
                if _is_numeric_count(val):
                    label = NESTED_TOTAL_LABELS.get(
                        (section_name, field),
                        _metric_label(f"{field}_{section_name}"),
                    )
                    totals.append(
                        SummaryMetric(
                            key=f"{section_name}.{field}",
                            label=label,
                            value=val,
                        )
                    )

    users_section = data.get("users")
    if isinstance(users_section, Mapping):
        by_role = users_section.get("by_role")
        if isinstance(by_role, Mapping):
            role_items = [
                (str(k), v)
                for k, v in by_role.items()
                if _is_numeric_count(v)
            ]
            role_items.sort(key=lambda item: (-item[1], item[0].lower()))
            breakdowns.append(
                SummaryBreakdown(
                    title="Người dùng theo vai trò",
                    key_header="Vai trò",
                    empty_message="Chưa có dữ liệu người dùng theo vai trò.",
                    rows=tuple((_role_label(k), v) for k, v in role_items),
                )
            )

    tickets_section = data.get("tickets")
    if isinstance(tickets_section, Mapping):
        by_status = tickets_section.get("by_status")
        if isinstance(by_status, Mapping):
            status_items = [
                (str(k), v)
                for k, v in by_status.items()
                if _is_numeric_count(v)
            ]
            status_items.sort(key=lambda item: (-item[1], item[0].lower()))
            breakdowns.append(
                SummaryBreakdown(
                    title="Phiếu hỗ trợ theo trạng thái",
                    key_header="Trạng thái",
                    empty_message="Chưa có dữ liệu phiếu hỗ trợ theo trạng thái.",
                    rows=tuple((_ticket_status_label(k), v) for k, v in status_items),
                )
            )

    for raw_key, val in data.items():
        key = str(raw_key)
        norm = key.strip().lower()
        if norm in DISALLOWED_SUMMARY_KEYS or key in handled_sections:
            continue
        if _is_numeric_count(val):
            totals.append(
                SummaryMetric(
                    key=key,
                    label=_metric_label(key),
                    value=val,
                )
            )
        elif isinstance(val, Mapping):
            for sub_field in ("total", "active"):
                sub_val = val.get(sub_field)
                if _is_numeric_count(sub_val):
                    metric_key = (
                        f"total_{norm}" if sub_field == "total" else f"{sub_field}_{norm}"
                    )
                    label = (
                        COMMON_METRIC_LABELS.get(metric_key)
                        or COMMON_METRIC_LABELS.get(norm)
                        or _metric_label(metric_key)
                    )
                    totals.append(
                        SummaryMetric(
                            key=f"{key}.{sub_field}",
                            label=label,
                            value=sub_val,
                        )
                    )

    return SummaryView(totals=tuple(totals), breakdowns=tuple(breakdowns))


def _extract_dashboard_main(full_html: str) -> str:
    start_tag = "<main>"
    end_tag = "</main>"
    start_idx = full_html.find(start_tag)
    end_idx = full_html.rfind(end_tag)
    if start_idx != -1 and end_idx != -1 and end_idx > start_idx:
        return full_html[start_idx + len(start_tag) : end_idx].strip()
    return f'<section class="panel"><p class="empty">{_esc(full_html)}</p></section>'


def _parse_cookies(raw_header: str) -> dict[str, str]:
    if not raw_header or len(raw_header) > MAX_COOKIE_HEADER_BYTES:
        return {}
    jar = SimpleCookie()
    try:
        jar.load(raw_header)
    except CookieError:
        return {}
    return {key: morsel.value for key, morsel in jar.items()}


def _build_cookie_header(
    name: str,
    value: str,
    *,
    max_age: int,
    secure: bool,
) -> str:
    parts = [
        f"{name}={value}",
        "Path=/",
        "HttpOnly",
        "SameSite=Strict",
        f"Max-Age={max_age}",
    ]
    if secure:
        parts.append("Secure")
    return "; ".join(parts)


class AdminApp:
    """WSGI application for the local FlipDeX Vietnamese admin dashboard."""

    def __init__(
        self,
        config: AdminConfig,
        *,
        clock: Callable[[], float] = time.monotonic,
        module_loader: Callable[[str], Any | None] = _load_sibling_module,
    ) -> None:
        self.config = config
        self._clock = clock
        self._module_loader = module_loader
        self._lock = Lock()
        self._sessions: OrderedDict[str, SessionRecord] = OrderedDict()
        self._login_failures: list[float] = []
        self._locked_until: float = 0.0

    def __call__(self, environ: dict[str, Any], start_response: Callable) -> list[bytes]:
        status, headers, body = self._handle(environ)
        start_response(status, headers)
        if environ.get("REQUEST_METHOD", "GET").upper() == "HEAD":
            return []
        return [body]

    def _base_headers(
        self,
        *,
        content_type: str = "text/html; charset=utf-8",
        extra: list[tuple[str, str]] | None = None,
    ) -> list[tuple[str, str]]:
        headers: list[tuple[str, str]] = [
            ("Content-Type", content_type),
            ("Cache-Control", "no-store, no-cache, must-revalidate, private"),
            ("Pragma", "no-cache"),
            ("Expires", "0"),
            ("X-Content-Type-Options", "nosniff"),
            ("X-Frame-Options", "DENY"),
            ("Referrer-Policy", "no-referrer"),
            (
                "Content-Security-Policy",
                "default-src 'none'; style-src 'unsafe-inline'; img-src 'none'; "
                "script-src 'none'; connect-src 'none'; frame-ancestors 'none'; "
                "base-uri 'none'; form-action 'self'",
            ),
        ]
        if extra:
            headers.extend(extra)
        return headers

    def _html_response(
        self,
        status: str,
        html_text: str,
        *,
        extra_headers: list[tuple[str, str]] | None = None,
    ) -> tuple[str, list[tuple[str, str]], bytes]:
        body = html_text.encode("utf-8")
        headers = self._base_headers(extra=extra_headers)
        headers.append(("Content-Length", str(len(body))))
        return status, headers, body

    def _redirect(
        self,
        location: str,
        *,
        extra_headers: list[tuple[str, str]] | None = None,
    ) -> tuple[str, list[tuple[str, str]], bytes]:
        headers = self._base_headers(
            content_type="text/plain; charset=utf-8",
            extra=[("Location", location), *(extra_headers or [])],
        )
        headers.append(("Content-Length", "0"))
        return "303 See Other", headers, b""

    def _error_response(
        self,
        status: str,
        title: str,
        message: str,
        *,
        extra_headers: list[tuple[str, str]] | None = None,
    ) -> tuple[str, list[tuple[str, str]], bytes]:
        page = _render_shell(
            title=title,
            body_html=(
                '<section class="auth-card">'
                f"<h1>{_esc(title)}</h1>"
                f'<p class="alert alert-error">{_esc(message)}</p>'
                '<p class="meta"><a class="link" href="/">Quay lại bảng điều khiển</a></p>'
                "</section>"
            ),
        )
        return self._html_response(status, page, extra_headers=extra_headers)

    def _is_https(self, environ: dict[str, Any]) -> bool:
        return str(environ.get("wsgi.url_scheme", "http")).lower() == "https"

    def _check_loopback_and_host(self, environ: dict[str, Any]) -> tuple[bool, str]:
        remote_addr = str(environ.get("REMOTE_ADDR", "")).strip()
        if remote_addr and remote_addr not in ALLOWED_REMOTE_ADDRS:
            return False, "Chỉ cho phép truy cập từ địa chỉ loopback nội bộ (127.0.0.1)."

        host = str(environ.get("HTTP_HOST", "")).strip().lower()
        if not host or host not in ALLOWED_HOSTS:
            return False, "Header Host không nằm trong danh sách cho phép nội bộ."
        return True, ""

    def _check_origin_for_post(self, environ: dict[str, Any]) -> bool:
        origin = str(environ.get("HTTP_ORIGIN", "")).strip()
        if origin:
            parsed = urlsplit(origin)
            if parsed.scheme not in ("http", "https") or parsed.netloc.lower() not in ALLOWED_HOSTS:
                return False
            return True

        referer = str(environ.get("HTTP_REFERER", "")).strip()
        if referer:
            parsed = urlsplit(referer)
            if parsed.scheme not in ("http", "https") or parsed.netloc.lower() not in ALLOWED_HOSTS:
                return False
        return True

    def _read_form_body(self, environ: dict[str, Any]) -> tuple[dict[str, str] | None, str | None]:
        content_type = str(environ.get("CONTENT_TYPE", "")).split(";", 1)[0].strip().lower()
        if content_type != "application/x-www-form-urlencoded":
            return None, "415 Unsupported Media Type"

        raw_length = str(environ.get("CONTENT_LENGTH") or "").strip()
        try:
            length = int(raw_length) if raw_length else 0
        except ValueError:
            return None, "400 Bad Request"

        if length < 0 or length > MAX_BODY_BYTES:
            return None, "413 Content Too Large"

        stream = environ.get("wsgi.input")
        if stream is None:
            return {}, None

        raw_bytes = stream.read(length + 1)
        if len(raw_bytes) > MAX_BODY_BYTES:
            return None, "413 Content Too Large"

        try:
            decoded = raw_bytes.decode("utf-8", errors="strict")
        except UnicodeDecodeError:
            return None, "400 Bad Request"

        parsed = parse_qs(decoded, keep_blank_values=True, strict_parsing=False)
        form = {key: values[0] if values else "" for key, values in parsed.items()}
        return form, None

    def _purge_expired_sessions_locked(self, now: float) -> None:
        expired = [sid for sid, rec in self._sessions.items() if rec.expires_at <= now]
        for sid in expired:
            self._sessions.pop(sid, None)

    def _get_session(self, environ: dict[str, Any]) -> SessionRecord | None:
        cookies = _parse_cookies(str(environ.get("HTTP_COOKIE", "")))
        sid = cookies.get(SESSION_COOKIE_NAME, "")
        if not sid:
            return None
        now = self._clock()
        with self._lock:
            self._purge_expired_sessions_locked(now)
            rec = self._sessions.get(sid)
            if rec is None or rec.expires_at <= now:
                self._sessions.pop(sid, None)
                return None
            return rec

    def _create_session(self) -> SessionRecord:
        now = self._clock()
        sid = secrets.token_urlsafe(32)
        csrf_token = secrets.token_urlsafe(32)
        record = SessionRecord(
            session_id=sid,
            csrf_token=csrf_token,
            operator=OPERATOR_ROLE,
            created_at=now,
            expires_at=now + self.config.session_ttl,
        )
        with self._lock:
            self._purge_expired_sessions_locked(now)
            while len(self._sessions) >= MAX_ACTIVE_SESSIONS:
                self._sessions.popitem(last=False)
            self._sessions[sid] = record
        return record

    def _delete_session(self, sid: str) -> None:
        with self._lock:
            self._sessions.pop(sid, None)

    def _lockout_remaining(self, now: float) -> int:
        with self._lock:
            if self._locked_until > now:
                return max(1, int(self._locked_until - now + 0.999))
            return 0

    def _record_login_failure(self, now: float) -> int:
        with self._lock:
            cutoff = now - self.config.failure_window
            self._login_failures = [ts for ts in self._login_failures if ts >= cutoff]
            self._login_failures.append(now)
            if len(self._login_failures) >= self.config.max_login_failures:
                self._locked_until = now + self.config.lockout_seconds
                self._login_failures.clear()
                return self.config.lockout_seconds
            return 0

    def _clear_login_failures(self) -> None:
        with self._lock:
            self._login_failures.clear()
            self._locked_until = 0.0

    def _handle(self, environ: dict[str, Any]) -> tuple[str, list[tuple[str, str]], bytes]:
        ok, reason = self._check_loopback_and_host(environ)
        if not ok:
            return self._error_response("403 Forbidden", "Truy cập bị từ chối", reason)

        method = str(environ.get("REQUEST_METHOD", "GET")).upper()
        path = str(environ.get("PATH_INFO", "/")) or "/"

        if path == "/login":
            if method in ("GET", "HEAD"):
                return self._handle_login_get(environ)
            if method == "POST":
                return self._handle_login_post(environ)
            return self._error_response(
                "405 Method Not Allowed",
                "Phương thức không được hỗ trợ",
                "Đường dẫn /login chỉ chấp nhận GET hoặc POST.",
                extra_headers=[("Allow", "GET, HEAD, POST")],
            )

        if path == "/logout":
            if method == "POST":
                return self._handle_logout_post(environ)
            return self._error_response(
                "405 Method Not Allowed",
                "Phương thức không được hỗ trợ",
                "Đường dẫn /logout chỉ chấp nhận POST.",
                extra_headers=[("Allow", "POST")],
            )

        if path == "/":
            if method in ("GET", "HEAD"):
                return self._handle_dashboard_get(environ)
            return self._error_response(
                "405 Method Not Allowed",
                "Phương thức không được hỗ trợ",
                "Trang quản trị chỉ đọc và chỉ chấp nhận GET.",
                extra_headers=[("Allow", "GET, HEAD")],
            )

        return self._error_response(
            "404 Not Found",
            "Không tìm thấy trang",
            "Đường dẫn yêu cầu không tồn tại trên bảng quản trị nội bộ.",
        )

    def _render_login_page(
        self,
        environ: dict[str, Any],
        *,
        status: str = "200 OK",
        error_message: str = "",
        extra_headers: list[tuple[str, str]] | None = None,
    ) -> tuple[str, list[tuple[str, str]], bytes]:
        csrf_token = secrets.token_urlsafe(32)
        csrf_cookie = _build_cookie_header(
            PRELOGIN_CSRF_COOKIE_NAME,
            csrf_token,
            max_age=PRELOGIN_CSRF_TTL_SECONDS,
            secure=self._is_https(environ),
        )
        headers = [("Set-Cookie", csrf_cookie), *(extra_headers or [])]
        alert_html = (
            f'<p class="alert alert-error" role="alert">{_esc(error_message)}</p>'
            if error_message
            else ""
        )
        body_html = f"""
<section class="auth-card" aria-label="Đăng nhập quản trị nội bộ">
  <div class="badge-row">
    <span class="badge">Chỉ loopback {HOST}:{PORT}</span>
    <span class="badge">Chỉ đọc · {OPERATOR_ROLE}</span>
  </div>
  <h1>Quản trị nội bộ FlipDeX</h1>
  <p class="meta">Nhập mật khẩu quản trị từ biến môi trường <code>FLIPDEX_ADMIN_PASSWORD</code> để mở phiên làm việc cục bộ.</p>
  {alert_html}
  <form method="post" action="/login" class="login-form">
    <input type="hidden" name="csrf_token" value="{_esc(csrf_token)}">
    <label for="password">Mật khẩu quản trị</label>
    <input id="password" name="password" type="password" autocomplete="current-password" required autofocus>
    <button type="submit" class="btn-primary">Đăng nhập</button>
  </form>
  <p class="hint">Phiên tự hết hạn sau {self.config.session_ttl // 60} phút. Không lưu bộ nhớ đệm trình duyệt.</p>
</section>
"""
        return self._html_response(
            status,
            _render_shell(title="Đăng nhập quản trị nội bộ — FlipDeX", body_html=body_html),
            extra_headers=headers,
        )

    def _handle_login_get(self, environ: dict[str, Any]) -> tuple[str, list[tuple[str, str]], bytes]:
        if self._get_session(environ) is not None:
            return self._redirect("/")
        return self._render_login_page(environ)

    def _handle_login_post(self, environ: dict[str, Any]) -> tuple[str, list[tuple[str, str]], bytes]:
        if not self._check_origin_for_post(environ):
            return self._error_response(
                "403 Forbidden",
                "Yêu cầu không hợp lệ",
                "Nguồn gửi yêu cầu (Origin/Referer) không hợp lệ.",
            )

        now = self._clock()
        remaining = self._lockout_remaining(now)
        if remaining > 0:
            return self._render_login_page(
                environ,
                status="429 Too Many Requests",
                error_message=(
                    f"Đăng nhập tạm khóa do nhập sai quá nhiều lần. Vui lòng thử lại sau {remaining} giây."
                ),
                extra_headers=[("Retry-After", str(remaining))],
            )

        form, err_status = self._read_form_body(environ)
        if err_status is not None or form is None:
            return self._error_response(
                err_status or "400 Bad Request",
                "Dữ liệu gửi lên không hợp lệ",
                "Vui lòng gửi biểu mẫu đăng nhập hợp lệ.",
            )

        cookies = _parse_cookies(str(environ.get("HTTP_COOKIE", "")))
        cookie_csrf = cookies.get(PRELOGIN_CSRF_COOKIE_NAME, "")
        form_csrf = form.get("csrf_token", "")
        if not cookie_csrf or not form_csrf or not hmac.compare_digest(cookie_csrf, form_csrf):
            return self._error_response(
                "403 Forbidden",
                "Lỗi xác thực CSRF",
                "Mã chống giả mạo CSRF không hợp lệ hoặc đã hết hạn. Hãy tải lại trang đăng nhập.",
            )

        candidate = form.get("password", "")
        candidate_digest = hashlib.sha256(candidate.encode("utf-8")).digest()
        if not hmac.compare_digest(candidate_digest, self.config.password_digest):
            lock_seconds = self._record_login_failure(now)
            if lock_seconds > 0:
                return self._render_login_page(
                    environ,
                    status="429 Too Many Requests",
                    error_message=(
                        f"Đăng nhập tạm khóa do nhập sai quá nhiều lần. Vui lòng thử lại sau {lock_seconds} giây."
                    ),
                    extra_headers=[("Retry-After", str(lock_seconds))],
                )
            return self._render_login_page(
                environ,
                status="401 Unauthorized",
                error_message="Mật khẩu quản trị không đúng.",
            )

        self._clear_login_failures()
        session = self._create_session()
        secure = self._is_https(environ)
        session_cookie = _build_cookie_header(
            SESSION_COOKIE_NAME,
            session.session_id,
            max_age=self.config.session_ttl,
            secure=secure,
        )
        clear_prelogin_csrf = _build_cookie_header(
            PRELOGIN_CSRF_COOKIE_NAME,
            "",
            max_age=0,
            secure=secure,
        )
        return self._redirect(
            "/",
            extra_headers=[
                ("Set-Cookie", session_cookie),
                ("Set-Cookie", clear_prelogin_csrf),
            ],
        )

    def _handle_logout_post(self, environ: dict[str, Any]) -> tuple[str, list[tuple[str, str]], bytes]:
        if not self._check_origin_for_post(environ):
            return self._error_response(
                "403 Forbidden",
                "Yêu cầu không hợp lệ",
                "Nguồn gửi yêu cầu (Origin/Referer) không hợp lệ.",
            )

        session = self._get_session(environ)
        if session is None:
            return self._redirect("/login")

        form, err_status = self._read_form_body(environ)
        if err_status is not None or form is None:
            return self._error_response(
                err_status or "400 Bad Request",
                "Dữ liệu gửi lên không hợp lệ",
                "Yêu cầu đăng xuất không hợp lệ.",
            )

        form_csrf = form.get("csrf_token", "")
        if not form_csrf or not hmac.compare_digest(form_csrf, session.csrf_token):
            return self._error_response(
                "403 Forbidden",
                "Lỗi xác thực CSRF",
                "Mã xác thực đăng xuất không hợp lệ.",
            )

        self._delete_session(session.session_id)
        clear_cookie = _build_cookie_header(
            SESSION_COOKIE_NAME,
            "",
            max_age=0,
            secure=self._is_https(environ),
        )
        return self._redirect("/login", extra_headers=[("Set-Cookie", clear_cookie)])

    def _handle_dashboard_get(self, environ: dict[str, Any]) -> tuple[str, list[tuple[str, str]], bytes]:
        session = self._get_session(environ)
        if session is None:
            return self._redirect("/login")

        query = parse_qs(str(environ.get("QUERY_STRING", "")), keep_blank_values=False)
        tab = query.get("tab", ["crashes"])[0].strip().lower()
        if tab not in VALID_TAB_KEYS:
            return self._error_response(
                "400 Bad Request",
                "Thẻ xem không hợp lệ",
                "Chỉ hỗ trợ các thẻ: crashes, accounts, billing.",
            )

        if tab == "crashes":
            tab_html = self._render_crashes_tab()
        elif tab == "accounts":
            tab_html = self._render_accounts_tab()
        else:
            tab_html = self._render_billing_tab()

        nav_items = []
        for key, label in TABS:
            active_cls = " tab-active" if key == tab else ""
            aria_cur = ' aria-current="page"' if key == tab else ""
            nav_items.append(
                f'<a class="tab-link{active_cls}" href="/?tab={_esc(key)}"{aria_cur}>{_esc(label)}</a>'
            )

        body_html = f"""
<header class="topbar">
  <div class="topbar-brand">
    <h1>Bảng quản trị nội bộ FlipDeX</h1>
    <div class="badge-row">
      <span class="badge">Vận hành: {_esc(session.operator)}</span>
      <span class="badge">Chế độ chỉ đọc</span>
      <span class="badge">Loopback {HOST}:{PORT}</span>
    </div>
  </div>
  <form method="post" action="/logout" class="logout-form">
    <input type="hidden" name="csrf_token" value="{_esc(session.csrf_token)}">
    <button type="submit" class="btn-secondary">Đăng xuất</button>
  </form>
</header>

<nav class="tabs" aria-label="Danh mục quản trị">
  {"".join(nav_items)}
</nav>

<div class="tab-content">
  {tab_html}
</div>
"""
        page = _render_shell(
            title="Bảng quản trị nội bộ FlipDeX",
            body_html=body_html,
        )
        return self._html_response("200 OK", page)

    def _render_unavailable_panel(self, title: str, status_badge: str, message: str) -> str:
        return (
            '<section class="panel status-panel">'
            f'<div class="panel-head"><h2>{_esc(title)}</h2>'
            f'<span class="badge badge-warn">{_esc(status_badge)}</span></div>'
            f'<p class="notice">{_esc(message)}</p>'
            "</section>"
        )

    def _render_crashes_tab(self) -> str:
        dashboard_mod = self._module_loader("dashboard")
        if (
            dashboard_mod is None
            or not callable(getattr(dashboard_mod, "load_summary", None))
            or not callable(getattr(dashboard_mod, "render_html", None))
        ):
            return self._render_unavailable_panel(
                "Báo cáo lỗi",
                "Mô-đun chưa khả dụng",
                "Không thể nạp mô-đun dashboard để tổng hợp báo cáo lỗi.",
            )

        if not self.config.report_db:
            return self._render_unavailable_panel(
                "Báo cáo lỗi",
                "Chưa cấu hình",
                "Biến môi trường REPORT_DB chưa được thiết lập.",
            )

        if not os.path.isfile(self.config.report_db):
            return self._render_unavailable_panel(
                "Báo cáo lỗi",
                "Chưa có dữ liệu",
                "Chưa tìm thấy tệp cơ sở dữ liệu báo cáo lỗi theo cấu hình REPORT_DB.",
            )

        try:
            summary = dashboard_mod.load_summary(self.config.report_db)
            rendered_full = dashboard_mod.render_html(summary)
        except Exception:
            return self._render_unavailable_panel(
                "Báo cáo lỗi",
                "Không thể đọc",
                "Không thể đọc hoặc tổng hợp dữ liệu từ cơ sở dữ liệu báo cáo lỗi (REPORT_DB).",
            )

        fragment = _extract_dashboard_main(str(rendered_full))
        return f'<div class="dashboard-embed">{fragment}</div>'

    def _render_summary_tab(
        self,
        *,
        title: str,
        description: str,
        module_name: str,
        env_var_name: str,
        db_path: str,
        pass_operator: bool,
        sandbox_badge: str = "",
        sandbox_notice: str = "",
    ) -> str:
        mod = self._module_loader(module_name)
        summary_fn = getattr(mod, "summary", None) if mod is not None else None
        if mod is None or not callable(summary_fn):
            return self._render_unavailable_panel(
                title,
                "Mô-đun chưa khả dụng",
                f"Mô-đun {module_name} chưa được cài đặt hoặc chưa cung cấp hàm summary().",
            )

        if not db_path:
            return self._render_unavailable_panel(
                title,
                "Chưa cấu hình",
                f"Biến môi trường {env_var_name} chưa được thiết lập.",
            )

        if not os.path.isfile(db_path):
            return self._render_unavailable_panel(
                title,
                "Chưa có dữ liệu",
                f"Chưa tìm thấy tệp cơ sở dữ liệu theo cấu hình {env_var_name}.",
            )

        try:
            data = summary_fn(db_path, OPERATOR_ROLE) if pass_operator else summary_fn(db_path)
        except Exception:
            return self._render_unavailable_panel(
                title,
                "Không thể đọc",
                f"Không thể lấy số liệu tổng hợp từ mô-đun {module_name} ({env_var_name}).",
            )

        if not isinstance(data, Mapping):
            return self._render_unavailable_panel(
                title,
                "Dữ liệu không hợp lệ",
                f"Mô-đun {module_name} trả về định dạng tổng hợp không hợp lệ.",
            )

        view = _extract_summary_view(data)
        badges_html = (
            f'<div class="badge-row">'
            + (f'<span class="badge badge-warn">{_esc(sandbox_badge)}</span>' if sandbox_badge else "")
            + f'<span class="badge badge-ok">Khả dụng · {_esc(env_var_name)}</span>'
            + "</div>"
        )
        notice_html = (
            f'<p class="notice"><strong>Môi trường thử nghiệm (Sandbox):</strong> {_esc(sandbox_notice)}</p>'
            if sandbox_notice
            else ""
        )

        if not view.totals and not view.breakdowns:
            return (
                '<section class="panel">'
                f'<div class="panel-head"><h2>{_esc(title)}</h2>{badges_html}</div>'
                f'<p class="hint">{_esc(description)}</p>'
                f"{notice_html}"
                '<p class="empty">Chưa có chỉ số tổng hợp nào được ghi nhận.</p>'
                "</section>"
            )

        sections_html: list[str] = []
        if view.totals:
            cards_html = "\n".join(
                (
                    '<div class="card">'
                    f'<div class="label">{_esc(metric.label)}</div>'
                    f'<div class="value">{_esc(_format_count(metric.value))}</div>'
                    f'<div class="sub"><code>{_esc(metric.key)}</code></div>'
                    "</div>"
                )
                for metric in view.totals
            )
            rows_html = "\n".join(
                (
                    "<tr>"
                    f"<td>{_esc(metric.label)}</td>"
                    f"<td><code>{_esc(metric.key)}</code></td>"
                    f'<td class="num">{_esc(_format_count(metric.value))}</td>'
                    "</tr>"
                )
                for metric in view.totals
            )
            sections_html.append(
                f"""
  <section class="cards" aria-label="Tổng quan chỉ số">
    {cards_html}
  </section>

  <section class="panel">
    <h3>Chi tiết bộ đếm tổng hợp</h3>
    <table>
      <thead>
        <tr>
          <th>Chỉ số</th>
          <th>Khóa dữ liệu</th>
          <th class="num">Giá trị</th>
        </tr>
      </thead>
      <tbody>
        {rows_html}
      </tbody>
    </table>
  </section>"""
            )

        if view.breakdowns:
            breakdown_panels: list[str] = []
            for breakdown in view.breakdowns:
                if breakdown.rows:
                    b_rows = "\n".join(
                        (
                            "<tr>"
                            f"<td>{_esc(label)}</td>"
                            f'<td class="num">{_esc(_format_count(count))}</td>'
                            "</tr>"
                        )
                        for label, count in breakdown.rows
                    )
                else:
                    b_rows = (
                        f'<tr><td colspan="2" class="empty">{_esc(breakdown.empty_message)}</td></tr>'
                    )
                breakdown_panels.append(
                    f"""
    <section class="panel">
      <h3>{_esc(breakdown.title)}</h3>
      <table>
        <thead>
          <tr>
            <th>{_esc(breakdown.key_header)}</th>
            <th class="num">Số lượng</th>
          </tr>
        </thead>
        <tbody>
          {b_rows}
        </tbody>
      </table>
    </section>"""
                )
            sections_html.append(
                f"""
  <div class="grid">
    {"".join(breakdown_panels)}
  </div>"""
            )

        return f"""
<section class="panel-group">
  <div class="panel-head">
    <div>
      <h2>{_esc(title)}</h2>
      <p class="hint">{_esc(description)}</p>
    </div>
    {badges_html}
  </div>
  {notice_html}
  {"".join(sections_html)}
</section>
"""

    def _render_accounts_tab(self) -> str:
        return self._render_summary_tab(
            title="Tài khoản & Phiếu hỗ trợ",
            description=(
                "Số liệu tổng hợp chỉ đọc từ mô-đun management với vai trò vận hành owner."
            ),
            module_name="management",
            env_var_name="MANAGEMENT_DB",
            db_path=self.config.management_db,
            pass_operator=True,
        )

    def _render_billing_tab(self) -> str:
        return self._render_summary_tab(
            title="Thanh toán thử nghiệm (Sandbox)",
            description="Số liệu tổng hợp chỉ đọc từ mô-đun billing cho môi trường thử nghiệm (sandbox).",
            module_name="billing",
            env_var_name="BILLING_DB",
            db_path=self.config.billing_db,
            pass_operator=False,
            sandbox_badge="Sandbox · Thử nghiệm",
            sandbox_notice="Các chỉ số bên dưới thuộc môi trường thử nghiệm (sandbox), không phải dữ liệu thanh toán thực tế.",
        )


def _render_shell(*, title: str, body_html: str) -> str:
    return f"""<!DOCTYPE html>
<html lang="vi">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>{_esc(title)}</title>
<style>
:root {{
  color-scheme: light dark;
  --bg: #f4f6f9;
  --card: #ffffff;
  --text: #182026;
  --muted: #5c7080;
  --border: #d8e1e8;
  --accent: #137cbd;
  --accent-hover: #106ba3;
  --warn-bg: #fff8e1;
  --warn-border: #d9822b;
  --err-bg: #fdecea;
  --err-border: #c23030;
  --ok-bg: #e6f4ea;
  --ok-text: #137333;
  --code-bg: #eef2f6;
}}
@media (prefers-color-scheme: dark) {{
  :root {{
    --bg: #11161b;
    --card: #1b222a;
    --text: #eef2f6;
    --muted: #9fb0c0;
    --border: #2f3b47;
    --accent: #48aff0;
    --accent-hover: #2b95d6;
    --warn-bg: #2c2214;
    --warn-border: #d9822b;
    --err-bg: #341a1a;
    --err-border: #eb5757;
    --ok-bg: #172e21;
    --ok-text: #7ee2a8;
    --code-bg: #25303b;
  }}
}}
* {{ box-sizing: border-box; }}
body {{
  margin: 0;
  padding: 20px 16px 40px;
  font-family: system-ui, -apple-system, BlinkMacSystemFont, "Segoe UI", sans-serif;
  background: var(--bg);
  color: var(--text);
  line-height: 1.5;
}}
.container {{ max-width: 1160px; margin: 0 auto; }}
.topbar {{
  display: flex;
  flex-wrap: wrap;
  justify-content: space-between;
  align-items: center;
  gap: 12px;
  margin-bottom: 18px;
  padding-bottom: 14px;
  border-bottom: 1px solid var(--border);
}}
.topbar-brand h1 {{ margin: 0 0 6px; font-size: 1.45rem; }}
h1 {{ margin: 0 0 8px; font-size: 1.5rem; }}
h2 {{ margin: 0 0 10px; font-size: 1.15rem; }}
h3 {{ margin: 0 0 10px; font-size: 1.02rem; }}
.meta {{ color: var(--muted); font-size: 0.92rem; margin: 0 0 12px; }}
.hint {{ color: var(--muted); font-size: 0.88rem; margin: 0 0 12px; }}
.badge-row {{ display: flex; flex-wrap: wrap; gap: 6px; margin-bottom: 4px; }}
.badge {{
  display: inline-block;
  font-size: 0.78rem;
  font-weight: 600;
  padding: 3px 9px;
  border-radius: 999px;
  background: var(--code-bg);
  color: var(--muted);
  border: 1px solid var(--border);
}}
.badge-ok {{ background: var(--ok-bg); color: var(--ok-text); border-color: transparent; }}
.badge-warn {{ background: var(--warn-bg); color: var(--text); border-color: var(--warn-border); }}
.tabs {{
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-bottom: 20px;
}}
.tab-link {{
  text-decoration: none;
  color: var(--text);
  background: var(--card);
  border: 1px solid var(--border);
  border-radius: 8px;
  padding: 9px 14px;
  font-size: 0.94rem;
  font-weight: 600;
}}
.tab-link:hover {{ border-color: var(--accent); }}
.tab-active {{
  background: var(--accent);
  color: #ffffff;
  border-color: var(--accent);
}}
.auth-card {{
  max-width: 440px;
  margin: 48px auto 0;
  background: var(--card);
  border: 1px solid var(--border);
  border-radius: 12px;
  padding: 24px;
}}
.login-form {{ display: flex; flex-direction: column; gap: 10px; margin: 16px 0 12px; }}
.login-form label {{ font-weight: 600; font-size: 0.92rem; }}
.login-form input[type="password"] {{
  width: 100%;
  padding: 10px 12px;
  border: 1px solid var(--border);
  border-radius: 8px;
  background: var(--bg);
  color: var(--text);
  font-size: 1rem;
}}
.btn-primary, .btn-secondary {{
  cursor: pointer;
  border-radius: 8px;
  font-weight: 600;
  font-size: 0.92rem;
  padding: 9px 14px;
  border: 1px solid transparent;
}}
.btn-primary {{ background: var(--accent); color: #ffffff; }}
.btn-primary:hover {{ background: var(--accent-hover); }}
.btn-secondary {{
  background: var(--card);
  color: var(--text);
  border-color: var(--border);
}}
.btn-secondary:hover {{ border-color: var(--accent); }}
.alert {{
  padding: 10px 12px;
  border-radius: 8px;
  font-size: 0.92rem;
  margin: 12px 0;
}}
.alert-error {{
  background: var(--err-bg);
  border-left: 4px solid var(--err-border);
}}
.notice {{
  background: var(--warn-bg);
  border-left: 4px solid var(--warn-border);
  padding: 12px 14px;
  border-radius: 6px;
  margin: 14px 0 18px;
  font-size: 0.94rem;
}}
.panel-head {{
  display: flex;
  flex-wrap: wrap;
  justify-content: space-between;
  align-items: flex-start;
  gap: 10px;
  margin-bottom: 12px;
}}
.cards {{
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(175px, 1fr));
  gap: 12px;
  margin-bottom: 18px;
}}
.card {{
  background: var(--card);
  border: 1px solid var(--border);
  border-radius: 8px;
  padding: 14px;
}}
.card .label {{ color: var(--muted); font-size: 0.85rem; }}
.card .value {{ font-size: 1.5rem; font-weight: 700; margin-top: 4px; font-variant-numeric: tabular-nums; }}
.card .sub {{ color: var(--muted); font-size: 0.8rem; margin-top: 4px; }}
.grid {{
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(300px, 1fr));
  gap: 16px;
  margin-bottom: 16px;
}}
.grid .panel {{ margin-bottom: 0; }}
.dashboard-embed header {{ margin-bottom: 16px; }}
.dashboard-embed h1 {{ font-size: 1.25rem; margin: 0 0 6px; }}
.panel {{
  background: var(--card);
  border: 1px solid var(--border);
  border-radius: 8px;
  padding: 16px;
  overflow-x: auto;
  margin-bottom: 16px;
}}
table {{ width: 100%; border-collapse: collapse; font-size: 0.92rem; }}
th, td {{
  text-align: left;
  padding: 8px 10px;
  border-bottom: 1px solid var(--border);
  vertical-align: top;
}}
th {{ color: var(--muted); font-weight: 600; }}
thead th {{
  border-bottom: 2px solid var(--border);
  white-space: nowrap;
}}
tbody tr:hover {{ background: var(--code-bg); }}
.num {{ text-align: right; white-space: nowrap; font-variant-numeric: tabular-nums; }}
.empty {{ color: var(--muted); text-align: center; padding: 16px; }}
code {{
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  font-size: 0.85rem;
  background: var(--code-bg);
  padding: 1px 5px;
  border-radius: 4px;
  word-break: break-word;
  overflow-wrap: anywhere;
}}
.link {{ color: var(--accent); text-decoration: none; }}
.link:hover {{ text-decoration: underline; }}
footer {{ margin-top: 20px; color: var(--muted); font-size: 0.85rem; }}
</style>
</head>
<body>
<div class="container">
{body_html}
</div>
</body>
</html>
"""


def create_app(
    environ: Mapping[str, str] | None = None,
    *,
    clock: Callable[[], float] = time.monotonic,
    module_loader: Callable[[str], Any | None] = _load_sibling_module,
) -> AdminApp:
    config = AdminConfig.from_env(environ)
    return AdminApp(config, clock=clock, module_loader=module_loader)


def serve_app(environ: Mapping[str, str] | None = None) -> None:
    from waitress import serve

    wsgi_app = create_app(environ)
    serve(
        wsgi_app,
        host=HOST,
        port=PORT,
        max_request_body_size=MAX_BODY_BYTES + 1,
        ident="flipdex-admin",
    )


def main() -> int:
    try:
        serve_app()
    except AdminConfigError as exc:
        print(f"Lỗi cấu hình: {exc}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

"""Offline static HTML error dashboard generator for FlipDeX.

Reads the SQLite report database strictly in read-only mode (URI ?mode=ro)
and writes a single private (0600) static HTML summary file. No HTTP server,
no read API, no network access, no external assets, no JavaScript, no tracking.
"""

from __future__ import annotations

import argparse
from collections import Counter
from contextlib import closing
from dataclasses import dataclass
from datetime import datetime, timezone
import html
import json
import os
from pathlib import Path
import sqlite3
import sys
import time
from typing import Any

try:
    from . import receiver
except ImportError:
    import receiver

SCHEMA_VERSION = 1

EXPECTED_COLUMNS = frozenset({"id", "received", "payload"})

NO_FRAME_LABEL = "(Không có frame)"

BUSY_TIMEOUT_MS = 5000
MAX_DB_BYTES = 512 * 1024 * 1024
MAX_ROWS = 20_000
MAX_PAYLOAD_BYTES = 16384
MAX_OUTPUT_BYTES = 1 * 1024 * 1024
MAX_DISTRIBUTION_ROWS = 100
DEFAULT_TOP = 20
MAX_TOP = 100
DAY_SECONDS = 86400


class DashboardError(Exception):
    """Raised when the database cannot be read or validated safely."""


@dataclass(frozen=True)
class OriginStat:
    first_frame: str
    kind: str
    exception: str
    count: int


@dataclass(frozen=True)
class DashboardSummary:
    schema_version: int
    generated_at: int
    total_rows: int
    total_valid: int
    corrupt_count: int
    count_24h: int
    count_7d: int
    count_30d: int
    older_than_30d: int
    future_count: int
    no_frame_30d: int
    top_limit: int
    by_version: tuple[tuple[int, int], ...]
    by_sdk: tuple[tuple[int, int], ...]
    by_kind: tuple[tuple[str, int], ...]
    top_origins: tuple[OriginStat, ...]

    def to_dict(self) -> dict[str, Any]:
        return {
            "schema_version": self.schema_version,
            "generated_at": self.generated_at,
            "generated_at_utc": format_utc(self.generated_at),
            "total_rows": self.total_rows,
            "total_valid": self.total_valid,
            "corrupt_count": self.corrupt_count,
            "count_24h": self.count_24h,
            "count_7d": self.count_7d,
            "count_30d": self.count_30d,
            "older_than_30d": self.older_than_30d,
            "future_count": self.future_count,
            "no_frame_30d": self.no_frame_30d,
            "top_limit": self.top_limit,
            "by_version": [{"version": v, "count": c} for v, c in self.by_version],
            "by_sdk": [{"sdk": s, "count": c} for s, c in self.by_sdk],
            "by_kind": [{"kind": k, "count": c} for k, c in self.by_kind],
            "top_origins": [
                {
                    "first_frame": item.first_frame,
                    "kind": item.kind,
                    "exception": item.exception,
                    "count": item.count,
                }
                for item in self.top_origins
            ],
        }


def format_utc(timestamp: int) -> str:
    return datetime.fromtimestamp(timestamp, tz=timezone.utc).strftime(
        "%Y-%m-%d %H:%M:%S UTC"
    )


def _sqlite_ro_uri(db_path: str) -> str:
    return Path(os.path.abspath(db_path)).as_uri() + "?mode=ro"


def _connect_readonly(db_path: str) -> sqlite3.Connection:
    if not db_path:
        raise DashboardError("Đường dẫn cơ sở dữ liệu không hợp lệ.")
    if not os.path.exists(db_path):
        raise DashboardError(f"Không tìm thấy cơ sở dữ liệu: {db_path}")
    if not os.path.isfile(db_path):
        raise DashboardError(f"Đường dẫn cơ sở dữ liệu không phải tệp thường: {db_path}")

    db_size = os.path.getsize(db_path)
    if db_size > MAX_DB_BYTES:
        raise DashboardError(
            f"Cơ sở dữ liệu vượt quá giới hạn kích thước ({db_size} > {MAX_DB_BYTES} byte)."
        )

    try:
        conn = sqlite3.connect(
            _sqlite_ro_uri(db_path),
            uri=True,
            timeout=BUSY_TIMEOUT_MS / 1000.0,
        )
    except sqlite3.Error as exc:
        raise DashboardError(f"Không thể mở cơ sở dữ liệu ở chế độ chỉ đọc: {exc}") from exc

    try:
        conn.execute(f"PRAGMA busy_timeout = {BUSY_TIMEOUT_MS}")
        conn.execute("PRAGMA query_only = ON")
        _verify_schema(conn)
    except Exception:
        conn.close()
        raise
    return conn


def _verify_schema(conn: sqlite3.Connection) -> None:
    try:
        table = conn.execute(
            "SELECT name FROM sqlite_master WHERE type = 'table' AND name = 'reports'"
        ).fetchone()
        if table is None:
            raise DashboardError("Cơ sở dữ liệu thiếu bảng 'reports'.")
        columns = {row[1] for row in conn.execute("PRAGMA table_info(reports)").fetchall()}
    except sqlite3.Error as exc:
        raise DashboardError(f"Lỗi kiểm tra schema cơ sở dữ liệu: {exc}") from exc

    if columns != EXPECTED_COLUMNS:
        raise DashboardError(
            "Schema bảng 'reports' không khớp kỳ vọng (cần đúng các cột: id, received, payload)."
        )


def _parse_valid_record(
    row_id: Any,
    received: Any,
    payload_text: Any,
) -> tuple[int, int, int, str, str, str, bool] | None:
    if not isinstance(row_id, str):
        return None
    if type(received) is not int or not (0 <= received < 10**12):
        return None
    if not isinstance(payload_text, str):
        return None
    if len(payload_text.encode("utf-8")) > MAX_PAYLOAD_BYTES:
        return None

    try:
        report = json.loads(payload_text)
    except (ValueError, RecursionError):
        return None

    if not receiver.valid(report):
        return None
    if report["id"] != row_id:
        return None

    frames = report["frames"]
    has_frame = len(frames) > 0
    first_frame = frames[0] if has_frame else NO_FRAME_LABEL
    return (
        received,
        report["version"],
        report["sdk"],
        report["kind"],
        report["exception"],
        first_frame,
        has_frame,
    )


def load_summary(
    db_path: str,
    now: int | None = None,
    top: int = DEFAULT_TOP,
) -> DashboardSummary:
    if now is None:
        now = int(time.time())
    if type(now) is not int or not (0 <= now < 10**12):
        raise DashboardError("Mốc thời gian UTC không hợp lệ.")
    if type(top) is not int or not (1 <= top <= MAX_TOP):
        raise DashboardError(f"Tham số --top phải nằm trong khoảng 1..{MAX_TOP}.")

    cutoff_24h = now - DAY_SECONDS
    cutoff_7d = now - 7 * DAY_SECONDS
    cutoff_30d = now - 30 * DAY_SECONDS

    total_rows = 0
    total_valid = 0
    corrupt_count = 0
    count_24h = 0
    count_7d = 0
    count_30d = 0
    older_than_30d = 0
    future_count = 0
    no_frame_30d = 0

    version_counts: Counter[int] = Counter()
    sdk_counts: Counter[int] = Counter()
    kind_counts: Counter[str] = Counter()
    origin_counts: Counter[tuple[str, str, str]] = Counter()

    query = (
        "SELECT "
        "CASE WHEN typeof(id) = 'text' AND length(id) <= 64 THEN id ELSE NULL END, "
        "received, "
        "CASE WHEN typeof(payload) = 'text' AND length(payload) <= ? THEN payload ELSE NULL END "
        "FROM reports"
    )

    with closing(_connect_readonly(db_path)) as conn:
        try:
            cursor = conn.execute(query, (MAX_PAYLOAD_BYTES,))
            for row_id, received, payload_text in cursor:
                total_rows += 1
                if total_rows > MAX_ROWS:
                    raise DashboardError(
                        f"Số bản ghi vượt quá giới hạn xử lý ({MAX_ROWS} bản ghi)."
                    )

                parsed = _parse_valid_record(row_id, received, payload_text)
                if parsed is None:
                    corrupt_count += 1
                    continue

                rec_time, version, sdk, kind, exc_name, first_frame, has_frame = parsed
                total_valid += 1

                if rec_time > now:
                    future_count += 1
                    continue
                if rec_time < cutoff_30d:
                    older_than_30d += 1
                    continue

                count_30d += 1
                if rec_time >= cutoff_7d:
                    count_7d += 1
                if rec_time >= cutoff_24h:
                    count_24h += 1

                version_counts[version] += 1
                sdk_counts[sdk] += 1
                kind_counts[kind] += 1
                origin_counts[(first_frame, kind, exc_name)] += 1
                if not has_frame:
                    no_frame_30d += 1
        except sqlite3.Error as exc:
            raise DashboardError(f"Lỗi đọc dữ liệu từ SQLite: {exc}") from exc

    sorted_versions = tuple(
        sorted(version_counts.items(), key=lambda item: (-item[1], -item[0]))
    )
    sorted_sdks = tuple(
        sorted(sdk_counts.items(), key=lambda item: (-item[1], -item[0]))
    )
    sorted_kinds = tuple(
        sorted(kind_counts.items(), key=lambda item: (-item[1], item[0]))
    )
    sorted_origins = tuple(
        OriginStat(first_frame=key[0], kind=key[1], exception=key[2], count=cnt)
        for key, cnt in sorted(
            origin_counts.items(),
            key=lambda item: (-item[1], item[0][0], item[0][1], item[0][2]),
        )[:top]
    )

    return DashboardSummary(
        schema_version=SCHEMA_VERSION,
        generated_at=now,
        total_rows=total_rows,
        total_valid=total_valid,
        corrupt_count=corrupt_count,
        count_24h=count_24h,
        count_7d=count_7d,
        count_30d=count_30d,
        older_than_30d=older_than_30d,
        future_count=future_count,
        no_frame_30d=no_frame_30d,
        top_limit=top,
        by_version=sorted_versions,
        by_sdk=sorted_sdks,
        by_kind=sorted_kinds,
        top_origins=sorted_origins,
    )


def _esc(value: Any) -> str:
    return html.escape(str(value), quote=True)


def _pct(part: int, total: int) -> str:
    if total <= 0:
        return "0,0%"
    return f"{(part * 100.0) / total:.1f}%".replace(".", ",")


def _render_distribution_table(
    title: str,
    key_header: str,
    rows: tuple[tuple[Any, int], ...],
    total: int,
    max_rows: int = MAX_DISTRIBUTION_ROWS,
) -> str:
    if not rows:
        body = (
            '<tr><td colspan="3" class="empty">'
            "Chưa có báo cáo hợp lệ trong 30 ngày qua."
            "</td></tr>"
        )
    else:
        shown_rows = rows[:max_rows]
        hidden_rows = rows[max_rows:]
        parts = [
            (
                "<tr>"
                f"<td><code>{_esc(label)}</code></td>"
                f'<td class="num">{_esc(count)}</td>'
                f'<td class="num">{_esc(_pct(count, total))}</td>'
                "</tr>"
            )
            for label, count in shown_rows
        ]
        if hidden_rows:
            other_count = sum(count for _, count in hidden_rows)
            parts.append(
                "<tr>"
                f"<td>Khác ({_esc(len(hidden_rows))} giá trị)</td>"
                f'<td class="num">{_esc(other_count)}</td>'
                f'<td class="num">{_esc(_pct(other_count, total))}</td>'
                "</tr>"
            )
        body = "\n".join(parts)
    return (
        "<section class=\"panel\">"
        f"<h2>{_esc(title)}</h2>"
        "<table>"
        "<thead><tr>"
        f"<th>{_esc(key_header)}</th>"
        '<th class="num">Số báo cáo</th>'
        '<th class="num">Tỷ lệ (30 ngày)</th>'
        "</tr></thead>"
        f"<tbody>{body}</tbody>"
        "</table>"
        "</section>"
    )


def _render_origins_table(summary: DashboardSummary) -> str:
    if not summary.top_origins:
        body = (
            '<tr><td colspan="6" class="empty">'
            "Chưa có điểm phát sinh nào trong 30 ngày qua."
            "</td></tr>"
        )
    else:
        parts: list[str] = []
        for idx, item in enumerate(summary.top_origins, start=1):
            parts.append(
                "<tr>"
                f'<td class="num">{_esc(idx)}</td>'
                f"<td><code>{_esc(item.first_frame)}</code></td>"
                f"<td><code>{_esc(item.kind)}</code></td>"
                f"<td><code>{_esc(item.exception)}</code></td>"
                f'<td class="num">{_esc(item.count)}</td>'
                f'<td class="num">{_esc(_pct(item.count, summary.count_30d))}</td>'
                "</tr>"
            )
        body = "\n".join(parts)

    return (
        '<section class="panel">'
        f"<h2>Top {_esc(summary.top_limit)} điểm phát sinh từ frame đầu (30 ngày qua)</h2>"
        "<p class=\"hint\">"
        "Sắp xếp ổn định theo số báo cáo giảm dần, sau đó theo frame đầu, loại lỗi và lớp ngoại lệ. "
        f"Báo cáo không có frame trong 30 ngày qua: <strong>{_esc(summary.no_frame_30d)}</strong> "
        f"(hiển thị là <code>{_esc(NO_FRAME_LABEL)}</code>)."
        "</p>"
        "<table>"
        "<thead><tr>"
        '<th class="num">#</th>'
        "<th>Frame đầu</th>"
        "<th>Loại lỗi</th>"
        "<th>Lớp ngoại lệ</th>"
        '<th class="num">Số báo cáo</th>'
        '<th class="num">Tỷ lệ (30 ngày)</th>'
        "</tr></thead>"
        f"<tbody>{body}</tbody>"
        "</table>"
        "</section>"
    )


def render_html(summary: DashboardSummary) -> str:
    generated_utc = format_utc(summary.generated_at)
    outside_30d = summary.older_than_30d + summary.future_count

    version_section = _render_distribution_table(
        "Phân bố theo versionCode (30 ngày qua)",
        "versionCode",
        summary.by_version,
        summary.count_30d,
    )
    sdk_section = _render_distribution_table(
        "Phân bố theo Android SDK (30 ngày qua)",
        "Android SDK",
        summary.by_sdk,
        summary.count_30d,
    )
    kind_section = _render_distribution_table(
        "Phân bố theo loại lỗi (30 ngày qua)",
        "Loại lỗi",
        summary.by_kind,
        summary.count_30d,
    )
    origins_section = _render_origins_table(summary)

    return f"""<!DOCTYPE html>
<html lang="vi">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'unsafe-inline'; img-src 'none'; script-src 'none'; connect-src 'none'; frame-ancestors 'none'; base-uri 'none'; form-action 'none'">
<title>Bảng tổng hợp lỗi nội bộ FlipDeX</title>
<style>
:root {{
  color-scheme: light dark;
  --bg: #f6f7f9;
  --card: #ffffff;
  --text: #182026;
  --muted: #5c7080;
  --border: #d8e1e8;
  --warn-bg: #fff8e1;
  --warn-border: #d9822b;
  --code-bg: #eef2f6;
}}
@media (prefers-color-scheme: dark) {{
  :root {{
    --bg: #11161b;
    --card: #1b222a;
    --text: #eef2f6;
    --muted: #9fb0c0;
    --border: #2f3b47;
    --warn-bg: #2c2214;
    --warn-border: #d9822b;
    --code-bg: #25303b;
  }}
}}
* {{ box-sizing: border-box; }}
body {{
  margin: 0;
  padding: 24px 16px 40px;
  font-family: system-ui, -apple-system, BlinkMacSystemFont, "Segoe UI", sans-serif;
  background: var(--bg);
  color: var(--text);
  line-height: 1.5;
}}
main {{ max-width: 1120px; margin: 0 auto; }}
header {{ margin-bottom: 18px; }}
h1 {{ margin: 0 0 6px; font-size: 1.6rem; }}
h2 {{ margin: 0 0 12px; font-size: 1.1rem; }}
.meta {{ color: var(--muted); font-size: 0.92rem; margin: 0; }}
.notice {{
  background: var(--warn-bg);
  border-left: 4px solid var(--warn-border);
  padding: 12px 14px;
  border-radius: 6px;
  margin: 16px 0 20px;
  font-size: 0.94rem;
}}
.cards {{
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(170px, 1fr));
  gap: 12px;
  margin-bottom: 20px;
}}
.card {{
  background: var(--card);
  border: 1px solid var(--border);
  border-radius: 8px;
  padding: 14px;
}}
.card .label {{ color: var(--muted); font-size: 0.85rem; }}
.card .value {{ font-size: 1.55rem; font-weight: 700; margin-top: 4px; }}
.card .sub {{ color: var(--muted); font-size: 0.8rem; margin-top: 4px; }}
.grid {{
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(300px, 1fr));
  gap: 16px;
  margin-bottom: 16px;
}}
.panel {{
  background: var(--card);
  border: 1px solid var(--border);
  border-radius: 8px;
  padding: 16px;
  overflow-x: auto;
}}
.hint {{ color: var(--muted); font-size: 0.88rem; margin: 0 0 12px; }}
table {{ width: 100%; border-collapse: collapse; font-size: 0.92rem; }}
th, td {{
  text-align: left;
  padding: 8px 10px;
  border-bottom: 1px solid var(--border);
  vertical-align: top;
}}
th {{ color: var(--muted); font-weight: 600; }}
.num {{ text-align: right; white-space: nowrap; font-variant-numeric: tabular-nums; }}
.empty {{ color: var(--muted); text-align: center; padding: 16px; }}
code {{
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  font-size: 0.86rem;
  background: var(--code-bg);
  padding: 1px 5px;
  border-radius: 4px;
  word-break: break-word;
}}
footer {{
  margin-top: 20px;
  color: var(--muted);
  font-size: 0.86rem;
}}
</style>
</head>
<body>
<main>
  <header>
    <h1>Bảng tổng hợp báo cáo lỗi nội bộ FlipDeX</h1>
    <p class="meta">
      Thời điểm xuất (UTC): <strong>{_esc(generated_utc)}</strong>
      · Phiên bản tổng hợp: <code>v{_esc(summary.schema_version)}</code>
      · Nguồn đọc: SQLite chỉ đọc (ngoại tuyến)
    </p>
  </header>

  <section class="notice" aria-label="Lưu ý giới hạn dữ liệu">
    <strong>Lưu ý quan trọng:</strong> Điểm nhận báo cáo công khai nên dữ liệu có thể chứa
    <strong>báo cáo giả mạo hoặc trùng lặp</strong>. Không dùng các số liệu này để suy ra
    <strong>số người dùng thực</strong>, số thiết bị hoạt động hay tỷ lệ không lỗi
    (<strong>crash-free</strong>). Mốc thời gian phân loại theo thời điểm máy chủ nhận
    (<code>received</code>, giờ UTC).
  </section>

  <section class="cards" aria-label="Tổng quan số báo cáo">
    <div class="card">
      <div class="label">Báo cáo 24 giờ qua</div>
      <div class="value">{_esc(summary.count_24h)}</div>
      <div class="sub">Trong [UTC-24h, UTC]</div>
    </div>
    <div class="card">
      <div class="label">Báo cáo 7 ngày qua</div>
      <div class="value">{_esc(summary.count_7d)}</div>
      <div class="sub">Trong [UTC-7d, UTC]</div>
    </div>
    <div class="card">
      <div class="label">Báo cáo 30 ngày qua</div>
      <div class="value">{_esc(summary.count_30d)}</div>
      <div class="sub">Phạm vi các bảng phân bố</div>
    </div>
    <div class="card">
      <div class="label">Tổng bản ghi hợp lệ</div>
      <div class="value">{_esc(summary.total_valid)}</div>
      <div class="sub">Ngoài 30 ngày: {_esc(outside_30d)} (cũ: {_esc(summary.older_than_30d)}, tương lai: {_esc(summary.future_count)})</div>
    </div>
    <div class="card">
      <div class="label">Bản ghi hỏng bỏ qua</div>
      <div class="value">{_esc(summary.corrupt_count)}</div>
      <div class="sub">Tổng dòng đã quét: {_esc(summary.total_rows)}</div>
    </div>
  </section>

  <div class="grid">
    {version_section}
    {sdk_section}
    {kind_section}
  </div>

  {origins_section}

  <footer>
    <p>
      Tệp HTML tĩnh ngoại tuyến, không có JavaScript, CDN hay tracking; không hiển thị
      payload thô, UUID, thông tin nhập hay dữ liệu tùy ý. Tệp được tạo mới với quyền riêng
      tư <code>0600</code>. Để thu hồi bản cục bộ, hãy xóa tệp HTML này khỏi máy.
    </p>
  </footer>
</main>
</body>
</html>
"""


def write_private_html(out_path: str, html_text: str) -> None:
    if not out_path:
        raise DashboardError("Đường dẫn tệp xuất không hợp lệ.")
    data = html_text.encode("utf-8")
    if len(data) > MAX_OUTPUT_BYTES:
        raise DashboardError(
            f"Kích thước HTML xuất vượt quá giới hạn ({len(data)} > {MAX_OUTPUT_BYTES} byte)."
        )

    flags = os.O_WRONLY | os.O_CREAT | os.O_EXCL
    if hasattr(os, "O_NOFOLLOW"):
        flags |= os.O_NOFOLLOW

    fd = os.open(out_path, flags, 0o600)
    try:
        os.fchmod(fd, 0o600)
        with os.fdopen(fd, "wb") as handle:
            fd = -1
            handle.write(data)
    except Exception:
        if fd >= 0:
            os.close(fd)
        try:
            os.unlink(out_path)
        except OSError:
            pass
        raise


def export_dashboard(
    db_path: str,
    out_path: str,
    now: int | None = None,
    top: int = DEFAULT_TOP,
) -> DashboardSummary:
    summary = load_summary(db_path=db_path, now=now, top=top)
    html_text = render_html(summary)
    write_private_html(out_path, html_text)
    return summary


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        description=(
            "Xuất bảng tổng hợp lỗi nội bộ FlipDeX dạng HTML tĩnh ngoại tuyến "
            "từ SQLite chỉ đọc sang tệp mới riêng tư (0600)."
        )
    )
    parser.add_argument(
        "--db",
        default=os.environ.get("REPORT_DB", "reports.sqlite3"),
        help="Đường dẫn tới tệp SQLite reports (mặc định: biến REPORT_DB hoặc reports.sqlite3).",
    )
    parser.add_argument(
        "--out",
        "-o",
        required=True,
        help="Đường dẫn tệp HTML mới cần xuất (bắt buộc chưa tồn tại, tạo quyền 0600).",
    )
    parser.add_argument(
        "--now",
        type=int,
        default=None,
        help="Mốc thời gian tham chiếu Unix UTC (giây). Mặc định lấy giờ hệ thống hiện tại.",
    )
    parser.add_argument(
        "--top",
        type=int,
        default=DEFAULT_TOP,
        help=f"Số điểm phát sinh hàng đầu từ frame đầu trong 30 ngày (1..{MAX_TOP}, mặc định: {DEFAULT_TOP}).",
    )
    return parser


def main(argv: list[str] | None = None) -> int:
    parser = build_parser()
    args = parser.parse_args(argv)
    try:
        summary = export_dashboard(
            db_path=args.db,
            out_path=args.out,
            now=args.now,
            top=args.top,
        )
    except FileExistsError:
        print(
            f"Lỗi: tệp đích đã tồn tại, từ chối ghi đè: {args.out}",
            file=sys.stderr,
        )
        return 1
    except (DashboardError, OSError) as exc:
        print(f"Lỗi: {exc}", file=sys.stderr)
        return 1

    print(
        f"Đã xuất bảng tổng hợp ({summary.count_30d} báo cáo/30 ngày, "
        f"{summary.corrupt_count} bản ghi hỏng bỏ qua) tới {args.out}"
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

"""Read a single FlipDeX diagnostic by its eight-character support code."""
import argparse
import json
import re
import sqlite3
from contextlib import closing
from pathlib import Path

DEFAULT_DB = Path.home() / ".local/share/flipdex-reports/reports.sqlite3"


def findings(details):
    route = details["route"]
    if route["selected"] < 0:
        yield "Không tìm thấy màn hình ngoài phù hợp tại thời điểm lấy mẫu."
    if route["monitor"] >= 0 and route["window"] >= 0 and route["window"] != route["monitor"]:
        yield "Cửa sổ hiển thị khác màn hình đích đã chọn."
    if route["window"] == 1:
        yield "Cửa sổ đang ở display 1 (màn phụ trên Flip5)."
    if route["running"] and not route["surfaceValid"]:
        yield "DeX đang chạy nhưng bề mặt hiển thị chưa sẵn sàng."
    if route["running"] and route["virtual"] < 0:
        yield "DeX đang chạy nhưng không có màn hình ảo."
    for event, age, actual, expected in details["events"]:
        if event == "HOME_RESUMED" and expected >= 0 and actual != expected:
            yield f"Trước {age} ms, DesktopHome ở màn {actual}, màn ảo dự kiến là {expected}."
        if event == "HOME_REQUEST" and expected == 0:
            yield f"Trước {age} ms, không mở được DesktopHome trên màn {actual}."


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("code")
    parser.add_argument("--db", type=Path, default=DEFAULT_DB)
    args = parser.parse_args()
    if not re.fullmatch("[0-9a-f]{8}", args.code):
        parser.error("Mã gồm 8 chữ số hoặc chữ cái a-f.")
    with closing(sqlite3.connect(args.db.resolve().as_uri() + "?mode=ro", uri=True)) as db:
        rows = db.execute("SELECT datetime(received,'unixepoch'),payload FROM reports WHERE id GLOB ?",
                          (args.code + "-*",)).fetchall()
    if not rows:
        parser.error("Chưa nhận báo cáo hoặc báo cáo đã hết hạn.")
    for received, payload in rows:
        report = json.loads(payload)
        print(received, "UTC")
        print(json.dumps(report, indent=2))
        if "diagnostics" in report:
            for line in findings(report["diagnostics"]):
                print("-", line)


if __name__ == "__main__":
    main()

# Vận hành dữ liệu báo cáo lỗi FlipDeX

Tài liệu này hướng dẫn dọn dữ liệu quá hạn, sao lưu nhất quán, xóa bản sao lưu hết hạn, khôi phục khi ngừng dịch vụ và quay lui cho cơ sở dữ liệu SQLite của `receiver.py` (`/var/lib/flipdex-reports/reports.sqlite3`).

## Nguyên tắc an toàn

- **Bắt buộc truyền `--db` rõ ràng**: `maintenance.py` không có đường dẫn mặc định và mở SQLite bằng URI `mode=ro` hoặc `mode=rw`, tuyệt đối không tự tạo tệp DB nguồn nếu sai đường dẫn.
- **Mặc định là `dry-run`**: lệnh `prune` chỉ đọc (`mode=ro`) và báo số bản ghi sẽ xóa. Chỉ thực sự xóa khi truyền `--apply` (`mode=rw`).
- **Transaction ngắn & `busy_timeout`**: xóa theo từng lô (`--batch-size`, mặc định `500`) với `BEGIN IMMEDIATE ... COMMIT` và `PRAGMA busy_timeout` (mặc định `5000` ms) để tránh khóa dịch vụ nhận.
- **Không in `payload`**: mọi kết quả stdout/stderr là JSON có `"version": 1`, chỉ chứa siêu dữ liệu (số dòng, kích thước, trạng thái `integrity`).
- **Sao lưu quyền riêng tư & không ghi đè**: `backup` dùng SQLite Online Backup API ra tệp tạm quyền `0600`, chạy `PRAGMA integrity_check` và chỉ gắn tên đích bằng `os.link`; từ chối ghi đè nếu tệp đích đã tồn tại.

## Các lệnh CLI

Cài `maintenance.py` cùng thư mục ứng dụng trên máy chủ:

```bash
sudo install -m 644 server/maintenance.py /opt/flipdex-reports/maintenance.py
sudo install -d -m 700 /var/backups/flipdex-reports
```

### 1. Kiểm tra toàn vẹn (`verify`)

```bash
sudo /opt/flipdex-reports/.venv/bin/python /opt/flipdex-reports/maintenance.py \
  verify --db /var/lib/flipdex-reports/reports.sqlite3
```

### 2. Dọn dữ liệu (`prune`)

Xóa các bản ghi có `received` (UTC) quá 30 ngày (`received < now - 30*86400`) và giữ tối đa `10.000` bản mới nhất (`ORDER BY received DESC, rowid DESC`), có tác dụng ngay cả khi máy chủ ngừng nhận báo cáo mới.

Chạy thử (mặc định, không thay đổi DB):

```bash
sudo /opt/flipdex-reports/.venv/bin/python /opt/flipdex-reports/maintenance.py \
  prune --db /var/lib/flipdex-reports/reports.sqlite3
```

Áp dụng thực tế:

```bash
sudo /opt/flipdex-reports/.venv/bin/python /opt/flipdex-reports/maintenance.py \
  prune --db /var/lib/flipdex-reports/reports.sqlite3 --apply
```

### 3. Sao lưu nhất quán (`backup`)

```bash
TS=$(date -u +%Y%m%dT%H%M%SZ)
sudo /opt/flipdex-reports/.venv/bin/python /opt/flipdex-reports/maintenance.py \
  backup \
  --db /var/lib/flipdex-reports/reports.sqlite3 \
  --out "/var/backups/flipdex-reports/reports-${TS}.sqlite3"
```

## Lịch chạy định kỳ (systemd timer)

Chạy hằng ngày theo giờ UTC: sao lưu nhất quán trước, sau đó dọn dữ liệu quá hạn/vượt ngưỡng, cuối cùng xóa bản sao lưu cũ. Lưu ý: nếu chưa có báo cáo đầu tiên nên tệp DB chưa tồn tại, `ConditionPathExists` sẽ bỏ qua an toàn.

`/etc/systemd/system/flipdex-reports-maintenance.service`:

```ini
[Unit]
Description=FlipDeX reports daily backup and retention prune
ConditionPathExists=/var/lib/flipdex-reports/reports.sqlite3

[Service]
Type=oneshot
UMask=0077
ExecStart=/bin/sh -eu -c '\
  /opt/flipdex-reports/.venv/bin/python /opt/flipdex-reports/maintenance.py \
    backup --db /var/lib/flipdex-reports/reports.sqlite3 \
    --out "/var/backups/flipdex-reports/reports-$(date -u +%%Y%%m%%dT%%H%%M%%SZ).sqlite3"; \
  /opt/flipdex-reports/.venv/bin/python /opt/flipdex-reports/maintenance.py \
    prune --db /var/lib/flipdex-reports/reports.sqlite3 --apply; \
  find /var/backups/flipdex-reports -maxdepth 1 -type f "(" -name "reports-*.sqlite3" -o -name "pre-restore-*.sqlite3" -o -name "pre-restore-*.sidecar-*" ")" -mtime +30 -delete'
```

`/etc/systemd/system/flipdex-reports-maintenance.timer`:

```ini
[Unit]
Description=Run FlipDeX reports maintenance daily (UTC)

[Timer]
OnCalendar=*-*-* 03:15:00 UTC
Persistent=true

[Install]
WantedBy=timers.target
```

Kích hoạt lịch chạy:

```bash
sudo systemctl daemon-reload
sudo systemctl enable --now flipdex-reports-maintenance.timer
sudo systemctl list-timers flipdex-reports-maintenance.timer
```

## Xóa bản sao lưu hết hạn

Giữ bản sao lưu định kỳ, bản chụp `pre-restore-*` và các tệp sidecar đã lưu tối đa 30 ngày (hoặc ngắn hơn, ví dụ 14 ngày) để dữ liệu đã quá hạn không tồn tại vô thời hạn trong thư mục backup.

Kiểm tra danh sách tệp sẽ xóa trước:

```bash
sudo find /var/backups/flipdex-reports -maxdepth 1 -type f \
  \( -name 'reports-*.sqlite3' -o -name 'pre-restore-*.sqlite3' -o -name 'pre-restore-*.sidecar-*' \) \
  -mtime +30 -print
```

Xóa khi đã xác nhận đúng danh sách:

```bash
sudo find /var/backups/flipdex-reports -maxdepth 1 -type f \
  \( -name 'reports-*.sqlite3' -o -name 'pre-restore-*.sqlite3' -o -name 'pre-restore-*.sidecar-*' \) \
  -mtime +30 -delete
```

## Khôi phục khi ngừng dịch vụ

Luôn ngừng cả `flipdex-reports`, `flipdex-reports-maintenance.timer` và `flipdex-reports-maintenance.service` trước khi thay tệp DB, chạy theo nguyên tắc fail-closed (dừng ngay khi có lỗi), giữ bản chụp nhất quán cùng toàn bộ tệp sidecar hiện có để quay lui.

1. Xác định bản sao lưu và kiểm tra tính toàn vẹn trước:

```bash
set -euo pipefail
BACKUP=/var/backups/flipdex-reports/reports-YYYYMMDDTHHMMSSZ.sqlite3
sudo test -f "$BACKUP"
sudo /opt/flipdex-reports/.venv/bin/python /opt/flipdex-reports/maintenance.py \
  verify --db "$BACKUP"
```

2. Ngừng dịch vụ nhận, timer và service bảo trì; hủy ngay nếu bất kỳ unit nào còn hoạt động:

```bash
sudo systemctl stop \
  flipdex-reports \
  flipdex-reports-maintenance.timer \
  flipdex-reports-maintenance.service
for unit in flipdex-reports flipdex-reports-maintenance.timer flipdex-reports-maintenance.service; do
  if sudo systemctl is-active --quiet "$unit"; then
    echo "ERROR: $unit vẫn đang chạy, hủy khôi phục." >&2
    exit 1
  fi
done
```

3. Tạo bản sao lưu nhất quán của DB hiện tại bằng CLI (gồm cả dữ liệu WAL, quyền `0600`, tự kiểm tra toàn vẹn):

```bash
TS=$(date -u +%Y%m%dT%H%M%SZ)
PRE="/var/backups/flipdex-reports/pre-restore-${TS}.sqlite3"
if sudo test -f /var/lib/flipdex-reports/reports.sqlite3; then
  sudo /opt/flipdex-reports/.venv/bin/python /opt/flipdex-reports/maintenance.py \
    backup --db /var/lib/flipdex-reports/reports.sqlite3 --out "$PRE"
fi
```

4. Dựng bản tạm với chủ sở hữu thật qua `stat -L` (theo symlink `StateDirectory` của `DynamicUser`), xác thực trước khi thay thế, giữ lại mọi tệp sidecar hiện có (`-wal`, `-shm`, `-journal`, ...) thay vì xóa, rồi thay DB chính:

```bash
sudo env BACKUP="$BACKUP" TS="$TS" bash -euo pipefail <<'EOF'
DB_DIR=/var/lib/flipdex-reports
BACKUP_DIR=/var/backups/flipdex-reports
OWNER=$(stat -L -c '%u:%g' "$DB_DIR")
STAGE="$DB_DIR/reports.sqlite3.restore"
trap 'rm -f "$STAGE"' ERR

install -m 600 -o "${OWNER%:*}" -g "${OWNER#*:}" "$BACKUP" "$STAGE"
/opt/flipdex-reports/.venv/bin/python /opt/flipdex-reports/maintenance.py \
  verify --db "$STAGE"

shopt -s nullglob
for f in "$DB_DIR"/reports.sqlite3-*; do
  sfx="${f#"$DB_DIR/reports.sqlite3-"}"
  dest="${BACKUP_DIR}/pre-restore-${TS}.sidecar-${sfx}"
  if [ -e "$dest" ]; then
    echo "ERROR: tệp đích đã tồn tại: $dest" >&2
    exit 1
  fi
  mv "$f" "$dest"
  chmod 600 "$dest"
done

mv -f "$STAGE" "$DB_DIR/reports.sqlite3"
EOF
```

5. Dọn dữ liệu quá hạn trên DB vừa khôi phục trước khi mở lại dịch vụ, rồi kiểm tra toàn vẹn lần cuối:

```bash
sudo /opt/flipdex-reports/.venv/bin/python /opt/flipdex-reports/maintenance.py \
  prune --db /var/lib/flipdex-reports/reports.sqlite3 --apply
sudo /opt/flipdex-reports/.venv/bin/python /opt/flipdex-reports/maintenance.py \
  verify --db /var/lib/flipdex-reports/reports.sqlite3
```

6. Chỉ khởi động lại dịch vụ và timer sau khi `verify` thành công, rồi kiểm tra nhật ký:

```bash
sudo systemctl start flipdex-reports flipdex-reports-maintenance.timer
sudo systemctl status flipdex-reports flipdex-reports-maintenance.timer
sudo journalctl -u flipdex-reports -n 30 --no-pager
```

## Quay lui (Rollback)

Nếu sau khi khôi phục dịch vụ gặp lỗi hoặc bản sao lưu không đúng thời điểm mong muốn, quay lại bản `$PRE` đã lưu ở bước 3 theo cùng quy trình fail-closed:

```bash
set -euo pipefail
sudo test -f "$PRE"
sudo systemctl stop \
  flipdex-reports \
  flipdex-reports-maintenance.timer \
  flipdex-reports-maintenance.service
for unit in flipdex-reports flipdex-reports-maintenance.timer flipdex-reports-maintenance.service; do
  if sudo systemctl is-active --quiet "$unit"; then
    echo "ERROR: $unit vẫn đang chạy, hủy quay lui." >&2
    exit 1
  fi
done

ROLLBACK_TS=$(date -u +%Y%m%dT%H%M%SZ)
sudo env PRE="$PRE" ROLLBACK_TS="$ROLLBACK_TS" bash -euo pipefail <<'EOF'
DB_DIR=/var/lib/flipdex-reports
BACKUP_DIR=/var/backups/flipdex-reports
OWNER=$(stat -L -c '%u:%g' "$DB_DIR")
STAGE="$DB_DIR/reports.sqlite3.rollback"
trap 'rm -f "$STAGE"' ERR

install -m 600 -o "${OWNER%:*}" -g "${OWNER#*:}" "$PRE" "$STAGE"
/opt/flipdex-reports/.venv/bin/python /opt/flipdex-reports/maintenance.py \
  verify --db "$STAGE"

shopt -s nullglob
for f in "$DB_DIR"/reports.sqlite3-*; do
  sfx="${f#"$DB_DIR/reports.sqlite3-"}"
  dest="${BACKUP_DIR}/pre-restore-${ROLLBACK_TS}.sidecar-${sfx}"
  if [ -e "$dest" ]; then
    echo "ERROR: tệp đích đã tồn tại: $dest" >&2
    exit 1
  fi
  mv "$f" "$dest"
  chmod 600 "$dest"
done

mv -f "$STAGE" "$DB_DIR/reports.sqlite3"
EOF

sudo /opt/flipdex-reports/.venv/bin/python /opt/flipdex-reports/maintenance.py \
  prune --db /var/lib/flipdex-reports/reports.sqlite3 --apply
sudo /opt/flipdex-reports/.venv/bin/python /opt/flipdex-reports/maintenance.py \
  verify --db /var/lib/flipdex-reports/reports.sqlite3
sudo systemctl start flipdex-reports flipdex-reports-maintenance.timer
sudo systemctl status flipdex-reports flipdex-reports-maintenance.timer
```

## Kiểm thử trên DB tạm

Chạy bộ kiểm thử đơn vị từ thư mục `server/` (chỉ tạo DB trong `TemporaryDirectory`, không chạm vào dữ liệu thật):

```bash
python3 -m unittest -v test_maintenance.py
```

# Triển khai nội bộ FlipDeX trên Fedora (`systemd --user`)

Thư mục `deploy/` chứa các tệp cấu hình dịch vụ `systemd` cấp người dùng (không cần quyền `root`) để vận hành nội bộ trên máy Fedora. Tất cả dịch vụ chỉ lắng nghe trên địa chỉ cục bộ `127.0.0.1` và không công khai ra mạng ngoài.

## Thành phần

| Tệp unit | Chức năng | Ghi chú |
| --- | --- | --- |
| `flipdex-admin.service` | Chạy bảng quản trị qua `venv/bin/python server/admin.py` | Tiến trình chỉ bind `127.0.0.1:18788`, nạp mật khẩu từ `admin.env` |
| `flipdex-site.service` | Phục vụ tệp tĩnh trong `website/` qua `python -m http.server` | Chỉ bind `127.0.0.1:18789`, không nạp bí mật hay CSDL |
| `flipdex-maintenance.service` | Dọn báo cáo lỗi cũ quá 30 ngày (`maintenance.py prune --apply`) | Chỉ chạy khi có tệp `reports.sqlite3` (`ConditionPathExists`), không sao lưu báo cáo cá nhân |
| `flipdex-maintenance.timer` | Lập lịch chạy `flipdex-maintenance.service` mỗi ngày | Có `Persistent=true` và `RandomizedDelaySec=15m` |

## Cấu trúc thư mục triển khai

- Thư mục gốc (`WorkingDirectory`): `~/.local/share/flipdex-admin`
  - `venv/`: môi trường ảo Python dành riêng cho triển khai
  - `server/`: mã máy chủ (`admin.py`, `maintenance.py`, ...)
  - `website/`: tệp tĩnh cho trang nội bộ
  - `data/management.sqlite3`: CSDL quản lý (`MANAGEMENT_DB`)
  - `data/billing.sqlite3`: CSDL thanh toán (`BILLING_DB`)
  - `admin.env`: tệp biến môi trường cục bộ quyền `0600` (không đưa vào Git)
- CSDL báo cáo lỗi dùng chung: `~/.local/share/flipdex-reports/reports.sqlite3` (`REPORT_DB`)

## Bảo mật và phạm vi chạy

- **Chỉ cục bộ (`127.0.0.1`):** Admin nghe tại `127.0.0.1:18788`, trang tĩnh nghe tại `127.0.0.1:18789`. Không mở cổng tường lửa và không xuất ra Internet.
- **Không dùng quyền `root`:** Toàn bộ chạy dưới `systemd --user` của tài khoản thường.
- **Tăng cường an toàn tương thích `systemd --user`:** Áp dụng `NoNewPrivileges=yes`, `UMask=0077`, `RestrictAddressFamilies` (`AF_INET AF_UNIX` cho admin/site và `none` cho tác vụ bảo trì), `RestrictRealtime=yes`, `RestrictSUIDSGID=yes`, `LockPersonality=yes`, `SystemCallArchitectures=native`. Không dùng các chỉ thị yêu cầu mount namespace (`ProtectSystem`, `ProtectHome`, `PrivateTmp`, `DynamicUser`) vốn không tương thích với `systemd --user` không đặc quyền.
- **Không chứa bí mật trong repo:** `FLIPDEX_ADMIN_PASSWORD` chỉ lưu tại `~/.local/share/flipdex-admin/admin.env` với quyền `0600`.
- **Không sao lưu báo cáo cá nhân:** Tác vụ bảo trì chỉ thực hiện `prune` theo chính sách lưu 30 ngày, không chạy `backup`.

## Cài đặt

Thực hiện các bước sau từ thư mục gốc của kho mã nguồn trên máy Fedora (không tự động kích hoạt khi chỉ đọc tài liệu):

1. Tạo thư mục triển khai, chỉ sao chép các tệp runtime `.py` (cùng `requirements.txt`) và tài nguyên tĩnh trong `website/` (không sao chép `test_*.py`, tài liệu `*.md`, `.venv` hay `__pycache__`), rồi tạo môi trường ảo Python:

```bash
install -d -m 700 \
  ~/.local/share/flipdex-admin \
  ~/.local/share/flipdex-admin/data \
  ~/.local/share/flipdex-admin/server \
  ~/.local/share/flipdex-admin/website
install -m 644 \
  server/admin.py \
  server/dashboard.py \
  server/receiver.py \
  server/management.py \
  server/billing.py \
  server/maintenance.py \
  server/releases.py \
  server/support_import.py \
  server/ticket_bridge.py \
  server/requirements.txt \
  ~/.local/share/flipdex-admin/server/
install -m 600 \
  website/index.html \
  website/aura_devices.webp \
  ~/.local/share/flipdex-admin/website/
python3 -m venv ~/.local/share/flipdex-admin/venv
~/.local/share/flipdex-admin/venv/bin/pip install -r ~/.local/share/flipdex-admin/server/requirements.txt
```

2. Khởi tạo cả hai CSDL SQLite (`management.sqlite3` và `billing.sqlite3`) bằng `venv/bin/python` (tạo tệp với quyền riêng tư `0600` qua `umask 077`, an toàn khi chạy lại):

```bash
(
  umask 077
  PYTHONPATH=~/.local/share/flipdex-admin/server \
    ~/.local/share/flipdex-admin/venv/bin/python -c '
import os, billing, management
data_dir = os.path.expanduser("~/.local/share/flipdex-admin/data")
management.initialize(os.path.join(data_dir, "management.sqlite3"))
billing.initialize(os.path.join(data_dir, "billing.sqlite3"))
'
)
```

3. Tạo tệp bí mật cục bộ `~/.local/share/flipdex-admin/admin.env` với `umask 077` và mật khẩu ngẫu nhiên sinh bằng `openssl rand -hex 32` **chỉ khi tệp chưa tồn tại** (không dùng mật khẩu mẫu cứng và tuyệt đối không ghi đè khi cập nhật):

```bash
if [ ! -e ~/.local/share/flipdex-admin/admin.env ]; then
  (
    umask 077
    printf 'FLIPDEX_ADMIN_PASSWORD=%s\n' "$(openssl rand -hex 32)" > ~/.local/share/flipdex-admin/admin.env
  )
fi
```

4. Cài đặt các tệp unit vào `~/.config/systemd/user/` và nạp lại cấu hình:

```bash
install -d -m 755 ~/.config/systemd/user
install -m 644 \
  deploy/flipdex-admin.service \
  deploy/flipdex-site.service \
  deploy/flipdex-maintenance.service \
  deploy/flipdex-maintenance.timer \
  ~/.config/systemd/user/
systemctl --user daemon-reload
```

5. Bật và kiểm tra dịch vụ khi sẵn sàng vận hành:

```bash
systemctl --user enable --now flipdex-admin.service flipdex-site.service flipdex-maintenance.timer
systemctl --user status flipdex-admin.service flipdex-site.service flipdex-maintenance.timer
systemctl --user list-timers flipdex-maintenance.timer
```

Nếu muốn các dịch vụ người dùng tiếp tục chạy sau khi đăng xuất khỏi phiên desktop, bật linger cho tài khoản hiện tại:

```bash
loginctl enable-linger "$USER"
```

Xem nhật ký vận hành:

```bash
journalctl --user -u flipdex-admin.service -u flipdex-site.service -u flipdex-maintenance.service -n 50
```

## Hoàn tác (Rollback) và gỡ bỏ

### Hoàn tác về phiên bản mã trước đó

1. Dừng dịch vụ trước khi thay mã:

```bash
systemctl --user stop flipdex-admin.service flipdex-site.service
```

2. Khôi phục các tệp runtime `.py` trong `server/` và tài nguyên tĩnh trong `website/` tại `~/.local/share/flipdex-admin/` từ bản mã ổn định trước đó (không ghi đè `admin.env` hay thư mục `data/`), sau đó khởi động lại:

```bash
systemctl --user start flipdex-admin.service flipdex-site.service
systemctl --user status flipdex-admin.service flipdex-site.service
```

### Tắt và gỡ hoàn toàn các unit systemd

```bash
systemctl --user disable --now flipdex-maintenance.timer flipdex-admin.service flipdex-site.service
rm -f \
  ~/.config/systemd/user/flipdex-admin.service \
  ~/.config/systemd/user/flipdex-site.service \
  ~/.config/systemd/user/flipdex-maintenance.service \
  ~/.config/systemd/user/flipdex-maintenance.timer
systemctl --user daemon-reload
systemctl --user reset-failed
```

Các lệnh trên giữ nguyên dữ liệu tại `~/.local/share/flipdex-admin/data/` và `~/.local/share/flipdex-reports/reports.sqlite3`. Chỉ xóa thủ công `~/.local/share/flipdex-admin` nếu bạn chắc chắn không còn cần dữ liệu quản trị cục bộ và tệp `admin.env`.

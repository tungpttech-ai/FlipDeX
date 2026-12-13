# Bảng quản trị nội bộ FlipDeX (`server/admin.py`)

Giao diện web quản trị nội bộ bằng tiếng Việt, chỉ đọc, phục vụ bằng WSGI Waitress **duy nhất trên loopback `127.0.0.1:18788`**. Không mở truy cập công khai, không dùng JavaScript, không tải tài nguyên ngoài và không nhận đường dẫn cơ sở dữ liệu hay lệnh hệ thống từ HTTP.

## Mô hình bảo mật

- **Chỉ loopback**: Waitress cố định `host="127.0.0.1"`, `port=18788`. Ứng dụng kiểm tra `REMOTE_ADDR` (`127.0.0.1` / `::1`) và danh sách `Host` cho phép (`127.0.0.1:18788`, `localhost:18788`, `[::1]:18788`). Không đặt sau reverse proxy công khai hoặc Cloudflare Tunnel.
- **Một người vận hành cục bộ (`owner`), chỉ đọc**: Chỉ hỗ trợ đăng nhập bằng mật khẩu ngẫu nhiên qua biến môi trường `FLIPDEX_ADMIN_PASSWORD` (tối thiểu 32 ký tự, không chứa ký tự điều khiển).
- **Cookie phiên an toàn**: Sinh mã phiên ngẫu nhiên trên bộ nhớ máy chủ với cờ `HttpOnly`, `SameSite=Strict`, `Path=/`, thời hạn sống (TTL) 30 phút (`1800` giây), tự hủy khi đăng xuất (`POST /logout`).
- **Chống CSRF & brute-force**: Mọi biểu mẫu `POST` (`/login`, `/logout`) yêu cầu mã `csrf_token` hợp lệ và kiểm tra `Origin`/`Referer`. Nhập sai mật khẩu 5 lần trong 15 phút sẽ tạm khóa đăng nhập 15 phút (`429 Too Many Requests` kèm `Retry-After`).
- **Không lưu bộ nhớ đệm**: Mọi phản hồi đều đặt `Cache-Control: no-store, no-cache, must-revalidate, private`, `Pragma: no-cache`, `Expires: 0`, cùng `X-Frame-Options: DENY`, `X-Content-Type-Options: nosniff`, `Referrer-Policy: no-referrer` và CSP nghiêm ngặt (`script-src 'none'`).
- **Không lộ dữ liệu thô**: Thẻ báo cáo lỗi dùng trực tiếp `dashboard.load_summary` và `dashboard.render_html` (chỉ hiển thị số liệu tổng hợp, không hiển thị payload thô hay UUID). Các thẻ tài khoản & thanh toán thử nghiệm chỉ gọi `management.summary(db_path, "owner")` và `billing.summary(db_path)`, hỗ trợ cả cấu trúc từ điển lồng nhau (nested summary, ví dụ `users.total`/`users.active`/`users.by_role`, `installations.total`, `tickets.total`/`tickets.by_status`, `audit_events.total`) lẫn từ điển phẳng các bộ đếm, đồng thời loại bỏ các trường định danh/người phụ trách (`actor`, `actor_role`, `assignee`, `by_assignee`, `scope`) và tự hiển thị trạng thái chưa khả dụng nếu mô-đun hoặc cơ sở dữ liệu chưa được cài đặt.

## Biến môi trường

| Biến | Bắt buộc | Mô tả |
| --- | --- | --- |
| `FLIPDEX_ADMIN_PASSWORD` | Có | Mật khẩu đăng nhập ngẫu nhiên, tối thiểu 32 ký tự. |
| `REPORT_DB` | Tùy chọn | Đường dẫn SQLite báo cáo lỗi (mặc định `reports.sqlite3`). |
| `MANAGEMENT_DB` | Tùy chọn | Đường dẫn SQLite cho mô-đun `management` (tài khoản & phiếu hỗ trợ, khởi tạo riêng bên ngoài). |
| `BILLING_DB` | Tùy chọn | Đường dẫn SQLite cho mô-đun `billing` (thanh toán thử nghiệm, khởi tạo riêng bên ngoài). |

Tạo mật khẩu ngẫu nhiên bằng `openssl rand -hex 32` với `umask 077` và lưu vào tệp môi trường riêng tư quyền `0600` **chỉ khi tệp chưa tồn tại** (không dùng mật khẩu mẫu cứng và không ghi đè khi cập nhật):

```bash
install -d -m 700 ~/.config
if [ ! -e ~/.config/flipdex-admin.env ]; then
  (
    umask 077
    cat > ~/.config/flipdex-admin.env <<EOF
FLIPDEX_ADMIN_PASSWORD=$(openssl rand -hex 32)
REPORT_DB=$HOME/.local/share/flipdex-reports/reports.sqlite3
MANAGEMENT_DB=$HOME/.local/share/flipdex-management/management.sqlite3
BILLING_DB=$HOME/.local/share/flipdex-billing/billing.sqlite3
EOF
  )
fi
```

## Chạy thủ công

Cài đặt phụ thuộc (`waitress`) trong môi trường ảo rồi khởi chạy:

```bash
python3 -m venv server/.venv
server/.venv/bin/pip install -r server/requirements.txt
set -a
source ~/.config/flipdex-admin.env
set +a
server/.venv/bin/python server/admin.py
```

Mở trình duyệt cục bộ tại `http://127.0.0.1:18788/`. Nếu cần xem từ máy khác, chỉ dùng SSH port forwarding (`ssh -L 18788:127.0.0.1:18788 <user>@<host>`), tuyệt đối không mở cổng công khai.

## Dịch vụ systemd của người dùng (`systemd --user`)

Lưu tệp unit tại `~/.config/systemd/user/flipdex-admin.service` (điều chỉnh đường dẫn thư mục cài đặt nếu cần):

```ini
[Unit]
Description=FlipDeX local read-only admin dashboard (loopback only)
After=network.target

[Service]
Type=simple
WorkingDirectory=%h/.local/share/flipdex-admin
EnvironmentFile=%h/.config/flipdex-admin.env
ExecStart=%h/.local/share/flipdex-admin/.venv/bin/python %h/.local/share/flipdex-admin/admin.py
Restart=on-failure
RestartSec=5
UMask=0077
NoNewPrivileges=yes
PrivateTmp=yes

[Install]
WantedBy=default.target
```

Cài đặt chỉ các tệp runtime `.py` (cùng `requirements.txt`), khởi tạo CSDL quản lý & thanh toán bằng `.venv/bin/python`, rồi nạp lại và bật dịch vụ người dùng (xem thêm bộ unit đầy đủ tại `deploy/README.md`):

```bash
install -d -m 700 ~/.local/share/flipdex-admin ~/.local/share/flipdex-management ~/.local/share/flipdex-billing
install -m 600 \
  server/admin.py \
  server/dashboard.py \
  server/receiver.py \
  server/management.py \
  server/billing.py \
  server/requirements.txt \
  ~/.local/share/flipdex-admin/
python3 -m venv ~/.local/share/flipdex-admin/.venv
~/.local/share/flipdex-admin/.venv/bin/pip install -r ~/.local/share/flipdex-admin/requirements.txt
(
  umask 077
  PYTHONPATH=~/.local/share/flipdex-admin \
    ~/.local/share/flipdex-admin/.venv/bin/python -c '
import os, billing, management
management.initialize(os.path.expanduser("~/.local/share/flipdex-management/management.sqlite3"))
billing.initialize(os.path.expanduser("~/.local/share/flipdex-billing/billing.sqlite3"))
'
)

systemctl --user daemon-reload
systemctl --user enable --now flipdex-admin.service
systemctl --user status flipdex-admin.service
```

Xem nhật ký vận hành:

```bash
journalctl --user -u flipdex-admin.service -f
```

## Chạy kiểm thử

```bash
python3 -m unittest discover -s server -p 'test_admin.py' -v
```

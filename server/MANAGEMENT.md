# Hướng dẫn vận hành nội bộ (`server/management.py`)

Tài liệu hướng dẫn ngắn gọn cho người vận hành cục bộ sử dụng module quản trị nội bộ `server/management.py` (phiên bản phân quyền chặt — strict RBAC, chỉ dùng thư viện chuẩn Python và SQLite).

## 1. Mô hình tin cậy & Giới hạn phạm vi

- **CLI cục bộ tin cậy (`--actor` KHÔNG phải xác thực):** Tham số `--actor <user_id>` chỉ khai báo danh tính thao tác để kiểm tra quyền RBAC và ghi nhật ký kiểm toán (`audit_events`). Công cụ **không** có mật khẩu, token hay phiên đăng nhập; phải kiểm soát quyền truy cập ở mức hệ điều hành/máy cục bộ.
- **Admin Web cục bộ chỉ đọc (read-only):** Giao diện web quản trị cục bộ (nếu chạy kèm) chỉ phục vụ xem/giám sát dữ liệu, không thực hiện thao tác ghi.
- **Không có API ngoài:** Không mở HTTP API công khai hay kết nối dịch vụ bên ngoài. Mọi thao tác ghi chỉ thực hiện cục bộ qua CLI hoặc gọi trực tiếp module `management`.

## 2. Cơ sở dữ liệu & Khởi tạo

- Đường dẫn SQLite truyền qua `--db <path>` hoặc biến môi trường `FLIPDEX_MGMT_DB` (mặc định `management.sqlite3`, bật `WAL` và `PRAGMA foreign_keys = ON`).
- Khởi tạo schema, trigger bảo vệ và seed tài khoản `owner` (vai trò `Owner`, chỉ tạo 1 lần khi bảng `users` trống):

```bash
python3 server/management.py --db ./management.sqlite3 init
```

- Mọi lệnh xuất JSON ra `stdout` (mã thoát `0`). Khi có lỗi nghiệp vụ/quyền (`ManagementError`), xuất JSON `{"error", "message"}` ra `stderr` (mã thoát `1`).

## 3. Ma trận phân quyền chặt (Strict RBAC)

5 vai trò hợp lệ: `Owner`, `Developer`, `Support`, `Finance`, `User`. Tài khoản bị vô hiệu hóa (`active = 0`) bị chặn mọi thao tác.

| Vai trò | Users | Installations | Tickets | Audit & Summary |
| :--- | :--- | :--- | :--- | :--- |
| **Owner** | Tạo, đổi vai trò, bật/tắt, liệt kê tất cả | Đăng ký/cập nhật/liệt kê tất cả (kể cả kênh `internal`, đổi `status`/`channel`) | Xem **chỉ metadata** (không lộ `subject`/`metadata`), giao lại (`ticket-reassign`) cho `Support` đang `active`. Không tạo/đổi `status` | Xem toàn bộ audit; `summary` phạm vi `global` |
| **User** | Chỉ xem chính mình | Đăng ký/xem bản cài của mình (`stable`/`beta`, cấm `internal`); cập nhật `label`/`version`/`metadata` khi đang `active` | Tạo ticket cho chính mình (chỉ gắn bản cài của mình), xem ticket của mình, chỉ được đóng (`closed`) ticket của mình | Chỉ audit của mình; `summary` phạm vi `self` |
| **Support** | Chỉ xem chính mình | Chỉ xem bản cài gắn với ticket được giao cho mình | Chỉ xem và cập nhật trạng thái (`open`, `in_progress`, `resolved`, `closed`) các ticket **được giao cho mình** | Chỉ audit của mình; `summary` phạm vi `assigned` |
| **Developer / Finance** | Chỉ xem chính mình | Không có quyền | Không có quyền | Chỉ audit của mình (ẩn sự kiện `target_type = 'ticket'`); `summary` phạm vi `self` |

## 4. Quy tắc an toàn bắt buộc

- **Bảo vệ `Owner` hoạt động cuối cùng:** Không thể hạ vai trò, vô hiệu hóa hay xóa `Owner` đang `active` cuối cùng (chặn ở cả tầng ứng dụng và SQLite trigger). Muốn thay đổi phải tạo thêm ít nhất một `Owner` đang `active` khác trước.
- **Audit bất biến (append-only):** Bảng `audit_events` có trigger `BEFORE UPDATE` và `BEFORE DELETE` chặn mọi thao tác sửa/xóa bản ghi kiểm toán.
- **Phân công ticket tự động & thủ công:** Khi `User` tạo ticket, hệ thống tự động chia vòng tròn (`round-robin` theo `user_id` tăng dần) cho các `Support` đang `active`. Nếu chưa có `Support` nào hoạt động, ticket ở trạng thái chưa giao (`assignee_user_id = null`, `assignment_mode = "unassigned"`) để `Owner` giao sau qua `ticket-reassign` (không ghi `--reason` vào `audit_events`).
- **Idempotency:** Các lệnh ghi hỗ trợ `--idempotency-key <key>`. Gửi lại cùng actor/action/payload sẽ trả về kết quả cũ; tái sử dụng key với payload khác sẽ báo `ValidationError`.

## 5. Tham chiếu nhanh lệnh CLI

Lưu ý: `--db` và `--actor` đặt **trước** tên lệnh con (mặc định `--actor owner`). Các lệnh dưới đây có thể chạy tuần tự trực tiếp trên một CSDL mẫu tạm (`TEMP`):

```bash
# Khởi tạo CSDL mẫu tạm (chạy init trước tiên)
DB="$(mktemp /tmp/flipdex-mgmt-XXXXXX.sqlite3)"
python3 server/management.py --db "$DB" init

# Người dùng (Owner): tạo alice (User) và sup1 (Support); dùng tài khoản bob riêng để minh họa đổi vai trò/vô hiệu hóa (không nâng vai trò hay vô hiệu hóa alice)
python3 server/management.py --db "$DB" --actor owner user-create alice User --idempotency-key k-u1
python3 server/management.py --db "$DB" --actor owner user-create sup1 Support --idempotency-key k-u2
python3 server/management.py --db "$DB" --actor owner user-create bob Developer --idempotency-key k-u3
python3 server/management.py --db "$DB" --actor owner user-role bob Finance
python3 server/management.py --db "$DB" --actor owner user-status bob inactive
python3 server/management.py --db "$DB" --actor owner user-list

# Bản cài đặt (User sở hữu hoặc Owner)
python3 server/management.py --db "$DB" --actor alice install-register inst-1 --label "Laptop" --version 1.0 --channel stable
python3 server/management.py --db "$DB" --actor alice install-update inst-1 --version 1.1 --metadata '{"os":"linux"}'
python3 server/management.py --db "$DB" --actor owner install-update inst-1 --status suspended --channel beta
python3 server/management.py --db "$DB" --actor owner install-list --owner alice

# Ticket (User tạo với --ticket-id / đóng; Support xử lý; Owner xem metadata & giao lại)
python3 server/management.py --db "$DB" --actor alice ticket-create "Khong dong bo" --ticket-id tkt-001 --installation inst-1 --priority high
python3 server/management.py --db "$DB" --actor owner ticket-reassign tkt-001 sup1 --metadata '{"triage":"p1"}'
python3 server/management.py --db "$DB" --actor sup1 ticket-status tkt-001 in_progress
python3 server/management.py --db "$DB" --actor sup1 ticket-get tkt-001
python3 server/management.py --db "$DB" --actor owner ticket-list --status in_progress

# Kiểm toán & Tổng hợp
python3 server/management.py --db "$DB" --actor owner audit-list --action ticket.reassign --limit 50
python3 server/management.py --db "$DB" --actor owner summary

# Dọn tệp CSDL mẫu tạm sau khi thử nghiệm
rm -f "$DB"
```

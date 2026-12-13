# Nhập yêu cầu hỗ trợ ngoại tuyến (`support_import.py`)

Công cụ dòng lệnh nội bộ chạy ngoại tuyến giúp vận hành viên kiểm tra và nhập tệp JSON yêu cầu hỗ trợ do người dùng xuất từ ứng dụng Android FlipDeX (qua đường dẫn tệp hoặc `stdin`) vào hệ thống quản lý yêu cầu.

## Quy tắc xác thực JSON

Đầu vào phải là UTF-8 hợp lệ, dung lượng tối đa **8192 byte**, không chứa khóa trùng lặp, không chứa khóa thừa hoặc thiếu, không chứa ký tự điều khiển ngoại trừ ký tự xuống dòng (`\n`), và không chứa định danh người dùng hay thiết bị trong payload.

JSON gốc phải là một đối tượng gồm **đúng 6 khóa**:

| Khóa | Kiểu & ràng buộc |
| --- | --- |
| `schema` | Số nguyên chính xác bằng `1` (không chấp nhận boolean hoặc số thực). |
| `id` | Chuỗi UUIDv4 ngẫu nhiên dạng chuẩn chữ thường (`8-4-4-4-12`). |
| `category` | Một trong 5 giá trị: `DISPLAY`, `INPUT`, `COVER`, `SETUP`, `OTHER`. |
| `message` | Chuỗi không rỗng (không chỉ gồm khoảng trắng), tối đa `500` ký tự, chỉ cho phép `\n` trong nhóm ký tự điều khiển. |
| `version` | Số nguyên dương (`>= 1`). |
| `sdk` | Số nguyên `>= 34`. |

Ví dụ payload hợp lệ:

```json
{
  "schema": 1,
  "id": "20c199a6-eaa3-4a3d-87a2-bb4499fc70aa",
  "category": "DISPLAY",
  "message": "Màn hình ngoài bị đen khi cắm cáp HDMI.\nĐã thử rút cắm lại.",
  "version": 12,
  "sdk": 35
}
```

## Cách sử dụng CLI

- Tham số `--actor <user_id>` là **bắt buộc** để chỉ định danh tính tài khoản đáng tin cậy từ dòng lệnh. Công cụ không bao giờ đọc danh tính từ payload.
- **Yêu cầu RBAC khi nhập (`--apply`):** `ticket_bridge.submit` gọi `management.create_ticket`, vì vậy `--actor <user_id>` **bắt buộc phải là một tài khoản đã tồn tại, đang `active` và có vai trò `User`** trong cơ sở dữ liệu quản lý mục tiêu — **không được dùng `Owner`** (hay `Support`, `Developer`, `Finance`), vì `Owner` không có quyền tạo ticket theo mô hình RBAC chặt.
- Mặc định công cụ chạy ở chế độ **xem trước an toàn** (preview): chỉ xác thực và hiển thị các trường siêu dữ liệu (`schema`, `id`, `category`, `version`, `sdk`), **không hiển thị `message`** và không ghi vào cơ sở dữ liệu.
- Khi thêm `--apply`, bắt buộc truyền `--db <đường_dẫn_db>`. Công cụ nạp động hàm `submit(db_path, actor, request_id, category, message)` từ mô-đun cùng thư mục `ticket_bridge.py` tại thời điểm chạy. Thao tác gửi có tính lũy đẳng (idempotent) theo `request_id` (`id`).

### Xem trước từ tệp (mặc định, an toàn)

```bash
python3 server/support_import.py --actor alice path/to/support.json
```

### Xem trước từ `stdin`

```bash
python3 server/support_import.py --actor alice < path/to/support.json
```

### Nhập vào hệ thống quản lý (`--apply`)

Đảm bảo CSDL đã được khởi tạo và tài khoản `User` (ví dụ `alice`) đã tồn tại trong `management.sqlite3` (tạo bằng `python3 server/management.py --db /path/to/management.sqlite3 --actor owner user-create alice User`):

```bash
python3 server/support_import.py \
  --actor alice \
  --apply \
  --db /path/to/management.sqlite3 \
  path/to/support.json
```

## Bảo mật và kiểm thử

- **Không ghi log thô:** Công cụ không in nội dung `message` hay dữ liệu JSON thô ra `stdout`/`stderr`, kể cả khi có lỗi xác thực.
- **Tách biệt danh tính:** Mọi khóa định danh đưa vào payload (`actor`, `user_id`, `email`, `device_id`, ...) đều bị từ chối.
- **Kiểm thử tự động:** Các bài kiểm thử trong [test_support_import.py](test_support_import.py) dùng hàm `submit` giả lập để kiểm tra xác thực, chế độ xem trước, tính lũy đẳng và nạp động `ticket_bridge`:

```bash
python3 -m unittest discover -s server
```

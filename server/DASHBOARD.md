# Bảng tổng hợp lỗi nội bộ FlipDeX (`dashboard.py`)

Công cụ CLI ngoại tuyến đọc cơ sở dữ liệu SQLite ở chế độ **chỉ đọc** (`file:...?mode=ro`, `busy_timeout = 5000 ms`, `PRAGMA query_only = ON`) và xuất một tệp HTML tĩnh mới, riêng tư (`0600`). Không có API đọc, không mở máy chủ HTTP, không dùng CDN, JavaScript hay tracking.

## Cách sử dụng

Chạy từ thư mục `server/` (dùng Python 3.11+ chuẩn, không cần cài thêm gói ngoài; phụ thuộc trực tiếp vào `receiver.py` cục bộ cùng thư mục để kiểm tra bản ghi bằng `receiver.valid`):

```bash
python3 dashboard.py \
  --db /var/lib/flipdex-reports/reports.sqlite3 \
  --out /tmp/flipdex-dashboard-$(date -u +%Y%m%dT%H%M%SZ).html
```

Nếu cần đọc DB thuộc dịch vụ `flipdex-reports` trên máy chủ Linux, chạy với quyền đọc tệp DB rồi tải tệp HTML về máy nội bộ để mở ngoại tuyến trong trình duyệt.

### Tùy chọn CLI

- `--db`: Đường dẫn tệp SQLite `reports` (mặc định lấy biến môi trường `REPORT_DB`, hoặc `reports.sqlite3`).
- `--out`, `-o` *(bắt buộc)*: Đường dẫn tệp HTML mới cần xuất. Lệnh từ chối ghi đè nếu tệp đã tồn tại (`O_CREAT | O_EXCL`) và tạo tệp mới với quyền `0600`.
- `--now`: Mốc thời gian tham chiếu Unix UTC (giây) để tái lập báo cáo tại một thời điểm cố định. Mặc định dùng thời gian hệ thống hiện tại.
- `--top`: Số điểm phát sinh hàng đầu từ frame đầu trong 30 ngày (`1..100`, mặc định `20`).

## Nội dung bảng tổng hợp

- **Mốc thời gian UTC** tại thời điểm xuất và phiên bản định dạng tổng hợp (`v1`).
- **Số báo cáo 24 giờ / 7 ngày / 30 ngày qua**, tính theo thời điểm máy chủ nhận (`received`, UTC) với biên bao gồm `[now - cửa_sổ, now]`. Các bản ghi cũ hơn 30 ngày hoặc có mốc tương lai được thống kê riêng ngoài cửa sổ 30 ngày.
- **Phân bố trong 30 ngày qua** theo `versionCode`, Android SDK và loại lỗi (`kind`) với thứ tự sắp xếp ổn định (số lượng giảm dần; hòa thì `versionCode`/`SDK` mới hơn trước, `kind` theo thứ tự chữ cái). Mỗi bảng phân bố hiển thị tối đa `100` dòng; các giá trị vượt quá được gộp vào dòng `Khác`.
- **Top điểm phát sinh từ frame đầu trong 30 ngày**, nhóm theo `(frame đầu, loại lỗi, lớp ngoại lệ)`, sắp xếp ổn định. Báo cáo không có frame được đếm riêng và hiển thị là `(Không có frame)`.
- **Đếm bản ghi hỏng đã bỏ qua** khi payload sai JSON, không vượt qua kiểm tra `receiver.valid` (từ `receiver.py` cục bộ — bao gồm schema báo cáo, trường tùy chọn `diagnostics` và kiểm tra `version`/`sdk` là `int` thực sự, không nhận `bool`), lệch `id` hoặc vượt giới hạn kích thước payload (`16.384 byte`).

## Bảo mật, giới hạn và thu hồi bản cục bộ

- **Không hiển thị dữ liệu nhạy cảm hoặc tùy ý:** Không xuất payload thô, UUID, thông tin nhập hay trường ngoài schema cho phép; dữ liệu `diagnostics` (nếu có trong báo cáo hợp lệ) không bao giờ được hiển thị trong HTML xuất. Mọi giá trị động đều được escape HTML và tệp HTML đi kèm `Content-Security-Policy` chặn hoàn toàn script và kết nối mạng.
- **Kiểm tra schema và giới hạn kích thước:** Tự động kiểm tra sự tồn tại của bảng `reports` và đúng các cột `(id, received, payload)`; áp đặt giới hạn kích thước DB (`512 MiB`), số dòng (`20.000`), kích thước payload (`16.384 byte`), số dòng hiển thị mỗi bảng phân bố (`100`) và kích thước HTML xuất (`1 MiB`).
- **Không làm thay đổi DB:** Mở bằng SQLite URI `mode=ro`, không tạo tệp DB nếu thiếu và không ghi sửa tệp DB gốc.
- **Giới hạn diễn giải dữ liệu:** Do `POST /v1/reports` là điểm nhận công khai, dữ liệu có thể chứa **báo cáo giả mạo hoặc trùng lặp**. Không dựa vào bảng tổng hợp này để suy ra số người dùng thực, số thiết bị hoạt động hay tỷ lệ không lỗi (crash-free).
- **Thu hồi bản cục bộ:** Để thu hồi bản sao đã xuất, chỉ cần xóa tệp HTML khỏi máy:

```bash
rm -f /đường/dẫn/tới/dashboard.html
```

## Kiểm thử

Chạy từ thư mục `server/`:

```bash
python3 -m unittest -v test_dashboard.py
```

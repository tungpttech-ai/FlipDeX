# Máy chủ báo cáo lỗi & vận hành nội bộ FlipDeX (0.3.0)

**Điểm nhận báo cáo lỗi công khai hiện có không thay đổi:** API chỉ nhận `POST /v1/reports` qua HTTPS và không có API đọc công khai. Dịch vụ Python (`receiver.py`) dùng Waitress trên `127.0.0.1:18787` và lưu SQLite. Nginx xử lý TLS và giới hạn mỗi IP ở 10 yêu cầu/phút với mức vượt tức thời 20 yêu cầu. Đây là điểm nhận công khai, có thể có báo cáo giả. Không dựa vào số báo cáo để đếm người dùng.

## Tài liệu phát triển & vận hành nội bộ

Bên cạnh điểm nhận báo cáo công khai ở `127.0.0.1:18787` (giữ nguyên hành vi), các thành phần vận hành nội bộ chạy cục bộ trên `127.0.0.1` và không công khai ra Internet:

- [../deploy/README.md](../deploy/README.md) — Triển khai `systemd --user` trên Fedora (`127.0.0.1:18788`, `127.0.0.1:18789`, tác vụ dọn dữ liệu hằng ngày).
- [ADMIN.md](ADMIN.md) — Bảng điều khiển vận hành **chỉ đọc (read-only)** tại `127.0.0.1:18788` (`flipdex-admin.service`).
- [MANAGEMENT.md](MANAGEMENT.md) — Quản trị dữ liệu nội bộ; mọi thao tác ghi chỉ thực hiện qua CLI cục bộ bởi vận hành viên hệ điều hành đáng tin cậy.
- [SUPPORT.md](SUPPORT.md) — Nhập yêu cầu hỗ trợ ngoại tuyến qua CLI (`support_import.py --actor ... --apply`) bởi vận hành viên hệ điều hành đáng tin cậy.
- [BILLING.md](BILLING.md) — Dịch vụ thanh toán & quyền lợi **sandbox cục bộ** (`billing.py`); **không có thanh toán thật (live billing)**, không có cổng thanh toán hay giao dịch mạng.
- [RELEASES.md](RELEASES.md) — Công cụ ký và xác minh manifest phát hành cục bộ bằng Ed25519 (`releases.py`); **chưa phát hành APK đã ký công khai**.

**Nguyên tắc vận hành & ranh giới hiện tại:**
- Bảng điều khiển trên `127.0.0.1:18788` chỉ đọc; mọi thao tác ghi (quản lý, nhập hỗ trợ, dọn CSDL bằng `maintenance.py`, mô phỏng thanh toán, ký manifest) đều thực hiện qua CLI bởi vận hành viên hệ điều hành tin cậy.
- Trang thông tin tĩnh `website/` chạy cục bộ tại `127.0.0.1:18789` (`flipdex-site.service`), không có liên kết tải APK, không chứa liên hệ giả và không nạp bí mật/CSDL.
- Không lưu bí mật, khóa ký hay tệp `.env` thật trong kho mã nguồn (ví dụ `admin.env` lưu cục bộ với quyền `0600` ngoài Git).
- Các tài liệu lập kế hoạch trước đây được đánh dấu là **tài liệu lịch sử (historical)** và đã được thay thế bởi trạng thái triển khai `0.3.0` cùng bộ tài liệu trên.

## Máy chủ Cloudflare đang dùng

Ứng dụng lấy URL mặc định từ `gradle.properties`. Cloudflare nhận HTTPS ở `https://flipdex-logs.ttech.io.vn/v1/reports`, tunnel riêng `flipdex-reports` chuyển HTTP đến 127.0.0.1 cổng 18787. Máy Fedora phải chạy và có Internet. Cấu hình này dùng Waitress trực tiếp, không qua Nginx. Giới hạn tại API là 16 KiB và 60 yêu cầu/phút mỗi IP. Cloudflare xử lý lưu lượng và IP. Bộ giới hạn trên máy lưu IP tạm trong RAM, SQLite không lưu IP. Không chia sẻ thông tin xác thực tunnel.

Hai dịch vụ systemd của người dùng tự chạy khi máy khởi động. Xem tình trạng và cập nhật mã từ thư mục gốc dự án bằng

```bash
systemctl --user status flipdex-reports flipdex-tunnel
python3 -m unittest discover -s server
install -m 600 server/receiver.py ~/.local/share/flipdex-reports/receiver.py
systemctl --user restart flipdex-reports
```

### Chẩn đoán màn hình đen

1. Từ **0.3.0**, ngay cả khi bản cài mới có cấu hình `FLIPDEX_REPORT_URL` (hoặc nâng cấp từ **0.2.2** đang bật), ứng dụng **không thu thập hay gửi bất kỳ chẩn đoán nào trước khi người dùng xác nhận** hộp thoại *Thông báo gửi báo cáo chẩn đoán* (khác với mặc định cũ của 0.2.2 vốn gửi ngay khi cài mới). Hãy chọn **Tiếp tục bật** trong hộp thoại hoặc bật **Cài đặt → Tùy chọn → Tự động gửi báo cáo lỗi** trước khi cắm cáp. Sau khi đã bật và xác nhận, ứng dụng lên lịch lấy mẫu (`DISPLAY_CHECK`) khoảng 5 giây sau khi bắt đầu DeX hoặc thêm/bớt màn hình, kể cả khi không có ngoại lệ.
2. Khi lỗi còn xảy ra, giữ nguyên cáp và chế độ gập. Nhấn **Gửi chẩn đoán màn hình** (chỉ hiện khi báo cáo đã bật và đã xác nhận) và ghi lại mã 8 ký tự. Mã này xác nhận báo cáo đã vào hàng đợi cục bộ, không đảm bảo máy chủ đã nhận.
3. Từ thư mục gốc trên máy Fedora, chạy `python3 server/lookup.py 1234abcd` với mã thực. Truy vấn chỉ đọc tệp `~/.local/share/flipdex-reports/reports.sqlite3`. So sánh với một báo cáo khi hoạt động bình thường.

Báo cáo gồm mẫu máy, cài đặt DeX, màn phụ, ba màn hình, giao diện, DPI, độ phân giải, bàn phím, bàn rê (độ nhạy nhân 100), quyền dịch vụ, danh sách tối đa 12 màn hình và 32 sự kiện gần nhất trong 10 phút. Không gửi tên màn hình, ứng dụng được ghim, ảnh hay phím gõ. Các ID chỉ có ý nghĩa trong phiên Android hiện tại.

- `selected` là ID thuật toán sẽ chọn tại thời điểm lấy mẫu. `monitor` là đích khi khởi động. `window` là màn hình thực của SurfaceView ở callback gần nhất. `virtual` là màn hình ảo do Shizuku tạo. Giá trị -1 nghĩa là chưa có. Trên Flip5, 0 và 1 thường là màn chính và màn phụ.
- Kiểm tra `surfaceValid`, kích thước bề mặt, trạng thái nguồn (1 tắt, 2 bật), cờ `presentation` và `own`. Bề mặt hợp lệ không chứng minh có hình trên HDMI.
- Mỗi sự kiện gồm tên, số mili giây trước khi lấy mẫu và hai số. ADDED/REMOVED/CHANGED/SELECTED ghi ID và trạng thái. SURFACE ghi ID cửa sổ và đích. RESIZED ghi chiều rộng và cao. VIRTUAL ghi ID và DPI. HOME_REQUEST ghi đích và kết quả (1 thành công). HOME_RESUMED ghi màn thực của DesktopHome và màn ảo dự kiến. Đối chiếu theo thứ tự vì có thể đã rút cáp hoặc dừng DeX sau lỗi.

## Phương án cài riêng với Nginx trên Linux

Dùng Python 3.11+, venv, systemd, SQLite CLI và Nginx. Trỏ tên miền về máy chủ và chuẩn bị chứng chỉ TLS. Từ thư mục `server/` trên máy chủ, chạy

```bash
sudo install -d -m 755 /opt/flipdex-reports
sudo install -m 644 receiver.py requirements.txt /opt/flipdex-reports/
sudo python3 -m venv /opt/flipdex-reports/.venv
sudo /opt/flipdex-reports/.venv/bin/pip install -r /opt/flipdex-reports/requirements.txt
sudo install -m 644 flipdex-reports.service /etc/systemd/system/
sudo systemctl daemon-reload
sudo systemctl enable --now flipdex-reports
sudo systemctl status flipdex-reports
```

Thay tất cả `reports.example.com` trong `nginx.conf` bằng tên miền của bạn, kiểm tra đường dẫn chứng chỉ rồi chạy

```bash
sudo install -m 644 nginx.conf /etc/nginx/conf.d/flipdex-reports.conf
sudo nginx -t && sudo systemctl reload nginx
```

Nếu dùng SELinux, kiểm tra chính sách cho phép Nginx kết nối đến dịch vụ nội bộ. Chỉ mở cổng HTTPS cho API. Nginx đã tắt access log ở virtual host này, nhưng IP có thể xuất hiện trong log lỗi hoặc tại proxy khác.

## Kiểm tra và đọc lỗi

Chạy từ thư mục `server/`. Lệnh curl tạo một bản ghi mẫu, gửi lại cùng UUID vẫn chỉ lưu một lần. Kết quả mong đợi là HTTP 204.

```bash
python3 -m unittest -v
python3 -c 'import json, test_receiver; print(json.dumps(test_receiver.REPORT))' | \
  curl -i -H 'Content-Type: application/json' --data-binary @- https://reports.example.com/v1/reports
sudo sqlite3 -readonly /var/lib/flipdex-reports/reports.sqlite3 \
  "SELECT datetime(received,'unixepoch'), payload FROM reports ORDER BY received DESC LIMIT 10"
```

Cơ sở dữ liệu được tạo khi có báo cáo hợp lệ đầu tiên. Mỗi lần nhận, dịch vụ xóa bản ghi quá **30 ngày** và chỉ giữ tối đa **10.000** bản gần nhất (có thể dọn định kỳ bằng `server/maintenance.py prune --apply` hoặc `flipdex-maintenance.timer`). Nếu ngừng nhận và không chạy bảo trì, dữ liệu vẫn tồn tại đến lần dọn tiếp theo. Xem lỗi vận hành bằng `sudo journalctl -u flipdex-reports`.

## Kết nối ứng dụng

Ở thư mục gốc FlipDeX, thay tên miền mẫu rồi build (hiện **chưa có APK đã ký phát hành công khai**):

```bash
./gradlew :app:assembleDebug -PFLIPDEX_REPORT_URL=https://reports.example.com/v1/reports
```

Có thể truyền cùng tham số khi build nội bộ hoặc đặt `FLIPDEX_REPORT_URL=https://reports.example.com/v1/reports` trong `~/.gradle/gradle.properties` cục bộ (không commit bí mật hay cấu hình môi trường thật vào kho mã nguồn). Không đặt bí mật trong URL. Thiếu URL thì ứng dụng ẩn hoàn toàn công tắc lẫn hộp thoại thông báo và không thu thập. Đổi máy chủ sẽ xóa hàng đợi và yêu cầu người dùng bật/xác nhận lại.

- **So sánh 0.2.2 (mặc định cũ) và 0.3.0 (hiện tại):**
  - Ở **0.2.2**, bản cài mới có URL mặc định bật và bắt đầu thu thập/gửi ngay.
  - Ở **0.3.0** (`versionCode = 5`), dù cài mới có URL (mặc định đánh dấu sẵn) hay nâng cấp từ 0.2.2 đang bật cho cùng URL, ứng dụng ở trạng thái **tạm dừng chờ xác nhận** (`needsDisclosure = true`, `canUpload = false`): không ghi sự kiện chẩn đoán mới, không lưu báo cáo lỗi và không tải lên hàng đợi cũ cho tới khi người dùng chọn **Tiếp tục bật** trong hộp thoại *Thông báo gửi báo cáo chẩn đoán*. Khi nâng cấp từ 0.2.1 hoặc khi đã tắt trước đó, ứng dụng giữ trạng thái tắt.
- **Tắt / từ chối (Opt-out):** Chọn **Tắt báo cáo** trong hộp thoại hoặc tắt **Cài đặt → Tùy chọn → Tự động gửi báo cáo lỗi** để xóa ngay bộ đệm chẩn đoán, hủy tác vụ WorkManager và xóa toàn bộ báo cáo chưa gửi trong hàng đợi cục bộ. Các báo cáo đã chuyển tới máy chủ trước đó vẫn tuân theo thời hạn lưu của máy chủ (tối đa 30 ngày / 10.000 bản ghi).
- **Phạm vi thu thập & lưu trữ (khi đã bật và xác nhận):** Khi ứng dụng chính gặp ngoại lệ Java/Kotlin chưa xử lý (`CRASH`), báo cáo được lưu trước khi thoát và lên lịch gửi lần mở sau. Các sự kiện/lỗi gắn lớp phủ (`OVERLAY`), kết nối Shizuku (`SHIZUKU_BIND`), tạo màn hình ảo (`VIRTUAL_DISPLAY`), gắn widget (`COVER_WIDGET`), kiểm tra màn hình định kỳ sau ~5 giây (`DISPLAY_CHECK`), gửi thủ công (`MANUAL`), `DESKTOP_HOME` và `HELPER_LOST` được lên lịch ngay. Không thu thập ANR, lỗi native hay stack trace của tiến trình Shizuku riêng.

Mỗi báo cáo có UUID ngẫu nhiên mới, thời gian máy theo mili giây Unix, `versionCode`, Android SDK, nhóm lỗi, lớp ngoại lệ, tối đa 16 vị trí trong mã `dev.flipdex.*` và ảnh chụp chẩn đoán (mẫu máy, cài đặt FlipDeX, trạng thái quyền/định tuyến, tối đa 12 màn hình và tối đa 32 sự kiện trong 10 phút gần nhất). Không gửi nội dung màn hình, phím gõ, ứng dụng ghim, nội dung ngoại lệ, Logcat tùy ý hoặc mã định danh thiết bị cố định. WorkManager thử lại khi lỗi mạng, HTTP 408, 429 hoặc 5xx. Bộ nhớ riêng ngoài bản sao lưu (`noBackupFilesDir/reports`) giữ tối đa **20** báo cáo ngoại tuyến và tự xóa từng tệp ngay sau khi gửi thành công (hoặc nhận phản hồi không thử lại).

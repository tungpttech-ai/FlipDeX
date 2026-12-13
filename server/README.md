# Máy chủ báo cáo lỗi FlipDeX

API chỉ nhận `POST /v1/reports` qua HTTPS. Không có API đọc công khai. Dịch vụ Python dùng Waitress trên 127.0.0.1 cổng 18787 và lưu SQLite. Nginx xử lý TLS và giới hạn mỗi IP ở 10 yêu cầu/phút với mức vượt tức thời 20 yêu cầu. Đây là điểm nhận công khai, có thể có báo cáo giả. Không dựa vào số báo cáo để đếm người dùng.

## Cài trên Linux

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

Cơ sở dữ liệu được tạo khi có báo cáo hợp lệ đầu tiên. Mỗi lần nhận, dịch vụ xóa bản ghi quá 30 ngày và chỉ giữ 10.000 bản gần nhất. Nếu ngừng nhận, dữ liệu vẫn tồn tại đến lần dọn tiếp theo. Xem lỗi vận hành bằng `sudo journalctl -u flipdex-reports`.

## Kết nối ứng dụng

Ở thư mục gốc FlipDeX, thay tên miền mẫu rồi build

```bash
./gradlew :app:assembleDebug -PFLIPDEX_REPORT_URL=https://reports.example.com/v1/reports
```

Dùng cùng tham số cho bản release hoặc đặt `FLIPDEX_REPORT_URL=https://reports.example.com/v1/reports` trong `~/.gradle/gradle.properties`. Không đặt bí mật trong URL. Thiếu URL thì ứng dụng ẩn công tắc và không thu thập. Đổi máy chủ sẽ xóa hàng đợi và yêu cầu người dùng bật lại.

Bật **Cài đặt → Tùy chọn → Tự động gửi báo cáo lỗi**. Khi ứng dụng chính gặp ngoại lệ Java/Kotlin chưa xử lý, báo cáo được lưu trước khi thoát và lên lịch gửi lần mở sau. Lỗi gắn lớp phủ, kết nối Shizuku, tạo màn hình ảo và gắn widget được lên lịch ngay. Không thu thập ANR, lỗi native hay stack trace của tiến trình Shizuku riêng.

Mỗi báo cáo có UUID ngẫu nhiên mới, thời gian máy theo mili giây Unix, versionCode, Android SDK, nhóm lỗi, lớp ngoại lệ và tối đa 16 vị trí trong mã FlipDeX. Không gửi nội dung ngoại lệ, Logcat, văn bản nhập hoặc mã định danh thiết bị. WorkManager thử lại khi lỗi mạng, HTTP 408, 429 hoặc 5xx. Bộ nhớ riêng ngoài bản sao lưu giữ tối đa 20 báo cáo. Tắt tùy chọn để xóa hàng đợi, các báo cáo đã chuyển tới máy chủ vẫn tuân theo thời hạn lưu của máy chủ.

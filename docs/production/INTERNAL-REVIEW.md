# Biên bản nghiệm thu nội bộ FlipDeX 0.3.0

Ngày 13/12/2026. Phiên bản nguồn gốc là v0.2.2, commit 859a829. Phiên bản kiểm tra có package dev.flipdex, versionCode 5. Codex điều phối, tích hợp Git và kiểm tra độc lập các thay đổi do Antigravity thực hiện. Các biên bản beta trong thư mục này phản ánh giai đoạn trước.

## Phạm vi được duyệt

- Nội bộ trên Fedora. Công bố mã nguồn, giữ APK cục bộ, không tạo GitHub Release, không dùng khóa ký phát hành. Không bật thanh toán thật.
- Android có hướng dẫn quyền, lưu và hoàn tác cấu hình khi dừng phiên, cho phép thử khôi phục và yêu cầu quyết định về báo cáo trước khi thu thập mới. Cấu hình endpoint trống tắt chức năng báo cáo trong CI.
- Website 127.0.0.1:18789 và giao diện quản trị 127.0.0.1:18788 chỉ phục vụ máy hiện tại. Không chia sẻ địa chỉ, mật khẩu hoặc cổng này qua tunnel. Dịch vụ nhận báo cáo hiện có tách riêng.
- Web dành cho một người vận hành, chỉ đọc. Các lệnh ghi thông qua CLI nội bộ, quyền hệ điều hành là ranh giới truy cập. Giá trị actor phục vụ phân quyền nghiệp vụ và audit, không thay thế xác thực người dùng. Mã thiết bị, tài khoản và ticket được tạo chủ động, không suy ra từ báo cáo lỗi.
- Android tạo phiếu sau khi người dùng xem trước và sao chép. Người vận hành nhận và nhập JSON bằng CLI, không có đồng bộ tự động. Không đưa thông tin bí mật vào mô tả.
- Sandbox chạy trên DB tách biệt. Manifest và token ký thử kiểm tra bằng công cụ máy chủ. Chưa tích hợp kênh tải, mua hàng hoặc khóa chức năng Android dựa trên token.

## Bằng chứng

| Kiểm tra | Kết quả |
|---|---|
| Android JDK 21, SDK 35 | 126 test JVM, 0 lỗi, 0 bỏ qua. Build debug, APK kiểm thử và release chưa ký thành công. Đã đối chiếu package bằng aapt. |
| Python venv | 95 test thành công, gồm phân quyền, xử lý báo cáo, giao dịch, license và manifest. |
| Role và ticket trên DB tạm | Khi chưa có Support, phiếu chờ giao. Owner chỉ thấy metadata. Sau khi giao, Support được đọc. Không có nội dung phiếu trong audit. Hai lần nhập cùng UUID cho một phiếu. |
| Dashboard | Đăng nhập bằng bí mật ngẫu nhiên lưu ngoài Git, kiểm tra ba tab qua HTTP nội bộ, đăng xuất và xác nhận lại yêu cầu đăng nhập. |
| Website | Kiểm tra hiển thị tại 1280×900 và 390×844. |
| Dịch vụ | Kiểm tra user units, cổng loopback và integrity DB. Bật lịch dọn báo cáo cũ hằng ngày. Chưa quan sát lượt chạy tự động đầu tiên. |
| Sandbox | Thử mua và hoàn tiền trên DB tạm, không gọi nhà cung cấp thật. |
| Git | Kiểm tra diff, đường dẫn nhạy cảm, workflow bằng actionlint. Không đưa mật khẩu, DB hay APK vào commit. |

## Chưa phê duyệt phát hành đại trà

1. Thử trên Flip5 thật theo DEVICE-AND-PRIVACY.md và RELEASE.md. Kiểm tra mất Shizuku, crash, khóa máy, HDMI, watcher, gập máy và nâng cấp từ APK cũ. Không dùng kết quả JVM làm bằng chứng cho các ca phần cứng.
2. Trước khi mở quản trị ra bên ngoài cần OIDC/MFA, chính sách vòng đời dữ liệu, sao lưu và khôi phục DB quản trị, phân tách quyền vận hành, xử lý sự cố và kiểm thử ở staging. Không đưa web nội bộ hiện tại ra Internet.
3. Trước phân phối và thanh toán thật cần xác minh chính sách cửa hàng, kênh bán, quản lý khóa, chứng thư APK, đối soát bên cung cấp, thời hạn quyền offline và cơ chế hỗ trợ. Theo dõi các phần còn lại trong NEXT.md.
4. Khi có vấn đề, dừng riêng các dịch vụ nội bộ theo deploy/README.md. Giữ nguyên receiver hiện có và các DB. Không dùng bản cũ để hạ versionCode APK trên máy người dùng.

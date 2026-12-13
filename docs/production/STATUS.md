# FlipDeX • Biên bản review ngày 13/12/2026

**Quyết định của Codex**. Duyệt kế hoạch A–E theo PLAN v1.1 và F–H theo NEXT v2 sau hai lần phản biện. Kết quả Antigravity nằm trong [ANTIGRAVITY.md](ANTIGRAVITY.md). Duyệt tích hợp nội bộ A–D và E1. Chưa duyệt phát hành. Codex điều phối, chạy lại kiểm thử và đánh giá thay đổi. Antigravity viết mã, test, hướng dẫn và đánh giá thiết bị.

| Phần | Nhánh và mốc | Kết quả |
|---|---|---|
| A | beta/A e2512b4 | Đã sửa thứ tự unbind, đọc lại trạng thái, lỗi khôi phục phiên cũ, đổi DPI lặp và ghi nguyên tử. Chờ thử phần cứng. |
| B | beta/B 3d5928a | Đã kiểm tra giới hạn lưu, sao lưu nhất quán, phát hiện lỗi và phục hồi DB tạm. Chưa triển khai timer. |
| C | beta/C 3555165 | CLI xuất HTML nội bộ. Đã sửa bỏ sót báo cáo diagnostics. Chưa có dashboard quản trị trực tuyến. |
| D | beta/D 5c33cf5 | actionlint, wrapper, bước kiểm tra môi trường và build local đạt. Chưa chạy GitHub Actions từ xa. |
| E1 | beta/E e690406 | Hướng dẫn cài đặt và thử lại. Test JVM đạt, Compose mới biên dịch. |
| E2/E3 | beta/E-review 4c8f9cf | [Rà soát tĩnh và danh sách kiểm tra](DEVICE-AND-PRIVACY.md). Các vấn đề watcher, khóa màn hình, quyền, log và thời hạn backup cần xử lý hoặc xác minh trước beta. |
| F–H | [NEXT.md](NEXT.md) | Đã duyệt kế hoạch chi tiết. Chưa triển khai IAM, RBAC, ticket, phân phối beta, tài khoản hoặc bán hàng. Chưa chốt môi trường OIDC, lưu trữ, chính sách phát hành và thanh toán. |

## Kết quả và cách tái hiện

- Nhánh beta/integration, mã tại 39746a4. JDK 21 và SDK 35. Chạy ./gradlew :app:testDebugUnitTest --rerun :app:assembleDebug :app:assembleRelease :app:assembleDebugAndroidTest. 110 test JVM đạt, không bỏ qua. APK release chưa ký.
- Chạy python3 -m unittest discover -s server -t server và actionlint từ thư mục gốc. 30 test máy chủ đạt. Dashboard và backup đã thử với 45 bản ghi giả. Tệp 0600, integrity_check đạt. Không gửi dữ liệu thật.
- [Hướng dẫn phát hành](RELEASE.md) và [kế hoạch](PLAN.md). Chưa chạy UI trên máy, đo pin, thử 100 chu kỳ HDMI, chạy 8 giờ hay xác minh hành vi khi khóa, gập và mất Shizuku. Không coi các ngưỡng mục tiêu là số liệu thực tế.

## Ranh giới Git

- main 298489e chứa công việc chưa commit của phiên khác. Dùng beta/baseline để lưu mốc và beta/report-sync f960d81 cho các thay đổi chẩn đoán, không đưa URL thực vào worktree. So phần triển khai bằng git diff beta/report-sync...beta/integration và xem riêng kế hoạch từ beta/baseline.
- beta/integration giữ nguyên opt-in. Trong lúc làm, nguồn 0.2.2 thay đổi sang bật sẵn khi cài mới và có endpoint. Nhánh beta/compat-022 thử hợp nhất riêng ở 5f26bdf, 112 test JVM đạt. Không cấu hình endpoint. Đánh giá opt-in trong tài liệu E chỉ áp dụng cho beta/integration. Trước phát hành cần thống nhất mặc định, nội dung thông báo và thời hạn lưu bản sao. Không gộp thẳng lên main đang có chỉnh sửa.
- Không đẩy Git, không cài dịch vụ hoặc bật lịch thật, không ký hoặc phát hành APK.

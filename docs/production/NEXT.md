# Các đợt tiếp theo • điều kiện và cách nghiệm thu

Tài liệu điều phối này chi tiết hóa F–H. Đây là đề xuất để review trước khi giao, chưa cấp quyền triển khai, phát hành hay xử lý dữ liệu khách hàng. Mỗi hàng là một PR riêng, yêu cầu cả hai bên duyệt sau khi chốt môi trường. Ghi trong PR tên migration, cách rollback, test thất bại trước sửa, kết quả sau sửa, người review, phiên bản và bằng chứng không có dữ liệu thật.

## F • Quản trị nhiều người

Đầu vào cần chốt gồm đơn vị vận hành, miền quản trị nội bộ, nhà cung cấp danh tính, vùng lưu trữ, đầu mối tiếp nhận sự cố, ngân sách và thời hạn giữ dữ liệu. Mặc định thiết kế cho một đơn vị quản lý FlipDeX. Nếu bán cho nhiều tổ chức, phải bổ sung ràng buộc tổ chức ở DB và test tách dữ liệu trước khi nhập người dùng đầu tiên.

| PR | Phụ thuộc | Bàn giao và kiểm thử bắt buộc | Dừng hoặc quay lui |
|---|---|---|---|
| F1 | B/C và staging tách biệt | Tạo DB quản trị riêng, không nối danh tính vào reports. Migration users(id, issuer, subject, status), roles, grants, sessions, audit_events. UNIQUE(issuer, subject). Test nâng cấp DB trống và có dữ liệu, đối soát số hàng, seed giả. | Snapshot trước nâng cấp. Chỉ thêm trường, hoãn xóa đến sau cửa sổ rollback. |
| F2 | F1 và OIDC thử nghiệm | Callback kiểm issuer, audience, state và nonce. MFA cho admin. Session cookie Secure, HttpOnly, SameSite, CSRF cho lệnh ghi. Logout và khóa tài khoản thu hồi phiên. Kiểm tra 401, 403, hết hạn và thay đổi vai trò giữa phiên. | Tắt ingress quản trị. Giữ POST báo lỗi độc lập. |
| F3 | F2 | GET /admin/v1/reports/summary chỉ trả tổng hợp theo cửa sổ UTC 1/7/30 ngày từ C. Không trả UUID, frame tùy ý hoặc diagnostics. So khớp CLI cùng fixture. UI có trạng thái rỗng, tải, lỗi và thời điểm đồng bộ. | Ẩn trang, quay lại CLI ngoại tuyến. |
| F4 | F2 | installations, tickets, ticket_events. POST /v1/tickets có mã idempotency theo người dùng, xem trước và xác nhận gửi. GET chỉ chủ ticket hoặc support được giao. Phân trang cursor ổn định, tối đa 100, khóa cập nhật theo revision. | Tắt tạo mới, giữ đọc và xuất. Kiểm tra không mất ticket khi worker chạy lại. |
| F5 | F3/F4 | Job xóa PII hết hạn, nhật ký chỉ giữ hành động và mã đối tượng tối thiểu. Test yêu cầu xuất, xóa, giữ theo nghĩa vụ giao dịch và áp lại xóa sau restore. Dashboard cảnh báo 5xx, dung lượng, tuổi backup và lỗi job. | Dừng job khi số lượng xóa vượt dự kiến. Diễn tập RPO 24h, RTO 4h với DB giả. |

Ma trận quyền đề xuất. Dấu — nghĩa là API phải từ chối dù gọi trực tiếp. Không cấp quyền đọc dữ liệu thanh toán hoặc nội dung ticket chỉ vì có quyền quản trị vai trò.

| Vai trò | Tổng hợp lỗi | Ticket | Quản lý vai trò | Đối soát | Phát hành |
|---|---|---|---|---|---|
| Owner | Xem | — | Có, cấm xóa owner cuối | — | Duyệt |
| Developer | Xem | — | — | — | Tạo nháp |
| Support | — | Được giao | — | — | — |
| Finance | — | — | — | Xem, đề nghị hoàn tiền | — |
| User | — | Của mình | — | Giao dịch của mình | — |

Test tự động từng ô cho cả đọc và ghi, kể cả ID của tài khoản khác. Phân tách người đề xuất và duyệt phát hành. Không cho dashboard gửi lệnh hệ thống xuống điện thoại.

## G • Beta và phiên bản

1. G1 sau E và F2. Chốt kênh phân phối và danh sách model đã thử. Metadata gồm channel, versionCode, minSdk, danh sách model, SHA-256 APK, dấu vân tay chứng thư, ngày hết hạn, keyId, revision và chữ ký. Chặn file sai hash, sai signer, sai model hoặc thấp hơn bản đã cài. Test hoàn toàn với khóa thử. Nếu metadata không hợp lệ thì giữ APK cũ.
2. G2 sau G1. Phân nhóm ổn định theo hash của mã cài đặt cục bộ và mã release. Giữ nguyên nhóm khi tăng 5→20→50→100. Config chỉ nhận enum và giá trị trong giới hạn đã duyệt. Test config quá hạn, mất mạng, khóa cũ bị thu hồi, đồng hồ sai và fallback. Khi sự cố đóng rollout, giữ kênh khôi phục bằng phiên bản cao hơn.
3. G3 sau kiểm tra chính sách và thiết bị. Trang tải ghi model và phiên bản One UI đã thử, quyền, hướng dẫn Shizuku, giới hạn, hỗ trợ và gỡ cài đặt an toàn. Định nghĩa thành công là tạo được desktop và tương tác được trong phiên thử. Ghi riêng số phiên đủ điều kiện, số thành công và lý do loại. Không công bố tỉ lệ khi thiếu mẫu số. Dừng ngay khi mất cấu hình, lộ nội dung màn hình khóa hoặc lỗi lặp làm máy không sử dụng được.

## H • Tài khoản và bán hàng

1. H1 sau beta. Chốt kênh bán, quyền từng gói, giới hạn thiết bị, chính sách hoàn tiền và thời gian offline. Tách guest khỏi tài khoản. Test đăng nhập, gỡ liên kết, đổi máy, đăng xuất, xóa tài khoản. Không yêu cầu đăng nhập để khôi phục cài đặt thiết bị.
2. H2 sau H1. Bảng purchases, payment_events và entitlements. UNIQUE(provider,event_id), UNIQUE(provider,transaction_id). Xác nhận từ nhà cung cấp, cập nhật sự kiện và quyền trong cùng giao dịch. Kiểm thử gửi lặp, đảo thứ tự, hoàn tiền trước khi đồng bộ và đồng bộ sau mất mạng. Giữ trạng thái đã thu hồi cho giao dịch hoàn tiền.
3. H3 sau H2. Token quyền có chữ ký gồm mã quyền, gói, phạm vi thiết bị, issuedAt, expiresAt, graceUntil và keyId. Khi đồng hồ lùi, yêu cầu đồng bộ thay vì kéo dài grace. Hết grace về Free, giữ dữ liệu cục bộ. Luôn cho phép dừng và hoàn tác phiên hiện có. Khi gặp sự cố ngừng tạo giao dịch, giữ chức năng khôi phục mua hàng.
4. H4 chỉ sau đối soát sandbox và phê duyệt chính sách bán. Báo cáo chênh lệch theo ngày và tiền tệ, kiểm tra giao dịch, hoàn tiền, thuế và quy trình hỗ trợ. Không đưa khóa ký hoặc bí mật thanh toán vào APK, Git hoặc log.

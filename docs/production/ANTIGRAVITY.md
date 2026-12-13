**Đánh giá kế hoạch FlipDeX v1 (chỉ mức kế hoạch)**

- **A • Khôi phục phiên Android — BLOCK**
  1. `DeskService.execShell` gộp stdout+stderr và không có exit code: kế hoạch chưa nêu cách phân biệt lỗi/stderr với giá trị hợp lệ (`null`, `0`, `1`, DPI). Cần quy định rõ cơ chế tách mã thoát (ví dụ bọc sentinel riêng) hoặc parser khớp định dạng nghiêm ngặt và coi mọi output lạ là lỗi đọc.
  2. `disconnectHelper` xóa binder: cần chốt thứ tự với hàng đợi tuần tự — `stop` chủ động phải chờ hoàn tác xong (có timeout) trước khi xóa binder; chỉ giữ journal chờ `reconnect` khi helper chết đột ngột.
  *Cần cập nhật hợp đồng trên và duyệt lại trước khi viết mã.*

- **B • Vận hành dữ liệu lỗi — APPROVE**
  - Bổ sung: mở DB nguồn bằng URI `mode=rw` để không tự tạo tệp mới, đặt `busy_timeout` tránh xung đột khóa với receiver, và ép quyền tệp backup `0600`.

- **C • Dashboard lỗi nội bộ — APPROVE**
  - Bổ sung: dùng đúng khóa JSON `version` (tương ứng `versionCode` trong receiver), mở DB bằng `mode=ro` + `busy_timeout`, đặt quyền tệp HTML xuất `0600`.

- **D • Kiểm tra phát hành — APPROVE**
  - Bổ sung: pin commit SHA cho toàn bộ GitHub Actions bên thứ ba (kể cả setup JDK/Python) và kiểm tra checksum `gradle-wrapper.jar` trong CI.

- **E • Onboarding và an toàn — APPROVE**
  - Bổ sung: ràng buộc đầu vào với hợp đồng trạng thái lỗi/retry đã duyệt của A và kết quả test mất quyền trên Flip5 thật.

- **F • Quản trị nhiều người — APPROVE**
  - Bổ sung: nêu rõ cờ bảo mật phiên (`HttpOnly`, `Secure`, `SameSite`) và cơ chế tự động xóa PII hết hạn trong ticket.

- **G • Phân phối beta — APPROVE**
  - Bổ sung: định nghĩa quy trình xoay và thu hồi khóa ký metadata/remote config khi có sự cố.

- **H • Tài khoản và thương mại — APPROVE**
  - Bổ sung: quy định xử lý lệch đồng hồ thiết bị và trạng thái khi hết thời gian grace offline của entitlement ký số.

## A v1.1
APPROVE — The v1.1 addendum resolves both prior blockers by enforcing full-output parsing over combined stdout/stderr with read-back verification and serializing unbind after restore on the same queue with a non-blocking 5s timeout, generation guard, and ordering/parser failure tests.

## F–H • review chi tiết lần 1

**F (Quản trị): BLOCK**
- Khuyết luồng RBAC: Support chỉ xem ticket "được giao" nhưng không vai trò nào được gán/triage; Finance "đề nghị hoàn tiền" nhưng chưa có người duyệt.
- Tinh chỉnh: bổ sung cơ chế gán ticket và duyệt hoàn tiền; thêm PKCE, TTL phiên (F2) và chống sửa `audit_events` (F5).

**G (Beta & phiên bản): APPROVE**
- Thiết kế chữ ký, phân nhóm rollout và tiêu chí dừng chặt chẽ.
- Tinh chỉnh: G1 lưu `revision` đơn điệu cục bộ để chống replay metadata cũ còn hạn và ghi rõ cách ghim/xoay khóa; G3 chốt ngưỡng dừng định lượng (mẫu số tối thiểu, 1 ca lộ màn hình khóa = dừng).

**H (Tài khoản & bán hàng): BLOCK**
- H2: thiếu xác thực chữ ký webhook, chống replay và xử lý tranh chấp webhook với client.
- H3: nêu rõ mốc thời gian đơn điệu để phát hiện lùi đồng hồ và luồng thu hồi khi vượt giới hạn thiết bị.
- H1/H4: quy định ẩn danh hóa liên kết user trong `purchases` khi xóa tài khoản để không xung đột nghĩa vụ lưu chứng từ thuế.

## F–H • review bổ sung v2

**F (Quản trị): APPROVE**
- Khép đủ RBAC: F4 tự chia vòng, Owner gán ticket qua metadata; H4 Owner duyệt hoàn tiền sau MFA, cấm tự duyệt.
- F2 thêm PKCE S256, TTL 15p/8h, thu hồi tức thời; F5 chỉ INSERT audit và lưu bất biến.

**G (Beta & phiên bản): APPROVE**
- G1 lưu `revision` đơn điệu, chống replay/khác hash; rõ ghim khóa gốc offline, xoay khóa chồng lấn và thu hồi.
- G3 chốt ngưỡng (≥100 phiên/24h, <98% dừng tăng, 1 ca lộ màn hình khóa dừng ngay).

**H (Tài khoản & bán hàng): APPROVE**
- H2 kiểm chữ ký raw body, chống replay, khóa giao dịch, đối soát provider.
- H3 dùng `elapsedRealtime` chặn lùi giờ, rõ luồng gỡ máy và thu hồi phiên.
- H1/H4 đặt `purchases.user_id = NULL`, tách kho chứng từ có hạn.
